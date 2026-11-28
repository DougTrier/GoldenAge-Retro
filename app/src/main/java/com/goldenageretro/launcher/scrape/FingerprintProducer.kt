/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import org.json.JSONObject

/** Checksum and byte-selection provenance, not game identity or proof of a provider match (INV-373). */
internal data class FingerprintProducer(
    val algorithm: String,
    val algorithmVersion: Int,
    val parser: String,
    val parserVersion: Int,
) {
    init {
        require(algorithm.matches(IDENTIFIER) && parser.matches(IDENTIFIER))
        require(algorithmVersion > 0 && parserVersion > 0)
    }

    /** Missing, foreign and JSON-coerced versions are cache misses; old rows are never relabelled. */
    fun accepts(row: JSONObject): Boolean =
        integerEquals(row.opt("formatVersion"), FORMAT_VERSION) &&
            row.opt("algorithm") == algorithm && integerEquals(row.opt("algorithmVersion"), algorithmVersion) &&
            row.opt("parser") == parser && integerEquals(row.opt("parserVersion"), parserVersion)

    /** Attach the exact producer and wire format to a disposable cache row. */
    fun stamp(row: JSONObject): JSONObject = row.put("formatVersion", FORMAT_VERSION)
        .put("algorithm", algorithm).put("algorithmVersion", algorithmVersion)
        .put("parser", parser).put("parserVersion", parserVersion)

    private fun integerEquals(value: Any?, expected: Int): Boolean = when (value) {
        is Int -> value == expected
        is Long -> value == expected.toLong()
        else -> false
    }

    companion object {
        private const val FORMAT_VERSION = 1
        private val IDENTIFIER = Regex("[a-z0-9.-]{1,64}")
    }
}
