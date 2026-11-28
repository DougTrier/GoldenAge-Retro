/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ComponentName
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import androidx.core.content.IntentCompat
import androidx.test.core.app.ActivityScenario
import org.json.JSONObject
import java.util.UUID
import android.media.MediaCodec
import android.os.Bundle
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer

/** New proof-owned MediaStore rows and synthetic native codec input only; no projection, microphone or user files. */
@RunWith(AndroidJUnit4::class)
class CaptureShare782Test {
    private lateinit var app782: Context
    private val owners782 = mutableListOf<Pair<File, CaptureMediaOwner>>()

    @Before fun admitRecovery782() {
        assumeTrue("explicit isolated clip sharing operator782",
            InstrumentationRegistry.getArguments().getString("clip782-mode") == "operator")
        app782 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", app782.packageName)
        val root782 = CaptureRecoveryFiles.root(app782)
        if (!root782.exists()) assertTrue(root782.mkdir())
        assertTrue(CaptureRecoveryFiles.sessions(app782).isEmpty())
        Capture.set(CaptureState.Idle)
    }

    @After fun removeOwnedRecovery782() {
        if (!::app782.isInitialized) return
        for ((session782, owner782) in owners782) {
            val columns782 = arrayOf(MediaStore.Video.Media.OWNER_PACKAGE_NAME,
                MediaStore.Video.Media.GENERATION_ADDED, MediaStore.Video.Media.RELATIVE_PATH)
            val args782 = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
            app782.contentResolver.query(owner782.uri, columns782, args782, null)?.use {
                if (it.moveToFirst()) {
                    assertEquals(app782.packageName, it.getString(0))
                    assertEquals(owner782.generation, it.getLong(1))
                    assertEquals("Movies/Goldenage/", it.getString(2))
                    assertFalse(it.moveToNext())
                    assertEquals(1, app782.contentResolver.delete(owner782.uri, null, null))
                }
            }
            if (session782.exists()) CaptureRecoveryFiles.retire(app782, session782)
        }
        CaptureRecovery.dismiss(app782)
        Capture.set(CaptureState.Idle)
        assertTrue(CaptureRecoveryFiles.sessions(app782).isEmpty())
        File(app782.noBackupFilesDir, "capture-native782").writeText(CaptureCodec779.summary())
    }

    private fun empty782(): Pair<File, CaptureMediaOwner> {
        val session782 = CaptureRecoveryFiles.createSession(app782)
        val owner782 = CaptureMediaOwner.create(app782, session782)
        return (session782 to owner782).also { owners782.add(it) }
    }

    private fun encoded782(): Pair<File, CaptureMediaOwner> {
        val result782 = empty782()
        val video782 = CaptureCodec779.video()
        CaptureJournal(File(result782.first, "journal"), result782.second.uri.toString(),
            listOf(video782.format)).use { writer782 ->
            video782.packets.forEach { packet782 ->
                writer782.append(0, ByteBuffer.wrap(packet782.bytes), MediaCodec.BufferInfo().apply {
                    set(0, packet782.bytes.size, packet782.pts, packet782.flags)
                })
            }
            writer782.commit()
        }
        return result782
    }

    private fun recorded782(published782: Boolean): Pair<File, CaptureMediaOwner> {
        val pair782 = encoded782()
        val prepared782 = CaptureRemux.prepare(app782, pair782.first) { }
        if (published782) {
            assertNotNull(publishCaptureClip(app782.contentResolver, pair782.second.uri, CaptureEnd.Saved).clip)
            CaptureRemux.published(app782, pair782.first, prepared782) { }
        }
        assertEquals(CaptureCodec779.video().packets.size,
            CaptureCodec779.decodeVideo(app782, pair782.second.uri))
        return pair782
    }

    private class CaptureShare782Context(base782: Context, private val failure782: Int = 0) : ContextWrapper(base782) {
        var sent782: Intent? = null
        override fun startActivity(intent: Intent) {
            when (failure782) {
                1 -> throw ActivityNotFoundException("isolated unavailable782 receiver")
                2 -> throw SecurityException("isolated denied receiver782")
                else -> sent782 = intent
            }
        }
    }

    private fun clip782(owner782: CaptureMediaOwner): Clip = Clips.list(app782).single { it.uri == owner782.uri }

    private fun payload782(clip782: Clip): Intent {
        val context782 = CaptureShare782Context(app782)
        assertTrue(Clips.share(context782, clip782))
        val chooser782 = checkNotNull(context782.sent782)
        assertEquals(Intent.ACTION_CHOOSER, chooser782.action)
        val payload782 = checkNotNull(IntentCompat.getParcelableExtra(chooser782, Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, payload782.action)
        assertEquals("video/mp4", payload782.type)
        assertEquals(clip782.uri, IntentCompat.getParcelableExtra(payload782, Intent.EXTRA_STREAM, android.net.Uri::class.java))
        return payload782
    }

    private fun request782(payload782: Intent, uris782: Array<String>, attached782: Boolean): Intent {
        val copy782 = Intent(payload782)
        if (!attached782) {
            copy782.removeExtra(Intent.EXTRA_STREAM)
            copy782.setDataAndType(null, payload782.type)
            copy782.clipData = null
            copy782.flags = copy782.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION).inv()
        }
        copy782.component = ComponentName(app782.packageName + ".test",
            "com.goldenageretro.launcher.capture.ClipShare782Receiver")
        copy782.putExtra("clip782.token", UUID.randomUUID().toString())
        copy782.putExtra("clip782.uris", uris782)
        return copy782
    }

