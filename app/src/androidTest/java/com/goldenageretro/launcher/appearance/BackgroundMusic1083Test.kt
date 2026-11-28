/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * INV-703 (baseline 1083), on a disposable emulator with a real audio file and Android's own player and audio focus:
 * background music is off by default; on, it plays only while Goldenage is in front and stops when it leaves; a brief
 * loss of focus pauses it and a lasting one stops it; and it never starts over music already playing.
 */
@RunWith(AndroidJUnit4::class)
class BackgroundMusic1083Test {
    @get:Rule val ui = createComposeRule()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val song = File(context.cacheDir, "music1083.wav")

    @Before fun clean() {
        reset()
        // A player released by the test before can still be finishing; each test starts with the device quiet.
        assertTrue("prerequisite: no music playing", settle(10_000) {
            !context.getSystemService(AudioManager::class.java).isMusicActive })
        song.writeBytes(wav())
    }

    @Test fun musicStillFinishingIsWaitedOutAndThenItPlays() {
        val audio = context.getSystemService(AudioManager::class.java)
        val theirs = MediaPlayer().apply {
            setDataSource(context, Uri.fromFile(song)); prepare(); start()
        }
        try {
            assertTrue("prerequisite: other music is playing", settle { audio.isMusicActive })
            BackgroundMusic.choose(context, Uri.fromFile(song))
            BackgroundMusic.set(context, true)
            BackgroundMusic.front(context, true)
            theirs.stop()
            assertTrue("plays once the other music has finished", settle(8_000) { BackgroundMusic.playing })
        } finally {
            theirs.release()
        }
    }

    @After fun reset() {
        BackgroundMusic.front(context, false)
        BackgroundMusic.stop(context)
        context.getSharedPreferences("motion-sound", Context.MODE_PRIVATE).edit().clear().commit()
        settle { !BackgroundMusic.playing }
        song.delete()
    }

    private fun settle(timeoutMs: Long = 6_000, done: () -> Boolean): Boolean {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) { if (done()) return true; SystemClock.sleep(50) }
        return done()
    }

    /** One second of a 440 Hz tone, 16-bit mono at 22,050 Hz, as a plain WAV file. */
    private fun wav(): ByteArray {
        val rate = 22_050
        val pcm = ByteArray(rate * 2)
        for (i in 0 until rate) {
            val v = (sin(2 * PI * 440 * i / rate) * 8_000).toInt()
            pcm[2 * i] = (v and 0xff).toByte(); pcm[2 * i + 1] = (v shr 8 and 0xff).toByte()
        }
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            fun le32(x: Int) = writeInt(Integer.reverseBytes(x))
            fun le16(x: Int) = writeShort(java.lang.Short.reverseBytes(x.toShort()).toInt())
            writeBytes("RIFF"); le32(36 + pcm.size); writeBytes("WAVEfmt "); le32(16); le16(1); le16(1)
            le32(rate); le32(rate * 2); le16(2); le16(16); writeBytes("data"); le32(pcm.size); write(pcm)
        }
        return out.toByteArray()
    }

    @Test fun theSectionTurnsItOnAndSaysSo() {
        ui.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                MotionSoundSection1083(ThemeResolver.bundled().resolve(emptyMap()).theme)
            }
        }
        ui.onNodeWithText(context.getString(R.string.sound1083_no_file)).assertExists()
        ui.onNodeWithText(context.getString(R.string.sound1083_music_off)).performScrollTo().performClick()
        val on = context.getString(R.string.sound1083_music_on)
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(on)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("kept with no Save", BackgroundMusic.on(context))
    }

    @Test fun itIsOffByDefault() {
        assertFalse(BackgroundMusic.on(context))
        BackgroundMusic.choose(context, Uri.fromFile(song))
        BackgroundMusic.front(context, true)
        assertFalse("nothing plays while it is off", settle(1_500) { BackgroundMusic.playing })
    }

    @Test fun itPlaysOnlyWhileGoldenageIsInFront() {
        BackgroundMusic.choose(context, Uri.fromFile(song))
        BackgroundMusic.set(context, true)
        assertFalse("not in front, not playing", settle(1_000) { BackgroundMusic.playing })
        BackgroundMusic.front(context, true)
        assertTrue("plays in front", settle { BackgroundMusic.playing })
        BackgroundMusic.front(context, false)
        assertTrue("stops when Goldenage leaves the front, as when a game starts", settle { !BackgroundMusic.playing })
    }

    @Test fun aBriefLossPausesItAndALastingOneStopsIt() {
        BackgroundMusic.choose(context, Uri.fromFile(song))
        BackgroundMusic.set(context, true)
        BackgroundMusic.front(context, true)
        assertTrue(settle { BackgroundMusic.playing })
        BackgroundMusic.focusChanged(context, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue("paused", settle { !BackgroundMusic.playing })
        BackgroundMusic.focusChanged(context, AudioManager.AUDIOFOCUS_GAIN)
        assertTrue("back when focus returns", settle { BackgroundMusic.playing })
        BackgroundMusic.focusChanged(context, AudioManager.AUDIOFOCUS_LOSS)
        assertTrue("stopped for good", settle { !BackgroundMusic.playing })
        BackgroundMusic.focusChanged(context, AudioManager.AUDIOFOCUS_GAIN)
        assertFalse("a stopped song does not come back by itself", settle(1_000) { BackgroundMusic.playing })
    }

    /** Forced red for INV-703: without the check it would start over the person's own music. */
    @Test fun itNeverStartsOverMusicAlreadyPlaying() {
        val audio = context.getSystemService(AudioManager::class.java)
        val theirs = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            setDataSource(context, Uri.fromFile(song)); isLooping = true; prepare(); start()
        }
        try {
            assertTrue("prerequisite: other music is playing", settle { audio.isMusicActive })
            BackgroundMusic.choose(context, Uri.fromFile(song))
            BackgroundMusic.set(context, true)
            BackgroundMusic.front(context, true)
            assertFalse("Goldenage's music stays quiet", settle(2_000) { BackgroundMusic.playing })
        } finally {
            theirs.release()
        }
    }
}
