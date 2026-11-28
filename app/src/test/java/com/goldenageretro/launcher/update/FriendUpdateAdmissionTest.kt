/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.MessageDigest

/**
 * INV-680 (baseline 1071): an update a friend sent passes the updater's own checks with no release feed: this app,
 * strictly newer, exactly one signer equal to this copy's, no test build into a release, and within the size cap.
 * Each check broken alone.
 */
class FriendUpdateAdmissionTest {
    private val bytes = ByteArray(4096) { (it * 17).toByte() }
    private val sha = sha256(bytes)
    private val ownSigner = sha256("release certificate".toByteArray())
    private val otherSigner = sha256("someone else's certificate".toByteArray())
    private val installed = InstalledApp("com.goldenageretro.launcher", 6, listOf(ownSigner), releaseBuild = true)
    private val staged = StagedApk(bytes.size.toLong(), sha)
    private val apk = ApkFacts("com.goldenageretro.launcher", 7, listOf(ApkSigner(ownSigner, SignerKind.ORDINARY)),
        multipleSigners = false, debuggable = false)

    private fun sha256(data: ByteArray) = UpdateAdmission.hex(MessageDigest.getInstance("SHA-256").digest(data))
    private fun admit(installed: InstalledApp = this.installed, staged: StagedApk = this.staged, apk: ApkFacts? = this.apk) =
        UpdateAdmission.admitFile(installed, staged, apk)
    private fun refused(admission: Admission) = (admission as? Admission.Refused)?.reason

    @Test fun aNewerCopySignedLikeThisOneIsAdmittedAsItsExactBytes() {
        assertEquals(Admission.Admitted(7, sha, bytes.size.toLong()), admit())
    }

    @Test fun anythingButThisAppNewerIsRefused() {
        assertEquals(UpdateRefusal.NOT_AN_APP, refused(admit(apk = null)))
        assertEquals(UpdateRefusal.WRONG_APP, refused(admit(apk = apk.copy(packageName = "com.example.other"))))
        assertEquals("the same version", UpdateRefusal.NOT_NEWER, refused(admit(apk = apk.copy(versionCode = 6))))
        assertEquals("an older one", UpdateRefusal.NOT_NEWER, refused(admit(apk = apk.copy(versionCode = 5))))
    }

    /** Pin = self (INV-114): a friend can pass on only what this copy's own signer made. */
    @Test fun onlyThisCopysOwnSignerIsAccepted() {
        assertEquals(UpdateRefusal.WRONG_SIGNER, refused(admit(apk = apk.copy(signers = listOf(ApkSigner(otherSigner, SignerKind.ORDINARY))))))
        assertEquals(UpdateRefusal.NO_SIGNER, refused(admit(apk = apk.copy(signers = emptyList()))))
        assertEquals(UpdateRefusal.SEVERAL_SIGNERS, refused(admit(apk = apk.copy(multipleSigners = true))))
        assertEquals(UpdateRefusal.WRONG_SIGNER, refused(admit(apk = apk.copy(signers = listOf(ApkSigner(ownSigner, SignerKind.UNREADABLE))))))
        assertEquals(UpdateRefusal.WRONG_SIGNER, refused(admit(installed = installed.copy(signers = listOf(ownSigner, otherSigner)))))
    }

    @Test fun aTestBuildNeverReplacesARelease() {
        assertEquals(UpdateRefusal.DEBUG_SIGNER, refused(admit(apk = apk.copy(signers = listOf(ApkSigner(ownSigner, SignerKind.ANDROID_DEBUG))))))
        assertEquals(UpdateRefusal.DEBUGGABLE, refused(admit(apk = apk.copy(debuggable = true))))
        // A debug build may take a debug update from a friend: the test devices pass it on that way.
        val debug = installed.copy(releaseBuild = false)
        assertEquals(Admission.Admitted(7, sha, bytes.size.toLong()),
            admit(installed = debug, apk = apk.copy(signers = listOf(ApkSigner(ownSigner, SignerKind.ANDROID_DEBUG)), debuggable = true)))
    }

    @Test fun theStagedBytesMustBeWithinTheCapAndHashed() {
        assertEquals(UpdateRefusal.TOO_LARGE, refused(admit(staged = staged.copy(bytes = ReleaseFeed.MAX_APK_BYTES + 1))))
        assertEquals(UpdateRefusal.TOO_LARGE, refused(admit(staged = staged.copy(bytes = 0))))
        assertEquals(UpdateRefusal.DIGEST_MISMATCH, refused(admit(staged = staged.copy(sha256 = "not a digest"))))
    }
}
