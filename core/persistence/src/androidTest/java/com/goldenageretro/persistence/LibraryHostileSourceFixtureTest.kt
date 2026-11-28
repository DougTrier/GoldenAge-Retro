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
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T120 (INV-120).
/**
 * Hostile and large source fixtures for IMP-06.06.
 *
 * A provider is untrusted input. A display name it returns may contain traversal, control
 * characters, direction overrides, statement fragments or unbounded length, and a directory may
 * contain far more entries than a page. None of that may crash a scan, escape a root, damage a
 * table, or produce a published entry whose identity is derived from the hostile text.
 *
 * These are bounded data-layer cases on synthetic fixtures. They are not T01-T10 execution, not a
 * malicious-provider security qualification, and not a process-death or real-storage result.
 */
@RunWith(AndroidJUnit4::class)
class LibraryHostileSourceFixtureTest {
    private val hostileNames = listOf(
        "../../../etc/passwd",
        "..\\..\\windows\\system32\\config",
        "/absolute/root/game.m3u",
        "\u202Eexe.emag",
        "\u0001\u0002\u0007game.m3u",
        "'; DROP TABLE game_identity;--",
        "%s%n%d%08x",
        "game🎮\u0000name.m3u",
        "a".repeat(1024) + ".m3u",
        "   ",
    )

    @Test fun hostileDisplayNamesNeverEscapeOrDamageTheStore() = runBlocking {
        for (name in hostileNames) withLibraryScanFixture { fixture ->
            fixture.entryDisplayName = name
            fixture.roots(1)
            val published = runCatching { publish(fixture) }
            // A refusal is acceptable; a crash that leaves a half-built head is not.
            fixture.store.assetTransaction {
                assertEquals("game_identity must survive [$name]", 1L,
                    usePrepared("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='game_identity'") {
                        assertTrue(it.step()); it.getLong(0)
                    })
                val builds = usePrepared("SELECT COUNT(*) FROM library_browse_build WHERE phase NOT IN ('published','abandoned')") {
                    assertTrue(it.step()); it.getLong(0)
                }
                assertEquals("no half-built head may remain for [$name]", 0L, builds)
            }
            if (published.isFailure) return@withLibraryScanFixture
            fixture.store.assetTransaction {
                usePrepared("SELECT gameId,displayTitle,alphaGroup,originBuildId FROM library_browse_entry") {
                    while (it.step()) {
                        val id = it.getText(0)
                        assertNotNull("identity must be a UUID, not source text [$name]",
                            runCatching { UUID.fromString(id) }.getOrNull())
                        assertFalse("identity must not embed the source name [$name]", id.contains(".."))
                        val title = if (it.isNull(1)) null else it.getText(1)
                        if (title != null) {
                            assertFalse("a stored title must not carry a NUL [$name]", title.contains('\u0000'))
                        }
                        val group = if (it.isNull(2)) null else it.getText(2)
                        if (group != null) {
                            assertTrue("alphaGroup must stay a single bucket [$name] got [$group]",
                                group == "#" || group.length == 1 && (group[0] in 'A'..'Z' || group[0] in '0'..'9'))
                        }
                    }
                }
            }
        }
    }

