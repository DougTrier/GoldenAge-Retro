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

/**
 * INV-296: durable notice reservations survive a new watcher and process. The caller serializes access to this
 * separate private store; the BBS actor's user state is never written from a notice thread. Publication follows only
 * after both slots contain the reservation, so recovery through either copy cannot forget an actually posted notice.
 *
 * Damaged history (INV-275, INV-369) is kept aside unchanged and reported as an exact occurrence. It is never reset or
 * acknowledged automatically. Its lost times are unknown, so an explicit acknowledgment first writes a global quiet
 * reservation into both slots: no notice for five minutes from then, under the same clock-rollback rule.
 */
class BbsNoticeHistory(private val store: BbsStateStore) {
    /** One exact damage occurrence as shown; only this occurrence can be acknowledged with it. */
    class Recovery internal constructor(internal val pending: BbsRecovery.Pending) {
        /** Damaged copies kept aside unchanged. */
        val keptAside: Int get() = pending.count
    }

    /** What the history says now, after it is validated: damage is kept aside before it is reported. */
    sealed interface Status {
        /** No pending damage and no global quiet period. */
        object Clear : Status
        /** Damage kept aside and not yet acknowledged; every notice is suppressed. */
        class Damaged(val recovery: Recovery) : Status
        /** Acknowledged damage: every notice is suppressed for five minutes from the acknowledgment. */
        object Paused : Status
    }

    private class Journal(val times: Map<String, Long>, val quietSince: Long?)

    /**
     * False means suppress; I/O failures propagate before publication. A time stored in the future (the clock was set
     * back) is treated as now and saved so, so a rollback quiets notices for at most one quiet period from when it is
     * seen, never until the clock catches up (decision 6, October 13; INV-296 with INV-322: nothing waits for ever).
     */
    fun reserve(key: String, now: Long): Boolean {
        require(key.matches(KEY) && now >= 0)
        val loaded = store.load()
        if (store.recovery.pending().any || loaded is BbsStateStore.Load.Unreadable) return false
        val saved = when (loaded) {
            is BbsStateStore.Load.Empty -> Journal(emptyMap(), null)
            is BbsStateStore.Load.Loaded -> decode(loaded.state) ?: run { store.keepAside(); return false }
            is BbsStateStore.Load.Unreadable -> return false
        }.let { journal ->
            val clamped = Journal(journal.times.mapValues { minOf(it.value, now) }, journal.quietSince?.let { minOf(it, now) })
            if (clamped.times != journal.times || clamped.quietSince != journal.quietSince) saveBoth(clamped)
            clamped
        }
        if (saved.quietSince != null && quiet(saved.quietSince, now)) return false
        if (saved.times[key]?.let { quiet(it, now) } == true) return false
        val active = saved.times.filterValues { quiet(it, now) }.toMutableMap()
        // Full capacity suppresses a new friend; an unexpired reservation is never evicted to make space.
        if (active.size >= MAX_FRIENDS) return false
        active[key] = now
        saveBoth(Journal(active, null))
        return true
    }

    /** Validates the history first (unreadable or malformed copies are kept aside), then reports it. */
    fun status(now: Long): Status {
        require(now >= 0)
        val journal = validated()
        val pending = store.recovery.pending()
        if (pending.any) return Status.Damaged(Recovery(pending))
        if (journal == null) throw java.io.IOException("notice history unreadable without a recorded occurrence")
        return if (journal.quietSince != null && quiet(journal.quietSince, now)) Status.Paused else Status.Clear
    }

    /**
     * The SYSOP's explicit acknowledgment of exactly [shown]. A newer or different occurrence refuses it. Every still-known
     * reservation and any stricter quiet period are kept, a global quiet reservation from [now] is written into both slots,
     * and only then is the occurrence acknowledged. A failure leaves the warning pending.
     */
    fun acknowledge(shown: Recovery, now: Long): Boolean {
        require(now >= 0)
        val journal = validated()
        val current = store.recovery.pending()
        // A prior acknowledgment whose folder flush failed: the existing receipt retry completes it.
        if (!current.any) return store.recovery.acknowledge(shown.pending)
        if (current != shown.pending || journal == null) return false
        val known = journal.times.filterValues { quiet(it, now) }
        // The quiet period starts now: one stored in the future is treated as now (decision 6), and an earlier one
        // has already begun, so now is never the shorter choice.
        val since = now
        saveBoth(Journal(known, since))
        return store.recovery.acknowledge(shown.pending)
    }

    /** The current journal, or null after unreadable or malformed copies were kept aside as a new occurrence. */
    private fun validated(): Journal? = when (val loaded = store.load()) {
        is BbsStateStore.Load.Empty -> Journal(emptyMap(), null)
        is BbsStateStore.Load.Loaded -> decode(loaded.state) ?: run { store.keepAside(); null }
        is BbsStateStore.Load.Unreadable -> null
    }

    /** Both slots hold the same journal before anything is published or acknowledged. */
    private fun saveBoth(journal: Journal) {
        val form = mutableMapOf<String, Any?>("version" to 1L, "notice_times" to journal.times)
        if (journal.quietSince != null) form["quiet_since"] = journal.quietSince
        store.save(form)
        store.save(form)
    }

    private fun decode(form: Map<String, Any?>): Journal? {
        if (form["version"] != 1L || !FIELDS.containsAll(form.keys)) return null
        val times = form["notice_times"] as? Map<*, *> ?: return null
        if (times.size > MAX_FRIENDS || times.any { (key, value) ->
                key !is String || !key.matches(KEY) || value !is Long || value < 0 }) return null
        val quietSince = if ("quiet_since" in form) (form["quiet_since"] as? Long ?: return null).takeIf { it >= 0 } ?: return null
            else null
        return Journal(times.entries.associate { (key, value) -> key as String to value as Long }, quietSince)
    }

    /** Within five minutes of [since], or [since] is later than [now] (a clock that went back never shortens it). */
    private fun quiet(since: Long, now: Long) = now < since || now - since < QUIET_MS

    companion object {
        const val QUIET_MS = 5 * 60_000L
        const val MAX_FRIENDS = 1024
        private val KEY = Regex("[0-9a-f]{64}")
        private val FIELDS = setOf("version", "notice_times", "quiet_since")
    }
}
