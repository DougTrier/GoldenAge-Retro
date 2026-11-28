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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMPLEMENTATION-BASELINE-495 on a device: Android's real PackageInstaller sessions. Every case is refused before
 * commit, so nothing is ever installed and no confirmation is shown; afterwards this app holds no session at all.
 * The committed path (confirm, cancel, success) needs a host-driven two-version run and is not exercised here.
 */
@RunWith(AndroidJUnit4::class)
class UpdateInstallerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val installer = context.packageManager.packageInstaller
    private val directory = UpdateDownloader.directory(context)
    private lateinit var staged: File

    @Before fun stage() {
        UpdateStaging.clear(directory)
        staged = File(directory, UpdateStaging.CANDIDATE).apply { writeBytes(File(context.applicationInfo.sourceDir).readBytes()) }
    }

    @After fun clean() {
        installer.mySessions.forEach {
            // Already removed by Android after the installer abandoned it: nothing left to abandon.
            try { installer.abandonSession(it.sessionId) } catch (_: SecurityException) { }
        }
        UpdateStaging.clear(directory)
    }

    /**
     * Android removes an abandoned session on its own handler thread, so the list can still show it for a moment
     * after the abandon returned (API 37, 2026-10-10). Waits, within a bound, for this app to hold no session; a
     * session that was never abandoned still fails.
     */
    private fun assertNoSessionHeld() {
        val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
        while (installer.mySessions.isNotEmpty() && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
        assertTrue(installer.mySessions.toString(), installer.mySessions.isEmpty())
    }

    private fun sha256(bytes: ByteArray) = UpdateAdmission.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    @Test fun bytesThatDifferFromTheAdmittedDigestAreNeverCommitted() {
        val admitted = Admission.Admitted(1, sha256("other bytes".toByteArray()), staged.length())
        assertEquals(UpdateInstaller.Started.Failed(UpdateFailure.ALTERED), UpdateInstaller.start(context, staged, admitted))
        assertNoSessionHeld()
    }

    @Test fun aFileLongerThanAdmittedIsNeverCommitted() {
        val admitted = Admission.Admitted(1, sha256(staged.readBytes()), staged.length() - 1)
        assertEquals(UpdateInstaller.Started.Failed(UpdateFailure.ALTERED), UpdateInstaller.start(context, staged, admitted))
        assertNoSessionHeld()
    }

    @Test fun aSessionLeftByAnEarlierProcessIsAbandoned() {
        val left = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(context.packageName) })
        assertTrue(installer.mySessions.any { it.sessionId == left })
        val admitted = Admission.Admitted(1, sha256("other bytes".toByteArray()), staged.length())
        assertEquals(UpdateInstaller.Started.Failed(UpdateFailure.ALTERED), UpdateInstaller.start(context, staged, admitted))
        assertNoSessionHeld()
    }
}
