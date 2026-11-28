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
import android.os.Bundle
import android.os.Process
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject

/** Manual cases over existing bulk fixtures/probes; only the explicit runner dispatch invokes these real kills. */
internal class LibraryBulkDeath829(private val context: Context, private val trace: (String) -> Unit) {
    private fun name(id: UUID) = "persistence-test-bulk829-$id.db"
    private fun marker(id: UUID) = File(context.noBackupFilesDir, "bulk829-$id.json")
    private fun boot() = File("/proc/sys/kernel/random/boot_id").readText().trim()
    private fun hash(file: File): String {
        DatabaseGenerations.regular(file)
        check(file.length() in 1..64L * 1024 * 1024)
        return MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }
    }
    private fun save(id: UUID, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= 32768)
        FileOutputStream(marker(id)).use { it.write(bytes); it.fd.sync() }
        DatabaseGenerations.syncDirectory(context.noBackupFilesDir)
    }

    suspend fun run(args: Bundle): String {
        check(args.getString("bulkDeath829") == "owned-app-only829-v1")
        check(context.packageName == "com.goldenageretro.persistence.test")
        check(listOf("faultHarness", "powerHarness", "class", "knownGoodCopyHarness752", "migrationHarness757")
            .none(args::containsKey))
        val text = requireNotNull(args.getString("session"))
        val id = UUID.fromString(text).also { check(it.toString() == text) }
        if (args.getString("case") == "Capture") {
            return LibraryCaptureDeath830(context, trace).run(id, requireNotNull(args.getString("phase")))
        }
        val undo = when (args.getString("case")) { "Add" -> false; "Undo" -> true; else -> error("Unknown case") }
        when (args.getString("phase")) {
            "kill" -> kill(id, undo)
            "verify" -> verify(id, undo)
            else -> error("Unknown phase")
        }
        check(args.getString("phase") == "verify") { "Expected own-process death was not reached" }
        return "$id/${if (undo) "Undo" else "Add"}"
    }

    private suspend fun kill(id: UUID, undo: Boolean) {
        check(!marker(id).exists() && !DatabaseGenerations.directory(context, name(id)).exists())
        val store = DurableStore.open(context, name(id))
        val b = publishBulkLibrary(LibraryScanFixture(store, name(id)), 260)
        val capture = b.sealed(b.allMatches())
        val order = b.targets(capture).map { it.gameId.toString() }
        val initial = b.start(capture)
        val expected = if (undo) b.run(initial, LibraryFavoriteAction.Resume) else initial
        val command = LibraryFavoriteCommand(UUID.randomUUID(), expected,
            if (undo) LibraryFavoriteAction.Undo else LibraryFavoriteAction.Resume)
        val main = File(b.activePath)
        BundledSQLiteDriver().open(main.path).use { c ->
            c.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { row -> check(row.step() && row.getLong(0) == 0L) }
        }
        val baseline = hash(main)
        // Deliberately no close/finally on success: both connections die with this process.
        val reader = Bulk512Reader(main.path)
        val armed = AtomicBoolean(false)
        val begins = AtomicInteger()
        TransactionProbe.onStep = { step, _ ->
            if (step == TransactionStep.BeforeBegin && armed.get() && begins.incrementAndGet() == if (undo) 3 else 2) {
                check(hash(main) == baseline && b.wal.length() > 32)
                val favorites = BundledSQLiteDriver().open(main.path).use { c ->
                    c.execSQL("PRAGMA query_only=ON")
                    c.prepare("SELECT gameId FROM library_game_state WHERE favorite=1 ORDER BY gameId").use { row ->
                        buildList { while (row.step()) add(row.getText(0)) }
                    }
                }
                check(favorites.size in 1..260)
                save(id, JSONObject().put("format", 1).put("schema", DatabaseGenerations.VERSION)
                    .put("session", id.toString()).put("undo", undo).put("pid", Process.myPid()).put("boot", boot())
                    .put("job", initial.jobId.toString()).put("operation", command.operationId.toString())
                    .put("order", JSONArray(order)).put("favorites", JSONArray(favorites))
                    .put("mainHash", baseline).put("walHash", hash(b.wal)).put("reached", true))
                trace("BULK829_CUT session=$id undo=$undo pid=${Process.myPid()} favorites=${favorites.size}")
                Process.killProcess(Process.myPid())
                error("Process.killProcess returned")
            }
        }
        try { b.favorites.execute(command) { armed.set(true) } } finally {
            TransactionProbe.onStep = { _, _ -> }
            reader.close()
            store.close()
        }
        error("Requested batch cut was not reached")
    }

    private suspend fun verify(id: UUID, undo: Boolean) {
        DatabaseGenerations.regular(marker(id))
        check(marker(id).length() in 1..32768)
        val data = JSONObject(marker(id).readText(Charsets.UTF_8))
        check(data.getInt("format") == 1 && data.getInt("schema") == DatabaseGenerations.VERSION)
        check(data.getString("session") == id.toString() && data.getBoolean("undo") == undo)
        check(data.getBoolean("reached") && data.getInt("pid") != Process.myPid() && data.getString("boot") == boot())
        val main = DatabaseGenerations.activeFile(context, name(id))
        check(hash(main) == data.getString("mainHash") && hash(File("${main.path}-wal")) == data.getString("walHash"))
        fun strings(key: String): List<String> = data.getJSONArray(key).let { a -> (0 until a.length()).map(a::getString) }
        val order = strings("order")
        val kept = strings("favorites").map(UUID::fromString).toSet()
        val store = DurableStore.open(context, name(id))
        try {
            val b = LibraryBulkFixture(LibraryScanFixture(store, name(id)))
            val revision = store.snapshot().revision
            val paused = b.inspect(UUID.fromString(data.getString("job")))
            check(b.favoriteIds() == kept && kept.size in 1..260)
            check(paused.expectedCount == 261L && paused.inspectionOnly && paused.undoAvailable)
            check(paused.executionId.toString() == data.getString("operation"))
            val applied = if (undo) 261L - kept.size else kept.size.toLong()
            check(paused.state == if (undo) LibraryFavoriteState.UndoPaused else LibraryFavoriteState.Paused)
            check(if (undo) paused.counts.undone == applied else paused.counts.added == applied)
            check((if (undo) paused.undoAfterGameId else paused.afterGameId).toString() == order[(applied - 1).toInt()])
            check(b.rowsOf("library_favorite_outcome", "jobId", paused.jobId) == if (undo) 261L else applied)
            check(store.snapshot().revision == revision) { "Inspection must not resume or write" }
            val done = b.run(paused, if (undo) LibraryFavoriteAction.ResumeUndo else LibraryFavoriteAction.Resume)
            check(done.state == if (undo) LibraryFavoriteState.Undone else LibraryFavoriteState.Complete)
            check(done.counts.processed == 261L && done.counts.added == 261L && done.executionId == null)
            check(b.rowsOf("library_favorite_outcome", "jobId", done.jobId) == 261L)
            check(b.favoriteIds() == if (undo) emptySet() else order.map(UUID::fromString).toSet())
            if (undo) check(done.counts.undoProcessed == 261L && done.counts.undone == 261L && !done.undoAvailable)
            data.put("verified", true).put("verifiedPid", Process.myPid()).put("partial", applied)
            save(id, data)
            trace("BULK829_VERIFY session=$id undo=$undo oldPid=${data.getInt("pid")} pid=${Process.myPid()}")
        } finally { store.close() }
    }
}
