@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.ui.components.PanelEyebrow
import com.nuvio.tv.ui.components.PanelActionRow
import com.nuvio.tv.ui.components.PlayerPanelRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.player.SpeakerChannel
import com.nuvio.tv.core.player.SpeakerMix
import com.nuvio.tv.core.player.SpeakerMixPreset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.util.languageCodeToName
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
internal fun AudioSelectionOverlay(
    visible: Boolean,
    tracks: List<TrackInfo>,
    selectedIndex: Int,
    audioDelayMs: Int,
    audioAmplificationDb: Int,
    isAmplificationAvailable: Boolean,
    centerMixLevelDb: Int,
    isCenterMixAvailable: Boolean,
    speakerMix: SpeakerMix,
    isSpeakerMixAvailable: Boolean,
    onSpeakerGainChange: (SpeakerChannel, Int) -> Unit,
    onSpeakerPresetApply: (SpeakerMixPreset) -> Unit,
    stereoUpmixEnabled: Boolean,
    speakerTestChannel: SpeakerChannel?,
    speakerTestNeedsRoute: Boolean,
    onSpeakerTestToggle: (SpeakerChannel?) -> Unit,
    onStereoUpmixChange: (Boolean) -> Unit,
    subwoofer: com.nuvio.tv.core.player.SubwooferSettings,
    onSubwooferChange: (com.nuvio.tv.core.player.SubwooferSettings) -> Unit,
    externalAudio: ExternalAudioUiState?,
    isExternalAudioAvailable: Boolean,
    onPickExternalAudio: () -> Unit,
    onExternalAudioOffsetChange: (Int) -> Unit,
    onRemoveExternalAudio: () -> Unit,
    persistAmplification: Boolean,
    onTrackSelected: (Int) -> Unit,
    onAudioDelayChange: (Int) -> Unit,
    onAmplificationChange: (Int) -> Unit,
    onCenterMixLevelChange: (Int) -> Unit,
    onPersistAmplificationChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tracksFocusRequester = remember { FocusRequester() }
    val mixerPresetFocusRequester = remember { FocusRequester() }
    val externalFocusRequester = remember { FocusRequester() }
    val delayMinusFocusRequester = remember { FocusRequester() }
    val delayPlusFocusRequester = remember { FocusRequester() }
    val ampMinusFocusRequester = remember { FocusRequester() }
    val ampPlusFocusRequester = remember { FocusRequester() }
    val centerMinusFocusRequester = remember { FocusRequester() }
    val centerPlusFocusRequester = remember { FocusRequester() }
    val persistFocusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val currentDelayMs = audioDelayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
    val canDecreaseDelay = currentDelayMs > AUDIO_DELAY_MIN_MS
    val canIncreaseDelay = currentDelayMs < AUDIO_DELAY_MAX_MS
    val currentDb = audioAmplificationDb.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
    val canDecreaseAmp = isAmplificationAvailable && currentDb > AUDIO_AMPLIFICATION_MIN_DB
    val canIncreaseAmp = isAmplificationAvailable && currentDb < AUDIO_AMPLIFICATION_MAX_DB
    val currentCenterMixDb = centerMixLevelDb.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
    val canDecreaseCenterMix = isCenterMixAvailable && currentCenterMixDb > CENTER_MIX_LEVEL_MIN_DB
    val canIncreaseCenterMix = isCenterMixAvailable && currentCenterMixDb < CENTER_MIX_LEVEL_MAX_DB

    var lastFocusedAudioIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingControlFocusTarget by rememberSaveable {
        mutableStateOf<AudioControlFocusTarget?>(null)
    }

    LaunchedEffect(visible, tracks, selectedIndex) {
        if (!visible) return@LaunchedEffect

        if (tracks.isNotEmpty()) {
            val selectedListIndex = tracks.indexOfFirst { it.index == selectedIndex }.takeIf { it >= 0 } ?: 0
            listState.scrollToItem(selectedListIndex)
            delay(120)
            runCatching { tracksFocusRequester.requestFocus() }
        } else {
            delay(120)
            val initialControlsFocusRequester = when {
                canDecreaseDelay -> delayMinusFocusRequester
                canIncreaseDelay -> delayPlusFocusRequester
                canDecreaseAmp -> ampMinusFocusRequester
                canIncreaseAmp -> ampPlusFocusRequester
                canDecreaseCenterMix -> centerMinusFocusRequester
                canIncreaseCenterMix -> centerPlusFocusRequester
                else -> persistFocusRequester
            }
            runCatching { initialControlsFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(visible, pendingControlFocusTarget, audioAmplificationDb, isAmplificationAvailable) {
        if (!visible) return@LaunchedEffect
        val target = pendingControlFocusTarget ?: return@LaunchedEffect
        val targetCanFocus = when (target) {
            AudioControlFocusTarget.DelayMinus -> canDecreaseDelay
            AudioControlFocusTarget.DelayPlus -> canIncreaseDelay
            AudioControlFocusTarget.AmpMinus -> canDecreaseAmp
            AudioControlFocusTarget.AmpPlus -> canIncreaseAmp
            AudioControlFocusTarget.CenterMinus -> canDecreaseCenterMix
            AudioControlFocusTarget.CenterPlus -> canIncreaseCenterMix
            AudioControlFocusTarget.Persist -> true
        }
        if (!targetCanFocus) return@LaunchedEffect
        val controlFocusRequester = when (target) {
            AudioControlFocusTarget.DelayMinus -> delayMinusFocusRequester
            AudioControlFocusTarget.DelayPlus -> delayPlusFocusRequester
            AudioControlFocusTarget.AmpMinus -> ampMinusFocusRequester
            AudioControlFocusTarget.AmpPlus -> ampPlusFocusRequester
            AudioControlFocusTarget.CenterMinus -> centerMinusFocusRequester
            AudioControlFocusTarget.CenterPlus -> centerPlusFocusRequester
            AudioControlFocusTarget.Persist -> persistFocusRequester
        }
        delay(80)
        controlFocusRequester.requestFocusAfterFrames(frames = 2)
        delay(200)
        runCatching { controlFocusRequester.requestFocus() }
        pendingControlFocusTarget = null
    }

    PlayerOverlayScaffold(
        visible = visible,
        onDismiss = onDismiss,
        modifier = modifier,
        captureKeys = false,
        contentPadding = PaddingValues(start = 44.dp, end = 44.dp, top = 28.dp, bottom = 28.dp)
    ) {
        var panelMode by remember { mutableStateOf(AudioPanelMode.Tracks) }
        // The mixer disappears when the route becomes ineligible (MPV, Bluetooth...).
        LaunchedEffect(isSpeakerMixAvailable) {
            if (!isSpeakerMixAvailable && panelMode == AudioPanelMode.Mixer) panelMode = AudioPanelMode.Tracks
        }
        LaunchedEffect(isExternalAudioAvailable) {
            if (!isExternalAudioAvailable && panelMode == AudioPanelMode.External) panelMode = AudioPanelMode.Tracks
        }
        val editorOpen = panelMode == AudioPanelMode.Adjustments

        LaunchedEffect(panelMode) {
            when (panelMode) {
                AudioPanelMode.Adjustments -> runCatching { delayMinusFocusRequester.requestFocus() }
                AudioPanelMode.Mixer -> runCatching { mixerPresetFocusRequester.requestFocus() }
                AudioPanelMode.External -> runCatching { externalFocusRequester.requestFocus() }
                AudioPanelMode.Tracks -> runCatching { tracksFocusRequester.requestFocus() }
            }
        }

        Column(
            modifier = Modifier
                .width(320.dp)
                .align(Alignment.BottomEnd)
                .heightIn(max = 620.dp)
                .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(20.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            PanelEyebrow(text = stringResource(R.string.audio_dialog_title))

            if (isSpeakerMixAvailable) {
                val context = LocalContext.current
                PanelActionRow(
                    label = if (panelMode == AudioPanelMode.Mixer) {
                        stringResource(R.string.panel_audio_back_to_tracks)
                    } else {
                        stringResource(R.string.audio_speaker_mixer_row, speakerMixStatus(context, speakerMix))
                    },
                    onClick = {
                        panelMode = if (panelMode == AudioPanelMode.Mixer) AudioPanelMode.Tracks else AudioPanelMode.Mixer
                    }
                )
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
            }

            PanelActionRow(
                label = if (editorOpen) {
                    stringResource(R.string.panel_audio_back_to_tracks)
                } else {
                    stringResource(R.string.panel_audio_adjustments)
                },
                onClick = {
                    panelMode = if (editorOpen) AudioPanelMode.Tracks else AudioPanelMode.Adjustments
                }
            )

            if (isExternalAudioAvailable) {
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                PanelActionRow(
                    label = if (panelMode == AudioPanelMode.External) {
                        stringResource(R.string.panel_audio_back_to_tracks)
                    } else {
                        stringResource(
                            R.string.audio_external_row,
                            stringResource(if (externalAudio != null) R.string.audio_speaker_on else R.string.audio_speaker_off)
                        )
                    },
                    onClick = {
                        panelMode = if (panelMode == AudioPanelMode.External) AudioPanelMode.Tracks else AudioPanelMode.External
                    }
                )
            }

            Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))

            if (panelMode == AudioPanelMode.External) {
                ExternalAudioContent(
                    state = externalAudio,
                    focusRequester = externalFocusRequester,
                    onPick = onPickExternalAudio,
                    onOffsetChange = onExternalAudioOffsetChange,
                    onRemove = onRemoveExternalAudio
                )
            } else if (panelMode == AudioPanelMode.Mixer) {
                SpeakerMixerContent(
                    mix = speakerMix,
                    stereoUpmix = stereoUpmixEnabled,
                    testChannel = speakerTestChannel,
                    testNeedsRoute = speakerTestNeedsRoute,
                    presetFocusRequester = mixerPresetFocusRequester,
                    onGainChange = onSpeakerGainChange,
                    onPresetApply = onSpeakerPresetApply,
                    onTestToggle = onSpeakerTestToggle,
                    onStereoUpmixChange = onStereoUpmixChange,
                    subwoofer = subwoofer,
                    onSubwooferChange = onSubwooferChange
                )
            } else if (editorOpen) {
                AudioControlsContent(
                    audioDelayMs = audioDelayMs,
                    audioAmplificationDb = audioAmplificationDb,
                    isAmplificationAvailable = isAmplificationAvailable,
                    centerMixLevelDb = centerMixLevelDb,
                    isCenterMixAvailable = isCenterMixAvailable,
                    persistAmplification = persistAmplification,
                    delayMinusFocusRequester = delayMinusFocusRequester,
                    delayPlusFocusRequester = delayPlusFocusRequester,
                    ampMinusFocusRequester = ampMinusFocusRequester,
                    ampPlusFocusRequester = ampPlusFocusRequester,
                    centerMinusFocusRequester = centerMinusFocusRequester,
                    centerPlusFocusRequester = centerPlusFocusRequester,
                    persistFocusRequester = persistFocusRequester,
                    leftFocusRequester = FocusRequester.Default,
                    onAudioDelayChange = onAudioDelayChange,
                    onAmplificationChange = { nextDb, focusTarget ->
                        pendingControlFocusTarget = focusTarget
                        onAmplificationChange(nextDb)
                    },
                    onCenterMixLevelChange = onCenterMixLevelChange,
                    onPersistAmplificationChange = onPersistAmplificationChange
                )
            } else {
                AudioTracksContent(
                    tracks = tracks,
                    selectedIndex = selectedIndex,
                    listState = listState,
                    initialFocusRequester = tracksFocusRequester,
                    rightFocusRequester = FocusRequester.Default,
                    onTrackFocused = { lastFocusedAudioIndex = it },
                    onTrackSelected = onTrackSelected
                )
            }
        }
    }
}

@Composable
private fun AudioTracksContent(
    tracks: List<TrackInfo>,
    selectedIndex: Int,
    listState: androidx.compose.foundation.lazy.LazyListState,
    initialFocusRequester: FocusRequester,
    rightFocusRequester: FocusRequester,
    onTrackFocused: (Int) -> Unit,
    onTrackSelected: (Int) -> Unit
) {
    if (tracks.isEmpty()) {
        Text(
            text = stringResource(R.string.audio_lang_default),
            style = MaterialTheme.typography.bodyLarge,
            color = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.padding(top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.md)
        )
        return
    }

    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.sm),
        modifier = Modifier
            .heightIn(max = 500.dp)
            .fillMaxWidth()
    ) {
        items(items = tracks, key = { track -> track.index }) { track ->
            AudioTrackCard(
                track = track,
                isSelected = track.index == selectedIndex,
                onFocused = { onTrackFocused(track.index) },
                onClick = { onTrackSelected(track.index) },
                rightFocusRequester = rightFocusRequester,
                focusRequester = if (
                    track.index == selectedIndex || (selectedIndex < 0 && track == tracks.firstOrNull())
                ) {
                    initialFocusRequester
                } else {
                    null
                }
            )
        }
    }
}

