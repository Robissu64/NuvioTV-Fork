package com.nuvio.tv.core.subtitles.search

import com.nuvio.tv.core.player.LocalSubtitleFiles
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * Turns a downloaded payload (plain text, ZIP or GZIP) into one validated
 * UTF-8 subtitle. Pure Kotlin + java.util.zip; nothing is ever written to a
 * path taken from the archive (only the base name is kept), so zip-slip
 * cannot happen. Messages of [SubtitleDownloadException] come from [messages]
 * so the Android layer can localize them.
 */
object SubtitleArchive {

    const val MAX_COMPRESSED_BYTES = 10 * 1024 * 1024
    const val MAX_ENTRY_BYTES = LocalSubtitleFiles.MAX_BYTES
    const val MAX_ENTRIES = 200
    /** Hard stop for total inflated bytes (zip-bomb guard), counted over every entry. */
    const val MAX_TOTAL_INFLATED_BYTES = 48 * 1024 * 1024
    /**
     * Cap on the subtitle bytes kept in memory across all entries (a real season pack
     * is a few MiB); later entries past it are skipped, not kept.
     */
    const val MAX_TOTAL_KEPT_BYTES = 16 * 1024 * 1024

    private val SUBTITLE_EXTENSIONS = listOf("srt", "ass", "ssa", "vtt")
    private val SSA_FAMILY = setOf("ass", "ssa")

    /** User-facing texts; defaults are English, the service passes localized ones. */
    data class Messages(
        val tooLarge: String = "The subtitle file is too large.",
        val emptyArchive: String = "The archive does not contain a subtitle file.",
        val episodeMissing: String = "This subtitle pack does not include the current episode.",
        val invalid: String = "The downloaded file is not a valid subtitle."
    )

    data class Entry(val name: String, val bytes: ByteArray)

    /** (bytes, extension) -> decoded text; must throw IllegalArgumentException when invalid. */
    val defaultDecoder: (ByteArray, String) -> String = { bytes, ext -> LocalSubtitleFiles.decodeAndValidate(bytes, ext) }

