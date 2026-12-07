
package com.zexi.tv

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.ProgressBar
import android.widget.Toast
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings
import java.io.File

object AppConfig {

    private const val K_LANGUAGES = "languages"
    private const val K_MAX_ROW = "max_row_movies"
    private const val K_ACCENT = "accent_color"

    private const val K_ANN_ID = "announcement_id"
    private const val K_ANN_TITLE = "announcement_title"
    private const val K_ANN_MSG = "announcement_message"

    private const val K_MAINT = "maintenance_mode"
    private const val K_MAINT_MSG = "maintenance_message"

    private const val K_LATEST = "latest_version_code"
    private const val K_MIN = "min_version_code"
    private const val K_UPDATE_URL = "update_url"
    private const val K_UPDATE_MSG = "update_message"

    private const val FETCH_INTERVAL_SEC = 0L

    private val rc: FirebaseRemoteConfig
        get() = FirebaseRemoteConfig.getInstance()

    fun init(onUpdated: () -> Unit = {}) {

        rc.setConfigSettingsAsync(
            FirebaseRemoteConfigSettings.Builder()
                .setMinimumFetchIntervalInSeconds(FETCH_INTERVAL_SEC)
                .build()
        ).addOnCompleteListener {

            rc.setDefaultsAsync(
                mapOf(
                    K_LANGUAGES to "All,English,Hindi,Tamil,Telugu",
                    K_MAX_ROW to 10L,
                    K_ACCENT to "#E5B03C",
                    K_ANN_ID to "",
                    K_ANN_TITLE to "",
                    K_ANN_MSG to "",
                    K_MAINT to false,
                    K_MAINT_MSG to "We are updating ZexiTV. Please come back soon.",
                    K_LATEST to 0L,
                    K_MIN to 0L,
                    K_UPDATE_URL to "",
                    K_UPDATE_MSG to "A new version of ZexiTV is available."
                )
            ).addOnCompleteListener {

                rc.fetchAndActivate().addOnCompleteListener {
                    onUpdated()
                }
            }
        }
    }

    // REMOTE CONFIG VALUES

