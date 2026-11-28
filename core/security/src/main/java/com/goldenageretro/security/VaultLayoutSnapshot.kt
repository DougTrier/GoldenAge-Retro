/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Collections

/** The only admitted control names. Neither slot nor parser success confers live authority. */
internal enum class VaultControlSlot(val fileName: String, val directory: Boolean) {
    Selected("selected.bin", false), Replacement("replacement.bin", false), Completed("completed.bin", false),
    SelectedPending("selected.pending", true), ReplacementPending("replacement.pending", true),
    CompletedPending("completed.pending", true), Retained0("retained-control-0", true),
    Retained1("retained-control-1", true), Retained2("retained-control-2", true),
}

/** Exact bounded bytes and metadata; consumers receive copies, never an alias to inspected evidence. */
internal class VaultControlFileObservation(metadata: ByteArray, bytes: ByteArray) {
    private val content = bytes.copyOf()
    val device: Long
    val inode: Long
    val digest: VaultControlDigest
    val relocation: VaultControlDigest
    val size: Int get() = content.size

    init {
        require(metadata.size == VaultManifestEncoder.METADATA_BYTES && bytes.size <= MAX_BYTES)
        val fields = ByteBuffer.wrap(metadata)
        device = fields.long
        inode = fields.long
        require(inode != 0L)
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update("GRCO".toByteArray(Charsets.US_ASCII))
        hash.update(1.toByte())
        hash.update(metadata)
        val contentHash = VaultControlDigest(MessageDigest.getInstance("SHA-256").digest(content))
        hash.update(contentHash.copyBytes())
        digest = VaultControlDigest(hash.digest())
        relocation = VaultControlRelocation.file(metadata, contentHash)
    }

    fun copyBytes(): ByteArray = content.copyOf()
    fun record(): VaultControlRecord? = VaultControlCodec.decode(content)
    override fun toString(): String = "VaultControlFileObservation"

    companion object { const val MAX_BYTES = 512 }
}

/** Null file inside a present stage/archive means an observed empty directory, not an absent slot. */
internal class VaultControlEntry(
    val slot: VaultControlSlot,
    val stage: VaultDirectoryIdentity?,
    val stageManifest: VaultControlDigest?,
    val file: VaultControlFileObservation?,
    val relocation: VaultControlDigest?,
) {
    init {
        require(slot.directory == (stage != null) && (stage != null) == (stageManifest != null))
        require(slot.directory == (relocation != null))
        require(slot.directory || file != null)
    }
    override fun toString(): String = "VaultControlEntry"
}

/** Complete observed shape, not active selection, source ownership or a durable recovery authorization. */
internal class VaultLayoutSnapshot(
    val base: VaultDirectoryIdentity,
    val parent: VaultDirectoryIdentity?,
    val container: VaultDirectoryIdentity?,
    roots: List<VaultRootObservation>,
    controls: Map<VaultControlSlot, VaultControlEntry>,
    val journalBytes: Long,
    val cipherBytes: Long,
    val bundles: Int,
    val controlBytes: Long,
) {
    val roots: List<VaultRootObservation> = Collections.unmodifiableList(roots.toList())
    val controls: Map<VaultControlSlot, VaultControlEntry> = Collections.unmodifiableMap(controls.toMap())
    override fun toString(): String = "VaultLayoutSnapshot"
}
