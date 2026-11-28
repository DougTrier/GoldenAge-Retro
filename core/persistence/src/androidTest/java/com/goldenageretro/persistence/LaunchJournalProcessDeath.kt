/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * The launch journal's process-death families (IMPLEMENTATION-BASELINE-542; PD-19's launch half). Journal families cut one
 * [GameLaunches] step inside or after its own transaction, at the store's [TransactionProbe] steps: [LaunchRecord] the
 * record written before dispatch, [LaunchAbandon] that write while an earlier record is still preparing, [LaunchDispatch]
 * the send's acknowledgement, [LaunchReturn] the return claim. Scan families end the process at each stage of a background
 * rescan while a launch is pending ([LaunchScanPreparing], [LaunchScanLost]) or sent ([LaunchScanDispatched]), as
 * PendingLaunchTargetScanTest does in one process.
 */
internal enum class LaunchDeathFamily {
    LaunchRecord, LaunchAbandon, LaunchDispatch, LaunchReturn, LaunchScanPreparing, LaunchScanLost, LaunchScanDispatched;

    val scan: Boolean get() = this in setOf(LaunchScanPreparing, LaunchScanLost, LaunchScanDispatched)

    fun cuts(): List<String> = when (this) {
        LaunchRecord, LaunchAbandon -> listOf("BeforeBegin", "AfterPreconditions", "AfterRecordWrite", "AfterRetainedRemoval",
            "BeforeCommit", "AfterCommitBeforeReply", "AfterDurableReply")
        LaunchDispatch -> listOf("BeforeBegin", "AfterRecordWrite", "BeforeCommit", "AfterCommitBeforeReply", "AfterDurableReply")
        LaunchReturn -> listOf("BeforeBegin", "AfterPreconditions", "AfterRecordWrite", "BeforeCommit", "AfterCommitBeforeReply",
            "AfterDurableReply")
        LaunchScanPreparing, LaunchScanLost, LaunchScanDispatched -> RescanStep.entries.map { it.name }
    }
}

/**
 * Real process death over the launch journal on the owned AVD, never a reopen simulation: the kill phase writes its
 * evidence and ends its own process at the cut; the verify phase runs in a fresh process and acts as the reopened app
 * does (its return claim first, then a new explicit launch). It proves a record left preparing is never sent and is
 * abandoned by the next launch, a dispatched one is returned to at most once and never sent again, no older launch is
 * fallen back to, and every row outside the journal is untouched. Test-owned library fixture; nothing is read from a
 * device's apps or personal folders.
 */
