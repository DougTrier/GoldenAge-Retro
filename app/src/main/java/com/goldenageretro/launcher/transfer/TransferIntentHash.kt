/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale

/** Single-use bounded fingerprint of validated unique sources in exact UTF-16 path order; not file authority. */
internal class TransferIntentHash1200 {
    private val digest = MessageDigest.getInstance("SHA-256").apply {
        update("Goldenage receiving intent v1\u0000".toByteArray(Charsets.UTF_8))
    }
    private val number = ByteBuffer.allocate(Long.SIZE_BYTES)
    private var previous: String? = null
    private var count = 0
    private var finished = false

    fun add(file: TransferSource1200) {
        check(!finished)
        require(count < TransferStore.MAX_ITEMS && TransferManifest1200.sourceRefusal(file) == null)
        require(previous?.let { it < file.path } != false)
        val path = file.path.toByteArray(Charsets.UTF_8)
        number.clear(); number.putInt(path.size)
        digest.update(number.array(), 0, Int.SIZE_BYTES)
        digest.update(path)
        number.clear(); number.putLong(file.size)
        digest.update(number.array())
        number.clear(); number.putLong(file.modified)
        digest.update(number.array())
        digest.update(file.sha256.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII))
        previous = file.path
        count++
    }

    fun finish(): String {
        check(!finished && count > 0)
        finished = true
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
