package com.nuvio.tv.core.subtitles.storage

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build

/**
 * Detects whether the system document picker (SAF / DocumentsUI) or any GET_CONTENT
 * handler is really usable. Many TV builds ship `com.android.frameworkpackagestubs`,
 * whose stub activities resolve the intent but only show "no app" or finish at once.
 */
object SystemSubtitlePicker {
    private const val STUB_PACKAGE = "com.android.frameworkpackagestubs"

    fun hasRealDocumentPicker(context: Context): Boolean {
        val packageManager = context.packageManager ?: return false
        val intents = listOf(
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*"),
            Intent(Intent.ACTION_GET_CONTENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
        )
        return intents.any { intent ->
            queryActivities(packageManager, intent).any(::isRealHandler)
        }
    }

    private fun queryActivities(packageManager: PackageManager, intent: Intent): List<ResolveInfo> =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        } catch (_: Exception) {
            emptyList()
        }

    private fun isRealHandler(info: ResolveInfo): Boolean {
        val activity = info.activityInfo ?: return false
        if (!activity.enabled) return false
        if (activity.applicationInfo?.enabled == false) return false
        val packageName = activity.packageName.orEmpty()
        val className = activity.name.orEmpty()
        if (packageName.isBlank() || packageName == STUB_PACKAGE) return false
        if (className.contains("Stub", ignoreCase = true)) return false
        return true
    }
}
