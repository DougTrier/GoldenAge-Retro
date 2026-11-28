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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline452 Task1 (INV-47/89–96/157/159): every ordinary source-removal path deletes the stored ScreenScraper rows
 * AND their members, proved by raw typed COUNT(*) on the same store, never by a reader's absence. Observations and
 * user choices are written only through the public control/source/user/provider writers on the existing published
 * synthetic Flow library; no raw SQL writes, network, vault key or personal namespace. Expected counts and IDs are
 * literals fixed here from the numeric seed (2884→racing, 2913→golf per the accepted 434 tests), not from production
 * output. A reader concealing rows that still exist must make these tests fail.
 */
@RunWith(AndroidJUnit4::class)
class SourceGenreRemovalTest {
    /** The accepted concrete ScreenScraper provider ID as an independent literal. */
    private val providerText = "e68c570c-302f-418c-b30a-26c54b9d327f"

    /** Known seed: game A {2884,2913} → 2 members, game B {2884} → 1 member; two source rows, three members. */
    private val seededCounts = RawSourceCounts(rows = 2, members = 3, allRows = 2, allMembers = 3)
    private val removedCounts = RawSourceCounts(rows = 0, members = 0, allRows = 0, allMembers = 0)

    /** Raw rows/members for the exact provider and over the whole table, read inside one store transaction. */
    private data class RawSourceCounts(val rows: Long, val members: Long, val allRows: Long, val allMembers: Long)

    private suspend fun DurableStore.rawCounts(): RawSourceCounts = assetTransaction {
        suspend fun count(sql: String, provider: String?): Long = usePrepared(sql) {
            if (provider != null) it.bindText(1, provider)
            check(it.step()); it.getLong(0)
        }
        RawSourceCounts(
            count("SELECT COUNT(*) FROM source_game_genre WHERE providerId=?", providerText),
            count("SELECT COUNT(*) FROM source_game_genre_member WHERE providerId=?", providerText),
            count("SELECT COUNT(*) FROM source_game_genre", null),
            count("SELECT COUNT(*) FROM source_game_genre_member", null))
    }

    /** The single raw marker row as stored: (row count, revision). */
    private suspend fun DurableStore.rawMarker(): Pair<Long, Long> = assetTransaction {
        val rows = usePrepared("SELECT COUNT(*) FROM source_genre_meta") { check(it.step()); it.getLong(0) }
        val revision = usePrepared("SELECT revision FROM source_genre_meta WHERE id=1") { check(it.step()); it.getLong(0) }
        rows to revision
    }

    /** Everything that existed before removal and must be judged after it. */
    private class Seeded(val a: FlowGame, val b: FlowGame, val c: FlowGame, val late: SourceGenreRequest,
        val state: SourceGenreState, val userRows: Map<UUID, List<Any?>>, val userRaw: Map<UUID, List<String>>,
        val userReads: Map<UUID, UserGenreRead>)

    private fun Seeded.users() = listOf(a, b, c)

    private suspend fun SourceGameGenres.visible(game: FlowGame): Set<String>? =
        flowShaped<SourceGenreRead.Ready>(read(game.id, game.link)).observation?.genreIds?.toSet()

