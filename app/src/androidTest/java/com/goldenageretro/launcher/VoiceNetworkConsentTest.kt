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
import android.content.ContextWrapper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.NetworkChoice
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.TalkStep
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit real UI approval must publish a device-local receipt before acknowledging it. No speech fixture. */
@RunWith(AndroidJUnit4::class)
class VoiceNetworkConsentTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private fun isolated(body: (File) -> Unit) {
        val directory = File(context.cacheDir, "voice-consent417-store")
        assertTrue(directory.mkdirs() || directory.isDirectory)
        try { body(directory) } finally {
            assertTrue(directory.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator))
            directory.deleteRecursively()
        }
    }

    @Test fun missingAndMalformedReceiptsNeverGrantApproval() = isolated { directory ->
        val store = NetworkSpeechConsent(directory)
        assertEquals(NetworkChoice.Unasked, store.read())
        File(directory, "network-speech-approval-v1").writeText("Accepted")
        assertEquals(NetworkChoice.Unasked, store.read())
    }

    @Test fun durableApprovalIsReadByFreshInstance() = isolated { directory ->
        assertTrue(NetworkSpeechConsent(directory).approve())
        assertEquals(NetworkChoice.Accepted, NetworkSpeechConsent(directory).read())
        assertEquals(listOf("network-speech-approval-v1"), directory.listFiles()!!.map { it.name })
    }

    @Test fun interruptedStagingRetainsVerifiedApproval() = isolated { directory ->
        assertTrue(NetworkSpeechConsent(directory).approve())
        File(directory, "network-speech-approval-v1.new").writeText("incomplete replacement")
        assertEquals(NetworkChoice.Accepted, NetworkSpeechConsent(directory).read())
    }

    @Test fun invalidPublicationIsNotAcknowledged() = isolated { directory ->
        val blocked = File(directory, "not-a-directory").apply { writeText("preserve") }
        assertFalse(NetworkSpeechConsent(blocked).approve())
        assertEquals(NetworkChoice.Unasked, NetworkSpeechConsent(blocked).read())
        assertEquals("preserve", blocked.readText())
    }

    @Test fun oversizedReceiptCannotHideTrailingData() = isolated { directory ->
        File(directory, "network-speech-approval-v1").writeText("network-speech-approved-v1\n" + "x".repeat(200))
        assertEquals(NetworkChoice.Unasked, NetworkSpeechConsent(directory).read())
    }

    @Test fun freshControllerRestoresApprovalWithoutOpeningMicrophone() = isolated { directory ->
        assertTrue(NetworkSpeechConsent(directory).approve())
        val isolated = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = directory
            override fun getApplicationContext(): Context = this
        }
        val before = sessionChoice
        try {
            sessionChoice = NetworkChoice.Unasked
            val controller = VoiceController(isolated, { 1_000L }, { error("Restoring consent must not capture") })
            assertEquals(NetworkChoice.Accepted, controller.choice)
            assertEquals(TalkState.Idle, controller.talk)
            controller.capture.close()
        } finally { sessionChoice = before }
    }

    @Test fun failedApprovalKeepsQuestionAndNeverGrantsConsent() = isolated { directory ->
        val blocked = File(directory, "blocked").apply { writeText("preserve") }
        val isolated = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = blocked
            override fun getApplicationContext(): Context = this
        }
        val before = sessionChoice
        val controller = VoiceController(isolated, { 1_000L }, { error("No capture") })
        try {
            ui.runOnUiThread {
                controller.choice = NetworkChoice.Unasked
                controller.step(TalkStep(TalkState.NeedsNetworkChoice, emptyList(), 1))
                ui.activity.setContent { Column { TalkQuestion(theme, controller.talk, controller) { } } }
            }
            ui.onNodeWithText(context.getString(R.string.voice_network_use)).performClick()
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(context.getString(R.string.voice417_remember_failed)).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(NetworkChoice.Unasked, controller.choice)
            assertEquals(TalkState.NeedsNetworkChoice, controller.talk)
            assertEquals("preserve", blocked.readText())
        } finally {
            ui.runOnUiThread { controller.cancel(); controller.capture.close(); sessionChoice = before }
        }
    }

    @Test fun useItPublishesApprovalBeforeDismissal() {
        val directory = File(context.cacheDir, "voice-consent417-ui")
        assertTrue(directory.mkdirs() || directory.isDirectory)
        val isolated = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir(): File = directory
            override fun getApplicationContext(): Context = this
        }
        val before = sessionChoice
        val controller = VoiceController(isolated, { 1_000L }, {})
        try {
            ui.runOnUiThread {
                controller.choice = NetworkChoice.Unasked
                controller.step(TalkStep(TalkState.NeedsNetworkChoice, emptyList(), 1))
                ui.activity.setContent { Column { TalkQuestion(theme, controller.talk, controller) { } } }
            }
            ui.onNodeWithText(context.getString(R.string.voice_network_use)).performClick()
            ui.waitUntil(5_000) { controller.talk == TalkState.Idle }
            assertEquals(NetworkChoice.Accepted, controller.choice)
            val receipt = File(directory, "network-speech-approval-v1")
            assertTrue("accepted consent must survive process loss, not only sessionChoice", receipt.isFile)
            assertEquals("network-speech-approved-v1\n", receipt.readText())
        } finally {
            ui.runOnUiThread { controller.cancel(); controller.capture.close(); sessionChoice = before }
            assertTrue(directory.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator))
            directory.deleteRecursively()
        }
    }
}
