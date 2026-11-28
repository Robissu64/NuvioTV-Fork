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

    /** Largest boost in the mix (0 when no speaker is above 0 dB). */
    val maxBoostDb: Int
        get() = maxOf(0, toArray().maxOrNull() ?: 0)

    /**
     * Gains actually sent to the decoder. With [preserveDynamics] the whole mix is
     * shifted down by its largest boost, so no speaker goes above 0 dB: the balance
     * between speakers is identical, the safety limiter never has anything to take
     * back (explosions keep every peak), and the overall level drops by
     * [maxBoostDb], which the user compensates on the soundbar volume.
     */
    fun outputGains(preserveDynamics: Boolean): IntArray {
        val gains = clamped().toArray()
        if (!preserveDynamics) return gains
        val shift = clamped().maxBoostDb
        return IntArray(gains.size) { (gains[it] - shift).coerceAtLeast(OUTPUT_MIN_DB) }
    }

    /** Compact description of the non-zero channels, e.g. "C +4 · LFE -6". */
    fun summary(labels: (SpeakerChannel) -> String): String =
        SpeakerChannel.values()
            .filter { this[it] != 0 }
            .joinToString(" · ") { "${labels(it)} ${formatDb(this[it])}" }

    companion object {
        const val MIN_DB = -12
        const val MAX_DB = 6
        /** Native floor (channel_gain.h kMinDb): -12 shifted down by up to 6 dB still fits. */
        const val OUTPUT_MIN_DB = -24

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