    @Test fun aHostileNameCannotInjectThroughTheCountAndPagePath() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.entryDisplayName = "'; DROP TABLE library_browse_entry;--"
            fixture.roots(1)
            runCatching { publish(fixture) }
            fixture.store.assetTransaction {
                assertEquals("library_browse_entry must survive", 1L,
                    usePrepared("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='library_browse_entry'") {
                        assertTrue(it.step()); it.getLong(0)
                    })
                val head = LibraryBrowseQueries.head(this)?.browseId
                if (head != null) for (scope in LibraryBrowseScope.values()) {
                    val totals = LibraryBrowseFilteredCounts.read(this, head, null, scope)
                    assertEquals("hostile source must not create invalid rows [$scope]", 0L, totals.invalid)
                    assertTrue("$scope", totals.selected in 0..totals.source)
                }
            }
        }
    }

    @Test fun aLargeDirectoryPublishesBoundedPagesAndTruthfulCounts() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.extraOrdinaryDocuments = 400
            fixture.roots(1)
            publish(fixture)
            val reader = LibraryBrowseReader.forStore(fixture.store, "en-US")
            var page = reader.begin()
            assertTrue("$page", page is LibraryBrowseRead.Page)
            val first = page as LibraryBrowseRead.Page
            val declared = first.snapshot.visibleCount
            assertTrue("a page must stay bounded, got ${first.cards.size}", first.cards.size <= 50)

            var seen = first.cards.map { it.gameId }.toMutableList()
            var token = first.nextToken
            var guard = 0
            while (token != null && guard++ < 200) {
                val next = reader.next(token)
                assertTrue("$next", next is LibraryBrowseRead.Page)
                val p = next as LibraryBrowseRead.Page
                assertTrue("every page stays bounded, got ${p.cards.size}", p.cards.size <= 50)
                seen += p.cards.map { it.gameId }
                token = p.nextToken
            }
            assertEquals("paging must return every declared game exactly once",
                declared, seen.size.toLong())
            assertEquals("paging must not repeat a game", seen.size, seen.distinct().size)
        }
    }

    @Test fun aLargeDirectoryKeepsProjectedAndExactCountsInAgreement() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.extraOrdinaryDocuments = 400
            fixture.roots(1)
            publish(fixture)
            fixture.store.assetTransaction {
                val head = LibraryBrowseQueries.head(this)!!.browseId
                for (scope in LibraryBrowseScope.values()) {
                    val exact = LibraryBrowseFilteredCounts.exact(this, head, null, scope)
                    val delivered = LibraryBrowseFilteredCounts.read(this, head, null, scope)
                    assertEquals("$scope", exact, delivered)
                    assertEquals("a large directory must not create invalid rows [$scope]", 0L, exact.invalid)
                }
            }
        }
    }

    @Test fun descriptorContentWithTraversalNeverAdmitsAnEscapingMember() = runBlocking {
        for (payload in listOf("../../outside.bin\n", "/etc/passwd\n", "..\\..\\outside.bin\n",
            "inner/../../outside.bin\n")) withLibraryScanFixture { fixture ->
            fixture.data = payload.toByteArray()
            fixture.roots(1)
            runCatching { publish(fixture) }
            fixture.store.assetTransaction {
                usePrepared("SELECT COUNT(*) FROM content_member WHERE relativeLocator LIKE '%..%' OR relativeLocator LIKE '/%'") {
                    assertTrue(it.step())
                    assertEquals("no escaping member may be admitted for [$payload]", 0L, it.getLong(0))
                }
            }
        }
    }

    @Test fun cancellingALargeScanLeavesNoPartialHeadAndNoSourceChange() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.extraOrdinaryDocuments = 200
            fixture.roots(1)
            publish(fixture)
            val head = fixture.store.assetTransaction { LibraryBrowseQueries.head(this)!!.browseId }
            val sourceBefore = digest(fixture)

            val cancelled = LibraryBrowseProgress.forTesting(fixture.store, "en-US") { page ->
                if (page == 1) throw CancellationException("fixture stop")
            }.publish()
            assertEquals(LibraryBrowseResult.Cancelled, cancelled)

            fixture.store.assetTransaction {
                assertEquals("the old head must survive cancellation", head,
                    LibraryBrowseQueries.head(this)!!.browseId)
                assertEquals("no head may be replaced by a cancelled build", 1L,
                    usePrepared("SELECT COUNT(*) FROM library_browse_head") {
                        assertTrue(it.step()); it.getLong(0)
                    })
                assertEquals("a cancelled build must not publish", 0L,
                    usePrepared("SELECT COUNT(*) FROM library_browse_build WHERE phase='published' AND browseId!=?") {
                        it.bindText(1, head); assertTrue(it.step()); it.getLong(0)
                    })
            }
            assertEquals("cancellation must not alter source bytes", sourceBefore, digest(fixture))

            // The surviving head still answers, and its counts still agree with the exact query.
            fixture.store.assetTransaction {
                for (scope in LibraryBrowseScope.values()) {
                    assertEquals("$scope", LibraryBrowseFilteredCounts.exact(this, head, null, scope),
                        LibraryBrowseFilteredCounts.read(this, head, null, scope))
                }
            }
        }
    }

    @Test fun ahostileScanOnlyEverReadsTheSourceBytes() = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.entryDisplayName = "../../../etc/passwd"
            fixture.extraOrdinaryDocuments = 50
            fixture.roots(1)
            val before = digest(fixture)
            runCatching { publish(fixture) }
            assertEquals("a scan must not alter source bytes", before, digest(fixture))
            // A hostile name may be refused before its bytes are ever opened, which is correct.
            // What must be true is that the scan really enumerated and still changed nothing.
            assertTrue("the scan must actually have read the source", fixture.queries.get() > 0)
        }
    }

    /** The fixture's source is its descriptor bytes; a scan may read them and nothing else. */
    private fun digest(fixture: LibraryScanFixture): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(fixture.data).joinToString("") { "%02x".format(it) }

    private suspend fun publish(fixture: LibraryScanFixture) {
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            fixture.controller(preparation = { LibraryPreparationCoordinator.forStore(fixture.store, verifier) }).scanGames())
        val action = (ScanActionMembership.forStore(fixture.store).active() as ScanActionMembershipResult.Found).action
        val source = LibraryProjectionProgress.forTesting(fixture.store, projectionVersion = 2)
        var result = source.begin(action.actionId)
        repeat(2000) {
            assertTrue("$result", result is LibraryProjectionResult.Found)
            val state = (result as LibraryProjectionResult.Found).state
            if (state.phase == "published") return@repeat
            result = source.advance(UUID.fromString(state.buildId), state.buildRevision)
        }
        assertTrue("$result", LibraryBrowseProgress.forStore(fixture.store, "en-US").publish()
            is LibraryBrowseResult.Published)
    }
}