    val languages: List<String>
        get() = rc.getString(K_LANGUAGES)
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf("All") }

    val maxRowMovies: Int
        get() = rc.getLong(K_MAX_ROW)
            .toInt()
            .coerceIn(1, 50)

    // DYNAMIC THEME COLOR

    val accentColor: Int
        get() = try {
            Color.parseColor(rc.getString(K_ACCENT))
        } catch (e: Exception) {
            Color.parseColor("#E5B03C")
        }

    val accentColorHex: String
        get() = rc.getString(K_ACCENT).takeIf {
            try {
                Color.parseColor(it)
                true
            } catch (e: Exception) {
                false
            }
        } ?: "#E5B03C"

    // MAINTENANCE / UPDATE / ANNOUNCEMENT

    fun showMessagesIfAny(activity: Activity) {

        if (activity.isFinishing || activity.isDestroyed) return

        if (rc.getBoolean(K_MAINT)) {

            AlertDialog.Builder(activity)
                .setTitle("Maintenance")
                .setMessage(rc.getString(K_MAINT_MSG))
                .setCancelable(false)
                .setPositiveButton("Close") { _, _ ->
                    activity.finishAffinity()
                }
                .show()

            return
        }

        val current = currentVersionCode(activity)
        val latest = rc.getLong(K_LATEST)
        val minimum = rc.getLong(K_MIN)
        val url = rc.getString(K_UPDATE_URL)
        val updateMessage = rc.getString(K_UPDATE_MSG)

        if (url.isNotBlank()) {

            // FORCED UPDATE

            if (minimum > 0 && current < minimum) {

                AlertDialog.Builder(activity)
                    .setTitle("Update required")
                    .setMessage(updateMessage)
                    .setCancelable(false)
                    .setPositiveButton("Update", null)
                    .create()
                    .also { dialog ->

                        dialog.setOnShowListener {
                            dialog.getButton(
                                AlertDialog.BUTTON_POSITIVE
                            ).setOnClickListener {
                                startApkDownload(
                                    activity,
                                    url
                                )
                            }
                        }

                        dialog.show()
                    }

                return
            }

            // OPTIONAL UPDATE

            if (latest > 0 && current < latest) {

                val prefs = activity.getSharedPreferences(
                    "app_config",
                    Activity.MODE_PRIVATE
                )

                val latestText = latest.toString()

                if (
                    prefs.getString("skipped_update", "") != latestText
                ) {

                    AlertDialog.Builder(activity)
                        .setTitle("Update available")
                        .setMessage(updateMessage)
                        .setPositiveButton("Update") { _, _ ->
                            startApkDownload(activity, url)
                        }
                        .setNegativeButton("Later") { _, _ ->
                            prefs.edit()
                                .putString("skipped_update", latestText)
                                .apply()
                        }
                        .show()

                    return
                }
            }
        }

        // ANNOUNCEMENT

        val id = rc.getString(K_ANN_ID)
        val message = rc.getString(K_ANN_MSG)

        if (id.isBlank() || message.isBlank()) return

        val prefs = activity.getSharedPreferences(
            "app_config",
            Activity.MODE_PRIVATE
        )

        if (prefs.getString("seen_announcement", "") == id) return

        AlertDialog.Builder(activity)
            .setTitle(
                rc.getString(K_ANN_TITLE).ifBlank { "ZexiTV" }
            )
            .setMessage(message)
            .setPositiveButton("OK") { _, _ ->
                prefs.edit()
                    .putString("seen_announcement", id)
                    .apply()
            }
            .show()
    }

    // DOWNLOAD APK INSIDE THE APP

    private fun startApkDownload(
        activity: Activity,
        url: String
    ) {

        if (activity.isFinishing || activity.isDestroyed) return

        if (!url.startsWith("https://")) {
            Toast.makeText(
                activity,
                "Invalid update download link",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        // Android 8+ requires permission to request APK installation.

        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {

            Toast.makeText(
                activity,
                "Allow ZexiTV to install updates, then tap Update again.",
                Toast.LENGTH_LONG
            ).show()

            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )

            activity.startActivity(settingsIntent)
            return
        }

        try {

            val downloadManager =
                activity.getSystemService(Context.DOWNLOAD_SERVICE)
                        as DownloadManager

            val apkFile = File(
                activity.getExternalFilesDir(
                    Environment.DIRECTORY_DOWNLOADS
                ),
                "zexitv-update.apk"
            )

            // Remove an older test APK if it exists.
            apkFile.delete()

            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle("ZexiTV Update")
                .setDescription("Downloading the latest ZexiTV version...")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                .setDestinationInExternalFilesDir(
                    activity,
                    Environment.DIRECTORY_DOWNLOADS,
                    "zexitv-update.apk"
                )

            val downloadId = downloadManager.enqueue(request)

            showDownloadProgress(
                activity,
                downloadManager,
                downloadId
            )

        } catch (e: Exception) {

            Toast.makeText(
                activity,
                "Unable to start download: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // IN-APP DOWNLOAD PROGRESS

    private fun showDownloadProgress(
        activity: Activity,
        downloadManager: DownloadManager,
        downloadId: Long
    ) {

        val progressBar = ProgressBar(
            activity,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progress = 0
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Downloading ZexiTV")
            .setMessage("Preparing download...")
            .setView(progressBar)
            .setCancelable(false)
            .create()

        val handler = Handler(Looper.getMainLooper())

        val progressRunnable = object : Runnable {

            override fun run() {

                if (activity.isFinishing || activity.isDestroyed) {
                    handler.removeCallbacks(this)
                    return
                }

                var completed = false

                try {

                    val query = DownloadManager.Query()
                        .setFilterById(downloadId)

                    downloadManager.query(query)?.use { cursor ->

                        if (cursor.moveToFirst()) {

                            val status = cursor.getInt(
                                cursor.getColumnIndexOrThrow(
                                    DownloadManager.COLUMN_STATUS
                                )
                            )

                            val downloaded = cursor.getLong(
                                cursor.getColumnIndexOrThrow(
                                    DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR
                                )
                            )

                            val total = cursor.getLong(
                                cursor.getColumnIndexOrThrow(
                                    DownloadManager.COLUMN_TOTAL_SIZE_BYTES
                                )
                            )

                            if (total > 0) {

                                val percent =
                                    ((downloaded * 100) / total)
                                        .toInt()
                                        .coerceIn(0, 100)

                                progressBar.progress = percent
                                dialog.setMessage(
                                    "Downloading update... $percent%"
                                )
                            } else {
                                dialog.setMessage("Downloading update...")
                            }

                            when (status) {

                                DownloadManager.STATUS_SUCCESSFUL -> {
                                    completed = true
                                }

                                DownloadManager.STATUS_FAILED -> {

                                    handler.removeCallbacks(this)
                                    dialog.dismiss()

                                    Toast.makeText(
                                        activity,
                                        "Download failed. Please try again.",
                                        Toast.LENGTH_LONG
                                    ).show()

                                    return
                                }
                            }

                        } else {

                            handler.removeCallbacks(this)
                            dialog.dismiss()

                            Toast.makeText(
                                activity,
                                "Download not found. Please try again.",
                                Toast.LENGTH_LONG
                            ).show()

                            return
                        }
                    }

                } catch (e: Exception) {

                    handler.removeCallbacks(this)
                    dialog.dismiss()

                    Toast.makeText(
                        activity,
                        "Download error: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()

                    return
                }

                if (completed) {

                    handler.removeCallbacks(this)
                    dialog.dismiss()

                    installDownloadedApk(
                        activity,
                        downloadManager,
                        downloadId
                    )

                } else {

                    handler.postDelayed(this, 500)
                }
            }
        }

        dialog.setOnDismissListener {
            handler.removeCallbacks(progressRunnable)
        }

        dialog.show()
        handler.post(progressRunnable)
    }

    // OPEN ANDROID INSTALLATION SCREEN

    private fun installDownloadedApk(
        activity: Activity,
        downloadManager: DownloadManager,
        downloadId: Long
    ) {

        if (activity.isFinishing || activity.isDestroyed) return

        try {

            val apkUri =
                downloadManager.getUriForDownloadedFile(downloadId)

            if (apkUri == null) {

                Toast.makeText(
                    activity,
                    "APK download completed, but file was not found.",
                    Toast.LENGTH_LONG
                ).show()

                return
            }

            val installIntent = Intent(
                Intent.ACTION_VIEW
            ).apply {

                setDataAndType(
                    apkUri,
                    "application/vnd.android.package-archive"
                )

                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            activity.startActivity(installIntent)

        } catch (e: Exception) {

            Toast.makeText(
                activity,
                "Unable to open installer: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // CURRENT APP VERSION

    @Suppress("DEPRECATION")
    private fun currentVersionCode(activity: Activity): Long {

        return try {

            val info = activity.packageManager.getPackageInfo(
                activity.packageName,
                0
            )

            if (Build.VERSION.SDK_INT >= 28) {
                info.longVersionCode
            } else {
                info.versionCode.toLong()
            }

        } catch (e: Exception) {

            Long.MAX_VALUE
        }
    }
}
