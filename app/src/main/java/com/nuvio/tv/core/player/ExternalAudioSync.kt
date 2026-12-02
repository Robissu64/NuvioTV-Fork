package com.nuvio.tv.core.player

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Rules for playing the audio of one release over the video of another
 * ("external audio"): the sync offset range and the duration check that warns
 * when the two files are not the same cut or not the same speed.
 */
object ExternalAudioSync {
    /** Largest sync offset either way. Logo/intro differences are a few seconds. */
    const val OFFSET_LIMIT_MS = 60_000

    /** The four step buttons of the sync row, in order. */
    val OFFSET_STEPS_MS = listOf(-1000, -100, 100, 1000)

    /** Durations closer than this are treated as the same cut. */
    const val MATCH_TOLERANCE_MS = 1_500L

    /** 25 fps (PAL speed-up) against 24000/1001 fps (film). */
    const val PAL_SPEED_RATIO = 25.0 / (24000.0 / 1001.0)
    private const val PAL_RATIO_TOLERANCE = 0.002

    fun clampOffset(offsetMs: Int): Int = offsetMs.coerceIn(-OFFSET_LIMIT_MS, OFFSET_LIMIT_MS)

    /** "+1.2 s" / "-0.3 s" / "0.0 s" (always a dot, it is a number readout). */
    fun formatOffset(offsetMs: Int): String =
        if (offsetMs == 0) "0.0 s" else String.format(Locale.US, "%+.1f s", offsetMs / 1000.0)

    /** "+12.3 s" for a duration difference. */
    fun formatDifference(diffMs: Long): String = String.format(Locale.US, "%+.1f s", diffMs / 1000.0)

    sealed class DurationCheck {
        /** One of the durations is not known (yet). */
        data object Unknown : DurationCheck()

        /** Same length: a constant offset (or none) is all it can need. */
        data object Match : DurationCheck()

        /**
         * One file runs about 4.3% faster (25 fps against 23.976 fps): the sound
         * drifts away over the film and no constant offset fixes it.
         */
        data object SpeedMismatch : DurationCheck()

        /** Different length: another cut, or extra logos/credits. [diffMs] = audio - video. */
        data class LengthMismatch(val diffMs: Long) : DurationCheck()
    }

    fun checkDurations(videoDurationMs: Long, audioDurationMs: Long): DurationCheck {
        if (videoDurationMs <= 0L || audioDurationMs <= 0L) return DurationCheck.Unknown
        val diffMs = audioDurationMs - videoDurationMs
        if (abs(diffMs) <= MATCH_TOLERANCE_MS) return DurationCheck.Match
        val ratio = max(videoDurationMs, audioDurationMs).toDouble() / min(videoDurationMs, audioDurationMs)
        if (abs(ratio - PAL_SPEED_RATIO) <= PAL_RATIO_TOLERANCE) return DurationCheck.SpeedMismatch
        return DurationCheck.LengthMismatch(diffMs)
    }

    /**
     * Index of the audio track to use from the external file: the first one whose
     * language the video file does not already have (a "DUAL" release usually
     * carries the original language too), else the first one.
     */
    fun preferredTrack(externalLanguages: List<String?>, videoLanguages: Collection<String?>): Int {
        if (externalLanguages.isEmpty()) return -1
        val known = videoLanguages.mapNotNull { normalize(it) }.toSet()
        val fresh = externalLanguages.indexOfFirst { lang -> normalize(lang)?.let { it !in known } == true }
        return if (fresh >= 0) fresh else 0
    }

    private fun normalize(language: String?): String? =
        language?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() && it != "und" }
            ?.substringBefore('-')
            ?.let { ISO_639_2_TO_1[it] ?: it }

    private val ISO_639_2_TO_1 = mapOf(
        "por" to "pt", "eng" to "en", "spa" to "es", "fre" to "fr", "fra" to "fr",
        "ger" to "de", "deu" to "de", "ita" to "it", "jpn" to "ja", "kor" to "ko",
        "chi" to "zh", "zho" to "zh", "rus" to "ru", "pol" to "pl", "tur" to "tr"
    )
}
