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
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import org.json.JSONObject

/** Actual commit loss and fresh-process retry of the exact conditional reference-maintenance substep. */
internal class ProviderClearProcessDeath(private val context: Context, private val trace: (String) -> Unit) {
    companion object {
        val cuts = listOf("BeforeBegin", "AfterPreconditions", "AfterRecordWrite", "BeforeCommit", "AfterCommitBeforeReply", "AfterDurableReply")
    }
    private fun id(session: UUID, role: String) = UUID.nameUUIDFromBytes("$session/$role".toByteArray(Charsets.UTF_8))
    private fun name(session: UUID) = "persistence-test-provider-clear-$session.db"
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "provider-clear-death-$session.json")
    private fun reference(session: UUID) = ProviderCredentialReference(id(session, "vault"), id(session, "secret"), 1)
    private fun config(session: UUID, neighbor: Boolean = false, later: Boolean = false) = checkNotNull(ProviderConnection.create(
        id(session, if (neighbor) "neighbor" else "provider"), if (later) "Later retained label" else "Synthetic", later,
        "https://example.com", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Bearer))

    suspend fun run(session: UUID, cut: String, phase: String) {
        if (phase == "kill") kill(session, cut) else verify(session, cut)
    }
    private suspend fun put(store: ProviderStore, session: UUID, neighbor: Boolean = false,
        later: Boolean = false, next: ProviderCredentialReference = reference(session)): ProviderCommand {
        val configuration = config(session, neighbor, later); val actual = store.read(configuration.providerId)
        val command = ProviderCommand(actual.status.generation, actual.status.epoch,
            id(session, if (neighbor) "neighbor-put" else if (later) "later-put" else "initial-put"), actual.record?.revision ?: 0,
            ProviderMutation.Put(configuration, next))
        check(store.change(command) is ProviderResult.Durable); return command
    }
    private suspend fun kill(session: UUID, cut: String) {
        check(!marker(session).exists()); check(!DatabaseGenerations.directory(context, name(session)).exists())
        val store = ProviderStore.open(context, name(session)); val first = put(store, session); put(store, session, neighbor = true)
        val before = store.status(); check(before.revision == 2L)
        val evidence = JSONObject().put("session", session).put("cut", cut).put("pid", Process.myPid())
            .put("generation", first.generation).put("epoch", first.epoch)
        fun terminate() {
            val bytes = evidence.toString().toByteArray(Charsets.UTF_8); check(bytes.size in 1..4096)
            val fd = Os.open(marker(session).path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
            FileOutputStream(fd).use { it.write(bytes); it.fd.sync() }
            trace("CUT_REACHED session=$session family=ProviderReferenceClear cut=$cut pid=${Process.myPid()}")
            Process.killProcess(Process.myPid()); error("Process kill returned")
        }
        TransactionProbe.onStep = { step, policy ->
            if (policy != null) check(policy.synchronous == 2L && policy.foreignKeys == 1L && policy.journal == "wal")
            if (step.name == cut) terminate()
        }
        check(store.clearCredentialReference(id(session, "provider"), reference(session)) == ProviderReferenceClear.Cleared)
        if (cut == "AfterDurableReply") terminate()
        error("Conditional clear cut not reached")
    }
    private suspend fun verify(session: UUID, cut: String) {
        val evidence = read(marker(session)); check(evidence.getString("session") == session.toString() && evidence.getString("cut") == cut)
        check(evidence.getInt("pid") != Process.myPid())
        val store = ProviderStore.open(context, name(session)); var passed = false
        try {
            val committed = cut in setOf("AfterCommitBeforeReply", "AfterDurableReply")
            val provider = id(session, "provider"); val old = reference(session)
            val actual = store.read(provider); val row = checkNotNull(actual.record)
            check(row.reference == if (committed) null else old)
            check(row.revision == if (committed) 3L else 1L); check(actual.status.revision == if (committed) 3L else 2L)
            check(row.configuration.encode().contentEquals(config(session).encode()))
            val neighbor = checkNotNull(store.read(id(session, "neighbor")).record)
            check(neighbor.reference == old && neighbor.revision == 2L)
            check(neighbor.configuration.encode().contentEquals(config(session, neighbor = true).encode()))
            check(store.clearCredentialReference(provider, old) == if (committed) ProviderReferenceClear.NotCurrent else ProviderReferenceClear.Cleared)
            check(store.status().revision == 3L)
            val first = ProviderCommand(UUID.fromString(evidence.getString("generation")), evidence.getLong("epoch"),
                id(session, "initial-put"), 0, ProviderMutation.Put(config(session), old))
            check(store.change(first) == ProviderResult.Durable(first.operationId, 1L)); check(store.read(provider).record?.reference == null)
            val next = old.copy(generation = id(session, "replacement"), secretRevision = 2)
            put(store, session, later = true, next = next)
            check(store.clearCredentialReference(provider, old) == ProviderReferenceClear.NotCurrent)
            val later = checkNotNull(store.read(provider).record)
            check(later.reference == next && later.revision == 4L && later.configuration.encode().contentEquals(config(session, later = true).encode()))
            store.withCredentialReferences(old) { check(it) } // Neighbor aliases remain; this cannot certify Forget.
            trace("RECOVERED session=$session family=ProviderReferenceClear cut=$cut oldPid=${evidence.getInt("pid")} newPid=${Process.myPid()} " +
                "exactConditionalRetry=true receiptsRetained=true laterIntentPreserved=true neighborUnchanged=true")
            passed = true
        } finally { store.close() }
        if (passed) { deleteTestDatabase(context, name(session)); check(marker(session).delete()) }
    }
    private fun read(file: File): JSONObject {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        return FileInputStream(fd).use { input ->
            val stat = Os.fstat(fd)
            check(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid() && stat.st_nlink == 1L && stat.st_size in 1..4096)
            val bytes = ByteArray(stat.st_size.toInt()); var offset = 0
            while (offset < bytes.size) { val n = input.read(bytes, offset, bytes.size - offset); check(n > 0); offset += n }
            check(input.read() == -1); JSONObject(bytes.toString(Charsets.UTF_8))
        }
    }
}
