/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/*
 * Test-only helpers for the438 effective query4 and capture tests, over the existing published LibraryScanFixture and
 * the436 Effective* writer helpers. Every observation is written through the existing public/internal writers; raw SQL
 * stays in the existing named Effective corruption helpers. Names are EffectiveCapture-prefixed to avoid collisions.
 */

/** A published library of [extra] ordinary documents and its catalog, which is always closed. */
internal fun withEffectiveCaptureLibrary(extra: Int = 2,
    test: suspend (LibraryScanFixture, LibraryBrowseCatalog) -> Unit) = runBlocking {
    withLibraryScanFixture { fixture ->
        fixture.extraOrdinaryDocuments = extra
        fixture.roots(1)
        publishLibrary(fixture)
        val catalog = LibraryBrowseCatalog.forTesting(fixture.store, "en-US")
        try { test(fixture, catalog) } finally { catalog.close() }
    }
}

/** The ordinary "racing games" query interpreted once against the displayed titles, bound to [authority]. */
internal fun effectiveCaptureQuery(selected: LibrarySearchRead.Ready<LibraryGamePreview>,
    authority: LibraryEffectiveGenreAuthority, words: String = "racing games"): LibraryGameQuery =
    LibraryGameQuery.freezeEffective(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Ranking,
        SearchInterpreter.parse(words, selected.games.map { it.title.orEmpty() }), authority = authority)

/** An all-matches capture command for [query] over the displayed scope, expecting [matchCount] targets. */
internal suspend fun effectiveCaptureCommand(store: DurableStore, selected: LibrarySearchRead.Ready<LibraryGamePreview>,
    query: LibraryGameQuery, matchCount: Long): LibraryCaptureCommand {
    val draft = LibrarySelections(store).read(query.context(UUID.randomUUID()))
    return LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.AllMatches, selected.platforms,
        matchCount)
}

/** What the manual fixed-reader enumeration and its separate publication transaction came to. */
internal class EffectiveCaptureSealed(val frames: List<LibraryCaptureEnumeration.Frame>,
    val sealFailure: LibraryCaptureFailure?, val resolved: LibraryCaptureResult)

/**
 * LibraryGenreInputTest's actual pattern: admit, enumerate on the store's own fixed capture reader, append each frame
 * on the ordinary writer, run [between], then seal on the actual publication transaction. The capture-owner gate is
 * held throughout, exactly as the fixed reader requires.
 */
internal suspend fun effectiveEnumerateThenSeal(store: DurableStore, command: LibraryCaptureCommand,
    between: suspend () -> Unit): EffectiveCaptureSealed {
    assertTrue("the same capture-owner lease required by the fixed reader", store.libraryCaptureGate.tryLock())
    try {
        val digest = command.digest()
        val admission = store.assetTransaction { meta -> LibraryCaptureRows.admit(this, meta, command, digest, 5_000) }
        assertTrue(admission.created)
        val snapshot = (admission.result as LibraryCaptureResult.Recorded).snapshot
        val frames = ArrayList<LibraryCaptureEnumeration.Frame>()
        store.libraryCaptureRead { meta, live -> LibraryCaptureEnumeration.read(this, meta, command, live) { frames += it } }
        assertTrue(frames.last().complete)
        for (frame in frames.filter { !it.complete }) store.assetTransaction { meta ->
            LibraryCaptureRows.append(this, meta, command, digest, snapshot.snapshotId, frame.targets, frame.visited,
                frame.afterGameId)
        }
        between()
        val failure = try {
            store.assetTransaction { meta ->
                LibraryCaptureRows.seal(this, meta, command, digest, snapshot.snapshotId, frames.last().visited) { }
            }
            null
        } catch (rejected: LibraryCaptureRejected) { rejected.reason }
        return EffectiveCaptureSealed(frames, failure, LibraryBulkCapture(store).resolve(command))
    } finally { store.libraryCaptureGate.unlock() }
}

/** A capture result that must not be a usable Ready set; a recorded one must name [failure]. */
internal fun assertEffectiveCaptureNotReady(result: LibraryCaptureResult, failure: LibraryCaptureFailure) {
    if (result is LibraryCaptureResult.Recorded) {
        assertTrue("$result", result.snapshot.state != LibraryCaptureState.Ready)
        assertEquals(failure, result.snapshot.failure)
    } else {
        assertTrue("an unrecorded refusal, never Ready: $result", result == LibraryCaptureResult.Changed)
    }
}

/**
 * Independent golden encoder for the historical query1 bytes, written from the documented format rather than by
 * calling [LibraryGameQuery.freeze]: an unparsed query over [scope] with no filter or collection.
 */