    fun isZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte()) &&
            (bytes[3] == 0x04.toByte() || bytes[3] == 0x06.toByte())

    fun isGzip(bytes: ByteArray): Boolean =
        bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()

    fun baseName(path: String): String =
        path.replace('\\', '/').substringAfterLast('/').trim()

    fun subtitleExtension(name: String): String? {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext.takeIf { it in SUBTITLE_EXTENSIONS }
    }

    /** Guesses the format of bare text when the name does not tell it. */
    fun sniffExtension(bytes: ByteArray): String {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        return when {
            head.trimStart('﻿', 'ï', '»', '¿', ' ', '\r', '\n').startsWith("WEBVTT") -> "vtt"
            head.contains("[Script Info]", ignoreCase = true) || head.contains("[Events]", ignoreCase = true) ->
                if (head.contains("[V4+ Styles]", ignoreCase = true)) "ass" else "ssa"
            else -> "srt"
        }
    }

    /**
     * Reads subtitle entries of a ZIP, bounded: at most [MAX_ENTRIES] entries,
     * [MAX_ENTRY_BYTES] per kept entry, [MAX_TOTAL_KEPT_BYTES] kept overall and
     * [MAX_TOTAL_INFLATED_BYTES] inflated in total. Oversized subtitle entries and entries
     * past the kept cap are skipped (read and discarded, still counted).
     */
    fun readZipSubtitleEntries(bytes: ByteArray, messages: Messages = Messages()): List<Entry> {
        val entries = ArrayList<Entry>()
        var totalInflated = 0L
        var totalKept = 0L
        var count = 0
        val buffer = ByteArray(16 * 1024)
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    count++
                    if (count > MAX_ENTRIES) throw SubtitleDownloadException(messages.tooLarge)
                    val name = baseName(entry.name)
                    val keep = !entry.isDirectory && name.isNotEmpty() && !name.startsWith("._") &&
                        !entry.name.contains("__MACOSX") && subtitleExtension(name) != null
                    val out = if (keep) java.io.ByteArrayOutputStream() else null
                    var entrySize = 0L
                    var oversized = false
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        totalInflated += n
                        if (totalInflated > MAX_TOTAL_INFLATED_BYTES) throw SubtitleDownloadException(messages.tooLarge)
                        entrySize += n
                        if (out != null && !oversized) {
                            if (entrySize > MAX_ENTRY_BYTES || totalKept + entrySize > MAX_TOTAL_KEPT_BYTES) {
                                oversized = true
                                out.reset()
                            } else {
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                    if (out != null && !oversized && entrySize > 0) {
                        totalKept += entrySize
                        entries += Entry(name, out.toByteArray())
                    }
                }
            }
        } catch (e: SubtitleDownloadException) {
            throw e
        } catch (_: OutOfMemoryError) {
            // A hostile/broken archive must end as an error message, not an app crash.
            entries.clear()
            throw SubtitleDownloadException(messages.tooLarge)
        } catch (e: Exception) {
            if (entries.isEmpty()) throw SubtitleDownloadException(messages.invalid)
            // A truncated/corrupt tail still leaves usable entries.
        }
        return entries
    }

    fun gunzip(bytes: ByteArray, messages: Messages = Messages()): ByteArray {
        try {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
                return readBounded(input, MAX_ENTRY_BYTES, messages)
            }
        } catch (e: SubtitleDownloadException) {
            throw e
        } catch (e: Exception) {
            throw SubtitleDownloadException(messages.invalid)
        }
    }

    private fun readBounded(input: InputStream, limit: Int, messages: Messages): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size().toLong() + n > limit) throw SubtitleDownloadException(messages.tooLarge)
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private val episodePatterns = listOf(
        Regex("(?i)S(\\d{1,2})[ ._-]?E(\\d{1,3})"),
        Regex("(?i)(?<![0-9])(\\d{1,2})x(\\d{2,3})(?![0-9])"),
        Regex("(?i)Season[ ._-]?(\\d{1,2})[ ._-]?Episode[ ._-]?(\\d{1,3})")
    )

    /** Season/episode found in an entry name, or null. */
    fun episodeOf(name: String): Pair<Int, Int>? {
        for (pattern in episodePatterns) {
            val match = pattern.find(name) ?: continue
            val s = match.groupValues[1].toIntOrNull() ?: continue
            val e = match.groupValues[2].toIntOrNull() ?: continue
            return s to e
        }
        return null
    }

    private fun extensionPriority(ext: String?): Int = when (ext) {
        "srt" -> 0
        "ass" -> 1
        "ssa" -> 2
        "vtt" -> 3
        else -> 9
    }

    /**
     * Orders candidate entry names, best first. When season/episode are known
     * and some entries carry episode markers, only the matching ones are
     * returned (empty list = the pack lacks this episode).
     */
    fun orderCandidates(
        names: List<String>,
        season: Int?,
        episode: Int?,
        videoFileName: String?
    ): List<String> {
        val subtitleNames = names.filter { subtitleExtension(it) != null }
        if (subtitleNames.isEmpty()) return emptyList()
        var pool = subtitleNames
        if (episode != null) {
            val tagged = subtitleNames.map { it to episodeOf(it) }
            val anyTagged = tagged.any { it.second != null }
            if (anyTagged) {
                pool = tagged.filter { (_, se) ->
                    se != null && se.second == episode && (season == null || se.first == season)
                }.map { it.first }
                if (pool.isEmpty()) return emptyList()
            }
        }
        return pool.sortedWith(
            compareByDescending<String> { (SubtitleRanking.nameSimilarity(it, videoFileName) * 20).toInt() }
                .thenBy { extensionPriority(subtitleExtension(it)) }
                .thenBy { if (Regex("(?i)\\b(forced|sdh|hi)\\b").containsMatchIn(it.replace('.', ' '))) 1 else 0 }
                .thenBy { it.length }
                .thenBy { it }
        )
    }

    /**
     * Full pipeline. [nameHint] is the provider's file name (may be null),
     * [language] any language code (normalized on output).
     */
    fun extract(
        payload: ByteArray,
        nameHint: String?,
        season: Int?,
        episode: Int?,
        videoFileName: String?,
        language: String?,
        messages: Messages = Messages(),
        decode: (ByteArray, String) -> String = defaultDecoder
    ): DownloadedSubtitle {
        if (payload.isEmpty()) throw SubtitleDownloadException(messages.invalid)
        if (payload.size > MAX_COMPRESSED_BYTES) throw SubtitleDownloadException(messages.tooLarge)
        val normalizedLanguage = SubtitleLanguageCodes.normalize(language)

        val entries: List<Entry> = when {
            isZip(payload) -> {
                val zipEntries = readZipSubtitleEntries(payload, messages)
                if (zipEntries.isEmpty()) throw SubtitleDownloadException(messages.emptyArchive)
                val ordered = orderCandidates(zipEntries.map { it.name }, season, episode, videoFileName)
                if (ordered.isEmpty()) throw SubtitleDownloadException(messages.episodeMissing)
                val byName = zipEntries.groupBy { it.name }
                ordered.distinct().flatMap { byName[it].orEmpty() }
            }
            isGzip(payload) -> {
                val inner = gunzip(payload, messages)
                val innerName = nameHint?.let { baseName(it) }?.removeSuffix(".gz")?.removeSuffix(".GZ")
                listOf(Entry(innerName ?: "", inner))
            }
            else -> {
                if (payload.size > MAX_ENTRY_BYTES) throw SubtitleDownloadException(messages.tooLarge)
                listOf(Entry(nameHint?.let { baseName(it) } ?: "", payload))
            }
        }

        for (entry in entries) {
            val sniffed = sniffExtension(entry.bytes)
            val declared = subtitleExtension(entry.name) ?: sniffed
            // A wrong declared extension is common (".srt" that is really VTT/ASS):
            // a header-based sniff (WEBVTT / [Script Info]) wins over the name.
            val bothSsa = declared in SSA_FAMILY && sniffed in SSA_FAMILY
            val attempts = if (sniffed != "srt" && !bothSsa) {
                listOf(sniffed, declared).distinct()
            } else {
                listOf(declared, sniffed).distinct()
            }
            for (extension in attempts) {
                val text = tryDecode(decode, entry.bytes, extension) ?: continue
                return build(entry.name, extension, text, normalizedLanguage)
            }
        }
        throw SubtitleDownloadException(messages.invalid)
    }

    private fun tryDecode(decode: (ByteArray, String) -> String, bytes: ByteArray, extension: String): String? =
        try {
            decode(bytes, extension)
        } catch (_: Exception) {
            null
        }

    private fun build(name: String, extension: String, text: String, language: String): DownloadedSubtitle {
        val stem = name.takeIf { it.isNotBlank() }?.let { n ->
            if (subtitleExtension(n) != null) n.substringBeforeLast('.') else n
        }?.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")?.take(120)
            ?.takeIf { it.isNotBlank() } ?: "subtitle"
        val clean = text.removePrefix("﻿")
        return DownloadedSubtitle(
            fileName = "$stem.$extension",
            extension = extension,
            bytes = clean.toByteArray(Charsets.UTF_8),
            language = language
        )
    }
}
