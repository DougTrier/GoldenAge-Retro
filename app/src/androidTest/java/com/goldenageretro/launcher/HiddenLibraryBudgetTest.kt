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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBoundedRead
import com.goldenageretro.persistence.LibraryBoundedSet
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryReadStamp
import com.goldenageretro.persistence.LibraryScopeAuthority
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The hidden-library fixture's own bounded decisions (baselines 191 C1, 191 C2, 192 and 193; INV-03/88/89/92/181).
 * 01 to 03 and 05 run deterministically on the fixture's own functions, with no store read or write; 04 and 06 run the
 * real fixture on the device's store: an out-of-range read is refused before any journal or write (04), and a stale
 * scope authority is refused by the store itself at the first hide, which recovery then resolves (06). Two shown reads
 * taken before any write are used only when both are complete, from the same source, at the same stamp and scope
 * authority, with the same out-of-view ids and shown games; otherwise they are refused by name and nothing is
 * written. A count that is
 * negative, overflows or does not fit an Int is refused, never wrapped, narrowed or taken as zero.
 */
@RunWith(AndroidJUnit4::class)
class HiddenLibraryBudgetTest {
    private val stamp = LibraryReadStamp(UUID(1, 1), 4, UUID(1, 2), 3, 7)
    private val authority = LibraryScopeAuthority(UUID(1, 3), UUID(1, 1), 4, 11, 5)

    private fun game(n: Int) = LibraryGamePreview(UUID(0, n.toLong()), "snes", "Game $n", LibraryTitleSource.UNKNOWN,
        false, false, false, 1, 1, 1, true)

    private fun shown(at: LibraryReadStamp = stamp, games: List<Int> = listOf(1, 2), out: Set<Int> = setOf(9),
        scope: LibraryScopeAuthority = authority) =
        LibraryBoundedRead.Shown(at, games.map(::game), out.map { UUID(0, it.toLong()) }.toSet(), scope)

    // 01
    @Test fun twoReadsArePlannedOnlyWhenTheyAgreeOnSourceStampMembershipAndGames() {
        assertEquals("prerequisite: two agreeing complete reads are accepted", null, samePlan(shown(), shown()))
        val refused = listOf(
            samePlan(shown(), shown(out = setOf(8))),
            samePlan(shown(), shown(at = stamp.copy(userStateEpoch = 8))),
            samePlan(shown(), shown(at = stamp.copy(browseId = UUID(1, 9)))),
            samePlan(shown(), shown(games = listOf(2, 1))),
            samePlan(LibraryBoundedRead.TooMany(stamp, LibraryBoundedSet.SHOWN, 500), shown()),
            samePlan(shown(), LibraryBoundedRead.InvalidArgument))
        assertTrue("two reads are planned only when they agree, each refusal named ($refused)",
            refused.all { it != null } && refused[0].orEmpty().contains(D_192_1) &&
                refused[2].orEmpty().startsWith("source mismatch") &&
                refused[4].orEmpty().contains("TooMany SHOWN 500"))
    }

    // 02
    @Test fun aCountThatIsNegativeOverflowsOrDoesNotFitIsRefusedNeverWrapped() {
        assertEquals("prerequisite: a fitting count is summed exactly", 2_500, checkedCount(2_000, 500))
        assertEquals("a count that is negative, overflows or does not fit an Int is refused, never wrapped or narrowed",
            listOf(null, null, null),
            listOf(checkedCount(-1, 1), checkedCount(Long.MAX_VALUE, 1), checkedCount(Int.MAX_VALUE.toLong(), 1)))
    }

    // 03
    @Test fun theFixturesReadBudgetIsFiniteAndEveryBoundedOutcomeIsNamed() {
        assertEquals("the read budget is 2000 out of view + 500 shown + one 48-card page", 2_548,
            checkedCount(EXCLUDED_LIMIT.toLong(), OwnedHiddenLibrary.MAX_GAMES.toLong(), PAGE_CARDS.toLong()))
        assertTrue("within the store's own maximum", EXCLUDED_LIMIT <= LibraryBoundedRead.MAX_IDS)
        assertEquals("each bounded outcome is named, never a count of zero",
            listOf("Shown 2", "TooMany EXCLUDED 2000", "Unavailable"),
            listOf(boundedName(shown()), boundedName(LibraryBoundedRead.TooMany(stamp, LibraryBoundedSet.EXCLUDED,
                EXCLUDED_LIMIT)), boundedName(LibraryBoundedRead.Unavailable)))
    }

    /** The device's store, under this case's own journal [name], with 1 to 500 shown games and no earlier journal. */
    private class Device(name: String) {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val journal = HiddenJournal.named(context, name)
        private val shelf = LibraryShelf.open(context)
        fun counts() = runBlocking { shelf.platforms().first to shelf.hidden() }
        val before: Pair<Long, Long>

        init {
            assertFalse("prerequisite: no earlier '$name' journal is waiting", journal.exists())
            before = counts()
            assertTrue("prerequisite: a library of 1 to ${OwnedHiddenLibrary.MAX_GAMES} shown games (${before.first})",
                before.first in 1L..OwnedHiddenLibrary.MAX_GAMES.toLong())
        }
    }

    // 04 (reads the device's store through the real fixture; a refusal never writes it)
    @Test fun anOutOfRangeReadIsRefusedByNameBeforeAnyWriteOrJournal() {
        val device = Device("bounded-192")
        val owned = OwnedHiddenLibrary(device.context, journal = device.journal,
            excludedLimit = LibraryBoundedRead.MAX_IDS + 1)
        try {
            val refused = runCatching { owned.hideAll() }.exceptionOrNull()
            assertTrue("an out-of-range read is refused by name, before any write ($refused)",
                refused is AssertionError && refused.message.orEmpty().contains("InvalidArgument"))
            assertFalse("no journal was opened", device.journal.exists())
            assertEquals("nothing in the store changed", device.before, device.counts())
        } finally {
            owned.restore()
        }
    }

    // 05 (193)
    @Test fun twoReadsUnderDifferentScopeAuthoritiesAreRefusedByName() {
        val refused = samePlan(shown(), shown(scope = authority.copy(membershipRevision = 6)))
        assertTrue("two reads under different scope authorities are refused by name ($refused)",
            refused.orEmpty().contains("scope authority changed"))
    }

    // 06 (193; the real fixture on the device's store: the store refuses a stale authority at the first hide)
    @Test fun aStaleScopeAuthorityIsRefusedByTheStoreAtTheFirstHideAndRecovered() {
        val device = Device("stale-193")
        val owned = OwnedHiddenLibrary(device.context, journal = device.journal)
        try {
            val refused = runCatching {
                owned.hideAll(scoped = { it.copy(membershipRevision = it.membershipRevision + 1) })
            }.exceptionOrNull()
            assertTrue("a stale scope authority is refused by the store at the first hide ($refused)",
                refused is AssertionError && refused.message.orEmpty().contains("ScopeChanged"))
            assertEquals("exactly the first hide was tried", 1, owned.journal.read().attempted.size)
        } finally {
            owned.restore()
        }
        assertFalse("the resolved journal is removed", device.journal.exists())
        assertEquals("nothing in the store changed", device.before, device.counts())
    }
}
