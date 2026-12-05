package com.nuvio.tv.ui.screens.player

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * V1.9: downloaded (online search) subtitles kept per media in
 * filesDir/subtitle_downloads/<sha1(mediaKey)>/ so choosing one again later works
 * offline and the last choice is restored when the same title/episode is reopened.
 *
 * Layout: one folder per media with index.json + the UTF-8 subtitle files. File names
 * are derived from a hash, never from provider-supplied names. Blocking IO: call off
 * the main thread. All public methods are serialized on one process-wide lock.
 */
internal class DownloadedSubtitleStore(private val root: File) {

    data class Entry(
        /** Subtitle.id used in the player ("local:dl:<hash>"). */
        val id: String,
        /** "providerId|resultId" of the search result it came from. */
        val resultKey: String,
        val fileName: String,
        val language: String,
        val providerName: String,
        val label: String,
        val addedAt: Long
    )

    data class Record(
        val mediaKey: String,
        val selectedId: String?,
        val updatedAt: Long,
        val entries: List<Entry>
    )

    fun mediaDir(mediaKey: String): File = File(root, sha1(mediaKey).take(24))

    fun fileOf(mediaKey: String, entry: Entry): File = File(mediaDir(mediaKey), entry.fileName)

    /** Record with only the entries whose files still exist; null when nothing is stored. */
    fun load(mediaKey: String): Record? = synchronized(LOCK) {
        val record = readRecord(mediaKey) ?: return null
        val present = record.entries.filter { fileOf(mediaKey, it).isFile }
        if (present.isEmpty()) return null
        record.copy(
            entries = present,
            selectedId = record.selectedId?.takeIf { id -> present.any { it.id == id } }
        )
    }

    /**
     * Stores [text] for [resultKey], replacing an earlier download of the same result,
     * keeps at most [maxEntries] per media (oldest evicted) and the newest [maxMedia]
     * media folders. Returns the stored entry.
     */
    fun save(
        mediaKey: String,
        resultKey: String,
        extension: String,
        text: String,
        language: String,
        providerName: String,
        label: String,
        maxEntries: Int = MAX_ENTRIES_PER_MEDIA,
        maxMedia: Int = MAX_MEDIA
    ): Entry = synchronized(LOCK) {
        val dir = mediaDir(mediaKey).also { it.mkdirs() }
        val hash = sha1(resultKey).take(20)
        val safeExtension = extension.lowercase().takeIf { it in setOf("srt", "vtt", "ass", "ssa") } ?: "srt"
        val now = System.currentTimeMillis()
        val entry = Entry(
            id = "local:dl:$hash",
            resultKey = resultKey,
            fileName = "$hash.$safeExtension",
            language = language,
            providerName = providerName.take(80),
            label = label.take(200),
            addedAt = now
        )
        val target = File(dir, entry.fileName)
        val temp = File(dir, "${entry.fileName}.tmp")
        temp.writeText(text, Charsets.UTF_8)
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) {
            target.writeText(text, Charsets.UTF_8)
            temp.delete()
        }

        val previous = readRecord(mediaKey)
        val others = previous?.entries.orEmpty().filter { it.id != entry.id && it.resultKey != resultKey }
        val kept = (others + entry).sortedBy { it.addedAt }.takeLast(maxEntries.coerceAtLeast(1))
        others.filter { old -> kept.none { it.id == old.id } }.forEach { File(dir, it.fileName).delete() }
        writeRecord(
            Record(
                mediaKey = mediaKey,
                selectedId = previous?.selectedId?.takeIf { id -> kept.any { it.id == id } },
                updatedAt = now,
                entries = kept
            )
        )
        purgeOldMedia(keep = maxMedia, current = dir)
        entry
    }

    /** Remembers the chosen downloaded subtitle for [mediaKey]; null clears the choice. */
    fun setSelected(mediaKey: String, entryId: String?) = synchronized(LOCK) {
        val record = readRecord(mediaKey) ?: return@synchronized
        val selected = entryId?.takeIf { id -> record.entries.any { it.id == id } }
        if (selected == record.selectedId) return@synchronized
        writeRecord(record.copy(selectedId = selected, updatedAt = System.currentTimeMillis()))
    }

    private fun purgeOldMedia(keep: Int, current: File) {
        val dirs = root.listFiles()?.filter { it.isDirectory } ?: return
        if (dirs.size <= keep) return
        dirs.filter { it != current }
            .sortedByDescending { indexTime(it) }
            .drop((keep - 1).coerceAtLeast(0))
            .forEach { it.deleteRecursively() }
    }

    private fun indexTime(dir: File): Long {
        val index = File(dir, INDEX_FILE)
        return runCatching { JSONObject(index.readText(Charsets.UTF_8)).optLong("updatedAt", 0L) }
            .getOrNull()?.takeIf { it > 0L } ?: dir.lastModified()
    }

    private fun readRecord(mediaKey: String): Record? {
        val index = File(mediaDir(mediaKey), INDEX_FILE)
        if (!index.isFile) return null
        return try {
            val json = JSONObject(index.readText(Charsets.UTF_8))
            // Guard against a (theoretical) hash collision between two media keys.
            if (json.optString("mediaKey") != mediaKey) return null
            val array = json.optJSONArray("entries") ?: JSONArray()
            val entries = (0 until array.length()).mapNotNull { i ->
                val item = array.optJSONObject(i) ?: return@mapNotNull null
                val id = item.optString("id")
                val fileName = item.optString("file")
                if (!id.startsWith("local:dl:") || !FILE_NAME_PATTERN.matches(fileName)) return@mapNotNull null
                Entry(
                    id = id,
                    resultKey = item.optString("resultKey"),
                    fileName = fileName,
                    language = item.optString("lang", "und"),
                    providerName = item.optString("provider"),
                    label = item.optString("label"),
                    addedAt = item.optLong("addedAt", 0L)
                )
            }
            Record(
                mediaKey = mediaKey,
                selectedId = json.optString("selectedId").takeIf { it.isNotBlank() },
                updatedAt = json.optLong("updatedAt", 0L),
                entries = entries
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun writeRecord(record: Record) {
        val dir = mediaDir(record.mediaKey).also { it.mkdirs() }
        val json = JSONObject()
            .put("mediaKey", record.mediaKey)
            .put("selectedId", record.selectedId ?: "")
            .put("updatedAt", record.updatedAt)
            .put(
                "entries",
                JSONArray().apply {
                    record.entries.forEach { entry ->
                        put(
                            JSONObject()
                                .put("id", entry.id)
                                .put("resultKey", entry.resultKey)
                                .put("file", entry.fileName)
                                .put("lang", entry.language)
                                .put("provider", entry.providerName)
                                .put("label", entry.label)
                                .put("addedAt", entry.addedAt)
                        )
                    }
                }
            )
        val temp = File(dir, "$INDEX_FILE.tmp")
        temp.writeText(json.toString(), Charsets.UTF_8)
        val index = File(dir, INDEX_FILE)
        if (index.exists()) index.delete()
        if (!temp.renameTo(index)) {
            index.writeText(json.toString(), Charsets.UTF_8)
            temp.delete()
        }
    }

    companion object {
        const val MAX_ENTRIES_PER_MEDIA = 5
        const val MAX_MEDIA = 20
        private const val INDEX_FILE = "index.json"
        private val FILE_NAME_PATTERN = Regex("^[0-9a-f]{20}\\.(srt|vtt|ass|ssa)$")
        private val LOCK = Any()

        fun sha1(value: String): String {
            val digest = MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
