@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.subtitles.search.SubtitleProviderIds
import com.nuvio.tv.core.subtitles.search.SubtitleSearchService
import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettings
import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettingsStore
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.theme.NuvioTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------------------------
// State
// ---------------------------------------------------------------------------------------------

/** Result of a "Test connection" press. [message] comes from SubtitleSearchService. */
data class SubtitleSourceTestUiState(
    val running: Boolean = false,
    val ok: Boolean? = null,
    val message: String? = null
)

@HiltViewModel
class SubtitleSourcesSettingsViewModel @Inject constructor(
    /** Exposed to the phone setup overlay, which hands it to its LAN server. */
    internal val store: SubtitleSourceSettingsStore,
    private val searchService: SubtitleSearchService
) : ViewModel() {

    val settings: StateFlow<SubtitleSourceSettings> = store.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, SubtitleSourceSettings())

    private val _openSubtitlesTest = MutableStateFlow(SubtitleSourceTestUiState())
    val openSubtitlesTest: StateFlow<SubtitleSourceTestUiState> = _openSubtitlesTest.asStateFlow()

    private val _subdlTest = MutableStateFlow(SubtitleSourceTestUiState())
    val subdlTest: StateFlow<SubtitleSourceTestUiState> = _subdlTest.asStateFlow()

    private var openSubtitlesTestJob: Job? = null
    private var subdlTestJob: Job? = null

    fun setOpenSubtitlesApiKey(key: String) {
        viewModelScope.launch {
            store.setOpenSubtitlesApiKey(key.trim())
            _openSubtitlesTest.value = SubtitleSourceTestUiState()
        }
    }

    /** Blank username clears the login. Validation happens in the dialog. */
    fun setOpenSubtitlesLogin(username: String, password: String) {
        viewModelScope.launch {
            if (username.isBlank()) {
                store.clearOpenSubtitlesLogin()
                _openSubtitlesTest.value = SubtitleSourceTestUiState()
            } else {
                store.setOpenSubtitlesLogin(username.trim(), password)
                if (store.current().openSubtitlesApiKey.isNotBlank()) {
                    runOpenSubtitlesTest()
                } else {
                    _openSubtitlesTest.value = SubtitleSourceTestUiState()
                }
            }
        }
    }

    fun logoutOpenSubtitles() {
        viewModelScope.launch {
            store.clearOpenSubtitlesLogin()
            _openSubtitlesTest.value = SubtitleSourceTestUiState()
        }
    }

    fun setSubdlApiKey(key: String) {
        viewModelScope.launch {
            store.setSubdlApiKey(key.trim())
            _subdlTest.value = SubtitleSourceTestUiState()
        }
    }

    fun setProviderEnabled(providerId: String, enabled: Boolean) {
        viewModelScope.launch { store.setProviderEnabled(providerId, enabled) }
    }

    fun testOpenSubtitles() {
        runOpenSubtitlesTest()
    }

    /** Used after a phone save: clears any stale result, then tests only when a key exists. */
    fun testOpenSubtitlesIfConfigured() {
        openSubtitlesTestJob?.cancel()
        _openSubtitlesTest.value = SubtitleSourceTestUiState()
        openSubtitlesTestJob = viewModelScope.launch {
            if (store.current().openSubtitlesApiKey.isBlank()) return@launch
            _openSubtitlesTest.value = SubtitleSourceTestUiState(running = true)
            _openSubtitlesTest.value = runTest { searchService.testOpenSubtitles() }
        }
    }

    fun testSubdl() {
        if (subdlTestJob?.isActive == true) return
        subdlTestJob = viewModelScope.launch {
            _subdlTest.value = SubtitleSourceTestUiState(running = true)
            _subdlTest.value = runTest { searchService.testSubdl() }
        }
    }

    private fun runOpenSubtitlesTest() {
        openSubtitlesTestJob?.cancel()
        openSubtitlesTestJob = viewModelScope.launch {
            _openSubtitlesTest.value = SubtitleSourceTestUiState(running = true)
            _openSubtitlesTest.value = runTest { searchService.testOpenSubtitles() }
        }
    }

    private suspend fun runTest(
        block: suspend () -> com.nuvio.tv.core.subtitles.search.SourceTestResult
    ): SubtitleSourceTestUiState = try {
        val result = block()
        SubtitleSourceTestUiState(running = false, ok = result.ok, message = result.message)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Messages from the service are short and user-facing; never include request details here.
        SubtitleSourceTestUiState(running = false, ok = false, message = e.message?.take(200))
    }
}

