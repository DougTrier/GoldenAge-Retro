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
 * The SYSOP's decisions about callers, by identity fingerprint (IMPLEMENTATION-BASELINE-65; INV-142, contract §5–§6).
 * [save] and [restore] give its durable form for [BbsStateStore] (INV-275); kicks are never saved, since they last only
 * while the BBS is on. It never goes into exports or diagnostics.
 *
 * - An approval for 1 hour or 1 day starts when that friend next connects (an approval given from Missed calls must
 *   not run out before they call back); Always never ends. An ended approval is removed: the friend asks again.
 * - Blocked callers are never listed. A declined caller may ask again after the cool-down.
 * - Pause refuses a friend until unpaused; Remove trust ends their approval (they ask again); Kick refuses their redial
 *   until the SYSOP lets them back or the BBS is turned off (contract §6, T144). None of these delete anything else.
 * - Missed calls: one entry per caller, at most [MAX_MISSED], each kept [MISSED_KEEP_MS]; the oldest goes first.
 * - Every time here is saved, so [clock] is the app's [SteadyClock] (baseline 530; INV-222, INV-322): the device's clock set
 *   back never extends an approval or a cool-down, and set forward never removes a missed call early.
 */
class TrustStore(private val clock: () -> Long) {
    enum class Length(val ms: Long) { HOUR(3_600_000), DAY(86_400_000), ALWAYS(Long.MAX_VALUE) }

    private class Approval(val length: Length, var startedAt: Long?)

    data class MissedCall(val fingerprint: String, val name: String, val number: String, val firstAt: Long, val lastAt: Long, val attempts: Int)

    /**
     * A device the SYSOP decided on, for Trusted Devices (baseline 78): its name as it last called ("" when an older save
     * kept none), its number (from its key), how long it is let in and until when (null: not yet started or not approved),
     * and whether it is paused or blocked.
     */
    data class Device(val fingerprint: String, val name: String, val number: String, val length: Length?, val endsAt: Long?,
        val paused: Boolean, val blocked: Boolean)

    /** Names of devices the SYSOP decided on (INV-289): kept with the decision, shown in Trusted Devices. */
    private val names = HashMap<String, String>()

    private val approvals = HashMap<String, Approval>()
    private val blocked = HashSet<String>()
    private val declinedAt = HashMap<String, Long>()
    private val missed = LinkedHashMap<String, MissedCall>()
    private val paused = HashSet<String>()
    private val kicked = HashSet<String>()

    /** [name] is the caller's, when the approval answers a call; a missed call's name is kept otherwise. */
    fun approve(fingerprint: ByteArray, length: Length, name: String? = null) {
        val key = hex(fingerprint)
        remember(key, name)
        blocked.remove(key); declinedAt.remove(key); missed.remove(key)
        approvals[key] = Approval(length, null)
    }

    private fun remember(key: String, name: String?) {
        (name ?: missed[key]?.name)?.let { names[key] = CallFrame.cleanName(it) }
    }

    fun decline(fingerprint: ByteArray) {
        val key = hex(fingerprint)
        approvals.remove(key); missed.remove(key)
        declinedAt[key] = clock()
    }

    fun block(fingerprint: ByteArray, name: String? = null) {
        val key = hex(fingerprint)
        remember(key, name)
        approvals.remove(key); missed.remove(key); declinedAt.remove(key)
        blocked += key
    }

    /** Unblocked: the device may call and ask again; it is not approved by this (INV-142). */
    fun unblock(fingerprint: ByteArray) { blocked -= hex(fingerprint) }

    /** The name kept when the SYSOP decided on this device, or null when none was kept (INV-605). */
    fun nameOf(fingerprint: ByteArray): String? = names[hex(fingerprint)]?.takeIf { it.isNotEmpty() }