@Composable
private fun AudioTrackCard(
    track: TrackInfo,
    isSelected: Boolean,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    rightFocusRequester: FocusRequester,
    focusRequester: FocusRequester?
) {
    val languageLine = track.language
        ?.takeIf { it.isNotBlank() && it != "und" }
        ?.let { languageCodeToName(it) }
    val metadata = listOfNotNull(
        track.codec,
        track.channelCount?.let { "$it ch" },
        track.sampleRate?.let { "${it / 1000} kHz" }
    ).joinToString(" · ")
    val externalTag = if (track.isExternal) stringResource(R.string.audio_external_track_tag) else null
    val subtitle = listOfNotNull(
        externalTag,
        languageLine,
        metadata.ifBlank { null }
    ).joinToString(" · ").ifBlank { null }

    PlayerPanelRow(
        title = track.name,
        subtitle = subtitle,
        selected = isSelected,
        onClick = onClick,
        onFocused = onFocused,
        focusRequester = focusRequester,
        modifier = Modifier.focusProperties { right = rightFocusRequester }
    )
}

@Composable
private fun AudioControlsContent(
    audioDelayMs: Int,
    audioAmplificationDb: Int,
    isAmplificationAvailable: Boolean,
    centerMixLevelDb: Int,
    isCenterMixAvailable: Boolean,
    persistAmplification: Boolean,
    delayMinusFocusRequester: FocusRequester,
    delayPlusFocusRequester: FocusRequester,
    ampMinusFocusRequester: FocusRequester,
    ampPlusFocusRequester: FocusRequester,
    centerMinusFocusRequester: FocusRequester,
    centerPlusFocusRequester: FocusRequester,
    persistFocusRequester: FocusRequester,
    leftFocusRequester: FocusRequester,
    onAudioDelayChange: (Int) -> Unit,
    onAmplificationChange: (Int, AudioControlFocusTarget) -> Unit,
    onCenterMixLevelChange: (Int) -> Unit,
    onPersistAmplificationChange: (Boolean) -> Unit
) {
    val currentDelayMs = audioDelayMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
    val canDecreaseDelay = currentDelayMs > AUDIO_DELAY_MIN_MS
    val canIncreaseDelay = currentDelayMs < AUDIO_DELAY_MAX_MS
    val currentDb = audioAmplificationDb.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
    val canDecreaseAmp = isAmplificationAvailable && currentDb > AUDIO_AMPLIFICATION_MIN_DB
    val canIncreaseAmp = isAmplificationAvailable && currentDb < AUDIO_AMPLIFICATION_MAX_DB
    val currentCenterMixDb = centerMixLevelDb.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
    val canDecreaseCenterMix = isCenterMixAvailable && currentCenterMixDb > CENTER_MIX_LEVEL_MIN_DB
    val canIncreaseCenterMix = isCenterMixAvailable && currentCenterMixDb < CENTER_MIX_LEVEL_MAX_DB

    val firstDelayFocusRequester = if (canDecreaseDelay) {
        delayMinusFocusRequester
    } else {
        delayPlusFocusRequester
    }
    val firstAmpFocusRequester = when {
        canDecreaseAmp -> ampMinusFocusRequester
        canIncreaseAmp -> ampPlusFocusRequester
        canDecreaseCenterMix -> centerMinusFocusRequester
        canIncreaseCenterMix -> centerPlusFocusRequester
        else -> persistFocusRequester
    }
    val firstCenterFocusRequester = when {
        canDecreaseCenterMix -> centerMinusFocusRequester
        canIncreaseCenterMix -> centerPlusFocusRequester
        else -> persistFocusRequester
    }
    val persistUpFocusRequester = when {
        canDecreaseCenterMix -> centerMinusFocusRequester
        canIncreaseCenterMix -> centerPlusFocusRequester
        canDecreaseAmp -> ampMinusFocusRequester
        canIncreaseAmp -> ampPlusFocusRequester
        canDecreaseDelay -> delayMinusFocusRequester
        else -> delayPlusFocusRequester
    }
    val delayPlusLeftFocusRequester = if (canDecreaseDelay) {
        delayMinusFocusRequester
    } else {
        leftFocusRequester
    }
    val ampPlusLeftFocusRequester = if (canDecreaseAmp) {
        ampMinusFocusRequester
    } else {
        leftFocusRequester
    }
    val centerPlusLeftFocusRequester = if (canDecreaseCenterMix) {
        centerMinusFocusRequester
    } else {
        leftFocusRequester
    }
    val persistLeftFocusRequester = when {
        canIncreaseCenterMix -> centerPlusFocusRequester
        canDecreaseCenterMix -> centerMinusFocusRequester
        canIncreaseAmp -> ampPlusFocusRequester
        canDecreaseAmp -> ampMinusFocusRequester
        else -> leftFocusRequester
    }
    val centerHelperText = if (isCenterMixAvailable) {
        stringResource(R.string.audio_center_mix_help)
    } else {
        stringResource(R.string.audio_center_mix_unavailable)
    }

    val amplificationHelperText = when {
        !isAmplificationAvailable -> stringResource(R.string.audio_mix_unavailable)
        persistAmplification -> stringResource(
            R.string.audio_mix_range_saved,
            AUDIO_AMPLIFICATION_MIN_DB,
            AUDIO_AMPLIFICATION_MAX_DB
        )
        else -> stringResource(
            R.string.audio_mix_range,
            AUDIO_AMPLIFICATION_MIN_DB,
            AUDIO_AMPLIFICATION_MAX_DB
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NuvioTheme.spacing.xs, bottom = NuvioTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AdjustmentSection(
            title = stringResource(R.string.audio_delay_label),
            valueText = formatAudioDelay(currentDelayMs),
            helperText = stringResource(
                R.string.audio_delay_range,
                AUDIO_DELAY_MIN_MS / 1000f,
                AUDIO_DELAY_MAX_MS / 1000f
            ),
            canDecrease = canDecreaseDelay,
            canIncrease = canIncreaseDelay,
            minusFocusRequester = delayMinusFocusRequester,
            plusFocusRequester = delayPlusFocusRequester,
            minusLeftFocusRequester = leftFocusRequester,
            plusLeftFocusRequester = delayPlusLeftFocusRequester,
            upFocusRequester = null,
            downFocusRequester = firstAmpFocusRequester,
            onDecrease = {
                val nextDelayMs = currentDelayMs - AUDIO_DELAY_STEP_MS
                onAudioDelayChange(nextDelayMs)
                if (nextDelayMs <= AUDIO_DELAY_MIN_MS && canIncreaseDelay) {
                    runCatching { delayPlusFocusRequester.requestFocus() }
                }
            },
            onIncrease = {
                val nextDelayMs = currentDelayMs + AUDIO_DELAY_STEP_MS
                onAudioDelayChange(nextDelayMs)
                if (nextDelayMs >= AUDIO_DELAY_MAX_MS && canDecreaseDelay) {
                    runCatching { delayMinusFocusRequester.requestFocus() }
                }
            }
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AdjustmentSection(
                title = stringResource(R.string.audio_mix_label),
                valueText = stringResource(R.string.audio_mix_value_db, currentDb),
                helperText = amplificationHelperText,
                canDecrease = canDecreaseAmp,
                canIncrease = canIncreaseAmp,
                minusFocusRequester = ampMinusFocusRequester,
                plusFocusRequester = ampPlusFocusRequester,
                minusLeftFocusRequester = leftFocusRequester,
                plusLeftFocusRequester = ampPlusLeftFocusRequester,
                upFocusRequester = firstDelayFocusRequester,
                downFocusRequester = firstCenterFocusRequester,
                onDecrease = {
                    val nextDb = currentDb - 1
                    val target = if (nextDb <= AUDIO_AMPLIFICATION_MIN_DB && canIncreaseAmp) {
                        AudioControlFocusTarget.AmpPlus
                    } else {
                        AudioControlFocusTarget.AmpMinus
                    }
                    onAmplificationChange(nextDb, target)
                    if (nextDb <= AUDIO_AMPLIFICATION_MIN_DB && canIncreaseAmp) {
                        runCatching { ampPlusFocusRequester.requestFocus() }
                    }
                },
                onIncrease = {
                    val nextDb = currentDb + 1
                    val target = if (nextDb >= AUDIO_AMPLIFICATION_MAX_DB && canDecreaseAmp) {
                        AudioControlFocusTarget.AmpMinus
                    } else {
                        AudioControlFocusTarget.AmpPlus
                    }
                    onAmplificationChange(nextDb, target)
                    if (nextDb >= AUDIO_AMPLIFICATION_MAX_DB && canDecreaseAmp) {
                        runCatching { ampMinusFocusRequester.requestFocus() }
                    }
                }
            )

            AdjustmentSection(
                title = stringResource(R.string.audio_center_mix_label),
                valueText = stringResource(R.string.audio_center_mix_value_db, currentCenterMixDb),
                helperText = centerHelperText,
                canDecrease = canDecreaseCenterMix,
                canIncrease = canIncreaseCenterMix,
                minusFocusRequester = centerMinusFocusRequester,
                plusFocusRequester = centerPlusFocusRequester,
                minusLeftFocusRequester = leftFocusRequester,
                plusLeftFocusRequester = centerPlusLeftFocusRequester,
                upFocusRequester = firstAmpFocusRequester,
                downFocusRequester = persistFocusRequester,
                onDecrease = {
                    val nextDb = currentCenterMixDb - 1
                    onCenterMixLevelChange(nextDb)
                    if (nextDb <= CENTER_MIX_LEVEL_MIN_DB && canIncreaseCenterMix) {
                        runCatching { centerPlusFocusRequester.requestFocus() }
                    }
                },
                onIncrease = {
                    val nextDb = currentCenterMixDb + 1
                    onCenterMixLevelChange(nextDb)
                    if (nextDb >= CENTER_MIX_LEVEL_MAX_DB && canDecreaseCenterMix) {
                        runCatching { centerMinusFocusRequester.requestFocus() }
                    }
                }
            )

            Card(
                onClick = { onPersistAmplificationChange(!persistAmplification) },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(persistFocusRequester)
                    .focusProperties {
                        left = persistLeftFocusRequester
                        up = persistUpFocusRequester
                    },
                colors = CardDefaults.colors(
                    containerColor = if (persistAmplification) Color.White.copy(alpha = 0.16f) else Color.Transparent,
                    focusedContainerColor = if (persistAmplification) Color.White.copy(alpha = 0.16f) else Color.Transparent
                ),
                shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
                border = CardDefaults.border(
                    border = Border(
                        border = BorderStroke(NuvioTheme.spacing.xxs, Color.Transparent),
                        shape = RoundedCornerShape(NuvioTheme.radii.md)
                    ),
                    focusedBorder = Border(
                        border = BorderStroke(NuvioTheme.spacing.xxs, Color.White),
                        shape = RoundedCornerShape(NuvioTheme.radii.md)
                    )
                ),
                scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
            ) {
                Text(
                    text = if (persistAmplification) {
                        stringResource(R.string.audio_mix_persist_on)
                    } else {
                        stringResource(R.string.audio_mix_persist_off)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (persistAmplification) Color.White else Color.White,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                )
            }
        }
    }
}

@Composable
private fun AdjustmentSection(
    title: String,
    valueText: String,
    helperText: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    minusFocusRequester: FocusRequester,
    plusFocusRequester: FocusRequester,
    minusLeftFocusRequester: FocusRequester,
    plusLeftFocusRequester: FocusRequester,
    upFocusRequester: FocusRequester?,
    downFocusRequester: FocusRequester?,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.92f)
        )

        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StepCard(
                icon = Icons.Default.Remove,
                enabled = canDecrease,
                focusRequester = minusFocusRequester,
                leftFocusRequester = minusLeftFocusRequester,
                rightFocusRequester = if (canIncrease) plusFocusRequester else FocusRequester.Default,
                upFocusRequester = upFocusRequester,
                downFocusRequester = downFocusRequester,
                onClick = onDecrease
            )
            StepCard(
                icon = Icons.Default.Add,
                enabled = canIncrease,
                focusRequester = plusFocusRequester,
                leftFocusRequester = plusLeftFocusRequester,
                upFocusRequester = upFocusRequester,
                downFocusRequester = downFocusRequester,
                onClick = onIncrease
            )
        }

        Text(
            text = helperText,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.66f)
        )
    }
}

