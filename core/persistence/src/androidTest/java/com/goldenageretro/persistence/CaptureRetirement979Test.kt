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
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Existing real store/capture/collection owners, synthetic games and bounded receipt corruption only. */
@RunWith(AndroidJUnit4::class)
class CaptureRetirement979Test {
    @Test fun legacyOrdinaryIdentityRetiresAndCannotResurrect979() = runBlocking {
        withCapture979(1, ::roundTrip979)
    }

    @Test fun legacyCollectionIdentityRetiresAndCannotResurrect979() = runBlocking {
        withCapture979(2, ::roundTrip979)
    }

    @Test fun currentOrdinaryIdentityRetiresAndCannotResurrect979() = runBlocking {
        withCapture979(3, ::roundTrip979)
        withCapture979(5, ::roundTrip979)
        withCapture979(6, ::roundTrip979)
    }

    @Test fun currentCollectionIdentityRetiresAndCannotResurrect979() = runBlocking {
        withCapture979(4, ::roundTrip979)
    }

    @Test fun malformedKnownAndFutureReceiptBodiesCannotResurrect979() = runBlocking {
        for (version in listOf(4, 5, 6)) withCapture979(version) { b, original, capture ->
            val history = b.captures.history(capture.context) as LibraryCaptureHistoryRead.Ready
            val command = LibraryCaptureRetireCommand(UUID.randomUUID(), capture, history.authority)
            assertEquals(LibraryCaptureRetireResult.Retired(capture.operationId), b.captures.retire(command))
            val payload = retirementPayload979(b, capture.operationId)
            val fields = payload.split('\n')
            assertEquals(6, fields.size)
            val body = Base64.getDecoder().decode(fields[3])
            val revision = b.store.snapshot().revision
            val malformed = if (version == 4) malformed979(body) else listOf(
                body.copyOf(body.size - 1), body + byteArrayOf(0),
                body.copyOf().also { ByteBuffer.wrap(it).putInt(0, 7) })
            for (bad in malformed) {
                val altered = fields.toMutableList().apply {
                    this[3] = Base64.getEncoder().encodeToString(bad)
                    this[4] = hash979(this[3])
                }.joinToString("\n")
                try {
                    replacePayload979(b, capture.operationId, command.operationId, altered)
                    assertEquals(LibraryCaptureRetireResult.Unknown(command.operationId),
                        b.captures.resolveRetire(command))
                    assertEquals(LibraryCaptureResult.Unknown(original.operationId), b.captures.capture(original))
                    assertEquals(revision, b.store.snapshot().revision)
                    b.store.assetTransaction { assertNull(LibraryCaptureRows.captured(this, capture.operationId)) }
                } finally { replacePayload979(b, capture.operationId, command.operationId, payload) }
            }
            assertEquals(LibraryCaptureRetireResult.Retired(capture.operationId), b.captures.resolveRetire(command))
        }
    }

    @Test fun scrapeReferenceProtectsCaptureUntilExplicitJobForget979() = runBlocking {
        withScrape970(0) { b, capture, jobs, record ->
            val history = b.captures.history(capture.context) as LibraryCaptureHistoryRead.Ready
            val command = LibraryCaptureRetireCommand(UUID.randomUUID(), capture, history.authority)
            assertEquals(LibraryCaptureRetireResult.Referenced, b.captures.retire(command))
            val ended = (jobs.cancel(UUID.randomUUID(), record) as ScrapeRunRead.Recorded).record
            val stopped = b.captures.history(capture.context) as LibraryCaptureHistoryRead.Ready
            assertEquals(LibraryCaptureRetireResult.Referenced, b.captures.retire(
                LibraryCaptureRetireCommand(UUID.randomUUID(), capture, stopped.authority)))
            assertTrue(jobs.forget(UUID.randomUUID(), ended) is ScrapeRunRead.Forgotten)
            val fresh = b.captures.history(capture.context) as LibraryCaptureHistoryRead.Ready
            val forget = LibraryCaptureRetireCommand(UUID.randomUUID(), capture, fresh.authority)
            assertEquals(LibraryCaptureRetireResult.Retired(capture.operationId), b.captures.retire(forget))
            assertEquals(LibraryCaptureRetireResult.Retired(capture.operationId), b.captures.resolveRetire(forget))
            assertEquals(1, b.games().size)
        }
    }
}

private suspend fun withCapture979(version: Int,
    test: suspend (LibraryBulkFixture, LibraryCaptureCommand, LibraryCapturedSnapshot) -> Unit) {
    withBulkLibrary(if (version == 6) 0 else 1) { b ->
        val collection = if (version in setOf(2, 4)) collection979(b) else null
        val games = b.games()
        val parsed = if (version == 6) SearchQuery(SearchIntent.Find,
            SearchMatcher.titleKey(checkNotNull(games.single().title)), emptySet(), emptySet(), "") else null
        val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
            LibraryGameQuery.Order.Title, parsed, collection).let { if (version >= 5) it.forUnified() else it }
        if (version >= 5) assertTrue(UnifiedLibraryPublicationProgress.forStore(b.store, "en-US").publish()
            is UnifiedLibraryPublication.Published)
        val owner = query.context(UUID.randomUUID())
        val draft = b.select(if (collection == null) b.games() else b.games().take(1), owner)
        val reader = LibraryBrowseCatalog.forTesting(b.store, "en-US")
        var shown = try { reader.platforms(query.scope, null, collection) as LibraryPlatformRead.Ready }
            finally { reader.close() }
        if (version in setOf(1, 2)) {
            assertEquals(0L, shown.change.aliasClock)
            shown = shown.copy(authority = shown.authority.copy(aliasClock = null))
        }
        val command = when (version) {
            6 -> LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.AllMatches,
                b.matches(unified979(b), games, checkNotNull(parsed).title))
            5 -> LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.Selected,
                unified979(b), draft.selectedCount)
            else -> LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.Selected, shown,
                draft.selectedCount)
        }
        assertEquals(version, ByteBuffer.wrap(Base64.getDecoder().decode(command.identity())).int)
        test(b, command, b.sealed(command))
    }
}

