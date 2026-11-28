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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The diagnosis account's own truthfulness (baseline 188 C2), on MainActivity's real window and a real page wearing
 * [manualReading]: a reading provider that refuses during a mark after a successful attach leaves the account partial
 * for good, and our observer is still retired from the owner it was installed on; a newer observer seen on that owner
 * makes the account partial and is left in place; a displacement once seen keeps the account partial even after ours is
 * back; a displacement made and undone entirely between observations is not seen, and the account says it cannot
 * exclude one; and a printer that throws the case's very failure back never replaces it nor suppresses it on itself.
 * Unreadable evidence is only ever reported, never an input to a product case.
 */
@RunWith(AndroidJUnit4::class)
class ManualDeltaLogAccountTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val reading = ManualReading(0)
    private val printed = mutableListOf<String>()
    private val failure = AssertionError("188 C2 case failure")

    private fun page() {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Column(Modifier.fillMaxWidth().height(PAGE_DP.dp).manualReading(reading)) {
                    Box(Modifier.fillMaxWidth().height(CONTENT_DP.dp))
                }
            }
        }
        ui.waitForIdle()
    }

    private fun log(provider: () -> ManualReading? = { reading }) =
        ManualDeltaLog(ui, provider) { line -> synchronized(printed) { printed += line } }

    private fun printedNow(): List<String> = synchronized(printed) { printed.toList() }

    private fun failed(log: ManualDeltaLog, method: String): Throwable? =
        runCatching { log.diagnosed(method) { throw failure } }.exceptionOrNull()

    // 01
    @Test fun aProviderRefusingDuringAMarkLeavesTheAccountPartialAndOurObserverRetired() {
        page()
        val refusing = AtomicBoolean(false)
        val log = log { if (refusing.get()) throw IllegalStateException("188 C2 provider refusal") else reading }
        log.attach()
        assertTrue("prerequisite: the log installed its observer on the shown owner",
            ui.runOnUiThread { reading.observer != null })
        refusing.set(true)
        log.mark("while the provider refuses")
        val caught = failed(log, "provider")
        assertTrue("the case's own failure is thrown", caught === failure)
        assertTrue("a refused mark is reported partial (${printedNow()})",
            printedNow().any { "partial (" in it && "mark refused" in it })
        assertTrue("the installed owner's observer is retired despite the provider",
            ui.runOnUiThread { reading.observer == null })
    }

    // 02
    @Test fun aNewerObserverSeenOnTheInstalledOwnerIsPartialAndLeftInPlace() {
        page()
        val newer = object : ManualReadingObserver {}
        val log = log()
        log.attach()
        ui.runOnUiThread { reading.observer = newer }
        log.mark("after a newer observer")
        val caught = failed(log, "displaced")
        assertTrue("the case's own failure is thrown", caught === failure)
        assertTrue("the account names the seen displacement as partial (${printedNow()})",
            printedNow().any { "partial (" in it && ManualDeltaLog.DISPLACED in it })
        assertTrue("the newer observer on the installed owner is left in place",
            ui.runOnUiThread { reading.observer === newer })
    }

    // 03
    @Test fun aDisplacementOnceSeenKeepsTheAccountPartialAfterOursIsBack() {
        page()
        val newer = object : ManualReadingObserver {}
        val log = log()
        log.attach()
        val ours = ui.runOnUiThread { reading.observer }
        ui.runOnUiThread { reading.observer = newer }
        log.mark("while displaced")
        ui.runOnUiThread { reading.observer = ours }
        val caught = failed(log, "reinstated")
        assertTrue("the case's own failure is thrown", caught === failure)
        assertTrue("a displacement once seen keeps the account partial (${printedNow()})",
            printedNow().any { "partial (" in it && ManualDeltaLog.DISPLACED in it })
        assertTrue("our reinstated observer is retired", ui.runOnUiThread { reading.observer == null })
    }

    // 04
    @Test fun aDisplacementBetweenObservationsIsNotSeenAndTheAccountSaysSo() {
        page()
        val newer = object : ManualReadingObserver {}
        val log = log()
        log.attach()
        val ours = ui.runOnUiThread { reading.observer }
        ui.runOnUiThread { reading.observer = newer }
        ui.runOnUiThread { reading.observer = ours }
        assertTrue("prerequisite: ours was displaced and reinstated", ui.runOnUiThread { reading.observer === ours })
        val caught = failed(log, "unseen")
        assertTrue("the case's own failure is thrown", caught === failure)
        assertTrue("a complete account states what it cannot exclude (${printedNow()})",
            printedNow().any { "complete as observed" in it && ManualDeltaLog.BETWEEN in it })
        assertTrue("our observer is retired", ui.runOnUiThread { reading.observer == null })
    }

    // 05
    @Test fun aPrinterThrowingTheCasesOwnFailureNeverReplacesIt() {
        page()
        val log = ManualDeltaLog(ui, { reading }) { throw failure }
        log.attach()
        val caught = failed(log, "repeated")
        assertTrue("the case's own failure is thrown although the account repeated it", caught === failure)
        assertTrue("the case's failure is never suppressed on itself (${failure.suppressed.size})",
            failure.suppressed.none { it === failure })
        assertTrue("our observer is retired", ui.runOnUiThread { reading.observer == null })
    }

    // 06 (root 188 C3): even the refusal's message can be unreadable.
    @Test fun anUnreadableProviderFailureIsPartialAndNeverEscapesTheDiagnostic() {
        page()
        val refusing = AtomicBoolean(false)
        val opaque = object : IllegalStateException() {
            override val message: String get() = throw AssertionError("188 C3 unreadable provider message")
        }
        val log = log { if (refusing.get()) throw opaque else reading }
        log.attach()
        assertTrue("prerequisite: the log installed its observer on the shown owner",
            ui.runOnUiThread { reading.observer != null })
        refusing.set(true)
        log.mark("while the provider's message refuses")
        val caught = failed(log, "unreadable-provider")
        assertTrue("the unreadable provider never replaces the case's own failure", caught === failure)
        assertTrue("the unreadable refusal remains partial and is named (${printedNow()})",
            printedNow().any { "partial (" in it && "mark refused" in it } &&
                printedNow().any { "unreadable message" in it })
        assertTrue("the installed observer retires despite an unreadable provider failure",
            ui.runOnUiThread { reading.observer == null })
    }

    private companion object {
        const val PAGE_DP = 300
        const val CONTENT_DP = 900
    }
}
