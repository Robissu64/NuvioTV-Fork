package com.nuvio.tv.ui.screens.player

import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import com.nuvio.tv.R
import com.nuvio.tv.core.player.LocalSubtitleFiles
import com.nuvio.tv.domain.model.Subtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * Imports a subtitle file (document/file Uri, TV storage browser, or phone upload bytes).
 * V1.9: up to [MAX_LOCAL_SUBTITLE_IMPORTS] imports are kept per media (was one); the
 * language comes from [language] or is guessed from the file name ("movie.pt-BR.srt").
 */
internal fun PlayerRuntimeController.importLocalSubtitle(
    uri: Uri? = null,
    suppliedName: String? = null,
    suppliedBytes: ByteArray? = null,
    language: String? = null
) {
    cancelLocalSubtitleImport()
    val generation = localSubtitleImportGeneration
    val streamAtSelection = currentStreamUrl
    val videoAtSelection = currentVideoId
    val referencedAtStart = localSubtitles.mapNotNull { Uri.parse(it.url).lastPathSegment }.toSet()
    localSubtitleImportJob = scope.launch {
        _uiState.update { it.copy(isImportingLocalSubtitle = true, localSubtitleError = null) }
        var cachedFile: File? = null
        try {
            val imported = withContext(Dispatchers.IO) {
                val name = suppliedName ?: if (uri?.scheme == "content") {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    }
                } else uri?.lastPathSegment
                val extension = LocalSubtitleFiles.extension(name.orEmpty())
                    ?: error(context.getString(R.string.subtitle_local_format_error))
                require(suppliedBytes != null || uri?.scheme in setOf("content", "file"))
                val bytes = suppliedBytes ?: context.contentResolver.openInputStream(requireNotNull(uri))?.use { input ->
                    val jobContext = coroutineContext
                    LocalSubtitleFiles.readBounded(input) { jobContext.ensureActive() }
                } ?: error(context.getString(R.string.subtitle_local_read_error))
                val decoded = LocalSubtitleFiles.decodeAndValidate(bytes, extension)
                coroutineContext.ensureActive()
                // Never derive a cache path from an untrusted provider filename.
                val file = File(localSubtitleCacheDir, "${UUID.randomUUID()}.$extension")
                cachedFile = file
                file.writeText(decoded, Charsets.UTF_8)
                val activeName = Uri.parse(_uiState.value.selectedAddonSubtitle?.url.orEmpty()).lastPathSegment
                localSubtitleCacheDir.listFiles()
                    ?.filter { it.name != file.name && it.name != activeName && it.name !in referencedAtStart }
                    ?.sortedByDescending { it.lastModified() }?.drop(2)?.forEach { it.delete() }
                val lang = language?.let { com.nuvio.tv.core.subtitles.search.SubtitleLanguageCodes.normalize(it) }
                    ?.takeIf { it != com.nuvio.tv.core.subtitles.search.SubtitleLanguageCodes.UNDETERMINED }
                    ?: guessSubtitleLanguageFromFileName(name)
                Subtitle(
                    id = "local:${file.name}", url = Uri.fromFile(file).toString(),
                    lang = lang, addonName = context.getString(R.string.subtitle_local_source, name.orEmpty().take(160)),
                    addonLogo = null, isLocal = true
                )
            }
            if (generation != localSubtitleImportGeneration ||
                currentStreamUrl != streamAtSelection || currentVideoId != videoAtSelection) {
                cachedFile?.delete()
                return@launch
            }
            // V1.9: several imports per media (bounded); keep old files until exit
            // because a renderer may still be reading its previous selection.
            addLocalSubtitleEntries(listOf(imported))
            _uiState.update { it.copy(isImportingLocalSubtitle = false) }
            // The selection event cancels pending imports. This import is already complete.
            localSubtitleImportJob = null
            onEvent(PlayerEvent.OnSelectAddonSubtitle(imported))
        } catch (e: CancellationException) {
            cachedFile?.delete()
            throw e
        } catch (e: Exception) {
            cachedFile?.delete()
            val message = context.getString(R.string.subtitle_local_read_error)
            _uiState.update { it.copy(localSubtitleError = message) }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        } finally {
            if (generation == localSubtitleImportGeneration) {
                _uiState.update { it.copy(isImportingLocalSubtitle = false) }
            }
        }
    }
}

internal fun PlayerRuntimeController.clearLocalSubtitleSelection() {
    cancelLocalSubtitleImport()
    localSubtitles = emptyList()
    localSubtitleMediaKey = null
    _uiState.update { it.copy(localSubtitleError = null) }
}

internal fun PlayerRuntimeController.cancelLocalSubtitleImport() {
    localSubtitleImportGeneration++
    localSubtitleImportJob?.cancel()
    localSubtitleImportJob = null
    _uiState.update { it.copy(isImportingLocalSubtitle = false, localSubtitleError = null) }
}

internal fun PlayerRuntimeController.clearLocalSubtitlesForNewMedia() {
    if (localSubtitleMediaKey != "$currentStreamUrl|$currentVideoId") clearLocalSubtitleSelection()
}
