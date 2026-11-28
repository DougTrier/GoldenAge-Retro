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
import android.os.Process
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject

/** One additional manual case for829's explicit dispatch, never part of an ordinary JUnit suite. */
internal class LibraryCaptureDeath830(private val context: Context, private val trace: (String) -> Unit) {
    private fun name(id: UUID) = "persistence-test-capture830-$id.db"
    private fun marker(id: UUID) = File(context.noBackupFilesDir, "capture830-$id.json")
    private fun boot() = File("/proc/sys/kernel/random/boot_id").readText().trim()
    private fun hash(input: FileInputStream): String {
        input.channel.position(0)
        return MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString("") {
            "%02x".format(it.toInt() and 255)
        }
    }
    private fun hash(file: File): String {
        DatabaseGenerations.regular(file)
        check(file.length() in 1..64L * 1024 * 1024)
        return FileInputStream(file).use(::hash)
    }
    private fun save(id: UUID, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= 8192)
        FileOutputStream(marker(id)).use { it.write(bytes); it.fd.sync() }
        DatabaseGenerations.syncDirectory(context.noBackupFilesDir)
    }

    suspend fun run(id: UUID, phase: String): String {
        when (phase) {
            "kill" -> kill(id)
            "verify" -> verify(id)
            else -> error("Unknown capture phase")
        }
        check(phase == "verify") { "Expected own-process death was not reached" }
        return "$id/Capture"
    }

    private suspend fun kill(id: UUID) {
        check(!marker(id).exists() && !DatabaseGenerations.directory(context, name(id)).exists())
        val store = DurableStore.open(context, name(id))
        val b = publishBulkLibrary(LibraryScanFixture(store, name(id)), 260)
        val command = b.allMatches()
        val main = File(b.activePath)
        BundledSQLiteDriver().open(main.path).use { c ->
            c.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { row -> check(row.step() && row.getLong(0) == 0L) }
        }
        val input = FileInputStream(main)
        val baseline = hash(input)
        val reader = Bulk512Reader(main.path)
        val begins = AtomicInteger()
        TransactionProbe.onStep = { step, _ ->
            if (step == TransactionStep.BeforeBegin && begins.incrementAndGet() == 5) {
                check(hash(input) == baseline && b.wal.length() > 32)
                val data = JSONObject().put("format", 1).put("schema", DatabaseGenerations.VERSION)
                    .put("session", id.toString()).put("pid", Process.myPid()).put("boot", boot())
                    .put("operation", command.operationId.toString()).put("digest", command.digest())
                    .put("commandRevision", command.displayed.change.storeRevision)
                    .put("mainHash", baseline).put("walHash", hash(b.wal)).put("reached", true)
                save(id, data)
                trace("CAPTURE830_CUT session=$id pid=${Process.myPid()}")
                Process.killProcess(Process.myPid())
                error("Process.killProcess returned")
            }
        }
        try { b.captures.capture(command) } finally {
            TransactionProbe.onStep = { _, _ -> }
            reader.close()
            store.close()
            input.close()
        }
        error("Requested capture cut was not reached")
    }

    private fun witness(id: UUID): JSONObject {
        DatabaseGenerations.regular(marker(id))
        check(marker(id).length() in 1..8192)
        val data = JSONObject(marker(id).readText(Charsets.UTF_8))
        check(data.getInt("format") == 1 && data.getInt("schema") == DatabaseGenerations.VERSION)
        check(data.getString("session") == id.toString() && data.getBoolean("reached"))
        check(data.getInt("pid") != Process.myPid() && data.getString("boot") == boot())
        val main = DatabaseGenerations.activeFile(context, name(id))
        check(hash(main) == data.getString("mainHash") && hash(File("${main.path}-wal")) == data.getString("walHash"))
        return data
    }

    private suspend fun inspect(b: LibraryBulkFixture, data: JSONObject): LibraryCapturedSnapshot {
        val fresh = b.allMatches(id = UUID.fromString(data.getString("operation")))
        val shown = fresh.displayed
        val command = fresh.copy(displayed = shown.copy(change = shown.change.copy(
            storeRevision = data.getLong("commandRevision"))))
        check(command.digest() == data.getString("digest")) { "Reconstructed command must be exact" }
        val revision = b.store.snapshot().revision
        val result = b.captures.resolve(command)
        check(result is LibraryCaptureResult.Recorded)
        val left = result.snapshot
        check(left.state == LibraryCaptureState.Capturing && left.failure == null && left.inspectionOnly)
        check(left.expectedCount == 261L && left.capturedCount == 200L && left.visitedCount == 200L)
        check(b.rowsOf("library_capture_target", "operationId", left.operationId) == 200L)
        check(b.captures.capture(command) == result)
        check(b.captures.use(left) == null)
        check(b.favorites.start(LibraryFavoriteStart(UUID.randomUUID(), left.generation, left.epoch, left)) ==
            LibraryFavoriteResult.InvalidCommand)
        check(b.favoriteCount() == 0L && b.store.snapshot().revision == revision)
        val history = b.captures.history(b.context)
        check(history is LibraryCaptureHistoryRead.Ready && history.captures == listOf(left))
        val retire = LibraryCaptureRetireCommand(UUID.randomUUID(), left, history.authority)
        check(b.captures.retire(retire) == LibraryCaptureRetireResult.Retired(left.operationId))
        check(b.rowsOf("library_capture_target", "operationId", left.operationId) == 0L)
        check(b.captures.capture(command) == LibraryCaptureResult.Retired(left.operationId))
        return left
    }

    private suspend fun verify(id: UUID) {
        val data = witness(id)
        val store = DurableStore.open(context, name(id))
        try {
            val b = LibraryBulkFixture(LibraryScanFixture(store, name(id)))
            inspect(b, data)
            check(b.sealed(b.allMatches()).capturedCount == 261L && b.favoriteCount() == 0L)
            data.put("verified", true).put("verifiedPid", Process.myPid()).put("partial", 200)
            save(id, data)
            trace("CAPTURE830_VERIFY session=$id oldPid=${data.getInt("pid")} pid=${Process.myPid()}")
        } finally { store.close() }
    }
}
