/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Ephemeral opaque media references. Never a durable store or a replacement for vault authority. */
internal class ScreenScraperMediaReferences(private val clock: () -> Long) {
    private var key: SecretKey = newKey()

    @Synchronized
    fun seal(url: String): String {
        require(url.length <= MAX_URL)
        val bytes = url.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_URL)
        val plain = ByteBuffer.allocate(8 + bytes.size).putLong(clock() + LIFETIME_MS).put(bytes).array()
        return try {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = cipher(Cipher.ENCRYPT_MODE, iv)
            PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(iv + cipher.doFinal(plain))
        } finally { bytes.fill(0); plain.fill(0) }
    }

    @Synchronized
    fun open(reference: String): String? {
        if (!reference.startsWith(PREFIX) || reference.length > MAX_REFERENCE) return null
        return try {
            val encoded = Base64.getUrlDecoder().decode(reference.substring(PREFIX.length))
            if (encoded.size < 36) return null
            val plain = cipher(Cipher.DECRYPT_MODE, encoded.copyOfRange(0, 12)).doFinal(encoded.copyOfRange(12,
                encoded.size))
            try {
                val buffer = ByteBuffer.wrap(plain)
                val expiry = buffer.long
                if (expiry <= clock() || expiry - clock() > LIFETIME_MS) null
                else String(plain, 8, plain.size - 8, Charsets.UTF_8)
            } finally { plain.fill(0) }
        } catch (_: java.security.GeneralSecurityException) { null }
        catch (_: IllegalArgumentException) { null }
    }

    @Synchronized
    fun clear() { key = newKey() }

    private fun cipher(mode: Int, iv: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(128, iv)); updateAAD(PREFIX.toByteArray(Charsets.US_ASCII))
    }

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    companion object {
        const val LIFETIME_MS = 30 * 60 * 1000L
        const val MAX_REFERENCE = 11000
        private const val MAX_URL = 8192
        private const val PREFIX = "ssref1:"
    }
}
