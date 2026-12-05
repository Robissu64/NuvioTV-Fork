@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Translate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.subtitles.search.SubtitleLanguageCodes
import com.nuvio.tv.core.subtitles.search.SubtitleMediaKind
import com.nuvio.tv.core.subtitles.search.SubtitleProviderIds
import com.nuvio.tv.core.subtitles.search.SubtitleSearchQuery
import com.nuvio.tv.core.subtitles.search.SubtitleSearchResult
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.components.PanelActionRow
import com.nuvio.tv.ui.components.PanelEyebrow
import com.nuvio.tv.ui.components.PlayerPanelRow
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.screens.settings.SettingsDialogActionButton
import com.nuvio.tv.ui.screens.settings.SettingsDialogActionRow
import com.nuvio.tv.ui.screens.settings.SubtitleSourcesPhoneSetupOverlay
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay
import java.util.Locale

private sealed interface SearchListRow {
    val key: String

    data class Header(val language: String, val label: String) : SearchListRow {
        override val key: String = "header:$language"
    }

    data class Result(val result: SubtitleSearchResult) : SearchListRow {
        override val key: String = "result:${result.searchResultKey()}"
    }

    data class Error(val resultKey: String, val message: String) : SearchListRow {
        override val key: String = "error:$resultKey"
    }

    data class Message(val text: String) : SearchListRow {
        override val key: String = "message"
    }

    data class LanguageToggle(val showAll: Boolean, val hiddenCount: Int) : SearchListRow {
        override val key: String = "toggle"
    }
}

/**
 * V1.9 online subtitle search, opened from the subtitle panel. Draws in its own window
 * (like the storage browser) so the player's top-level key handler never steals Back:
 * Back returns to the subtitle panel. State lives in the controller
 * ([PlayerUiState.subtitleSearch]); downloads run in the controller scope and keep
 * running if the panel is closed.
 */
