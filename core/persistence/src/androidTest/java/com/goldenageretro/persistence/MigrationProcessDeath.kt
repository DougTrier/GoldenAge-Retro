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
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Archived-schema fixture and independent semantic oracle; absent from production builds. */
internal class MigrationProcessDeath(private val context: Context, private val trace: (String) -> Unit) {
    companion object {
        val cuts = listOf("AfterSnapshot", "AfterMigration", "BeforeManifest", "ManifestTemporarySynced", "AfterManifest", "AfterOpenReply")
    }
    private fun id(session: UUID, role: String) = UUID.nameUUIDFromBytes("$session/$role".toByteArray(Charsets.UTF_8))
    private fun name(session: UUID) = "migration-test-death-$session.db"
    private fun root(session: UUID) = DatabaseGenerations.directory(context, name(session))
    private fun source(session: UUID) = context.getDatabasePath(name(session))
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "migration-death-$session.json")
    private fun generations(session: UUID) = root(session).list()!!.filter { it.startsWith("g-") }.toSet()
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun original(session: UUID) = EditCommand(id(session, "generation"), 1, id(session, "original"), SettingKey.ManualFollow.owner,
        listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
    private fun policy(value: WriterPolicy) { check(value.synchronous == 2L && value.foreignKeys == 1L && value.journal == "wal") }
    private fun save(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size <= 8192)
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
    }

    suspend fun run(session: UUID, cut: String, phase: String) {
        check(cut in cuts && phase in setOf("kill", "verify"))
        if (phase == "kill") kill(session, cut) else verify(session, cut)
    }

    private fun seed(session: UUID): WriterPolicy {
        val file = source(session); check(!file.exists() && !root(session).exists() && !marker(session).exists())
        requireNotNull(file.parentFile).mkdirs()
        val schema = context.assets.open("com.goldenageretro.persistence.StoreDatabase/7.json").bufferedReader()
            .use { JSONObject(it.readText()).getJSONObject("database") }
        val generation = id(session, "generation"); val preset = id(session, "preset")
        val namedSnapshot = id(session, "snapshot"); val draft = id(session, "draft")
        val workspace = id(session, "workspace"); val asset = id(session, "asset"); val original = original(session)
        return BundledSQLiteDriver().open(file.path).use { db ->
            db.execSQL("PRAGMA journal_mode = WAL"); db.execSQL("PRAGMA synchronous = FULL"); db.execSQL("PRAGMA foreign_keys = ON")
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val table = entities.getJSONObject(i)
                fun create(sql: String) = db.execSQL(sql.replace("\${TABLE_NAME}", table.getString("tableName")))
                create(table.getString("createSql"))
                val indices = table.optJSONArray("indices") ?: JSONArray()
                for (j in 0 until indices.length()) create(indices.getJSONObject(j).getString("createSql"))
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL("PRAGMA user_version = 7")
            db.execSQL("INSERT INTO store_meta VALUES (1, '$generation', 5, 1, 0, 1, 124)")
            db.execSQL("INSERT INTO user_field VALUES ('manual.preference.follow', 'global', 'boolean', '0', 1)")
            db.execSQL("INSERT INTO user_field VALUES ('accessibility.reducedMotion', 'global', 'boolean', NULL, 2)")
            db.execSQL("INSERT INTO operation_receipt VALUES ('${original.operationId}', '${original.canonicalDigest()}', 1, 1, 124)")
            db.execSQL("INSERT INTO undo_operation VALUES ('${original.operationId}', 1, ${System.currentTimeMillis()}, 256, 0)")
            db.execSQL("INSERT INTO undo_field VALUES ('${original.operationId}', 'manual.preference.follow', 'global', 'boolean', NULL, 0, 1)")
            db.execSQL("INSERT INTO managed_asset VALUES ('$asset', '${"e".repeat(64)}', 32)")
            db.execSQL("INSERT INTO user_field VALUES ('appearance.wallpaper', 'global', 'asset', '$asset', 3)")
            db.execSQL("INSERT INTO preset VALUES ('$preset', 'Retained setup', 4, '$namedSnapshot', NULL)")
            db.execSQL("INSERT INTO preset_snapshot VALUES ('$namedSnapshot', '$preset', 3)")
            db.execSQL("INSERT INTO preset_field VALUES ('$namedSnapshot', 'appearance.wallpaper', 'asset', '$asset', 3)")
            db.execSQL("INSERT INTO editor_draft VALUES ('$draft', '$workspace', 'AppearancePreview', 5)")
            db.execSQL("INSERT INTO editor_draft_field VALUES ('$draft', 'appearance.wallpaper', 'asset', 3, NULL, NULL, '$asset')")
            for ((owner, ownerId) in listOf("Current" to "global", "Named" to namedSnapshot.toString(), "Draft" to draft.toString()))
                db.execSQL("INSERT INTO asset_reference VALUES ('$owner', '$ownerId', 'appearance.wallpaper', '$asset')")
            fun number(sql: String) = db.prepare(sql).use { check(it.step()); it.getLong(0) }
            fun text(sql: String) = db.prepare(sql).use { check(it.step()); it.getText(0) }
            val actual = WriterPolicy(number("PRAGMA synchronous"), number("PRAGMA foreign_keys"), text("PRAGMA journal_mode"), text("SELECT sqlite_version()"))
            policy(actual)
            db.execSQL("PRAGMA wal_checkpoint(TRUNCATE)")
            actual
        }
    }

    private suspend fun kill(session: UUID, cut: String) {
        val sourcePolicy = seed(session)
        val data = JSONObject().put("format", 1).put("schema", 7).put("session", session.toString())
            .put("family", "LegacyMigration").put("cut", cut).put("pid", Process.myPid())
            .put("api", Build.VERSION.SDK_INT).put("abi", Build.SUPPORTED_ABIS.first())
            .put("sourceHash", hash(source(session).readBytes())).put("fingerprint", DatabaseGenerations.fingerprint(source(session), 7))
            .put("sync", sourcePolicy.synchronous).put("fk", sourcePolicy.foreignKeys).put("journal", sourcePolicy.journal)
            .put("sqlite", sourcePolicy.sqliteVersion).put("reached", false).put("acknowledged", false)
        save(marker(session), data)
        val steps = mutableListOf<String>()
        fun terminate() {
            check(steps.last() == cut && steps.size <= 16)
            data.put("reached", true).put("steps", JSONArray(steps))
            data.put("generations", JSONArray(generations(session).sorted()))
            val pointer = File(root(session), "active.record")
            if (pointer.exists()) data.put("selectorHash", hash(pointer.readBytes()))
            save(marker(session), data)
            trace("MIGRATION_CUT_REACHED session=$session family=LegacyMigration cut=$cut pid=${Process.myPid()} sourceWriter=$sourcePolicy")
            Process.killProcess(Process.myPid()); error("Process.killProcess returned")
        }
        UpgradeProbe.onStep = { step ->
            check(steps.size < 16); steps += step.name
            if (step.name == cut) terminate()
        }
        val store = DurableStore.open(context, name(session))
        val opened = store.snapshot(); policy(opened.writerPolicy)
        check(cut == "AfterOpenReply")
        data.put("acknowledged", true); steps += "AfterOpenReply"
        terminate() // No store close or exception unwinding in the killed process.
    }

    private fun preserved(session: UUID, data: JSONObject) {
        check(DatabaseGenerations.version(source(session)) == 7)
        check(hash(source(session).readBytes()) == data.getString("sourceHash"))
        check(DatabaseGenerations.fingerprint(source(session), 7) == data.getString("fingerprint"))
    }

    private suspend fun semantics(session: UUID, store: DurableStore, rotated: Boolean, later: Boolean) {
        val snapshot = store.snapshot(); policy(snapshot.writerPolicy)
        check((snapshot.generation != id(session, "generation")) == rotated)
        check(snapshot.epoch == if (rotated) 2L else 1L)
        check(snapshot.revision == if (later) 6L else 5L)
        val asset = id(session, "asset")
        for (key in SettingKey.entries) check(snapshot.fields[key] == when (key) {
            SettingKey.ManualFollow -> FieldState(later, if (later) 6 else 1)
            SettingKey.ReducedMotion -> FieldState(null, 2)
            SettingKey.Wallpaper -> FieldState(FieldValue.Asset(asset), 3)
            else -> FieldState(null, 0)
        })
        val named = requireNotNull(store.namedPreset(id(session, "preset")))
        check(store.namedPresets().size == 1 && named.name == "Retained setup" && named.revision == 4L && named.previous == null)
        check(named.current == NamedSnapshot(id(session, "snapshot"), 3, mapOf(SettingKey.Wallpaper to FieldState(FieldValue.Asset(asset), 3))))
        val draft = requireNotNull(store.draft(id(session, "draft")))
        check(store.drafts().size == 1 && draft.revision == 5L && draft.inspectionOnly && draft.conflicts.isEmpty())
        check(draft.content.workspaceId == id(session, "workspace") && draft.content.kind == DraftKind.AppearancePreview)
        val field = draft.content.fields.single()
        check(field.key == SettingKey.Wallpaper && field.baseRevision == 3L && field.preview == FieldValue.Asset(asset))
        for (owner in listOf(AssetOwnerKind.Current, AssetOwnerKind.Named, AssetOwnerKind.Draft))
            check(store.assets().protection(asset).references[owner] == 1L)
        check(store.undoHistory().map { it.operationId }.toSet() == setOf(id(session, "original")) + if (later) setOf(id(session, "later")) else emptySet())
        check(store.navigationSlots().isEmpty() && store.navigationStatus() == NavigationStatus(snapshot.generation, 0, 1))
    }

    private suspend fun verify(session: UUID, cut: String) {
        val file = marker(session); check(file.isFile && file.length() in 1..8192)
        val data = JSONObject(file.readText(Charsets.UTF_8))
        check(data.getInt("format") == 1 && data.getInt("schema") == 7 && data.getString("family") == "LegacyMigration")
        check(data.getString("session") == session.toString() && data.getString("cut") == cut && data.getBoolean("reached"))
        check(data.getInt("pid") != Process.myPid() && data.getInt("api") == Build.VERSION.SDK_INT && data.getString("abi") == Build.SUPPORTED_ABIS.first())
        check(data.getBoolean("acknowledged") == (cut == "AfterOpenReply"))
        val sourcePolicy = WriterPolicy(data.getLong("sync"), data.getLong("fk"), data.getString("journal"), data.getString("sqlite")); policy(sourcePolicy)
        val steps = data.getJSONArray("steps")
        check((0 until steps.length()).map { steps.getString(it) } == cuts.take(cuts.indexOf(cut) + 1))
        val recorded = data.getJSONArray("generations"); val retained = (0 until recorded.length()).map { recorded.getString(it) }.toSet()
        check(generations(session) == retained && retained.size == if (cut == "AfterSnapshot") 1 else 2)
        preserved(session, data)
        val versions = retained.map { directory ->
            val retainedFile = DatabaseGenerations.database(root(session), UUID.fromString(directory.removePrefix("g-")))
            val version = DatabaseGenerations.version(retainedFile)
            check(DatabaseGenerations.fingerprint(retainedFile, 7) == data.getString("fingerprint"))
            version
        }.sorted()
        check(versions == if (cut == "AfterSnapshot") listOf(7) else listOf(7, DatabaseGenerations.VERSION))
        val rotated = cut !in setOf("AfterManifest", "AfterOpenReply")
        var store = DurableStore.open(context, name(session))
        try {
            var selected: RecoveryCandidate? = null; var recovered: RecoveryApplied? = null
            val operation = id(session, "recovery")
            if (rotated) {
                var refused = false
                try { store.snapshot() } catch (_: DatabaseRecoveryRequired) { refused = true }
                check(refused && generations(session) == retained)
                check(!File(root(session), "active.record").exists() && !File(root(session), "published.marker").exists())
                preserved(session, data)
                store.inspectRecovery()
                val inventory = store.inspectRecoveryMetadata()
                check(!inventory.truncated && inventory.unsafe.isEmpty() && inventory.unsafeGenerations.isEmpty())
                if (cut == "ManifestTemporarySynced") {
                    val pending = inventory.pending.single(); check(pending.slot == MetadataSlot(MetadataKind.Selector))
                    check(store.discardRecoveryMetadata(pending) == MetadataDiscardResult.Removed)
                    check(store.discardRecoveryMetadata(pending) == MetadataDiscardResult.AlreadyAbsent)
                    check(generations(session) == retained); preserved(session, data)
                    trace("MIGRATION_METADATA session=$session explicitDiscard=true idempotent=true generationsPreserved=true")
                } else check(inventory.pending.isEmpty())
                selected = store.inspectRecovery().candidates.single { it.physicalGeneration == null }
                check(selected.schema == 7 && selected.readability == RecoveryReadability.Readable && selected.fingerprint == data.getString("fingerprint"))
                recovered = store.recover(selected, operation); check(recovered.revision == 5L)
                check(store.edit(original(session)) == EditResult.WrongGeneration)
            } else {
                check(hash(File(root(session), "active.record").readBytes()) == data.getString("selectorHash"))
                semantics(session, store, false, false)
                check(store.edit(original(session)) == EditResult.Durable(original(session).operationId, 1))
                check(generations(session) == retained)
            }
            semantics(session, store, rotated, false); preserved(session, data)
            val before = store.snapshot()
            val later = EditCommand(before.generation, before.epoch, id(session, "later"), SettingKey.ManualFollow.owner,
                listOf(FieldEdit(SettingKey.ManualFollow, 1, true)))
            check(store.edit(later) == EditResult.Durable(later.operationId, 6))
            if (selected != null) { store.inspectRecovery(); check(store.recover(selected, operation) == recovered) }
            else check(store.edit(original(session)) == EditResult.Durable(original(session).operationId, 1))
            semantics(session, store, rotated, true); preserved(session, data)
            val active = DatabaseGenerations.activeFile(context, name(session)); val finalGenerations = generations(session)
            store.close(); store = DurableStore.open(context, name(session))
            semantics(session, store, rotated, true); preserved(session, data)
            check(DatabaseGenerations.activeFile(context, name(session)) == active && generations(session) == finalGenerations)
            trace("MIGRATION_VERIFIED session=$session family=LegacyMigration cut=$cut oldPid=${data.getInt("pid")} newPid=${Process.myPid()} " +
                "sourcePreserved=true explicitRecovery=$rotated exactRetry=true laterIntentPreserved=true sourceWriter=$sourcePolicy reopenedWriter=${store.snapshot().writerPolicy} steps=$steps")
        } finally { store.close() }
        deleteTestDatabase(context, name(session)); check(file.delete())
    }
}
