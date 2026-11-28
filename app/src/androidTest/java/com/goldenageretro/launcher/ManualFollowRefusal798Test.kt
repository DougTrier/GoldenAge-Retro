/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.launcher.backup.BackupSection
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Baseline798: the actual store refuses its own obstructed sidecar; the real bar must retain the failed edit. */
@RunWith(AndroidJUnit4::class)
class ManualFollowRefusal798Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun aRefusedFollowWriteRetainsDesiredOffAndShowsItsFailure() {
        val context798 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", context798.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("manual798-mode"))
        val store798 = ManualFollow(context798)
        assertTrue("owned saved On prerequisite", store798.save(true))
        val base798 = File(context798.filesDir, "manual-follow")
        val obstruction798 = File(context798.filesDir, "manual-follow.new")
        assertEquals("1", base798.readText())
        assertFalse("refuse an existing sidecar fixture", obstruction798.exists())
        assertTrue(obstruction798.mkdir())
        val canary798 = File(obstruction798, "owned-refusal798")
        canary798.writeText("retained-canary798")
        val attempts798 = AtomicInteger()
        val result798 = AtomicReference<Boolean?>()
        val requested798 = AtomicReference<Boolean?>()
        val state798 = ManualWorkspaceState(true)
        try {
            val theme798 = ThemeResolver.bundled().resolve(emptyMap()).theme
            ui.activityRule.scenario.onActivity { activity798 ->
                activity798.setContent {
                    Wide798(theme798) {
                        ManualWorkspaceBar(theme798, state798, followSaved = { desired798 ->
                            attempts798.incrementAndGet()
                            requested798.set(desired798)
                            store798.save(desired798).also { result798.set(it) }
                        }, onClose = {})
                    }
                }
            }
            ui.waitUntil(15_000L) { ui.activity.hasWindowFocus() }
            ui.onNode(hasText("Follow settings: On") and hasClickAction()).assertIsDisplayed().performClick()
            ui.waitUntil(15_000L) { result798.get() != null }
            ui.waitForIdle()
            assertEquals("one explicit actual store attempt", 1, attempts798.get())
            assertEquals(false, requested798.get())
            assertEquals("actual AtomicFile write refused", false, result798.get())
            assertEquals("last durable On remains exact", "1", base798.readText())
            assertEquals("owned obstruction remains exact", "retained-canary798", canary798.readText())
            assertTrue("the failed ordinary edit must remain visible with desired Off",
                ui.onAllNodes(hasText("Follow settings: Off")).fetchSemanticsNodes().isNotEmpty())
            assertTrue("the refusal must have an explicit not-saved explanation",
                ui.onAllNodes(hasText("That choice could not be kept. Try again.")).fetchSemanticsNodes().isNotEmpty())
        } finally {
            ui.activityRule.scenario.onActivity { it.setContent { } }
            assertEquals("retained-canary798", canary798.readText())
            assertTrue(canary798.delete())
            assertTrue(obstruction798.delete())
        }
    }

    private val context798 get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val saved798 get() = File(context798.filesDir, ManualFollowStorage.SAVED)
    private val pending798 get() = File(context798.filesDir, ManualFollowStorage.PENDING)

    private fun require798() {
        assertEquals("com.goldenageretro.launcher.proof", context798.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("manual798-mode"))
    }

    private fun mount798(save798: (Boolean) -> Boolean = ManualFollow(context798)::save) {
        require798()
        val theme798 = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity798 ->
            activity798.setContent { Wide798(theme798) { ManualWorkspaceBar(theme798, ManualWorkspaceState(true), save798, {}) } }
        }
        ui.waitUntil(15_000L) { ui.activity.hasWindowFocus() }
    }

    private fun shown798(text798: String) = ui.onAllNodes(hasText(text798)).fetchSemanticsNodes().isNotEmpty()
    private fun await798(text798: String) { ui.waitUntil(15_000L) { shown798(text798) } }
    private fun click798(text798: String) {
        await798(text798)
        ui.onNode(hasText(text798) and hasClickAction()).performClick()
    }

    private fun block798(name798: String): File {
        val directory798 = File(context798.filesDir, name798 + ".new")
        assertFalse(directory798.exists()); assertTrue(directory798.mkdir())
        return File(directory798, "owned798").also { it.writeText("preserve798") }
    }

    private fun unblock798(canary798: File) {
        assertEquals("preserve798", canary798.readText())
        assertTrue(canary798.delete()); assertTrue(canary798.parentFile!!.delete())
    }

    private fun refused798(body798: () -> Unit) {
        require798(); assertTrue(ManualFollow(context798).save(true))
        val canary798 = block798(ManualFollowStorage.SAVED)
        try {
            mount798(); click798("Follow settings: On")
            await798("That choice could not be kept. Try again.")
            assertEquals("0", pending798.readText()); assertEquals("1", saved798.readText())
            body798()
        } finally { unblock798(canary798) }
    }

    @Test fun bRetryCommitsTheExactFailedChoiceAndRetiresItsDraft() {
        require798(); assertTrue(ManualFollow(context798).save(true))
        val canary798 = block798(ManualFollowStorage.SAVED)
        var removed798 = false
        try {
            mount798(); click798("Follow settings: On")
            await798("That choice could not be kept. Try again.")
            assertEquals("0", pending798.readText()); assertEquals("1", saved798.readText())
            unblock798(canary798); removed798 = true
            click798("Try again")
            ui.waitUntil(15_000L) { saved798.readText() == "0" && !pending798.exists() }
            await798("Follow settings: Off")
            ui.waitUntil(15_000L) { !shown798("That choice could not be kept. Try again.") }
            assertFalse(ManualFollow(context798).read())
        } finally { if (!removed798) unblock798(canary798) }
    }

    @Test fun cUseSavedExplicitlyDiscardsOnlyTheUnfinishedChoice() {
        refused798 {
            click798("Use saved")
            await798("Follow settings: On")
            ui.waitUntil(15_000L) { !pending798.exists() }
            assertEquals("1", saved798.readText())
            assertFalse(shown798("That choice could not be kept. Try again."))
        }
    }

    @Test fun dDraftRefusalRetainsLiveIntentWithoutClaimingRecovery() {
        require798(); assertTrue(ManualFollow(context798).save(true))
        val baseCanary798 = block798(ManualFollowStorage.SAVED)
        val draftCanary798 = block798(ManualFollowStorage.PENDING)
        try {
            mount798(); click798("Follow settings: On")
            await798("That choice could not be kept. Try again.")
            await798(context798.getString(R.string.manual798_unretained))
            assertTrue(shown798("Follow settings: Off")); assertFalse(pending798.exists())
            assertEquals("1", saved798.readText())
        } finally { unblock798(draftCanary798); unblock798(baseCanary798) }
    }

    @Test fun eNewerIntentWinsOverADelayedOlderStoreCallback() {
        require798(); val store798 = ManualFollow(context798); assertTrue(store798.save(true))
        val entered798 = CountDownLatch(1); val release798 = CountDownLatch(1)
        val calls798 = AtomicInteger(); val oldResult798 = AtomicReference<Boolean?>()
        try {
            mount798 { value798 ->
                if (calls798.incrementAndGet() == 1) {
                    entered798.countDown()
                    check(release798.await(15, TimeUnit.SECONDS))
                    store798.save(value798).also { oldResult798.set(it) }
                } else store798.save(value798)
            }
            click798("Follow settings: On")
            assertTrue(entered798.await(15, TimeUnit.SECONDS))
            click798("Follow settings: Off")
            release798.countDown()
            ui.waitUntil(15_000L) { calls798.get() == 2 && oldResult798.get() != null && !pending798.exists() }
            assertEquals(false, oldResult798.get()); assertEquals("1", saved798.readText())
            assertTrue(shown798("Follow settings: On"))
            assertFalse(shown798("That choice could not be kept. Try again."))
        } finally { release798.countDown() }
    }

    @Test fun fClosingAndReopeningTheViewRetainsTheFailedEdit() {
        refused798 {
            ui.activityRule.scenario.onActivity { it.setContent { } }
            ui.activityRule.scenario.recreate()
            mount798()
            await798("Follow settings: Off")
            await798("That choice could not be kept. Try again.")
            assertEquals("1", saved798.readText()); assertEquals("0", pending798.readText())
        }
    }

    @Test fun gSettingsBackupRestoresSavedAndInspectionOnlyPendingBytes() = runBlocking {
        require798(); assertTrue(ManualFollow(context798).save(true))
        assertTrue(ManualFollowStorage(context798).restoreValue(ManualFollowStorage.PENDING, "0"))
        val output798 = ByteArrayOutputStream()
        Backups.write(context798, output798)
        val incoming798 = Backups.stage(ByteArrayInputStream(output798.toByteArray())).first!!
        val settings798 = JSONObject(String(incoming798.sections.getValue(BackupSection.SETTINGS)))
        assertEquals("1", settings798.getString("manual-follow"))
        assertEquals("0", settings798.getString("manual-follow.pending"))
        assertTrue(ManualFollow(context798).save(false)); assertFalse(pending798.exists())
        val result798 = Backups.restore(context798, incoming798, setOf(BackupSection.SETTINGS))!!.single()
        assertEquals(0, result798.failed); assertTrue(result798.applied >= 2)
        mount798(); await798("Follow settings: Off")
        await798(context798.getString(R.string.manual798_recovered))
        assertTrue(ManualFollow(context798).read()); assertEquals("1", saved798.readText())
        assertEquals("0", pending798.readText())
    }

    @Test fun hSeedAnUnfinishedChoiceForASeparateColdProcess() {
        refused798 {
            assertEquals("0", pending798.readText())
            File(context798.filesDir, "manual798-cold-pid").writeText(android.os.Process.myPid().toString())
        }
    }

    @Test fun iColdProcessInspectsPendingWithoutApplyingIt() {
        require798()
        assertEquals("cold", InstrumentationRegistry.getArguments().getString("manual798-phase"))
        val prior798 = File(context798.filesDir, "manual798-cold-pid")
        assertTrue(prior798.readText().toInt() != android.os.Process.myPid())
        assertEquals("1", saved798.readText()); assertEquals("0", pending798.readText())
        assertTrue(ManualFollow(context798).read())
        mount798(); await798("Follow settings: Off")
        await798(context798.getString(R.string.manual798_recovered))
        await798(context798.getString(R.string.manual798_using_saved, context798.getString(R.string.panels_on)))
        assertTrue(ManualFollow(context798).read())
        assertEquals("1", saved798.readText()); assertEquals("0", pending798.readText())
        assertTrue(prior798.delete())
    }

    @Test fun jThrownIoFailureIsReportedAndRetainsItsDraft() {
        require798(); assertTrue(ManualFollow(context798).save(true))
        mount798 { throw IOException("owned798 refused callback") }
        click798("Follow settings: On")
        await798("That choice could not be kept. Try again.")
        assertTrue(shown798("Follow settings: Off"))
        assertEquals("0", pending798.readText()); assertEquals("1", saved798.readText())
    }

    @Test fun kRestoreFenceRejectsTheOlderDelayedWriter() {
        require798(); val store798 = ManualFollow(context798); assertTrue(store798.save(true))
        val entered798 = CountDownLatch(1); val release798 = CountDownLatch(1)
        val oldResult798 = AtomicReference<Boolean?>(); val restoreResult798 = AtomicReference<Boolean?>()
        var restore798: Thread? = null
        try {
            mount798 { value798 ->
                entered798.countDown(); check(release798.await(15, TimeUnit.SECONDS))
                store798.save(value798).also { oldResult798.set(it) }
            }
            click798("Follow settings: On"); assertTrue(entered798.await(15, TimeUnit.SECONDS))
            val stamp798 = ManualFollowStorage.stamp()
            restore798 = Thread {
                ManualFollowStorage.restoring(context798) {
                    restoreResult798.set(ManualFollowStorage(context798).restoreValue(ManualFollowStorage.SAVED, "0"))
                }
            }.also { it.start() }
            ui.waitUntil(15_000L) { ManualFollowStorage.stamp() !== stamp798 }
            release798.countDown(); restore798.join(15_000L); assertFalse(restore798.isAlive)
            ui.waitUntil(15_000L) { oldResult798.get() != null && restoreResult798.get() != null }
            assertEquals(false, oldResult798.get()); assertEquals(true, restoreResult798.get())
            await798("Follow settings: Off")
            await798(context798.getString(R.string.manual798_recovered))
            assertEquals("0", saved798.readText()); assertEquals("0", pending798.readText())
        } finally { release798.countDown(); restore798?.join(15_000L) }
    }

    @Test fun lBackupRefusesLinkedOrMalformedPendingWithoutChangingTheTarget() = runBlocking {
        require798(); assertTrue(ManualFollow(context798).save(true))
        val target798 = File(context798.filesDir, "manual798-link-target")
        assertFalse(target798.exists()); target798.writeText("preserve798")
        assertFalse(pending798.exists())
        java.nio.file.Files.createSymbolicLink(pending798.toPath(), target798.toPath())
        try {
            val output798 = ByteArrayOutputStream()
            val error798 = try { Backups.write(context798, output798); null }
                catch (caught798: IOException) { caught798 }
            assertTrue(error798 != null); assertEquals(0, output798.size())
            assertEquals("preserve798", target798.readText()); assertEquals("1", saved798.readText())
            assertFalse(ManualFollowStorage(context798).restoreValue(ManualFollowStorage.PENDING, "0"))
        } finally {
            assertTrue(java.nio.file.Files.isSymbolicLink(pending798.toPath()))
            java.nio.file.Files.delete(pending798.toPath()); assertTrue(target798.delete())
        }
        pending798.writeText("invalid798")
        try {
            assertTrue(ManualFollowStorage(context798).snapshot().unreadable)
            assertFalse(ManualFollowStorage(context798).restoreValue(ManualFollowStorage.PENDING, "0"))
            assertEquals("invalid798", pending798.readText())
        } finally { assertTrue(pending798.delete()) }
    }
}

/**
 * These cases press the bar's own Follow settings control. A window narrower than fourteen actions folds it into More
 * (baseline 871), and a portrait phone-width emulator is narrower; so the bar is shown at a forced width that holds the
 * full bar, through Compose's documented ForcedSize, which lowers the density to fit and keeps every control on screen
 * (baseline 1094). The bar's own layout is ManualBarFrame871's tests' subject, not this class's.
 */
@androidx.compose.runtime.Composable
private fun Wide798(theme: com.goldenageretro.theme.Theme, content: @androidx.compose.runtime.Composable () -> Unit) {
    androidx.compose.foundation.layout.BoxWithConstraints {
        val needed = (theme.metric(com.goldenageretro.theme.MetricRole.ACTION) * WIDE_ACTIONS_798).dp
        DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(
            androidx.compose.ui.unit.DpSize(maxOf(maxWidth, needed), maxHeight))) { content() }
    }
}

// ManualBarFrame871's fourteen actions, and one more for its spacing.
private const val WIDE_ACTIONS_798 = 15
