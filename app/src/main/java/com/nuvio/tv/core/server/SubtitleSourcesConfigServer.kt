package com.nuvio.tv.core.server

import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettings
import com.nuvio.tv.core.subtitles.sources.SubtitleSourceSettingsStore
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.EOFException
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Ephemeral LAN page where the phone types the online subtitle source credentials
 * (OpenSubtitles.com key + optional login, SubDL key). Available only while its QR is
 * visible, under a random token path, for 10 minutes.
 *
 * Secrets are never echoed back: the page only shows whether a key or password is saved.
 * Nothing here is logged.
 */
class SubtitleSourcesConfigServer(
    private val store: SubtitleSourceSettingsStore,
    private val labels: Labels,
    private val onSaved: (Saved) -> Unit
) : NanoHTTPD(0) {

    /** Every user-visible text of the page, resolved from string resources by the caller. */
    data class Labels(
        val pageTitle: String,
        val intro: String,
        val openSubtitlesKey: String,
        val openSubtitlesKeyHelp: String,
        val keySetPlaceholder: String,
        val keyUnsetPlaceholder: String,
        val openSubtitlesUser: String,
        val openSubtitlesPassword: String,
        val passwordSetPlaceholder: String,
        val clearLogin: String,
        val subdlKey: String,
        val subdlKeyHelp: String,
        val save: String,
        val credit: String,
        val saved: String,
        val genericError: String,
        val invalidKey: String,
        val passwordRequired: String,
        val usernameRequired: String,
        val tooLong: String,
        val expired: String
    )

    /** What a successful submission changed. */
    data class Saved(
        val openSubtitlesKeyChanged: Boolean,
        val openSubtitlesLoginChanged: Boolean,
        val subdlKeyChanged: Boolean
    )

    private class ValidationException(message: String) : Exception(message)

    val token: String = UUID.randomUUID().toString()
    private val startedAt = System.currentTimeMillis()
    private val busy = AtomicBoolean(false)
    private val submissions = AtomicInteger(0)

    override fun serve(session: IHTTPSession): Response {
        if (session.uri != "/$token") {
            return page(Response.Status.NOT_FOUND, labels.expired, isError = true, settings = null)
        }
        if (System.currentTimeMillis() - startedAt > VALID_FOR_MS) {
            return page(Response.Status.NOT_FOUND, labels.expired, isError = true, settings = null)
        }
        return when (session.method) {
            Method.GET -> page(Response.Status.OK, message = null, isError = false, settings = currentSettings())
            Method.POST -> handlePost(session)
            else -> page(Response.Status.METHOD_NOT_ALLOWED, labels.genericError, isError = true, settings = null)
        }
    }

    private fun handlePost(session: IHTTPSession): Response {
        if (submissions.incrementAndGet() > MAX_SUBMISSIONS) {
            return page(Response.Status.BAD_REQUEST, labels.expired, isError = true, settings = null)
        }
        val contentType = session.headers["content-type"].orEmpty().lowercase(Locale.ROOT)
        if (!contentType.startsWith("application/x-www-form-urlencoded")) {
            return page(Response.Status.BAD_REQUEST, labels.genericError, isError = true, settings = currentSettings())
        }
        val size = session.headers["content-length"]?.trim()?.toIntOrNull()
        if (size == null || size !in 1..MAX_BODY_BYTES) {
            return page(Response.Status.BAD_REQUEST, labels.tooLong, isError = true, settings = currentSettings())
        }
        if (!busy.compareAndSet(false, true)) {
            return page(Response.Status.BAD_REQUEST, labels.genericError, isError = true, settings = currentSettings())
        }
        return try {
            // Never use parseBody(): read exactly Content-Length bytes, bounded above.
            val body = readExactly(session, size)
            val fields = parseForm(String(body, Charsets.UTF_8))
            val saved = apply(fields)
            onSaved(saved)
            page(Response.Status.OK, labels.saved, isError = false, settings = currentSettings())
        } catch (e: ValidationException) {
            page(Response.Status.BAD_REQUEST, e.message ?: labels.genericError, isError = true, settings = currentSettings())
        } catch (_: Exception) {
            page(Response.Status.BAD_REQUEST, labels.genericError, isError = true, settings = currentSettings())
        } finally {
            busy.set(false)
        }
    }

    private fun readExactly(session: IHTTPSession, size: Int): ByteArray {
        val buffer = ByteArray(size)
        var offset = 0
        val input = session.inputStream
        while (offset < size) {
            val count = input.read(buffer, offset, size - offset)
            if (count < 0) throw EOFException()
            offset += count
        }
        return buffer
    }

    private fun parseForm(body: String): Map<String, String> {
        val result = HashMap<String, String>()
        for (pair in body.split('&')) {
            if (pair.isEmpty()) continue
            val separator = pair.indexOf('=')
            val rawName = if (separator >= 0) pair.substring(0, separator) else pair
            val rawValue = if (separator >= 0) pair.substring(separator + 1) else ""
            val name = URLDecoder.decode(rawName, "UTF-8")
            if (name !in KNOWN_FIELDS || result.containsKey(name)) continue
            result[name] = URLDecoder.decode(rawValue, "UTF-8")
        }
        return result
    }

    private fun apply(fields: Map<String, String>): Saved {
        val current = currentSettings() ?: throw IllegalStateException("settings unavailable")

        val openSubtitlesKey = fields[FIELD_OS_KEY].orEmpty().trim()
        val subdlKey = fields[FIELD_SUBDL_KEY].orEmpty().trim()
        val username = fields[FIELD_OS_USER].orEmpty().trim()
        val password = fields[FIELD_OS_PASS].orEmpty()
        val clearLogin = fields[FIELD_OS_CLEAR] == "1"

        validateKey(openSubtitlesKey)
        validateKey(subdlKey)
        if (username.length > MAX_USERNAME || password.length > MAX_PASSWORD) {
            throw ValidationException(labels.tooLong)
        }
        if (username.any { it.isISOControl() } || password.any { it.isISOControl() }) {
            throw ValidationException(labels.genericError)
        }

        // Resolve the login change before writing anything, so a bad login leaves keys untouched.
        val loginAction: LoginAction = when {
            clearLogin -> LoginAction.Clear
            username.isEmpty() && password.isEmpty() -> LoginAction.Keep
            else -> {
                val effectiveUser = username.ifEmpty { current.openSubtitlesUsername }
                when {
                    effectiveUser.isBlank() -> throw ValidationException(labels.usernameRequired)
                    password.isNotEmpty() -> LoginAction.Set(effectiveUser, password)
                    effectiveUser == current.openSubtitlesUsername && current.hasOpenSubtitlesPassword -> LoginAction.Keep
                    else -> throw ValidationException(labels.passwordRequired)
                }
            }
        }

        val keyChanged = openSubtitlesKey.isNotEmpty() && openSubtitlesKey != current.openSubtitlesApiKey
        val subdlChanged = subdlKey.isNotEmpty() && subdlKey != current.subdlApiKey
        val loginChanged = loginAction !is LoginAction.Keep

        // Saved on an app-lifetime scope so closing the QR mid-request cannot cancel a half-written save.
        val job = saveScope.async {
            if (keyChanged) store.setOpenSubtitlesApiKey(openSubtitlesKey)
            if (subdlChanged) store.setSubdlApiKey(subdlKey)
            when (loginAction) {
                LoginAction.Keep -> Unit
                LoginAction.Clear -> store.clearOpenSubtitlesLogin()
                is LoginAction.Set -> store.setOpenSubtitlesLogin(loginAction.username, loginAction.password)
            }
        }
        runBlocking { withTimeout(SAVE_TIMEOUT_MS) { job.await() } }
        return Saved(
            openSubtitlesKeyChanged = keyChanged,
            openSubtitlesLoginChanged = loginChanged,
            subdlKeyChanged = subdlChanged
        )
    }

    private sealed interface LoginAction {
        data object Keep : LoginAction
        data object Clear : LoginAction
        class Set(val username: String, val password: String) : LoginAction
    }

    private fun validateKey(key: String) {
        if (key.isEmpty()) return
        if (key.length > MAX_KEY) throw ValidationException(labels.tooLong)
        if (!KEY_PATTERN.matches(key)) throw ValidationException(labels.invalidKey)
    }

    private fun currentSettings(): SubtitleSourceSettings? = try {
        runBlocking(Dispatchers.IO) { withTimeoutOrNull(READ_TIMEOUT_MS) { store.current() } }
    } catch (_: Exception) {
        null
    }

    private fun page(
        status: Response.Status,
        message: String?,
        isError: Boolean,
        settings: SubtitleSourceSettings?
    ): Response = newFixedLengthResponse(status, "text/html; charset=utf-8", html(message, isError, settings)).apply {
        addHeader("Cache-Control", "no-store")
        addHeader("Referrer-Policy", "no-referrer")
        addHeader("X-Content-Type-Options", "nosniff")
        addHeader("Connection", "close")
    }

    private fun html(message: String?, isError: Boolean, settings: SubtitleSourceSettings?): String {
        val lang = escape(Locale.getDefault().toLanguageTag())
        val banner = message?.let {
            """<p class="${if (isError) "msg err" else "msg ok"}">${escape(it)}</p>"""
        }.orEmpty()
        val form = if (settings == null) "" else {
            val osKeyPlaceholder = if (settings.openSubtitlesApiKey.isNotBlank()) labels.keySetPlaceholder else labels.keyUnsetPlaceholder
            val subdlKeyPlaceholder = if (settings.subdlApiKey.isNotBlank()) labels.keySetPlaceholder else labels.keyUnsetPlaceholder
            val passwordPlaceholder = if (settings.hasOpenSubtitlesPassword) labels.passwordSetPlaceholder else ""
            """
            <form method="post" accept-charset="utf-8" autocomplete="off">
            <fieldset><legend>OpenSubtitles.com</legend>
            <label for="$FIELD_OS_KEY">${escape(labels.openSubtitlesKey)}</label>
            <input id="$FIELD_OS_KEY" name="$FIELD_OS_KEY" maxlength="$MAX_KEY" autocapitalize="off" autocorrect="off" spellcheck="false" placeholder="${escape(osKeyPlaceholder)}">
            <small>${escape(labels.openSubtitlesKeyHelp)}</small>
            <label for="$FIELD_OS_USER">${escape(labels.openSubtitlesUser)}</label>
            <input id="$FIELD_OS_USER" name="$FIELD_OS_USER" maxlength="$MAX_USERNAME" autocapitalize="off" autocorrect="off" spellcheck="false" value="${escape(settings.openSubtitlesUsername)}">
            <label for="$FIELD_OS_PASS">${escape(labels.openSubtitlesPassword)}</label>
            <input id="$FIELD_OS_PASS" name="$FIELD_OS_PASS" type="password" maxlength="$MAX_PASSWORD" autocomplete="new-password" placeholder="${escape(passwordPlaceholder)}">
            <label class="check"><input type="checkbox" name="$FIELD_OS_CLEAR" value="1"> ${escape(labels.clearLogin)}</label>
            <p class="credit">${escape(labels.credit)}</p>
            </fieldset>
            <fieldset><legend>SubDL</legend>
            <label for="$FIELD_SUBDL_KEY">${escape(labels.subdlKey)}</label>
            <input id="$FIELD_SUBDL_KEY" name="$FIELD_SUBDL_KEY" maxlength="$MAX_KEY" autocapitalize="off" autocorrect="off" spellcheck="false" placeholder="${escape(subdlKeyPlaceholder)}">
            <small>${escape(labels.subdlKeyHelp)}</small>
            </fieldset>
            <button type="submit">${escape(labels.save)}</button>
            </form>
            """.trimIndent()
        }
        val intro = if (settings == null) "" else "<p>${escape(labels.intro)}</p>"
        return """
            <!doctype html><html lang="$lang"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <meta name="robots" content="noindex">
            <title>${escape(labels.pageTitle)}</title>
            <style>
            body{font:17px system-ui,sans-serif;max-width:36em;margin:0 auto;padding:1em;background:#151515;color:#fff}
            h1{font-size:1.4em}fieldset{border:1px solid #444;border-radius:10px;margin:1em 0;padding:.6em 1em 1em}
            legend{font-weight:600;padding:0 .4em}label{display:block;margin-top:.9em}
            input:not([type=checkbox]){box-sizing:border-box;width:100%;font:inherit;padding:.55em;margin-top:.3em;border-radius:8px;border:1px solid #555;background:#222;color:#fff}
            label.check{display:flex;gap:.5em;align-items:center}small,.credit{display:block;color:#aaa;margin-top:.4em}
            button{font:inherit;width:100%;padding:.8em;margin-top:.5em;border:0;border-radius:10px;background:#3d7bfd;color:#fff}
            .msg{padding:.7em 1em;border-radius:8px}.ok{background:#1d4d2a}.err{background:#5a1f1f}
            </style></head><body>
            <h1>${escape(labels.pageTitle)}</h1>
            $banner
            $intro
            $form
            </body></html>
        """.trimIndent()
    }

    private fun escape(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    companion object {
        const val VALID_FOR_MS = 10 * 60_000L
        private const val MAX_BODY_BYTES = 8 * 1024
        private const val MAX_SUBMISSIONS = 30
        private const val MAX_KEY = 128
        private const val MAX_USERNAME = 100
        private const val MAX_PASSWORD = 128
        private const val SAVE_TIMEOUT_MS = 10_000L
        private const val READ_TIMEOUT_MS = 3_000L
        private val KEY_PATTERN = Regex("^[A-Za-z0-9._-]+$")

        private const val FIELD_OS_KEY = "os_key"
        private const val FIELD_OS_USER = "os_user"
        private const val FIELD_OS_PASS = "os_pass"
        private const val FIELD_OS_CLEAR = "os_clear"
        private const val FIELD_SUBDL_KEY = "subdl_key"
        private val KNOWN_FIELDS = setOf(FIELD_OS_KEY, FIELD_OS_USER, FIELD_OS_PASS, FIELD_OS_CLEAR, FIELD_SUBDL_KEY)

        /** App-lifetime scope: a save that started must finish even if the overlay is closed. */
        private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
