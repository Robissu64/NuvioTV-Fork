@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.player

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Usb
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.subtitles.storage.SubtitleFileEntry
import com.nuvio.tv.core.subtitles.storage.SubtitleFileScanner
import com.nuvio.tv.core.subtitles.storage.SubtitleFolderEntry
import com.nuvio.tv.core.subtitles.storage.SubtitleFolderListing
import com.nuvio.tv.core.subtitles.storage.SubtitleStorageAccess
import com.nuvio.tv.core.subtitles.storage.SubtitleStorageRoot
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.PanelActionRow
import com.nuvio.tv.ui.components.PanelEyebrow
import com.nuvio.tv.ui.components.PlayerPanelRow
import com.nuvio.tv.ui.theme.NuvioTheme
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class SubtitleBrowserTab { SUGGESTED, BROWSE }

private sealed interface SubtitleBrowserRow {
    val key: String

    data class Suggestion(val entry: SubtitleFileEntry) : SubtitleBrowserRow {
        override val key: String = "file:" + (entry.path ?: entry.uri.toString())
    }

    data class Root(val root: SubtitleStorageRoot) : SubtitleBrowserRow {
        override val key: String = rootKey(root.directory)
    }

    data object Up : SubtitleBrowserRow {
        override val key: String = "up"
    }

    data class Entry(val entry: SubtitleFolderEntry) : SubtitleBrowserRow {
        override val key: String = entryKey(entry.file)
    }
}

private fun rootKey(directory: File): String = "root:" + directory.absolutePath
private fun entryKey(file: File): String = "entry:" + file.absolutePath

/**
 * On-TV subtitle file picker: suggested files (MediaStore + a shallow walk, ranked by
 * similarity to [mediaNameHint]) and a folder browser over internal storage and every
 * mounted USB volume. Rendered in its own dialog window so the player's key handling
 * never steals Back (Back climbs folders first, then dismisses).
 */
