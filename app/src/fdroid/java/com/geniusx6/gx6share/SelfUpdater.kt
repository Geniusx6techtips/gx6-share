// Share GX6 — F-Droid flavour updater stub.
// The F-Droid build contains NO self-updater: no update check, no
// APK download, no install prompt — updates come from F-Droid
// itself. This stub keeps the same API as the github flavour so
// shared code compiles unchanged, but it can never touch the
// network for updates. The fdroid manifest also removes
// REQUEST_INSTALL_PACKAGES and the update-APK provider, and
// ApkProvider/UpdateLogic are excluded from this flavour in
// app/build.gradle.kts. INTERNET stays: Android requires it for
// the local Wi-Fi sockets that are this app's whole purpose; the
// fdroid build only ever talks to devices on the local network.
// Copyright (c) 2026 GeniusX6 (Adhip Pandey) — free, unlimited.
package com.geniusx6.gx6share

import android.app.Activity
import android.content.SharedPreferences

object SelfUpdater {
    const val enabled = false

    fun maybeCheck(activity: Activity, prefs: SharedPreferences, version: String,
                   manual: Boolean, setStatus: (String) -> Unit,
                   refresh: () -> Unit, toast: (String) -> Unit) {
        if (manual) {
            setStatus("Updates come from F-Droid.")
            refresh()
        }
    }
}
