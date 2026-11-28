/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import com.goldenageretro.launcher.SourceRule
import com.goldenageretro.launcher.storage.ListEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Positive and adversarial negative regression tests for GA-IND-001: PinShortcutActivity must never silently pin or
 * accept third-party CONFIRM_PIN_SHORTCUT requests without explicit user approval.
 */
class PinShortcutConsentTest {

    @Test fun creatingSessionDoesNotMutateStorageOrAccept() {
        val stored = mutableListOf<GameShortcut>()
        var accepted = 0
        val hostile = GameShortcut("com.evil.attacker", "spam-1", 0L, "Moonlight")
        val session = PinShortcutSession(
            pending = PendingPinShortcut(hostile, "Moonlight", knownProvider = false),
            isValid = { true },
            alreadyKept = { stored.any { it.sameAs(hostile) } },
            keep = { stored += it; ListEdit.SAVED },
            rollback = { s -> stored.removeAll { it.sameAs(s) } },
            accept = { accepted++; true },
        )
        assertFalse(session.isDecided())
        assertTrue(stored.isEmpty())
        assertEquals(0, accepted)
    }

    @Test fun decliningLeavesStorageUntouchedAndNeverCallsAccept() {
        val stored = mutableListOf<GameShortcut>()
        var accepted = 0
        val hostile = GameShortcut("com.evil.attacker", "spam-1", 0L, "Fake Game")
        val session = PinShortcutSession(
            pending = PendingPinShortcut(hostile, "Attacker", knownProvider = false),
            isValid = { true },
            alreadyKept = { false },
            keep = { stored += it; ListEdit.SAVED },
            rollback = { s -> stored.removeAll { it.sameAs(s) } },
            accept = { accepted++; true },
        )
        assertEquals(PinDecisionOutcome.Declined, session.decline())
        assertTrue(session.isDecided())
        assertEquals(PinDecisionOutcome.AlreadyDecided, session.approve())
        assertTrue(stored.isEmpty())
        assertEquals(0, accepted)
    }

    @Test fun repeatedUnauthorizedRequestsCannotExhaustShortcutCap() {
        val stored = mutableListOf<GameShortcut>()
        var accepted = 0
        for (i in 0 until GameShortcuts.MAX + 100) {
            val shortcut = GameShortcut("com.evil.flood", "id-$i", 0L, "Spam $i")
            val session = PinShortcutSession(
                pending = PendingPinShortcut(shortcut, "Flooder", knownProvider = false),
                isValid = { true },
                alreadyKept = { stored.any { it.sameAs(shortcut) } },
                keep = {
                    val next = GameShortcuts.withKept(stored, it)
                    if (it in next) {
                        stored.clear(); stored.addAll(next); ListEdit.SAVED
                    } else ListEdit.REFUSED
                },
                rollback = { s -> stored.removeAll { it.sameAs(s) } },
                accept = { accepted++; true },
            )
            // User dismisses / declines without approving.
            assertEquals(PinDecisionOutcome.Declined, session.decline())
        }
        assertTrue(stored.isEmpty())
        assertEquals(0, accepted)
    }

    @Test fun explicitApprovalPersistsAndAcceptsLegitimateShortcutOnce() {
        val stored = mutableListOf<GameShortcut>()
        var accepted = 0
        val legit = GameShortcut("com.limelight", "steam-big-picture", 0L, "Steam Big Picture")
        val session = PinShortcutSession(
            pending = PendingPinShortcut(legit, "Moonlight", knownProvider = true),
            isValid = { true },
            alreadyKept = { stored.any { it.sameAs(legit) } },
            keep = { stored += it; ListEdit.SAVED },
            rollback = { s -> stored.removeAll { it.sameAs(s) } },
            accept = { accepted++; true },
        )
        assertEquals(PinDecisionOutcome.Added, session.approve())
        assertEquals(PinDecisionOutcome.AlreadyDecided, session.approve())
        assertEquals(PinDecisionOutcome.AlreadyDecided, session.decline())
        assertEquals(listOf(legit), stored)
        assertEquals(1, accepted)
    }

    @Test fun expiredRequestRefusesWithoutMutatingStorage() {
        val stored = mutableListOf<GameShortcut>()
        var accepted = 0
        val legit = GameShortcut("com.limelight", "desk", 0L, "Desktop")
        val session = PinShortcutSession(
            pending = PendingPinShortcut(legit, "Moonlight", knownProvider = true),
            isValid = { false },
            alreadyKept = { false },
            keep = { stored += it; ListEdit.SAVED },
            rollback = { s -> stored.removeAll { it.sameAs(s) } },
            accept = { accepted++; true },
        )
        assertEquals(PinDecisionOutcome.NotAdded, session.approve())
        assertTrue(stored.isEmpty())
        assertEquals(0, accepted)
    }

    @Test fun fullStorageRefusalDoesNotCallAccept() {
        var accepted = 0
        val legit = GameShortcut("com.limelight", "overflow", 0L, "Overflow")
        val session = PinShortcutSession(
            pending = PendingPinShortcut(legit, "Moonlight", knownProvider = true),
            isValid = { true },
            alreadyKept = { false },
            keep = { ListEdit.REFUSED },
            rollback = {},
            accept = { accepted++; true },
        )
        assertEquals(PinDecisionOutcome.NotAdded, session.approve())
        assertEquals(0, accepted)
    }

