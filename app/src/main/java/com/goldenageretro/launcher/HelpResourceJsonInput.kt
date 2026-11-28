/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import org.json.JSONArray
import org.json.JSONObject

/** The platform's strict streaming reader, with catalogue-sized node/depth limits and duplicate-key refusal. */
internal class HelpResourceJsonInput {
    private var nodes = 0

    fun read(text: String): JSONObject = JsonReader(StringReader(text)).use { reader ->
        nodes = 0
        reader.isLenient = false
        val value = value(reader, 0)
        require(value is JSONObject && reader.peek() == JsonToken.END_DOCUMENT)
        value
    }

    private fun value(reader: JsonReader, depth: Int): Any {
        nodes++
        require(depth <= MAX_DEPTH && nodes <= MAX_NODES)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> objectValue(reader, depth)
            JsonToken.BEGIN_ARRAY -> arrayValue(reader, depth)
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString().toIntOrNull() ?: throw IllegalArgumentException("Invalid integer")
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> throw IllegalArgumentException("Invalid value")
        }
    }

    private fun objectValue(reader: JsonReader, depth: Int): JSONObject {
        reader.beginObject()
        val result = JSONObject()
        while (reader.hasNext()) {
            require(result.length() < MAX_FIELDS)
            val name = reader.nextName()
            require(name.length <= MAX_NAME && !result.has(name))
            result.put(name, value(reader, depth + 1))
        }
        reader.endObject()
        return result
    }

    private fun arrayValue(reader: JsonReader, depth: Int): JSONArray {
        reader.beginArray()
        val result = JSONArray()
        while (reader.hasNext()) {
            require(result.length() < HelpResourcesJson.MAX_RESOURCES)
            result.put(value(reader, depth + 1))
        }
        reader.endArray()
        return result
    }

    private companion object {
        const val MAX_DEPTH = 8
        const val MAX_NODES = 8192
        const val MAX_FIELDS = 32
        const val MAX_NAME = 80
    }
}
