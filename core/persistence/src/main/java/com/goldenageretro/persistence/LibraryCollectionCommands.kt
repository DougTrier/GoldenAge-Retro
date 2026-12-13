/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Freezing collection commands before they reach the store's writer (baseline 286). Pure: no clock, database or I/O.
 * A command is admitted only with its action's exact fields and every other optional field null; nothing is
 * normalised, trimmed or repaired. A NAME draft keeps its raw text even when it is not a valid durable name.
 */
internal object LibraryCollectionCommands {
    const val MAX_NAME_CODE_POINTS = 256
    const val MAX_NAME_UTF8_BYTES = 1024
    const val MAX_POSITION = Long.MAX_VALUE - 1
    private const val DIGEST_FORMAT = 1
    private const val DOMAIN = "GoldenageRetro/library-collection/command1"

    /** [command] frozen with its digest, or null when it is malformed. */
    fun freeze(command: CollectionCommand): FrozenCollectionCommand? {
        if (command.epoch <= 0 || command.expectedRevision < 0 || command.committedAtMillis < 0) return null
        if (!exactFields(command)) return null
        val validName = when (command.action) {
            CollectionAction.CREATE -> command.name?.let(::validName) ?: return null
            CollectionAction.NAME -> {
                val raw = command.name?.takeIf(::boundedRaw) ?: return null
                validName(raw)
            }
            else -> null
        }
        return FrozenCollectionCommand(command, digest(command), validName)
    }

    /** The action's own fields are present and in bounds; every field of another action is null. */
    private fun exactFields(c: CollectionCommand): Boolean = when (c.action) {
        // A new collection names itself and its place; its identity has no earlier revision.
        CollectionAction.CREATE -> c.expectedRevision == 0L && c.name != null && c.position.inPositions() &&
            c.active == null && c.gameId == null && c.identityLinkRevision == null && c.present == null
        CollectionAction.NAME -> c.name != null && c.position == null && c.active == null && c.gameId == null &&
            c.identityLinkRevision == null && c.present == null
        CollectionAction.ORDER -> c.name == null && c.position.inPositions() && c.active == null && c.gameId == null &&
            c.identityLinkRevision == null && c.present == null
        CollectionAction.ACTIVE -> c.name == null && c.position == null && c.active != null && c.gameId == null &&
            c.identityLinkRevision == null && c.present == null
        CollectionAction.MEMBER -> c.name == null && c.position == null && c.active == null && c.gameId != null &&
            (c.identityLinkRevision ?: 0L) > 0 && c.present != null
    }

    private fun Long?.inPositions(): Boolean = this != null && this in 0..MAX_POSITION

    /**
     * [raw] as a durable name when it is one: within the raw bounds, nonblank, already trimmed and a single line with
     * no control character. Otherwise null; it is never trimmed or cleaned into one.
     */
    fun validName(raw: String): String? {
        if (!boundedRaw(raw) || raw.isBlank() || raw != raw.trim()) return null
        if (raw.any { Character.isISOControl(it) || it == ' ' || it == ' ' }) return null
        return raw
    }

    /** Well-formed UTF-16 (every surrogate paired) within the code point and UTF-8 byte bounds; may be blank. */
    fun boundedRaw(raw: String): Boolean {
        if (raw.length > MAX_NAME_UTF8_BYTES) return false
        var index = 0
        var codePoints = 0
        var bytes = 0
        while (index < raw.length) {
            val c = raw[index]
            val width = when {
                Character.isHighSurrogate(c) && index + 1 < raw.length && Character.isLowSurrogate(raw[index + 1]) -> 2
                Character.isSurrogate(c) -> return false
                else -> 1
            }
            val codePoint = Character.codePointAt(raw, index)
            bytes += when {
                codePoint < 0x80 -> 1
                codePoint < 0x800 -> 2
                codePoint < 0x10000 -> 3
                else -> 4
            }
            codePoints++
            index += width
        }
        return codePoints <= MAX_NAME_CODE_POINTS && bytes <= MAX_NAME_UTF8_BYTES
    }

    /**
     * Versioned, domain-separated, length-prefixed SHA-256 over every request field, each optional field with a
     * presence marker, so no two different commands, and no other subsystem's command, share a digest.
     */
    private fun digest(c: CollectionCommand): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun text(value: String) = value.toByteArray(Charsets.UTF_8).let { out.writeInt(it.size); out.write(it) }
            fun <T> optional(value: T?, write: (T) -> Unit) {
                out.writeByte(if (value != null) 1 else 0)
                if (value != null) write(value)
            }
            out.writeInt(DIGEST_FORMAT)
            text(DOMAIN)
            text(c.generation.toString())
            out.writeLong(c.epoch)
            text(c.operationId.toString())
            text(c.collectionId.toString())
            text(c.action.name)
            out.writeLong(c.expectedRevision)
            out.writeLong(c.committedAtMillis)
            optional(c.name) { text(it) }
            optional(c.position) { out.writeLong(it) }
            optional(c.active) { out.writeByte(if (it) 1 else 0) }
            optional(c.gameId) { text(it.toString()) }
            optional(c.identityLinkRevision) { out.writeLong(it) }
            optional(c.present) { out.writeByte(if (it) 1 else 0) }
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** True when [value] is exactly the canonical lower-case text of a UUID. */
    fun canonicalUuid(value: String): Boolean =
        value.length == 36 && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
}
