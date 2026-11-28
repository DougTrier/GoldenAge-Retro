/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.media.MediaFormat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/** Bounded typed codec configuration; never serialize a MediaFormat's diagnostic text (CAP-05/06). */
internal object CaptureJournalFormat {
    private const val MAX_KEYS = 64
    private const val MAX_KEY = 256
    private const val MAX_TEXT = 4096
    private const val MAX_CONFIG = 65_536
    private const val MAX_ENCODED = 120 * 1024

    /** Freeze caller-owned mutable formats before a subsequent checkpoint can observe changed configuration. */
    fun snapshot(formats: List<MediaFormat>): List<MediaFormat> {
        require(formats.size in 1..2)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output -> formats.forEach { write(output, it) } }
        require(bytes.size() <= MAX_ENCODED)
        return DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
            List(formats.size) { read(input) }
        }
    }

    fun write(output: DataOutputStream, format: MediaFormat) {
        val keys = format.keys.sorted()
        require(keys.size in 1..MAX_KEYS)
        output.writeInt(keys.size)
        for (key in keys) {
            require(key.length in 1..MAX_KEY)
            output.writeUTF(key)
            val type = format.getValueTypeForKey(key)
            output.writeInt(type)
            when (type) {
                MediaFormat.TYPE_INTEGER -> output.writeInt(format.getInteger(key))
                MediaFormat.TYPE_LONG -> output.writeLong(format.getLong(key))
                MediaFormat.TYPE_FLOAT -> output.writeFloat(format.getFloat(key).also { require(it.isFinite()) })
                MediaFormat.TYPE_STRING -> output.writeUTF(checkNotNull(format.getString(key)).also {
                    require(it.length <= MAX_TEXT)
                })
                MediaFormat.TYPE_BYTE_BUFFER -> {
                    val buffer = checkNotNull(format.getByteBuffer(key)).duplicate()
                    require(buffer.remaining() <= MAX_CONFIG)
                    require(output.size().toLong() + buffer.remaining() + Int.SIZE_BYTES <= MAX_ENCODED)
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    output.writeInt(bytes.size)
                    output.write(bytes)
                }
                else -> error("unsupported capture format value")
            }
            require(output.size() <= MAX_ENCODED)
        }
    }

    fun read(input: DataInputStream): MediaFormat {
        val count = input.readInt().also { require(it in 1..MAX_KEYS) }
        val seen = mutableSetOf<String>()
        return MediaFormat().apply {
            repeat(count) {
                val key = input.readUTF().also { require(it.length in 1..MAX_KEY && seen.add(it)) }
                when (input.readInt()) {
                    MediaFormat.TYPE_INTEGER -> setInteger(key, input.readInt())
                    MediaFormat.TYPE_LONG -> setLong(key, input.readLong())
                    MediaFormat.TYPE_FLOAT -> setFloat(key, input.readFloat().also { require(it.isFinite()) })
                    MediaFormat.TYPE_STRING -> setString(key, input.readUTF().also { require(it.length <= MAX_TEXT) })
                    MediaFormat.TYPE_BYTE_BUFFER -> {
                        val size = input.readInt().also { require(it in 0..MAX_CONFIG) }
                        val bytes = ByteArray(size)
                        input.readFully(bytes)
                        setByteBuffer(key, ByteBuffer.wrap(bytes))
                    }
                    else -> error("unsupported capture format value")
                }
            }
        }
    }
}
