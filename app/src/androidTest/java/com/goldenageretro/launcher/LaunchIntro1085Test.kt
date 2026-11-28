/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.appearance.MotionSound
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * INV-705 (baseline 1085), on a disposable emulator with Android's own video player and window options: the launch
 * animation is off by default and, off, a start carries no options; on, it carries Android's custom window animation;
 * a platform intro is none by default, kept and taken away; a real video plays full screen and closes at its end; any
 * button skips it; an unreadable file closes it at once.
 */
@RunWith(AndroidJUnit4::class)
class LaunchIntro1085Test {
    @get:Rule val ui = createComposeRule()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val platform = "launch1085-test"

    @Before @After fun reset() {
        context.getSharedPreferences("motion-sound", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("platform-intros", Context.MODE_PRIVATE).edit().remove(platform).commit()
        MotionSound.forget()
    }

    @Test fun offTheStartIsAsBeforeAndOnItCarriesTheWindowAnimation() {
        assertNull("off and no screen named: no options", launchOptions(context, null))
        val named = launchOptions(context, 0)!!.toBundle()
        assertEquals(0, named.getInt("android.activity.launchDisplayId", -1))
        assertTrue(MotionSound.set(context, MotionSound.Choice.LAUNCH, true))
        val animated = launchOptions(context, null)!!.toBundle()
        assertEquals("Android's custom animation", 1, animated.getInt("android:activity.animType", -1))
        assertEquals(R.anim.launch1085_enter, animated.getInt("android:activity.animEnterRes", -1))
        assertEquals(R.anim.launch1085_exit, animated.getInt("android:activity.animExitRes", -1))
    }

    @Test fun anIntroIsNoneByDefaultKeptAndTakenAway() {
        assertNull(PlatformIntros.video(context, platform))
        val file = Uri.fromFile(File(context.cacheDir, "intro1085.mp4"))
        assertTrue(PlatformIntros.set(context, platform, file))
        assertEquals(file, PlatformIntros.video(context, platform))
        assertTrue(PlatformIntros.set(context, platform, null))
        assertNull(PlatformIntros.video(context, platform))
    }

    private fun shown() = ui.onAllNodesWithTag(INTRO_TAG).fetchSemanticsNodes().isNotEmpty()

    @Test fun aRealVideoPlaysAndClosesAtItsEnd() {
        val video = videoFile()
        try {
            val open = mutableStateOf(true)
            var done = 0
            ui.setContent { if (open.value) PlatformIntroVideo(Uri.fromFile(video)) { done++; open.value = false } }
            assertTrue("shown while it plays", shown())
            SystemClock.sleep(1_000)
            ui.waitForIdle()
            assertTrue("still playing a second in", shown())
            ui.waitUntil(15_000) { !shown() }
            assertEquals("closed once, at its end", 1, done)
        } finally { video.delete() }
    }

    /** Forced red for INV-705: a press must skip the intro. */
    @Test fun anyButtonSkipsIt() {
        val video = videoFile()
        try {
            val open = mutableStateOf(true)
            ui.setContent { if (open.value) PlatformIntroVideo(Uri.fromFile(video)) { open.value = false } }
            ui.waitForIdle()
            ui.onNodeWithTag(INTRO_TAG).performKeyInput { pressKey(Key.ButtonB) }
            ui.waitUntil(3_000) { !shown() }
        } finally { video.delete() }
    }

    @Test fun anUnreadableFileClosesAtOnce() {
        val broken = File(context.cacheDir, "intro1085-broken.mp4").apply { writeText("not a video") }
        try {
            val open = mutableStateOf(true)
            ui.setContent { if (open.value) PlatformIntroVideo(Uri.fromFile(broken)) { open.value = false } }
            ui.waitUntil(8_000) { !shown() }
        } finally { broken.delete() }
    }

    /** Three seconds of a plain H.264 picture at 160x120, made with Android's own encoder and muxer. */
    private fun videoFile(): File {
        val file = File(context.cacheDir, "intro1085.mp4")
        val encoder = android.media.MediaCodec.createEncoderByType("video/avc")
        val muxer = android.media.MediaMuxer(file.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxing = false
        try {
            val format = android.media.MediaFormat.createVideoFormat("video/avc", 160, 120).apply {
                setInteger(android.media.MediaFormat.KEY_COLOR_FORMAT,
                    android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(android.media.MediaFormat.KEY_BIT_RATE, 100_000)
                setInteger(android.media.MediaFormat.KEY_FRAME_RATE, 10)
                setInteger(android.media.MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(format, null, null, android.media.MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val info = android.media.MediaCodec.BufferInfo()
            var track = -1
            var frame = 0
            var ended = false
            val deadline = SystemClock.elapsedRealtime() + 30_000
            while (!ended && SystemClock.elapsedRealtime() < deadline) {
                if (frame <= 30) {
                    val input = encoder.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        if (frame == 30) encoder.queueInputBuffer(input, 0, 0, frame * 100_000L,
                            android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        else {
                            val bytes = ByteArray(160 * 120 * 3 / 2) { i ->
                                if (i < 160 * 120) (if ((frame / 5) % 2 == 0) 70 else 190).toByte() else 128.toByte()
                            }
                            encoder.getInputBuffer(input)!!.apply { clear(); put(bytes) }
                            encoder.queueInputBuffer(input, 0, bytes.size, frame * 100_000L, 0)
                        }
                        frame++
                    }
                }
                val output = encoder.dequeueOutputBuffer(info, 10_000)
                if (output == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(encoder.outputFormat); muxer.start(); muxing = true
                } else if (output >= 0) {
                    if (info.size > 0 && info.flags and android.media.MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        check(muxing)
                        muxer.writeSampleData(track, encoder.getOutputBuffer(output)!!, info)
                    }
                    ended = info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    encoder.releaseOutputBuffer(output, false)
                }
            }
            check(ended) { "the video encoder did not finish" }
        } finally {
            encoder.release()
            if (muxing) muxer.stop()
            muxer.release()
        }
        assertNotNull(file.takeIf { it.length() > 0 })
        return file
    }
}
