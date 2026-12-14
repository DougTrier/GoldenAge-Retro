/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import com.goldenageretro.peer.relay.NostrEvent

/**
 * The BBSes this device has called (the drawing's "Recent & Favorites"; IMPLEMENTATION-BASELINE-79): each number with the
 * name its BBS gave and the key that first answered it. The first answer pins the number (INV-252, INV-290); only [forget]
 * clears a pin. Kept durably through [BbsStateStore] (two checksummed copies), at most [MAX] numbers, newest first.
 */
class PhoneBook private constructor(private val store: BbsStateStore, private val clock: () -> Long) {
    data class Entry(val number: String, val name: String, val fingerprint: String, val lastCalledAt: Long)

    /** What a [forget] did, as the saved book now holds it. */
    enum class Forgetting {
        /** Forgotten and saved. */
        FORGOTTEN,

        /** Not forgotten: the saved book still holds the number and its pin, and so does this one. */
        KEPT,

        /** The save failed where its outcome cannot be confirmed: the saved book may or may not pin the number. */
        UNCONFIRMED,
    }

    private val entries = LinkedHashMap<String, Entry>()

    // The page's list, its Forget and the dialer's answer use one book from different threads: every read and change
    // holds its lock, so none sees the list half changed.

    /** Every remembered BBS, most recently called first. */
    @Synchronized fun all(): List<Entry> = entries.values.sortedByDescending { it.lastCalledAt }

    /** The key [number] is pinned to, or null for a number never answered. */
    @Synchronized fun pinned(number: String): ByteArray? = entries[number]?.fingerprint?.let(::bytes)

    /**
     * The BBS at [number] proved it holds [fingerprint]: remembered (pinned on the first answer) and moved to the top.
     * A different key for a pinned number is refused here too (false), never re-pinned (INV-290).
     * Never leaves in-memory pins diverged from disk on a failed save (ASTRA-BBS-04): rolls back or reconciles
     * against the last durable copy on disk, mirroring [forget].
     */
    @Synchronized fun answered(number: String, fingerprint: ByteArray, name: String?): Boolean {
        val hex = NostrEvent.hex(fingerprint)
        val old = entries[number]
        if (old != null && old.fingerprint != hex) return false
        val snapshot = LinkedHashMap(entries)
        entries[number] = Entry(number, name?.let(CallFrame::cleanName)?.ifEmpty { null } ?: old?.name.orEmpty(), hex, clock())
        while (entries.size > MAX) entries.remove(all().last().number)
        return try {
            save()
            true
        } catch (_: Exception) {
            val saved = try { store.newest()?.let { parse(it) } } catch (_: Exception) { null }
            if (saved != null) {
                entries.clear()
                for (entry in saved) entries[entry.number] = entry
                saved.any { it.number == number && it.fingerprint == hex }
            } else {
                entries.clear()
                entries.putAll(snapshot)
                false
            }
        }
    }

    /**
     * The deliberate step for a friend who really reset their device: the number is forgotten, pin and all (INV-290).
     * A save that fails can fail before its new copy is renamed into place, leaving the saved book as it was, or after,
     * when the forgetting is on the disk but its folder was not confirmed flushed (Codex release re-audit 13, finding
     * 13-02). So a failed save is followed by reading the saved book as it now is, changing nothing: [Forgetting.KEPT]
     * only when it still pins the number to the same key, which then stays here too, so "still remembered" holds after
     * the book is opened again, and only when the save before it was confirmed (a copy an unconfirmed save left is no
     * ground); otherwise [Forgetting.UNCONFIRMED], never a promise either way. The number stays shown
     * forgotten when the saved book no longer holds it, and keeps its pin here when the saved book cannot be read.
     */
    @Synchronized fun forget(number: String): Forgetting {
        val old = entries[number] ?: return Forgetting.FORGOTTEN
        // A copy left by an earlier save that was not confirmed cannot ground "still remembered".
        val settled = store.settled
        entries.remove(number)
        try {
            save()
            return Forgetting.FORGOTTEN
        } catch (_: Exception) {
            // What the disk holds now decides what can be said.
        }
        val saved = try { store.newest()?.let { parse(it) } } catch (_: Exception) { null }
        return when {
            saved == null -> { entries[number] = old; Forgetting.UNCONFIRMED }
            saved.any { it.number == number && it.fingerprint == old.fingerprint } -> {
                entries[number] = old
                if (settled) Forgetting.KEPT else Forgetting.UNCONFIRMED
            }
            else -> Forgetting.UNCONFIRMED
        }
    }

    private fun save() = store.save(mapOf("version" to 1L, "numbers" to entries.values.map {
        mapOf("number" to it.number, "name" to it.name, "fingerprint" to it.fingerprint, "lastCalledAt" to it.lastCalledAt)
    }))

    companion object {
        const val MAX = 50
        private val NUMBER = Regex("[0-9]{3}-[0-9]{3}-[0-9]{4}")
        private val FINGERPRINT = Regex("[0-9a-f]{64}")

        private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

        /**
         * The remembered numbers from [store]. Strict: an entry with a wrong type or a malformed number or key refuses the
         * whole copy, which is then kept aside and the list starts empty rather than half-trusting a damaged pin.
         */
        fun open(store: BbsStateStore, clock: () -> Long): PhoneBook {
            val book = PhoneBook(store, clock)
            val loaded = store.load() as? BbsStateStore.Load.Loaded ?: return book
            try {
                for (entry in parse(loaded.state)) book.entries[entry.number] = entry
                require(book.entries.size <= MAX)
            } catch (_: RuntimeException) {
                book.entries.clear()
                store.keepAside()
            }
            return book
        }

        /** A saved book's entries, strictly: a wrong type or a malformed number or key throws. */
        private fun parse(state: Map<String, Any?>): List<Entry> = (state["numbers"] as List<*>).map { item ->
            val m = item as Map<*, *>
            val number = (m["number"] as String).also { require(it.matches(NUMBER)) }
            val fingerprint = (m["fingerprint"] as String).also { require(it.matches(FINGERPRINT)) }
            Entry(number, CallFrame.cleanName(m["name"] as String), fingerprint, m["lastCalledAt"] as Long)
        }
    }
}