    /** Every device approved, paused or blocked, by name then number (INV-289). */
    fun devices(): List<Device> = (approvals.keys + blocked + paused).distinct().map { key ->
        val approval = approvals[key]
        val bytes = ByteArray(32) { key.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        Device(key, names[key].orEmpty(), BbsNumber.of(bytes), approval?.length, approvalEndsAt(bytes), key in paused, key in blocked)
    }.sortedWith(compareBy({ it.name.ifEmpty { "\uffff" } }, { it.number }))

    fun isBlocked(fingerprint: ByteArray) = hex(fingerprint) in blocked

    fun pause(fingerprint: ByteArray) { paused += hex(fingerprint) }
    fun unpause(fingerprint: ByteArray) { paused -= hex(fingerprint) }

    /** Remove trust: the approval ends; the friend may ask again like any new caller. */
    fun revoke(fingerprint: ByteArray) { approvals.remove(hex(fingerprint)) }

    fun kick(fingerprint: ByteArray) { kicked += hex(fingerprint) }
    fun letBack(fingerprint: ByteArray) { kicked -= hex(fingerprint) }

    /** The BBS was turned off: kicks last only while it was on. */
    fun bbsTurnedOff() { kicked.clear() }

    /** A paused or kicked friend's redial is refused, with the same silence as a block (contract §5 addendum). */
    fun refusesRedial(fingerprint: ByteArray): Boolean = hex(fingerprint).let { it in paused || it in kicked }

    /** When this friend's current approval ends, or null for Always or no approval (INV-142: ended approvals disconnect). */
    fun approvalEndsAt(fingerprint: ByteArray): Long? {
        val a = approvals[hex(fingerprint)] ?: return null
        if (a.length == Length.ALWAYS) return null
        return a.startedAt?.let { it + a.length.ms }
    }

    /** Whether this friend's started, time-limited approval has run out, on this store's own clock (INV-142, INV-222). */
    fun approvalOver(fingerprint: ByteArray): Boolean = approvalEndsAt(fingerprint)?.let { clock() >= it } ?: false

    fun recentlyDeclined(fingerprint: ByteArray, coolDownMs: Long): Boolean =
        declinedAt[hex(fingerprint)]?.let { clock() - it < coolDownMs } ?: false

    /** Whether this caller is approved right now; a time-limited approval starts on its first use and is removed once over. */
    fun admit(fingerprint: ByteArray): Boolean {
        val key = hex(fingerprint)
        val a = approvals[key] ?: return false
        if (a.length == Length.ALWAYS) return true
        val now = clock()
        val started = a.startedAt ?: now.also { a.startedAt = it }
        if (now - started < a.length.ms) return true
        approvals.remove(key)
        return false
    }

    fun recordMissed(fingerprint: ByteArray, name: String, number: String) {
        prune()
        val key = hex(fingerprint)
        if (key in blocked) return
        val now = clock()
        val before = missed.remove(key)
        missed[key] = before?.copy(name = name, lastAt = now, attempts = before.attempts + 1) ?: MissedCall(key, name, number, now, now, 1)
        while (missed.size > MAX_MISSED) missed.remove(missed.keys.first())
    }

    fun missedCalls(): List<MissedCall> { prune(); return missed.values.toList().asReversed() }

    private fun prune() {
        val now = clock()
        missed.values.removeAll { now - it.lastAt >= MISSED_KEEP_MS }
    }

    private fun hex(b: ByteArray) = NostrEvent.hex(b)

    /** Everything but kicks, as plain values for [BbsStateStore]. */
    fun save(): Map<String, Any?> = mapOf(
        "approvals" to approvals.mapValues { (_, a) -> mapOf("length" to a.length.name, "startedAt" to a.startedAt) },
        "blocked" to blocked.sorted(),
        "declinedAt" to HashMap(declinedAt),
        "missed" to missed.values.map { mapOf("fingerprint" to it.fingerprint, "name" to it.name, "number" to it.number,
            "firstAt" to it.firstAt, "lastAt" to it.lastAt, "attempts" to it.attempts.toLong()) },
        "paused" to paused.sorted(),
        "names" to names.toSortedMap(),
    )

    companion object {
        const val MAX_MISSED = 20
        const val MISSED_KEEP_MS = 7L * 86_400_000
        private val FINGERPRINT = Regex("[0-9a-f]{64}")

        /**
         * A trust store from [save]'s form. Strict: a wrong type, an unknown length, a malformed fingerprint or a missing
         * field refuses the whole form (null) rather than half-loading someone's decisions.
         */
        fun restore(clock: () -> Long, saved: Map<String, Any?>): TrustStore? = try {
            fun fp(v: Any?) = (v as String).also { require(it.matches(FINGERPRINT)) }
            fun long(v: Any?) = v as Long
            TrustStore(clock).apply {
                for ((k, v) in saved["approvals"] as Map<*, *>) {
                    val a = v as Map<*, *>
                    approvals[fp(k)] = Approval(Length.valueOf(a["length"] as String), a["startedAt"]?.let(::long))
                }
                (saved["blocked"] as List<*>).forEach { blocked += fp(it) }
                for ((k, v) in saved["declinedAt"] as Map<*, *>) declinedAt[fp(k)] = long(v)
                (saved["missed"] as List<*>).forEach {
                    val m = it as Map<*, *>
                    val attempts = long(m["attempts"])
                    require(attempts in 1..Int.MAX_VALUE)
                    missed[fp(m["fingerprint"])] = MissedCall(fp(m["fingerprint"]), CallFrame.cleanName(m["name"] as String),
                        m["number"] as String, long(m["firstAt"]), long(m["lastAt"]), attempts.toInt())
                }
                require(missed.size <= MAX_MISSED)
                (saved["paused"] as List<*>).forEach { paused += fp(it) }
                // Saved before names were kept (baseline 78): none, and the devices are shown by number.
                (saved["names"] as Map<*, *>?)?.forEach { (k, v) -> names[fp(k)] = CallFrame.cleanName(v as String) }
            }
        } catch (_: RuntimeException) {
            null
        }
    }
}