@Composable
fun SubtitleFileBrowserOverlay(
    onPick: (uri: Uri, displayName: String) -> Unit,
    onDismiss: () -> Unit,
    onSendFromPhone: () -> Unit,
    mediaNameHint: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    var hasAccess by remember { mutableStateOf(SubtitleStorageAccess.hasReadPermission(context)) }
    var allFilesAccess by remember { mutableStateOf(SubtitleStorageAccess.hasAllFilesAccess()) }
    var permissionDenied by remember { mutableStateOf(false) }
    var reloadToken by remember { mutableIntStateOf(0) }
    var pendingFocus by remember { mutableStateOf(true) }

    var tab by remember { mutableStateOf(SubtitleBrowserTab.SUGGESTED) }
    var roots by remember { mutableStateOf<List<SubtitleStorageRoot>?>(null) }
    var suggestions by remember { mutableStateOf<List<SubtitleFileEntry>?>(null) }
    var browseDir by remember { mutableStateOf<File?>(null) }
    var listing by remember { mutableStateOf<SubtitleFolderListing?>(null) }
    var restoreFocusKey by remember { mutableStateOf<String?>(null) }

    val allFilesIntent = remember(allFilesAccess) {
        if (allFilesAccess) null else SubtitleStorageAccess.allFilesAccessIntent(context)
    }
    val scopedLimited = remember(allFilesAccess) { SubtitleStorageAccess.isScopedStorageLimited() }
    val adbCommand = remember { SubtitleStorageAccess.adbGrantCommand(context) }
    val primaryLabel = stringResource(R.string.subtitle_browser_internal_storage)
    val removableLabel = stringResource(R.string.subtitle_browser_usb_drive)

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val nowGranted = granted || SubtitleStorageAccess.hasReadPermission(context)
        hasAccess = nowGranted
        permissionDenied = !nowGranted
        pendingFocus = true
    }
    val requestAccess: () -> Unit = {
        try {
            permissionLauncher.launch(SubtitleStorageAccess.readPermission())
        } catch (_: Exception) {
            permissionDenied = true
        }
    }
    val launchSettings: (Intent?) -> Unit = { intent ->
        val launched = intent != null && try {
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
        if (!launched) {
            Toast.makeText(context, R.string.subtitle_browser_settings_failed, Toast.LENGTH_LONG).show()
        }
    }

    // Returning from Android settings (app permissions / all files access) re-checks access.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val access = SubtitleStorageAccess.hasReadPermission(context)
                val allFiles = SubtitleStorageAccess.hasAllFilesAccess()
                if (access != hasAccess || allFiles != allFilesAccess) {
                    hasAccess = access
                    allFilesAccess = allFiles
                    if (access) permissionDenied = false
                    reloadToken++
                    pendingFocus = true
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(hasAccess, reloadToken) {
        if (!hasAccess) return@LaunchedEffect
        roots = null
        suggestions = null
        val loadedRoots = withContext(Dispatchers.IO) {
            try {
                SubtitleFileScanner.storageRoots(context, primaryLabel, removableLabel)
            } catch (_: Exception) {
                emptyList()
            }
        }
        roots = loadedRoots
        val loadedSuggestions = withContext(Dispatchers.IO) {
            try {
                SubtitleFileScanner.suggestions(context, mediaNameHint, loadedRoots)
            } catch (_: Exception) {
                emptyList()
            }
        }
        suggestions = loadedSuggestions
    }

    LaunchedEffect(browseDir, hasAccess, reloadToken) {
        val directory = browseDir
        listing = null
        if (directory == null || !hasAccess) return@LaunchedEffect
        listing = withContext(Dispatchers.IO) { SubtitleFileScanner.listFolder(directory) }
    }

    val currentListing = listing?.takeIf { it.directory == browseDir }
    val contentLoading = when {
        !hasAccess -> false
        tab == SubtitleBrowserTab.SUGGESTED -> suggestions == null
        browseDir == null -> roots == null
        else -> currentListing == null
    }
    val rows: List<SubtitleBrowserRow> = remember(tab, suggestions, roots, browseDir, currentListing) {
        when {
            tab == SubtitleBrowserTab.SUGGESTED -> suggestions.orEmpty().map { SubtitleBrowserRow.Suggestion(it) }
            browseDir == null -> roots.orEmpty().map { SubtitleBrowserRow.Root(it) }
            currentListing == null -> emptyList()
            else -> listOf(SubtitleBrowserRow.Up) + currentListing.entries.map { SubtitleBrowserRow.Entry(it) }
        }
    }
    val focusTargetIndex = rows.indexOfFirst { it.key == restoreFocusKey }.takeIf { it >= 0 } ?: 0

    val tabFocusRequester = remember { FocusRequester() }
    val actionFocusRequester = remember { FocusRequester() }
    val listFocusRequester = remember { FocusRequester() }
    val listState = remember(tab, browseDir) { LazyListState() }

    LaunchedEffect(pendingFocus, contentLoading, rows, hasAccess) {
        if (!pendingFocus) return@LaunchedEffect
        delay(120)
        if (!hasAccess) {
            runCatching { actionFocusRequester.requestFocus() }
            pendingFocus = false
            return@LaunchedEffect
        }
        if (contentLoading) {
            // Park focus on the tab so the remote works while the scan runs.
            runCatching { tabFocusRequester.requestFocus() }
            return@LaunchedEffect
        }
        if (rows.isNotEmpty()) {
            runCatching { listState.scrollToItem(focusTargetIndex) }
            delay(48)
            val focused = runCatching { listFocusRequester.requestFocus() }.isSuccess
            if (!focused) runCatching { tabFocusRequester.requestFocus() }
        } else {
            runCatching { actionFocusRequester.requestFocus() }
        }
        pendingFocus = false
    }

    val navigateUp: () -> Boolean = navigateUp@{
        val directory = browseDir
        if (tab != SubtitleBrowserTab.BROWSE || directory == null) return@navigateUp false
        val isRoot = roots.orEmpty().any { it.directory.absolutePath == directory.absolutePath }
        val parent = directory.parentFile
        if (isRoot || parent == null) {
            restoreFocusKey = rootKey(directory)
            browseDir = null
        } else {
            restoreFocusKey = entryKey(directory)
            browseDir = parent
        }
        pendingFocus = true
        true
    }
    val handleBack: () -> Unit = {
        if (!navigateUp()) currentOnDismiss()
    }
    val openDirectory: (File) -> Unit = { directory ->
        restoreFocusKey = null
        browseDir = directory
        pendingFocus = true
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
        // Fallback when nothing inside the dialog holds focus yet.
        BackHandler { handleBack() }

        Box(
            modifier = modifier
                .fillMaxSize()
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    if (native.keyCode == KeyEvent.KEYCODE_BACK || native.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                        if (native.action == KeyEvent.ACTION_UP && !native.isCanceled) handleBack()
                        true
                    } else {
                        false
                    }
                }
        ) {
            PlayerOverlayScaffold(
                visible = true,
                onDismiss = handleBack,
                captureKeys = false,
                contentPadding = PaddingValues(start = 44.dp, end = 44.dp, top = 28.dp, bottom = 28.dp)
            ) {
                Column(
                    modifier = Modifier
                        .width(420.dp)
                        .align(Alignment.BottomEnd)
                        .heightIn(max = 640.dp)
                        .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    PanelEyebrow(text = stringResource(R.string.subtitle_browser_title))

                    if (!hasAccess) {
                        PermissionContent(
                            denied = permissionDenied,
                            showAdbHint = permissionDenied && scopedLimited,
                            adbCommand = adbCommand,
                            allFilesIntentAvailable = allFilesIntent != null,
                            actionFocusRequester = actionFocusRequester,
                            onRequestAccess = requestAccess,
                            onOpenAppSettings = { launchSettings(SubtitleStorageAccess.appDetailsIntent(context)) },
                            onOpenAllFilesAccess = { launchSettings(allFilesIntent) },
                            onSendFromPhone = onSendFromPhone,
                            onClose = { currentOnDismiss() }
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            PlayerPanelRow(
                                title = stringResource(R.string.subtitle_browser_tab_suggested),
                                selected = tab == SubtitleBrowserTab.SUGGESTED,
                                onClick = { tab = SubtitleBrowserTab.SUGGESTED },
                                modifier = Modifier.weight(1f),
                                focusRequester = if (tab == SubtitleBrowserTab.SUGGESTED) tabFocusRequester else null
                            )
                            PlayerPanelRow(
                                title = stringResource(R.string.subtitle_browser_tab_browse),
                                selected = tab == SubtitleBrowserTab.BROWSE,
                                onClick = { tab = SubtitleBrowserTab.BROWSE },
                                modifier = Modifier.weight(1f),
                                focusRequester = if (tab == SubtitleBrowserTab.BROWSE) tabFocusRequester else null
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            PanelActionRow(
                                label = stringResource(R.string.subtitle_browser_send_from_phone),
                                icon = Icons.Default.PhoneAndroid,
                                onClick = onSendFromPhone,
                                focusRequester = actionFocusRequester
                            )
                            if (allFilesIntent != null) {
                                PanelActionRow(
                                    label = stringResource(R.string.subtitle_browser_all_files_access),
                                    icon = Icons.Default.FolderOpen,
                                    onClick = { launchSettings(allFilesIntent) }
                                )
                            }
                            PanelActionRow(
                                label = stringResource(R.string.subtitle_browser_refresh),
                                icon = Icons.Default.Refresh,
                                onClick = { reloadToken++ }
                            )
                        }
                        Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))

                        val browsingFolder = tab == SubtitleBrowserTab.BROWSE && browseDir != null
                        if (browsingFolder) {
                            Text(
                                text = browseDir?.absolutePath.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.55f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }

                        if (contentLoading) {
                            BrowserLoading(
                                text = stringResource(
                                    if (browsingFolder) R.string.subtitle_browser_loading_folder
                                    else R.string.subtitle_browser_loading
                                )
                            )
                        } else {
                            val statusMessage: String? = when {
                                tab == SubtitleBrowserTab.SUGGESTED && rows.isEmpty() ->
                                    stringResource(R.string.subtitle_browser_suggested_empty)
                                tab == SubtitleBrowserTab.BROWSE && browseDir == null && rows.isEmpty() ->
                                    stringResource(R.string.subtitle_browser_no_roots)
                                browsingFolder && currentListing?.unreadable == true ->
                                    stringResource(R.string.subtitle_browser_folder_unreadable)
                                browsingFolder && currentListing?.entries?.isEmpty() == true ->
                                    stringResource(R.string.subtitle_browser_folder_empty)
                                else -> null
                            }
                            statusMessage?.let { BrowserMessage(text = it) }

                            if (rows.isNotEmpty()) {
                                LazyColumn(
                                    state = listState,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    contentPadding = PaddingValues(vertical = NuvioTheme.spacing.xs),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f, fill = false)
                                ) {
                                    itemsIndexed(items = rows, key = { _, row -> row.key }) { index, row ->
                                        BrowserRow(
                                            row = row,
                                            focusRequester = if (index == focusTargetIndex) listFocusRequester else null,
                                            onPick = onPick,
                                            onOpenDirectory = openDirectory,
                                            onNavigateUp = { navigateUp() }
                                        )
                                    }
                                }
                            }

                            if (browsingFolder && currentListing?.truncated == true) {
                                BrowserMessage(
                                    text = stringResource(
                                        R.string.subtitle_browser_truncated,
                                        SubtitleFileScanner.MAX_FOLDER_ENTRIES
                                    )
                                )
                            }
                            val showHiddenHint = scopedLimited && when {
                                tab == SubtitleBrowserTab.SUGGESTED -> rows.isEmpty()
                                browsingFolder -> currentListing != null &&
                                    (currentListing.unreadable || currentListing.subtitleFileCount == 0)
                                else -> false
                            }
                            if (showHiddenHint) {
                                BrowserMessage(text = stringResource(R.string.subtitle_browser_hidden_hint, adbCommand))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionContent(
    denied: Boolean,
    showAdbHint: Boolean,
    adbCommand: String,
    allFilesIntentAvailable: Boolean,
    actionFocusRequester: FocusRequester,
    onRequestAccess: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenAllFilesAccess: () -> Unit,
    onSendFromPhone: () -> Unit,
    onClose: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(
                if (denied) R.string.subtitle_browser_permission_denied
                else R.string.subtitle_browser_permission_rationale
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
        if (showAdbHint) {
            BrowserMessage(text = stringResource(R.string.subtitle_browser_hidden_hint, adbCommand))
        }
        Spacer(modifier = Modifier.height(4.dp))
        PanelActionRow(
            label = stringResource(
                if (denied) R.string.subtitle_browser_permission_retry
                else R.string.subtitle_browser_permission_allow
            ),
            icon = Icons.Default.FolderOpen,
            onClick = onRequestAccess,
            focusRequester = actionFocusRequester
        )
        if (denied) {
            PanelActionRow(
                label = stringResource(R.string.subtitle_browser_open_app_settings),
                icon = Icons.Default.Settings,
                onClick = onOpenAppSettings
            )
        }
        if (allFilesIntentAvailable) {
            PanelActionRow(
                label = stringResource(R.string.subtitle_browser_all_files_access),
                icon = Icons.Default.Storage,
                onClick = onOpenAllFilesAccess
            )
        }
        PanelActionRow(
            label = stringResource(R.string.subtitle_browser_send_from_phone),
            icon = Icons.Default.PhoneAndroid,
            onClick = onSendFromPhone
        )
        PanelActionRow(
            label = stringResource(R.string.subtitle_browser_close),
            icon = Icons.Default.Close,
            onClick = onClose
        )
    }
}

@Composable
private fun BrowserRow(
    row: SubtitleBrowserRow,
    focusRequester: FocusRequester?,
    onPick: (Uri, String) -> Unit,
    onOpenDirectory: (File) -> Unit,
    onNavigateUp: () -> Unit
) {
    val context = LocalContext.current
    when (row) {
        is SubtitleBrowserRow.Suggestion -> {
            val entry = row.entry
            PlayerPanelRow(
                title = entry.displayName,
                subtitle = fileMeta(context, entry.location, entry.sizeBytes, entry.modifiedMillis),
                selected = false,
                onClick = { onPick(entry.uri, entry.displayName) },
                focusRequester = focusRequester,
                trailing = { focused -> BrowserRowIcon(Icons.Default.Subtitles, focused) }
            )
        }

        is SubtitleBrowserRow.Root -> {
            val root = row.root
            PlayerPanelRow(
                title = root.label,
                subtitle = root.directory.absolutePath,
                selected = false,
                onClick = { onOpenDirectory(root.directory) },
                focusRequester = focusRequester,
                trailing = { focused ->
                    BrowserRowIcon(if (root.removable) Icons.Default.Usb else Icons.Default.Storage, focused)
                }
            )
        }

        SubtitleBrowserRow.Up -> {
            PlayerPanelRow(
                title = "..",
                subtitle = stringResource(R.string.subtitle_browser_parent_folder),
                selected = false,
                onClick = onNavigateUp,
                focusRequester = focusRequester,
                trailing = { focused -> BrowserRowIcon(Icons.Default.ArrowUpward, focused) }
            )
        }

        is SubtitleBrowserRow.Entry -> {
            val entry = row.entry
            if (entry.isDirectory) {
                PlayerPanelRow(
                    title = entry.name,
                    subtitle = stringResource(R.string.subtitle_browser_folder),
                    selected = false,
                    onClick = { onOpenDirectory(entry.file) },
                    focusRequester = focusRequester,
                    trailing = { focused -> BrowserRowIcon(Icons.Default.Folder, focused) }
                )
            } else {
                PlayerPanelRow(
                    title = entry.name,
                    subtitle = fileMeta(context, null, entry.sizeBytes, entry.modifiedMillis),
                    selected = false,
                    onClick = { onPick(Uri.fromFile(entry.file), entry.name) },
                    focusRequester = focusRequester,
                    trailing = { focused -> BrowserRowIcon(Icons.Default.Subtitles, focused) }
                )
            }
        }
    }
}

@Composable
private fun BrowserRowIcon(icon: ImageVector, focused: Boolean) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (focused) Color.Black else Color.White.copy(alpha = 0.7f),
        modifier = Modifier.size(18.dp)
    )
}

@Composable
private fun BrowserMessage(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = Color.White.copy(alpha = 0.7f),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
    )
}

@Composable
private fun BrowserLoading(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            LoadingIndicator(modifier = Modifier.size(NuvioTheme.spacing.xl))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = NuvioTheme.colors.TextTertiary
            )
        }
    }
}

private fun fileMeta(
    context: android.content.Context,
    location: String?,
    sizeBytes: Long?,
    modifiedMillis: Long?
): String? {
    val parts = buildList {
        location?.takeIf { it.isNotBlank() }?.let(::add)
        sizeBytes?.takeIf { it > 0L }?.let { add(Formatter.formatShortFileSize(context, it)) }
        modifiedMillis?.takeIf { it > 0L }?.let {
            add(DateFormat.getDateInstance(DateFormat.SHORT).format(Date(it)))
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}
