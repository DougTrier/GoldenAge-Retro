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
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-540: the unified publication passes over a provider-only game whose every target is a left-out Android app,
 * across source pages, and keeps every retained target. Games are born through the actual provider command writer;
 * the expected sets come from the fixture's own choices and raw SQL, never from the publisher under review.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedLibraryLeftOutTest {
    private val page = UnifiedLibrarySourceQueries.PAGE_SIZE
    private val emulator = "emu.listed"

    /**
     * Three source pages in UUID order: the first ends on a left-out game, the second is left out entirely and the
     * third ends on one. The index holds exactly the others, and the next page always continues after the page's own
     * last game, written or passed over.
     */
    @Test fun leftOutGamesArePassedOverAcrossPagesAndTheirTargetsKept() = withStore { f ->
        val store = f.store
        val ids = List(page * 2 + 5) { UUID.randomUUID() }.sortedBy { it.toString() }
        val leftOut = (setOf(page - 1, ids.lastIndex) + (page until page * 2)).map { ids[it] }.toSet()
        admit(store, ids.map { it to (if (it in leftOut) emulator else "games.sample") })

        val published = publish(store, UnifiedLibraryLeftOut.listed(setOf(emulator)) { emptySet() })
        assertEquals(ids.size.toLong() - leftOut.size, published.gameCount)
        assertEquals((ids - leftOut).map { it.toString() }.toSet(), entries(store, published.indexId))
        assertEquals("Every target is retained", ids.size,
            rows(store, "SELECT COUNT(*) FROM game_provider_target").single()[0]!!.toInt())
    }

    @Test fun anAppThePersonAddedAndNoneLeaveNothingOut() = withStore { f ->
        val store = f.store
        val ids = List(page + 2) { UUID.randomUUID() }
        admit(store, ids.map { it to emulator })
        val kept = publish(store, UnifiedLibraryLeftOut.listed(setOf(emulator)) { setOf(emulator to 0L) })
        assertEquals(ids.map { it.toString() }.toSet(), entries(store, kept.indexId))
        val none = publish(store, UnifiedLibraryLeftOut.NONE)
        assertEquals(ids.map { it.toString() }.toSet(), entries(store, none.indexId))
    }

    @Test fun aGameWithAnyOtherTargetStays() = withStore { f ->
        val store = f.store
        val game = UUID.randomUUID()
        admit(store, listOf(game to emulator), extra = "games.sample")
        val published = publish(store, UnifiedLibraryLeftOut.listed(setOf(emulator)) { emptySet() })
        assertEquals(setOf(game.toString()), entries(store, published.indexId))
    }

    private fun withStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking { withLibraryScanFixture(test) }

    private suspend fun publish(store: DurableStore, leftOut: UnifiedLibraryLeftOut): UnifiedLibraryPublication.Published {
        val published = UnifiedLibraryPublicationProgress.leavingOut(store, "en-US", leftOut).publish()
        assertTrue("$published", published is UnifiedLibraryPublication.Published)
        return published as UnifiedLibraryPublication.Published
    }

    private suspend fun entries(store: DurableStore, indexId: UUID): Set<String> =
        rows(store, "SELECT gameId FROM unified_library_entry WHERE indexId=?", indexId.toString())
            .map { it[0]!! }.toSet()

    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long): ProviderWrite.Durable {
        val meta = store.assetTransaction { it }
        return GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), at, action)) as ProviderWrite.Durable
    }

    /** One provider-born game per pair, its one target in that package; [extra] adds a second target in another. */
    private suspend fun admit(store: DurableStore, games: List<Pair<UUID, String>>, extra: String? = null) {
        val source = UUID.randomUUID()
        val configured = write(store, ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID,
            "Android profile"), 0), 1000)
        games.forEachIndexed { index, (game, packageName) ->
            val targets = listOfNotNull(packageName, extra).map { name ->
                val target = UUID.randomUUID()
                ProviderBirthTarget(target, "item-$target", "Game $index", AndroidGameLocator(name, "$name.Main", 0), 0)
            }
            write(store, ProviderAction.Admit(source, configured.revision, game, "group-$index", 0, 0, targets),
                1001L + index)
        }
    }

    private suspend fun rows(store: DurableStore, sql: String, vararg args: String): List<List<String?>> =
        store.assetTransaction {
            usePrepared(sql) { s ->
                args.forEachIndexed { index, value -> s.bindText(index + 1, value) }
                buildList {
                    while (s.step()) add((0 until s.getColumnCount()).map { if (s.isNull(it)) null else s.getText(it) })
                }
            }
        }
}
