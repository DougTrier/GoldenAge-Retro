/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import org.json.JSONArray
import org.json.JSONObject

/** Bounded strict JSON for native data, including discarded fields; duplicate keys and trailing input are refused. */
internal class NativeLibraryJson {
    private var nodes = 0
    fun read(text: String): JSONObject = JsonReader(StringReader(text)).use { reader ->
        require(text.length <= 2 * 1024 * 1024)
        reader.isLenient = false
        val result = value(reader, 0)
        require(result is JSONObject && reader.peek() == JsonToken.END_DOCUMENT)
        result
    }
    private fun value(reader: JsonReader, depth: Int): Any {
        require(depth <= 10 && ++nodes <= 100_000)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                val result = JSONObject()
                while (reader.hasNext()) {
                    require(result.length() < 8192)
                    val key = reader.nextName()
                    require(key.length <= 16_384 && !result.has(key))
                    result.put(key, value(reader, depth + 1))
                }
                reader.endObject(); result
            }
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                val result = JSONArray()
                while (reader.hasNext()) {
                    require(result.length() < 4096)
                    result.put(value(reader, depth + 1))
                }
                reader.endArray(); result
            }
            JsonToken.STRING -> reader.nextString().also { require(it.length <= 16_384) }
            JsonToken.NUMBER -> reader.nextString().toLongOrNull() ?: error("Invalid integer")
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> error("Invalid value")
        }
    }
}