// ---------------------------------------------------------------------------------------------
// Settings dialog ("Online subtitle sources")
// ---------------------------------------------------------------------------------------------

private enum class SubtitleSourcesEditor { OPENSUBTITLES_KEY, SUBDL_KEY, LOGIN_USERNAME, LOGIN_PASSWORD }

/**
 * Full settings for the online subtitle sources, shown as a dialog over the playback
 * settings (reached from Settings > Playback > Subtitles > Online subtitle sources).
 */
@Composable
fun SubtitleSourcesSettingsDialog(
    onDismiss: () -> Unit,
    viewModel: SubtitleSourcesSettingsViewModel = hiltViewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val osTest by viewModel.openSubtitlesTest.collectAsStateWithLifecycle()
    val subdlTest by viewModel.subdlTest.collectAsStateWithLifecycle()

    var editor by remember { mutableStateOf<SubtitleSourcesEditor?>(null) }
    var showPhoneSetup by remember { mutableStateOf(false) }
    val initialFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()

    val notSet = stringResource(R.string.subsrc_not_set)
    val testing = stringResource(R.string.subsrc_testing)
    val osEnabled = SubtitleProviderIds.OPENSUBTITLES !in settings.disabledProviders
    val v3Enabled = SubtitleProviderIds.OPENSUBTITLES_V3 !in settings.disabledProviders
    val subdlEnabled = SubtitleProviderIds.SUBDL !in settings.disabledProviders
    val addonsEnabled = SubtitleProviderIds.ADDONS !in settings.disabledProviders
    val hasOsKey = settings.openSubtitlesApiKey.isNotBlank()
    val hasLogin = settings.openSubtitlesUsername.isNotBlank()
    val hasSubdlKey = settings.subdlApiKey.isNotBlank()

    val osStatus = when {
        !hasOsKey -> stringResource(R.string.subsrc_status_not_configured)
        hasLogin -> stringResource(R.string.subsrc_status_logged_in, settings.openSubtitlesUsername)
        else -> stringResource(R.string.subsrc_status_key_only)
    }

    LaunchedEffect(Unit) {
        initialFocus.requestFocusAfterFrames()
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.subsrc_entry_title),
        subtitle = stringResource(R.string.subsrc_dialog_subtitle),
        width = 820.dp,
        usePlatformDefaultWidth = false,
        suppressFirstKeyUp = true
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 400.dp)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = NuvioTheme.spacing.xs),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "subsrc_phone") {
                    SettingsActionRow(
                        title = stringResource(R.string.subsrc_phone_setup_title),
                        subtitle = stringResource(R.string.subsrc_phone_setup_subtitle),
                        onClick = { showPhoneSetup = true },
                        modifier = Modifier.focusRequester(initialFocus)
                    )
                }

                // OpenSubtitles.com ---------------------------------------------------------------
                item(key = "subsrc_os_header") {
                    SubtitleSourcesSectionHeader(
                        title = stringResource(R.string.subsrc_section_opensubtitles),
                        help = stringResource(R.string.subsrc_os_help)
                    )
                }
                item(key = "subsrc_os_enabled") {
                    SettingsToggleRow(
                        title = stringResource(R.string.subsrc_os_enable_title),
                        subtitle = stringResource(R.string.subsrc_credit_opensubtitles),
                        checked = osEnabled,
                        onToggle = { viewModel.setProviderEnabled(SubtitleProviderIds.OPENSUBTITLES, !osEnabled) }
                    )
                }
                item(key = "subsrc_os_key") {
                    SettingsActionRow(
                        title = stringResource(R.string.subsrc_api_key_title),
                        subtitle = stringResource(R.string.subsrc_os_api_key_subtitle),
                        value = maskApiKey(settings.openSubtitlesApiKey, notSet),
                        onClick = { editor = SubtitleSourcesEditor.OPENSUBTITLES_KEY }
                    )
                }
                item(key = "subsrc_os_user") {
                    SettingsActionRow(
                        title = stringResource(R.string.subsrc_username_title),
                        subtitle = stringResource(R.string.subsrc_username_subtitle),
                        value = settings.openSubtitlesUsername.ifBlank { notSet },
                        onClick = { editor = SubtitleSourcesEditor.LOGIN_USERNAME }
                    )
                }
                item(key = "subsrc_os_password") {
                    SettingsActionRow(
                        title = stringResource(R.string.subsrc_password_title),
                        subtitle = stringResource(R.string.subsrc_password_subtitle),
                        value = if (settings.hasOpenSubtitlesPassword) "••••••••" else notSet,
                        onClick = { editor = SubtitleSourcesEditor.LOGIN_PASSWORD }
                    )
                }
                item(key = "subsrc_os_test") {
                    SettingsActionRow(
                        title = stringResource(R.string.subsrc_test_title),
                        subtitle = when {
                            osTest.running -> testing
                            osTest.message != null -> osTest.message
                            !hasOsKey -> stringResource(R.string.subsrc_test_needs_key)
                            else -> stringResource(R.string.subsrc_test_hint)
                        },
                        value = if (osTest.running) testing else osStatus,
                        valueColor = when (osTest.ok) {
                            true -> NuvioTheme.colors.Success
                            false -> NuvioTheme.colors.Error
                            null -> NuvioTheme.colors.TextSecondary
                        },
                        trailingIcon = null,
                        enabled = hasOsKey,
                        onClick = { if (!osTest.running) viewModel.testOpenSubtitles() }
                    )
                }
                item(key = "subsrc_os_logout") {
                    SettingsActionRow(
                        title = stringResource(R.string.subsrc_logout_title),
                        subtitle = stringResource(R.string.subsrc_logout_subtitle),
                        trailingIcon = null,
                        enabled = hasLogin,
                        onClick = { viewModel.logoutOpenSubtitles() }
                    )
                }

                // OpenSubtitles v3 (keyless) ------------------------------------------------------
                item(key = "subsrc_v3_header") {
                    SubtitleSourcesSectionHeader(title = stringResource(R.string.subsrc_section_v3), help = null)
                }
                item(key = "subsrc_v3_enabled") {
                    SettingsToggleRow(
                        title = stringResource(R.string.subsrc_v3_enable_title),
                        subtitle = stringResource(R.string.subsrc_v3_enable_subtitle),
                        checked = v3Enabled,
                        onToggle = { viewModel.setProviderEnabled(SubtitleProviderIds.OPENSUBTITLES_V3, !v3Enabled) }
                    )
                }

                // SubDL ---------------------------------------------------------------------------
                item(key = "subsrc_subdl_header") {
                    SubtitleSourcesSectionHeader(
                        title = stringResource(R.string.subsrc_section_subdl),
                        help = stringResource(R.string.subsrc_subdl_help)
                    )
                }
                item(key = "subsrc_subdl_enabled") {
                    SettingsToggleRow(
                        title = stringResource(R.string.subsrc_subdl_enable_title),
                        subtitle = stringResource(R.string.subsrc_subdl_enable_subtitle),
                        checked = subdlEnabled,
                        onToggle = { viewModel.setProviderEnabled(SubtitleProviderIds.SUBDL, !subdlEnabled) }
                    )
                }
                item(key = "subsrc_subdl_key") {
                    SettingsActionRow(
                        title = stringResource(R.string.subsrc_api_key_title),
                        subtitle = stringResource(R.string.subsrc_subdl_api_key_subtitle),
                        value = maskApiKey(settings.subdlApiKey, notSet),
                        onClick = { editor = SubtitleSourcesEditor.SUBDL_KEY }
                    )
                }
                item(key = "subsrc_subdl_test") {
                    SettingsActionRow(
                        title = stringResource(R.string.subsrc_test_title),
                        subtitle = when {
                            subdlTest.running -> testing
                            subdlTest.message != null -> subdlTest.message
                            !hasSubdlKey -> stringResource(R.string.subsrc_test_needs_key)
                            else -> stringResource(R.string.subsrc_subdl_test_hint)
                        },
                        value = when {
                            subdlTest.running -> testing
                            hasSubdlKey -> stringResource(R.string.subsrc_status_key_set)
                            else -> stringResource(R.string.subsrc_status_not_configured)
                        },
                        valueColor = when (subdlTest.ok) {
                            true -> NuvioTheme.colors.Success
                            false -> NuvioTheme.colors.Error
                            null -> NuvioTheme.colors.TextSecondary
                        },
                        trailingIcon = null,
                        enabled = hasSubdlKey,
                        onClick = { if (!subdlTest.running) viewModel.testSubdl() }
                    )
                }

                // Installed Stremio addons --------------------------------------------------------
                item(key = "subsrc_addons_header") {
                    SubtitleSourcesSectionHeader(title = stringResource(R.string.subsrc_section_addons), help = null)
                }
                item(key = "subsrc_addons_enabled") {
                    SettingsToggleRow(
                        title = stringResource(R.string.subsrc_addons_enable_title),
                        subtitle = stringResource(R.string.subsrc_addons_enable_subtitle),
                        checked = addonsEnabled,
                        onToggle = { viewModel.setProviderEnabled(SubtitleProviderIds.ADDONS, !addonsEnabled) }
                    )
                }
            }
            SettingsVerticalScrollIndicators(state = listState)
        }

        SettingsDialogActionRow {
            SettingsDialogActionButton(
                text = stringResource(R.string.action_close),
                onClick = onDismiss
            )
        }
    }

    when (editor) {
        SubtitleSourcesEditor.OPENSUBTITLES_KEY -> SubtitleSourcesKeyDialog(
            title = stringResource(R.string.subsrc_key_dialog_os_title),
            subtitle = stringResource(R.string.subsrc_os_help),
            currentValue = settings.openSubtitlesApiKey,
            onSave = { viewModel.setOpenSubtitlesApiKey(it); editor = null },
            onDismiss = { editor = null }
        )
        SubtitleSourcesEditor.SUBDL_KEY -> SubtitleSourcesKeyDialog(
            title = stringResource(R.string.subsrc_key_dialog_subdl_title),
            subtitle = stringResource(R.string.subsrc_subdl_help),
            currentValue = settings.subdlApiKey,
            onSave = { viewModel.setSubdlApiKey(it); editor = null },
            onDismiss = { editor = null }
        )
        SubtitleSourcesEditor.LOGIN_USERNAME,
        SubtitleSourcesEditor.LOGIN_PASSWORD -> SubtitleSourcesLoginDialog(
            currentUsername = settings.openSubtitlesUsername,
            hasPassword = settings.hasOpenSubtitlesPassword,
            focusPassword = editor == SubtitleSourcesEditor.LOGIN_PASSWORD,
            onSave = { user, password -> viewModel.setOpenSubtitlesLogin(user, password); editor = null },
            onDismiss = { editor = null }
        )
        null -> Unit
    }

    if (showPhoneSetup) {
        SubtitleSourcesPhoneSetupOverlay(
            onDismiss = { showPhoneSetup = false },
            viewModel = viewModel
        )
    }
}

