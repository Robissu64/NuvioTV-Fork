package com.nuvio.tv.ui.screens.player

import android.content.Context
import androidx.annotation.StringRes
import com.nuvio.tv.R
import com.nuvio.tv.core.player.SpeakerChannel
import com.nuvio.tv.core.player.SpeakerMix
import com.nuvio.tv.core.player.SpeakerMixPreset

@StringRes
internal fun speakerNameRes(channel: SpeakerChannel): Int = when (channel) {
    SpeakerChannel.FRONT_LEFT -> R.string.audio_speaker_front_left
    SpeakerChannel.FRONT_RIGHT -> R.string.audio_speaker_front_right
    SpeakerChannel.CENTER -> R.string.audio_speaker_center
    SpeakerChannel.LFE -> R.string.audio_speaker_lfe
    SpeakerChannel.SURROUND_LEFT -> R.string.audio_speaker_surround_left
    SpeakerChannel.SURROUND_RIGHT -> R.string.audio_speaker_surround_right
}

@StringRes
internal fun speakerShortLabelRes(channel: SpeakerChannel): Int = when (channel) {
    SpeakerChannel.FRONT_LEFT -> R.string.audio_speaker_short_front_left
    SpeakerChannel.FRONT_RIGHT -> R.string.audio_speaker_short_front_right
    SpeakerChannel.CENTER -> R.string.audio_speaker_short_center
    SpeakerChannel.LFE -> R.string.audio_speaker_short_lfe
    SpeakerChannel.SURROUND_LEFT -> R.string.audio_speaker_short_surround_left
    SpeakerChannel.SURROUND_RIGHT -> R.string.audio_speaker_short_surround_right
}

internal fun speakerShortLabel(context: Context, channel: SpeakerChannel): String =
    context.getString(speakerShortLabelRes(channel))

/** Preset name, or "Custom" for a mix that matches no preset. */
@StringRes
internal fun speakerPresetNameRes(preset: SpeakerMixPreset?): Int = when (preset) {
    SpeakerMixPreset.ORIGINAL -> R.string.audio_speaker_preset_original
    SpeakerMixPreset.DIALOGUE -> R.string.audio_speaker_preset_dialogue
    SpeakerMixPreset.NIGHT -> R.string.audio_speaker_preset_night
    SpeakerMixPreset.CINEMA -> R.string.audio_speaker_preset_cinema
    null -> R.string.audio_speaker_preset_custom
}

/** Short status for a row: preset name, or the changed channels for a custom mix. */
internal fun speakerMixStatus(context: Context, mix: SpeakerMix): String {
    val preset = mix.preset
    return if (preset != null) {
        context.getString(speakerPresetNameRes(preset))
    } else {
        mix.summary { speakerShortLabel(context, it) }
    }
}

@androidx.compose.runtime.Composable
internal fun subwooferRedirectLabel(settings: com.nuvio.tv.core.player.SubwooferSettings, offLabel: String): String {
    val hz = settings.clamped().redirectHz
    return if (hz == 0) offLabel else androidx.compose.ui.res.stringResource(com.nuvio.tv.R.string.audio_sub_redirect_value, hz)
}

@androidx.compose.runtime.Composable
internal fun subwooferBoostLabel(settings: com.nuvio.tv.core.player.SubwooferSettings, offLabel: String): String {
    val db = settings.clamped().boostDb
    return if (db == 0) offLabel else androidx.compose.ui.res.stringResource(com.nuvio.tv.R.string.audio_sub_boost_value, db)
}

@androidx.compose.runtime.Composable
internal fun subwooferHarmonicsLabel(settings: com.nuvio.tv.core.player.SubwooferSettings, offLabel: String): String =
    when (settings.clamped().harmonics) {
        1 -> androidx.compose.ui.res.stringResource(com.nuvio.tv.R.string.audio_sub_harmonics_soft)
        2 -> androidx.compose.ui.res.stringResource(com.nuvio.tv.R.string.audio_sub_harmonics_medium)
        3 -> androidx.compose.ui.res.stringResource(com.nuvio.tv.R.string.audio_sub_harmonics_strong)
        else -> offLabel
    }