internal fun effectiveGoldenQuery1(scope: LibraryBrowseScope, localeTag: String, order: LibraryGameQuery.Order): String {
    val titles = LibraryBrowseTitles(localeTag)
    val bytes = ByteArrayOutputStream().also { buffer ->
        DataOutputStream(buffer).use { out ->
            out.writeInt(1)
            out.writeUTF("Library/Game/title-key1/matcher1/empty-game-genres1/scope-filtered-hidden1")
            out.writeUTF(scope.name)
            out.writeBoolean(false)
            out.writeBoolean(false)
            out.writeUTF(titles.locale.toLanguageTag())
            out.writeUTF(titles.sortVersion)
            out.writeLong(titles.normalizerVersion)
            out.writeUTF(order.name)
            out.writeBoolean(false)
        }
    }.toByteArray()
    return "library-game-query1:" + Base64.getEncoder().encodeToString(bytes)
}

/** Independent golden encoder for historical query3 bytes with a title-free [genreIds] query and no filter. */
internal fun effectiveGoldenQuery3(scope: LibraryBrowseScope, localeTag: String, order: LibraryGameQuery.Order,
    genreIds: List<String>, authority: LibraryGenreAuthority): String {
    val titles = LibraryBrowseTitles(localeTag)
    val bytes = ByteArrayOutputStream().also { buffer ->
        DataOutputStream(buffer).use { out ->
            out.writeInt(3)
            out.writeUTF("Library/Game/title-key1/matcher1/user-genres1/scope-filtered-hidden1")
            out.writeUTF(scope.name)
            out.writeBoolean(false)
            out.writeBoolean(false)
            out.writeUTF(titles.locale.toLanguageTag())
            out.writeUTF(titles.sortVersion)
            out.writeLong(titles.normalizerVersion)
            out.writeUTF(order.name)
            out.writeUTF("")
            out.writeInt(0)
            out.writeInt(genreIds.size)
            genreIds.sorted().forEach(out::writeUTF)
            out.writeBoolean(false)
            out.writeUTF(authority.generation)
            out.writeLong(authority.revision)
        }
    }.toByteArray()
    return "library-game-query3:" + Base64.getEncoder().encodeToString(bytes)
}

/**
 * Root C1: independent golden encoder for historical query2 bytes, transcribed from the immutable accepted input's
 * documented branch (version 2, its collection1 discriminator, the optional parsed block, then the collection UUID),
 * never by calling [LibraryGameQuery.freeze]. [genreIds] is a title-free, platform-free genre query, or null for none.
 */
internal fun effectiveGoldenQuery2(scope: LibraryBrowseScope, localeTag: String, order: LibraryGameQuery.Order,
    genreIds: List<String>?, collection: UUID): String {
    val titles = LibraryBrowseTitles(localeTag)
    val bytes = ByteArrayOutputStream().also { buffer ->
        DataOutputStream(buffer).use { out ->
            out.writeInt(2)
            out.writeUTF("Library/Game/title-key1/matcher1/empty-game-genres1/scope-filtered-hidden1/collection1")
            out.writeUTF(scope.name)
            out.writeBoolean(false)
            out.writeBoolean(false)
            out.writeUTF(titles.locale.toLanguageTag())
            out.writeUTF(titles.sortVersion)
            out.writeLong(titles.normalizerVersion)
            out.writeUTF(order.name)
            out.writeBoolean(genreIds != null)
            if (genreIds != null) {
                out.writeUTF("")
                out.writeInt(0)
                out.writeInt(genreIds.size)
                genreIds.sorted().forEach(out::writeUTF)
            }
            out.writeLong(collection.mostSignificantBits)
            out.writeLong(collection.leastSignificantBits)
        }
    }.toByteArray()
    return "library-game-query2:" + Base64.getEncoder().encodeToString(bytes)
}

/** Root C1: the published [selected] games in the fixed reader's canonical gameId order. */
internal fun effectiveCanonicalOrder(selected: LibrarySearchRead.Ready<LibraryGamePreview>): List<LibraryGamePreview> =
    selected.games.sortedBy { it.gameId.toString() }

/** Root C1: selects [games] one by one through the public selection writer; the final durable draft. */
internal suspend fun effectiveSelect(store: DurableStore, draft: LibrarySelectionSnapshot,
    games: List<LibraryGamePreview>): LibrarySelectionSnapshot {
    val selections = LibrarySelections(store)
    var current = draft
    for (game in games) {
        val edited = selections.edit(LibrarySelectionCommand(UUID.randomUUID(), current, LibrarySelectionAction.Select,
            game.gameId, game.identityLinkRevision))
        assertTrue("a durable public selection edit: $edited", edited is LibrarySelectionResult.Durable)
        current = (edited as LibrarySelectionResult.Durable).snapshot
    }
    return current
}

/** A well-formed synthetic effective authority for pure query tests; it grants nothing. */
internal fun effectiveQueryAuthority(generation: UUID = UUID.fromString("c3c3c3c3-0000-4000-8000-000000000001")) =
    LibraryEffectiveGenreAuthority(generation.toString(), 3, 5, 2, 7, enabled = true, authorized = true)
