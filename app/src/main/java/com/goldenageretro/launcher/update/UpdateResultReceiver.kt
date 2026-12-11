/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Parcelable

/**
 * Android installer's answer for an update session this app committed (IMPLEMENTATION-BASELINE-495). Declared with
 * `exported="false"` and no intent filter, so only this app's own PendingIntent reaches it. It only reports: the
 * confirmation Android asks for is opened by the Updates page while the user is on it, never from here.
 */
class UpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UpdateInstaller.ACTION) return
        val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val confirmation = if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) confirmation(intent) else null
        UpdateController.installerAnswered(session, status, confirmation)
        // An update a friend sent (baseline 1071): each acts only on its own session.
        FriendUpdate.installerAnswered(session, status, confirmation)
        // Verified official emulator installs/updates (INV-916): foreground UI opens confirmation only.
        EmulatorPackageInstaller.installerAnswered(session, status, confirmation)
    }

    // The typed form only from Android 14: on 13 it has a platform bug that AndroidX avoids too (INV-865). Below 14 the
    // untyped form, its type checked here.
    @Suppress("DEPRECATION")
    private fun confirmation(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else intent.getParcelableExtra<Parcelable>(Intent.EXTRA_INTENT) as? Intent
}
