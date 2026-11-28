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
import android.os.Bundle
import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import org.json.JSONObject

/** Host terminates the owned guest VM. No self-kill, post-cut marker write, close or unwind. */
internal class PowerBoundary(private val context: Context, private val trace: (String) -> Unit) {
    suspend fun run(args: Bundle): String {
        check(args.getString("powerHarness") == "owned-avd-power-v1")
        val sessionText = requireNotNull(args.getString("session"))
        val session = uuid(sessionText)
        val family = DeathFamily.valueOf(requireNotNull(args.getString("family")))
        val cut = requireNotNull(args.getString("cut"))
        check(cut in setOf(family.cuts()[2], "AfterDurableReply")) { "Unsupported power family/cut" }
        val phase = requireNotNull(args.getString("phase")); check(phase in setOf("arm", "verify"))
        val expectedBoot = requireNotNull(args.getString("oldBoot")); uuid(expectedBoot)
        // All mode/identity arguments are validated before touching a fixture.
        if (phase == "arm") arm(session, family, cut, expectedBoot) else verify(session, family, cut, expectedBoot)
        check(phase == "verify") { "Power cut was not performed" }
        return "power/$session/$family/$cut"
    }

    private fun uuid(text: String): UUID = UUID.fromString(text).also { check(it.toString() == text) }
    private fun boot(): String = File("/proc/sys/kernel/random/boot_id").readText().trim().also { uuid(it) }
    private fun name(session: UUID) = "persistence-test-power-$session.db"
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "persistence-power-$session.json")
    private fun policy(value: WriterPolicy) {
        check(value.synchronous == 2L && value.foreignKeys == 1L && value.journal == "wal")
        check(value.sqliteVersion.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")))
    }

    private suspend fun arm(session: UUID, family: DeathFamily, cut: String, oldBoot: String) {
        check(boot() == oldBoot) { "Host/guest boot mismatch" }
        val file = marker(session)
        check(!file.exists() && !DatabaseGenerations.directory(context, name(session)).exists()) { "Fixture already exists" }
        val store = DurableStore.open(context, name(session))
        val initial = store.snapshot(); policy(initial.writerPolicy); check(initial.revision == 0L)
        val subject = ProcessDeathScenario(family, session, initial.generation, initial.epoch)
        subject.prepare(store)
        val data = JSONObject().put("format", 1).put("schema", DatabaseGenerations.VERSION).put("session", session.toString())
            .put("family", family.name).put("cut", cut).put("oldBoot", oldBoot)
            .put("api", Build.VERSION.SDK_INT).put("abi", Build.SUPPORTED_ABIS.first())
            .put("generation", initial.generation.toString()).put("epoch", initial.epoch)
            .put("operation", subject.operationId.toString()).put("digest", subject.digest)
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size <= 8192)
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
        val directory = Os.open(context.noBackupFilesDir.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try { check(OsConstants.S_ISDIR(Os.fstat(directory).st_mode)); Os.fsync(directory) } finally { Os.close(directory) }

        var writer: WriterPolicy? = null
        val steps = mutableListOf<String>()
        fun hold(acknowledged: Boolean): Nothing {
            val actual = requireNotNull(writer); policy(actual)
            check(steps.first() == "BeforeBegin" && steps.last() == cut && steps.size <= 32)
            // This signal has no file write/fsync. Host records it, then destroys the exact QEMU process.
            trace("POWER_CUT_READY session=$session family=$family cut=$cut boot=$oldBoot pid=${Process.myPid()} " +
                "ack=$acknowledged operation=${subject.operationId} revision=${subject.revision} digest=${subject.digest} " +
                "sync=${actual.synchronous} fk=${actual.foreignKeys} journal=${actual.journal} sqlite=${actual.sqliteVersion} steps=${steps.joinToString(",")}")
            CountDownLatch(1).await()
            error("Power-cut hold unexpectedly returned")
        }
        TransactionProbe.onStep = { step, actual ->
            if (actual != null) writer = actual
            check(steps.size < 32); steps += step.name
            if (step.name == cut) hold(false)
        }
        subject.execute(store)
        check(cut == "AfterDurableReply") { "Partial cut not reached" }
        steps += "AfterDurableReply"
        hold(true)
    }

    private suspend fun verify(session: UUID, family: DeathFamily, cut: String, oldBoot: String) {
        val newBoot = boot(); check(newBoot != oldBoot) { "Cold boot required" }
        val file = marker(session); check(file.isFile && file.length() in 1..8192)
        val data = JSONObject(file.readText(Charsets.UTF_8))
        check(data.getInt("format") == 1 && data.getInt("schema") == DatabaseGenerations.VERSION)
        check(data.getString("session") == session.toString() && data.getString("family") == family.name)
        check(data.getString("cut") == cut && data.getString("oldBoot") == oldBoot)
        check(data.getInt("api") == Build.VERSION.SDK_INT && data.getString("abi") == Build.SUPPORTED_ABIS.first())
        check(DatabaseGenerations.activeFile(context, name(session)).isFile) { "Existing fixture required" }
        val generation = uuid(data.getString("generation")); val epoch = data.getLong("epoch")
        val subject = ProcessDeathScenario(family, session, generation, epoch)
        check(subject.operationId.toString() == data.getString("operation") && subject.digest == data.getString("digest"))
        val store = DurableStore.open(context, name(session))
        try {
            val reopened = store.snapshot(); policy(reopened.writerPolicy)
            check(reopened.generation == generation && reopened.epoch == epoch)
            val committed = cut == "AfterDurableReply"
            subject.verify(store, if (committed) 1 else 0)
            subject.execute(store); subject.verify(store, 1)
            subject.advance(store)
            subject.execute(store); subject.verify(store, 2)
            trace("POWER_VERIFIED session=$session family=$family cut=$cut oldBoot=$oldBoot newBoot=$newBoot " +
                "committed=$committed exactRetry=true laterEditPreserved=true writer=${reopened.writerPolicy}")
        } finally { store.close() }
        deleteTestDatabase(context, name(session)); check(file.delete())
    }
}
