/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.security.MessageDigest

/** Exact rename projection: only ctime may change; neither digest grants capture authority. */
internal object VaultControlRelocation {
    private const val STABLE_METADATA_BYTES = 60

    fun file(metadata: ByteArray, contents: VaultControlDigest): VaultControlDigest =
        VaultControlDigest(prefix("GRCR", metadata).apply { update(contents.copyBytes()) }.digest())

    fun directory(metadata: ByteArray, file: VaultControlFileObservation?): VaultControlDigest {
        val digest = prefix("GRCA", metadata)
        digest.update(if (file == null) 0.toByte() else 1.toByte())
        file?.let { digest.update(it.relocation.copyBytes()) }
        return VaultControlDigest(digest.digest())
    }

    private fun prefix(domain: String, metadata: ByteArray): MessageDigest {
        require(metadata.size == VaultManifestEncoder.METADATA_BYTES)
        return MessageDigest.getInstance("SHA-256").apply {
            update(domain.toByteArray(Charsets.US_ASCII))
            update(1.toByte())
            update(metadata, 0, STABLE_METADATA_BYTES)
        }
    }
}
