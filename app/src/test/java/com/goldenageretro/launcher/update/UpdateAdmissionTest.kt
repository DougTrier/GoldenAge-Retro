/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import com.goldenageretro.launcher.BuildConfig
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMPLEMENTATION-BASELINE-495: every gate of the admission, each broken alone (INV-114, INV-138, INV-139). */
class UpdateAdmissionTest {
    private val bytes = ByteArray(4096) { (it * 31).toByte() }
    private val sha = sha256(bytes)
    private val ownSigner = sha256("release certificate".toByteArray())
    private val otherSigner = sha256("someone else's certificate".toByteArray())
    private val installed = InstalledApp("com.goldenageretro.launcher", 6, listOf(ownSigner), releaseBuild = true)
    private val release = ReleaseFeed.Release("v0.2.0+7", ReleaseFeed.Version(0, 2, 0, 7),
        ReleaseFeed.Asset("goldenage-retro-0.2.0.apk", "https://github.com/o/r/releases/download/v0.2.0+7/goldenage-retro-0.2.0.apk",
            bytes.size.toLong()), sha, null)
    private val staged = StagedApk(bytes.size.toLong(), sha)
    private val apk = ApkFacts("com.goldenageretro.launcher", 7, listOf(ApkSigner(ownSigner, SignerKind.ORDINARY)),
        multipleSigners = false, debuggable = false)

    private fun sha256(data: ByteArray) = UpdateAdmission.hex(MessageDigest.getInstance("SHA-256").digest(data))

    private fun admit(installed: InstalledApp = this.installed, published: String = sha, staged: StagedApk = this.staged,
        apk: ApkFacts? = this.apk, release: ReleaseFeed.Release = this.release) =
        UpdateAdmission.admit(installed, release, published, staged, apk)

    private fun refused(admission: Admission) = (admission as? Admission.Refused)?.reason

    @Test fun aGenuineNewerSelfSignedReleaseIsAdmitted() {
        assertEquals(Admission.Admitted(7, sha, bytes.size.toLong()), admit())
    }

    @Test fun onlyAStrictlyNewerVersionIsOffered() {
        assertTrue(UpdateAdmission.newer(installed, ReleaseFeed.Version(0, 2, 0, 7)))
        assertFalse(UpdateAdmission.newer(installed, ReleaseFeed.Version(0, 2, 0, 6)))
        assertFalse(UpdateAdmission.newer(installed, ReleaseFeed.Version(9, 9, 9, 5)))
    }

    @Test fun equalOrLowerVersionCodesAreRefused() {
        // An attacker-supplied older build, published with a matching tag, is still not an update (INV-139).
        for (code in listOf(6L, 5L, 1L)) {
            val older = release.copy(version = release.version.copy(code = code))
            assertEquals(code.toString(), UpdateRefusal.NOT_NEWER, refused(admit(release = older, apk = apk.copy(versionCode = code))))
        }
    }

    @Test fun aVersionCodeOtherThanTheReleasesIsRefused() {
        assertEquals(UpdateRefusal.VERSION_MISMATCH, refused(admit(apk = apk.copy(versionCode = 8))))
    }

    @Test fun oneChangedByteOfTheDigestIsRefused() {
        for (index in sha.indices) {
            val wrong = sha.substring(0, index) + (if (sha[index] == '0') '1' else '0') + sha.substring(index + 1)
            assertEquals(index.toString(), UpdateRefusal.DIGEST_MISMATCH, refused(admit(published = wrong)))
        }
        // One changed byte of the download itself.
        val changed = bytes.copyOf().also { it[2048] = (it[2048] + 1).toByte() }
        assertEquals(UpdateRefusal.DIGEST_MISMATCH, refused(admit(staged = StagedApk(changed.size.toLong(), sha256(changed)))))
        for (malformed in listOf("", sha.uppercase(), sha.drop(2), "sha256:$sha")) {
            assertEquals(malformed, UpdateRefusal.DIGEST_MISMATCH, refused(admit(published = malformed)))
        }
    }

    @Test fun sizesOtherThanPublishedAreRefused() {
        assertEquals(UpdateRefusal.INCOMPLETE, refused(admit(staged = staged.copy(bytes = staged.bytes - 1))))
        assertEquals(UpdateRefusal.INCOMPLETE, refused(admit(staged = staged.copy(bytes = staged.bytes + 1))))
        assertEquals(UpdateRefusal.TOO_LARGE, refused(admit(staged = staged.copy(bytes = ReleaseFeed.MAX_APK_BYTES + 1))))
    }

    @Test fun anUnreadableOrForeignAppIsRefused() {
        assertEquals(UpdateRefusal.NOT_AN_APP, refused(admit(apk = null)))
        assertEquals(UpdateRefusal.WRONG_APP, refused(admit(apk = apk.copy(packageName = "com.goldenageretro.launcher.debug"))))
        assertEquals(UpdateRefusal.WRONG_APP, refused(admit(apk = apk.copy(packageName = "org.example.other"))))
    }

