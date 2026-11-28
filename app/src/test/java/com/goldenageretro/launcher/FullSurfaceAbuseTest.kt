/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.LocalNetworkAccess
import com.goldenageretro.bbs.android.ui.PendingNetworkAction
import com.goldenageretro.launcher.launch.LaunchOwnership
import com.goldenageretro.launcher.launch.LaunchTicket
import com.goldenageretro.launcher.transfer.Request
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Seeded, bounded owner and parser checks. No live peer, Android launch, microphone or store is used. */
class FullSurfaceAbuseTest {
    private enum class Action {
        Admit, Dispatch, Cancel, Stop, Start, ReadVoice, FinishVoice,
        AskPermission, AnswerPermission, ReceiveIntent, ResolveTheme, ReceiveHttp
    }

    @Test fun seededCrossSurfaceSequencesPreserveOwnershipAndAdmission() {
        val themes = ThemeResolver.bundled()
        for (seed in 0 until 1_000) {
            val random = Random(seed)
            val actions = (Action.entries + Action.entries).shuffled(random)
            val run = Run(random, themes)
            try {
                actions.forEachIndexed { index, action ->
                    try {
                        run.apply(action)
                    } catch (failure: AssertionError) {
                        throw AssertionError("seed=$seed, prefix=${actions.take(index + 1)}", failure)
                    } catch (failure: Exception) {
                        throw AssertionError("seed=$seed, prefix=${actions.take(index + 1)}", failure)
                    }
                }
            } finally {
                run.close()
            }
        }
    }

    private class Run(private val random: Random, private val themes: ThemeResolver) {
        private val voice = VoiceScreenRun(visible = true)
        private var visible = true
        private var read: VoiceGameRead? = null
        private var readMayPublish = false
        private var launch: LaunchTicket? = null
        private var sends = 0
        private var permission = PendingNetworkAction()
        private var pending = false
        private var continuations = 0

        fun apply(action: Action) {
            when (action) {
                Action.Admit, Action.Dispatch, Action.Cancel -> applyLaunch(action)
                Action.Stop -> stop()
                Action.Start, Action.ReadVoice, Action.FinishVoice -> applyVoice(action)
                Action.AskPermission -> {
                    assertEquals(!pending, permission.begin { continuations++ })
                    pending = true
                }
                Action.AnswerPermission -> answerPermission()
                Action.ReceiveIntent -> incomingIntent()
                Action.ResolveTheme -> resolveTheme()
                Action.ReceiveHttp -> receiveHttp()
            }
        }

        private fun applyLaunch(action: Action) {
            when (action) {
                Action.Admit -> {
                    val issued = LaunchOwnership.admit()
                    assertEquals(launch == null, issued != null)
                    if (issued != null) launch = issued
                }
                Action.Dispatch -> launch?.let { ticket ->
                    val before = sends
                    assertTrue(LaunchOwnership.startIfCurrent(ticket, null, repeat = false) { sends++ })
                    release()
                    assertFalse(LaunchOwnership.startIfCurrent(ticket, null, repeat = false) { sends++ })
                    assertEquals(before + 1, sends)
                }
                Action.Cancel -> launch?.let { ticket ->
                    val caller = Job().also { it.cancel() }
                    assertFalse(LaunchOwnership.startIfCurrent(ticket, caller, repeat = false) {
                        throw AssertionError("a cancelled caller dispatched")
                    })
                    release()
                }
                else -> error("not a launch action: $action")
            }
        }

        private fun applyVoice(action: Action) {
            when (action) {
                Action.Start -> { voice.started(); visible = true }
                Action.ReadVoice -> {
                    val next = voice.readBegins()
                    assertEquals(visible, next != null)
                    if (next != null) { read = next; readMayPublish = true }
                }
                Action.FinishVoice -> read?.let {
                    voice.readEnds(it)
                    assertEquals(readMayPublish && visible, voice.owns(it))
                }
                else -> error("not a voice action: $action")
            }
        }

        private fun stop() {
            voice.stopped()
            visible = false
            readMayPublish = false
            read?.let { assertFalse(voice.owns(it)) }
            launch?.let { ticket ->
                assertTrue(LaunchOwnership.retireBeforeDispatch(ticket))
                release()
                assertFalse(LaunchOwnership.startIfCurrent(ticket, null, repeat = false) {
                    throw AssertionError("a retired ticket dispatched")
                })
            }
            val before = continuations
            permission.close()
            permission.answer(mapOf(LocalNetworkAccess.PERMISSION to true))
            assertEquals(before, continuations)
            permission = PendingNetworkAction()
            pending = false
        }

        private fun answerPermission() {
            val answer = random.nextBoolean()
            val before = continuations
            val expected = if (pending && answer) before + 1 else before
            val result = if (answer) mapOf(LocalNetworkAccess.PERMISSION to random.nextBoolean()) else emptyMap()
            repeat(2) { permission.answer(result) }
            assertEquals(expected, continuations)
            pending = false
        }

        private fun incomingIntent() {
            val accepted = random.nextBoolean()
            val attempted = mutableListOf<String>()
            val extras = mapOf(
                AndroidBbs.EXTRA_OPEN to if (accepted) AndroidBbs.OPEN_BBS else "bbs\u0000",
                "android.intent.extra.INTENT" to "#Intent;component=example.test/.Private;end",
                "command" to "delete",
            )
            val result = incomingNavigation(false, "android.intent.action.VIEW", emptySet()) { key ->
                attempted += key
                extras[key]
            }
            val expected = if (accepted) IncomingNavigation.OpenBbsPage(false) else IncomingNavigation.Ordinary(false)
            assertEquals(expected, result)
            assertEquals(listOf(AndroidBbs.EXTRA_OPEN), attempted)
        }

        private fun resolveTheme() {
            val valid = random.nextBoolean()
            val size = random.nextInt(16, 33).toFloat()
            val requested = if (valid) size.toString() else listOf("NaN", "Infinity", "-1", "2147483648").random(random)
            val key = "metric.bodySp"
            val result = themes.resolve(mapOf(key to requested))
            assertEquals(!valid, key in result.rejectedKeys)
            assertEquals(if (valid) size else themes.resolve(emptyMap()).theme.metric(MetricRole.BODY),
                result.theme.metric(MetricRole.BODY), 0f)
        }

        private fun receiveHttp() {
            val length = random.nextInt(1, 17)
            val accepted = random.nextBoolean()
            val framing = if (accepted) length.toString() else listOf("-1", "+1", "2147483648", "33").random(random)
            val body = "x".repeat(length)
            val input = ByteArrayInputStream(
                "POST /upload HTTP/1.1\r\nContent-Length: $framing\r\n\r\n$body".toByteArray())
            if (accepted) {
                assertEquals(body, checkNotNull(Request.read(input, bodyLimit = { 16 })).body.decodeToString())
                assertNull(Request.read(input))
            } else {
                assertThrows(IOException::class.java) { Request.read(input, bodyLimit = { 16 }) }
                assertEquals(length, input.available())
            }
        }

        private fun release() {
            launch?.let(LaunchOwnership::release)
            launch = null
        }

        fun close() {
            release()
            permission.close()
        }
    }
}