@Composable
private fun SubtitleSourcesSectionHeader(title: String, help: String?) {
    androidx.compose.foundation.layout.Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NuvioTheme.spacing.md, start = NuvioTheme.spacing.xs, end = NuvioTheme.spacing.xs)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = NuvioTheme.colors.TextSecondary
        )
        if (!help.isNullOrBlank()) {
            Text(
                text = help,
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextTertiary,
                modifier = Modifier.padding(top = NuvioTheme.spacing.xxs)
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Text entry (same pattern as the MDBList key dialog so the TV keyboard behaves)
// ---------------------------------------------------------------------------------------------

private val SUBTITLE_SOURCE_KEY_PATTERN = Regex("^[A-Za-z0-9._-]*$")
private const val SUBTITLE_SOURCE_MAX_KEY = 128
private const val SUBTITLE_SOURCE_MAX_USERNAME = 100
private const val SUBTITLE_SOURCE_MAX_PASSWORD = 128

@Composable
private fun SubtitleSourcesKeyDialog(
    title: String,
    subtitle: String,
    currentValue: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var value by remember(currentValue) { mutableStateOf(currentValue) }
    var error by remember { mutableStateOf<String?>(null) }
    val invalidMessage = stringResource(R.string.subsrc_key_invalid)
    val fieldFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { fieldFocus.requestFocusAfterFrames() }

    NuvioDialog(
        onDismiss = onDismiss,
        title = title,
        subtitle = subtitle,
        width = 700.dp
    ) {
        SubtitleSourcesTextField(
            value = value,
            onValueChange = { value = it; error = null },
            placeholder = stringResource(R.string.subsrc_key_placeholder),
            isPassword = false,
            cardFocusRequester = fieldFocus
        )
        if (error != null) {
            Text(
                text = error.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.Error
            )
        }
        SettingsDialogActionRow {
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            SettingsDialogActionButton(text = stringResource(R.string.action_clear), onClick = { onSave("") })
            SettingsDialogActionButton(
                text = stringResource(R.string.action_save),
                primary = true,
                onClick = {
                    val trimmed = value.trim()
                    if (trimmed.length > SUBTITLE_SOURCE_MAX_KEY || !SUBTITLE_SOURCE_KEY_PATTERN.matches(trimmed)) {
                        error = invalidMessage
                    } else {
                        onSave(trimmed)
                    }
                }
            )
        }
    }
}

@Composable
private fun SubtitleSourcesLoginDialog(
    currentUsername: String,
    hasPassword: Boolean,
    focusPassword: Boolean,
    onSave: (username: String, password: String) -> Unit,
    onDismiss: () -> Unit
) {
    var username by remember(currentUsername) { mutableStateOf(currentUsername) }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val usernameFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    val passwordRequired = stringResource(R.string.subsrc_login_password_required)
    val tooLong = stringResource(R.string.subsrc_login_too_long)

    LaunchedEffect(Unit) {
        (if (focusPassword) passwordFocus else usernameFocus).requestFocusAfterFrames()
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.subsrc_login_dialog_title),
        subtitle = stringResource(R.string.subsrc_login_dialog_subtitle),
        width = 700.dp
    ) {
        SubtitleSourcesTextField(
            value = username,
            onValueChange = { username = it; error = null },
            placeholder = stringResource(R.string.subsrc_username_placeholder),
            isPassword = false,
            cardFocusRequester = usernameFocus
        )
        SubtitleSourcesTextField(
            value = password,
            onValueChange = { password = it; error = null },
            placeholder = if (hasPassword && username.trim() == currentUsername) {
                stringResource(R.string.subsrc_password_keep_placeholder)
            } else {
                stringResource(R.string.subsrc_password_placeholder)
            },
            isPassword = true,
            cardFocusRequester = passwordFocus
        )
        Text(
            text = stringResource(R.string.subsrc_credit_opensubtitles),
            style = MaterialTheme.typography.bodySmall,
            color = NuvioTheme.colors.TextTertiary
        )
        if (error != null) {
            Text(
                text = error.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.Error
            )
        }
        SettingsDialogActionRow {
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            SettingsDialogActionButton(
                text = stringResource(R.string.action_save),
                primary = true,
                onClick = {
                    val user = username.trim()
                    when {
                        user.length > SUBTITLE_SOURCE_MAX_USERNAME || password.length > SUBTITLE_SOURCE_MAX_PASSWORD ->
                            error = tooLong
                        // Blank username = remove the login.
                        user.isEmpty() -> onSave("", "")
                        password.isNotEmpty() -> onSave(user, password)
                        // Same user, password already stored: nothing to change.
                        user == currentUsername && hasPassword -> onDismiss()
                        else -> error = passwordRequired
                    }
                }
            )
        }
    }
}

/**
 * A text input wrapped in a focusable card: D-pad focus lands on the card, OK moves focus
 * into the field, which opens the TV keyboard. Mirrors MDBListApiKeyDialog.
 */
@Composable
private fun SubtitleSourcesTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    isPassword: Boolean,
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
                visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (isPassword) KeyboardType.Password else KeyboardType.Ascii,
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
                            color = NuvioTheme.colors.TextTertiary
                        )
                    }
                    innerTextField()
                }
            )
        }
    }
}
