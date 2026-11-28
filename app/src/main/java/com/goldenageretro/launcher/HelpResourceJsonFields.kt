/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.Collections
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Exact field types and bounds shared by the bundled catalogue's schema construction. */
internal object HelpResourceJsonFields {
    private const val TOKEN_LENGTH = 80
    private const val MAX_TAGS = 16
    private const val DATE_LENGTH = 10
    private const val HOST_LABEL_LENGTH = 63
    private val ID = Regex("[a-z][a-z0-9_-]{0,79}")
    private val TAG = Regex("[a-z0-9][a-z0-9_-]{0,79}")

    fun keys(row: JSONObject, allowed: Set<String>) {
        require(row.keys().asSequence().toSet() == allowed)
    }

    fun integer(row: JSONObject, key: String): Int = (row.get(key) as? Int)
        ?: throw IllegalArgumentException("Invalid integer")

    fun text(row: JSONObject, key: String, maximum: Int, blank: Boolean = false): String {
        val value = row.get(key) as? String ?: throw IllegalArgumentException("Invalid text")
        require(value.length <= maximum && (blank || value.isNotBlank()) && value.none { it.isISOControl() } &&
            Charsets.UTF_8.newEncoder().canEncode(value))
        return value
    }

    fun token(row: JSONObject, key: String): String =
        text(row, key, TOKEN_LENGTH).also { require(ID.matches(it)) }

    fun array(row: JSONObject, key: String, maximum: Int): List<Any> {
        val values = row.get(key) as? JSONArray ?: throw IllegalArgumentException("Invalid array")
        require(values.length() <= maximum)
        return (0 until values.length()).map { values.get(it) }
    }

    fun strings(row: JSONObject, key: String, maximum: Int, length: Int): List<String> {
        val values = array(row, key, maximum).map {
            it as? String ?: throw IllegalArgumentException("Invalid text array")
        }
        require(values.all { it.isNotBlank() && it.length <= length && it.none(Char::isISOControl) } && unique(values))
        return values
    }

    fun tags(row: JSONObject, key: String): List<String> =
        Collections.unmodifiableList(strings(row, key, MAX_TAGS, TOKEN_LENGTH).also { require(it.all(TAG::matches)) })

    fun date(row: JSONObject, key: String): LocalDate? {
        if (row.get(key) === JSONObject.NULL) return null
        val value = text(row, key, DATE_LENGTH)
        require(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(value))
        return try { LocalDate.parse(value) } catch (_: DateTimeParseException) {
            throw IllegalArgumentException("Invalid review date")
        }
    }

    fun host(value: String): Boolean = value == value.lowercase(Locale.ROOT) && value.contains('.') &&
        value.split('.').all { label -> label.length in 1..HOST_LABEL_LENGTH && label.first().isLetterOrDigit() &&
            label.last().isLetterOrDigit() && label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } }

    fun <T> unique(values: List<T>): Boolean = values.size == values.toSet().size

    fun objectValue(value: Any, message: String): JSONObject = value as? JSONObject
        ?: throw IllegalArgumentException(message)
}
