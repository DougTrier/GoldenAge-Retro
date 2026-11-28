/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import com.goldenageretro.persistence.providers.GameProviderLocator
import com.goldenageretro.persistence.providers.GameProviderTarget
import com.goldenageretro.persistence.providers.LocalGameLocator
import com.goldenageretro.persistence.providers.MoonlightApplication
import com.goldenageretro.persistence.providers.MoonlightGameLocator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class UnifiedLibrarySourceTitlesTest {

    private val titles = LibraryBrowseTitles("en-US")
    private val gameId = UUID.randomUUID()
    private val instanceId1 = UUID.randomUUID()
    private val instanceId2 = UUID.randomUUID()
    private val provider1 = GameProviderInstance(instanceId1, GameProviderKind.ANDROID, "P1")
    private val provider2 = GameProviderInstance(instanceId2, GameProviderKind.MOONLIGHT, "P2")

    @Test
    fun testLocalOriginWinsAndExactLocalPreservation() {
        val target1Id = UUID.randomUUID()
        val locator1 = AndroidGameLocator("com.test", "A", 0L)
        val target1 = GameProviderTarget(target1Id, gameId, provider1, "item1", locator1)
        val targetView1 = ProviderTargetView(target1, "Target Label", 1L, 1L)

        val local = UnifiedLibraryLocalSource(
            originBuildId = UUID.randomUUID(),
            sourceGenerationId = UUID.randomUUID(),
            sourceDocumentId = "doc1",
            platformId = "gba",
            classification = "game",
            unavailable = true,
            displayTitle = "Local Label (USA) [b1]"
        )

        val game = UnifiedLibrarySourceGame(
            gameId = gameId,
            identityLinkRevision = 5L,
            local = local,
            providerTargets = listOf(targetView1),
            firstSeenMillis = 1000L
        )

        val draft = UnifiedLibrarySourceTitles.draft(game, titles)
        assertEquals(UnifiedLibrarySourceOrigin.LOCAL, draft.origin)
        assertEquals(local, draft.local)
        assertEquals("Local Label (USA) [b1]", draft.displayTitle)
        assertEquals("gba", draft.platformId)
        assertEquals("game", draft.classification)
        assertEquals(true, draft.unavailable)
        assertEquals(listOf("android-game"), draft.providerKinds)
        assertEquals(1000L, draft.firstSeenMillis)

        // Exact normalized/alpha checks preserving qualifiers
        assertEquals("local label (usa) [b1]", draft.normalizedTitle)
    }

    @Test
    fun testProviderOriginLowestUUID() {
        val targetFId = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
        val target0Id = UUID.fromString("00000000-0000-0000-0000-000000000000")

        val locator1 = AndroidGameLocator("com.test", "A", 0L)
        val locator2 = MoonlightGameLocator(UUID.randomUUID(), MoonlightApplication.VerifiedId(1))

        val target1 = GameProviderTarget(targetFId, gameId, provider1, "item1", locator1)
        val target2 = GameProviderTarget(target0Id, gameId, provider2, "item2", locator2)

        val view1 = ProviderTargetView(target1, "Label F", 1L, 1L)
        val view2 = ProviderTargetView(target2, "Label 0", 1L, 1L)

        val game = UnifiedLibrarySourceGame(
            gameId = gameId,
            identityLinkRevision = 1L,
            local = null,
            providerTargets = listOf(view1, view2),
            firstSeenMillis = null
        )

        val draft = UnifiedLibrarySourceTitles.draft(game, titles)
        assertEquals(UnifiedLibrarySourceOrigin.PROVIDER, draft.origin)
        assertEquals("Label 0", draft.displayTitle)
        assertNull(draft.platformId)
        assertEquals("provider-library", draft.classification)
        assertNull(draft.unavailable)
        assertNull(draft.firstSeenMillis)
    }

    @Test
    fun testDistinctEqualLabelDistinctUUID() {
        val game1Id = UUID.randomUUID()
        val game2Id = UUID.randomUUID()

        val t1 = GameProviderTarget(UUID.randomUUID(), game1Id, provider1, "item1", AndroidGameLocator("c1", "A", 0L))
        val t2 = GameProviderTarget(UUID.randomUUID(), game2Id, provider1, "item2", AndroidGameLocator("c2", "A", 0L))

        val view1 = ProviderTargetView(t1, "Same Label", 1L, 1L)
        val view2 = ProviderTargetView(t2, "Same Label", 1L, 1L)

        val game1 = UnifiedLibrarySourceGame(game1Id, 1L, null, listOf(view1), 0L)
        val game2 = UnifiedLibrarySourceGame(game2Id, 1L, null, listOf(view2), 0L)

        val draft1 = UnifiedLibrarySourceTitles.draft(game1, titles)
        val draft2 = UnifiedLibrarySourceTitles.draft(game2, titles)

        assertEquals("Same Label", draft1.displayTitle)
        assertEquals("Same Label", draft2.displayTitle)
        assertEquals(game1Id, draft1.gameId)
        assertEquals(game2Id, draft2.gameId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testDuplicateTarget() {
        val targetId = UUID.randomUUID()
        val locator = AndroidGameLocator("com.t", "A", 0L)
        val target = GameProviderTarget(targetId, gameId, provider1, "item", locator)
        val view = ProviderTargetView(target, "Label", 1L, 1L)

        val game = UnifiedLibrarySourceGame(gameId, 1L, null, listOf(view, view), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testDuplicateInstanceItem() {
        val t1 = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item", AndroidGameLocator("c1", "A", 0L))
        val t2 = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item", AndroidGameLocator("c2", "A", 0L))
        val game = UnifiedLibrarySourceGame(gameId, 1L, null, listOf(
            ProviderTargetView(t1, "L1", 1L, 1L),
            ProviderTargetView(t2, "L2", 1L, 1L)
        ), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testWrongGameOwnership() {
        val wrongGameId = UUID.randomUUID()
        val target = GameProviderTarget(UUID.randomUUID(), wrongGameId, provider1, "item", AndroidGameLocator("c", "A", 0L))
        val view = ProviderTargetView(target, "Label", 1L, 1L)
        val game = UnifiedLibrarySourceGame(gameId, 1L, null, listOf(view), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test
    fun test128Allowed() {
        val target0Id = UUID.fromString("00000000-0000-0000-0000-000000000000")
        val targets = (1..128).map {
            val targetId = if (it == 1) target0Id else UUID.randomUUID()
            val t = GameProviderTarget(targetId, gameId, provider1, "item$it", AndroidGameLocator("c", "A$it", 0L))
            ProviderTargetView(t, "L$it", 1L, 1L)
        }
        val game = UnifiedLibrarySourceGame(gameId, 5L, null, targets, 0L)
        val draft = UnifiedLibrarySourceTitles.draft(game, titles)

        assertEquals(listOf("android-game"), draft.providerKinds)
        assertEquals(gameId, draft.gameId)
        assertEquals(5L, draft.identityLinkRevision)
        assertEquals("L1", draft.displayTitle)
    }

    @Test(expected = IllegalArgumentException::class)
    fun test129Refused() {
        val targets = (1..129).map {
            val t = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item$it", AndroidGameLocator("c", "A$it", 0L))
            ProviderTargetView(t, "L$it", 1L, 1L)
        }
        UnifiedLibrarySourceGame(gameId, 1L, null, targets, 0L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testNonpositiveLinksRevisions_IdentityLink() {
        val t = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item", AndroidGameLocator("c", "A", 0L))
        val view = ProviderTargetView(t, "L", 1L, 1L)
        val game = UnifiedLibrarySourceGame(gameId, 0L, null, listOf(view), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testNonpositiveLinksRevisions_ConfigRevision() {
        val t = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item", AndroidGameLocator("c", "A", 0L))
        val view = ProviderTargetView(t, "L", 0L, 1L)
        val game = UnifiedLibrarySourceGame(gameId, 1L, null, listOf(view), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testNonpositiveLinksRevisions_ObsRevision() {
        val t = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item", AndroidGameLocator("c", "A", 0L))
        val view = ProviderTargetView(t, "L", 1L, 0L)
        val game = UnifiedLibrarySourceGame(gameId, 1L, null, listOf(view), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testMalformedText_Controls_InstanceLabel() {
        val badProvider = GameProviderInstance(UUID.randomUUID(), GameProviderKind.ANDROID, "P\u00001")
        val t = GameProviderTarget(UUID.randomUUID(), gameId, badProvider, "item", AndroidGameLocator("c", "A", 0L))
        val view = ProviderTargetView(t, "L", 1L, 1L)
        val game = UnifiedLibrarySourceGame(gameId, 1L, null, listOf(view), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testMalformedText_Controls_ObservedLabel() {
        val local = UnifiedLibraryLocalSource(UUID.randomUUID(), UUID.randomUUID(), "doc", "gba", "game", true, "Local")
        val t = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item", AndroidGameLocator("c", "A", 0L))
        val view = ProviderTargetView(t, "L\u0001abel", 1L, 1L)
        val game = UnifiedLibrarySourceGame(gameId, 1L, local, listOf(view), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testMalformedSurrogateObservedLabel() {
        val local = UnifiedLibraryLocalSource(UUID.randomUUID(), UUID.randomUUID(), "doc", "gba", "game", true, "L")
        val t = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item", AndroidGameLocator("c", "A", 0L))
        val view = ProviderTargetView(t, "Surrogate\uD800", 1L, 1L)
        val game = UnifiedLibrarySourceGame(gameId, 1L, local, listOf(view), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testMalformedItemId() {
        val t = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item\u0000", AndroidGameLocator("c", "A", 0L))
        val view = ProviderTargetView(t, "L", 1L, 1L)
        val game = UnifiedLibrarySourceGame(gameId, 1L, null, listOf(view), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testMalformedRegisteredLocator() {
        val t = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item", AndroidGameLocator("bad\uD800pkg", "A", 0L))
        val view = ProviderTargetView(t, "L", 1L, 1L)
        val game = UnifiedLibrarySourceGame(gameId, 1L, null, listOf(view), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testUnknownLocator() {
        val unknownLocator = object : GameProviderLocator {
            override val kind = GameProviderKind.ANDROID
        }
        val t = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item", unknownLocator)
        val view = ProviderTargetView(t, "L", 1L, 1L)
        val game = UnifiedLibrarySourceGame(gameId, 1L, null, listOf(view), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test
    fun testDefensiveCopies() {
        val t = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item", AndroidGameLocator("c", "A", 0L))
        val view = ProviderTargetView(t, "L", 1L, 1L)
        val inputTargets = ArrayList<ProviderTargetView>()
        inputTargets.add(view)

        val game = UnifiedLibrarySourceGame(gameId, 1L, null, inputTargets, 0L)
        inputTargets.clear()

        val draft = UnifiedLibrarySourceTitles.draft(game, titles)

        try {
            (draft.providerKinds as MutableList<String>).clear()
            fail("Expected providerKinds to be immutable")
        } catch (e: UnsupportedOperationException) {}

        val key = draft.sortKey
        requireNotNull(key)
        val originalByte = key[0]
        val expectedByte = (originalByte.toInt() xor 255).toByte()

        key[0] = expectedByte
        val key2 = draft.sortKey
        requireNotNull(key2)

        assertEquals(originalByte, key2[0])
        assertNotSame(key, key2)
        assertNotSame(draft.sortKey, draft.sortKey)
    }

    @Test
    fun testShuffleOrder() {
        val targetFId = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
        val target0Id = UUID.fromString("00000000-0000-0000-0000-000000000000")
        val target8Id = UUID.fromString("88888888-8888-8888-8888-888888888888")

        val tF = GameProviderTarget(targetFId, gameId, provider1, "itemF", AndroidGameLocator("c", "A", 0L))
        val t0 = GameProviderTarget(target0Id, gameId, provider1, "item0", AndroidGameLocator("c", "A", 0L))
        val t8 = GameProviderTarget(target8Id, gameId, provider1, "item8", AndroidGameLocator("c", "A", 0L))

        val viewF = ProviderTargetView(tF, "Label F", 1L, 1L)
        val view0 = ProviderTargetView(t0, "Label 0", 1L, 1L)
        val view8 = ProviderTargetView(t8, "Label 8", 1L, 1L)

        val list1 = listOf(viewF, view0, view8)
        val list2 = listOf(view8, viewF, view0)

        val game1 = UnifiedLibrarySourceGame(gameId, 1L, null, list1, 0L)
        val game2 = UnifiedLibrarySourceGame(gameId, 1L, null, list2, 0L)

        val draft1 = UnifiedLibrarySourceTitles.draft(game1, titles)
        val draft2 = UnifiedLibrarySourceTitles.draft(game2, titles)

        assertEquals("Label 0", draft1.displayTitle)
        assertEquals("Label 0", draft2.displayTitle)
        assertEquals("L", draft1.alphaGroup)
        assertEquals(0L, draft1.unknownOrder)
    }

    @Test
    fun testBirthAndNullAvailability() {
        val local = UnifiedLibraryLocalSource(UUID.randomUUID(), UUID.randomUUID(), "doc", "gba", "game", true, "Local")
        val gameLocal = UnifiedLibrarySourceGame(gameId, 1L, local, emptyList(), null)
        val draftLocal = UnifiedLibrarySourceTitles.draft(gameLocal, titles)
        assertNull(draftLocal.firstSeenMillis)
        assertEquals(true, draftLocal.unavailable)

        val t = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item", AndroidGameLocator("c", "A", 0L))
        val view = ProviderTargetView(t, "L", 1L, 1L)
        val gameProvider = UnifiedLibrarySourceGame(gameId, 1L, null, listOf(view), 12345L)
        val draftProvider = UnifiedLibrarySourceTitles.draft(gameProvider, titles)
        assertEquals(12345L, draftProvider.firstSeenMillis)
        assertNull(draftProvider.unavailable)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testMissingSourceRejected() {
        val game = UnifiedLibrarySourceGame(gameId, 1L, null, emptyList(), 0L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testNegativeBirthRejected() {
        val local = UnifiedLibraryLocalSource(UUID.randomUUID(), UUID.randomUUID(), "doc", "gba", "game", true, "L")
        val game = UnifiedLibrarySourceGame(gameId, 1L, local, emptyList(), -10L)
        UnifiedLibrarySourceTitles.draft(game, titles)
    }

    @Test
    fun testExactProviderKindsDeduplication() {
        val t1 = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item1", AndroidGameLocator("c", "A1", 0L))
        val t2 = GameProviderTarget(UUID.randomUUID(), gameId, provider1, "item2", AndroidGameLocator("c", "A2", 0L))
        val t3 = GameProviderTarget(UUID.randomUUID(), gameId, provider2, "item3", MoonlightGameLocator(UUID.randomUUID(), MoonlightApplication.VerifiedId(1)))
        val t4 = GameProviderTarget(UUID.randomUUID(), gameId, provider2, "item4", MoonlightGameLocator(UUID.randomUUID(), MoonlightApplication.VerifiedId(2)))

        val game = UnifiedLibrarySourceGame(gameId, 1L, null, listOf(
            ProviderTargetView(t1, "L", 1L, 1L),
            ProviderTargetView(t2, "L", 1L, 1L),
            ProviderTargetView(t3, "L", 1L, 1L),
            ProviderTargetView(t4, "L", 1L, 1L)
        ), 0L)
        val draft = UnifiedLibrarySourceTitles.draft(game, titles)

        assertEquals(listOf("android-game", "moonlight"), draft.providerKinds)
    }
}
