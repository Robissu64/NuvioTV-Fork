package com.nuvio.tv.ui.screens.settings

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.R
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.server.SubtitleSourcesConfigServer
import com.nuvio.tv.ui.screens.addon.QrCodeOverlay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private enum class PhoneSetupPhase { STARTING, READY, EXPIRED, FAILED }

/**
 * Full-screen QR page where the phone types the OpenSubtitles.com key/login and the SubDL key.
 * Self-contained (own window, own LAN server), so it can be opened from the settings and from
 * the player. The server lives only while this is composed; Back or Close stops it.
 */
@Composable
fun SubtitleSourcesPhoneSetupOverlay(
    onDismiss: () -> Unit,
    viewModel: SubtitleSourcesSettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val active = remember { AtomicBoolean(true) }
    var phase by remember { mutableStateOf(PhoneSetupPhase.STARTING) }
    var serverUrl by remember { mutableStateOf<String?>(null) }
    var qr by remember { mutableStateOf<Bitmap?>(null) }
    var saveCount by remember { mutableStateOf(0) }
    var testAfterSave by remember { mutableStateOf(false) }
    val osTest by viewModel.openSubtitlesTest.collectAsStateWithLifecycle()

    val server = remember {
        SubtitleSourcesConfigServer(
            store = viewModel.store,
            labels = SubtitleSourcesConfigServer.Labels(
                pageTitle = context.getString(R.string.subsrc_web_title),
                intro = context.getString(R.string.subsrc_web_intro),
                openSubtitlesKey = context.getString(R.string.subsrc_web_os_key),
                openSubtitlesKeyHelp = context.getString(R.string.subsrc_web_os_key_help),
                keySetPlaceholder = context.getString(R.string.subsrc_web_key_set_placeholder),
                keyUnsetPlaceholder = context.getString(R.string.subsrc_web_key_unset_placeholder),
                openSubtitlesUser = context.getString(R.string.subsrc_web_os_user),
                openSubtitlesPassword = context.getString(R.string.subsrc_web_os_pass),
                passwordSetPlaceholder = context.getString(R.string.subsrc_web_pass_set_placeholder),
                clearLogin = context.getString(R.string.subsrc_web_clear_login),
                subdlKey = context.getString(R.string.subsrc_web_subdl_key),
                subdlKeyHelp = context.getString(R.string.subsrc_web_subdl_help),
                save = context.getString(R.string.subsrc_web_save),
                credit = context.getString(R.string.subsrc_credit_opensubtitles),
                saved = context.getString(R.string.subsrc_web_saved),
                genericError = context.getString(R.string.subsrc_web_error),
                invalidKey = context.getString(R.string.subsrc_web_invalid_key),
                passwordRequired = context.getString(R.string.subsrc_web_password_required),
                usernameRequired = context.getString(R.string.subsrc_web_username_required),
                tooLong = context.getString(R.string.subsrc_web_too_long),
                expired = context.getString(R.string.subsrc_web_expired)
            ),
            onSaved = { saved ->
                // Called on a NanoHTTPD worker thread.
                Handler(Looper.getMainLooper()).post {
                    if (!active.get()) return@post
                    saveCount++
                    testAfterSave = saved.openSubtitlesKeyChanged || saved.openSubtitlesLoginChanged
                    if (testAfterSave) viewModel.testOpenSubtitlesIfConfigured()
                }
            }
        )
    }

    DisposableEffect(server) {
        onDispose {
            active.set(false)
            server.stop()
        }
    }

    LaunchedEffect(server) {
        try {
            val result = withContext(Dispatchers.IO) {
                val ip = DeviceIpAddress.get(context) ?: error("No LAN address")
                server.start(15_000, true)
                val url = "http://$ip:${server.listeningPort}/${server.token}"
                url to QrCodeGenerator.generate(url, 420)
            }
            serverUrl = result.first
            qr = result.second
            phase = PhoneSetupPhase.READY
            delay(SubtitleSourcesConfigServer.VALID_FOR_MS)
            active.set(false)
            server.stop()
            serverUrl = null
            qr = null
            phase = PhoneSetupPhase.EXPIRED
        } catch (e: CancellationException) {
            server.stop()
            throw e
        } catch (_: Exception) {
            server.stop()
            phase = PhoneSetupPhase.FAILED
        }
    }

    val base = when (phase) {
        PhoneSetupPhase.STARTING -> context.getString(R.string.subsrc_phone_loading)
        PhoneSetupPhase.READY -> context.getString(R.string.subsrc_phone_instruction)
        PhoneSetupPhase.EXPIRED -> context.getString(R.string.subsrc_phone_expired)
        PhoneSetupPhase.FAILED -> context.getString(R.string.subsrc_phone_error)
    }
    val saveStatus = when {
        saveCount == 0 -> null
        !testAfterSave -> context.getString(R.string.subsrc_phone_saved)
        osTest.running -> context.getString(R.string.subsrc_phone_saved_testing)
        osTest.message != null -> context.getString(R.string.subsrc_phone_saved_result, osTest.message)
        else -> context.getString(R.string.subsrc_phone_saved)
    }
    val instruction = listOfNotNull(
        saveStatus,
        base,
        context.getString(R.string.subsrc_credit_opensubtitles)
    ).joinToString(separator = "\n\n")

    // Swallow the key-up of the OK press that opened this window, so it cannot hit "Close".
    var acceptsSelectKey by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    if (isPhoneSetupSelectKey(native.keyCode)) {
                        if (native.action == AndroidKeyEvent.ACTION_DOWN && native.repeatCount == 0) {
                            acceptsSelectKey = true
                        }
                        if (!acceptsSelectKey) return@onPreviewKeyEvent true
                    }
                    false
                }
        ) {
            QrCodeOverlay(
                qrBitmap = qr,
                serverUrl = serverUrl,
                instruction = instruction,
                onClose = onDismiss
            )
        }
    }
}

private fun isPhoneSetupSelectKey(keyCode: Int): Boolean =
    keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == AndroidKeyEvent.KEYCODE_ENTER ||
        keyCode == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER
