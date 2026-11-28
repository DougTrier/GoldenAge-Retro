/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderCredentialReference
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.util.UUID
import org.json.JSONObject

/** Bounded synthetic legacy-schema setup and exact retained-row/material observations. */
internal object VaultRevisionFixtures {
    suspend fun activate(f: ProviderActivationFixture, config: ProviderConnection,
        prior: ProviderCredentialReference? = null): ProviderCredentialReference {
        success(f.owner.bindProviderStore(f.ordinary))
        val revision = f.ordinary.read(config.providerId).record?.revision ?: 0
        return f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()),
            expectedBinding = revision, expectedSecret = prior?.secretRevision ?: 0).use {
            val staged = f.commit(it, config); success(f.reconcile(it))
            ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
        }
    }
    suspend fun schemaTwo(f: ProviderActivationFixture) {
        f.vault.closeOwner()
        val json = InstrumentationRegistry.getInstrumentation().targetContext.assets
            .open("com.goldenageretro.security.VaultDatabase/2.json").bufferedReader().use { JSONObject(it.readText()) }
        val identity = json.getJSONObject("database").getString("identityHash")
        f.vault.execute("ALTER TABLE secret_bindings DROP COLUMN secretRevision")
        f.vault.execute("UPDATE vault_meta SET schemaVersion=2")
        f.vault.execute("UPDATE room_master_table SET identity_hash='$identity' WHERE id=42")
        f.vault.execute("PRAGMA user_version=2")
    }
    fun scalar(f: ProviderActivationFixture, sql: String): Long = f.vault.query { db ->
        db.prepare(sql).use { check(it.step()); it.getLong(0) }
    }
    fun highWater(f: ProviderActivationFixture, provider: UUID): Long = f.vault.query { db ->
        db.prepare("SELECT secretRevision FROM secret_bindings WHERE binding=?").use {
            it.bindBlob(1, VaultSql.bytes(provider)); check(it.step()); it.getLong(0)
        }
    }
    fun rows(f: ProviderActivationFixture): Map<String, List<String>> {
        val columns = mapOf(
            "vault_meta" to "id,vaultId,admissionEpoch,revision,nextOrdinal,retiredThrough,recoveryState",
            "admission_epochs" to "epoch,ordinal,keyId,state",
            "secret_bindings" to "binding,purpose,bindingRevision,currentGeneration",
            "secret_generations" to "generation,binding,secretRevision,keyId,recordId,envelopeVersion,state,originEpoch,originOperation,encodedBytes,lastError",
            "secret_operations" to "epoch,operation,ordinal,kind,binding,expectedBindingRevision,expectedSecretRevision,requestMac,generation,phase,ordinaryReferenceReceipt,terminalResult,encodedBytes",
            "provider_authority" to "id,namespace",
        )
        return columns.mapValues { (table, fields) ->
            val expression = fields.split(',').joinToString(" || '|' || ") { "quote($it)" }
            f.vault.query { db -> db.prepare("SELECT $expression FROM $table").use {
                buildList { while (it.step()) add(it.getText(0)) }.sorted()
            } }
        }
    }
    fun materials(f: ProviderActivationFixture): List<Pair<GenerationKey, ByteArray>> = f.vault.query { db ->
        db.prepare("SELECT keyId,recordId FROM secret_generations WHERE state IN (2,3,4,5) ORDER BY generation").use {
            buildList { while (it.step()) {
                val key = GenerationKey(VaultSql.id(it.getBlob(0)))
                val file = File(f.vault.directory, "records/${VaultSql.id(it.getBlob(1))}.record/envelope.bin")
                add(key to file.readBytes())
            } }
        }
    }

}
