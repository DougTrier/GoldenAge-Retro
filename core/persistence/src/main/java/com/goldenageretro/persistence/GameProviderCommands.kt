/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.providers.GameProviderLocator
import com.goldenageretro.persistence.providers.GameProviderLocatorCodec
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Freezing provider commands before they reach the store's writer (baselines 294 and 296;
 * INV-03/04/26/27/89–96/117/118). Pure: no clock, database or I/O. A command is admitted only with every field in
 * bounds and every text exact, control-free and well-formed; nothing is trimmed, normalised or repaired. Observation
 * and birth-target lists are size-bounded before they are copied or iterated, copied away from the caller's list,
 * refused on duplicate target or item ownership, and sorted by canonical target UUID text. Each locator is encoded
 * through the registered codec and must round-trip exactly. The digest binds every envelope and action field, so no
 * two different commands share one; the original three actions keep their exact original digest bytes.
 */
internal object GameProviderCommands {
    private const val DIGEST_FORMAT = 1
    private const val DOMAIN = "GoldenageRetro/game-provider/command1"

    /**
     * Compatibility with the unchanged public GameProviderTarget, whose constructor bounds itemId to 1024 UTF-16
     * units: an item ID within the code point and byte bounds but beyond this could never be read back as a target.
     * A source group's gameItemId keeps the same three bounds.
     */
    private const val MAX_ITEM_UTF16_UNITS = 1024

    /** [command] frozen with its digest, or null when it is malformed. */
    fun freeze(command: GameProviderCommand): FrozenProviderCommand? {
        if (command.epoch <= 0 || command.committedAtMillis < 0) return null
        val action = when (val a = command.action) {
            is ProviderAction.Admit -> admit(a)
            is ProviderAction.Configure -> configure(a)
            is ProviderAction.Observe -> observe(a)
            is ProviderAction.Choose -> choose(a)
        } ?: return null
        return FrozenProviderCommand(command.generation, command.epoch, command.operationId,
            command.committedAtMillis, action, digest(command, action))
    }

    /**
     * True when [value] is nonblank, well-formed UTF-16 (every surrogate paired), free of control characters, and
     * within [maxCodePoints] code points and [maxBytes] UTF-8 bytes. The exact string is judged; nothing is trimmed.
     */
    fun validText(value: String, maxCodePoints: Int, maxBytes: Int): Boolean {
        if (value.length > maxBytes || value.isBlank()) return false
        var index = 0
        var points = 0
        var bytes = 0
        while (index < value.length) {
            val c = value[index]
            val point = when {
                Character.isHighSurrogate(c) && index + 1 < value.length &&
                    Character.isLowSurrogate(value[index + 1]) -> Character.toCodePoint(c, value[index + 1])
                Character.isSurrogate(c) -> return false
                else -> c.code
            }
            if (Character.isISOControl(point)) return false
            bytes += when {
                point < 0x80 -> 1
                point < 0x800 -> 2
                point < 0x10000 -> 3
                else -> 4
            }
            points++
            if (points > maxCodePoints || bytes > maxBytes) return false
            index += Character.charCount(point)
        }
        return true
    }

    /** True when [value] is exactly the canonical lower-case text of a UUID. */
    fun canonicalUuid(value: String): Boolean =
        value.length == 36 && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    /** Lower-case hexadecimal SHA-256 of [bytes]. */
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun configure(a: ProviderAction.Configure): FrozenProviderAction? {
        val label = a.instance.label
        if (a.expectedRevision < 0) return null
        if (!validText(label, ProviderStoreLimits.MAX_LABEL_POINTS, ProviderStoreLimits.MAX_LABEL_BYTES)) return null
        return FrozenProviderAction.Configure(a.instance, a.expectedRevision)
    }

    private fun choose(a: ProviderAction.Choose): FrozenProviderAction? {
        if (a.identityLinkRevision <= 0 || a.expectedRevision < 0) return null
        return FrozenProviderAction.Choose(a.gameId, a.identityLinkRevision, a.targetId, a.expectedRevision)
    }

    /** 1–64 observations, bounded by their reported size before any copy or iteration, then copied and sorted. */
    private fun observe(a: ProviderAction.Observe): FrozenProviderAction? {
        if (a.configurationRevision <= 0) return null
        val copied = bounded(a.observations) ?: return null
        val frozen = ArrayList<FrozenProviderObservation>(copied.size)
        for (o in copied) {
            if (o.identityLinkRevision <= 0) return null
            frozen += target(o.targetId, o.gameId, o.identityLinkRevision, o.itemId, o.observedLabel, o.locator,
                o.expectedObservationRevision) ?: return null
        }
        return sortedOwnership(frozen)?.let {
            FrozenProviderAction.Observe(a.instanceId, a.configurationRevision, it)
        }
    }

    /**
     * One exact source group's canonical birth (binding and link revisions both 0) or presence-only reaffirmation
     * (both the exact positive current values). Every birth target belongs to the enclosing game and link.
     */
    private fun admit(a: ProviderAction.Admit): FrozenProviderAction? {
        if (a.configurationRevision <= 0) return null
        val birth = a.expectedBindingRevision == 0L && a.identityLinkRevision == 0L
        val existing = a.expectedBindingRevision > 0 && a.identityLinkRevision > 0
        if (!birth && !existing) return null
        if (!itemText(a.gameItemId)) return null
        val copied = bounded(a.targets) ?: return null
        val frozen = ArrayList<FrozenProviderObservation>(copied.size)
        for (t in copied) {
            frozen += target(t.targetId, a.gameId, a.identityLinkRevision, t.itemId, t.observedLabel, t.locator,
                t.expectedObservationRevision) ?: return null
        }
        return sortedOwnership(frozen)?.let {
            FrozenProviderAction.Admit(a.instanceId, a.configurationRevision, a.gameId, a.gameItemId,
                a.expectedBindingRevision, a.identityLinkRevision, it)
        }
    }