@Composable
private fun StepCard(
    icon: ImageVector,
    enabled: Boolean,
    focusRequester: FocusRequester,
    leftFocusRequester: FocusRequester,
    rightFocusRequester: FocusRequester = FocusRequester.Default,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    onClick: () -> Unit
) {
    Card(
        onClick = {
            if (enabled) {
                onClick()
            }
        },
        modifier = Modifier
            .width(NuvioTheme.spacing.huge)
            .focusRequester(focusRequester)
            .focusProperties {
                canFocus = enabled
                left = leftFocusRequester
                right = rightFocusRequester
                upFocusRequester?.let { up = it }
                downFocusRequester?.let { down = it }
            },
        colors = CardDefaults.colors(
            containerColor = if (enabled) Color.Transparent else Color.White.copy(alpha = 0.06f),
            focusedContainerColor = if (enabled) Color.Transparent else Color.White.copy(alpha = 0.06f)
        ),
        shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        border = CardDefaults.border(
            border = Border(
                border = BorderStroke(NuvioTheme.spacing.xxs, if (enabled) Color.White.copy(alpha = 0.18f) else Color.Transparent),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            ),
            focusedBorder = Border(
                border = BorderStroke(NuvioTheme.spacing.xxs, if (enabled) Color.White else Color.Transparent),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) Color.White else Color.White.copy(alpha = 0.35f)
            )
        }
    }
}