    @Test fun onlyTheInstalledAppsOwnSingleSignerIsAccepted() {
        assertEquals(UpdateRefusal.NO_SIGNER, refused(admit(apk = apk.copy(signers = emptyList()))))
        assertEquals(UpdateRefusal.WRONG_SIGNER, refused(admit(apk = apk.copy(signers = listOf(ApkSigner(otherSigner, SignerKind.ORDINARY))))))
        val both = listOf(ApkSigner(ownSigner, SignerKind.ORDINARY), ApkSigner(otherSigner, SignerKind.ORDINARY))
        assertEquals(UpdateRefusal.SEVERAL_SIGNERS, refused(admit(apk = apk.copy(signers = both))))
        assertEquals(UpdateRefusal.SEVERAL_SIGNERS, refused(admit(apk = apk.copy(multipleSigners = true))))
        assertEquals(UpdateRefusal.WRONG_SIGNER, refused(admit(apk = apk.copy(signers = listOf(ApkSigner(ownSigner, SignerKind.UNREADABLE))))))
        // An installed app with no single signer cannot pin anything.
        assertEquals(UpdateRefusal.WRONG_SIGNER, refused(admit(installed = installed.copy(signers = listOf(ownSigner, otherSigner)))))
        assertEquals(UpdateRefusal.WRONG_SIGNER, refused(admit(installed = installed.copy(signers = emptyList()))))
    }

    @Test fun aTestBuildNeverReplacesARelease() {
        val debugSigned = listOf(ApkSigner(ownSigner, SignerKind.ANDROID_DEBUG))
        assertEquals(UpdateRefusal.DEBUG_SIGNER, refused(admit(apk = apk.copy(signers = debugSigned))))
        assertEquals(UpdateRefusal.DEBUGGABLE, refused(admit(apk = apk.copy(debuggable = true))))
        // A debug build on a developer's device may update itself from a build signed the same way.
        val debugBuild = installed.copy(releaseBuild = false)
        assertTrue(admit(installed = debugBuild, apk = apk.copy(signers = debugSigned, debuggable = true)) is Admission.Admitted)
    }

    @Test fun hexRoundTripsAndRefusesAnythingElse() {
        assertEquals(sha, UpdateAdmission.hex(UpdateAdmission.hex(sha)!!))
        for (wrong in listOf("", sha.uppercase(), sha + "0", sha.replace(sha[0], 'g'))) {
            assertEquals(wrong, null, UpdateAdmission.hex(wrong))
        }
    }

    /**
     * Regression for Astra R01 (INV-139): published signed build 41 must strictly refuse another build 41 offer,
     * while the current candidate build must declare a strictly newer version code (> 41) that passes upgrade
     * admission with matching production signer continuity.
     */
    @Test fun build41Refuses41AndAdmitsCurrentCandidateVersion() {
        val installed41 = InstalledApp("com.goldenageretro.launcher", 41L, listOf(ownSigner), releaseBuild = true)
        val tag41 = requireNotNull(ReleaseFeed.version("v1.33.9.3+41"))
        val rel41 = release.copy(tag = "v1.33.9.3+41", version = tag41)
        val apk41 = apk.copy(versionCode = 41L)

        // Strict policy preserved: 41 -> 41 is never offered and always refused with NOT_NEWER.
        assertFalse(UpdateAdmission.newer(installed41, tag41))
        assertEquals(UpdateRefusal.NOT_NEWER, refused(admit(installed = installed41, release = rel41, apk = apk41)))

        // Current candidate build identity must strictly exceed published build 41.
        val candidateCode = BuildConfig.VERSION_CODE.toLong()
        assertTrue("Candidate versionCode ($candidateCode) must exceed published build 41", candidateCode > 41L)
        val candidateTag = "v${BuildConfig.VERSION_NAME}+$candidateCode"
        val parsedCandidate = requireNotNull(ReleaseFeed.version(candidateTag)) {
            "Candidate tag $candidateTag must satisfy ReleaseFeed grammar"
        }
        assertEquals(BuildConfig.VERSION_NAME, parsedCandidate.name)
        assertEquals(candidateCode, parsedCandidate.code)

        val candidateRelease = release.copy(tag = candidateTag, version = parsedCandidate)
        val candidateApk = apk.copy(versionCode = candidateCode)
        assertTrue(UpdateAdmission.newer(installed41, parsedCandidate))
        assertEquals(
            Admission.Admitted(candidateCode, sha, bytes.size.toLong()),
            admit(installed = installed41, release = candidateRelease, apk = candidateApk),
        )
        // Signer continuity and debuggable guards remain enforced on the upgrade.
        assertEquals(
            UpdateRefusal.WRONG_SIGNER,
            refused(admit(installed = installed41, release = candidateRelease, apk = candidateApk.copy(signers = listOf(ApkSigner(otherSigner, SignerKind.ORDINARY))))),
        )
        assertEquals(
            UpdateRefusal.DEBUGGABLE,
            refused(admit(installed = installed41, release = candidateRelease, apk = candidateApk.copy(debuggable = true))),
        )
    }
}
