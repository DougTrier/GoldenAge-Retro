/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Old scans are retired (INV-198, INV-284, INV-285; IMPLEMENTATION-BASELINE-76), and so are the descriptor batches of
 * finished, superseded scan actions (IMP-06.24; IMPLEMENTATION-BASELINE-501): real scans of the fixture folder, the real
 * store and the shipped rule.
 */
@RunWith(AndroidJUnit4::class)
class ScanRetirementTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }
    private val carried = AtomicInteger()

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private suspend fun scan(f: LibraryScanFixture, retire: Boolean, stopAt: Int = Int.MAX_VALUE, fresh: Boolean = false,
        descriptors: (suspend () -> LibraryDescriptorWork)? = null): LibraryScanStatus {
        val items = AtomicInteger()
        carried.set(0)
        return f.controller(preparation = {
            LibraryPreparationCoordinator.forTesting(LibraryPreparationProgress.forTesting(f.store, checkpoint = { _, label ->
                if (label == "carried") carried.incrementAndGet()
                if (label == "item" && items.incrementAndGet() >= stopAt) throw CancellationException("Stop")
            }), { SourceObservationDiscovery.forStore(f.store) }, single)
        }, publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true, retire = retire,
            factory = descriptors).also { last = it }.scanGames(fresh)
    }
    private var last: LibraryScanController? = null

    private suspend fun library(f: LibraryScanFixture, extra: Int = 70): LibraryScanStatus.Published {
        f.extraOrdinaryDocuments = extra
        f.flatFiles = (1..3).associate { "Game $it.gbc" to cartridge() }
        f.roots(1)
        return scan(f, retire = false) as LibraryScanStatus.Published
    }

    private suspend fun finished(f: LibraryScanFixture) = f.count("scan_generation", "state='complete_staged'")

    /** Which tables still name each finished scan, for a failure message. */
    private suspend fun holders(f: LibraryScanFixture): String = f.store.assetTransaction {
        val tables = listOf("scan_publication_receipt" to "generationId", "scan_admission_checkpoint" to "generationId",
            "descriptor_batch_root" to "generationId", "library_preparation" to "currentGenerationId",
            "library_preparation_item" to "generationId", "library_projection_root" to "generationId",
            "library_projection_input" to "generationId", "library_projection_entry" to "generationId",
            "library_browse_entry" to "sourceGenerationId", "reconciliation_outcome" to "generationId",
            "reconciliation_observed_root" to "generationId", "descriptor_reconciliation_provenance" to "generationId",
            "root_reconciliation_provenance" to "generationId")
        val parts = mutableListOf<String>()
        for ((t, c) in tables) parts += t + "=" +
            usePrepared("SELECT COUNT(DISTINCT u.$c) FROM $t u JOIN scan_generation g ON g.generationId=u.$c WHERE g.state='complete_staged'") { check(it.step()); it.getLong(0) }
        parts.joinToString() + ", live=" + usePrepared("SELECT COUNT(*) FROM scan_action_root a JOIN scan_generation g ON g.generationId=a.requestedGenerationId WHERE g.state='complete_staged' AND a.phase<>'completed'") { check(it.step()); it.getLong(0) }
    }

    /** What must never change: the published library, as the grid reads it, and a person's own choice. */
    private suspend fun kept(f: LibraryScanFixture) = listOf(
        f.count("library_projection_head"), f.count("library_browse_head"),
        f.count("library_browse_entry e JOIN library_browse_head h ON h.browseId=e.browseId"),
        f.count("library_game_state", "hidden=1"), f.count("library_root"))

    private suspend fun PooledConnection.rows(sql: String): List<String> = usePrepared(sql) {
        buildList { while (it.step()) add((0 until it.getColumnCount()).joinToString("|") { i -> if (it.isNull(i)) "-" else it.getText(i) }) }
    }

    /** Every column of the descriptor batches of the scan actions [where] selects (`a` is the action), in a fixed order. */
    private suspend fun PooledConnection.batchRows(where: String): List<String> =
        rows("SELECT 'root',b.actionId,b.rootId,b.generationId,b.rootAvailabilityRevision,b.receiptRevision,b.afterDocumentId,b.phase," +
            "b.batchRevision FROM descriptor_batch_root b JOIN scan_action a ON a.actionId=b.actionId WHERE $where ORDER BY b.actionId,b.rootId") +
            rows("SELECT 'item',i.actionId,i.rootId,i.documentId,i.observationDigest,i.grammar,i.resultKind,i.reason,i.candidateGameId," +
                "i.outcomeFingerprint,i.itemRevision FROM descriptor_batch_item i JOIN scan_action a ON a.actionId=i.actionId " +
                "WHERE $where ORDER BY i.actionId,i.rootId,i.documentId")

    private suspend fun batches(f: LibraryScanFixture, where: String) = f.store.assetTransaction { batchRows(where) }

    /** The newest scan action, stopped or not: no later scan has replaced it. */
    private val newest = "NOT EXISTS (SELECT 1 FROM scan_action n WHERE n.rowid > a.rowid)"

    /**
     * What a scan produced: the published library as the grid reads it, and that scan's own descriptor batch. Every column
     * is compared except the identifiers each scan issues anew (its action, build, browse view, scan and receipt revision)
     * and the playlist's candidate and outcome, which every reconciliation issues again, so only their presence.
     */
    private suspend fun produced(f: LibraryScanFixture): List<String> = f.store.assetTransaction {
        val build = "(SELECT buildId FROM library_projection_head WHERE sourceKind='local_library')"
        val browse = "(SELECT browseId FROM library_browse_head WHERE scopeKind='local_library')"
        val latest = "(SELECT actionId FROM scan_action ORDER BY rowid DESC LIMIT 1)"
        rows("SELECT 'entry',gameId,rootId,documentId,candidateGameId IS NOT NULL,disposition,classification,platformId,mappingId," +
            "mappingRevision,unavailable,reason FROM library_projection_entry WHERE buildId=$build ORDER BY gameId") +
            rows("SELECT 'stamp',gameId,stamp FROM library_projection_entry_evidence WHERE buildId=$build ORDER BY gameId") +
            rows("SELECT 'count',scopeKind,scopeId,entryCount,unavailableCount,unclassifiedCount,reviewObservationCount " +
                "FROM library_projection_count WHERE buildId=$build ORDER BY scopeKind,scopeId") +
            rows("SELECT 'grid',gameId,sourceDocumentId,platformId,classification,unavailable,displayTitle,titleOrigin,normalizedTitle," +
                "alphaGroup,unknownOrder,hex(sortKey) FROM library_browse_entry WHERE browseId=$browse ORDER BY gameId") +
            rows("SELECT 'batch',rootId,rootAvailabilityRevision,afterDocumentId,phase,batchRevision FROM descriptor_batch_root " +
                "WHERE actionId=$latest ORDER BY rootId") +
            rows("SELECT 'item',rootId,documentId,observationDigest,grammar,resultKind,reason,candidateGameId IS NOT NULL," +
                "outcomeFingerprint IS NOT NULL,itemRevision FROM descriptor_batch_item WHERE actionId=$latest ORDER BY rootId,documentId")
    }

    @Test fun rescansNoLongerPileUpAndTheLibraryAndTheFastPathAreUnchanged() = runBlocking {
        withLibraryScanFixture { f ->
            val first = library(f)
            val upToDate = LibraryScanStatus.UpToDate(first.gameCount, first.unavailableCount, first.reviewCount)
            // A person hides a game: their choice must survive retirement.
            val shown = (LibraryBrowseCatalog.forTesting(f.store, "en-US").firstPage() as LibraryBrowseView.Page).games[0]
            val game = shown.gameId
            val snapshot = f.store.snapshot()
            val hid = f.store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(), game,
                GameStateField.Hidden, shown.identityLinkRevision, 0, true))
            assertTrue("$hid", hid is GameStateWrite.Durable)
            // Without retirement every unchanged rescan leaves one more finished scan behind (the defect).
            repeat(3) { assertEquals(upToDate, scan(f, retire = false)) }
            val piled = finished(f)
            assertTrue("rescans pile up without retirement: $piled", piled >= 4)
            val before = kept(f)
            val rowsBefore = f.count("scan_observation")
            // With it, the same rescans stay up to date (the fast path still works) and the old scans go.
            repeat(3) { assertEquals(upToDate, scan(f, retire = true)) }
            val still = finished(f)
            assertTrue("only what is used stays finished: $still of ${piled + 3}; ${holders(f)}; last ${last?.lastRetirement}", still <= 3)
            assertTrue("retired scans keep their parent row", f.count("scan_generation", "state='retired'") >= piled - 1)
            assertEquals("nothing is left mid-way", 0L, f.count("scan_generation", "state='retiring'"))
            assertTrue("their rows are gone", f.count("scan_observation") < rowsBefore)
            assertEquals("no retired scan keeps a row", 0L, f.count("scan_observation o JOIN scan_generation g ON g.generationId=o.generationId", "g.state='retired'"))
            assertEquals("the library, what the grid shows and the hidden game are untouched", before, kept(f))
            assertEquals("still hidden", 1L, f.count("library_game_state", "gameId='$game' AND hidden=1"))
            // A change after retirement is still seen and published, and the next rescan is up to date again.
            f.extraOrdinaryDocuments = 71
            assertTrue(scan(f, retire = true) is LibraryScanStatus.Published)
            assertTrue(scan(f, retire = true) is LibraryScanStatus.UpToDate)
        }
    }

    /** INV-285: at most MAX_ROWS rows per transaction; a part-retired scan is finished before another is started. */
    @Test fun eachStepIsBoundedAndAnInterruptedRetirementIsFinishedFirst() = runBlocking {
        withLibraryScanFixture { f ->
            library(f, extra = ScanRetirement.MAX_ROWS + 200)
            repeat(2) { scan(f, retire = false) }
            suspend fun rows() = f.count("scan_observation") + f.count("scan_frontier") + f.count("scan_descriptor_observation")
            val rows = rows()
            val step = f.store.assetTransaction { ScanRetirement.step(this) } as ScanRetirement.Step.Deleted
            assertEquals("one step deletes at most MAX_ROWS rows", ScanRetirement.MAX_ROWS.toLong(), step.rows)
            assertEquals(rows - ScanRetirement.MAX_ROWS, rows())
            assertEquals("marked in the same transaction", 1L, f.count("scan_generation", "state='retiring' AND generationId='${step.generationId}'"))
            // The process ends here. The next run finishes that scan before starting any other.
            var first: String? = null
            while (first == null) {
                val next = f.store.assetTransaction { ScanRetirement.step(this) }
                if (next is ScanRetirement.Step.Retired) first = next.generationId
                else assertTrue("the same scan until it is done: $next", next is ScanRetirement.Step.Deleted && next.generationId == step.generationId)
            }
            assertEquals(step.generationId, first)
        }
    }

    private class RolledBack : RuntimeException()

    /**
     * INV-284, each user on its own: a row of that table alone naming an otherwise unused scan keeps it. The fixture's
     * scans are named by several tables at once, so without this a dropped entry would go unnoticed (found by forced red).
     */
    @Test fun everyUserOfAScanKeepsItOnItsOwn() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to (0 until 12).associate { "System ${it % 3}/Game $it.gbc" to cartridge() })
            f.roots(1)
            assertTrue(scan(f, retire = false) is LibraryScanStatus.Published)
            repeat(2) { scan(f, retire = false) }
            f.treeFiles = mapOf("root-0" to (0 until 13).associate { "System ${it % 3}/Game $it.gbc" to cartridge() })
            assertEquals(LibraryScanStatus.Stopped, scan(f, retire = false, stopAt = 9))
            val free = f.store.assetTransaction {
                usePrepared("SELECT g.generationId FROM scan_generation g WHERE g.state='complete_staged' AND ${ScanRetirement.UNUSED} ORDER BY g.rowid LIMIT 1") { check(it.step()); it.getText(0) }
            }
            // Independent of the rule's own list: every foreign key into a scan or its file rows, from the schema itself,
            // except the scan's own tables that retirement deletes or keeps with it.
            val own = setOf("scan_generation", "scan_frontier", "scan_observation", "scan_descriptor_observation",
                "scan_descriptor_observation_state", "scan_root_label", "scan_generation_include")
            val users = f.store.assetTransaction {
                val tables = usePrepared("SELECT name FROM sqlite_master WHERE type='table'") { buildList { while (it.step()) add(it.getText(0)) } }
                val found = sortedSetOf<String>()
                for (table in tables) if (table !in own) usePrepared("PRAGMA foreign_key_list('$table')") {
                    while (it.step()) {
                        val target = it.getText(2); val from = it.getText(3); val to = it.getText(4)
                        if (target in setOf("scan_generation", "scan_observation") && to == "generationId") found += "$table.$from"
                    }
                }
                found.map { it.substringBefore('.') to it.substringAfter('.') }
            }
            assertTrue("the schema names the scan's users: $users", users.size >= 12)
            assertEquals("the rule covers every user the schema names", users.toSet(), users.filter { it in ScanRetirement.USERS }.toSet())
            val untested = mutableListOf<String>()
            for ((table, column) in users) {
                var held: Boolean? = null
                try {
                    f.store.assetTransaction {
                        val rows = usePrepared("SELECT COUNT(*) FROM $table") { check(it.step()); it.getLong(0) }
                        if (rows > 0) {
                            usePrepared("UPDATE $table SET $column = ? WHERE rowid = (SELECT rowid FROM $table LIMIT 1)") { it.bindText(1, free); it.step() }
                            held = !usePrepared("SELECT 1 FROM scan_generation g WHERE g.generationId = ? AND ${ScanRetirement.UNUSED}") { it.bindText(1, free); it.step() }
                        }
                        throw RolledBack()
                    }
                } catch (_: RolledBack) { }
                if (held == null) untested += table else assertEquals("$table alone keeps the scan", true, held)
            }
            assertTrue("the published receipt and a stopped scan's prepared items are exercised; untested: $untested",
                "scan_publication_receipt" !in untested && "library_preparation_item" !in untested)
            assertTrue("still free after every rollback", f.store.assetTransaction {
                usePrepared("SELECT 1 FROM scan_generation g WHERE g.generationId = ? AND ${ScanRetirement.UNUSED}") { it.bindText(1, free); it.step() }
            })
        }
    }

    /** INV-285: Stop and the time budget end a run before its next step; the work is left for the next scan. */
    @Test fun stopAndTheTimeBudgetEndARunBeforeItsNextStep() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            repeat(2) { scan(f, retire = false) }
            val rows = f.count("scan_observation")
            assertEquals(ScanRetirement.Run(0, 0, null, idle = false), ScanRetirement.run(f.store, stop = { true }))
            assertEquals(ScanRetirement.Run(0, 0, null, idle = false), ScanRetirement.run(f.store, budgetMs = 0))
            var now = 0L
            val one = ScanRetirement.run(f.store, budgetMs = 2, clock = { now.also { now++ } })
            assertEquals("the budget allowed exactly one step", 1, one.retired + (if (one.rows > 0) 1 else 0))
            assertTrue("nothing is lost by stopping: the rest is still there to retire", f.count("scan_observation") < rows)
            assertTrue(ScanRetirement.run(f.store).idle)
        }
    }

    /** INV-284: a scan being retired that gains a user is held; nothing more of it is deleted. */
    @Test fun aScanThatGainsAUserMidWayIsHeld() = runBlocking {
        withLibraryScanFixture { f ->
            library(f, extra = ScanRetirement.MAX_ROWS + 200)
            repeat(2) { scan(f, retire = false) }
            val step = f.store.assetTransaction { ScanRetirement.step(this) } as ScanRetirement.Step.Deleted
            // An unfinished scan action now asks for it, as if a scan had begun to use it.
            f.store.assetTransaction { execSQL("UPDATE scan_action_root SET phase='requested' WHERE requestedGenerationId='${step.generationId}'") }
            assertEquals(1L, f.count("scan_action_root", "requestedGenerationId='${step.generationId}'"))
            val left = f.count("scan_observation", "generationId='${step.generationId}'")
            val run = ScanRetirement.run(f.store)
            assertEquals(step.generationId, run.held)
            assertEquals("nothing more deleted", left, f.count("scan_observation", "generationId='${step.generationId}'"))
        }
    }

    /** INV-176: a stopped scan's kept work, which Continue carries, is never retired. */
    @Test fun aStoppedScansKeptWorkSurvivesAndContinueStillCarriesIt() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to (0 until 12).associate { "System ${it % 3}/Game $it.gbc" to cartridge() })
            f.roots(1)
            assertTrue(scan(f, retire = false) is LibraryScanStatus.Published)
            f.treeFiles = mapOf("root-0" to (0 until 13).associate { "System ${it % 3}/Game $it.gbc" to cartridge() })
            assertEquals(LibraryScanStatus.Stopped, scan(f, retire = false, stopAt = 9))
            assertEquals(true, f.controller().stoppedWorkKept())
            ScanRetirement.run(f.store)
            assertEquals("Continue is still offered", true, f.controller().stoppedWorkKept())
            val continued = scan(f, retire = true)
            assertTrue("continued: $continued", continued is LibraryScanStatus.Published)
            assertTrue("the prepared files were carried: ${carried.get()}", carried.get() > 0)
            assertEquals(13L, (continued as LibraryScanStatus.Published).gameCount)
        }
    }

    /**
     * IMP-06.24: the descriptor batches of finished, superseded scans are retired, and a later scan produces exactly what
     * it did before. A person's system fix, made on the first scan's playlist candidate, still applies.
     */
    @Test fun oldDescriptorBatchesAreRetiredAndALaterScanProducesExactlyWhatItDidBefore() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            f.mapping(f.currentCandidates().first(), ManualMappingScope.ContentSet, "gameboy")
            f.extraOrdinaryDocuments = 71
            assertTrue(scan(f, retire = false) is LibraryScanStatus.Published)
            assertTrue(scan(f, retire = false, fresh = true) is LibraryScanStatus.Published)
            val before = produced(f)
            assertTrue("the scan's own batch is compared: $before", before.any { it.startsWith("item|") })
            val old = batches(f, ScanRetirement.SUPERSEDED)
            assertTrue("the earlier scans left their batches: $old", old.count { it.startsWith("root|") } >= 2)
            // A Start fresh rescan with retirement after it, as the app runs it.
            assertTrue(scan(f, retire = true, fresh = true) is LibraryScanStatus.Published)
            assertTrue("retirement ran to the end: ${last?.lastRetirement}", last?.lastRetirement?.getOrNull()?.idle == true)
            assertEquals("no finished, superseded scan keeps a batch", emptyList<String>(), batches(f, ScanRetirement.SUPERSEDED))
            assertEquals("the scan that just ran keeps its own", 1, batches(f, "a.activeSlot = 1").count { it.startsWith("root|") })
            assertEquals("retirement leaves what that scan produced", before, produced(f))
            // And the next scan, after retirement, produces exactly what it did before.
            assertTrue(scan(f, retire = false, fresh = true) is LibraryScanStatus.Published)
            assertEquals("a later scan is unchanged", before, produced(f))
        }
    }

    /**
     * INV-284: retirement run in the middle of a scan, after its descriptor checks and before the library is derived from
     * them, never touches that scan's batches, and the scan publishes exactly what the same scan publishes without it.
     */
    @Test fun aRunningScansBatchesAreNeverTouchedAndItPublishesWhatItWouldWithoutRetirement() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            f.extraOrdinaryDocuments = 71
            assertTrue(scan(f, retire = false) is LibraryScanStatus.Published)
            assertTrue(scan(f, retire = false, fresh = true) is LibraryScanStatus.Published)
            val expected = produced(f)
            var running: List<String>? = null
            var during: List<String>? = null
            var retirement: ScanRetirement.Run? = null
            val status = scan(f, retire = false, fresh = true, descriptors = {
                val inner = f.descriptors()
                object : LibraryDescriptorWork {
                    override suspend fun run(action: ScanActionSnapshot): LibraryScanStatus = inner.run(action).also {
                        val mine = "a.actionId = '${action.actionId}'"
                        running = batches(f, mine)
                        retirement = ScanRetirement.run(f.store)
                        during = batches(f, mine)
                    }
                    override fun close() = inner.close()
                }
            })
            assertTrue("the scan still publishes: $status", status is LibraryScanStatus.Published)
            assertEquals("exactly what it publishes without retirement", expected, produced(f))
            assertTrue("the running scan had batches to protect: $running", running.orEmpty().any { it.startsWith("item|") })
            assertEquals("the running scan's batches are untouched", running, during)
            val ran = retirement
            assertTrue("retirement removed the earlier scans' batches: $ran", ran != null && ran.idle && ran.rows > 0L)
        }
    }

    /** INV-284: the newest scan keeps its batches even when the person stopped it; once a newer scan runs, they go. */
    @Test fun theNewestScanKeepsItsBatchesEvenWhenStopped() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            f.extraOrdinaryDocuments = 71
            // Stopped by the person after its descriptor checks: finished, but no later scan has replaced it.
            assertEquals(LibraryScanStatus.Stopped, scan(f, retire = false, stopAt = 9))
            val stopped = batches(f, "a.phase = 'stopped' AND $newest")
            assertTrue("the stopped scan has batches: $stopped", stopped.any { it.startsWith("item|") })
            assertTrue("the first scan's are superseded", batches(f, ScanRetirement.SUPERSEDED).isNotEmpty())
            val kept = f.controller().stoppedWorkKept()
            assertTrue(ScanRetirement.run(f.store).idle)
            assertEquals("the newest scan's batches are untouched", stopped, batches(f, newest))
            assertEquals("the first scan's are gone", emptyList<String>(), batches(f, ScanRetirement.SUPERSEDED))
            assertEquals("Continue is offered as before", kept, f.controller().stoppedWorkKept())
            assertTrue(scan(f, retire = true) is LibraryScanStatus.Published)
            assertEquals("now superseded, they go too", emptyList<String>(), batches(f, ScanRetirement.SUPERSEDED))
        }
    }

    /** INV-284: an action that still runs keeps its batches even if a newer action appeared; only stopped releases them. */
    @Test fun anActionThatStillRunsKeepsItsBatchesWhateverFollowsIt() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val running = "a.activeSlot = 1"
            val before = batches(f, running)
            assertTrue("the published scan holds the active slot and its batches: $before", before.any { it.startsWith("item|") })
            var during: List<String>? = null
            try {
                f.store.assetTransaction {
                    // As if a newer action existed while this one still runs; rolled back afterwards.
                    usePrepared("INSERT INTO scan_action(actionId,registryRevision,phase,afterRootId,actionRevision,activeSlot) " +
                        "SELECT ?,registryRevision,'stopped',NULL,1,NULL FROM scan_action WHERE activeSlot=1") {
                        it.bindText(1, UUID.randomUUID().toString()); it.step()
                    }
                    var steps = 0
                    while (ScanRetirement.step(this).let { it !is ScanRetirement.Step.Idle && it !is ScanRetirement.Step.Held }) check(++steps < 100)
                    during = batchRows(running)
                    throw RolledBack()
                }
            } catch (_: RolledBack) { }
            assertEquals("an action that still runs keeps its batches", before, during)
            assertEquals("nothing of the rollback stayed", before, batches(f, running))
        }
    }

    /** INV-285: at most MAX_ROWS batch rows per transaction; one action's batches are finished before the next's. */
    @Test fun retiringOldBatchesIsBoundedAndFinishesOneActionBeforeTheNext() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            f.extraOrdinaryDocuments = 71
            assertTrue(scan(f, retire = false) is LibraryScanStatus.Published)
            f.extraOrdinaryDocuments = 72
            assertTrue(scan(f, retire = false) is LibraryScanStatus.Published)
            val (first, second) = f.store.assetTransaction {
                usePrepared("SELECT actionId FROM scan_action ORDER BY rowid LIMIT 2") { buildList { while (it.step()) add(it.getText(0)) } }
            }
            // A folder with hundreds of playlists: the first scan's real batch items, copied under further document IDs.
            f.store.assetTransaction {
                execSQL("WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < ${ScanRetirement.MAX_ROWS + 200}) " +
                    "INSERT INTO descriptor_batch_item(actionId,rootId,documentId,observationDigest,grammar,resultKind,reason,candidateGameId," +
                    "outcomeFingerprint,itemRevision) SELECT b.actionId,b.rootId,b.documentId||'-copy-'||n.i,b.observationDigest,b.grammar," +
                    "b.resultKind,b.reason,b.candidateGameId,b.outcomeFingerprint,b.itemRevision FROM descriptor_batch_item b, n " +
                    "WHERE b.actionId='$first'")
            }
            suspend fun remaining(action: String) =
                f.count("descriptor_batch_item", "actionId='$action'") + f.count("descriptor_batch_root", "actionId='$action'")
            val total = remaining(first)
            assertTrue("more than one step's worth: $total", total > ScanRetirement.MAX_ROWS)
            val running = batches(f, "a.activeSlot = 1")
            var step = f.store.assetTransaction { ScanRetirement.step(this) }
            var guard = 0
            while (step !is ScanRetirement.Step.BatchesDeleted) {
                assertTrue("unused scans go first: $step", step is ScanRetirement.Step.Deleted || step is ScanRetirement.Step.Retired)
                check(++guard < 1000)
                step = f.store.assetTransaction { ScanRetirement.step(this) }
            }
            assertEquals("the oldest superseded action first", first, step.actionId)
            assertEquals("one step deletes at most MAX_ROWS rows", ScanRetirement.MAX_ROWS.toLong(), step.rows)
            assertEquals(total - ScanRetirement.MAX_ROWS, remaining(first))
            while (remaining(first) > 0) {
                val next = f.store.assetTransaction { ScanRetirement.step(this) }
                assertTrue("the same action until it is done: $next", next is ScanRetirement.Step.BatchesDeleted &&
                    next.actionId == first && next.rows <= ScanRetirement.MAX_ROWS)
            }
            assertTrue("the next action's were not started before", remaining(second) > 0)
            assertTrue(ScanRetirement.run(f.store).idle)
            assertEquals("then the next superseded action's", 0L, remaining(second))
            assertEquals("the running scan's are untouched", running, batches(f, "a.activeSlot = 1"))
        }
    }
}
