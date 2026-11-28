/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Step 1 of docs/plans/UNIFIED-LIBRARY-UI.md: every field mapped, and a provider-only game never drawn as a local file. */
class UnifiedLibraryCardsTest {
    private fun game(local: Boolean, unavailable: Boolean?, origin: UnifiedLibraryTitleOrigin, kinds: List<GameProviderKind>) =
        UnifiedLibraryGame(UUID.fromString("00000000-0000-0000-0000-00000000c0de"), "Asphalt 8", origin, "android",
            123L, local, unavailable, true, false, 7L, 9L, 11L, kinds)

    @Test fun everyFieldIsCarried() {
        val card = UnifiedLibraryCards.of(game(true, false, UnifiedLibraryTitleOrigin.LOCAL_SOURCE, listOf(GameProviderKind.LOCAL)))
        val p = card.preview
        assertEquals(UUID.fromString("00000000-0000-0000-0000-00000000c0de"), p.gameId)
        assertEquals("android", p.platformId)
        assertEquals("Asphalt 8", p.title)
        assertEquals(LibraryTitleSource.SOURCE_LABEL, p.titleSource)
        assertEquals(true, p.favorite)
        assertEquals(false, p.hidden)
        assertEquals(7L, p.favoriteRevision)
        assertEquals(9L, p.hiddenRevision)
        assertEquals(11L, p.identityLinkRevision)
        assertTrue(p.editable)
        assertTrue(p.hasCurrentLocalSource)
        assertEquals(card.providerKinds, p.providerKinds)
        assertFalse(p.unavailable)
        assertEquals(listOf(GameProviderKind.LOCAL), card.providerKinds)
        assertTrue(card.hasCurrentLocalSource)
    }

    @Test fun aProviderOnlyGameIsNeitherEditableNorAMissingFile() {
        val card = UnifiedLibraryCards.of(game(false, null, UnifiedLibraryTitleOrigin.PROVIDER_SOURCE, listOf(GameProviderKind.ANDROID)))
        assertFalse("no local file to edit from", card.preview.editable)
        assertFalse("no folder to be away", card.preview.unavailable)
        assertFalse(card.hasCurrentLocalSource)
        assertFalse(card.preview.hasCurrentLocalSource)
        assertEquals(card.providerKinds, card.preview.providerKinds)
        assertEquals(listOf(GameProviderKind.ANDROID), card.providerKinds)
    }

    @Test fun anUnknownTitleStaysUnknownAndAnAwayFolderIsSaid() {
        val card = UnifiedLibraryCards.of(game(true, true, UnifiedLibraryTitleOrigin.UNKNOWN, emptyList()))
        assertEquals(LibraryTitleSource.UNKNOWN, card.preview.titleSource)
        assertTrue(card.preview.unavailable)
    }

    @Test fun presentationMembershipDoesNotGuessFromTheTitleOrigin() {
        val provider = UnifiedLibraryCards.of(game(false, null, UnifiedLibraryTitleOrigin.LOCAL_SOURCE,
            listOf(GameProviderKind.STEAM, GameProviderKind.ANDROID)))
        assertFalse(provider.preview.hasCurrentLocalSource)
        assertEquals(listOf(GameProviderKind.STEAM, GameProviderKind.ANDROID), provider.preview.providerKinds)
        val local = UnifiedLibraryCards.of(game(true, false, UnifiedLibraryTitleOrigin.PROVIDER_SOURCE,
            listOf(GameProviderKind.LOCAL, GameProviderKind.MOONLIGHT)))
        assertTrue(local.preview.hasCurrentLocalSource)
        assertEquals(local.providerKinds, local.preview.providerKinds)
    }

}