    /**
     * Opt in (after any provider configuration the caller made), store the known source seed and two independent user
     * choices, then prove the positive raw counts and current visible observations before any removal.
     */
    private suspend fun FlowLibrary.seed(): Seeded {
        assertEquals("independent provider literal", providerText, SourceGameGenres.PROVIDER.toString())
        assertTrue("fixture prerequisite: three published games, got ${games.size}", games.size >= 3)
        val (a, b, c) = games
        effectiveEnable(store)
        effectiveSource(store, a, setOf(2884, 2913))
        effectiveSource(store, b, setOf(2884))
        val chosen = effectiveUser(store, a, listOf("puzzle"))
        val empty = effectiveUser(store, c, emptyList())
        assertEquals("positive known raw counts before removal", seededCounts, store.rawCounts())
        val source = SourceGameGenres(store)
        assertEquals(setOf("racing", "golf"), source.visible(a))
        assertEquals(setOf("racing"), source.visible(b))
        val scope = checkNotNull(source.scope(b.id, b.link)) { "a current scope for the late request" }
        val late = SourceGenreRequest(scope, UUID.randomUUID(), ScreenScraperGenreMap.map(setOf(2913)), 6_000)
        val all = listOf(a, b, c)
        val reads = all.associate { it.id to UserGameGenres.forTesting(store).read(it.id) }
        assertEquals(flowChoice(listOf("puzzle"), chosen, a.link), reads.getValue(a.id))
        assertEquals(flowChoice(emptyList(), empty, c.link), reads.getValue(c.id))
        assertEquals(UserGenreRead.Absent, reads.getValue(b.id))
        return Seeded(a, b, c, late, source.state(), all.associate { it.id to flowRows(store, it.id) },
            all.associate { it.id to flowRaw(store, it.id) }, reads)
    }

