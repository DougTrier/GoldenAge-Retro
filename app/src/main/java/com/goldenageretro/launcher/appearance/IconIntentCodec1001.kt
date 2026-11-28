/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ComponentName
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

internal data class IconIntent1001(val component: String, val operation: UUID, val basis: String?, val own: Boolean)

/** One canonical, component-bound local draft. Decoding never grants write or launch authority. */
internal object IconIntentCodec1001 {
    const val MAX_BYTES = 1024
    private const val FIELD_COUNT = 5
    private const val OPERATION = 2
    private const val BASIS = 3
    private const val OWN = 4
    private const val BYTE_MASK = 255
    private val hash = Regex("[0-9a-f]{64}")

    fun name(component: String): String {
        checkedComponent(component)
        return "icon-choice-" + digest(component) + ".pending"
    }

    fun basis(components: Set<String>?): String? = components?.sorted()?.joinToString("\n")?.let(::digest)

    fun encode(component: String, intent: IconIntent1001?): ByteArray {
        checkedComponent(component)
        if (intent != null && intent.component != component) throw IOException("Wrong icon intent component")
        val fields = listOf("1", component, intent?.operation?.toString() ?: "-", intent?.basis ?: "-",
            intent?.let { if (it.own) "1" else "0" } ?: "-")
        return fields.joinToString("\n").toByteArray(Charsets.UTF_8).also { decode(component, it) }
    }

    fun decode(component: String, bytes: ByteArray): IconIntent1001? {
        val fields = fields1001(component, bytes)
        if (fields.drop(OPERATION) == listOf("-", "-", "-")) return null
        val operation = try { UUID.fromString(fields[OPERATION]) } catch (error: IllegalArgumentException) {
            throw IOException("Invalid icon intent operation", error)
        }
        canonical1001(fields, operation)
        return IconIntent1001(component, operation, fields[BASIS].takeUnless { it == "-" }, fields[OWN] == "1")
    }

    private fun fields1001(component: String, bytes: ByteArray): List<String> {
        checkedComponent(component)
        val text = String(bytes, Charsets.UTF_8)
        if (bytes.size > MAX_BYTES || !bytes.contentEquals(text.toByteArray(Charsets.UTF_8))) {
            throw IOException("Invalid icon intent encoding")
        }
        val fields = text.split('\n')
        if (fields.size != FIELD_COUNT || fields[0] != "1" || fields[1] != component) {
            throw IOException("Invalid icon intent identity")
        }
        return fields
    }

    private fun canonical1001(fields: List<String>, operation: UUID) {
        val validBasis = fields[BASIS] == "-" || hash.matches(fields[BASIS])
        if (operation.toString() != fields[OPERATION] || !validBasis || fields[OWN] !in setOf("0", "1")) {
            throw IOException("Noncanonical icon intent")
        }
    }

    private fun checkedComponent(component: String) {
        val invalidUtf8 = String(component.toByteArray(Charsets.UTF_8), Charsets.UTF_8) != component
        val badFrame = component.any { it == '\n' || it == '\r' || it == '\u0000' }
        if (invalidUtf8 || badFrame || component.indexOf('/') <= 0) throw IOException("Invalid icon component")
        if (ComponentName.unflattenFromString(component)?.flattenToString() != component) {
            throw IOException("Noncanonical icon component")
        }
    }

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and BYTE_MASK) }
}
