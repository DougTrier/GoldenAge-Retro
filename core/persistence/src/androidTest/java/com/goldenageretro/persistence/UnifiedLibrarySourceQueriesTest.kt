/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import androidx.room.PooledConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.GameProviderInstance
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real disposable-store source pages (baseline 298): provider-only stores without a ROM head, one canonical UUID per
 * game whatever its sources, equal labels kept apart, original birth retained, bounded48+1 pages with exact
 * continuation fences, retained targets despite discovery omission, the128-target bound, and propagated corruption
 * and cancellation. Synthetic sources only; no installed app, ROM, availability or launch claim. Expectations come
 * from the commands written and independent SQL, not from the reader under review. AUTHORED_NOT_EXECUTED.
 */
@RunWith(AndroidJUnit4::class)
class UnifiedLibrarySourceQueriesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val titles = LibraryBrowseTitles("en-US")

    @After fun clearProbe() { TransactionProbe.onStep = { _, _ -> }; TransactionProbe.onFailure = {} }

    @Test fun freshProviderOnlyStoreWithoutRomHeadReadsAGenuineEmptyPageThenItsBornGame() = withStore { fixture ->
        val store = fixture.store
        val before = meta(store)
        val empty = page(store) as UnifiedLibrarySourceRead.Page
        assertTrue(empty.games.isEmpty()); assertNull(empty.next)
        assertEquals(ProviderReadStamp(UUID.fromString(before.generation), before.epoch, before.revision),
            empty.stamp.provider)
        assertNull(empty.stamp.browseId); assertNull(empty.stamp.browseHeadRevision)
        assertEquals("en-US", empty.stamp.localeTag); assertEquals(titles.sortVersion, empty.stamp.sortVersion)
        assertEquals(titles.normalizerVersion, empty.stamp.normalizerVersion)

        val source = UUID.randomUUID(); val configured = configure(store, source)
        val game = UUID.randomUUID(); val target = birthTarget("Puzzle Quest")
        val born = write(store, admit(source, configured.revision, game, "group", 0, 0, listOf(target)),
            at = 1_700_000_000_000)
        val state = everything(store); val current = meta(store)
        val read = page(store) as UnifiedLibrarySourceRead.Page
        assertEquals(current, meta(store)); assertEquals(state, everything(store))
        assertNull(read.next); assertEquals(1, read.games.size)
        val only = read.games.single()
        assertEquals(game, only.gameId); assertEquals(born.revision, only.identityLinkRevision)
        assertNull("A provider game fabricates no ROM evidence", only.local)
        assertEquals(1_700_000_000_000, only.firstSeenMillis)
        assertEquals(listOf(target.targetId), only.providerTargets.map { it.target.targetId })
        val view = only.providerTargets.single()
        assertEquals(game, view.target.gameId); assertEquals(source, view.target.instance.instanceId)
        assertEquals(target.itemId, view.target.itemId); assertEquals(target.locator, view.target.locator)
        assertEquals("Puzzle Quest", view.observedLabel)
        assertEquals(configured.revision, view.configurationRevision); assertEquals(born.revision, view.observationRevision)
        assertEquals(ProviderReadStamp(UUID.fromString(current.generation), current.epoch, current.revision),
            read.stamp.provider)
        assertEquals(listOf(listOf("0")), rows(store, "SELECT COUNT(*) FROM library_browse_head"))
    }

    @Test fun historicalLocalIdentityWithTargetsCountsOnceWithUnknownBirthAndNoBinding() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val local = localIdentity(store)
        val observations = listOf(observation(local, "games.local.Main"), observation(local, "games.local.Editor"))
        write(store, ProviderAction.Observe(source, configured.revision, observations))
        val read = page(store) as UnifiedLibrarySourceRead.Page
        assertEquals(listOf(local), read.games.map { it.gameId })
        val game = read.games.single()
        assertEquals(1L, game.identityLinkRevision); assertNull(game.local)
        assertNull("Legacy local birth stays unknown, never a scan or clock date", game.firstSeenMillis)
        assertEquals(observations.map { it.targetId.toString() }.sorted(),
            game.providerTargets.map { it.target.targetId.toString() })
        assertTrue(rows(store, "SELECT gameId FROM game_provider_library_binding WHERE gameId=?", local.toString()).isEmpty())
        assertTrue(rows(store, "SELECT gameId FROM game_library_birth WHERE gameId=?", local.toString()).isEmpty())
    }

    @Test fun equalLabelsAreDistinctGamesAndOriginalBirthSurvivesReaffirmation() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val first = UUID.randomUUID(); val second = UUID.randomUUID()
        val firstTarget = birthTarget("Same Title"); val secondTarget = birthTarget("Same Title", "games.sample.Other")
        val born = write(store, admit(source, configured.revision, first, "group-a", 0, 0, listOf(firstTarget)), at = 1000)
        write(store, admit(source, configured.revision, second, "group-b", 0, 0, listOf(secondTarget)), at = 2000)
        write(store, admit(source, configured.revision, first, "group-a", born.revision, born.revision,
            listOf(firstTarget.copy(observedLabel = "Renamed later", expectedObservationRevision = born.revision))), at = 9000)
        val read = page(store) as UnifiedLibrarySourceRead.Page
        assertEquals(listOf(first, second).sortedBy { it.toString() }, read.games.map { it.gameId })
        val byId = read.games.associateBy { it.gameId }
        assertEquals(1000L, byId.getValue(first).firstSeenMillis)
        assertEquals(2000L, byId.getValue(second).firstSeenMillis)
        assertEquals(listOf(firstTarget.targetId), byId.getValue(first).providerTargets.map { it.target.targetId })
        assertEquals(listOf(secondTarget.targetId), byId.getValue(second).providerTargets.map { it.target.targetId })
        assertEquals("Renamed later", byId.getValue(first).providerTargets.single().observedLabel)
        assertEquals(listOf(listOf(first.toString(), "1000", born.revision.toString())),
            rows(store, "SELECT gameId,firstSeenMillis,birthRevision FROM game_library_birth WHERE gameId=?", first.toString()))
    }

    @Test fun fiftySourceGamesPageAfterTheLastReturnedGameInUuidTextOrder() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val provider = (1..49).map { index ->
            UUID.randomUUID().also { game ->
                write(store, admit(source, configured.revision, game, "group-$index", 0, 0, listOf(birthTarget("Game $index"))))
            }
        }
        val local = localIdentity(store)
        write(store, ProviderAction.Observe(source, configured.revision, listOf(observation(local, "games.local.Main"))))
        val expected = (provider + local).map { it.toString() }.sorted()
        val first = page(store) as UnifiedLibrarySourceRead.Page
        assertEquals(48, first.games.size)
        val cursor = requireNotNull(first.next)
        assertEquals(first.stamp, cursor.stamp)
        assertEquals(expected[47], cursor.afterGameId.toString())
        val second = page(store, cursor) as UnifiedLibrarySourceRead.Page
        assertEquals(first.stamp, second.stamp)
        assertEquals(2, second.games.size); assertNull(second.next)
        assertEquals(expected, (first.games + second.games).map { it.gameId.toString() })

        // Exactly48 games: no lookahead means no continuation.
        val exact = page(store, UnifiedLibrarySourceCursor(first.stamp, UUID.fromString(expected[1])))
            as UnifiedLibrarySourceRead.Page
        assertEquals(expected.drop(2), exact.games.map { it.gameId.toString() }); assertNull(exact.next)
    }

    @Test fun anyStampChangeRejectsTheOldCursorBeforeReadingRows() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val game = UUID.randomUUID()
        write(store, admit(source, configured.revision, game, "group", 0, 0, listOf(birthTarget("Kept"))))
        val read = page(store) as UnifiedLibrarySourceRead.Page
        val cursor = UnifiedLibrarySourceCursor(read.stamp, game)
        assertTrue(page(store, cursor) is UnifiedLibrarySourceRead.Page)
        for (stale in listOf(read.stamp.copy(localeTag = "fr-FR"), read.stamp.copy(sortVersion = "other"),
            read.stamp.copy(normalizerVersion = 2), read.stamp.copy(browseClock = read.stamp.browseClock + 1),
            read.stamp.copy(membershipRevision = read.stamp.membershipRevision + 1),
            read.stamp.copy(browseId = UUID.randomUUID(), browseHeadRevision = 1),
            read.stamp.copy(provider = read.stamp.provider.copy(epoch = read.stamp.provider.epoch + 1)))) {
            assertEquals(UnifiedLibrarySourceRead.Changed, page(store, UnifiedLibrarySourceCursor(stale, game)))
        }
        // Even an unrelated source configuration conservatively changes the source stamp.
        configure(store, UUID.randomUUID())
        assertEquals(UnifiedLibrarySourceRead.Changed, page(store, cursor))
        val fresh = page(store) as UnifiedLibrarySourceRead.Page
        assertTrue(fresh.stamp.provider.storeRevision > read.stamp.provider.storeRevision)
        assertEquals(listOf(game), fresh.games.map { it.gameId })
    }

    @Test fun discoveryOmissionAndSourceRelabelKeepEveryRetainedTarget() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val game = UUID.randomUUID()
        val kept = birthTarget("Main"); val omitted = birthTarget("Editor", "games.sample.Editor")
        val born = write(store, admit(source, configured.revision, game, "group", 0, 0, listOf(kept, omitted)), at = 1000)
        // A later discovery that no longer sees one activity, then the source renamed as if its profile went away.
        write(store, admit(source, configured.revision, game, "group", born.revision, born.revision,
            listOf(kept.copy(expectedObservationRevision = born.revision))), at = 5000)
        write(store, ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID, "Away profile"),
            configured.revision))
        val read = page(store) as UnifiedLibrarySourceRead.Page
        val only = read.games.single()
        assertEquals(game, only.gameId); assertEquals(1000L, only.firstSeenMillis)
        assertEquals(listOf(kept.targetId, omitted.targetId).map { it.toString() }.sorted(),
            only.providerTargets.map { it.target.targetId.toString() })
        assertTrue(only.providerTargets.all { it.target.instance.label == "Away profile" })
    }

    @Test fun retiredIdentitiesAreLeftOutRatherThanResolvedOrReborn() = runBlocking {
        for (mode in listOf("alias", "tombstone")) withLibraryScanFixture { inner ->
            val store = inner.store
            val source = UUID.randomUUID(); val configured = configure(store, source)
            val game = UUID.randomUUID()
            write(store, admit(source, configured.revision, game, "group", 0, 0, listOf(birthTarget("Retired"))))
            val parent = localIdentity(store)
            damage(inner, "game_identity", if (mode == "alias")
                "UPDATE game_identity SET canonicalGameId='$parent' WHERE gameId='$game'"
                else "UPDATE game_identity SET tombstoned=1 WHERE gameId='$game'")
            val state = everything(store)
            val read = page(store) as UnifiedLibrarySourceRead.Page
            assertTrue("$mode identity must not appear or resolve to its parent", read.games.isEmpty())
            assertNull(read.next); assertEquals(state, everything(store))
        }
    }

    @Test fun oneHundredTwentyEightTargetsAreReturnedAndA129thIsRefused() = withStore { fixture ->
        val store = fixture.store
        val source = UUID.randomUUID(); val configured = configure(store, source)
        val local = localIdentity(store)
        val all = (0 until 128).map { observation(local, "games.local.A$it") }
        all.chunked(ProviderStoreLimits.MAX_OBSERVATIONS).forEach {
            write(store, ProviderAction.Observe(source, configured.revision, it))
        }
        val full = page(store) as UnifiedLibrarySourceRead.Page
        assertEquals(all.map { it.targetId.toString() }.sorted(),
            full.games.single().providerTargets.map { it.target.targetId.toString() })
        val extra = UUID.randomUUID(); val copied = all.first().targetId
        damage(fixture, "game_provider_target", "INSERT INTO game_provider_target(targetId,gameId,instanceId,itemId," +
            "observedLabel,locator,locatorDigest,configurationRevision,observationRevision) SELECT '$extra',gameId," +
            "instanceId,itemId||'-extra',observedLabel,locator,locatorDigest,configurationRevision,observationRevision " +
            "FROM game_provider_target WHERE targetId='$copied'")
        assertEquals(listOf(listOf("129")), rows(store, "SELECT COUNT(*) FROM game_provider_target WHERE gameId=?",
            local.toString()))
        refused { page(store) }
    }

    @Test fun corruptSelectedRowsGuardsAndClocksAreErrorsNotAbsence() = runBlocking {
        val damages = listOf(
            "game_provider_target" to "UPDATE game_provider_target SET locatorDigest='${"0".repeat(64)}'",
            "game_provider_target" to "UPDATE game_provider_target SET gameId=CAST(gameId AS BLOB)",
            "game_identity" to "UPDATE game_identity SET kind='other_kind' WHERE kind='provider_library'",
            "game_identity" to "UPDATE game_identity SET tombstoned='yes' WHERE kind='provider_library'",
            "game_identity" to "UPDATE game_identity SET linkRevision=linkRevision+1000 WHERE kind='provider_library'",
            "game_library_birth" to "DELETE FROM game_library_birth",
            "game_provider_library_binding" to "UPDATE game_provider_library_binding SET bindingRevision=-1",
        )
        for ((table, sql) in damages) withLibraryScanFixture { fixture ->
            healthy(fixture.store)
            damage(fixture, table, sql)
            refused { page(fixture.store) }
        }
        for (trigger in listOf("library_browse_clock_guard_delete", "provider_library_guard_game_library_birth_update"))
            withLibraryScanFixture { fixture ->
                healthy(fixture.store)
                BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, fixture.name).path).use { db ->
                    db.execSQL("DROP TRIGGER $trigger")
                }
                refused { page(fixture.store) }
            }
    }

    @Test fun cancellationPropagatesFromInsideThePinnedRead() = withStore { fixture ->
        val store = fixture.store
        healthy(store)
        val before = meta(store); val state = everything(store)
        var cancelled = false
        try {
            store.assetTransaction { meta ->
                coroutineScope { cancel(); UnifiedLibrarySourceQueries.page(this@assetTransaction, meta, titles, null) }
            }
        } catch (_: CancellationException) { cancelled = true }
        assertTrue("Reader cancellation must propagate", cancelled)
        var outer = false
        try { coroutineScope { cancel(); page(store) } } catch (_: CancellationException) { outer = true }
        assertTrue("Caller cancellation must propagate", outer)
        assertEquals(before, meta(store)); assertEquals(state, everything(store))
    }

    @Test fun sameLengthNonCanonicalRedirectRefusesInsteadOfBeingTakenAsAnAlias() = runBlocking {
        for (bad in listOf(UUID.randomUUID().toString().uppercase(), "g" + UUID.randomUUID().toString().drop(1)))
            withLibraryScanFixture { fixture ->
                val store = fixture.store
                val source = UUID.randomUUID(); val configured = configure(store, source)
                val game = UUID.randomUUID()
                write(store, admit(source, configured.revision, game, "group", 0, 0, listOf(birthTarget("Redirected"))))
                assertEquals(36, bad.toByteArray(Charsets.UTF_8).size)
                assertTrue(!GameProviderCommands.canonicalUuid(bad))
                damage(fixture, "game_identity", "UPDATE game_identity SET canonicalGameId='$bad' WHERE gameId='$game'")
                refused { page(store) }
            }
    }

    @Test fun shownLocalOnlyPublishedFolderReadsItsExactLocalFields() = withStore { f ->
        f.extraOrdinaryDocuments = 1; f.roots(1); publishSource(f); publishBrowse(f)
        val head = rows(f.store, "SELECT browseId,revision FROM library_browse_head WHERE scopeKind='local_library'").single()
        val state = everything(f.store); val before = meta(f.store)
        val read = page(f.store) as UnifiedLibrarySourceRead.Page
        assertEquals(before, meta(f.store)); assertEquals(state, everything(f.store))
        assertEquals(UUID.fromString(head[0]), read.stamp.browseId)
        assertEquals(head[1]!!.toLong(), read.stamp.browseHeadRevision)
        assertNull(read.next)
        val shown = browseRows(f.store)
        assertEquals(2, shown.size)
        assertEquals(shown.map { it[0] }, read.games.map { it.gameId.toString() })
        for (game in read.games) {
            assertLocal(f.store, game)
            assertTrue("A local-only game has no provider target", game.providerTargets.isEmpty())
            assertEquals(link(f.store, game.gameId), game.identityLinkRevision)
            assertEquals(birthMillis(f.store, game.gameId), game.firstSeenMillis)
        }
    }

    @Test fun storedBirthOnOneLocalIdentityKeepsTheWholePageOnTheExactDecoder() = withStore { f ->
        f.extraOrdinaryDocuments = 1
        f.roots(1)
        publishSource(f)
        publishBrowse(f)
        val ids = browseRows(f.store).map { UUID.fromString(it[0]) }
        val configured = configure(f.store, UUID.randomUUID())
        f.store.assetTransaction {
            usePrepared("INSERT INTO game_library_birth(gameId,firstSeenMillis,birthRevision) VALUES (?,1234,?)") {
                it.bindText(1, ids.last().toString())
                it.bindLong(2, configured.revision)
                it.step()
            }
        }
        val before = everything(f.store)
        val result = tracedPage(f.store, batches = 1, singles = 2)
        assertEquals(ids, result.games.map { it.gameId })
        assertEquals(listOf(null, 1234L), result.games.map { it.firstSeenMillis })
        result.games.forEach { assertLocal(f.store, it) }
        assertEquals(before, everything(f.store))
    }

    @Test fun localLinkHasItsOwnClockButMalformedLinksStillRefuseThePage() = withStore { f ->
        f.roots(1)
        publishSource(f)
        publishBrowse(f)
        val game = requireNotNull(browseRows(f.store).single()[0])
        val revision = meta(f.store).revision + 100L
        f.store.assetTransaction {
            usePrepared("UPDATE game_identity SET linkRevision=? WHERE gameId=?") {
                it.bindLong(1, revision)
                it.bindText(2, game)
                it.step()
            }
        }
        val result = tracedPage(f.store, batches = 1, singles = 0)
        assertEquals(revision, result.games.single().identityLinkRevision)
        f.store.assetTransaction {
            usePrepared("UPDATE game_identity SET linkRevision='invalid' WHERE gameId=?") {
                it.bindText(1, game)
                it.step()
            }
        }
        refused { page(f.store) }
    }

    @Test fun sameShownLocalUuidWithARetainedTargetAppearsOnceWithExactLocalFields() = withStore { f ->
        f.roots(1); publishSource(f); publishBrowse(f)
        val game = UUID.fromString(browseRows(f.store).single()[0])
        val source = UUID.randomUUID(); val configured = configure(f.store, source)
        val target = observation(game, "games.local.Main", link(f.store, game))
        write(f.store, ProviderAction.Observe(source, configured.revision, listOf(target)))
        val read = tracedPage(f.store, batches = 0, singles = 1)
        assertEquals(listOf(game), read.games.map { it.gameId })
        val only = read.games.single()
        assertLocal(f.store, only)
        assertEquals(listOf(target.targetId), only.providerTargets.map { it.target.targetId })
        assertEquals(birthMillis(f.store, game), only.firstSeenMillis)
    }

    @Test fun removedFolderDropsLocalEvidenceKeepsTheRetainedGameAndExcludesLocalOnlyGames() = withStore { f ->
        f.extraOrdinaryDocuments = 1; f.roots(1); publishSource(f); publishBrowse(f)
        val ids = browseRows(f.store).map { UUID.fromString(it[0]) }
        assertEquals(2, ids.size)
        val kept = ids.first(); val localOnly = ids.last()
        val source = UUID.randomUUID(); val configured = configure(f.store, source)
        val keptLink = link(f.store, kept)
        val target = observation(kept, "games.local.Main", keptLink)
        write(f.store, ProviderAction.Observe(source, configured.revision, listOf(target)))
        val shown = page(f.store) as UnifiedLibrarySourceRead.Page
        assertEquals(ids, shown.games.map { it.gameId })
        val birth = birthMillis(f.store, kept)
        val published = browseRows(f.store)

        assertTrue(selection(f, FolderProvider()).remove(rootId(f, "root-0")))
        assertEquals("removed", rows(f.store, "SELECT availability FROM library_root WHERE treeDocumentId='root-0'").single()[0])
        assertEquals(UnifiedLibrarySourceRead.Changed, page(f.store, UnifiedLibrarySourceCursor(shown.stamp, kept)))
        val read = page(f.store) as UnifiedLibrarySourceRead.Page
        assertEquals("The removed folder's local-only game leaves; the retained game stays the same game",
            listOf(kept), read.games.map { it.gameId })
        val only = read.games.single()
        assertNull(only.local); assertEquals(keptLink, only.identityLinkRevision)
        assertEquals(listOf(target.targetId), only.providerTargets.map { it.target.targetId })
        assertEquals("No birth is invented for a local identity", birth, only.firstSeenMillis)
        assertEquals(birth, birthMillis(f.store, kept))
        assertEquals("The published list itself is unchanged", published, browseRows(f.store))
        assertTrue(localOnly !in read.games.map { it.gameId })
    }

    @Test fun untickedSubfolderDropsLocalEvidenceAndTickingAgainRestoresIt() = withStore { f ->
        val bytes = cartridge()
        f.treeFiles = mapOf("root-0" to (0..2).flatMap { s -> (0..2).map { "System $s/Game $s-$it.gbc" to bytes } }.toMap())
        f.roots(1)
        val folders = selection(f, FolderProvider(folders = (0..2).map { "root-0-dir-System $it" to "System $it" }))
        val id = rootId(f, "root-0")
        assertTrue(scanFolders(f) is LibraryScanStatus.Published); publishBrowse(f)
        val whole = page(f.store) as UnifiedLibrarySourceRead.Page
        val all = whole.games
        assertEquals(9, all.size); assertTrue(all.all { it.local != null })
        for (game in all) assertLocal(f.store, game)

        assertTrue(folders.setTicked(id, "root-0-dir-System 1", false))
        assertEquals(UnifiedLibrarySourceRead.Changed,
            page(f.store, UnifiedLibrarySourceCursor(whole.stamp, all.first().gameId)))
        val ticked = (page(f.store) as UnifiedLibrarySourceRead.Page).games
        assertEquals(6, ticked.size); assertTrue(ticked.all { it.local != null })
        val out = all.map { it.gameId } - ticked.map { it.gameId }.toSet()
        assertEquals(3, out.size)

        val retained = out.first()
        val source = UUID.randomUUID(); val configured = configure(f.store, source)
        val target = observation(retained, "games.local.Main", link(f.store, retained))
        write(f.store, ProviderAction.Observe(source, configured.revision, listOf(target)))
        val withTarget = (page(f.store) as UnifiedLibrarySourceRead.Page).games
        assertEquals((ticked.map { it.gameId } + retained).map { it.toString() }.sorted(),
            withTarget.map { it.gameId.toString() })
        val hidden = withTarget.single { it.gameId == retained }
        assertNull(hidden.local); assertEquals(listOf(target.targetId), hidden.providerTargets.map { it.target.targetId })
        assertEquals(birthMillis(f.store, retained), hidden.firstSeenMillis)

        assertTrue(folders.selectAll(id))
        val restored = (page(f.store) as UnifiedLibrarySourceRead.Page).games
        assertEquals(all.map { it.gameId }, restored.map { it.gameId })
        val back = restored.single { it.gameId == retained }
        assertLocal(f.store, back); assertEquals(listOf(target.targetId), back.providerTargets.map { it.target.targetId })
    }

    @Test fun republishedLocalHeadInvalidatesTheOldCursor() = withStore { f ->
        f.extraOrdinaryDocuments = 50; f.roots(1); publishSource(f); publishBrowse(f)
        val first = tracedPage(f.store, batches = 1, singles = 0)
        assertEquals(48, first.games.size)
        val cursor = requireNotNull(first.next)
        assertEquals(first.games.last().gameId, cursor.afterGameId)
        val rest = tracedPage(f.store, cursor, batches = 1, singles = 0)
        assertEquals(3, rest.games.size); assertNull(rest.next)
        assertEquals(browseRows(f.store).map { it[0] }, (first.games + rest.games).map { it.gameId.toString() })

        f.extraOrdinaryDocuments = 52; publishSource(f); publishBrowse(f)
        assertEquals(UnifiedLibrarySourceRead.Changed, page(f.store, cursor))
        val current = page(f.store) as UnifiedLibrarySourceRead.Page
        assertTrue(current.stamp.browseId != first.stamp.browseId)
        assertTrue(current.stamp.browseClock > first.stamp.browseClock)
    }

    @Test fun malformedLocalTitleTupleRefuses() = runBlocking {
        for (sql in listOf("UPDATE library_browse_entry SET unknownOrder=1 WHERE titleOrigin='source-label'",
            "UPDATE library_browse_entry SET sortKey=X'0102' WHERE titleOrigin='source-label'",
            "UPDATE library_browse_entry SET displayTitle='Other title' WHERE titleOrigin='source-label'"))
            withLibraryScanFixture { f ->
                f.roots(1); publishSource(f); publishBrowse(f)
                assertEquals(1, (page(f.store) as UnifiedLibrarySourceRead.Page).games.size)
                f.store.assetTransaction { usePrepared(sql) { it.step() } }
                refused { page(f.store) }
            }
    }

    @Test fun missingOrMismatchedProjectionAndScanEvidenceRefusesAndKeepsUserState() = runBlocking {
        for ((table, damageSql) in listOf(
            "library_projection_entry" to { game: String -> "DELETE FROM library_projection_entry WHERE gameId='$game'" },
            "library_projection_entry" to { game: String ->
                "UPDATE library_projection_entry SET classification='mismatched' WHERE gameId='$game'" },
            "scan_observation" to { game: String -> "DELETE FROM scan_observation WHERE (generationId,documentId) IN " +
                "(SELECT sourceGenerationId,sourceDocumentId FROM library_browse_entry WHERE gameId='$game')" },
        )) withLibraryScanFixture { f ->
            f.roots(1); publishSource(f); publishBrowse(f)
            val game = (page(f.store) as UnifiedLibrarySourceRead.Page).games.single()
            assertLocal(f.store, game)
            val snapshot = f.store.snapshot()
            assertTrue(f.store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
                game.gameId, GameStateField.Favorite, game.identityLinkRevision, 0, true)) is GameStateWrite.Durable)
            val userState = rows(f.store, USER_STATE)
            assertEquals(1, userState.size)
            damage(f, table, damageSql(game.gameId.toString()))
            val before = meta(f.store)
            refused { page(f.store) }
            assertEquals(before, meta(f.store)); assertEquals(userState, rows(f.store, USER_STATE))
        }
    }

    private fun withStore(test: suspend (LibraryScanFixture) -> Unit) = runBlocking { withLibraryScanFixture(test) }
    private suspend fun page(store: DurableStore, after: UnifiedLibrarySourceCursor? = null): UnifiedLibrarySourceRead =
        store.assetTransaction { meta -> UnifiedLibrarySourceQueries.page(this, meta, titles, after) }

    /** Count only the addressed local evidence reads. All statements run unmodified in one real transaction. */
    private suspend fun tracedPage(store: DurableStore, after: UnifiedLibrarySourceCursor? = null,
        batches: Int, singles: Int): UnifiedLibrarySourceRead.Page = store.assetTransaction { meta ->
        var pageReads = 0
        var individualReads = 0
        val db = object : PooledConnection {
            override suspend fun <R> usePrepared(sql: String, block: (SQLiteStatement) -> R): R {
                if ("WHERE e.browseId=? AND e.gameId IN (" in sql) pageReads++
                if (sql.endsWith("WHERE e.browseId=? AND e.gameId=?")) individualReads++
                return this@assetTransaction.usePrepared(sql, block)
            }
        }
        val result = UnifiedLibrarySourceQueries.page(db, meta, titles, after)
        assertEquals(batches, pageReads)
        assertEquals(singles, individualReads)
        result as UnifiedLibrarySourceRead.Page
    }

    private suspend fun meta(store: DurableStore): StoreMeta = store.assetTransaction { it }
    private suspend fun write(store: DurableStore, action: ProviderAction, at: Long = 1000): ProviderWrite.Durable {
        val meta = meta(store)
        return GameProviders.forTesting(store).execute(GameProviderCommand(UUID.fromString(meta.generation), meta.epoch,
            UUID.randomUUID(), at, action)) as ProviderWrite.Durable
    }
    private suspend fun configure(store: DurableStore, source: UUID): ProviderWrite.Durable = write(store,
        ProviderAction.Configure(GameProviderInstance(source, GameProviderKind.ANDROID, "Android profile"), 0))
    private fun admit(source: UUID, configuration: Long, game: UUID, group: String, binding: Long, link: Long,
        targets: List<ProviderBirthTarget>) = ProviderAction.Admit(source, configuration, game, group, binding, link, targets)
    private fun birthTarget(label: String, activity: String = "games.sample.Main"): ProviderBirthTarget {
        val target = UUID.randomUUID()
        return ProviderBirthTarget(target, "item-$target", label, AndroidGameLocator("games.sample", activity, 0), 0)
    }
    private fun observation(game: UUID, activity: String, link: Long = 1): ProviderObservation {
        val target = UUID.randomUUID()
        return ProviderObservation(target, game, link, "item-$target", "Local title",
            AndroidGameLocator("games.local", activity, 0), 0)
    }

    /** LibraryBrowseReaderTest's actual source publication: real scan, preparation and projection writer. */
    private suspend fun publishSource(f: LibraryScanFixture) {
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) }).scanGames())
        val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        val writer = LibraryProjectionProgress.forTesting(f.store, projectionVersion = 2)
        try {
            var result = writer.begin(action.actionId)
            repeat(1000) {
                assertTrue("$result", result is LibraryProjectionResult.Found)
                val state = (result as LibraryProjectionResult.Found).state
                if (state.phase == "published") return
                result = writer.advance(UUID.fromString(state.buildId), state.buildRevision)
            }
            error("Source publication did not finish")
        } finally { writer.close() }
    }

    /** The actual browse publisher, as LibraryBrowseReaderTest and LibraryFolderScopeTest use it. */
    private suspend fun publishBrowse(f: LibraryScanFixture) {
        val result = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("$result", result is LibraryBrowseResult.Published)
    }

    /** LibraryFolderScopeTest's actual scan with publication, format evidence and the fast path. */
    private suspend fun scanFolders(f: LibraryScanFixture) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, RootScopeProofVerifier { _, _ -> error("single folder") }) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames()

    private class FolderProvider(val folders: List<Pair<String, String>> = emptyList()) : LibraryFolderProvider {
        override fun contains(parentGrant: Uri, parentDocument: String, childGrant: Uri, childDocument: String) =
            parentDocument == childDocument
        override fun displayName(grant: Uri, document: String) = "name-$document"
        override fun subfolders(grant: Uri, document: String) = folders
    }

    private class FolderGrants : LibraryFolderGrants {
        val persisted = mutableSetOf<Uri>()
        override fun hasPersistedRead(uri: Uri) = uri in persisted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean { persisted += uri; return true }
        override fun releasePersistedRead(uri: Uri) { persisted -= uri }
    }

    private fun selection(f: LibraryScanFixture, provider: FolderProvider) = LibraryFolderSelection.forTesting(
        FolderGrants(), StoreLibraryFolderRoots(f.store), LibraryFolderScopes(f.store, provider)) { "personal" }

    private suspend fun rootId(f: LibraryScanFixture, tree: String) = f.store.assetTransaction {
        usePrepared("SELECT rootId FROM library_root WHERE treeDocumentId=?") { it.bindText(1, tree); check(it.step()); it.getText(0) }
    }

    /** A Game Boy Color cartridge header with a valid checksum, as LibraryFolderScopeTest builds it. */
    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    /** The current head's published entries, read independently of the reader under review. */
    private suspend fun browseRows(store: DurableStore) = rows(store, "SELECT e.gameId,e.originBuildId," +
        "e.sourceGenerationId,e.sourceDocumentId,e.platformId,e.classification,e.unavailable,e.displayTitle " +
        "FROM library_browse_head h JOIN library_browse_entry e ON e.browseId=h.browseId " +
        "WHERE h.scopeKind='local_library' ORDER BY e.gameId")

    private suspend fun assertLocal(store: DurableStore, game: UnifiedLibrarySourceGame) {
        val local = requireNotNull(game.local) { "expected shown local evidence for ${game.gameId}" }
        val row = browseRows(store).single { it[0] == game.gameId.toString() }
        assertEquals(row, listOf(game.gameId.toString(), local.originBuildId.toString(),
            local.sourceGenerationId.toString(), local.sourceDocumentId, local.platformId, local.classification,
            if (local.unavailable) "1" else "0", local.displayTitle))
    }

    private suspend fun link(store: DurableStore, game: UUID): Long =
        rows(store, "SELECT linkRevision FROM game_identity WHERE gameId=?", game.toString()).single()[0]!!.toLong()

    private suspend fun birthMillis(store: DurableStore, game: UUID): Long? =
        rows(store, "SELECT firstSeenMillis FROM game_library_birth WHERE gameId=?", game.toString())
            .singleOrNull()?.get(0)?.toLong()
    /** A pre-existing local identity, seeded the way the existing provider fixtures seed one. */
    private suspend fun localIdentity(store: DurableStore): UUID {
        val game = UUID.randomUUID()
        store.assetTransaction { usePrepared("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,0)") {
            it.bindText(1, game.toString()); it.step()
        } }
        return game
    }
    /** One provider-born game, read healthy before any single injected corruption. */
    private suspend fun healthy(store: DurableStore) {
        val source = UUID.randomUUID(); val configured = configure(store, source)
        write(store, admit(source, configured.revision, UUID.randomUUID(), "group", 0, 0, listOf(birthTarget("Healthy"))))
        assertEquals(1, (page(store) as UnifiedLibrarySourceRead.Page).games.size)
    }

    private suspend fun refused(read: suspend () -> Any?) {
        var failed = false
        try { read() } catch (_: IllegalStateException) { failed = true }
        assertTrue("A corrupt selected source must become an explicit failure, never absence", failed)
    }

    /** Controlled damage only in this disposable database; every exact trigger is restored before the read. */
    private fun damage(fixture: LibraryScanFixture, table: String, sql: String) {
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, fixture.name).path).use { db ->
            val guards = db.prepare("SELECT name,sql FROM sqlite_master WHERE type='trigger' AND tbl_name=?").use {
                it.bindText(1, table)
                buildList { while (it.step()) add(it.getText(0) to it.getText(1)) }
            }
            db.execSQL("PRAGMA foreign_keys=OFF")
            try {
                guards.forEach { (name, _) -> db.execSQL("DROP TRIGGER \"$name\"") }
                db.execSQL(sql)
            } finally {
                // The live store may already have put a missing guard back (found October 15, 2026: "trigger ... already
                // exists"); the exact original replaces whatever stands there.
                guards.forEach { (name, definition) -> db.execSQL("DROP TRIGGER IF EXISTS \"$name\""); db.execSQL(definition) }
            }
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

    /** Every owner a source read must leave alone; compared whole so a hidden write cannot pass. */
    private suspend fun everything(store: DurableStore): List<List<List<String?>>> = listOf(
        rows(store, "SELECT gameId,kind,canonicalGameId,linkRevision,tombstoned FROM game_identity ORDER BY gameId"),
        rows(store, "SELECT gameId,firstSeenMillis,birthRevision FROM game_library_birth ORDER BY gameId"),
        rows(store, "SELECT instanceId,gameItemId,gameId,bindingRevision FROM game_provider_library_binding " +
            "ORDER BY instanceId,gameItemId"),
        rows(store, "SELECT targetId,gameId,instanceId,itemId,observedLabel,hex(locator),locatorDigest," +
            "configurationRevision,observationRevision FROM game_provider_target ORDER BY targetId"),
        rows(store, "SELECT instanceId,kind,label,configurationRevision FROM game_provider_instance ORDER BY instanceId"),
        rows(store, "SELECT gameId,targetId,identityLinkRevision,choiceRevision FROM game_provider_preference ORDER BY gameId"),
        rows(store, "SELECT browseId,gameId FROM library_browse_entry ORDER BY browseId,gameId"),
        rows(store, "SELECT operationId,digest,epoch,revision,encodedBytes FROM operation_receipt ORDER BY operationId"),
        rows(store, USER_STATE),
    )

    private companion object {
        const val USER_STATE = "SELECT gameId,favorite,hidden,identityLinkRevision,favoriteRevision,hiddenRevision," +
            "stateRevision FROM library_game_state ORDER BY gameId"
    }
}
