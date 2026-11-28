/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Public installed metadata only; two hash-admitted, codeless subjects, never an emulator launch. */
@RunWith(AndroidJUnit4::class)
class EmulatorBuilds885Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()

    @Before fun explicitProofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", args.getString("metadata885-mode"))
    }

    private fun subject(kind: String) = "com.goldenageretro.launcher.proof.metadata885.$kind"
    private fun expected(kind: String) = requireNotNull(args.getString("metadata885-$kind"))
        .split(",").sorted().also { hashes ->
            assertEquals(if (kind == "single") 1 else 2, hashes.size)
            hashes.forEach { assertEquals(64, it.length) }
        }

    private fun signers(build: EmulatorBuild) = build.signerSha256

    private fun verify(kind: String) {
        val pkg = subject(kind)
        val info = context.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        val installed = requireNotNull(info.signingInfo)
        assertEquals(kind == "multiple", installed.hasMultipleSigners())
        assertFalse(requireNotNull(info.applicationInfo).flags and ApplicationInfo.FLAG_HAS_CODE != 0)
        val independent = requireNotNull(installed.apkContentsSigners).map {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray())
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        }.sorted()
        assertEquals(expected(kind), independent)
        val before = info.lastUpdateTime
        val actual = requireNotNull(EmulatorBuilds.read(context, pkg))
        assertEquals("Every current signer is part of this build identity", independent, signers(actual))
        assertEquals(pkg, actual.packageName)
        assertEquals(before, context.packageManager.getPackageInfo(pkg, 0).lastUpdateTime)
        assertNull(context.packageManager.getLaunchIntentForPackage(pkg))
    }

    @Test fun allCurrentSignersRetainedForRealMultiSignedPackage() { verify("multiple") }

    @Test fun singleSignerRetainsExactCertificateDigest() { verify("single") }

    @Test fun boundedLabelsAndFullVersionCodeComeFromInstalledMetadata() {
        for (kind in listOf("single", "multiple")) {
            val build = requireNotNull(EmulatorBuilds.read(context, subject(kind)))
            assertEquals(("Metadata885-" + "L".repeat(75)).take(64), build.label)
            assertEquals(("Version885-" + "v".repeat(75)).take(64), build.versionName)
            assertEquals((2L shl 32) + 123, build.versionCode)
        }
    }

    @Test fun absentPackageIsUnknownWithoutInventedBuild() {
        val missing = subject("absent")
        assertNull(EmulatorBuilds.read(context, missing))
        assertNotNull(EmulatorBuilds.read(context, subject("single")))
    }

    @Test fun deniedPackageManagerAccessIsUnknownAndDoesNotEscape() {
        val denied = object : ContextWrapper(context) {
            override fun getPackageManager(): PackageManager = throw SecurityException("885 denied fixture")
        }
        assertNull(EmulatorBuilds.read(denied, subject("single")))
        assertNotNull(EmulatorBuilds.read(context, subject("single")))
    }
}
