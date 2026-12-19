package com.example.download

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.app.ActivityCompat
import java.io.File

/**
 * Shared download storage resolution + runtime permission helpers for AnyFilm.
 *
 * Android 11+ refuses writes into the shared Movies/AnyFilm folder until the app holds
 * All-files access (MANAGE_EXTERNAL_STORAGE). Android 6..10 need the legacy
 * WRITE_EXTERNAL_STORAGE runtime grant. Every directory is verified with a real
 * create probe because scoped storage can report exists()/canWrite() while still
 * failing file creation with EPERM.
 */
object DownloadStorageAccess {
    const val APP_FOLDER = "AnyFilm"
    const val REQUEST_WRITE_STORAGE = 102

    /** Public Movies/AnyFilm folder only when writable; otherwise app-specific, then internal. */
    fun directory(context: Context, storageMode: String): File {
        if (storageMode == "sdcard") {
            try {
                val extDirs = context.getExternalFilesDirs(Environment.DIRECTORY_MOVIES)
                if (extDirs != null && extDirs.size > 1) {
                    for (i in 1 until extDirs.size) {
                        val root = extDirs[i] ?: continue
                        if (Environment.getExternalStorageState(root) != Environment.MEDIA_MOUNTED) continue
                        val sdDir = File(root, APP_FOLDER)
                        if (writable(sdDir)) return sdDir
                    }
                }
            } catch (_: Throwable) {}
        }

        try {
            val pubBase = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            if (pubBase != null) {
                val pubDir = File(pubBase, APP_FOLDER)
                if (hasPublicStorageAccess() && writable(pubDir)) return pubDir
            }
        } catch (_: Throwable) {}

        try {
            val appExt = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            if (appExt != null) {
                val appDir = File(appExt, APP_FOLDER)
                if (writable(appDir)) return appDir
            }
        } catch (_: Throwable) {}

        val internalDir = File(context.filesDir, APP_FOLDER)
        if (!internalDir.exists()) internalDir.mkdirs()
        return internalDir
    }

    fun hasPublicStorageAccess(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    /** True while the shared public folder cannot be written because a permission is missing. */
    fun needsPublicStorageAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return !Environment.isExternalStorageManager()
        }
        return context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
    }

    fun requestPublicStorageAccess(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appIntent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(appIntent)
            } catch (_: Throwable) {
                try {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (_: Throwable) {}
            }
        } else {
            val activity = findActivity(context)
            if (activity != null) {
                ActivityCompat.requestPermissions(
                    activity,
                    arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                    REQUEST_WRITE_STORAGE
                )
            } else {
                try {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (_: Throwable) {}
            }
        }
    }

    private fun findActivity(context: Context?): Activity? {
        var current = context
        while (current != null) {
            if (current is Activity) return current
            current = (current as? android.content.ContextWrapper)?.baseContext
        }
        return null
    }

    fun writable(dir: File): Boolean {
        return try {
            if (!dir.isDirectory && !dir.mkdirs()) return false
            val probe = File(dir, ".write_probe_${System.nanoTime()}")
            if (probe.createNewFile()) {
                probe.delete()
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }
}
