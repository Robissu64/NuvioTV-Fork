package com.nuvio.tv.core.subtitles.storage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Storage permission helpers for the on-TV subtitle file browser. */
object SubtitleStorageAccess {

    /** Runtime permission that exposes subtitle files: subtitles ride on video access on API 33+. */
    fun readPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            try {
                Environment.isExternalStorageManager()
            } catch (_: Exception) {
                false
            }

    fun hasReadPermission(context: Context): Boolean =
        hasAllFilesAccess() || try {
            ContextCompat.checkSelfPermission(context, readPermission()) == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }

    /**
     * True when Android filters non-media files out of shared storage listings (scoped
     * storage, API 29+) and the app does not hold MANAGE_EXTERNAL_STORAGE.
     */
    fun isScopedStorageLimited(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !hasAllFilesAccess()

    /** The settings screen that grants "All files access", or null when this device has none. */
    fun allFilesAccessIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val packageManager = context.packageManager ?: return null
        val candidates = listOf(
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.fromParts("package", context.packageName, null)
            ),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        )
        return candidates.firstOrNull { intent ->
            try {
                intent.resolveActivity(packageManager) != null
            } catch (_: Exception) {
                false
            }
        }
    }

    fun appDetailsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        )

    fun adbGrantCommand(context: Context): String =
        "adb shell appops set ${context.packageName} MANAGE_EXTERNAL_STORAGE allow"
}
