/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LaunchSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Native scene identity and wall-data admission only; these model checks do not certify cover pixels. */
class ThemeCompanionSceneTest {
    @Before fun isolatedPackage() {
        check(InstrumentationRegistry.getInstrumentation().targetContext.packageName ==
            "com.goldenageretro.launcher.themeproof")
    }

    private fun host() = ThemeContextHost(CoroutineScope(Dispatchers.Unconfined), { true }) { }.also { it.activate() }
    private val authorize: (() -> Unit) -> Boolean = { edit -> edit(); true }

    @Test fun firstPresenceKeepsTheAdvertisedSceneIdentity() {
        val host = host()
        val before = host.snapshot()!!
        val epoch = host.companionPreview.epoch
        host.companionPreview.producer().publish(true)
        val after = host.snapshot()!!
        assertTrue(after.companionAvailable)
        assertEquals(before.source, after.source)
        assertEquals(before.turn + 1, after.turn)
        assertEquals("Presence must not retire an unchanged resting scene", epoch, host.companionPreview.epoch)
    }

    @Test fun realSceneSelectionAdvancesIdentityButRepeatedSelectionDoesNot() {
        val host = host()
        host.companionPreview.producer().publish(true)
        val before = host.snapshot()!!
        val epoch = host.companionPreview.epoch
        val next = host.request(ThemeCompanionCommand(before.source, before.turn, ThemeCompanionScene.WALL),
            authorize).get()!!
        assertEquals(ThemeCompanionScene.WALL, next.companion)
        assertEquals(epoch + 1, host.companionPreview.epoch)
        assertEquals(before.turn + 1, next.turn)
        assertEquals(next, host.request(ThemeCompanionCommand(next.source, next.turn, next.companion), authorize).get())
        assertEquals(epoch + 1, host.companionPreview.epoch)
    }

    @Test fun oldPresenceLeaseCannotRevokeOrReviveItsSuccessor() {
        val host = host()
        val old = host.companionPreview.producer()
        old.publish(true)
        val current = host.companionPreview.producer()
        current.publish(true)
        val available = host.snapshot()
        old.publish(false)
        old.close()
        assertEquals(available, host.snapshot())
        current.close()
        val absent = host.snapshot()
        old.publish(true)
        current.publish(true)
        assertEquals(absent, host.snapshot())
        assertFalse(host.snapshot()!!.companionAvailable)
    }

    @Test fun mainAndCompanionCommandsShareOneStaleRequestFence() {
        val host = host()
        host.companionPreview.producer().publish(true)
        val before = host.snapshot()!!
        val library = host.request(ThemeContextCommand(before.source, before.turn, ThemeContext.LIBRARY),
            authorize).get()!!
        assertNull(host.request(ThemeCompanionCommand(before.source, before.turn, ThemeCompanionScene.WALL),
            authorize).get())
        val wall = host.request(ThemeCompanionCommand(library.source, library.turn, ThemeCompanionScene.WALL),
            authorize).get()!!
        assertNull(host.request(ThemeContextCommand(library.source, library.turn, ThemeContext.CONTROLS),
            authorize).get())
        assertEquals(wall, host.snapshot())
    }

    @Test fun absentOrUnauthorizedCompanionCannotChangeTheNativeSelection() {
        val host = host()
        val before = host.snapshot()!!
        assertNull(host.request(ThemeCompanionCommand(before.source, before.turn, ThemeCompanionScene.WALL),
            authorize).get())
        assertEquals(before, host.snapshot())
        host.companionPreview.producer().publish(true)
        val available = host.snapshot()!!
        assertNull(host.request(ThemeCompanionCommand(available.source, available.turn, ThemeCompanionScene.WALL)) {
            false
        }.get())
        assertEquals(available, host.snapshot())
    }

    @Test fun reRegisteringTheSameHostCannotReuseWallConsentOrOldOwnership() {
        val registry = ThemeContextRegistry()
        val host = host()
        val oldLease = registry.register(host)
        val first = registry.registrations.value!!
        val producer = first.wallPrivacy.producer()
        producer.publish(true)
        val oldSource = host.snapshot()!!.source
        val currentLease = registry.register(host)
        val second = registry.registrations.value!!
        assertNotSame(first, second)
        assertNotSame(first.wallPrivacy, second.wallPrivacy)
        assertFalse(second.wallPrivacy.permits(second.wallPrivacy.revision))
        assertFalse(oldSource == host.snapshot()!!.source)
        oldLease.close()
        assertTrue(registry.owns(second))
        currentLease.close()
        assertNull(registry.current())
    }

    @Test fun wallRequiresEveryOrderedIdToHaveALocalLibrarySource() = runBlocking {
        val ready = LaunchSource.Ready("synthetic-tree", "synthetic-document", null, null)
        val read = mutableListOf<String>()
        assertTrue(wallThemeSourcesAllowed(listOf("one", "two")) { read += it; ready })
        assertEquals(listOf("one", "two"), read)
        val refused = listOf(LaunchSource.NotInLibrary, LaunchSource.FolderUnavailable,
            LaunchSource.FolderAway("tree", "document", null, null), LaunchSource.Incomplete, LaunchSource.Unavailable)
        for (source in refused) {
            assertFalse(wallThemeSourcesAllowed(listOf("safe", "private")) { if (it == "safe") ready else source })
        }
    }

    @Test fun loadingMalformedOrOversizedWallInputsAreDeniedBeforeAnySourceRead() = runBlocking {
        val invalid = listOf(null, listOf("same", "same"), listOf(" "), listOf("x".repeat(65)),
            (1..41).map { "g$it" })
        for (games in invalid) {
            assertFalse(wallThemeSourcesAllowed(games) { error("Invalid inputs must not read sources") })
        }
        assertTrue(wallThemeSourcesAllowed(emptyList()) { error("Completed empty wall needs no source") })
        assertTrue(wallThemeSourcesAllowed((1..40).map { "g$it" }) {
            LaunchSource.Ready("tree", "document", null, null)
        })
    }

    @Test fun sourceFailureDeniesWallAndCancellationIsNeverSwallowed() = runBlocking {
        assertFalse(wallThemeSourcesAllowed(listOf("one")) { throw IllegalStateException("synthetic") })
        var cancelled = false
        try { wallThemeSourcesAllowed(listOf("one")) { throw CancellationException("synthetic") } }
        catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
    }
}