private enum class AudioPanelMode { Tracks, Adjustments, Mixer, External }

@Composable
private fun ExternalAudioContent(
    state: ExternalAudioUiState?,
    focusRequester: FocusRequester,
    onPick: () -> Unit,
    onOffsetChange: (Int) -> Unit,
    onRemove: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(top = NuvioTheme.spacing.xs, bottom = NuvioTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (state == null) {
            Text(
                text = stringResource(R.string.audio_external_hint_empty),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.75f)
            )
            PanelActionRow(
                label = stringResource(R.string.audio_external_pick),
                onClick = onPick,
                focusRequester = focusRequester
            )
            return@Column
        }
        Text(
            text = stringResource(R.string.audio_external_source, state.sourceName),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White,
            maxLines = 3
        )
        val check = state.durationCheck
        Text(
            text = when {
                !state.ready -> stringResource(R.string.audio_external_loading)
                check is com.nuvio.tv.core.player.ExternalAudioSync.DurationCheck.Match ->
                    stringResource(R.string.audio_external_check_match)
                check is com.nuvio.tv.core.player.ExternalAudioSync.DurationCheck.SpeedMismatch ->
                    stringResource(R.string.audio_external_check_speed)
                check is com.nuvio.tv.core.player.ExternalAudioSync.DurationCheck.LengthMismatch ->
                    stringResource(
                        R.string.audio_external_check_length,
                        com.nuvio.tv.core.player.ExternalAudioSync.formatDifference(check.diffMs)
                    )
                else -> stringResource(R.string.audio_external_check_unknown)
            },
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.8f)
        )
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = stringResource(
                    R.string.audio_external_sync,
                    com.nuvio.tv.core.player.ExternalAudioSync.formatOffset(state.offsetMs)
                ),
                style = MaterialTheme.typography.titleSmall,
                color = Color.White
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                com.nuvio.tv.core.player.ExternalAudioSync.OFFSET_STEPS_MS.forEachIndexed { index, step ->
                    TextStepCard(
                        label = externalStepLabel(step),
                        onClick = { onOffsetChange(step) },
                        modifier = Modifier
                            .weight(1f)
                            .then(if (index == 0) Modifier.focusRequester(focusRequester) else Modifier)
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.audio_external_sync_hint),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.66f)
        )
        PanelActionRow(
            label = stringResource(R.string.audio_external_change),
            onClick = onPick
        )
        PanelActionRow(
            label = stringResource(R.string.audio_external_remove),
            onClick = onRemove
        )
    }
}

