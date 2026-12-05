package com.nuvio.tv.core.subtitles.storage

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.BaseColumns
import android.provider.MediaStore
import com.nuvio.tv.core.player.LocalSubtitleFiles
import java.io.File

/** A storage volume the user can browse: primary shared storage or a mounted USB / SD volume. */
data class SubtitleStorageRoot(
    val label: String,
    val directory: File,
    val removable: Boolean,
    val primary: Boolean
)

/** A subtitle file found by the suggestion scan. [uri] is file:// or content:// (MediaStore). */
data class SubtitleFileEntry(
    val uri: Uri,
    val displayName: String,
    val path: String?,
    val location: String?,
    val sizeBytes: Long?,
    val modifiedMillis: Long?
)

data class SubtitleFolderEntry(
    val file: File,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long?,
    val modifiedMillis: Long?
)

data class SubtitleFolderListing(
    val directory: File,
    val entries: List<SubtitleFolderEntry>,
    val truncated: Boolean,
    val unreadable: Boolean,
    val subtitleFileCount: Int
)

/**
 * Blocking storage IO for the subtitle file browser. Call from Dispatchers.IO only.
 * Every entry point swallows SecurityException / IO failures and returns partial results.
 */
object SubtitleFileScanner {
    const val MAX_SUGGESTIONS = 50
    const val MAX_FOLDER_ENTRIES = 500

    private const val MAX_MEDIASTORE_ROWS = 500
    private const val WALK_MAX_DEPTH = 3
    private const val WALK_MAX_DIRS = 1500
    private const val WALK_MAX_FILES = 1000
    private const val WALK_BUDGET_MS = 2500L
    private val SUBTITLE_EXTENSIONS = listOf("srt", "vtt", "ass", "ssa")

    fun isSubtitleName(name: String): Boolean = LocalSubtitleFiles.extension(name) != null