    /**
     * After a committed removal: zero raw rows and members, unchanged user rows/choices, refused late original scope
     * that writes nothing, advanced marker agreeing with the raw row, and no longer authorized. [reauthorized] is the
     * changed-reference path only: a compatible replacement reference is authorized again, but at a new epoch.
     */
    private suspend fun FlowLibrary.assertRemoved(seeded: Seeded, desiredEnabled: Boolean,
        reauthorized: Boolean = false) {
        assertEquals("zero source rows AND zero cascaded members", removedCounts, store.rawCounts())
        for (game in seeded.users()) {
            assertEquals("user rows byte-for-byte", seeded.userRaw.getValue(game.id), flowRaw(store, game.id))
            assertEquals("user rows and receipts", seeded.userRows.getValue(game.id), flowRows(store, game.id))
            assertEquals("user choice", seeded.userReads.getValue(game.id),
                UserGameGenres.forTesting(store).read(game.id))
        }
        val source = SourceGameGenres(store)
        val state = source.state()
        assertEquals("current authorization", reauthorized, state.authorized)
        assertEquals("desired preference", desiredEnabled, state.enabled)
        assertTrue(state.sourceEpoch > seeded.state.sourceEpoch)
        assertTrue(state.sourceRevision > seeded.state.sourceRevision)
        assertEquals("one marker row matching current state", 1L to state.sourceRevision, store.rawMarker())
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.SOURCE_CHANGED), source.set(seeded.late))
        val fresh = source.scope(seeded.b.id, seeded.b.link)
        if (reauthorized) assertTrue("only a new-epoch scope", checkNotNull(fresh).sourceEpoch > seeded.late.scope.sourceEpoch)
        else assertNull(fresh)
        assertEquals("a refused late scope writes nothing", removedCounts, store.rawCounts())
        assertEquals(setOf("puzzle"), flowShaped<GenreProvenance.Resolution.Resolved>(
            effectiveResolution(store, seeded.a)).genreIds)
    }

    /** Synthetic ordinary configuration at [origin]; the reference is an opaque random handle, never a vault key. */
    private suspend fun DurableStore.removalConnection(origin: String, reference: ProviderCredentialReference?) {
        val before = provider(SourceGameGenres.PROVIDER)
        val config = checkNotNull(ProviderConnection.create(SourceGameGenres.PROVIDER, "ScreenScraper", true, origin,
            ProviderNetworkScope.PublicInternet, ProviderAuthentication.Basic))
        assertTrue(changeProvider(ProviderCommand(before.status.generation, before.status.epoch, UUID.randomUUID(),
            before.record?.revision ?: 0, ProviderMutation.Put(config, reference))) is ProviderResult.Durable)
    }

    @Test fun turningOffDeletesRawRowsAndMembersAndKeepsUserChoices() = withFlowLibrary(extra = 3) {
        val seeded = seed()
        assertTrue(effectivePreference(store, false) is SourceGenreWrite.Durable)
        assertRemoved(seeded, desiredEnabled = false)
    }

    @Test fun exactCredentialClearDeletesRawRowsAndMembersAndKeepsTheDesiredPreference() = withFlowLibrary(extra = 3) {
        val reference = checkNotNull(effectiveConnection(store))
        val seeded = seed()
        effectiveSignOut(store, reference)
        assertRemoved(seeded, desiredEnabled = true)
        assertNull(store.provider(SourceGameGenres.PROVIDER).record?.reference)
        assertEquals(ProviderReferenceClear.NotCurrent, store.clearProviderReference(SourceGameGenres.PROVIDER, reference))
    }

    @Test fun providerDisableDeletesRawRowsAndMembers() = withFlowLibrary(extra = 3) {
        val reference = checkNotNull(effectiveConnection(store))
        val seeded = seed()
        effectiveConnection(store, enabled = false, reference = reference)
        assertRemoved(seeded, desiredEnabled = true)
        assertFalse(SourceGameGenres(store).state().canEnable)
    }

    /**
     * Authenticated case: Remove is refused while a reference exists, and every route to reference absence already
     * revokes; so the positive rows are proved before the clear, and Remove must keep them at zero, advance the marker
     * again and leave a remembered provider that cannot become a first-use guest. No legal Remove can take positive
     * rows to zero: ProviderCommand.digest admits Remove only with expectedRevision > 0 (an existing row), and Remove
     * is refused while that row still holds a reference, whose clearing already revokes. The absent-row Remove is a
     * refused negative, see [absentProviderRemoveIsInvalidAndChangesNothing].
     */
    @Test fun providerRemoveAfterSignOutKeepsZeroRowsAndCannotReenable() = withFlowLibrary(extra = 3) {
        val reference = checkNotNull(effectiveConnection(store))
        val seeded = seed()
        val present = store.provider(SourceGameGenres.PROVIDER)
        assertEquals(ProviderResult.ReferencePresent, store.changeProvider(ProviderCommand(present.status.generation,
            present.status.epoch, UUID.randomUUID(), checkNotNull(present.record).revision,
            ProviderMutation.Remove(SourceGameGenres.PROVIDER))))
        assertEquals("a refused Remove keeps the known rows", seededCounts, store.rawCounts())
        effectiveSignOut(store, reference)
        assertEquals(removedCounts, store.rawCounts())
        val cleared = SourceGameGenres(store).state()
        val before = store.provider(SourceGameGenres.PROVIDER)
        assertTrue(store.changeProvider(ProviderCommand(before.status.generation, before.status.epoch, UUID.randomUUID(),
            checkNotNull(before.record).revision, ProviderMutation.Remove(SourceGameGenres.PROVIDER)))
            is ProviderResult.Durable)
        assertNull(store.provider(SourceGameGenres.PROVIDER).record)
        assertRemoved(seeded, desiredEnabled = true)
        val removed = SourceGameGenres(store).state()
        assertTrue("Remove advances the marker again", removed.sourceRevision > cleared.sourceRevision)
        assertTrue(removed.everConfigured)
        assertFalse(removed.canEnable)
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.UNAUTHORIZED), effectivePreference(store, true))
        assertEquals(removedCounts, store.rawCounts())
    }

    /**
     * Refused negative, NOT a deletion case (Root C2). On the first-use guest path no provider row exists, so the only
     * possible Remove has expectedRevision 0; ProviderCommand.digest admits Remove only with expectedRevision > 0, so
     * the store must answer Invalid before any transaction. The known positive guest rows/members, source state and
     * marker, provider status/absence, visible observations, current scope and user rows/choices must all be unchanged.
     * Because nothing is revoked, this method cannot certify a revoke/removeObservations omission; it guards only that
     * an inadmissible Remove never mutates or conceals source data. No SQL write, invented provider or credential.
     */
    @Test fun absentProviderRemoveIsInvalidAndChangesNothing() = withFlowLibrary(extra = 3) {
        assertNull("guest precondition: no provider row", store.provider(SourceGameGenres.PROVIDER).record)
        val guest = SourceGameGenres(store).state()
        assertFalse("guest precondition: never configured", guest.everConfigured)
        assertTrue("guest precondition: first use may enable", guest.canEnable)
        val seeded = seed()
        assertNull("the guest seed made no provider row", store.provider(SourceGameGenres.PROVIDER).record)
        assertFalse("the guest seed stays never configured", seeded.state.everConfigured)
        assertTrue("guest observations are current", seeded.state.authorized)
        val marker = store.rawMarker()
        val before = store.provider(SourceGameGenres.PROVIDER)
        val result = store.changeProvider(ProviderCommand(before.status.generation, before.status.epoch, UUID.randomUUID(),
            0, ProviderMutation.Remove(SourceGameGenres.PROVIDER)))
        assertEquals("an absent-row Remove (expectedRevision 0) is inadmissible", ProviderResult.Invalid, result)
        val after = store.provider(SourceGameGenres.PROVIDER)
        assertNull("still no provider row", after.record)
        assertEquals("provider status unchanged", before.status, after.status)
        assertEquals("known positive raw rows and members unchanged", seededCounts, store.rawCounts())
        assertEquals("source marker unchanged", marker, store.rawMarker())
        val source = SourceGameGenres(store)
        val state = source.state()
        assertEquals("source epoch/revision/authorization unchanged", seeded.state, state)
        assertTrue(state.authorized)
        assertFalse(state.everConfigured)
        assertEquals(setOf("racing", "golf"), source.visible(seeded.a))
        assertEquals(setOf("racing"), source.visible(seeded.b))
        assertEquals("the current scope is unchanged", seeded.late.scope, source.scope(seeded.b.id, seeded.b.link))
        for (game in seeded.users()) {
            assertEquals("user rows byte-for-byte", seeded.userRaw.getValue(game.id), flowRaw(store, game.id))
            assertEquals("user rows and receipts", seeded.userRows.getValue(game.id), flowRows(store, game.id))
            assertEquals("user choice", seeded.userReads.getValue(game.id),
                UserGameGenres.forTesting(store).read(game.id))
        }
    }

    @Test fun changedReferenceThenChangedOriginEachDeleteRawRowsAndMembers() = withFlowLibrary(extra = 3) {
        checkNotNull(effectiveConnection(store))
        val seeded = seed()
        val replacement = ProviderCredentialReference(UUID.randomUUID(), UUID.randomUUID(), 1)
        store.removalConnection("https://api.screenscraper.fr", replacement)
        assertRemoved(seeded, desiredEnabled = true, reauthorized = true)
        // The new reference is compatible again only for a fresh scope; prove a second positive known observation.
        effectiveSource(store, seeded.b, setOf(2884))
        assertEquals(RawSourceCounts(rows = 1, members = 1, allRows = 1, allMembers = 1), store.rawCounts())
        val second = SourceGameGenres(store).state()
        store.removalConnection("https://example.com", null)
        assertEquals("network-origin change deletes rows AND members", removedCounts, store.rawCounts())
        val after = SourceGameGenres(store).state()
        assertFalse(after.authorized)
        assertTrue(after.sourceRevision > second.sourceRevision)
        assertEquals(1L to after.sourceRevision, store.rawMarker())
        for (game in seeded.users()) {
            assertEquals(seeded.userRaw.getValue(game.id), flowRaw(store, game.id))
        }
    }

    /**
     * Control: an unchanged desired preference, a label-only provider edit and an unrelated provider's Put/Remove
     * are not removals; the known positive raw rows and members and the visible observation must survive.
     */
    @Test fun unchangedLabelAndUnrelatedProviderRetainKnownRawRows() = withFlowLibrary(extra = 3) {
        val reference = checkNotNull(effectiveConnection(store))
        val seeded = seed()
        val source = SourceGameGenres(store)
        assertTrue(effectivePreference(store, true) is SourceGenreWrite.Durable)
        assertEquals("repeated unchanged preference", seededCounts, store.rawCounts())
        effectiveConnection(store, label = "Synthetic relabel", reference = reference)
        assertEquals("label-only change", seededCounts, store.rawCounts())
        val relabeled = source.state()
        assertEquals(seeded.state.sourceEpoch, relabeled.sourceEpoch)
        assertEquals(seeded.state.sourceRevision, relabeled.sourceRevision)
        val unrelated = UUID.randomUUID()
        val config = checkNotNull(ProviderConnection.create(unrelated, "Synthetic other", true,
            "https://example.com", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Basic))
        val empty = store.provider(unrelated)
        assertTrue(store.changeProvider(ProviderCommand(empty.status.generation, empty.status.epoch, UUID.randomUUID(),
            0, ProviderMutation.Put(config, null))) is ProviderResult.Durable)
        val row = store.provider(unrelated)
        assertTrue(store.changeProvider(ProviderCommand(row.status.generation, row.status.epoch, UUID.randomUUID(),
            checkNotNull(row.record).revision, ProviderMutation.Remove(unrelated))) is ProviderResult.Durable)
        assertEquals("unrelated provider Put/Remove", seededCounts, store.rawCounts())
        assertEquals(relabeled, source.state())
        assertTrue(source.state().authorized)
        assertEquals(setOf("racing", "golf"), source.visible(seeded.a))
        assertEquals(setOf("racing"), source.visible(seeded.b))
        for (game in seeded.users()) assertEquals(seeded.userRaw.getValue(game.id), flowRaw(store, game.id))
    }

    /**
     * Exact replay/rollback: an aborted turn-off keeps the known rows; the same request committed with a lost reply
     * removes them; replaying that exact request returns the retained receipt and never resurrects or re-deletes.
     */
    @Test fun rolledBackOffKeepsRowsUntilTheCommittedRequestAndItsReplay() = withFlowLibrary(extra = 3) {
        val seeded = seed()
        val source = SourceGameGenres(store)
        val off = SourceGenreControl(seeded.state.generation, seeded.state.receiptEpoch, UUID.randomUUID(),
            seeded.state.sourceEpoch, seeded.state.providerRevision, false, 4_500)
        flowFailAt(TransactionStep.AfterRecordWrite, "452 off rollback")
        val aborted = runCatching { source.control(off) }.exceptionOrNull()
        flowResetProbe()
        assertEquals("452 off rollback", aborted?.message)
        assertEquals("rollback keeps the known rows", seededCounts, store.rawCounts())
        assertEquals(seeded.state, source.state())
        assertEquals(setOf("racing"), source.visible(seeded.b))
        flowFailAt(TransactionStep.AfterCommitBeforeReply, "452 off lost reply")
        val lost = runCatching { source.control(off) }.exceptionOrNull()
        flowResetProbe()
        assertEquals("452 off lost reply", lost?.message)
        assertEquals("the committed request removed the rows", removedCounts, store.rawCounts())
        val committed = source.state()
        val replay = source.control(off)
        assertTrue("exact replay is the historical receipt: $replay", replay is SourceGenreWrite.Durable)
        assertEquals(replay, source.control(off))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.OPERATION_REUSED),
            source.control(off.copy(enabled = true)))
        assertEquals(committed, source.state())
        assertRemoved(seeded, desiredEnabled = false)
    }

    @Test fun abortedCredentialClearKeepsRawRowsUntilACommittedClear() = withFlowLibrary(extra = 3) {
        val reference = checkNotNull(effectiveConnection(store))
        val seeded = seed()
        flowFailAt(TransactionStep.AfterRecordWrite, "452 clear rollback")
        val aborted = runCatching { store.clearProviderReference(SourceGameGenres.PROVIDER, reference) }.exceptionOrNull()
        flowResetProbe()
        assertEquals("452 clear rollback", aborted?.message)
        assertEquals("rollback keeps the known rows", seededCounts, store.rawCounts())
        assertEquals(reference, store.provider(SourceGameGenres.PROVIDER).record?.reference)
        assertEquals(seeded.state, SourceGameGenres(store).state())
        effectiveSignOut(store, reference)
        assertRemoved(seeded, desiredEnabled = true)
    }
}