    /**
     * 1–64 records, the reported size checked before any copy or iteration; a list that yields more than it
     * reported is refused rather than read further.
     */
    private fun <T> bounded(supplied: List<T>): List<T>? {
        val size = supplied.size
        if (size !in 1..ProviderStoreLimits.MAX_OBSERVATIONS) return null
        val copied = ArrayList<T>(size)
        for (record in supplied) {
            if (copied.size == size) return null
            copied += record
        }
        return copied.takeIf { it.size == size }
    }

    /** Two records claiming one target, or one instance item, are ambiguous ownership: refused, never merged. */
    private fun sortedOwnership(frozen: MutableList<FrozenProviderObservation>): List<FrozenProviderObservation>? {
        if (frozen.map { it.targetId }.toSet().size != frozen.size) return null
        if (frozen.map { it.itemId }.toSet().size != frozen.size) return null
        frozen.sortBy { it.targetId.toString() }
        return frozen
    }

    private fun target(targetId: UUID, gameId: UUID, link: Long, itemId: String, label: String,
        locator: GameProviderLocator, expected: Long): FrozenProviderObservation? {
        if (expected < 0 || !itemText(itemId)) return null
        if (!validText(label, ProviderStoreLimits.MAX_LABEL_POINTS, ProviderStoreLimits.MAX_LABEL_BYTES)) return null
        val bytes = locatorBytes(locator) ?: return null
        return FrozenProviderObservation(targetId, gameId, link, itemId, label, bytes, sha256(bytes), expected)
    }

    /** Item and source-group IDs: 1024 UTF-16 units, 1024 code points and 4096 UTF-8 bytes. */
    private fun itemText(value: String): Boolean = value.length <= MAX_ITEM_UTF16_UNITS &&
        validText(value, ProviderStoreLimits.MAX_ITEM_POINTS, ProviderStoreLimits.MAX_ITEM_BYTES)

    /** The registered codec's bytes for this exact locator, only when they decode back to an equal locator. */
    private fun locatorBytes(locator: GameProviderLocator): ByteArray? {
        val bytes = try {
            GameProviderLocatorCodec.encode(locator)
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        if (bytes.isEmpty() || bytes.size > ProviderStoreLimits.MAX_LOCATOR_BYTES) return null
        val decoded = GameProviderLocatorCodec.decode(bytes) ?: return null
        return bytes.takeIf { decoded == locator && decoded.kind == locator.kind }
    }

    /**
     * Versioned, domain-separated, length-prefixed SHA-256 over the envelope and every action field: an explicit
     * presence marker for a nullable choice, and every observation's ownership, revisions, texts and exact locator
     * bytes in sorted order. ADMIT adds its own wire kind and fields; the other three encodings are unchanged.
     */
    private fun digest(c: GameProviderCommand, action: FrozenProviderAction): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun text(value: String) = value.toByteArray(Charsets.UTF_8).let { out.writeInt(it.size); out.write(it) }
            fun blob(value: ByteArray) { out.writeInt(value.size); out.write(value) }
            fun observations(list: List<FrozenProviderObservation>) {
                out.writeInt(list.size)
                for (o in list) {
                    text(o.targetId.toString())
                    text(o.gameId.toString())
                    out.writeLong(o.identityLinkRevision)
                    text(o.itemId)
                    text(o.observedLabel)
                    blob(o.locatorBytes())
                    out.writeLong(o.expectedObservationRevision)
                }
            }
            out.writeInt(DIGEST_FORMAT)
            text(DOMAIN)
            text(c.generation.toString())
            out.writeLong(c.epoch)
            text(c.operationId.toString())
            out.writeLong(c.committedAtMillis)
            text(action.kind.wire)
            when (action) {
                is FrozenProviderAction.Admit -> {
                    text(action.instanceId.toString())
                    out.writeLong(action.configurationRevision)
                    text(action.gameId.toString())
                    text(action.gameItemId)
                    out.writeLong(action.expectedBindingRevision)
                    out.writeLong(action.identityLinkRevision)
                    observations(action.observations)
                }
                is FrozenProviderAction.Configure -> {
                    text(action.instance.instanceId.toString())
                    text(action.instance.kind.wire)
                    text(action.instance.label)
                    out.writeLong(action.expectedRevision)
                }
                is FrozenProviderAction.Observe -> {
                    text(action.instanceId.toString())
                    out.writeLong(action.configurationRevision)
                    observations(action.observations)
                }
                is FrozenProviderAction.Choose -> {
                    text(action.gameId.toString())
                    out.writeLong(action.identityLinkRevision)
                    val target = action.targetId
                    out.writeByte(if (target == null) 0 else 1)
                    if (target != null) text(target.toString())
                    out.writeLong(action.expectedRevision)
                }
            }
        }
        return sha256(bytes.toByteArray())
    }
}
