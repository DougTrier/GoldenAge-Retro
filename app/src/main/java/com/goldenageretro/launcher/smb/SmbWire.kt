/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import java.io.ByteArrayOutputStream

/** A reply the server sent that breaks the protocol's own bounds; nothing in it is used (INV-821). */
internal class SmbMalformed(what: String) : java.io.IOException("Malformed SMB reply: $what")

/**
 * Bounded little-endian reading of one received message (INV-821). Every offset and length a server sends is checked
 * against the bytes actually received before it is used, so a short or lying reply ends as [SmbMalformed], never as a
 * read past the buffer or an allocation the server chose (libsmb2 CVE-2026-110713, Linux smb2_compound_op).
 */
internal class SmbReader(private val bytes: ByteArray, private val start: Int = 0, private val end: Int = bytes.size) {
    init { if (start < 0 || end > bytes.size || start > end) throw SmbMalformed("range") }

    val size: Int get() = end - start

    private fun at(offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > size - length) throw SmbMalformed("field at $offset+$length of $size")
        return start + offset
    }

    fun u8(offset: Int): Int = bytes[at(offset, 1)].toInt() and 0xff
    fun u16(offset: Int): Int { val i = at(offset, 2); return (bytes[i].toInt() and 0xff) or ((bytes[i + 1].toInt() and 0xff) shl 8) }
    fun u32(offset: Int): Long {
        val i = at(offset, 4)
        return ((bytes[i].toLong() and 0xff) or ((bytes[i + 1].toLong() and 0xff) shl 8) or
            ((bytes[i + 2].toLong() and 0xff) shl 16) or ((bytes[i + 3].toLong() and 0xff) shl 24))
    }
    fun i32(offset: Int): Int = u32(offset).toInt()
    fun u64(offset: Int): Long { val i = at(offset, 8); var v = 0L; for (k in 7 downTo 0) v = (v shl 8) or (bytes[i + k].toLong() and 0xff); return v }
    fun copy(offset: Int, length: Int): ByteArray { val i = at(offset, length); return bytes.copyOfRange(i, i + length) }
    fun sub(offset: Int, length: Int): SmbReader { val i = at(offset, length); return SmbReader(bytes, i, i + length) }
    fun all(): ByteArray = bytes.copyOfRange(start, end)

    /** UTF-16LE text of exactly [length] bytes at [offset]; an odd length is malformed. */
    fun utf16(offset: Int, length: Int): String {
        if (length % 2 != 0) throw SmbMalformed("odd UTF-16 length")
        val i = at(offset, length)
        return String(bytes, i, length, Charsets.UTF_16LE)
    }

    /** A length the server gave, checked as a non-negative Int no larger than [limit]. */
    fun bounded(value: Long, limit: Int, what: String): Int {
        if (value < 0 || value > limit) throw SmbMalformed("$what $value over $limit")
        return value.toInt()
    }
}

/** Little-endian message building. */
internal class SmbWriter {
    private val out = ByteArrayOutputStream()
    val size: Int get() = out.size()
    fun u8(v: Int) = apply { out.write(v and 0xff) }
    fun u16(v: Int) = apply { out.write(v and 0xff); out.write((v ushr 8) and 0xff) }
    fun u32(v: Long) = apply { for (k in 0 until 4) out.write(((v ushr (8 * k)) and 0xff).toInt()) }
    fun u32(v: Int) = u32(v.toLong() and 0xffffffffL)
    fun u64(v: Long) = apply { for (k in 0 until 8) out.write(((v ushr (8 * k)) and 0xff).toInt()) }
    fun bytes(b: ByteArray) = apply { out.write(b) }
    fun zeros(n: Int) = apply { repeat(n) { out.write(0) } }
    fun padTo(alignment: Int) = apply { while (out.size() % alignment != 0) out.write(0) }
    fun done(): ByteArray = out.toByteArray()
}

internal fun utf16(text: String): ByteArray = text.toByteArray(Charsets.UTF_16LE)

internal fun putU16(target: ByteArray, at: Int, v: Int) { target[at] = v.toByte(); target[at + 1] = (v ushr 8).toByte() }
internal fun putU32(target: ByteArray, at: Int, v: Long) { for (k in 0 until 4) target[at + k] = (v ushr (8 * k)).toByte() }
internal fun putU64(target: ByteArray, at: Int, v: Long) { for (k in 0 until 8) target[at + k] = (v ushr (8 * k)).toByte() }