private fun externalStepLabel(stepMs: Int): String {
    val seconds = stepMs / 1000.0
    return if (stepMs % 1000 == 0) {
        String.format(Locale.US, "%+ds", stepMs / 1000)
    } else {
        String.format(Locale.US, "%+.1f", seconds)
    }
}

@Composable
private fun TextStepCard(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        onClick = onClick,
        modifier = modifier,
        colors = CardDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = Color.White.copy(alpha = 0.12f)
        ),
        shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        border = CardDefaults.border(
            border = Border(
                border = BorderStroke(NuvioTheme.spacing.xxs, Color.White.copy(alpha = 0.18f)),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            ),
            focusedBorder = Border(
                border = BorderStroke(NuvioTheme.spacing.xxs, Color.White),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White
            )
        }
    }
}

@Composable
private fun SpeakerMixerContent(
    mix: SpeakerMix,
    stereoUpmix: Boolean,
    testChannel: SpeakerChannel?,
    testNeedsRoute: Boolean,
    presetFocusRequester: FocusRequester,
    onGainChange: (SpeakerChannel, Int) -> Unit,
    onPresetApply: (SpeakerMixPreset) -> Unit,
    onTestToggle: (SpeakerChannel?) -> Unit,
    onStereoUpmixChange: (Boolean) -> Unit,
    subwoofer: com.nuvio.tv.core.player.SubwooferSettings,
    onSubwooferChange: (com.nuvio.tv.core.player.SubwooferSettings) -> Unit
) {
    // The test tone never outlives the mixer view (mode change or overlay closed).
    val latestOnTestToggle by rememberUpdatedState(onTestToggle)
    DisposableEffect(Unit) {
        onDispose { latestOnTestToggle(null) }
    }
    val onLabel = stringResource(R.string.audio_speaker_on)
    val offLabel = stringResource(R.string.audio_speaker_off)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(top = NuvioTheme.spacing.xs, bottom = NuvioTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        PanelActionRow(
            label = stringResource(R.string.audio_speaker_preset, stringResource(speakerPresetNameRes(mix.preset))),
            onClick = { onPresetApply(SpeakerMixPreset.after(mix)) },
            focusRequester = presetFocusRequester
        )
        PanelActionRow(
            label = stringResource(R.string.audio_stereo_upmix, if (stereoUpmix) onLabel else offLabel),
            onClick = { onStereoUpmixChange(!stereoUpmix) }
        )
        PanelActionRow(
            label = stringResource(R.string.audio_sub_redirect, subwooferRedirectLabel(subwoofer, offLabel)),
            onClick = { onSubwooferChange(subwoofer.nextRedirect()) }
        )
        PanelActionRow(
            label = stringResource(R.string.audio_sub_boost, subwooferBoostLabel(subwoofer, offLabel)),
            onClick = { onSubwooferChange(subwoofer.nextBoost()) }
        )
        PanelActionRow(
            label = stringResource(R.string.audio_sub_harmonics, subwooferHarmonicsLabel(subwoofer, offLabel)),
            onClick = { onSubwooferChange(subwoofer.nextHarmonics()) }
        )
        for (channel in SpeakerChannel.values()) {
            val db = mix[channel]
            val testing = testChannel == channel
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(speakerNameRes(channel)),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.85f)
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = SpeakerMix.formatDb(db),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (db == 0) Color.White.copy(alpha = 0.7f) else Color.White
                        )
                    }
                }
                MixerStepCard(
                    icon = Icons.Default.GraphicEq,
                    enabled = true,
                    active = testing,
                    contentDescription = stringResource(R.string.audio_speaker_test_cd),
                    onClick = { onTestToggle(channel) }
                )
                MixerStepCard(
                    icon = Icons.Default.Remove,
                    enabled = db > SpeakerMix.MIN_DB,
                    onClick = { onGainChange(channel, db - 1) }
                )
                MixerStepCard(
                    icon = Icons.Default.Add,
                    enabled = db < SpeakerMix.MAX_DB,
                    onClick = { onGainChange(channel, db + 1) }
                )
            }
        }
        val status = when {
            testChannel != null -> stringResource(
                R.string.audio_speaker_test_playing, stringResource(speakerNameRes(testChannel))
            )
            testNeedsRoute -> stringResource(R.string.audio_speaker_test_needs_route)
            else -> null
        }
        if (status != null) {
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White
            )
        }
        Text(
            text = stringResource(R.string.audio_speaker_mixer_hint),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.66f)
        )
    }
}

