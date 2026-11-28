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
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Manual native scenario, deliberately without JUnit annotations; only the explicit752 runner dispatch invokes it. */
internal class KnownGoodCopyProcessDeath752Test(private val context: Context, private val trace: (String) -> Unit) {
    suspend fun run(args: Bundle): String {
        check(args.getString("knownGoodCopyHarness752") == "owned-app-only752-v1")
        check(!args.containsKey("faultHarness") && !args.containsKey("powerHarness") && !args.containsKey("class"))
        check(context.packageName == "com.goldenageretro.persistence.test")
        val text = requireNotNull(args.getString("session"))
        val session = UUID.fromString(text).also { check(it.toString() == text) }
        val cut = KnownGoodCopy.Step.valueOf(requireNotNull(args.getString("cut")))
        val phase = requireNotNull(args.getString("phase"))
        check(phase in setOf("kill", "verify"))
        if (phase == "kill") kill(session, cut) else verify(session, cut)
        check(phase == "verify") { "Expected process death was not reached" }
        return "$session/${cut.name}"
    }

    private fun name(session: UUID) = "persistence-test-kg752-$session.db"
    private fun markers(session: UUID) = File(context.noBackupFilesDir, "kgcopy752-$session")
    private fun witness(session: UUID) = File(context.noBackupFilesDir, "kgcopy-death752-$session.json")
    private fun boot() = File("/proc/sys/kernel/random/boot_id").readText().trim()
    private fun hash(file: File): String {
        DatabaseGenerations.regular(file)
        check(file.length() in 1..64L * 1024 * 1024)
        return hash(file.readBytes())
    }
    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun save(session: UUID, value: JSONObject) {
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= 8192)
        FileOutputStream(witness(session)).use { it.write(bytes); it.fd.sync() }
        DatabaseGenerations.syncDirectory(context.noBackupFilesDir)
    }
    private suspend fun set(store: DurableStore, key: SettingKey, value: Boolean) {
        val before = store.snapshot()
        check(store.edit(EditCommand(before.generation, before.epoch, UUID.randomUUID(), key.owner,
            listOf(FieldEdit(key, before.fields.getValue(key).revision, value)))) is EditResult.Durable)
    }

    private suspend fun kill(session: UUID, cut: KnownGoodCopy.Step) {
        val namespace = DatabaseGenerations.directory(context, name(session))
        check(!namespace.exists() && !markers(session).exists() && !witness(session).exists())
        val store = DurableStore.open(context, name(session))
        val initial = store.snapshot()
        check(initial.writerPolicy.synchronous == 2L && initial.writerPolicy.foreignKeys == 1L)
        check(initial.writerPolicy.journal == "wal")
        set(store, SettingKey.ManualFollow, false)
        set(store, SettingKey.ReducedMotion, false)
        val baseline = store.snapshot()
        check(KnownGoodGeneration.record(context, markers(session), name(session)))
        val physical = requireNotNull(KnownGoodGeneration.active(context, name(session)))
        val copy = KnownGoodCopy.file(context, name(session), markers(session))
        val originalHash = hash(copy) // Independent, closed copy; never the live database.
        set(store, SettingKey.ReducedMotion, true)
        val live = store.snapshot()
        check(KnownGoodGeneration.active(context, name(session)) == physical)
        check(copy.setLastModified(System.currentTimeMillis() - 2 * KnownGoodCopy.MIN_REFRESH_MILLIS))
        val data = JSONObject().put("format", 1).put("schema", DatabaseGenerations.VERSION)
            .put("session", session.toString()).put("cut", cut.name).put("boot", boot())
            .put("pid", Process.myPid()).put("physical", physical.toString()).put("logical", live.generation.toString())
            .put("baselineRevision", baseline.revision).put("liveRevision", live.revision)
            .put("oldCopyHash", originalHash).put("reached", false).put("refreshAcknowledged", false)
        save(session, data)
        val steps = mutableListOf<String>()
        KnownGoodCopy.probe = { actual ->
            check(steps.size < 2)
            steps += actual.name
            if (actual == cut) {
                val prepared = if (cut == KnownGoodCopy.Step.BeforePublication)
                    File(requireNotNull(copy.parentFile), "database.tmp") else copy
                val preparedHash = hash(prepared)
                check(preparedHash != originalHash)
                if (cut == KnownGoodCopy.Step.BeforePublication) check(hash(copy) == originalHash)
                data.put("reached", true).put("steps", JSONArray(steps)).put("preparedHash", preparedHash)
                    .put("atCutCopyHash", hash(copy)).put("atCutCopyTime", copy.lastModified())
                save(session, data)
                trace("KNOWN_GOOD_COPY_CUT752 session=$session cut=${cut.name} pid=${Process.myPid()} ack=false")
                Process.killProcess(Process.myPid())
                error("Process.killProcess returned")
            }
        }
        try {
            KnownGoodGeneration.record(context, markers(session), name(session))
            error("Expected process death did not happen")
        } finally { KnownGoodCopy.probe = null }
    }

    private suspend fun verify(session: UUID, cut: KnownGoodCopy.Step) {
        val file = witness(session)
        DatabaseGenerations.regular(file)
        check(file.length() in 1..8192)
        val data = JSONObject(file.readText(Charsets.UTF_8))
        check(data.getInt("format") == 1 && data.getInt("schema") == DatabaseGenerations.VERSION)
        check(data.getString("session") == session.toString() && data.getString("cut") == cut.name)
        check(data.getBoolean("reached") && !data.getBoolean("refreshAcknowledged"))
        check(data.getInt("pid") != Process.myPid() && data.getString("boot") == boot())
        val expectedSteps = if (cut == KnownGoodCopy.Step.BeforePublication) listOf(cut.name)
            else listOf(KnownGoodCopy.Step.BeforePublication.name, cut.name)
        check(data.getJSONArray("steps").toString() == JSONArray(expectedSteps).toString())
        val physical = UUID.fromString(data.getString("physical"))
        val copy = KnownGoodCopy.file(context, name(session), markers(session))
        val expectedHash = data.getString(if (cut == KnownGoodCopy.Step.BeforePublication) "oldCopyHash" else "preparedHash")
        check(hash(copy) == expectedHash && copy.lastModified() == data.getLong("atCutCopyTime"))
        check(KnownGoodGeneration.active(context, name(session)) == physical)
        check(KnownGoodGeneration.recorded(markers(session)) == physical)
        var store = DurableStore.open(context, name(session))
        try {
            val live = store.snapshot()
            check(live.generation.toString() == data.getString("logical") && live.revision == data.getLong("liveRevision"))
            check(live.fields.getValue(SettingKey.ManualFollow).value == FieldValue.BooleanValue(false))
            check(live.fields.getValue(SettingKey.ReducedMotion).value == FieldValue.BooleanValue(true))
        } finally { store.close() }
        val source = DatabaseGenerations.database(DatabaseGenerations.directory(context, name(session)), physical)
        DatabaseGenerations.regular(source)
        val damage = "752 damaged disposable closed fixture".toByteArray(Charsets.US_ASCII)
        FileOutputStream(source).use { it.write(damage); it.fd.sync() }
        val restored = KnownGoodGeneration.rollBack(context, markers(session), name(session))
        check(restored is KnownGoodGeneration.RollBack.CopyRestored && restored.replaced == physical)
        check(restored.to != physical && KnownGoodGeneration.active(context, name(session)) == restored.to)
        store = DurableStore.open(context, name(session))
        try {
            val recovered = store.snapshot()
            val after = cut == KnownGoodCopy.Step.AfterPublication
            check(recovered.fields.getValue(SettingKey.ManualFollow).value == FieldValue.BooleanValue(false))
            check(recovered.fields.getValue(SettingKey.ReducedMotion).value == FieldValue.BooleanValue(after))
            check(recovered.revision == data.getLong(if (after) "liveRevision" else "baselineRevision"))
        } finally { store.close() }
        check(hash(source) == hash(damage) && hash(copy) == expectedHash)
        check(copy.lastModified() == data.getLong("atCutCopyTime"))
        data.put("verified", true).put("verifiedPid", Process.myPid()).put("restoredPhysical", restored.to.toString())
            .put("retainedCopyHash", hash(copy)).put("retainedDamageHash", hash(source))
        save(session, data)
        trace("KNOWN_GOOD_COPY_VERIFY752 session=$session cut=${cut.name} oldPid=${data.getInt("pid")} pid=${Process.myPid()}")
    }
}
