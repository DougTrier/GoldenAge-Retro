/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.ContextWrapper
import android.content.pm.PackageInstaller
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMPLEMENTATION-BASELINE-495 on a device: Android's real PackageInstaller sessions. Every case is refused before
 * commit, so nothing is ever installed. Each test uses its own target names and private candidate copy.
 * The committed path (confirm, cancel, success) needs a host-driven two-version run and is not exercised here.
 */
@RunWith(AndroidJUnit4::class)
class UpdateInstallerTest {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private val target = "test.install.probe" + UUID.randomUUID().toString().replace("-", "")
    private val other = "$target.other"
    private val context = object : ContextWrapper(real) {
        override fun getPackageName(): String = target
    }
    private val installer = context.packageManager.packageInstaller
    private val ownedIds = mutableSetOf<Int>()
    private lateinit var staged: File
    private lateinit var stagedSha256: String

    @Before fun stage() {
        staged = File.createTempFile("installer-test-", ".apk", real.cacheDir)
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(File(real.applicationInfo.sourceDir).inputStream(), digest).use { input ->
            staged.outputStream().use { output -> input.copyTo(output) }
        }
        stagedSha256 = UpdateAdmission.hex(digest.digest())
    }

    @After fun clean() {
        try {
            for (session in installer.mySessions) {
                if (session.sessionId !in ownedIds && session.appPackageName != target) continue
                check(!session.isCommitted)
                try {
                    installer.abandonSession(session.sessionId)
                } catch (_: SecurityException) {
                    // Android may already have removed it. Check the resulting state below.
                }
            }
            assertNoSessionHeld(includeOther = true)
        } finally {
            if (::staged.isInitialized) staged.delete()
        }
    }

    private fun createTestSession(packageName: String): Int {
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(packageName)
        val id = installer.createSession(params)
        ownedIds += id
        assertTrue(installer.mySessions.any { it.sessionId == id && it.appPackageName == packageName })
        return id
    }

    /**
     * Android removes an abandoned session on its own handler thread, so the list can still show it for a moment
     * after the abandon returned (API 37, 2026-10-10). Only this test's target must disappear.
     */
    private fun assertNoSessionHeld(includeOther: Boolean = false) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
        fun stillHeld() = installer.mySessions.any {
            it.appPackageName == target || (includeOther && it.sessionId in ownedIds)
        }
        while (stillHeld() && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
        assertTrue("A test install session was left behind", !stillHeld())
    }

    private fun sha256(bytes: ByteArray) = UpdateAdmission.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun assertRejected(admitted: Admission.Admitted) {
        val result = UpdateInstaller.start(context, staged, admitted) { error("Rejected bytes reached commit") }
        assertEquals(UpdateInstaller.Started.Failed(UpdateFailure.ALTERED), result)
        assertNoSessionHeld()
    }

    @Test fun bytesThatDifferFromTheAdmittedDigestAreNeverCommitted() {
        assertRejected(Admission.Admitted(1, sha256("other bytes".toByteArray()), staged.length()))
    }

    @Test fun aFileLongerThanAdmittedIsNeverCommitted() {
        assertRejected(Admission.Admitted(1, stagedSha256, staged.length() - 1))
    }

    @Test fun aSessionLeftByAnEarlierProcessIsAbandoned() {
        createTestSession(target)
        assertRejected(Admission.Admitted(1, sha256("other bytes".toByteArray()), staged.length()))
    }

    @Test fun aRejectedInstallPreservesAnUnrelatedSession() {
        val unrelated = createTestSession(other)
        assertRejected(Admission.Admitted(1, sha256("other bytes".toByteArray()), staged.length()))
        assertTrue(installer.mySessions.any { it.sessionId == unrelated && it.appPackageName == other })
    }
}