    private fun response782(scenario782: ActivityScenario<ClipShare782Host>, request782: Intent,
        phase782: String): Bundle {
        scenario782.onActivity { it.dispatch782(request782) }
        val deadline782 = SystemClock.elapsedRealtime() + 15000
        while (SystemClock.elapsedRealtime() < deadline782) {
            val answer782 = ClipShare782Host.answer782
            if (answer782 != null) {
                val record782 = JSONObject().put("phase", phase782).put("uid", answer782.getInt("uid"))
                    .put("pid", answer782.getInt("pid")).put("token", answer782.getString("token"))
                    .put("flags", answer782.getInt("flags")).put("clipCount", answer782.getInt("clipCount"))
                    .put("clipUri", answer782.getString("clipUri")).put("fixtureError", answer782.getString("fixtureError"))
                for (index782 in 0..2) {
                    for (key782 in listOf("read", "write", "frames")) {
                        record782.put(key782 + index782, answer782.getInt(key782 + index782))
                    }
                    record782.put("error" + index782, answer782.getString("error" + index782))
                }
                File(app782.noBackupFilesDir, "capture-share782.jsonl").appendText(record782.toString() + "\n")
                assertNull(answer782.getString("fixtureError"), answer782.getString("fixtureError"))
                assertEquals(request782.getStringExtra("clip782.token"), answer782.getString("token"))
                assertEquals(app782.packageName + ".test", answer782.getString("package"))
                assertEquals(app782.packageName, answer782.getString("caller"))
                assertNotEquals(Process.myUid(), answer782.getInt("uid"))
                assertEquals(InstrumentationRegistry.getInstrumentation().context.applicationInfo.uid,
                    answer782.getInt("uid"))
                assertFalse("test receiver must have no independent broad media access782", answer782.getBoolean("broadRead"))
                assertEquals(0, answer782.getInt("persisted"))
                return answer782
            }
            Thread.sleep(25)
        }
        fail("no bounded receiver result782 for " + phase782)
        throw IllegalStateException("unreachable782")
    }

    private fun denied782(report782: Bundle, index782: Int) {
        assertEquals(PackageManager.PERMISSION_DENIED, report782.getInt("read" + index782))
        assertEquals(PackageManager.PERMISSION_DENIED, report782.getInt("write" + index782))
        assertEquals(-1, report782.getInt("frames" + index782))
        assertNotNull(report782.getString("error" + index782))
    }

    @Test fun selectedPayloadIsReadOnlyIsolatedAndExpires() {
        val selected782 = recorded782(true)
        val neighbor782 = recorded782(true)
        val pending782 = recorded782(false)
        val pairs782 = listOf(selected782, neighbor782, pending782)
        val before782 = pairs782.map { CaptureMediaOwner.fingerprint(app782, it.second.uri) { } }
        assertFalse(Clips.list(app782).any { it.uri == pending782.second.uri })
        val clip782 = clip782(selected782.second)
        val payload782 = payload782(clip782)
        val uris782 = pairs782.map { it.second.uri.toString() }.toTypedArray()
        ActivityScenario.launch(ClipShare782Host::class.java).use { scenario782 ->
            val control782 = response782(scenario782, request782(payload782, uris782, false), "no-attachment-control")
            for (index782 in 0..2) denied782(control782, index782)
            val granted782 = response782(scenario782, request782(payload782, uris782, true), "chosen-payload")
            assertEquals(PackageManager.PERMISSION_GRANTED, granted782.getInt("read0"))
            assertEquals(PackageManager.PERMISSION_DENIED, granted782.getInt("write0"))
            assertEquals(CaptureCodec779.video().packets.size, granted782.getInt("frames0"))
            denied782(granted782, 1)
            denied782(granted782, 2)
            assertEquals(1, granted782.getInt("clipCount"))
            assertEquals(clip782.uri.toString(), granted782.getString("clipUri"))
            val forbidden782 = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            assertEquals(0, granted782.getInt("flags") and forbidden782)
            scenario782.onActivity { it.finishAndRemoveTask() }
        }
        ActivityScenario.launch(ClipShare782Host::class.java).use { scenario782 ->
            val expired782 = response782(scenario782, request782(payload782, uris782, false), "after-task-expiry")
            for (index782 in 0..2) denied782(expired782, index782)
            scenario782.onActivity { it.finishAndRemoveTask() }
        }
        assertEquals(before782, pairs782.map { CaptureMediaOwner.fingerprint(app782, it.second.uri) { } })
    }

    private fun refused782(failure782: Int) {
        val selected782 = recorded782(true)
        val before782 = CaptureMediaOwner.fingerprint(app782, selected782.second.uri) { }
        assertFalse(Clips.share(CaptureShare782Context(app782, failure782), clip782(selected782.second)))
        assertEquals(before782, CaptureMediaOwner.fingerprint(app782, selected782.second.uri) { })
    }

    @Test fun missingReceiverPreservesClips() = refused782(1)

    @Test fun deniedReceiverPreservesClips() = refused782(2)
}
