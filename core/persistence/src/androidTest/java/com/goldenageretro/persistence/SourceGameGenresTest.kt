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
import androidx.room.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** New434 contract over the existing real published synthetic store; no network, vault or personal namespace. */
@RunWith(AndroidJUnit4::class)
class SourceGameGenresTest {
    private suspend fun SourceGameGenres.preference(enabled: Boolean): SourceGenreControl {
        val before = state()
        return SourceGenreControl(before.generation, before.receiptEpoch, UUID.randomUUID(), before.sourceEpoch,
            before.providerRevision, enabled, 4_000)
    }

    private suspend fun SourceGameGenres.enable() {
        val result = control(preference(true))
        assertTrue("Explicit first-use source enable must durably commit: $result", result is SourceGenreWrite.Durable)
        assertTrue(state().authorized)
    }

    private suspend fun SourceGameGenres.offer(game: FlowGame, ids: Set<Int>): SourceGenreRequest {
        val scope = scope(game.id, game.link)
        assertTrue("Current published game gets a source-bound scope", scope != null)
        return SourceGenreRequest(checkNotNull(scope), UUID.randomUUID(), ScreenScraperGenreMap.map(ids), 5_000)
    }

    private suspend fun SourceGameGenres.observed(game: FlowGame): GenreProvenance.SourceGenres? {
        val found = read(game.id, game.link)
        assertTrue("Source read is structurally available", found is SourceGenreRead.Ready)
        return (found as SourceGenreRead.Ready).observation
    }

    @Test fun aNewSourceIsDisabledAndDoesNotGuessGenres() = withFlowLibrary {
        val source = SourceGameGenres(store)
        assertFalse(source.state().enabled)
        assertFalse(source.state().authorized)
        assertNull(source.scope(games.first().id, games.first().link))
        assertNull(source.observed(games.first()))
    }

    @Test fun explicitFirstUseStoresMappedGenresWithExactProvenance() = withFlowLibrary {
        val source = SourceGameGenres(store)
        val game = games.first()
        source.enable()
        val request = source.offer(game, setOf(2884))
        assertTrue(source.set(request) is SourceGenreWrite.Durable)
        val actual = source.observed(game)
        assertTrue(actual != null)
        assertEquals(setOf("racing"), checkNotNull(actual).genreIds.toSet())
        assertEquals(game.id.toString(), actual.gameId)
        assertEquals("screenscraper", actual.sourceId)
        assertEquals(request.scope.sourceEpoch, actual.epoch)
        assertEquals(5_000L, actual.atMillis)
    }

    @Test fun anExplicitEmptyObservationIsStoredSeparatelyFromAbsence() = withFlowLibrary {
        val source = SourceGameGenres(store)
        val game = games.first()
        source.enable()
        assertNull(source.observed(game))
        assertTrue(source.set(source.offer(game, emptySet())) is SourceGenreWrite.Durable)
        val actual = source.observed(game)
        assertTrue("Complete empty is a real observed set", actual != null)
        assertEquals(emptySet<String>(), checkNotNull(actual).genreIds.toSet())
    }

    @Test fun turningOffRemovesOnlySourceDataAndRejectsALateObservation() = withFlowLibrary {
        val source = SourceGameGenres(store)
        val game = games.first()
        source.enable()
        assertTrue(source.set(source.offer(game, setOf(2884))) is SourceGenreWrite.Durable)
        val late = source.offer(game, setOf(2913))
        val user = flowRequest(store, game, UUID.randomUUID(), 0, listOf("tennis"))
        flowDurable(store, user)
        val before = genres.read(game.id)
        assertTrue(source.control(source.preference(false)) is SourceGenreWrite.Durable)
        assertFalse(source.state().authorized)
        assertNull(source.observed(game))
        assertTrue(source.set(late) is SourceGenreWrite.Refused)
        assertNull(source.observed(game))
        assertEquals(before, genres.read(game.id))
    }

