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
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Bounded source preservation evidence, never a vault opener or a replacement authorization.
 * Integration must drain the real owner and verify the complete layout and aggregate budgets.
 */
internal object VaultSourceInspection {
    const val MAX_BUNDLES = 704
    const val MAX_JOURNAL_BYTES = 32L * 1024 * 1024
    const val MAX_CIPHER_BYTES = 24L * 1024 * 1024
    private const val MAX_ENVELOPE_BYTES = 65_558L
    private const val MAX_ANCHOR_BYTES = 512L
    private val rootNames = setOf("records", "journal.anchor", "journal.db", "journal.db-wal",
        "journal.db-shm", "journal.db-journal", "journal.db.lck")
    private val bundleName = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(record|pending)")

    /** Null root is fixed legacy v1; a UUID selects exactly one v2 source, never a caller path. */
    suspend fun inspect(context: Context, root: UUID? = null): VaultFileResult<Observation> =
        VaultObservationBoundary.read(context) { coroutine ->
            demand(root != VaultRootIdentity.ZERO, VaultFileFailure.InvalidInput)
            acquire(context, root, coroutine)
        }

    private fun acquire(context: Context, root: UUID?, coroutine: CoroutineContext): Observation =
        VaultReadDirectory.openAndroidBase(context).use { base ->
            base.child("credential-vault").use { parent ->
                val result = if (root == null) parent.child("v1").use { scan(it, coroutine) }
                else parent.child("v2").use { container ->
                    val result = container.child(root.toString()).use { scan(it, coroutine) }
                    container.revalidate()
                    result
                }
                parent.revalidate()
                base.revalidate()
                coroutine.ensureActive()
                result
            }
        }

    /** The complete layout reader shares this one work budget across every retained/current root. */
    fun scan(root: VaultReadDirectory, coroutine: CoroutineContext, budget: Budget = Budget()): Observation {
        val state = Scan(coroutine, budget)
        state.directory(root, "", rootNames.size) { name ->
            demand(name in rootNames, VaultFileFailure.CorruptOrUnsafe)
            if (name == "records") root.child(name).use { records -> state.records(records) }
            else {
                val anchor = name == "journal.anchor"
                val limit = if (anchor) MAX_ANCHOR_BYTES else MAX_JOURNAL_BYTES - budget.journalBytes
                val file = root.file(name, limit, coroutine, capture = anchor)
                if (anchor) {
                    state.anchorBytes = file.bytes
                    state.vault = anchorIdentity(checkNotNull(file.copyBytes()) { "Captured anchor bytes missing" })
                } else {
                    state.journalBytes += file.bytes
                    budget.journalBytes += file.bytes
                }
                state.encoder.file(name, file.metadata, file.digest)
            }
        }
        VaultObservationProbe.reached(VaultObservationStep.SourceRead)
        root.revalidate()
        return Observation(root.identity, state.encoder.finish(), state.journalBytes, state.cipherBytes,
            state.anchorBytes, state.bundles, state.vault)
    }

    /** Shared structural anchor decoder; unknown bytes never create an identity or opening authority. */
    internal fun anchorIdentity(bytes: ByteArray): UUID? {
        if (bytes.size != ANCHOR_IDENTITY_BYTES) return null
        val input = ByteBuffer.wrap(bytes)
        if (input.int != ANCHOR_MAGIC || input.get().toInt() != 1) return null
        return UUID(input.long, input.long).takeUnless { it == VaultRootIdentity.ZERO }
    }

    private const val ANCHOR_IDENTITY_BYTES = 21
    private const val ANCHOR_MAGIC = 0x47525649

    /** One synchronous inspection owns these counters; they never escape the acquisition boundary. */
    class Budget {
        var journalBytes = 0L
        var cipherBytes = 0L
        var bundles = 0
    }

    /** Immutable summary only. Unknown anchor content never manufactures an old vault identity. */
    class Observation(
        val directory: VaultDirectoryIdentity,
        val manifest: VaultControlDigest,
        val journalBytes: Long,
        val cipherBytes: Long,
        val anchorBytes: Long,
        val bundles: Int,
        val vault: UUID?,
    ) {
        override fun toString(): String = "VaultSourceObservation"
    }

    private class Scan(val coroutine: CoroutineContext, val budget: Budget) {
        val encoder = VaultManifestEncoder()
        var journalBytes = 0L
        var cipherBytes = 0L
        var anchorBytes = 0L
        var bundles = 0
        var vault: UUID? = null

        fun directory(dir: VaultReadDirectory, name: String, limit: Int, child: (String) -> Unit) {
            val names = dir.entries(limit, coroutine)
            VaultObservationProbe.reached(VaultObservationStep.DirectoryListed)
            encoder.directory(name, dir.metadata, names.size)
            names.forEach { coroutine.ensureActive(); child(it) }
            demand(names == dir.entries(limit, coroutine), VaultFileFailure.Conflict)
            dir.revalidate()
            encoder.endDirectory()
        }

        fun records(records: VaultReadDirectory) = directory(records, "records", MAX_BUNDLES - budget.bundles) { name ->
            demand(bundleName.matches(name) && UUID.fromString(name.substringBefore('.')) != VaultRootIdentity.ZERO,
                VaultFileFailure.CorruptOrUnsafe)
            bundles++
            budget.bundles++
            records.child(name).use { bundle ->
                directory(bundle, name, 1) { payload ->
                    demand(payload == "envelope.bin", VaultFileFailure.CorruptOrUnsafe)
                    val limit = minOf(MAX_ENVELOPE_BYTES, MAX_CIPHER_BYTES - budget.cipherBytes)
                    val file = bundle.file(payload, limit, coroutine)
                    cipherBytes += file.bytes
                    budget.cipherBytes += file.bytes
                    encoder.file(payload, file.metadata, file.digest)
                }
            }
        }
    }
}
