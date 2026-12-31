// Share GX6 — GitHub flavour self-updater.
// Checks GitHub Releases, downloads the APK and offers Android's
// install prompt. This file exists only in the github flavour; the
// fdroid flavour has a no-op stub with no network or install code,
// and its manifest removes REQUEST_INSTALL_PACKAGES. INTERNET is
// kept in both flavours because local Wi-Fi sockets need it.
// Copyright (c) 2026 GeniusX6 (Adhip Pandey) — free, unlimited.
package com.geniusx6.gx6share

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

object SelfUpdater {
    const val enabled = true

    fun maybeCheck(activity: Activity, prefs: SharedPreferences, version: String,
                       manual: Boolean, setStatus: (String) -> Unit,
                       refresh: () -> Unit, toast: (String) -> Unit) {
        val now = System.currentTimeMillis()
        val last = prefs.getLong("lastUpdateCheck", 0)
        if (!manual && now - last < 6 * 60 * 60 * 1000L) return
        prefs.edit().putLong("lastUpdateCheck", now).apply()
        if (manual) { setStatus("Checking for updates…"); refresh() }
        Thread {
            try {
                val conn = URL(
                    "https://api.github.com/repos/Geniusx6techtips/gx6-share/releases/latest"
                ).openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "GX6-Share/$version")
                if (conn.responseCode != 200) {
                    if (manual) activity.runOnUiThread { setStatus("Could not check right now — check your internet connection and try again."); refresh() }
                    return@Thread
                }
                val json = conn.inputStream.bufferedReader().readText()
                val release = UpdateLogic.parseRelease(json)
                activity.runOnUiThread {
                    when {
                        release == null ->
                            if (manual) { setStatus("Could not read the latest release info."); refresh() }
                        UpdateLogic.isNewer(release.version, version) -> promptUpdate(activity, version, toast, release)
                        manual -> { setStatus("Share GX6 $version is up to date."); refresh() }
                    }
                }
            } catch (e: Exception) {
                if (manual) activity.runOnUiThread { setStatus("Could not check right now — check your internet connection and try again."); refresh() }
            }
        }.start()
    }

    private fun promptUpdate(activity: Activity, version: String,
                                 toast: (String) -> Unit, release: ReleaseInfo) {
        val notes = UpdateLogic.notesSummary(release.notes)
        AlertDialog.Builder(activity)
            .setTitle("Share GX6 ${release.version} is available")
            .setMessage(
                (if (notes.isNotBlank()) "$notes\n\n" else "") +
                "Download and install? Android will ask you to tap Install once.")
            .setPositiveButton("Download & install") { _, _ -> downloadUpdate(activity, version, toast, release) }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun downloadUpdate(activity: Activity, version: String,
                                   toast: (String) -> Unit, release: ReleaseInfo) {
        val asset = release.apk
        if (asset == null) {
            toast("That release has no APK attached yet.")
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity)
                .setTitle("Allow installs from Share GX6")
                .setMessage(
                    "Android needs your permission for Share GX6 to install its " +
                    "own update. Turn on \"Allow from this source\", come back, " +
                    "and tap Check for updates again.")
                .setPositiveButton("Open settings") { _, _ ->
                    try {
                        activity.startActivity(Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")))
                    } catch (e: Exception) {
                        toast("Open Settings → Apps → Share GX6 → Install unknown apps")
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val progress = AlertDialog.Builder(activity)
            .setTitle("Downloading Share GX6 ${release.version}")
            .setMessage("Starting…")
            .setCancelable(false)
            .create()
        progress.show()
        val cancelled = AtomicBoolean(false)
        progress.setButton(AlertDialog.BUTTON_NEGATIVE, "Cancel") { _, _ -> cancelled.set(true) }
        Thread {
            try {
                val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
                val dest = File(dir, FileNames.sanitize(asset.name))
                val conn = URL(asset.downloadUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 120_000
                conn.setRequestProperty("User-Agent", "GX6-Share/$version")
                val total = if (asset.sizeBytes > 0) asset.sizeBytes else conn.contentLengthLong
                var done = 0L
                conn.inputStream.use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelled.get()) throw InterruptedException("cancelled")
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                activity.runOnUiThread { progress.setMessage("$pct% of ${humanSize(total)}") }
                            }
                        }
                    }
                }
                if (total > 0 && dest.length() != total) {
                    throw IllegalStateException("download size mismatch")
                }
                activity.runOnUiThread {
                    progress.dismiss()
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(ApkProvider.uriFor(dest),
                            "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        activity.startActivity(intent)
                    } catch (e: Exception) {
                        toast("Downloaded, but Android could not open the installer.")
                    }
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    progress.dismiss()
                    if (!cancelled.get()) toast("Update download failed. Try again later.")
                }
            }
        }.start()
    }
}
