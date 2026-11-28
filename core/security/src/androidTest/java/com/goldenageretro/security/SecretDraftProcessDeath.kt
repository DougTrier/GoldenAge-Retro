/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.os.Process
import com.goldenageretro.security.DraftDeathFixture.absent
import com.goldenageretro.security.DraftDeathFixture.assertDiscarded
import com.goldenageretro.security.DraftDeathFixture.digest
import com.goldenageretro.security.DraftDeathFixture.durable
import com.goldenageretro.security.DraftDeathFixture.id
import com.goldenageretro.security.DraftDeathFixture.inFlight
import com.goldenageretro.security.DraftDeathFixture.read
import com.goldenageretro.security.DraftDeathFixture.request
import com.goldenageretro.security.DraftDeathFixture.save
import com.goldenageretro.security.DraftDeathFixture.saveAgain
import com.goldenageretro.security.DraftDeathFixture.staged
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*

/**
 * Actual process termination inside discarding a saved draft and inside saving it again
 * (IMP-17.01, baseline 528), then fresh-process recovery through the same public calls.
 *
 * Whatever the cut, the fresh process finds exactly the last committed state. The old text is
 * whole until the fence commits and never released after it; the new text is absent until its
 * stage commits — reported unsaved, never half-kept — and whole after; one draft never holds two
 * staged generations; a neighbouring draft is untouched. An exact retry then finishes exactly
 * once, or, where the save cannot be finished, an explicit abandonment rolls it back exactly once.
 */
internal class SecretDraftProcessDeath(private val trace: (String) -> Unit) {
    suspend fun run(request: JournalDeathRequest) {
        val f = VaultJournalFixture(request.session, create = request.phase == "kill")
        if (request.phase == "kill") kill(f, request) else {
            verify(f, request)
            f.close() // Only verified fresh-process recovery authorizes this exact synthetic cleanup.
        }
    }

    private class Ids(session: UUID) {
        val draft = id(session, "draft"); val first = id(session, "first"); val second = id(session, "second")
        val neighbour = id(session, "neighbour"); val neighbourSave = id(session, "neighbour-save")
        val later = id(session, "later"); val stale = id(session, "stale")
    }

    private fun discard(request: JournalDeathRequest) = request.cut.startsWith(DISCARD)
    private fun step(request: JournalDeathRequest) = request.cut.removePrefix(if (discard(request)) DISCARD else RESTAGE)