@Composable
internal fun SubtitleSearchPanel(
    state: SubtitleSearchUiState,
    onEvent: (PlayerEvent) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val locale: Locale = remember(context) {
        context.resources.configuration.locales.takeIf { it.size() > 0 }?.get(0) ?: Locale.getDefault()
    }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnEvent by rememberUpdatedState(onEvent)

    var showSourcesSetup by remember { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showAllLanguages by remember { mutableStateOf(false) }
    var userNavigated by remember { mutableStateOf(false) }
    var focusedFirstResult by remember { mutableStateOf(false) }
    var panelHasFocus by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { currentOnEvent(PlayerEvent.OnOpenSubtitleSearch()) }

    val languages = state.query?.languages.orEmpty()
    val noPreferredText = stringResource(R.string.subtitle_panel_search_no_preferred)
    val rows = remember(state.results, state.errorResultKey, state.errorMessage, showAllLanguages, languages, state.isSearching, state.hasSearched) {
        buildSearchRows(
            results = state.results,
            languages = languages,
            showAll = showAllLanguages,
            errorResultKey = state.errorResultKey,
            errorMessage = state.errorMessage,
            noPreferredText = noPreferredText,
            locale = locale
        )
    }
    val visibleResults = rows.filterIsInstance<SearchListRow.Result>()
    val firstResultKey = visibleResults.firstOrNull()?.key
    val showsOpenSubtitlesResults = visibleResults.any {
        it.result.providerId == SubtitleProviderIds.OPENSUBTITLES ||
            it.result.providerId == SubtitleProviderIds.OPENSUBTITLES_V3
    }
    val preferredLanguageName = languages.firstOrNull()
        ?.takeIf { it != "en" || languages.size == 1 }
        ?.let { SubtitleLanguageCodes.displayName(it, locale) }
        ?: SubtitleLanguageCodes.displayName(languages.firstOrNull() ?: "en", locale)

    val editFocusRequester = remember { FocusRequester() }
    val firstResultFocusRequester = remember { FocusRequester() }
    val toggleFocusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()

    // Initial focus: "Edit search" while results load, then the best result once (unless
    // the user already moved, so progressive results never yank focus away).
    LaunchedEffect(Unit) {
        delay(150)
        if (!focusedFirstResult) runCatching { editFocusRequester.requestFocus() }
    }
    LaunchedEffect(firstResultKey) {
        if (firstResultKey == null || focusedFirstResult || userNavigated) return@LaunchedEffect
        delay(120)
        runCatching { listState.scrollToItem(0) }
        delay(48)
        if (runCatching { firstResultFocusRequester.requestFocus() }.isSuccess) focusedFirstResult = true
    }
    // A focused row can leave the composition (results cleared by a new search, the
    // OpenSubtitles setup row once configured): put focus back on "Edit search" so the
    // D-pad and Back keep working without an invisible, focus-less dialog.
    LaunchedEffect(panelHasFocus, showEditDialog, showSourcesSetup) {
        if (panelHasFocus || showEditDialog || showSourcesSetup) return@LaunchedEffect
        delay(200)
        if (!panelHasFocus) runCatching { editFocusRequester.requestFocus() }
    }
    var toggledOnce by remember { mutableStateOf(false) }
    LaunchedEffect(showAllLanguages) {
        if (!toggledOnce) return@LaunchedEffect
        delay(80)
        runCatching { toggleFocusRequester.requestFocus() }
    }

    Dialog(
        onDismissRequest = { currentOnDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { dialogWindow?.setDimAmount(0f) }
        // Fallback when nothing inside the dialog holds focus (Back is otherwise only
        // seen by the Box's key handler, which needs a focused descendant).
        BackHandler { currentOnDismiss() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    when (native.keyCode) {
                        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                            if (native.action == KeyEvent.ACTION_UP && !native.isCanceled) currentOnDismiss()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (native.action == KeyEvent.ACTION_DOWN) userNavigated = true
                            false
                        }
                        else -> false
                    }
                }
        ) {
            PlayerOverlayScaffold(
                visible = true,
                onDismiss = { currentOnDismiss() },
                captureKeys = false,
                contentPadding = PaddingValues(start = 44.dp, end = 44.dp, top = 28.dp, bottom = 28.dp)
            ) {
                Column(
                    modifier = Modifier
                        .width(460.dp)
                        .align(Alignment.BottomEnd)
                        .heightIn(max = 660.dp)
                        .onFocusChanged { panelHasFocus = it.hasFocus }
                        .background(Color.Black.copy(alpha = 0.88f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    PanelEyebrow(text = stringResource(R.string.subtitle_panel_search_title))

                    queryDescription(state.query)?.let { description ->
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.75f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                        )
                    }
                    ProviderStatusLines(state)
                    Spacer(modifier = Modifier.height(6.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PanelActionRow(
                            label = stringResource(R.string.subtitle_panel_search_edit),
                            icon = Icons.Default.Edit,
                            onClick = { showEditDialog = true },
                            focusRequester = editFocusRequester
                        )
                        if (!state.openSubtitlesConfigured) {
                            PanelActionRow(
                                label = stringResource(R.string.subtitle_panel_search_setup_opensubtitles, preferredLanguageName),
                                icon = Icons.Default.Settings,
                                onClick = { showSourcesSetup = true }
                            )
                        }
                        if (state.hasSearched) {
                            // Stays composed (disabled) while searching so a focused row
                            // never disappears under the user's focus.
                            PanelActionRow(
                                label = stringResource(R.string.subtitle_panel_search_again),
                                icon = Icons.Default.Refresh,
                                enabled = !state.isSearching,
                                onClick = { currentOnEvent(PlayerEvent.OnOpenSubtitleSearch(forceRefresh = true)) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))

                    if (rows.isEmpty()) {
                        val text = when {
                            state.isSearching || !state.hasSearched -> null
                            state.providers.isEmpty() -> stringResource(R.string.subtitle_panel_search_no_sources)
                            else -> stringResource(R.string.subtitle_panel_search_no_results)
                        }
                        if (text == null) {
                            SearchLoading(text = stringResource(R.string.subtitle_panel_search_searching))
                        } else {
                            SearchMessage(text = text)
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            contentPadding = PaddingValues(vertical = NuvioTheme.spacing.xs),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                        ) {
                            rows.forEach { row ->
                                item(key = row.key) {
                                    when (row) {
                                        is SearchListRow.Header -> Text(
                                            text = row.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color.White.copy(alpha = 0.55f),
                                            maxLines = 1,
                                            modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 2.dp)
                                        )
                                        is SearchListRow.Result -> SearchResultRow(
                                            result = row.result,
                                            locale = locale,
                                            downloading = state.downloadingResultKey == row.result.searchResultKey(),
                                            applied = row.result.searchResultKey() in state.appliedResultKeys,
                                            failed = state.errorResultKey == row.result.searchResultKey(),
                                            focusRequester = if (row.key == firstResultKey) firstResultFocusRequester else null,
                                            onClick = {
                                                if (state.downloadingResultKey != row.result.searchResultKey()) {
                                                    currentOnEvent(PlayerEvent.OnDownloadSubtitleSearchResult(row.result))
                                                }
                                            }
                                        )
                                        is SearchListRow.Error -> Text(
                                            text = row.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color(0xFFFFB4A9),
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                                        )
                                        is SearchListRow.Message -> SearchMessage(text = row.text)
                                        is SearchListRow.LanguageToggle -> PanelActionRow(
                                            label = if (row.showAll) {
                                                stringResource(R.string.subtitle_panel_search_show_preferred)
                                            } else {
                                                stringResource(R.string.subtitle_panel_search_show_all, row.hiddenCount)
                                            },
                                            icon = Icons.Default.Translate,
                                            onClick = {
                                                toggledOnce = true
                                                showAllLanguages = !showAllLanguages
                                            },
                                            focusRequester = toggleFocusRequester
                                        )
                                    }
                                }
                            }
                            if (state.isSearching) {
                                item(key = "searching") {
                                    SearchLoading(text = stringResource(R.string.subtitle_panel_search_searching))
                                }
                            }
                        }
                    }

                    if (showsOpenSubtitlesResults) {
                        Text(
                            text = stringResource(R.string.subtitle_search_opensubtitles_credit),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.5f),
                            modifier = Modifier.padding(start = 10.dp, top = 6.dp)
                        )
                    }
                }
            }
        }

        if (showEditDialog) {
            SubtitleSearchEditDialog(
                query = state.query,
                onSearch = { title, year, season, episode ->
                    showEditDialog = false
                    focusedFirstResult = false
                    userNavigated = false
                    currentOnEvent(PlayerEvent.OnEditSubtitleSearch(title, year, season, episode))
                },
                onDismiss = { showEditDialog = false }
            )
        }
        if (showSourcesSetup) {
            SubtitleSourcesPhoneSetupOverlay(
                onDismiss = {
                    showSourcesSetup = false
                    // Re-runs the search only when the saved sources changed.
                    currentOnEvent(PlayerEvent.OnOpenSubtitleSearch())
                }
            )
        }
    }
}

@Composable
private fun ProviderStatusLines(state: SubtitleSearchUiState) {
    if (state.providers.isEmpty()) return
    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)) {
        state.providers.forEach { provider ->
            val text = when {
                !provider.finished -> stringResource(R.string.subtitle_panel_search_provider_running, provider.providerName)
                provider.error != null -> stringResource(
                    R.string.subtitle_panel_search_provider_failed,
                    provider.providerName,
                    provider.error
                )
                else -> stringResource(R.string.subtitle_panel_search_provider_done, provider.providerName, provider.count)
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = if (provider.error != null) Color(0xFFFFB4A9) else Color.White.copy(alpha = 0.6f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SearchResultRow(
    result: SubtitleSearchResult,
    locale: Locale,
    downloading: Boolean,
    applied: Boolean,
    failed: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit
) {
    val badges = buildList {
        if (result.hashMatch) add(stringResource(R.string.subtitle_panel_search_badge_hash))
        if (result.hearingImpaired == true) add(stringResource(R.string.subtitle_panel_search_badge_hi))
        if (result.aiTranslated) add(stringResource(R.string.subtitle_panel_search_badge_ai))
    }
    val languageName = SubtitleLanguageCodes.displayName(result.language, locale)
    val title = (listOf(languageName) + badges).joinToString(" · ")
    val release = (result.release ?: result.fileName)?.trim()?.takeIf { it.isNotBlank() }
    val subtitle = when {
        downloading -> stringResource(R.string.subtitle_panel_search_downloading)
        applied -> listOfNotNull(stringResource(R.string.subtitle_panel_search_applied), release).joinToString(" · ")
        failed -> listOfNotNull(stringResource(R.string.subtitle_panel_search_failed), release).joinToString(" · ")
        else -> listOfNotNull(result.providerName, release).joinToString(" · ")
    }
    val downloads = result.downloadCount?.takeIf { it > 0 }?.let {
        stringResource(R.string.subtitle_panel_search_downloads, formatCompactCount(it, locale))
    }
    PlayerPanelRow(
        title = title,
        subtitle = subtitle,
        titleEnd = downloads,
        selected = applied && !downloading,
        onClick = onClick,
        focusRequester = focusRequester,
        trailing = if (downloading) {
            { _ -> LoadingIndicator(modifier = Modifier.size(18.dp)) }
        } else {
            null
        }
    )
}

@Composable
private fun SearchLoading(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        LoadingIndicator(modifier = Modifier.size(20.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.7f)
        )
    }
}

@Composable
private fun SearchMessage(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = Color.White.copy(alpha = 0.7f),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    )
}

@Composable
private fun queryDescription(query: SubtitleSearchQuery?): String? {
    query ?: return null
    val title = query.title?.takeIf { it.isNotBlank() }
        ?: query.fileName?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.subtitle_panel_search_untitled)
    val year = query.year?.let { " ($it)" }.orEmpty()
    val episode = if (query.kind == SubtitleMediaKind.EPISODE && query.season != null && query.episode != null) {
        " · " + String.format(Locale.ROOT, "S%02dE%02d", query.season, query.episode)
    } else {
        ""
    }
    return "$title$year$episode"
}

/**
 * Preferred-language results first (ranked by the service), then, when [showAll], the
 * other languages grouped by name. A header row starts each language; the error of a
 * failed download sits right under its row; the language toggle closes the list (or
 * opens it when no preferred-language result exists).
 */
private fun buildSearchRows(
    results: List<SubtitleSearchResult>,
    languages: List<String>,
    showAll: Boolean,
    errorResultKey: String?,
    errorMessage: String?,
    noPreferredText: String,
    locale: Locale
): List<SearchListRow> {
    val unique = results.distinctBy { it.searchResultKey() }
    if (unique.isEmpty()) return emptyList()
    fun preferredIndex(result: SubtitleSearchResult): Int {
        val exact = languages.indexOfFirst { SubtitleLanguageCodes.matchesExactly(result.language, it) }
        if (exact >= 0) return exact
        return languages.indexOfFirst { SubtitleLanguageCodes.matches(result.language, it) }
    }
    fun isExact(result: SubtitleSearchResult): Boolean =
        languages.any { SubtitleLanguageCodes.matchesExactly(result.language, it) }
    // Each normalized language must form one contiguous block (one header, unique keys);
    // the service's ranking order is kept inside a block.
    val preferred = unique.filter { preferredIndex(it) >= 0 }
        .withIndex()
        .sortedWith(
            compareBy(
                { preferredIndex(it.value) },
                { if (isExact(it.value)) 0 else 1 },
                { SubtitleLanguageCodes.normalize(it.value.language) },
                { it.index }
            )
        )
        .map { it.value }
    val others = unique.filter { preferredIndex(it) < 0 }
        .withIndex()
        .sortedWith(
            compareBy(
                { SubtitleLanguageCodes.displayName(it.value.language, locale).lowercase(locale) },
                { SubtitleLanguageCodes.normalize(it.value.language) },
                { it.index }
            )
        )
        .map { it.value }

    val rows = mutableListOf<SearchListRow>()
    fun appendGroup(group: List<SubtitleSearchResult>) {
        var currentLanguage: String? = null
        group.forEach { result ->
            val language = SubtitleLanguageCodes.normalize(result.language)
            if (language != currentLanguage) {
                currentLanguage = language
                rows += SearchListRow.Header(language, SubtitleLanguageCodes.displayName(language, locale))
            }
            rows += SearchListRow.Result(result)
            val key = result.searchResultKey()
            if (key == errorResultKey && !errorMessage.isNullOrBlank()) {
                rows += SearchListRow.Error(key, errorMessage)
            }
        }
    }
    if (preferred.isEmpty() && !showAll) {
        rows += SearchListRow.Message(noPreferredText)
    }
    appendGroup(preferred)
    if (showAll) appendGroup(others)
    if (others.isNotEmpty()) rows += SearchListRow.LanguageToggle(showAll = showAll, hiddenCount = others.size)
    return rows
}

private fun formatCompactCount(count: Int, locale: Locale): String = when {
    count >= 1_000_000 -> String.format(locale, "%.1fM", count / 1_000_000.0)
    count >= 10_000 -> String.format(locale, "%dk", count / 1_000)
    count >= 1_000 -> String.format(locale, "%.1fk", count / 1_000.0)
    else -> count.toString()
}

@Composable
private fun SubtitleSearchEditDialog(
    query: SubtitleSearchQuery?,
    onSearch: (title: String?, year: Int?, season: Int?, episode: Int?) -> Unit,
    onDismiss: () -> Unit
) {
    var title by remember { mutableStateOf(query?.title.orEmpty()) }
    var year by remember { mutableStateOf(query?.year?.toString().orEmpty()) }
    var season by remember { mutableStateOf(query?.season?.toString().orEmpty()) }
    var episode by remember { mutableStateOf(query?.episode?.toString().orEmpty()) }
    val titleFocus = remember { FocusRequester() }
    val yearFocus = remember { FocusRequester() }
    val seasonFocus = remember { FocusRequester() }
    val episodeFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { titleFocus.requestFocusAfterFrames() }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.subtitle_panel_search_edit_title),
        subtitle = stringResource(R.string.subtitle_panel_search_edit_subtitle),
        width = 640.dp
    ) {
        SearchTextField(
            value = title,
            onValueChange = { title = it.take(120) },
            placeholder = stringResource(R.string.subtitle_panel_search_field_title),
            keyboardType = KeyboardType.Text,
            cardFocusRequester = titleFocus
        )
        Row(horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
            Box(modifier = Modifier.weight(1f)) {
                SearchTextField(
                    value = year,
                    onValueChange = { value -> year = value.filter(Char::isDigit).take(4) },
                    placeholder = stringResource(R.string.subtitle_panel_search_field_year),
                    keyboardType = KeyboardType.Number,
                    cardFocusRequester = yearFocus
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                SearchTextField(
                    value = season,
                    onValueChange = { value -> season = value.filter(Char::isDigit).take(3) },
                    placeholder = stringResource(R.string.subtitle_panel_search_field_season),
                    keyboardType = KeyboardType.Number,
                    cardFocusRequester = seasonFocus
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                SearchTextField(
                    value = episode,
                    onValueChange = { value -> episode = value.filter(Char::isDigit).take(4) },
                    placeholder = stringResource(R.string.subtitle_panel_search_field_episode),
                    keyboardType = KeyboardType.Number,
                    cardFocusRequester = episodeFocus
                )
            }
        }
        Text(
            text = stringResource(R.string.subtitle_panel_search_edit_hint),
            style = MaterialTheme.typography.bodySmall,
            color = NuvioTheme.colors.TextTertiary
        )
        SettingsDialogActionRow {
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            SettingsDialogActionButton(
                text = stringResource(R.string.subtitle_panel_search_action_search),
                primary = true,
                onClick = {
                    onSearch(
                        title.trim().takeIf { it.isNotBlank() },
                        year.toIntOrNull(),
                        season.toIntOrNull(),
                        episode.toIntOrNull()
                    )
                }
            )
        }
    }
}

/**
 * Focusable card around a text input: D-pad lands on the card, OK moves focus into the
 * field and opens the TV keyboard (same pattern as the MDBList / subtitle sources dialogs).
 */
@Composable
private fun SearchTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType,
    cardFocusRequester: FocusRequester
) {
    var isInputFocused by remember { mutableStateOf(false) }
    val inputFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val shape = RoundedCornerShape(10.dp)

    Card(
        onClick = { inputFocusRequester.requestFocus() },
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(cardFocusRequester)
            .onFocusChanged { isInputFocused = it.isFocused || it.hasFocus },
        colors = CardDefaults.colors(
            containerColor = Color.Black.copy(alpha = 0.85f),
            focusedContainerColor = Color.Black.copy(alpha = 0.85f)
        ),
        border = CardDefaults.border(
            border = Border(
                border = androidx.compose.foundation.BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border),
                shape = shape
            ),
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = shape
            )
        ),
        shape = CardDefaults.shape(shape),
        scale = CardDefaults.scale(focusedScale = 1f)
    ) {
        Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = NuvioTheme.spacing.md)) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(inputFocusRequester)
                    .onKeyEvent { event ->
                        event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER &&
                            event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN
                    },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboardType,
                    imeAction = ImeAction.Done,
                    autoCorrectEnabled = false
                ),
                keyboardActions = KeyboardActions(onDone = { keyboardController?.hide() }),
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = NuvioTheme.colors.TextPrimary),
                cursorBrush = SolidColor(if (isInputFocused) Color.White else Color.Transparent),
                decorationBox = { innerTextField ->
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = NuvioTheme.colors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    innerTextField()
                }
            )
        }
    }
}
