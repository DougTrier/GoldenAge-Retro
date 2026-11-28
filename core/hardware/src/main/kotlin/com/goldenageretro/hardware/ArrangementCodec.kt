/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/**
 * Versioned text form of an [Arrangement] for durable storage, docs/baselines/IMPLEMENTATION-BASELINE-12.md §6.
 *
 * A canonical token stream: every value is `<length>:<text>` and an unknown value is `~`. The decoder
 * accepts only text that re-encodes to itself byte for byte, so anything the encoder could not have
 * produced — reordered modes, a spare token, a non-canonical number — is refused rather than repaired.
 */
object ArrangementCodec {
    const val VERSION: String = "gra1"
    const val MAX_BYTES: Int = 8 * 1024
    private const val NULL = "~"
    private const val MAX_MODES = 256

    fun encode(arrangement: Arrangement): String {
        val out = StringBuilder()
        fun put(value: String?) { if (value == null) out.append(NULL) else out.append(value.length).append(':').append(value) }
        fun int(value: Int) = put(value.toString())
        put(VERSION)
        val labels = arrangement.labels.toSortedMap()
        int(labels.size)
        for ((label, signature) in labels) {
            put(label.name)
            put(signature.productName)
            put(signature.builtIn?.toString())
            put(signature.sizeMm?.let { "${it.first}x${it.second}" })
            val modes = signature.modes
            if (modes == null) put(null) else {
                int(modes.size)
                for (mode in modes.sortedWith(compareBy({ it.shortPx }, { it.longPx }, { it.refreshHz }))) {
                    int(mode.shortPx); int(mode.longPx); int(mode.refreshHz)
                }
            }
            put(signature.name)
        }
        when (val layout = arrangement.layout) {
            is PhysicalLayout.Single -> { put("single"); put(layout.label.name) }
            is PhysicalLayout.Vertical -> { put("vertical"); put(layout.top.name); put(layout.bottom.name) }
            is PhysicalLayout.SideBySide -> { put("side"); put(layout.left.name); put(layout.right.name) }
        }
        put(arrangement.roles.gamesOn.name); put(arrangement.roles.libraryOn.name)
        val text = out.toString()
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Encoded arrangement exceeds $MAX_BYTES bytes" }
        return text
    }

    /** The arrangement, or null for anything [encode] could not have produced. */
    fun decode(text: String): Arrangement? {
        if (text.isEmpty() || text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        val decoded = try { Reader(text).arrangement() } catch (_: IllegalArgumentException) { null } ?: return null
        return decoded.takeIf { runCatching { encode(it) }.getOrNull() == text }
    }

    private class Reader(private val text: String) {
        private var at = 0

        fun take(): String? {
            require(at < text.length)
            if (text[at] == '~') { at++; return null }
            val colon = text.indexOf(':', at)
            require(colon in (at + 1)..(at + 5))
            val length = text.substring(at, colon).toIntOrNull()
            require(length != null && length >= 0 && colon + 1 + length <= text.length)
            return text.substring(colon + 1, colon + 1 + length).also { at = colon + 1 + length }
        }

        fun required(): String = requireNotNull(take())
        fun int(): Int = requireNotNull(required().toIntOrNull())
        fun label(): Label { val name = required(); return Label.entries.single { it.name == name } }

        fun arrangement(): Arrangement {
            require(required() == VERSION)
            val count = int()
            require(count in 1..Label.entries.size)
            val labels = LinkedHashMap<Label, DisplaySignature>()
            repeat(count) {
                val label = label()
                val product = take()
                val builtIn = take()?.let { when (it) { "true" -> true; "false" -> false; else -> throw IllegalArgumentException() } }
                val size = take()?.let { value ->
                    val parts = value.split('x'); require(parts.size == 2)
                    requireNotNull(parts[0].toIntOrNull()) to requireNotNull(parts[1].toIntOrNull())
                }
                val modes = take()?.let { first ->
                    val modeCount = requireNotNull(first.toIntOrNull()); require(modeCount in 0..MAX_MODES)
                    (0 until modeCount).map { ModeKey(int(), int(), int()) }.toSet().also { require(it.size == modeCount) }
                }
                require(labels.put(label, DisplaySignature(product, builtIn, size, modes, take())) == null)
            }
            val layout = when (required()) {
                "single" -> PhysicalLayout.Single(label())
                "vertical" -> PhysicalLayout.Vertical(label(), label())
                "side" -> PhysicalLayout.SideBySide(label(), label())
                else -> throw IllegalArgumentException()
            }
            val roles = ContentRoles(label(), label())
            require(at == text.length)
            return Arrangement(labels, layout, roles)
        }
    }
}