    private suspend fun kill(f: VaultJournalFixture, request: JournalDeathRequest) {
        val ids = Ids(request.session)
        val journal = success(f.open())
        save(f, ids.draft, ids.first, OLD)
        save(f, ids.neighbour, ids.neighbourSave, NEIGHBOUR)
        val step = step(request)
        var policy: VaultWriterPolicy? = null
        fun terminate() {
            val actual = checkNotNull(policy)
            check(actual.synchronous == 2L && actual.foreignKeys == 1L && actual.journal == "wal")
            val marker = JSONObject().put("format", 1).put("session", request.session.toString()).put("cut", request.cut)
                .put("pid", Process.myPid()).put("synchronous", actual.synchronous).put("foreignKeys", actual.foreignKeys)
                .put("journal", actual.journal).put("durable", digest(durable(f)))
            DraftDeathFixture.writeMarker(File(f.sandbox, MARKER), marker)
            trace("CUT_REACHED session=${request.session} cut=${request.cut} pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        VaultJournalProbe.callback = { reached, observed ->
            if (reached == VaultJournalStep.WriterQualified) policy = checkNotNull(observed)
            if (reached.name == step) terminate()
        }
        VaultFileProbe.callback = { reached -> if (reached.name == step) terminate() }
        if (discard(request)) success(journal.discardSecretDraft(ids.draft, ids.first))
        else success(saveAgain(f, ids.draft, ids.first, ids.second, NEWER))
        if (step == "AfterReply" || step == "AfterStagedReply") terminate()
        error("Draft boundary not reached: ${request.cut}")
    }

    private suspend fun verify(f: VaultJournalFixture, request: JournalDeathRequest) {
        val ids = Ids(request.session)
        val marker = DraftDeathFixture.readMarker(File(f.sandbox, MARKER))
        DraftDeathFixture.checkMarker(marker, request)
        assertEquals("a fresh process finds exactly the last committed state", marker.getString("durable"), digest(durable(f)))
        var journal = success(f.open())
        val step = step(request)
        val current = if (discard(request)) recoverDiscard(f, journal, ids, step) else recoverSaveAgain(f, journal, ids, step)

        // Across a restart nothing discarded comes back, the kept text is whole and the neighbour is untouched.
        f.closeOwner()
        journal = success(f.open())
        if (current == null) absent(journal, ids.draft) else assertArrayEquals(NEWER, read(journal, ids.draft))
        assertArrayEquals(NEIGHBOUR, read(journal, ids.neighbour)); assertEquals(1L, staged(f, ids.neighbour))

        // A late decision made against the first save never removes what came after it.
        val kept = current ?: ids.later.also { save(f, ids.draft, it, NEWER) }
        failure(VaultJournalFailure.Conflict, journal.discardSecretDraft(ids.draft, ids.first))
        DraftDeathFixture.request(f, ids.draft, ids.stale, STALE).use {
            failure(VaultJournalFailure.Conflict, journal.restageSecretDraft(ids.first, it))
        }
        assertArrayEquals(NEWER, read(journal, ids.draft)); assertEquals(1L, staged(f, ids.draft))
        success(journal.discardSecretDraft(ids.draft, kept)); absent(journal, ids.draft)
        assertArrayEquals(NEIGHBOUR, read(journal, ids.neighbour))
        f.closeOwner()
        trace("RECOVERED session=${request.session} cut=${request.cut} killedPid=${marker.getInt("pid")} freshPid=${Process.myPid()} " +
            "exactDurableState=true neverResurrected=true oneGenerationPerDraft=true neighbourKept=true exactlyOnce=true")
    }

    /** Returns the save that is current afterwards, or null when the draft is now absent. */
    private suspend fun recoverDiscard(f: VaultJournalFixture, journal: VaultJournal, ids: Ids, step: String): UUID? {
        // Only a kill inside the fence transaction leaves the text; once fenced it is never released again.
        if (step == "BeforeAbandonFenceCommit") assertArrayEquals(OLD, read(journal, ids.draft)) else absent(journal, ids.draft)
        assertEquals("an unfinished discard is work in flight", if (step in unfinishedDiscard) 1L else 0L, inFlight(f))
        success(journal.discardSecretDraft(ids.draft, ids.first))
        assertDiscarded(f, ids.first); absent(journal, ids.draft)
        assertEquals(0L, staged(f, ids.draft)); assertEquals(0L, inFlight(f))
        val revision = success(journal.status()).revision
        success(journal.discardSecretDraft(ids.draft, ids.first))
        assertEquals("a repeated discard changes nothing", revision, success(journal.status()).revision)
        return null
    }

    /** Returns the save that is current afterwards. */
    private suspend fun recoverSaveAgain(f: VaultJournalFixture, journal: VaultJournal, ids: Ids, step: String): UUID {
        when (step) {
            "BeforeAbandonFenceCommit" -> assertArrayEquals("the old text is whole until the fence commits", OLD, read(journal, ids.draft))
            "StageCommitted", "AfterStagedReply" -> assertArrayEquals("the new text is whole once its stage commits", NEWER, read(journal, ids.draft))
            else -> absent(journal, ids.draft) // Unsaved, never either text half-kept.
        }
        assertTrue("one draft never holds two staged generations", staged(f, ids.draft) <= 1)
        assertEquals("unfinished work is in flight, a saved draft is not",
            if (step in unfinishedDiscard || step in unfinishedStage) 1L else 0L, inFlight(f))
        val retry = saveAgain(f, ids.draft, ids.first, ids.second, NEWER)
        val current = if (step == "OperationReserved" || step == "PendingCreated" || step == "PartialWritten") {
            // The reserved save cannot be finished: its key was never created, or its record is partial.
            // It is abandoned explicitly, exactly once, never by inference, and the text is saved anew.
            failure(if (step == "OperationReserved") VaultJournalFailure.ReauthenticationRequired
                else VaultJournalFailure.RecoveryRequired, retry)
            request(f, ids.draft, ids.second, NEWER).use { success(journal.abandonReservation(it)) }
            val revision = success(journal.status()).revision
            request(f, ids.draft, ids.second, NEWER).use { success(journal.abandonReservation(it)) }
            assertEquals("a repeated abandonment changes nothing", revision, success(journal.status()).revision)
            assertDiscarded(f, ids.second); absent(journal, ids.draft)
            failure(VaultJournalFailure.Revoked, saveAgain(f, ids.draft, ids.first, ids.second, NEWER))
            save(f, ids.draft, ids.later, NEWER)
            ids.later
        } else {
            success(retry)
            val revision = success(journal.status()).revision
            success(saveAgain(f, ids.draft, ids.first, ids.second, NEWER))
            assertEquals("an exact retry of a finished save only revalidates it", revision, success(journal.status()).revision)
            ids.second
        }
        assertArrayEquals(NEWER, read(journal, ids.draft)); assertEquals(1L, staged(f, ids.draft))
        assertDiscarded(f, ids.first); assertEquals(0L, inFlight(f))
        return current
    }

    companion object {
        private const val DISCARD = "DraftDiscard"
        private const val RESTAGE = "DraftRestage"
        private const val MARKER = "draft-death.json"
        private val OLD = "draft text before the cut".toByteArray()
        private val NEWER = "draft text saved again".toByteArray()
        private val NEIGHBOUR = "a neighbouring draft".toByteArray()
        private val STALE = "a late decision".toByteArray()

        /** The discard's durable boundaries: its fence, then the shared receipted cleanup and its file steps. */
        private val discardSteps = listOf("BeforeAbandonFenceCommit", "AbandonFenced", "AbandonKeyDeleted",
            "RevokedPayloadRemoved", "RevokedBundleRemoved", "RevokedCleanupSynced", "AbandonFilesRemoved",
            "BeforeAbandonCommit", "AbandonCommitted")

        /** The new save's durable boundaries: reservation, key, record file publication, stage commit. */
        private val stageSteps = listOf("BeforeReservationCommit", "OperationReserved", "GenerationKeyCreated",
            "PendingCreated", "PartialWritten", "FileSynced", "Renamed", "PublicationSynced", "RecordPublished",
            "BeforeStageCommit", "StageCommitted")

        private val unfinishedDiscard = discardSteps.subList(1, 8).toSet()
        private val unfinishedStage = stageSteps.subList(1, 10).toSet()

        val cuts: Set<String> = (discardSteps + "AfterReply").map { "$DISCARD$it" }.toSet() +
            (discardSteps + stageSteps + "AfterStagedReply").map { "$RESTAGE$it" }
    }
}