/** Like StepCard, but stays focusable at the limit so D-pad focus never jumps away. */
@Composable
private fun MixerStepCard(
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    active: Boolean = false,
    contentDescription: String? = null
) {
    val activeFill = if (active) Color.White.copy(alpha = 0.28f) else Color.Transparent
    Card(
        onClick = { if (enabled) onClick() },
        modifier = Modifier.width(NuvioTheme.spacing.huge),
        colors = CardDefaults.colors(
            containerColor = activeFill,
            focusedContainerColor = activeFill
        ),
        shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        border = CardDefaults.border(
            border = Border(
                border = BorderStroke(NuvioTheme.spacing.xxs, Color.White.copy(alpha = if (enabled) 0.18f else 0.06f)),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            ),
            focusedBorder = Border(
                border = BorderStroke(NuvioTheme.spacing.xxs, Color.White.copy(alpha = if (enabled) 1f else 0.4f)),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) Color.White else Color.White.copy(alpha = 0.3f)
            )
        }
    }
}

private enum class AudioControlFocusTarget {
    DelayMinus,
    DelayPlus,
    AmpMinus,
    AmpPlus,
    CenterMinus,
    CenterPlus,
    Persist
}

private fun formatAudioDelay(delayMs: Int): String {
    return if (delayMs == 0) {
        String.format(Locale.US, "%.3fs", 0f)
    } else {
        String.format(Locale.US, "%+.3fs", delayMs / 1000f)
    }
}