/** Read and present the new actual view after capture bookkeeping; never rebind a hidden latest pin. */
private suspend fun unified979(b: LibraryBulkFixture): UnifiedLibrarySummary {
    val catalog = UnifiedLibraryCatalog.forStore(b.store, "en-US")
    return try { (catalog.first() as UnifiedLibraryView.Page).summary } finally { catalog.close() }
}

private suspend fun collection979(b: LibraryBulkFixture): LibraryCollectionSelector {
    val meta = b.store.snapshot()
    val id = UUID.randomUUID()
    val collections = LibraryCollections.forTesting(b.store)
    assertTrue(collections.execute(CollectionCommand(meta.generation, meta.epoch, UUID.randomUUID(), id,
        CollectionAction.CREATE, 0, 1000, name = "Receipt979", position = 0)) is CollectionWrite.Durable)
    val game = b.games().first()
    assertTrue(collections.execute(CollectionCommand(meta.generation, meta.epoch, UUID.randomUUID(), id,
        CollectionAction.MEMBER, 0, 1000, gameId = game.gameId, identityLinkRevision = game.identityLinkRevision,
        present = true)) is CollectionWrite.Durable)
    return LibraryCollectionSelector(id)
}

private suspend fun roundTrip979(b: LibraryBulkFixture, original: LibraryCaptureCommand,
    capture: LibraryCapturedSnapshot) {
    val repeated = when {
        original.unified == null -> original.copy(operationId = UUID.randomUUID())
        original.matches != null -> LibraryCaptureCommand(UUID.randomUUID(), original.expected, original.query,
            original.mode, b.matches(unified979(b), b.games(), checkNotNull(b.games().single().title)))
        else -> LibraryCaptureCommand(UUID.randomUUID(), original.expected, original.query, original.mode,
            unified979(b), original.matchCount)
    }
    val retained = b.sealed(repeated)
    val games = b.games()
    b.userFavorite(games.first(), true)
    val draft = b.selections.read(capture.context)
    val history = b.captures.history(capture.context) as LibraryCaptureHistoryRead.Ready
    val command = LibraryCaptureRetireCommand(UUID.randomUUID(), capture, history.authority)
    val revision = b.store.snapshot().revision
    val result = b.captures.retire(command)
    if (result !is LibraryCaptureRetireResult.Retired) {
        assertEquals(revision, b.store.snapshot().revision)
        assertEquals(capture.capturedCount, b.targets(capture).size.toLong())
        b.store.assetTransaction { assertEquals(capture, LibraryCaptureRows.captured(this, capture.operationId)) }
    }
    assertEquals(LibraryCaptureRetireResult.Retired(capture.operationId), result)
    val after = b.store.snapshot().revision
    assertEquals(result, b.captures.retire(command))
    assertEquals(result, b.captures.resolveRetire(command))
    assertEquals(LibraryCaptureResult.Retired(original.operationId), b.captures.capture(original))
    assertEquals(after, b.store.snapshot().revision)
    assertEquals(listOf(retained), (b.captures.history(capture.context) as LibraryCaptureHistoryRead.Ready).captures)
    assertEquals(draft, b.selections.read(capture.context))
    assertEquals(1L, b.favoriteCount())
    assertEquals(games.map { it.gameId }.toSet(), b.games().map { it.gameId }.toSet())
}

private suspend fun retirementPayload979(b: LibraryBulkFixture, id: UUID): String = b.store.assetTransaction {
    usePrepared("SELECT digest FROM operation_receipt WHERE operationId=?") {
        it.bindText(1, id.toString()); check(it.step()); it.getText(0)
    }
}

private suspend fun replacePayload979(b: LibraryBulkFixture, capture: UUID, operation: UUID, payload: String) {
    b.store.assetTransaction {
        usePrepared("UPDATE operation_receipt SET digest=? WHERE operationId IN (?,?)") {
            it.bindText(1, payload); it.bindText(2, capture.toString()); it.bindText(3, operation.toString()); it.step()
        }
    }
}

private fun hash979(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

/** Independent byte faults in the known v4 suffix; recomputed outer hashes reach the actual body validator. */
private fun malformed979(body: ByteArray): List<ByteArray> = listOf(
    body.copyOf().also { ByteBuffer.wrap(it).putInt(0, 0) },
    body.copyOf().also { ByteBuffer.wrap(it).putInt(0, 5) },
    body.copyOf(body.size - 1), body + byteArrayOf(0),
    body.copyOf().also { ByteBuffer.wrap(it).putLong(it.size - 8, -1) },
    body.copyOf().also { ByteBuffer.wrap(it).putLong(it.size - 70, 0) },
    body.copyOf().also { ByteBuffer.wrap(it).putLong(it.size - 70, Long.MAX_VALUE) },
    body.copyOf().also { ByteBuffer.wrap(it).putLong(it.size - 24, -1) },
    body.copyOf().also { ByteBuffer.wrap(it).putLong(it.size - 16, 0) },
    body.copyOf().also { it[it.size - 60] = 'z'.code.toByte() },
    body.copyOf().also { val at = it.size - 106; it[at] = if (it[at] == '0'.code.toByte()) '1'.code.toByte()
        else '0'.code.toByte() })
