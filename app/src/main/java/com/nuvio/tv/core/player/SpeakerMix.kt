package com.nuvio.tv.core.player

/** The six speakers of the 5.1 mixer, in the order shared with the native layer. */
enum class SpeakerChannel {
    FRONT_LEFT,
    FRONT_RIGHT,
    CENTER,
    LFE,
    SURROUND_LEFT,
    SURROUND_RIGHT
}

/**
 * Per-speaker gains in dB for the AC-3 5.1 transcode path.
 * Range [MIN_DB, MAX_DB]; all zero means "untouched" and keeps normal passthrough.
 */
data class SpeakerMix(
    val frontLeft: Int = 0,
    val frontRight: Int = 0,
    val center: Int = 0,
    val lfe: Int = 0,
    val surroundLeft: Int = 0,
    val surroundRight: Int = 0
) {
    val isNeutral: Boolean
        get() = frontLeft == 0 && frontRight == 0 && center == 0 &&
            lfe == 0 && surroundLeft == 0 && surroundRight == 0

    /** Matching preset, or null for a custom mix. */
    val preset: SpeakerMixPreset?
        get() = SpeakerMixPreset.values().firstOrNull { it.mix == this }

    operator fun get(channel: SpeakerChannel): Int = when (channel) {
        SpeakerChannel.FRONT_LEFT -> frontLeft
        SpeakerChannel.FRONT_RIGHT -> frontRight
        SpeakerChannel.CENTER -> center
        SpeakerChannel.LFE -> lfe
        SpeakerChannel.SURROUND_LEFT -> surroundLeft
        SpeakerChannel.SURROUND_RIGHT -> surroundRight
    }

    fun with(channel: SpeakerChannel, db: Int): SpeakerMix {
        val value = clampDb(db)
        return when (channel) {
            SpeakerChannel.FRONT_LEFT -> copy(frontLeft = value)
            SpeakerChannel.FRONT_RIGHT -> copy(frontRight = value)
            SpeakerChannel.CENTER -> copy(center = value)
            SpeakerChannel.LFE -> copy(lfe = value)
            SpeakerChannel.SURROUND_LEFT -> copy(surroundLeft = value)
            SpeakerChannel.SURROUND_RIGHT -> copy(surroundRight = value)
        }
    }

    fun clamped(): SpeakerMix = SpeakerMix(
        clampDb(frontLeft), clampDb(frontRight), clampDb(center),
        clampDb(lfe), clampDb(surroundLeft), clampDb(surroundRight)
    )

    /** Order FL, FR, FC, LFE, SL, SR: must match FfmpegAudioDecoder / channel_gain.h. */
    fun toArray(): IntArray = intArrayOf(frontLeft, frontRight, center, lfe, surroundLeft, surroundRight)

    /** Compact description of the non-zero channels, e.g. "C +4 · LFE -6". */
    fun summary(labels: (SpeakerChannel) -> String): String =
        SpeakerChannel.values()
            .filter { this[it] != 0 }
            .joinToString(" · ") { "${labels(it)} ${formatDb(this[it])}" }

    companion object {
        const val MIN_DB = -12
        const val MAX_DB = 6

        fun clampDb(db: Int): Int = db.coerceIn(MIN_DB, MAX_DB)

        fun formatDb(db: Int): String = if (db == 0) "0 dB" else String.format(java.util.Locale.ROOT, "%+d dB", db)
    }
}

/** Ready-made mixes. Cycling goes ORIGINAL → DIALOGUE → NIGHT → CINEMA → ORIGINAL. */
enum class SpeakerMixPreset(val mix: SpeakerMix) {
    /** Untouched: normal passthrough. */
    ORIGINAL(SpeakerMix()),
    /** Clearer voices: the V1.1–V1.4 default centre boost. */
    DIALOGUE(SpeakerMix(center = 4)),
    /** Low volume at night: voices forward, bass and surround effects tamed. */
    NIGHT(SpeakerMix(frontLeft = -3, frontRight = -3, center = 3, lfe = -8, surroundLeft = -4, surroundRight = -4)),
    /** More immersion: a little more bass and surround. */
    CINEMA(SpeakerMix(center = 2, lfe = 3, surroundLeft = 2, surroundRight = 2));

    fun next(): SpeakerMixPreset = values()[(ordinal + 1) % values().size]

    companion object {
        /** Preset that follows the current mix (a custom mix starts the cycle again). */
        fun after(mix: SpeakerMix): SpeakerMixPreset = mix.preset?.next() ?: ORIGINAL
    }
}

/**
 * V1.7 subwoofer management on the AC-3 route (see bass_manager.h).
 * [redirectHz]: bass below it moves from the five main speakers to the subwoofer (0 = off).
 * [boostDb]: sub-bass shelf on the subwoofer channel (0 = off).
 * [harmonics]: harmonic bass level, 0 off, 1 soft, 2 medium, 3 strong (V1.7.2).
 */
data class SubwooferSettings(val redirectHz: Int = 0, val boostDb: Int = 0, val harmonics: Int = 0) {
    val isActive: Boolean
        get() = clamped().let { it.redirectHz > 0 || it.boostDb > 0 || it.harmonics > 0 }

    fun clamped(): SubwooferSettings =
        SubwooferSettings(clampRedirect(redirectHz), clampBoost(boostDb), clampHarmonics(harmonics))

    fun nextHarmonics(): SubwooferSettings = copy(harmonics = (clampHarmonics(harmonics) + 1) % (MAX_HARMONICS + 1))

    fun nextRedirect(): SubwooferSettings = copy(redirectHz = next(REDIRECT_CHOICES_HZ, clampRedirect(redirectHz)))

    fun nextBoost(): SubwooferSettings = copy(boostDb = next(BOOST_CHOICES_DB, clampBoost(boostDb)))

    companion object {
        val REDIRECT_CHOICES_HZ = listOf(0, 80, 100, 120)
        val BOOST_CHOICES_DB = listOf(0, 3, 6, 9)
        const val MAX_HARMONICS = 3

        fun clampHarmonics(level: Int): Int = level.coerceIn(0, MAX_HARMONICS)

        fun clampRedirect(hz: Int): Int = if (hz in REDIRECT_CHOICES_HZ) hz else 0

        fun clampBoost(db: Int): Int = BOOST_CHOICES_DB.lastOrNull { it <= db } ?: 0

        private fun next(choices: List<Int>, current: Int): Int =
            choices[(choices.indexOf(current).coerceAtLeast(0) + 1) % choices.size]
    }
}
