/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMPLEMENTATION-BASELINE-495 on a device: what Android's archive parser reports for this app's own APK, a tampered
 * copy, another app's APK and files that are not apps, and what the admission makes of each. No fixture APK is
 * needed: the genuine and foreign APKs are already installed, and the tampered one is made here. Nothing is installed.
 */
@RunWith(AndroidJUnit4::class)
class ApkInspectorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val work = File(context.cacheDir, "update-inspector-495").apply { deleteRecursively(); mkdirs() }

    @After fun clean() {
        work.deleteRecursively()
    }

    private fun ownApk() = File(context.applicationInfo.sourceDir)

    private fun sha256(bytes: ByteArray) = UpdateAdmission.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** The admission as if [file] were published as the next release of an installed version one lower. */
    private fun admitAsNext(file: File, published: String): Admission {
        val installed = ApkInspector.installed(context)!!
        val facts = ApkInspector.inspect(context, file)
        val code = installed.versionCode
        val release = ReleaseFeed.Release("v0.1.0+$code", ReleaseFeed.Version(0, 1, 0, code),
            ReleaseFeed.Asset(file.name, "https://github.com/o/r/releases/download/v0.1.0+$code/${file.name}", file.length()), published, null)
        val staged = StagedApk(file.length(), sha256(file.readBytes()))
        return UpdateAdmission.admit(installed.copy(versionCode = code - 1), release, published, staged, facts)
    }

    @Test fun thisAppsOwnApkIsReadAsItselfWithItsInstalledSigner() {
        val installed = ApkInspector.installed(context)!!
        val facts = ApkInspector.inspect(context, ownApk())!!
        assertEquals(context.packageName, facts.packageName)
        assertEquals(installed.versionCode, facts.versionCode)
        assertEquals(installed.signers, facts.signers.map { it.sha256 })
        assertFalse(facts.multipleSigners)
        // A debug build: signed with the Android Gradle plugin's generated debug key, debuggable, and not a release.
        assertEquals(SignerKind.ANDROID_DEBUG, facts.signers.single().kind)
        assertTrue(facts.debuggable)
        assertFalse(installed.releaseBuild)
    }

    @Test fun theGenuineApkPublishedAsTheNextVersionIsAdmitted() {
        val copy = File(work, "genuine.apk").apply { writeBytes(ownApk().readBytes()) }
        val admission = admitAsNext(copy, sha256(copy.readBytes()))
        assertTrue(admission.toString(), admission is Admission.Admitted)
    }

    @Test fun aTamperedCopyIsNeverAdmittedEvenWithARepublishedDigest() {
        val genuine = ownApk().readBytes()
        val at = genuine.size / 3
        val tampered = genuine.copyOf().also { it[at] = (it[at].toInt() xor 0x01).toByte() }
        val file = File(work, "tampered.apk").apply { writeBytes(tampered) }
        // Against the genuine release's digest, one changed byte is caught by the hash.
        assertEquals(Admission.Refused(UpdateRefusal.DIGEST_MISMATCH), admitAsNext(file, sha256(genuine)))
        // An attacker who also republishes the digest must still be refused: by Android's archive parser here, and
        // in any case by the installer's own signature verification at install.
        val republished = admitAsNext(file, sha256(tampered))
        assertTrue("tampered APK admitted: $republished; facts ${ApkInspector.inspect(context, file)}", republished is Admission.Refused)
    }

    @Test fun anotherAppsApkIsAnotherAppWithAnotherSigner() {
        val launchers = context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        // The smallest one: the first launchable app on the Odin was a 226 MB APK, which the test could not hold.
        val foreign = launchers.map { it.activityInfo.applicationInfo }
            .filter { it.packageName != context.packageName && File(it.sourceDir).canRead() }
            .minByOrNull { File(it.sourceDir).length() }
        assertNotNull("prerequisite: another launchable app with a readable APK", foreign)
        val facts = ApkInspector.inspect(context, File(foreign!!.sourceDir))!!
        assertEquals(foreign.packageName, facts.packageName)
        val own = ApkInspector.installed(context)!!.signers.single()
        assertTrue(facts.signers.isNotEmpty())
        facts.signers.forEach { assertNotEquals(own, it.sha256) }
        val copy = File(foreign.sourceDir).copyTo(File(work, "foreign.apk"), overwrite = true)
        val admission = admitAsNext(copy, sha256(copy.readBytes()))
        assertTrue(admission.toString(), admission == Admission.Refused(UpdateRefusal.WRONG_APP) ||
            admission == Admission.Refused(UpdateRefusal.VERSION_MISMATCH))
    }

    @Test fun filesThatAreNotAppsAreNotRead() {
        val garbage = File(work, "garbage.apk").apply { writeBytes(ByteArray(64 * 1024) { (it * 7919).toByte() }) }
        assertNull(ApkInspector.inspect(context, garbage))
        val genuine = ownApk().readBytes()
        val half = File(work, "half.apk").apply { writeBytes(genuine.copyOf(genuine.size / 2)) }
        assertNull(ApkInspector.inspect(context, half))
        assertEquals(Admission.Refused(UpdateRefusal.NOT_AN_APP), admitAsNext(half, sha256(half.readBytes())))
        assertNull(ApkInspector.inspect(context, File(work, "missing.apk")))
    }

    @Test fun installedProductionV2V3OnlyApkIfPresentReadsItsSigner() {
        val staged = File(context.cacheDir, "probe_b33.apk")
        if (!staged.isFile) return
        assertTrue("staged probe APK must be readable", staged.canRead())
        val facts = ApkInspector.inspect(context, staged)
        assertNotNull("production V2/V3-only APK must parse: ${staged.path}", facts)
        assertEquals("com.goldenageretro.launcher", facts!!.packageName)
        assertTrue("production V2/V3-only APK must report its signer on this OS (got empty)",
            facts.signers.isNotEmpty())
        assertEquals("c4905224c0b72a50115e230cec2761b593f6f0bc06c1358535fda2918d3a3570", facts.signers.single().sha256)
        assertEquals(SignerKind.ORDINARY, facts.signers.single().kind)
        assertFalse(facts.debuggable)
    }
}