internal class LaunchJournalProcessDeath(private val context: Context, private val trace: (String) -> Unit) {
    private fun name(session: UUID) = "persistence-test-launch-death-$session.db"
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "launch-journal-death-$session.json")
    private fun id(session: UUID, role: String) = UUID.nameUUIDFromBytes("$session/$role".toByteArray(Charsets.UTF_8))
    private fun request(gameId: String, query: String? = null) =
        LaunchRequest(gameId, "psp", "org.ppsspp.ppsspp", "1.18.1", "view-content", "library", query)

    suspend fun run(session: UUID, family: LaunchDeathFamily, cut: String, phase: String) {
        check(cut in family.cuts() && phase in setOf("kill", "verify"))
        try {
            when {
                family.scan && phase == "kill" -> scanKill(session, family, cut)
                family.scan -> scanVerify(session, family, cut)
                phase == "kill" -> kill(session, family, cut)
                else -> verify(session, family, cut)
            }
        } catch (failure: AssertionError) {
            // The reused library fixtures assert with JUnit; the runner reports an Exception as this run's failure.
            throw IllegalStateException("Assertion failed: ${failure.message}", failure)
        }
    }

    private suspend fun kill(session: UUID, family: LaunchDeathFamily, cut: String) {
        val file = marker(session)
        check(!file.exists() && !DatabaseGenerations.directory(context, name(session)).exists()) { "Fixture already exists" }
        val store = DurableStore.open(context, name(session))
        policy(store.snapshot().writerPolicy)
        val library = publishBulkLibrary(LibraryScanFixture(store, name(session)), 2)
        val launches = GameLaunches.forTesting(store)
        val games = library.games().associate { requireNotNull(it.title) to it.gameId.toString() }
        check(games.keys == setOf("game.m3u", "extra-0.rom", "extra-1.rom")) { "Unexpected library: ${games.keys}" }
        val documents = JSONObject()
        for (game in games.values) documents.put(game, (launches.source(game) as LaunchSource.Ready).documentId)
        // A setting and an emulator choice: rows no journal step, cut or recovery may change.
        val snapshot = store.snapshot()
        check(store.edit(EditCommand(snapshot.generation, snapshot.epoch, id(session, "setting"), SettingKey.ReducedMotion.owner,
            listOf(FieldEdit(SettingKey.ReducedMotion, 0, true), FieldEdit(SettingKey.UiSound, 0, false)))) is EditResult.Durable)
        launches.choose(games.getValue("extra-0.rom"), "ppsspp.boot")
        // History: A sent and never returned to (no later return may fall back to it), B refused; C left preparing (and
        // for LaunchDispatch it is the record the subject sends, for LaunchReturn already sent).
        val a = launches.prepare(request(games.getValue("extra-0.rom"), "Star Racer"), 1_000)
        check(launches.dispatched(a.launchId))
        val b = launches.prepare(request(games.getValue("extra-1.rom")), 3_000)
        check(launches.refused(b.launchId, "NoEmulator"))
        val c = if (family == LaunchDeathFamily.LaunchRecord) null
            else launches.prepare(request(games.getValue("game.m3u"), "Disc"), 4_000).also {
                if (family == LaunchDeathFamily.LaunchReturn) check(launches.dispatched(it.launchId))
            }
        val evidence = base(session, family, cut, store).put("games", JSONObject(games)).put("documents", documents)
            .put("a", a.launchId).put("b", b.launchId).put("c", c?.launchId ?: JSONObject.NULL)
            .put("rows", encode(rows(store))).put("untouched", untouched(store)).put("reached", false)
        save(file, evidence)
        val steps = mutableListOf<String>()
        var writer: WriterPolicy? = null
        fun terminate(reply: String?) {
            val actual = requireNotNull(writer) { "BeforeBegin was not reached" }; policy(actual)
            evidence.put("reached", true).put("steps", JSONArray(steps)).put("reply", reply ?: JSONObject.NULL)
                .put("synchronous", actual.synchronous).put("foreignKeys", actual.foreignKeys)
                .put("journal", actual.journal).put("sqlite", actual.sqliteVersion)
            save(file, evidence)
            trace("CUT_REACHED session=$session family=$family cut=$cut pid=${Process.myPid()} writer=$actual")
            Process.killProcess(Process.myPid())
            error("Process.killProcess returned without termination")
        }
        TransactionProbe.onStep = { step, actual ->
            if (actual != null) writer = actual
            check(steps.size < 32); steps += step.name
            if (step.name == cut) terminate(null)
        }
        val reply = when (family) {
            LaunchDeathFamily.LaunchRecord -> launches.prepare(request(games.getValue("game.m3u"), "Disc"), 5_000).launchId
            LaunchDeathFamily.LaunchAbandon -> launches.prepare(request(games.getValue("extra-0.rom"), "Again"), 5_000).launchId
            LaunchDeathFamily.LaunchDispatch -> requireNotNull(c).launchId.also { check(launches.dispatched(it)) }
            LaunchDeathFamily.LaunchReturn -> requireNotNull(launches.takeReturn(5_000)).launchId.also { check(it == c?.launchId) }
            else -> error("Not a journal family")
        }
        TransactionProbe.onStep = { _, _ -> }
        check(cut == "AfterDurableReply") { "Requested cut was not reached" }
        steps += "AfterDurableReply"
        terminate(reply) // Deliberately no close: this is real process death.
    }

    private suspend fun verify(session: UUID, family: LaunchDeathFamily, cut: String) {
        val file = marker(session); val evidence = read(file)
        checkEvidence(evidence, session, family, cut)
        policy(WriterPolicy(evidence.getLong("synchronous"), evidence.getLong("foreignKeys"), evidence.getString("journal"),
            evidence.getString("sqlite")))
        val steps = evidence.getJSONArray("steps")
        check(steps.length() in 1..32 && steps.getString(0) == "BeforeBegin" && steps.getString(steps.length() - 1) == cut)
        val acknowledged = cut == "AfterDurableReply"
        check(evidence.isNull("reply") != acknowledged)
        val committed = cut in setOf("AfterCommitBeforeReply", "AfterDurableReply")
        val games = evidence.getJSONObject("games"); val documents = evidence.getJSONObject("documents")
        val a = evidence.getString("a"); val c = if (evidence.isNull("c")) null else evidence.getString("c")
        val before = decode(evidence.getJSONArray("rows"))
        val store = DurableStore.open(context, name(session)); var passed = false
        try {
            val reopened = store.snapshot(); policy(reopened.writerPolicy)
            check(reopened.generation.toString() == evidence.getString("generation"))
            val launches = GameLaunches.forTesting(store)
            val after = rows(store)
            val next = (before.maxOf { it[SEQUENCE]!!.toLong() } + 1).toString()
            fun subject(game: String, query: String) = listOf(null, games.getString(game), "psp", "org.ppsspp.ppsspp", "1.18.1",
                "view-content", "preparing", null, "library", query, "5000", next, null)
            val expected = if (!committed) before else when (family) {
                LaunchDeathFamily.LaunchRecord -> before + listOf(subject("game.m3u", "Disc"))
                LaunchDeathFamily.LaunchAbandon -> before.map { if (it[STATE] == "preparing") moved(it, "abandoned") else it } +
                    listOf(subject("extra-0.rom", "Again"))
                LaunchDeathFamily.LaunchDispatch -> before.map { if (it[ID] == c) moved(it, "dispatched") else it }
                LaunchDeathFamily.LaunchReturn -> before.map { if (it[ID] == c) moved(it, "returned", "5000") else it }
                else -> error("Not a journal family")
            }
            check(matches(expected, after)) { "Journal after $cut: $after; expected $expected" }
            val created = after.drop(before.size).singleOrNull()?.get(ID)
            if (acknowledged && family in setOf(LaunchDeathFamily.LaunchRecord, LaunchDeathFamily.LaunchAbandon))
                check(created == evidence.getString("reply"))
            // The reopened app's first journal call is its return claim: only a recorded send is returned to, once.
            val returnTo = when (family) {
                LaunchDeathFamily.LaunchDispatch -> if (committed) c else null
                LaunchDeathFamily.LaunchReturn -> if (committed) null else c
                else -> null
            }
            val claim = launches.takeReturn(9_000)
            check(claim?.launchId == returnTo) { "Returned to ${claim?.launchId}, expected $returnTo" }
            if (claim != null) check(claim.state == LaunchState.Dispatched && claim.gameId == games.getString("game.m3u") &&
                claim.returnQuery == "Disc" && claim.createdMillis == 4_000L && claim.returnedMillis == null)
            check(launches.takeReturn(9_500) == null) { "Returned to twice" }
            // Nothing is sent again: the next explicit launch abandons whatever is still preparing, and no earlier record
            // can be dispatched or refused afterwards.
            val explicit = launches.prepare(request(games.getString("extra-1.rom"), "Next"), 10_000)
            val earlier = after.map { requireNotNull(it[ID]) }
            for (record in earlier) check(!launches.dispatched(record) && !launches.refused(record, "NoEmulator")) { "$record moved again" }
            check(launches.takeReturn(10_500) == null)
            check(launches.dispatched(explicit.launchId) && !launches.dispatched(explicit.launchId))
            check(launches.takeReturn(11_000)?.launchId == explicit.launchId && launches.takeReturn(11_500) == null)
            val final = rows(store)
            val settled = after.map {
                when {
                    it[ID] == returnTo -> moved(it, "returned", "9000")
                    it[STATE] == "preparing" -> moved(it, "abandoned")
                    else -> it
                }
            } + listOf(listOf(explicit.launchId, games.getString("extra-1.rom"), "psp", "org.ppsspp.ppsspp", "1.18.1",
                "view-content", "returned", null, "library", "Next", "10000", (next.toLong() + if (created == null) 0 else 1).toString(),
                "11000"))
            check(final == settled) { "Final journal $final; expected $settled" }
            val sent = final.filter { it[STATE] in setOf("dispatched", "returned") }.map { it[ID] }
            val sentC = family == LaunchDeathFamily.LaunchReturn || (family == LaunchDeathFamily.LaunchDispatch && committed)
            check(sent == listOfNotNull(a, if (sentC) c else null, explicit.launchId)) { "Sent $sent" }
            // The library still hands every game its own file, and no row outside the journal changed.
            for (game in documents.keys()) check((launches.source(game) as? LaunchSource.Ready)?.documentId == documents.getString(game))
            check(untouched(store) == evidence.getString("untouched")) { "A row outside the launch journal changed" }
            trace("VERIFIED session=$session family=$family cut=$cut oldPid=${evidence.getInt("pid")} newPid=${Process.myPid()} " +
                "committed=$committed returnedTo=$returnTo sentOnce=true untouched=true steps=$steps")
            passed = true
        } finally { store.close() }
        if (passed) { deleteTestDatabase(context, name(session)); check(file.delete()) }
    }

    private suspend fun scanKill(session: UUID, family: LaunchDeathFamily, cut: String) {
        val file = marker(session)
        check(!file.exists() && !DatabaseGenerations.directory(context, name(session)).exists()) { "Fixture already exists" }
        val store = DurableStore.open(context, name(session))
        policy(store.snapshot().writerPolicy)
        val fixture = LibraryScanFixture(store, name(session))
        val sent = family == LaunchDeathFamily.LaunchScanDispatched
        val library = publishBulkLibrary(fixture, if (sent) 2 else 3)
        val launches = GameLaunches.forTesting(store)
        val games = library.games().associate { requireNotNull(it.title) to it.gameId.toString() }
        val target = games.getValue(if (sent) "extra-0.rom" else "extra-1.rom")
        val chosen = launches.source(target) as LaunchSource.Ready
        check(chosen.documentId == if (sent) "root-0-extra-000" else "root-0-extra-001")
        val record = launches.prepare(request(target, if (sent) "Racing" else null), 1_000)
        if (sent) check(launches.dispatched(record.launchId))
        // The rescan: two games added; another game's disc, or the pending target's own file, lost.
        fixture.extraOrdinaryDocuments = if (sent) 4 else 5
        fixture.omittedDocumentIds = when (family) {
            LaunchDeathFamily.LaunchScanPreparing -> setOf("root-0-bin")
            LaunchDeathFamily.LaunchScanLost -> setOf("root-0-extra-001")
            else -> emptySet()
        }
        val evidence = base(session, family, cut, store).put("games", JSONObject(games)).put("target", target)
            .put("record", record.launchId).put("tree", chosen.treeUri).put("document", chosen.documentId)
            .put("title", chosen.title ?: JSONObject.NULL).put("platform", chosen.platformId ?: JSONObject.NULL)
            .put("rows", encode(rows(store))).put("reached", false)
        rescanPublishedLibrary(fixture) { step ->
            if (step.name == cut) {
                evidence.put("reached", true); save(file, evidence)
                trace("CUT_REACHED session=$session family=$family cut=$cut pid=${Process.myPid()}")
                Process.killProcess(Process.myPid())
                error("Process.killProcess returned without termination")
            }
        }
        error("Requested cut was not reached")
    }

    private suspend fun scanVerify(session: UUID, family: LaunchDeathFamily, cut: String) {
        val file = marker(session); val evidence = read(file)
        checkEvidence(evidence, session, family, cut)
        val sent = family == LaunchDeathFamily.LaunchScanDispatched
        val target = evidence.getString("target"); val recordId = evidence.getString("record")
        val chosen = LaunchSource.Ready(evidence.getString("tree"), evidence.getString("document"),
            if (evidence.isNull("title")) null else evidence.getString("title"),
            if (evidence.isNull("platform")) null else evidence.getString("platform"))
        val before = decode(evidence.getJSONArray("rows"))
        val games = evidence.getJSONObject("games")
        val store = DurableStore.open(context, name(session)); var passed = false
        try {
            policy(store.snapshot().writerPolicy)
            check(store.snapshot().generation.toString() == evidence.getString("generation"))
            val launches = GameLaunches.forTesting(store)
            check(rows(store) == before) { "The scan or the process death changed the launch journal" }
            val dying = launches.source(target)
            check(dying !is LaunchSource.Ready || dying == chosen) { "Redirected after the death: $dying" }
            // The fresh process finishes the publication the dead one left.
            when (RescanStep.valueOf(cut)) {
                RescanStep.AfterRescanPrepared -> { publishRescanSource(store); publishRescanBrowse(store) }
                RescanStep.AfterSourcePublication -> publishRescanBrowse(store)
                RescanStep.AfterBrowsePublication -> Unit
            }
            check(rows(store) == before) { "Publication changed the launch journal" }
            val published = LibraryBulkFixture(LibraryScanFixture(store, name(session))).games()
            val titles = published.associate { requireNotNull(it.title) to it.gameId.toString() }
            check(titles.keys.containsAll(if (sent) setOf("extra-2.rom", "extra-3.rom") else setOf("extra-3.rom", "extra-4.rom")))
            val now = launches.source(target)
            if (family == LaunchDeathFamily.LaunchScanLost) check(now !is LaunchSource.Ready || now == chosen) { "Redirected: $now" }
            else {
                check(now == chosen) { "Not the file chosen at the press: $now" }
                check(titles[if (sent) "extra-0.rom" else "extra-1.rom"] == target) { "The target lost its stable identity" }
            }
            for (other in published.filter { it.gameId.toString() != target }) {
                val theirs = launches.source(other.gameId.toString())
                check(theirs !is LaunchSource.Ready || theirs.documentId != chosen.documentId) { "${other.title} handed the target's file" }
            }
            if (sent) {
                val claim = requireNotNull(launches.takeReturn(60_000)) { "The sent launch was not returned to" }
                check(claim.launchId == recordId && claim.state == LaunchState.Dispatched && claim.gameId == target &&
                    claim.returnQuery == "Racing" && claim.createdMillis == 1_000L)
                check(launches.takeReturn(61_000) == null && !launches.dispatched(recordId)) { "Returned to or sent twice" }
                val latest = requireNotNull(launches.latest())
                check(latest.state == LaunchState.Returned && latest.returnedMillis == 60_000L)
            } else {
                check(launches.takeReturn(60_000) == null) { "A launch never sent was returned to" }
                val explicit = launches.prepare(request(games.getString("extra-0.rom")), 61_000)
                check(!launches.dispatched(recordId)) { "The pending launch was sent after the death" }
                check(rows(store).single { it[ID] == recordId }[STATE] == "abandoned")
                check(launches.dispatched(explicit.launchId) && !launches.dispatched(explicit.launchId))
                check(launches.takeReturn(62_000)?.launchId == explicit.launchId && launches.takeReturn(62_500) == null)
            }
            trace("VERIFIED session=$session family=$family cut=$cut oldPid=${evidence.getInt("pid")} newPid=${Process.myPid()} " +
                "target=$now journalUntouched=true neverRedirected=true")
            passed = true
        } finally { store.close() }
        if (passed) { deleteTestDatabase(context, name(session)); check(file.delete()) }
    }

    private suspend fun base(session: UUID, family: LaunchDeathFamily, cut: String, store: DurableStore) = JSONObject()
        .put("format", 1).put("family", family.name).put("session", session.toString()).put("cut", cut)
        .put("pid", Process.myPid()).put("schema", DatabaseGenerations.VERSION).put("api", Build.VERSION.SDK_INT)
        .put("abi", Build.SUPPORTED_ABIS.first()).put("generation", store.snapshot().generation.toString())

    private fun checkEvidence(evidence: JSONObject, session: UUID, family: LaunchDeathFamily, cut: String) {
        check(evidence.getInt("format") == 1 && evidence.getInt("schema") == DatabaseGenerations.VERSION)
        check(evidence.getString("family") == family.name && evidence.getString("session") == session.toString())
        check(evidence.getString("cut") == cut && evidence.getBoolean("reached") && evidence.getInt("pid") != Process.myPid())
        check(evidence.getInt("api") == Build.VERSION.SDK_INT && evidence.getString("abi") == Build.SUPPORTED_ABIS.first())
        check(DatabaseGenerations.activeFile(context, name(session)).isFile) { "Existing fixture required" }
    }

    private fun policy(value: WriterPolicy) {
        check(value.synchronous == 2L && value.foreignKeys == 1L && value.journal == "wal")
        check(value.sqliteVersion.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")))
    }

    private fun save(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size <= 8192)
        FileOutputStream(file).use { it.write(bytes); it.flush(); it.fd.sync() }
    }

    private fun read(file: File): JSONObject {
        check(file.isFile && file.length() in 1..8192) { "Kill-phase evidence missing" }
        return JSONObject(file.readText(Charsets.UTF_8))
    }

    /** Every launch row, in sequence order, as text: the journal exactly as SQL holds it. */
    private suspend fun rows(store: DurableStore): List<List<String?>> = store.assetTransaction {
        usePrepared("SELECT launchId,gameId,platformId,emulatorPackage,emulatorVersion,route,state,failure,returnSurface," +
            "returnQuery,createdMillis,sequence,returnedMillis FROM launch_record ORDER BY sequence") { s ->
            buildList {
                while (s.step()) add((0 until 13).map { i ->
                    when { s.isNull(i) -> null; i >= CREATED -> s.getLong(i).toString(); else -> s.getText(i) }
                })
            }
        }
    }

    /**
     * A digest of every row of every table but the launch journal's own, each row as SQL's quote() renders it, sorted:
     * equal only when the library, settings, emulator choices and everything else are untouched.
     */
    private suspend fun untouched(store: DurableStore): String = store.assetTransaction {
        val tables = usePrepared("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
            "AND name<>'launch_record' ORDER BY name") { s -> buildList { while (s.step()) add(s.getText(0)) } }
        val digest = MessageDigest.getInstance("SHA-256")
        for (table in tables) {
            val columns = usePrepared("SELECT name FROM pragma_table_info(?)") { s ->
                s.bindText(1, table); buildList { while (s.step()) add(s.getText(0)) }
            }
            val quoted = columns.joinToString("||','||") { "quote(\"${it.replace("\"", "\"\"")}\")" }
            val values = usePrepared("SELECT $quoted FROM \"${table.replace("\"", "\"\"")}\"") { s ->
                buildList { while (s.step()) add(s.getText(0)) }
            }.sorted()
            digest.update("$table ${values.size}\n".toByteArray(Charsets.UTF_8))
            for (value in values) digest.update("$value\n".toByteArray(Charsets.UTF_8))
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun encode(rows: List<List<String?>>) = JSONArray().also { array ->
        for (row in rows) array.put(JSONArray().also { values -> row.forEach { values.put(it ?: JSONObject.NULL) } })
    }

    private fun decode(array: JSONArray): List<List<String?>> = (0 until array.length()).map { index ->
        val row = array.getJSONArray(index)
        (0 until row.length()).map { if (row.isNull(it)) null else row.getString(it) }
    }

    /** [row] moved to [state], with [returned] as its return time when given. */
    private fun moved(row: List<String?>, state: String, returned: String? = row[RETURNED]) =
        row.toMutableList().also { it[STATE] = state; it[RETURNED] = returned }

    /** Row for row equal, a null expected ID standing for a new canonical launch ID no earlier row holds. */
    private fun matches(expected: List<List<String?>>, actual: List<List<String?>>): Boolean =
        expected.size == actual.size && expected.zip(actual).all { (want, have) ->
            if (want[ID] != null) want == have
            else want.drop(1) == have.drop(1) && have[ID]?.let { UUID.fromString(it).toString() == it } == true &&
                actual.count { it[ID] == have[ID] } == 1
        }

    private companion object {
        const val ID = 0
        const val STATE = 6
        const val CREATED = 10
        const val SEQUENCE = 11
        const val RETURNED = 12
    }
}
