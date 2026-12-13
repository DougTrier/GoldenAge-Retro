/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.pm.PackageInstaller
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in on the disposable emulator. No APK is supplied, so Android cannot install anything. */
@RunWith(AndroidJUnit4::class)
class SystemInstallerCallbackTest {
    @Test fun emptySessionReturnsAnActualRejectionThroughThePrivateReceiver() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("emptySession") == "disposable")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        check(app.packageName == "com.goldenageretro.launcher.proof")
        val installer = app.packageManager.packageInstaller
        val target = "test.install.empty" + UUID.randomUUID().toString().replace("-", "")
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(target)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val owner = EmulatorPackageInstaller
        check(owner.events.value == null)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                check(owner.claimSession(EmulatorInstallEvent.Confirming(target, id, "Empty session", null)))
                session.commit(UpdateInstaller.commitSessionSender(app, id))
            }
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (owner.events.value is EmulatorInstallEvent.Confirming && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(50)
            }
            val answer = checkNotNull(owner.events.value)
            assertEquals(id, answer.sessionId)
            assertEquals(target, answer.entryId)
            assertTrue("Expected Android to reject the empty session", answer is EmulatorInstallEvent.Failed)
        } finally {
            owner.events.value?.takeIf { it.sessionId == id }?.let { owner.clearEvent(it) }
            if (installer.mySessions.any { it.sessionId == id && it.appPackageName == target }) {
                try {
                    installer.abandonSession(id)
                } catch (_: SecurityException) {
                    // Android may remove it between listing the session and abandoning it.
                }
            }
            val deadline = SystemClock.elapsedRealtime() + 5_000
            while (installer.mySessions.any { it.sessionId == id } && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(50)
            }
            check(installer.mySessions.none { it.sessionId == id })
        }
    }
}