    fun storageRoots(
        context: Context,
        primaryFallbackLabel: String,
        removableFallbackLabel: String
    ): List<SubtitleStorageRoot> {
        val roots = LinkedHashMap<String, SubtitleStorageRoot>()
        val volumes: List<StorageVolume> = try {
            context.getSystemService(StorageManager::class.java)?.storageVolumes.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        for (volume in volumes) {
            try {
                val state = volume.state
                if (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY) continue
                val directory = volumeDirectory(volume) ?: continue
                if (!directory.isDirectory) continue
                val primary = volume.isPrimary
                val removable = volume.isRemovable
                val description = try {
                    volume.getDescription(context)
                } catch (_: Exception) {
                    null
                }
                val label = description?.takeIf { it.isNotBlank() }
                    ?: if (primary) primaryFallbackLabel else removableFallbackLabel
                roots.putIfAbsent(
                    canonicalKey(directory),
                    SubtitleStorageRoot(label = label, directory = directory, removable = removable, primary = primary)
                )
            } catch (_: Exception) {
                // One broken volume must not hide the others.
            }
        }
        if (roots.values.none { it.primary }) {
            try {
                @Suppress("DEPRECATION")
                val primaryDir = Environment.getExternalStorageDirectory()
                if (primaryDir != null && primaryDir.isDirectory) {
                    val key = canonicalKey(primaryDir)
                    if (!roots.containsKey(key)) {
                        val fallback = SubtitleStorageRoot(primaryFallbackLabel, primaryDir, removable = false, primary = true)
                        val rest = roots.toMap()
                        roots.clear()
                        roots[key] = fallback
                        roots.putAll(rest)
                    }
                }
            } catch (_: Exception) {
            }
        }
        return roots.values.sortedWith(compareByDescending<SubtitleStorageRoot> { it.primary }.thenBy { it.label.lowercase() })
    }

    fun suggestions(
        context: Context,
        mediaNameHint: String?,
        roots: List<SubtitleStorageRoot>
    ): List<SubtitleFileEntry> {
        val found = LinkedHashMap<String, Candidate>()
        queryMediaStore(context, found)
        walkRoots(roots, found)
        return found.values
            .onEach { it.score = scoreCandidate(mediaNameHint, it) }
            .sortedWith(
                compareByDescending<Candidate> { it.score }
                    .thenByDescending { it.modifiedMillis ?: 0L }
                    .thenBy { it.name.lowercase() }
            )
            .take(MAX_SUGGESTIONS)
            .map { candidate -> candidate.toEntry(roots) }
    }

    fun listFolder(directory: File): SubtitleFolderListing {
        val children = try {
            directory.listFiles()
        } catch (_: Exception) {
            null
        } ?: return SubtitleFolderListing(directory, emptyList(), truncated = false, unreadable = true, subtitleFileCount = 0)

        val folders = ArrayList<SubtitleFolderEntry>()
        val files = ArrayList<SubtitleFolderEntry>()
        for (child in children) {
            try {
                val name = child.name
                if (name.isBlank() || name.startsWith(".")) continue
                if (child.isDirectory) {
                    folders += SubtitleFolderEntry(child, name, isDirectory = true, sizeBytes = null, modifiedMillis = null)
                } else if (isSubtitleName(name)) {
                    files += SubtitleFolderEntry(
                        file = child,
                        name = name,
                        isDirectory = false,
                        sizeBytes = child.length().takeIf { it > 0L },
                        modifiedMillis = child.lastModified().takeIf { it > 0L }
                    )
                }
            } catch (_: Exception) {
            }
        }
        val byName = compareBy<SubtitleFolderEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        val all = folders.sortedWith(byName) + files.sortedWith(byName)
        return SubtitleFolderListing(
            directory = directory,
            entries = all.take(MAX_FOLDER_ENTRIES),
            truncated = all.size > MAX_FOLDER_ENTRIES,
            unreadable = false,
            subtitleFileCount = files.size
        )
    }

    /** "USB drive › Movies/Matrix" style location for a file path, relative to its root. */
    fun describeLocation(path: String?, roots: List<SubtitleStorageRoot>): String? {
        if (path.isNullOrBlank()) return null
        val parent = path.substringBeforeLast('/', "")
        val root = roots
            .filter { path.startsWith(it.directory.absolutePath.trimEnd('/') + "/") }
            .maxByOrNull { it.directory.absolutePath.length }
            ?: return parent.ifBlank { null }
        val relative = parent.removePrefix(root.directory.absolutePath.trimEnd('/')).trim('/')
        return if (relative.isBlank()) root.label else "${root.label} › $relative"
    }

    private class Candidate(
        val name: String,
        val path: String?,
        val contentUri: Uri?,
        val sizeBytes: Long?,
        val modifiedMillis: Long?
    ) {
        var score: Double = 0.0
    }

    private fun Candidate.toEntry(roots: List<SubtitleStorageRoot>): SubtitleFileEntry {
        val file = path?.let(::File)
        val readableFile = file?.takeIf {
            try {
                it.canRead()
            } catch (_: Exception) {
                false
            }
        }
        val uri = when {
            readableFile != null -> Uri.fromFile(readableFile)
            contentUri != null -> contentUri
            else -> Uri.fromFile(file ?: File(name))
        }
        return SubtitleFileEntry(
            uri = uri,
            displayName = name,
            path = path,
            location = describeLocation(path, roots),
            sizeBytes = sizeBytes,
            modifiedMillis = modifiedMillis
        )
    }

    private fun scoreCandidate(hint: String?, candidate: Candidate): Double {
        val own = SubtitleNameMatcher.score(hint, candidate.name)
        val folderName = candidate.path?.substringBeforeLast('/', "")?.substringAfterLast('/')
        val folder = if (folderName.isNullOrBlank()) 0.0 else SubtitleNameMatcher.score(hint, folderName) * 0.9
        return maxOf(own, folder)
    }

    private fun queryMediaStore(context: Context, found: MutableMap<String, Candidate>) {
        val volumes: Collection<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                MediaStore.getExternalVolumeNames(context).toSet().takeIf { it.isNotEmpty() } ?: setOf("external")
            } catch (_: Exception) {
                setOf("external")
            }
        } else {
            setOf("external")
        }
        val nameColumn = MediaStore.MediaColumns.DISPLAY_NAME
        @Suppress("DEPRECATION")
        val dataColumn = MediaStore.MediaColumns.DATA
        // Before Q the files table often leaves _display_name empty for non-media files.
        val filterColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) nameColumn else dataColumn
        val selection = SUBTITLE_EXTENSIONS.joinToString(separator = " OR ", prefix = "(", postfix = ")") {
            "$filterColumn LIKE ?"
        }
        val selectionArgs = SUBTITLE_EXTENSIONS.map { "%.$it" }.toTypedArray()
        val projection = arrayOf(
            BaseColumns._ID,
            nameColumn,
            dataColumn,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        for (volume in volumes) {
            try {
                val collection = MediaStore.Files.getContentUri(volume)
                context.contentResolver.query(
                    collection,
                    projection,
                    selection,
                    selectionArgs,
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idIndex = cursor.getColumnIndex(BaseColumns._ID)
                    val nameIndex = cursor.getColumnIndex(nameColumn)
                    val dataIndex = cursor.getColumnIndex(dataColumn)
                    val sizeIndex = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val modifiedIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                    var rows = 0
                    while (rows < MAX_MEDIASTORE_ROWS && cursor.moveToNext()) {
                        rows++
                        val path = if (dataIndex >= 0) cursor.getString(dataIndex)?.takeIf { it.isNotBlank() } else null
                        val name = (if (nameIndex >= 0) cursor.getString(nameIndex) else null)
                            ?.takeIf { it.isNotBlank() }
                            ?: path?.substringAfterLast('/')
                            ?: continue
                        if (!isSubtitleName(name)) continue
                        val contentUri = if (idIndex >= 0 && !cursor.isNull(idIndex)) {
                            ContentUris.withAppendedId(collection, cursor.getLong(idIndex))
                        } else {
                            null
                        }
                        if (path == null && contentUri == null) continue
                        val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else null
                        val modifiedSeconds = if (modifiedIndex >= 0 && !cursor.isNull(modifiedIndex)) {
                            cursor.getLong(modifiedIndex)
                        } else {
                            null
                        }
                        val key = path ?: contentUri.toString()
                        found.putIfAbsent(
                            key,
                            Candidate(
                                name = name,
                                path = path,
                                contentUri = contentUri,
                                sizeBytes = size?.takeIf { it > 0L },
                                modifiedMillis = modifiedSeconds?.takeIf { it > 0L }?.times(1000L)
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                // SecurityException without permission, IllegalArgumentException on odd volumes.
            }
        }
    }

    /**
     * Shallow, time-boxed File API walk. Catches files on USB drives the media scanner has
     * not indexed yet, and everything when the app holds "All files access".
     */
    private fun walkRoots(roots: List<SubtitleStorageRoot>, found: MutableMap<String, Candidate>) {
        val deadline = SystemClock.elapsedRealtime() + WALK_BUDGET_MS
        val queue = ArrayDeque<Pair<File, Int>>()
        roots.forEach { queue.addLast(it.directory to 0) }
        var visited = 0
        var added = 0
        while (queue.isNotEmpty() && visited < WALK_MAX_DIRS && added < WALK_MAX_FILES &&
            SystemClock.elapsedRealtime() < deadline
        ) {
            val (directory, depth) = queue.removeFirst()
            visited++
            val children = try {
                directory.listFiles()
            } catch (_: Exception) {
                null
            } ?: continue
            for (child in children) {
                try {
                    val name = child.name
                    if (name.isBlank() || name.startsWith(".")) continue
                    if (isSubtitleName(name)) {
                        if (child.isFile) {
                            val path = child.absolutePath
                            if (!found.containsKey(path)) {
                                found[path] = Candidate(
                                    name = name,
                                    path = path,
                                    contentUri = null,
                                    sizeBytes = child.length().takeIf { it > 0L },
                                    modifiedMillis = child.lastModified().takeIf { it > 0L }
                                )
                                added++
                            }
                        }
                    } else if (depth < WALK_MAX_DEPTH &&
                        !(depth == 0 && name.equals("Android", ignoreCase = true)) &&
                        child.isDirectory
                    ) {
                        queue.addLast(child to depth + 1)
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun volumeDirectory(volume: StorageVolume): File? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return volume.directory
        }
        if (volume.isPrimary) {
            @Suppress("DEPRECATION")
            return Environment.getExternalStorageDirectory()
        }
        val uuid = volume.uuid ?: return null
        return File("/storage/$uuid").takeIf { it.exists() }
    }

    private fun canonicalKey(file: File): String =
        try {
            file.canonicalPath
        } catch (_: Exception) {
            file.absolutePath
        }
}
