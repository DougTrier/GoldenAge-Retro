/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.theme

import java.io.InputStream
import java.util.Properties

/**
 * The looks that come with Goldenage (IMP-32.07, INV-693), bundled at `/looks/<id>.properties` on the class path and
 * never downloaded. Each holds theme-data keys exactly as an imported look writes them, so it is resolved by the same
 * [ThemeResolver] over the bundled default and drawn by the same renderer; nothing about a built-in look lives in UI
 * code. Every one must resolve with no key refused, which the theme's own tests check on every build.
 */
object BuiltInLooks {
    /** One built-in look: its stable [id], its [name] as the file gives it, and its theme-data [overrides]. */
    data class BuiltIn(val id: String, val name: String, val overrides: Map<String, String>)

    /** The built-in looks, in the order they are offered. */
    val IDS: List<String> = listOf("crt-phosphor", "backlit-lcd", "arcade-carousel")

    private const val MAX_BYTES = 8192

    /** Every built-in look; one that cannot be read is left out rather than offered broken. */
    fun all(): List<BuiltIn> = IDS.mapNotNull { id -> runCatching { read(id) }.getOrNull() }

    /**
     * The built-in look [id].
     *
     * @throws IllegalArgumentException if it is missing, over 8,192 bytes, not schema 1 or has no name.
     */
    fun read(id: String): BuiltIn {
        require(id in IDS) { "Unknown built-in look" }
        val stream = BuiltInLooks::class.java.getResourceAsStream("/looks/$id.properties")
            ?: throw IllegalArgumentException("Built-in look is missing")
        return stream.use { parse(id, it) }
    }

    internal fun parse(id: String, input: InputStream): BuiltIn {
        val bytes = input.readBytes()
        require(bytes.size <= MAX_BYTES) { "Built-in look exceeds byte limit" }
        val properties = Properties().apply { bytes.inputStream().reader(Charsets.UTF_8).use { load(it) } }
        require(properties.getProperty("schema") == "1") { "Unsupported built-in look schema" }
        val name = properties.getProperty("name")?.trim()?.takeIf { it.isNotEmpty() && it.length <= 48 }
            ?: throw IllegalArgumentException("Built-in look has no name")
        val overrides = properties.stringPropertyNames().filter { it != "schema" && it != "name" }
            .associateWith { properties.getProperty(it) }
        return BuiltIn(id, name, overrides)
    }
}
