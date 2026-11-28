/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.GameLaunches
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Host-driven phases; setup completion is not a completed update. Real UI and replacement are witnessed separately. */
@RunWith(AndroidJUnit4::class)
class UpdateContinuation807Test {
    private val app807 get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder807 get() = File(app807.noBackupFilesDir, "update807")
    private val seed807 get() = File(app807.filesDir, "update807-seed.json")
    private val canary807 get() = File(app807.filesDir, "update807-canary.txt")
    private val prefs807 get() = app807.getSharedPreferences("update807", 0)
    private val history807 get() = GameLaunches.open(app807).history()

    @Before fun require807() {
        assertEquals("com.goldenageretro.launcher.proof", app807.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("update807-mode"))
    }

    @Test fun aSeedVersionOneAndAuthorizeOnlyCancellation() = runBlocking {
        assertEquals(1L, checkNotNull(ApkInspector.installed(app807)).versionCode)
        assertFalse(seed807.exists()); assertFalse(canary807.exists())
        val before807 = history807.recording()
        assertFalse(before807.chosen)
        history807.record(false, before807.revision)
        val recording807 = history807.recording()
        assertEquals(before807.revision + 1, recording807.revision)
        assertFalse(recording807.on); assertTrue(recording807.chosen)
        write807(canary807, "durable807")
        assertTrue(prefs807.edit().putString("canary", "durable807").commit())
        write807(seed807, JSONObject().put("uid", Process.myUid())
            .put("historyRevision", recording807.revision).toString())
        permit807("cancel-permit.json")
    }

    @Test fun bVerifyActualCancellationAndAuthorizeConfirmation() = runBlocking {
        assertEquals(1L, checkNotNull(ApkInspector.installed(app807)).versionCode)
        assertTrue(File(folder807, "cancel-trace.txt").readLines().contains("Failed:CANCELLED"))
        preserved807(); noSession807(); permit807("confirm-permit.json")
    }

    @Test fun cVerifyNewVersionDataAndRefuseTheRealOldApk() = runBlocking {
        val installed807 = checkNotNull(ApkInspector.installed(app807))
        assertEquals(2L, installed807.versionCode)
        preserved807(); noSession807()
        val old807 = File(folder807, "candidate1.apk")
        val digest807 = digest807(old807)
        assertEquals(InstrumentationRegistry.getArguments().getString("apk1-sha"), digest807)
        val facts807 = checkNotNull(ApkInspector.inspect(app807, old807))
        assertEquals(1L, facts807.versionCode)
        assertEquals(installed807.packageName, facts807.packageName)
        assertEquals(installed807.signers, facts807.signers.map { it.sha256 })
        val release807 = ReleaseFeed.Release("v1.0.0+1", ReleaseFeed.Version(1, 0, 0, 1),
            ReleaseFeed.Asset("proof1.apk",
                "https://github.com/fixture807/update/releases/download/v1.0.0+1/proof1.apk",
                old807.length()), digest807, null)
        assertEquals(Admission.Refused(UpdateRefusal.NOT_NEWER), UpdateAdmission.admit(installed807, release807,
            digest807, StagedApk(old807.length(), digest807), facts807))
        noSession807()
    }

    private suspend fun preserved807() {
        val original807 = JSONObject(seed807.readText())
        assertEquals(original807.getInt("uid"), Process.myUid())
        assertEquals("durable807", canary807.readText())
        assertEquals("durable807", prefs807.getString("canary", null))
        val recording807 = history807.recording()
        assertFalse(recording807.on); assertTrue(recording807.chosen)
        assertEquals(original807.getLong("historyRevision"), recording807.revision)
    }

    private fun permit807(name807: String) {
        val candidate807 = File(folder807, "candidate2.apk")
        val sha807 = digest807(candidate807)
        assertEquals(InstrumentationRegistry.getArguments().getString("apk2-sha"), sha807)
        assertEquals(2L, checkNotNull(ApkInspector.inspect(app807, candidate807)).versionCode)
        val permit807 = File(folder807, name807)
        assertFalse(permit807.exists())
        write807(permit807, JSONObject().put("sha256", sha807).put("bytes", candidate807.length()).toString())
    }

    private fun noSession807() {
        val installer807 = app807.packageManager.packageInstaller
        val deadline807 = SystemClock.elapsedRealtime() + 5_000
        while (installer807.mySessions.isNotEmpty() && SystemClock.elapsedRealtime() < deadline807) Thread.sleep(25)
        assertTrue(installer807.mySessions.isEmpty())
    }

    private fun write807(file807: File, text807: String) {
        FileOutputStream(file807).use { out807 ->
            out807.write(text807.toByteArray(Charsets.UTF_8)); out807.fd.sync()
        }
    }

    private fun digest807(file807: File): String {
        check(file807.isFile && file807.length() in 1..ReleaseFeed.MAX_APK_BYTES)
        val digest807 = MessageDigest.getInstance("SHA-256")
        file807.inputStream().use { input807 ->
            val buffer807 = ByteArray(64 * 1024)
            while (true) {
                val size807 = input807.read(buffer807)
                if (size807 < 0) break
                digest807.update(buffer807, 0, size807)
            }
        }
        return UpdateAdmission.hex(digest807.digest())
    }
}
