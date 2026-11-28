/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.Context
import android.content.ContextWrapper
import com.goldenageretro.persistence.*
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.util.UUID

/** Both real databases live inside one exact synthetic session, never ordinary app data. */
internal class ProviderActivationFixture(session: UUID = UUID.randomUUID(), create: Boolean = true) {
    val vault = VaultJournalFixture(session, create)
    private val ordinaryContext = object : ContextWrapper(vault.context) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = vault.sandbox
        override fun getDatabasePath(name: String): File {
            if (name in setOf("provider-integration.db", "provider-other.db")) return File(vault.sandbox, name)
            // Room resolves its generated absolute candidate through Context as well.
            val candidate = File(name).canonicalFile
            require(File(name).isAbsolute && candidate.toPath().startsWith(vault.sandbox.canonicalFile.toPath()))
            require(candidate.name == "database.db")
            return candidate
        }
    }
    var ordinary = ProviderStore.open(ordinaryContext, "provider-integration.db")
        private set
    val owner: VaultJournal get() = checkNotNull(vault.owner)

    suspend fun <T> withOtherStore(action: suspend (ProviderStore) -> T): T {
        val other = ProviderStore.open(ordinaryContext, "provider-other.db")
        return try { action(other) } finally { other.close() }
    }

    fun configuration(id: UUID = UUID.randomUUID(), name: String = "Synthetic", enabled: Boolean = false,
        origin: String = "https://example.com"): ProviderConnection = checkNotNull(ProviderConnection.create(
        id, name, enabled, origin, ProviderNetworkScope.PublicInternet, ProviderAuthentication.Bearer))

    suspend fun request(config: ProviderConnection, expected: Long = 0): SecretRequest {
        success(owner.bindProviderStore(ordinary))
        return vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()), expectedBinding = expected)
    }

    suspend fun put(config: ProviderConnection, reference: ProviderCredentialReference?, expected: Long = 0,
        operation: UUID = UUID.randomUUID()): ProviderResult {
        val status = ordinary.status()
        return ordinary.change(ProviderCommand(status.generation, status.epoch, operation, expected, ProviderMutation.Put(config, reference)))
    }
    suspend fun commit(request: SecretRequest, config: ProviderConnection, expected: Long = request.identity.expectedBindingRevision): StagedCredential {
        val staged = success(vault.stage(request))
        val handle = ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
        check(put(config, handle, expected, request.identity.operation) is ProviderResult.Durable)
        return staged
    }
    suspend fun reconcile(request: SecretRequest) = owner.reconcileProvider(request.identity.epoch, request.identity.operation, ordinary)
    suspend fun reopen() {
        ordinary.close(); ordinary = ProviderStore.open(ordinaryContext, "provider-integration.db")
        success(vault.reopen())
    }
    suspend fun finish(passed: Boolean) {
        VaultJournalProbe.callback = null
        ordinary.close()
        if (passed) vault.close() else vault.owner?.let { success(it.close()) }
    }
}