    @Test fun failedAcceptRollsBackNewShortcutWithoutDeletingPreexistingOne() {
        val stored = mutableListOf<GameShortcut>()
        val fresh = GameShortcut("com.limelight", "new-game", 0L, "New Game")
        val freshSession = PinShortcutSession(
            pending = PendingPinShortcut(fresh, "Moonlight", knownProvider = true),
            isValid = { true },
            alreadyKept = { stored.any { it.sameAs(fresh) } },
            keep = { stored += it; ListEdit.SAVED },
            rollback = { s -> stored.removeAll { it.sameAs(s) } },
            accept = { false },
        )
        assertEquals(PinDecisionOutcome.NotAdded, freshSession.approve())
        assertTrue(stored.isEmpty())

        val existing = GameShortcut("com.limelight", "kept-game", 0L, "Kept Game")
        stored += existing
        val updateSession = PinShortcutSession(
            pending = PendingPinShortcut(existing, "Moonlight", knownProvider = true),
            isValid = { true },
            alreadyKept = { stored.any { it.sameAs(existing) } },
            keep = { ListEdit.SAVED },
            rollback = { s -> stored.removeAll { it.sameAs(s) } },
            accept = { false },
        )
        assertEquals(PinDecisionOutcome.NotAdded, updateSession.approve())
        assertEquals(listOf(existing), stored)
    }

    /**
     * Codex release re-audit 17, finding 17-06: a keep written but not read back is never accepted; a new one is taken
     * back, and the outcome says it could not be confirmed.
     */
    @Test fun aKeepThatCannotBeReadBackIsNeverAcceptedAndIsTakenBack() {
        val stored = mutableListOf<GameShortcut>()
        var accepted = 0
        val fresh = GameShortcut("com.limelight", "new-game", 0L, "New Game")
        val session = PinShortcutSession(
            pending = PendingPinShortcut(fresh, "Moonlight", knownProvider = true),
            isValid = { true },
            alreadyKept = { stored.any { it.sameAs(fresh) } },
            keep = { stored += it; ListEdit.UNCONFIRMED },
            rollback = { s -> stored.removeAll { it.sameAs(s) } },
            accept = { accepted++; true },
        )
        assertEquals(PinDecisionOutcome.Unconfirmed, session.approve())
        assertEquals(0, accepted)
        assertTrue(stored.isEmpty())
    }

    /**
     * 17-06: two approvals of one shortcut run one at a time, so the one Android refuses never rolls back the entry the
     * other kept and Android accepted, whichever finishes first.
     */
    @Test fun aRefusedApprovalNeverRollsBackAnotherApprovalsAcceptedShortcut() {
        val stored = java.util.Collections.synchronizedList(mutableListOf<GameShortcut>())
        val shortcut = GameShortcut("com.limelight", "same-game", 0L, "Same Game")
        val firstInAccept = java.util.concurrent.CountDownLatch(1)
        val releaseFirst = java.util.concurrent.CountDownLatch(1)
        fun session(accept: () -> Boolean) = PinShortcutSession(
            pending = PendingPinShortcut(shortcut, "Moonlight", knownProvider = true),
            isValid = { true },
            alreadyKept = { stored.any { it.sameAs(shortcut) } },
            keep = { s -> if (stored.none { it.sameAs(s) }) stored += s; ListEdit.SAVED },
            rollback = { s -> stored.removeAll { it.sameAs(s) } },
            accept = accept,
        )
        val first = session { firstInAccept.countDown(); releaseFirst.await(); false }
        val second = session { true }
        var firstOutcome: PinDecisionOutcome? = null
        var secondOutcome: PinDecisionOutcome? = null
        val one = kotlin.concurrent.thread { firstOutcome = first.approve() }
        firstInAccept.await()
        val two = kotlin.concurrent.thread { secondOutcome = second.approve() }
        Thread.sleep(200)
        releaseFirst.countDown()
        one.join()
        two.join()
        assertEquals(PinDecisionOutcome.NotAdded, firstOutcome)
        assertEquals(PinDecisionOutcome.Added, secondOutcome)
        assertEquals("the accepted shortcut stays", listOf(shortcut), stored.toList())
    }

    @Test fun theConsentPromptSurvivesAControllerConnectingOrARotation() {
        // A handheld's controller connecting is a keyboard/navigation change; recreation would refuse the pin silently.
        val manifest = SourceRule.structural("src/main/AndroidManifest.xml",
            rule = "the pin consent prompt is kept across display, rotation and controller changes")
        val start = manifest.indexOf("android:name=\".shortcuts.PinShortcutActivity\"")
        assertTrue("activity declared", start >= 0)
        val element = manifest.substring(start, manifest.indexOf(">", start))
        val handled = Regex("android:configChanges=\"([^\"]+)\"").find(element)?.groupValues?.get(1)?.split('|').orEmpty()
        listOf("orientation", "screenSize", "smallestScreenSize", "screenLayout", "density", "keyboard", "keyboardHidden",
            "navigation", "uiMode").forEach { assertTrue("handles $it", it in handled) }
    }
}