    @Test fun repeatingAnEnabledPreferencePreservesTheObservationAndEpoch() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        assertTrue(source.set(source.offer(games.first(), setOf(2884))) is SourceGenreWrite.Durable)
        val before = source.observed(games.first())
        val state = source.state()
        assertTrue(source.control(source.preference(true)) is SourceGenreWrite.Durable)
        assertEquals(state.sourceEpoch, source.state().sourceEpoch)
        assertEquals(state.sourceRevision, source.state().sourceRevision)
        assertEquals(before, source.observed(games.first()))
    }

    @Test fun aNewerObservationWinsWithoutOrderingByClockTime() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        val first = source.offer(games.first(), setOf(2884))
        val stale = source.offer(games.first(), setOf(2913))
        assertTrue(source.set(first) is SourceGenreWrite.Durable)
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.CONFLICT), source.set(stale))
        val next = source.offer(games.first(), setOf(2913)).copy(atMillis = 1)
        assertTrue(source.set(next) is SourceGenreWrite.Durable)
        assertEquals(setOf("golf"), source.observed(games.first())?.genreIds?.toSet())
        assertEquals(1L, source.observed(games.first())?.atMillis)
    }

    @Test fun exactRetryIsHistoricalAndChangedOperationCannotResurrectAfterOff() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        val command = source.offer(games.first(), setOf(2884))
        val accepted = source.set(command)
        assertTrue(accepted is SourceGenreWrite.Durable)
        assertTrue(source.control(source.preference(false)) is SourceGenreWrite.Durable)
        val before = source.state()
        assertEquals(accepted, source.set(command))
        assertEquals(accepted, source.receipt(command))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.OPERATION_REUSED),
            source.set(command.copy(atMillis = command.atMillis + 1)))
        assertEquals(before, source.state())
        assertNull(source.observed(games.first()))
        assertNull(source.scope(games.first().id, games.first().link))
    }

    @Test fun wrongGenerationLinkAndUnpublishedGameNeverAcquireMetadata() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        val command = source.offer(games.first(), setOf(2884))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.WRONG_GENERATION),
            source.set(command.copy(scope = command.scope.copy(generation = UUID.randomUUID()))))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.IDENTITY_CHANGED),
            source.set(command.copy(scope = command.scope.copy(identityLinkRevision = games.first().link + 1))))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.IDENTITY_CHANGED),
            source.set(command.copy(scope = command.scope.copy(gameId = UUID.randomUUID()))))
        store.assetTransaction { execSQL("DELETE FROM library_browse_entry WHERE gameId='${games.first().id}'") }
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.NOT_PUBLISHED), source.set(command))
        assertNull(source.scope(games.first().id, games.first().link))
        assertNull(source.observed(games.first()))
    }

    @Test fun absentRejectedAndUnmappedPayloadDoNotEraseAKnownObservation() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        assertTrue(source.set(source.offer(games.first(), setOf(2884))) is SourceGenreWrite.Durable)
        val before = source.observed(games.first())
        val command = source.offer(games.first(), emptySet())
        for ((observation, reason) in listOf(
            ScreenScraperGenreMap.Observation.Absent to SourceGenreWrite.Reason.ABSENT,
            ScreenScraperGenreMap.map(listOf(-1)) to SourceGenreWrite.Reason.INVALID,
            ScreenScraperGenreMap.map(listOf(Int.MAX_VALUE)) to SourceGenreWrite.Reason.UNMAPPED,
        )) {
            assertEquals(SourceGenreWrite.Refused(reason), source.set(command.copy(observation = observation)))
            assertEquals(before, source.observed(games.first()))
            assertNull(source.receipt(command.copy(observation = observation)))
        }
    }

    @Test fun mutableObservationIsCopiedBeforeWriterAdmission() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        val ids = mutableSetOf(2884)
        val genres = mutableSetOf("racing")
        val observation = ScreenScraperGenreMap.Observation.Complete(ScreenScraperGenreMap.VERSION,
            GenreWords.VERSION, ids, genres, emptySet())
        val command = source.offer(games.first(), emptySet()).copy(observation = observation)
        TransactionProbe.onStep = { step, _ -> if (step == TransactionStep.AfterPreconditions) {
            ids.clear(); ids.add(2913); genres.clear(); genres.add("golf")
        } }
        assertTrue(source.set(command) is SourceGenreWrite.Durable)
        flowResetProbe()
        assertEquals(setOf("racing"), source.observed(games.first())?.genreIds?.toSet())
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.OPERATION_REUSED), source.set(command))
    }

    /** Synthetic opaque references exercise ordinary metadata only, never vault-key availability. */
    private suspend fun DurableStore.connection(id: UUID = SourceGameGenres.PROVIDER,
        enabled: Boolean = true, label: String = "ScreenScraper", origin: String = "https://api.screenscraper.fr",
        reference: ProviderCredentialReference? = ProviderCredentialReference(UUID.randomUUID(), UUID.randomUUID(), 1)):
        ProviderCredentialReference? {
        val before = provider(id)
        val config = checkNotNull(ProviderConnection.create(id, label, enabled, origin,
            ProviderNetworkScope.PublicInternet, ProviderAuthentication.Basic))
        assertTrue(changeProvider(ProviderCommand(before.status.generation, before.status.epoch, UUID.randomUUID(),
            before.record?.revision ?: 0, ProviderMutation.Put(config, reference))) is ProviderResult.Durable)
        return reference
    }

    private suspend fun FlowLibrary.withConfiguredSource(): Pair<SourceGameGenres, ProviderCredentialReference> {
        val ref = checkNotNull(store.connection())
        val source = SourceGameGenres(store)
        source.enable()
        assertTrue(source.set(source.offer(games.first(), setOf(2884))) is SourceGenreWrite.Durable)
        return source to ref
    }

    @Test fun credentialClearRevokesLateImportsAndAdvancesTheIndependentMarker() = withFlowLibrary {
        val (source, ref) = withConfiguredSource()
        val user = flowRequest(store, games.first(), UUID.randomUUID(), 0, emptyList())
        flowDurable(store, user)
        val choice = genres.read(games.first().id)
        val late = source.offer(games.first(), setOf(2913))
        val state = source.state()
        val shared = store.snapshot().revision
        assertEquals(ProviderReferenceClear.Cleared, store.clearProviderReference(SourceGameGenres.PROVIDER, ref))
        assertEquals("Provider lane need not advance shared revision", shared, store.snapshot().revision)
        assertTrue(source.state().sourceRevision > state.sourceRevision)
        assertTrue(source.state().sourceEpoch > state.sourceEpoch)
        assertTrue(source.state().enabled)
        assertFalse(source.state().authorized)
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.SOURCE_CHANGED), source.set(late))
        assertNull(source.observed(games.first()))
        assertEquals(choice, genres.read(games.first().id))
        assertEquals(ProviderReferenceClear.NotCurrent, store.clearProviderReference(SourceGameGenres.PROVIDER, ref))
    }

    @Test fun disabledAndRemovedProviderCannotBecomeFirstUseGuestAgain() = withFlowLibrary {
        val (source, ref) = withConfiguredSource()
        val late = source.offer(games.first(), setOf(2913))
        store.connection(enabled = false, reference = ref)
        assertFalse(source.state().authorized)
        assertNull(source.observed(games.first()))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.SOURCE_CHANGED), source.set(late))
        assertEquals(ProviderReferenceClear.Cleared, store.clearProviderReference(SourceGameGenres.PROVIDER, ref))
        val before = store.provider(SourceGameGenres.PROVIDER)
        assertTrue(store.changeProvider(ProviderCommand(before.status.generation, before.status.epoch, UUID.randomUUID(),
            checkNotNull(before.record).revision, ProviderMutation.Remove(SourceGameGenres.PROVIDER))) is ProviderResult.Durable)
        assertNull(store.provider(SourceGameGenres.PROVIDER).record)
        assertTrue(source.state().everConfigured)
        assertFalse(source.state().canEnable)
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.UNAUTHORIZED), source.control(source.preference(true)))
        assertNull(source.scope(games.first().id, games.first().link))
    }

    @Test fun changedReferenceAndNetworkScopeRevokeOnlyTheSourceObservation() = withFlowLibrary {
        val (source, _) = withConfiguredSource()
        val late = source.offer(games.first(), setOf(2913))
        store.connection()
        assertNull(source.observed(games.first()))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.SOURCE_CHANGED), source.set(late))
        assertTrue(source.set(source.offer(games.first(), setOf(2913))) is SourceGenreWrite.Durable)
        store.connection(origin = "https://example.com", reference = null)
        assertFalse(source.state().authorized)
        assertNull(source.observed(games.first()))
    }

    @Test fun unrelatedProviderRemovalDoesNotInvalidateThisSourceScope() = withFlowLibrary {
        val (source, _) = withConfiguredSource()
        val command = source.offer(games.first(), setOf(2913))
        val before = source.state()
        val unrelated = UUID.randomUUID()
        store.connection(id = unrelated, reference = null)
        val row = store.provider(unrelated)
        assertTrue(store.changeProvider(ProviderCommand(row.status.generation, row.status.epoch, UUID.randomUUID(),
            checkNotNull(row.record).revision, ProviderMutation.Remove(unrelated))) is ProviderResult.Durable)
        assertEquals(before, source.state())
        assertTrue(source.set(command) is SourceGenreWrite.Durable)
        assertEquals(setOf("golf"), source.observed(games.first())?.genreIds?.toSet())
    }

    @Test fun labelChangePreservesDataButRefusesTheOldProviderRowRevision() = withFlowLibrary {
        val (source, ref) = withConfiguredSource()
        val command = source.offer(games.first(), setOf(2913))
        val before = source.observed(games.first())
        val state = source.state()
        store.connection(label = "My scraper", reference = ref)
        assertEquals(state.sourceEpoch, source.state().sourceEpoch)
        assertEquals(state.sourceRevision, source.state().sourceRevision)
        assertEquals(before, source.observed(games.first()))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.PROVIDER_CHANGED), source.set(command))
        assertTrue(source.set(source.offer(games.first(), setOf(2913))) is SourceGenreWrite.Durable)
    }

    @Test fun abortBeforeCommitRetainsThePreviousCompleteSetAndNoReceipt() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        assertTrue(source.set(source.offer(games.first(), setOf(2884))) is SourceGenreWrite.Durable)
        val before = source.observed(games.first())
        val state = source.state()
        val command = source.offer(games.first(), setOf(2913))
        flowFailAt(TransactionStep.AfterRecordWrite, "source434 abort")
        val failure = runCatching { source.set(command) }.exceptionOrNull()
        flowResetProbe()
        assertEquals("source434 abort", failure?.message)
        assertEquals(before, source.observed(games.first()))
        assertEquals(state, source.state())
        assertNull(source.receipt(command))
        assertTrue(source.set(command) is SourceGenreWrite.Durable)
    }

    @Test fun lostCommittedReplyCanBeInspectedAndRetriedWithoutASecondMutation() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        val command = source.offer(games.first(), setOf(2884))
        flowFailAt(TransactionStep.AfterCommitBeforeReply, "source434 lost reply")
        val failure = runCatching { source.set(command) }.exceptionOrNull()
        flowResetProbe()
        assertEquals("source434 lost reply", failure?.message)
        val before = source.state()
        val acknowledged = source.receipt(command)
        assertTrue(acknowledged != null)
        assertEquals(acknowledged, source.set(command))
        assertEquals(before, source.state())
        assertEquals(setOf("racing"), source.observed(games.first())?.genreIds?.toSet())
        assertNull(source.receipt(command.copy(atMillis = 9_000)))
    }

    @Test fun corruptRawMemberTypesCannotBeCoercedOrOverwritten() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        assertTrue(source.set(source.offer(games.first(), setOf(2884))) is SourceGenreWrite.Durable)
        val command = source.offer(games.first(), setOf(2913))
        store.assetTransaction { execSQL("UPDATE source_game_genre_member SET genreId=X'726163696e67'") }
        assertEquals(SourceGenreRead.Unreadable, source.read(games.first().id, games.first().link))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.UNREADABLE), source.set(command))
        store.assetTransaction { execSQL("UPDATE source_game_genre_member SET genreId='racing',sourceGenreId=2884.5") }
        assertEquals(SourceGenreRead.Unreadable, source.read(games.first().id, games.first().link))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.UNREADABLE), source.set(command))
    }

    @Test fun corruptRawMasterTypesCannotBecomeValidMetadata() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        assertTrue(source.set(source.offer(games.first(), setOf(2884))) is SourceGenreWrite.Durable)
        val command = source.offer(games.first(), setOf(2913))
        store.assetTransaction { execSQL("UPDATE source_game_genre SET sourceEpoch=X'31'") }
        assertEquals(SourceGenreRead.Unreadable, source.read(games.first().id, games.first().link))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.UNREADABLE), source.set(command))
    }

    @Test fun anExtraMarkerRowIsUnreadableRatherThanSilentlyIgnored() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        val command = source.offer(games.first(), setOf(2884))
        store.assetTransaction { execSQL("INSERT INTO source_genre_meta VALUES(2,0)") }
        assertEquals(SourceGenreRead.Unreadable, source.read(games.first().id, games.first().link))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.UNREADABLE), source.set(command))
        assertNull(source.receipt(command))
    }

    @Test fun exhaustedSourceEpochRefusesCredentialClearWithoutRemovingItsReference() = withFlowLibrary {
        val (source, ref) = withConfiguredSource()
        val before = store.provider(SourceGameGenres.PROVIDER)
        store.assetTransaction { execSQL("UPDATE source_genre_authority SET epoch=${Long.MAX_VALUE}") }
        assertEquals(ProviderReferenceClear.Capacity, store.clearProviderReference(SourceGameGenres.PROVIDER, ref))
        val after = store.provider(SourceGameGenres.PROVIDER)
        assertEquals(before.status, after.status)
        assertEquals(checkNotNull(before.record).revision, checkNotNull(after.record).revision)
        assertEquals(before.record.reference, after.record.reference)
        assertEquals(before.record.proof, after.record.proof)
        assertArrayEquals(before.record.configuration.encode(), after.record.configuration.encode())
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.CAPACITY), source.control(source.preference(false)))
        assertTrue(source.state().enabled)
    }

    @Test fun reenabledSourceCannotAcceptAnOldAuthorizedRequest() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        val command = source.offer(games.first(), setOf(2884))
        assertTrue(source.control(source.preference(false)) is SourceGenreWrite.Durable)
        source.enable()
        assertTrue(source.state().authorized)
        val before = source.state()
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.SOURCE_CHANGED), source.set(command))
        assertEquals(before, source.state())
        assertNull(source.observed(games.first()))
    }

    @Test fun authorityCapacityAlsoFencesOrdinaryProviderCreation() = withFlowLibrary {
        val source = SourceGameGenres(store)
        assertEquals(0L, source.state().sourceEpoch)
        store.assetTransaction {
            execSQL("UPDATE source_genre_meta SET revision=1")
            repeat(128) { i -> execSQL("INSERT INTO source_genre_authority VALUES('synthetic-$i','synthetic',0,1,1,1)") }
        }
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.CAPACITY), source.control(source.preference(true)))
        val before = store.provider(SourceGameGenres.PROVIDER)
        val config = checkNotNull(ProviderConnection.create(SourceGameGenres.PROVIDER, "ScreenScraper", true,
            "https://api.screenscraper.fr", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Basic))
        assertEquals(ProviderResult.Capacity, store.changeProvider(ProviderCommand(before.status.generation,
            before.status.epoch, UUID.randomUUID(), 0, ProviderMutation.Put(config, null))))
        assertEquals(before.status, store.provider(SourceGameGenres.PROVIDER).status)
        assertNull(store.provider(SourceGameGenres.PROVIDER).record)
        assertEquals(0L, source.state().sourceEpoch)
    }

    @Test fun abortedCredentialClearRetainsReferenceSourceEpochAndGenresTogether() = withFlowLibrary {
        val (source, ref) = withConfiguredSource()
        val before = source.observed(games.first())
        val state = source.state()
        flowFailAt(TransactionStep.AfterRecordWrite, "source434 clear abort")
        val failure = runCatching { store.clearProviderReference(SourceGameGenres.PROVIDER, ref) }.exceptionOrNull()
        flowResetProbe()
        assertEquals("source434 clear abort", failure?.message)
        assertEquals(ref, store.provider(SourceGameGenres.PROVIDER).record?.reference)
        assertEquals(state, source.state())
        assertEquals(before, source.observed(games.first()))
    }

    @Test fun anOversizeRawMemberSetIsUnreadableAndCannotBeReplaced() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        assertTrue(source.set(source.offer(games.first(), emptySet())) is SourceGenreWrite.Durable)
        val command = source.offer(games.first(), setOf(2884))
        store.assetTransaction {
            repeat(65) { i -> execSQL("INSERT INTO source_game_genre_member VALUES('${SourceGameGenres.PROVIDER}'," +
                "'${games.first().id}',${i + 1},'racing')") }
        }
        assertEquals(SourceGenreRead.Unreadable, source.read(games.first().id, games.first().link))
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.UNREADABLE), source.set(command))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM source_game_genre_member") { assertTrue(it.step()); assertEquals(65L, it.getLong(0)) }
        }
    }

    @Test fun userEmptyAndResetNeverRewriteSourceProvenance() = withFlowLibrary {
        val source = SourceGameGenres(store)
        source.enable()
        assertTrue(source.set(source.offer(games.first(), setOf(2884))) is SourceGenreWrite.Durable)
        val before = source.observed(games.first())
        val empty = flowDurable(store, flowRequest(store, games.first(), UUID.randomUUID(), 0, emptyList()))
        assertEquals(before, source.observed(games.first()))
        flowDurable(store, flowRequest(store, games.first(), UUID.randomUUID(), empty.revision, null))
        assertEquals(before, source.observed(games.first()))
    }

    @Test fun copiedSchema65MigrationRetainsAllOldRowsAndTheOriginalBytes() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = SourceGenreUpgradeFixture(context)
        try {
            fixture.seed()
            val bytes = fixture.source.readBytes()
            val fingerprint = DatabaseGenerations.fingerprint(fixture.source, 65)
            val before = providerUpgradeRows(fixture.source, "SELECT * FROM user_game_genre_member")
            assertEquals(listOf(listOf("00000000-0000-0000-0000-000000000042", "tennis")), before)
            val store = DurableStore.open(context, fixture.name)
            try { store.snapshot() } finally { store.close() }
            val active = DatabaseGenerations.activeFile(context, fixture.name)
            assertEquals(listOf(listOf("65")), providerUpgradeRows(fixture.source, "PRAGMA user_version"))
            assertEquals(
            listOf(listOf(DatabaseGenerations.VERSION.toString())),
            providerUpgradeRows(active, "PRAGMA user_version"),
        )
            assertArrayEquals(bytes, fixture.source.readBytes())
            assertEquals(fingerprint, DatabaseGenerations.fingerprint(active, 65))
            assertEquals(before, providerUpgradeRows(active, "SELECT * FROM user_game_genre_member"))
            for (table in sourceTables) {
                assertEquals(table, listOf(listOf("0")), providerUpgradeRows(active, "SELECT COUNT(*) FROM $table"))
            }
        } finally { fixture.clean() }
    }

    @Test fun freshAndCopiedSchema66HaveIdenticalSourceTablesAndIndexes() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = SourceGenreUpgradeFixture(context)
        val freshName = "persistence-test-source-schema-${UUID.randomUUID()}.db"
        try {
            fixture.seed()
            for (name in listOf(fixture.name, freshName)) {
                val store = DurableStore.open(context, name)
                try { store.snapshot() } finally { store.close() }
            }
            val migrated = DatabaseGenerations.activeFile(context, fixture.name)
            val fresh = DatabaseGenerations.activeFile(context, freshName)
            for (table in sourceTables) {
                val expected = sourceShape(fresh, table)
                assertTrue(table, expected.isNotEmpty())
                assertEquals(table, expected, sourceShape(migrated, table))
            }
            val old = GenerationFingerprintQueries.forVersion(65).entries.toList()
            val current = GenerationFingerprintQueries.forVersion(66).entries.toList()
            assertEquals(old, current.take(old.size))
            assertEquals(sourceTables, current.drop(old.size).map { it.key })
            assertEquals(64, DatabaseGenerations.fingerprint(fresh, 66).length)
        } finally { fixture.clean(); deleteTestDatabase(context, freshName) }
    }

    private val sourceTables = listOf("source_genre_meta", "source_genre_authority", "source_game_genre",
        "source_game_genre_member")

    private fun sourceShape(file: File, table: String): List<List<String?>> =
        listOf("PRAGMA table_info($table)", "PRAGMA foreign_key_list($table)", "PRAGMA index_list($table)")
            .flatMap { providerUpgradeRows(file, it) }
}
