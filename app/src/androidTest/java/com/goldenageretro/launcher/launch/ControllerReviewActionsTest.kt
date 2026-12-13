/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.provider.DocumentsContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.assertWholeLabel
import com.goldenageretro.launcher.controls.ControllerAction
import com.goldenageretro.launcher.controls.ControllerDelivery
import com.goldenageretro.launcher.controls.ControllerReview
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.EmulatorSafVault
import com.goldenageretro.launcher.controls.ReviewControls
import com.goldenageretro.launcher.update.ControlsOperation
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import com.goldenageretro.theme.ThemeResolver
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The actual review in a narrow scroll viewport. Only the two local callbacks are exercised. */
@RunWith(AndroidJUnit4::class)
class ControllerReviewActionsTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @Test fun pickerRestorationKeepsTheReviewedInstallationAndOperation() {
        val spec = EmulatorMappingProfiles.TIER_1_SPECS.first()
        val saver = ManageControlsPicker.Saver
        for (action in ControllerAction.entries) {
            val restore = action == ControllerAction.ORIGINAL || action == ControllerAction.LATEST
            val original = ManageControlsPicker(spec.packageName, 123L, action, if (restore) null else "pad-key")
            val saved = with(saver) { checkNotNull(SaverScope { true }.save(original)) }
            assertEquals(original, saver.restore(saved))
            assertEquals(null, saver.restore(listOf(spec.packageName, 0L, action.name, "")))
            assertEquals(null, saver.restore(listOf(spec.packageName, action.name)))
        }
    }

    @Test fun replacingActiveControlsOffersBackupAndAnIndependentCancel() {
        review(ControllerAction.APPLY, R.string.controls_confirm_replace, R.string.controls_back_up_apply)
    }

    @Test fun replacingOnlyTheExtraProfileExplainsWhatStaysUnchanged() {
        review(ControllerAction.SECONDARY, R.string.controls_confirm_secondary, R.string.controls_update_extra)
    }

    @Test fun activatingAnExtraProfileRequiresItsOwnConfirmationAndOffersCancel() {
        review(ControllerAction.ACTIVATE, R.string.controls_confirm_activate, R.string.controls_back_up_apply)
    }

    @Test fun originalRestoreIdentifiesTheOriginalBackup() {
        review(ControllerAction.ORIGINAL, R.string.controls_confirm_original, R.string.controls_restore_original)
    }

    @Test fun latestRestoreIdentifiesTheSavedEdits() {
        review(ControllerAction.LATEST, R.string.controls_confirm_edits, R.string.controls_restore_edits)
    }

    @Test fun extraProfileButtonNeverSelectsActiveControlsEvenBeforeTheFirstMapping() {
        val spec = EmulatorMappingProfiles.TIER_1_SPECS.first()
        val initial = EmulatorAutomationRecord(spec.packageName)
        val active = initial.copy(mappingStatus = EmulatorMappingStatus.MAPPED, mappedFirstInstallTime = 19L)
        val record = mutableStateOf(initial)
        val taps = mutableListOf<ControllerAction>()
        ui.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Column(Modifier.requiredSize(256.dp, 180.dp).verticalScroll(rememberScrollState())) {
                    ControlsSectionCard(theme, spec, record.value, installedAt = 19L, busy = false) { taps += it }
                }
            }
        }
        for (mode in listOf(initial, active, active.copy(mappedSecondaryOnly = true))) {
            ui.runOnIdle { record.value = mode }
            val applyId = if (mode == initial) R.string.controls_apply else R.string.emulators_hub_controls_reapply
            val extraId = if (mode == initial) R.string.controls_save_extra else R.string.controls_update_extra
            val apply = ui.onNodeWithText(context.getString(applyId))
            if (mode.mappedSecondaryOnly) apply.assertDoesNotExist() else apply.assertHasClickAction()
            button(context.getString(extraId)).performTouchInput { click() }
        }
        ui.runOnIdle { assertEquals(List(3) { ControllerAction.SECONDARY }, taps) }
    }

    @Test fun extraProfileScopeSurvivesThePickerAndReviewWithoutBypassingFolderProtection() {
        val initial = EmulatorAutomationRecord(EmulatorMappingProfiles.TIER_1_SPECS.first().packageName)
        val saved = initial.copy(mappingStatus = EmulatorMappingStatus.MAPPED, mappedFirstInstallTime = 19L,
            lastBackupRelPath = "original")
        fun choose(record: EmulatorAutomationRecord, tree: String?, selected: String?, granted: Boolean) =
            requestedControlsOperation(record, ControllerAction.SECONDARY, tree, selected, granted, 19L)
        assertEquals(ControlsOperation.PICK_FOLDER, choose(initial, null, null, false))
        assertEquals(ControlsOperation.SECONDARY, choose(initial, null, "chosen", false))
        assertEquals(ControlsOperation.PICK_FOLDER, choose(saved, "chosen", null, false))
        assertEquals(ControlsOperation.WRONG_FOLDER, choose(saved, "chosen", "other", false))
        assertEquals(ControlsOperation.SECONDARY, choose(saved, "chosen", null, true))
        assertEquals(ControlsOperation.SECONDARY, choose(saved, "chosen", "chosen", true))
    }

    @Test fun aSurvivingGrantDoesNotChooseTheFolderForAReinstalledEmulator() {
        val flycast = EmulatorMappingProfiles.TIER_2_SPECS.single { it.id == "flycast" }
        val active = EmulatorAutomationRecord(flycast.packageName, EmulatorMappingStatus.MAPPED, 20L)
        fun choose(record: EmulatorAutomationRecord, action: ControllerAction, picked: String? = null) =
            requestedControlsOperation(record, action, "A", picked, hasSavedAccess = true, expectedInstalledAt = 20L)
        assertEquals(ControlsOperation.APPLY, choose(active, ControllerAction.APPLY))
        assertEquals(ControlsOperation.SECONDARY, choose(active, ControllerAction.SECONDARY))
        for (previous in listOf(0L, 19L)) {
            val stale = active.copy(mappedFirstInstallTime = previous)
            assertEquals(ControlsOperation.PICK_FOLDER, choose(stale, ControllerAction.APPLY))
            assertEquals(ControlsOperation.PICK_FOLDER, choose(stale, ControllerAction.SECONDARY))
            assertEquals(ControlsOperation.APPLY, choose(stale, ControllerAction.APPLY, "B"))
            assertEquals(ControlsOperation.SECONDARY, choose(stale, ControllerAction.SECONDARY, "B"))
            val pending = stale.copy(controlsPending = true)
            assertEquals(ControlsOperation.WRONG_FOLDER, choose(pending, ControllerAction.APPLY, "B"))
            val backedUp = stale.copy(lastBackupRelPath = "original", lastEditedBackupRelPath = "edits")
            assertEquals(ControlsOperation.WRONG_FOLDER, choose(backedUp, ControllerAction.SECONDARY, "B"))
            for (restore in listOf(ControllerAction.ORIGINAL, ControllerAction.LATEST)) {
                assertEquals(ControlsOperation.PICK_FOLDER, choose(backedUp, restore))
                assertEquals(ControlsOperation.WRONG_FOLDER, choose(backedUp, restore, "B"))
                assertEquals(ControlsOperation.RESTORE, choose(backedUp, restore, "A"))
            }
        }
    }

    @Test fun refreshingTheInstallationRemovesStaleExtraActivationAndExplainsThePicker() {
        val flycast = EmulatorMappingProfiles.TIER_2_SPECS.single { it.id == "flycast" }
        val saved = EmulatorAutomationRecord(
            flycast.packageName, EmulatorMappingStatus.MAPPED, mappedFirstInstallTime = 19L,
            mappedSecondaryOnly = true, secondarySha256 = "1".repeat(64),
        )
        val installed = mutableStateOf(19L)
        ui.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ControlsSectionCard(theme, flycast, saved, installedAt = installed.value, busy = false) {
                    error("Changing the installation must not invoke an action")
                }
            }
        }
        val activate = context.getString(R.string.controls_activate_extra)
        val reselect = context.getString(R.string.controls_reselect_folder)
        ui.onNodeWithText(activate).assertHasClickAction()
        ui.onNodeWithText(reselect).assertDoesNotExist()
        ui.runOnIdle { installed.value = 20L }
        ui.onNodeWithText(activate).assertDoesNotExist()
        ui.onNodeWithText(reselect).assertExists()
        ui.onNodeWithText(context.getString(R.string.emulators_hub_secondary_only)).assertDoesNotExist()
        ui.onNodeWithText(context.getString(R.string.controls_update_extra)).assertDoesNotExist()
        ui.onNodeWithText(context.getString(R.string.controls_save_extra)).assertHasClickAction()
        ui.onNodeWithText(context.getString(R.string.controls_apply)).assertDoesNotExist()
    }

    @Test fun activationIsAnExplicitChoiceAndCannotChangeTheFolderOrAutomaticReapply() {
        val spec = EmulatorMappingProfiles.TIER_1_SPECS.single { it.id == "dolphin" }
        val record = EmulatorAutomationRecord(
            spec.packageName, EmulatorMappingStatus.MAPPED, mappedFirstInstallTime = 19L, mappedSecondaryOnly = true,
            secondarySha256 = "1".repeat(64),
        )
        val taps = mutableListOf<ControllerAction>()
        ui.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Column(Modifier.requiredSize(256.dp, 180.dp).verticalScroll(rememberScrollState())) {
                    ControlsSectionCard(theme, spec, record, installedAt = 19L, busy = false) { taps += it }
                }
            }
        }
        ui.onNodeWithText(context.getString(R.string.controls_dolphin_scope)).assertExists()
        button(context.getString(R.string.controls_activate_extra)).performClick()
        button(context.getString(R.string.controls_update_extra)).performClick()
        ui.runOnIdle { assertEquals(listOf(ControllerAction.ACTIVATE, ControllerAction.SECONDARY), taps) }
        fun choose(request: ControllerAction, picked: String?, granted: Boolean) =
            requestedControlsOperation(record, request, "saved", picked, granted, 19L)
        assertEquals(ControlsOperation.PICK_FOLDER, choose(ControllerAction.ACTIVATE, null, false))
        assertEquals(ControlsOperation.WRONG_FOLDER, choose(ControllerAction.ACTIVATE, "other", false))
        assertEquals(ControlsOperation.APPLY, choose(ControllerAction.ACTIVATE, "saved", false))
        assertEquals(ControlsOperation.APPLY, choose(ControllerAction.ACTIVATE, null, true))
        assertEquals(ControlsOperation.SECONDARY, choose(ControllerAction.APPLY, null, true))
        assertEquals(ControlsOperation.SECONDARY, choose(ControllerAction.SECONDARY, null, true))
    }

    @Test fun activationBindsToTheUnchangedGeneratedExtraAndReviewedActiveFile() {
        val spec = EmulatorMappingProfiles.TIER_2_SPECS.single { it.id == "ppsspp" }
        val layout = ControllerFaceLayout.XBOX
        val preset = EmulatorMappingProfiles.generateProfile(spec, null, layout, isSecondary = true)
        val digest = EmulatorSafVault.sha256Hex(preset.toByteArray())
        val record = EmulatorAutomationRecord(
            spec.packageName, EmulatorMappingStatus.MAPPED, mappedFirstInstallTime = 20L,
            mappedLayout = layout.name, mappedSecondaryOnly = true, secondarySha256 = digest,
        )
        // Only a URI value is needed to bind the review. No provider is opened.
        val tree = DocumentsContract.buildTreeDocumentUri("example.test", "root")
        val review = ControllerReview(
            tree, ControllerAction.ACTIVATE, record, 20L, layout, "before", digest, "output", spec, null,
        )
        val prompt = assertThrows(ReviewControls::class.java) {
            review.checkApproval(null, false, true, digest)
        }
        assertEquals(ControllerAction.ACTIVATE, prompt.review.action)
        review.checkApproval(prompt.review, false, true, digest)
        for (changed in listOf(
            review.copy(secondary = null), review.copy(secondary = "edited"),
            review.copy(installedAt = 21L), review.copy(layout = ControllerFaceLayout.NINTENDO),
            review.copy(record = record.copy(controlsPending = true)),
            review.copy(record = record.copy(secondarySha256 = "old")),
        )) assertThrows(ControllerDelivery.ChangedExtra::class.java) {
            changed.checkApproval(null, false, true, digest)
        }
        assertThrows(ControllerDelivery.ChangedExtra::class.java) {
            review.checkApproval(null, false, false, digest)
        }
        assertThrows(ControllerDelivery.ChangedExtra::class.java) {
            review.checkApproval(prompt.review, false, true, "different output")
        }
        assertThrows(IOException::class.java) {
            review.copy(primary = "edited").checkApproval(prompt.review, false, true, digest)
        }
        assertThrows(IOException::class.java) {
            review.checkApproval(prompt.review.copy(action = ControllerAction.APPLY), false, true, digest)
        }
    }

    @Test fun pspActivationChecksTheSelectedMemoryStickBeforeWriting() {
        review(ControllerAction.ACTIVATE, R.string.controls_confirm_ppsspp, R.string.controls_back_up_apply, psp = true)
    }

    @Test fun pspApplicationShowsTheFolderAndAllowsCancellation() {
        review(ControllerAction.APPLY, R.string.controls_confirm_ppsspp, R.string.controls_back_up_apply, psp = true)
    }

    @Test fun pspApplyRequiresReviewEvenWhenMissingUneditedOrAlreadyInspected() {
        val authority = "com.android.externalstorage.documents"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "primary:Games")
        for (spec in EmulatorMappingProfiles.TIER_2_SPECS.filter { EmulatorMappingProfiles.isPpsspp(it.id) }) {
            for (primary in listOf("", "same")) {
                val record = EmulatorAutomationRecord(spec.packageName, mappingStatus = EmulatorMappingStatus.MAPPED,
                    mappedFirstInstallTime = 20L, primarySha256 = primary)
                val proposal = ControllerReview(tree, ControllerAction.APPLY, record, 20L,
                    ControllerFaceLayout.XBOX, primary, "extra", "output", spec, null)
                val approval = assertThrows(ReviewControls::class.java) {
                    proposal.checkApproval(null, false, true, "extra")
                }.review
                assertEquals("primary:Games/PSP/SYSTEM/controls.ini", approval.pspFileLabel())
                proposal.checkApproval(approval, false, true, "extra")
                val other = DocumentsContract.buildTreeDocumentUri(authority, "primary:Other")
                assertThrows(IOException::class.java) {
                    proposal.copy(tree = other).checkApproval(approval, false, true, "extra")
                }
                assertThrows(IOException::class.java) {
                    proposal.copy(secondary = "changed").checkApproval(approval, false, true, "extra")
                }
                proposal.copy(action = ControllerAction.SECONDARY).checkApproval(null, false, true, "extra")
                val flycast = EmulatorMappingProfiles.TIER_2_SPECS.single { it.id == "flycast" }
                proposal.copy(destination = flycast).checkApproval(null, false, true, "extra")
            }
        }
    }

    private fun review(action: ControllerAction, warningId: Int, confirmId: Int, psp: Boolean = false) {
        val warning = context.getString(warningId)
        assertTrue(warning, warning.contains("GoldenAge_Backups"))
        val confirm = context.getString(confirmId)
        val cancel = context.getString(R.string.device_setup_keep_profile)
        val showing = mutableStateOf(true)
        val events = mutableListOf<String>()
        ui.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                if (showing.value) {
                    Column(Modifier.requiredSize(256.dp, 128.dp).verticalScroll(rememberScrollState())) {
                        ControllerReviewActions(
                            theme, action,
                            destination = if (psp) {
                                EmulatorMappingProfiles.specForPackage("org.ppsspp.ppsspp")
                            } else null,
                            fileLabel = if (psp) "primary:PSP/SYSTEM/controls.ini" else null,
                            onCancel = { events += "cancel"; showing.value = false },
                            onConfirm = { events += "confirm"; showing.value = false },
                        )
                    }
                }
            }
        }
        ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)).assertExists()
        ui.onAllNodes(hasClickAction()).assertCountEquals(2)
        if (psp) ui.onNodeWithText("primary:PSP/SYSTEM/controls.ini").assertExists()
        readEveryLine(warning)
        button(cancel).performTouchInput { click() }
        ui.onNodeWithText(confirm).assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf("cancel"), events)
            showing.value = true
        }
        ui.onNodeWithText(warning).assertIsDisplayed()
        button(confirm).performClick()
        ui.onNodeWithText(cancel).assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf("cancel", "confirm"), events) }
    }

    /** Scroll by the accessibility action and measure each line inside the visible portion of its text node. */
    private fun readEveryLine(warning: String) {
        val reader = ui.onNode(hasScrollAction())
        val viewport = reader.fetchSemanticsNode().boundsInRoot
        val text = ui.onNodeWithText(warning, useUnmergedTree = true)
        val layout = text.assertWholeLabel(warning)
        assertTrue("Exercise a warning taller than the pane", layout.size.height > viewport.height)
        for (line in 0 until layout.lineCount) {
            val top = layout.getLineTop(line)
            val bottom = layout.getLineBottom(line)
            val before = text.fetchSemanticsNode().positionInRoot.y
            if (before + bottom > viewport.bottom) {
                val move = before + (top + bottom) / 2f - viewport.center.y
                reader.performSemanticsAction(SemanticsActions.ScrollBy) { assertTrue(it(0f, move)) }
                ui.waitForIdle()
            }
            val node = text.fetchSemanticsNode()
            val at = node.positionInRoot
            val visible = viewport.intersect(node.boundsInRoot)
            assertTrue("$warning line $line at $at clipped by $visible",
                at.y + top >= visible.top && at.y + bottom <= visible.bottom &&
                    at.x + layout.getLineLeft(line) >= visible.left &&
                    at.x + layout.getLineRight(line) <= visible.right)
        }
    }

    private fun button(label: String) = ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        .assertHasClickAction().also {
            val node = it.fetchSemanticsNode()
            assertEquals(label, Role.Button, node.config[SemanticsProperties.Role])
            assertTrue(label, node.size.height >= 48 && node.size.width >= 48)
            assertEquals(label, node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
            assertEquals(label, node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
            ui.onNodeWithText(label, useUnmergedTree = true).assertWholeLabel(label)
        }
}
