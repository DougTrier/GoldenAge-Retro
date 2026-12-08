/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

/**
 * Replacing one verified copy set with another without a moment where neither is whole (audit A-14, INV-600). The new
 * files keep the old names, because an emulator's saves sit beside them, so the old set is first renamed aside, the new
 * set renamed into place, the record switched, and only then the old set deleted. A failure at any step deletes what
 * this run placed and puts every set-aside file back under its own name.
 */
internal object CopySwap {
    /** Suffix of an earlier copy's file while its replacement is placed. */
    const val ASIDE = ".previous"

    interface Docs<D> {
        /** The document's current name, or null when it no longer exists. */
        fun exists(doc: D): String?
        fun rename(doc: D, name: String): D?
        fun delete(doc: D): Boolean
    }

    /**
     * Places [fresh] (part, final name) in order, with [earlier] set aside first; [record] gets the placed documents in
     * the same order and returns whether the switch is durable. The placed documents, or null with nothing changed.
     */
    fun <D> swap(
        docs: Docs<D>,
        earlier: List<D>,
        fresh: List<Pair<D, String>>,
        asideSuffix: String = ASIDE,
        record: (List<D>) -> Boolean,
    ): List<D>? {
        val aside = ArrayList<Pair<D, String>>()
        val placed = ArrayList<D>()
        fun undo(): List<D>? {
            placed.forEach { docs.delete(it) }
            aside.forEach { (doc, name) -> docs.rename(doc, name) }
            return null
        }
        for (doc in earlier) {
            val name = docs.exists(doc) ?: continue // already gone: nothing to keep or remove
            aside += (docs.rename(doc, name + asideSuffix) ?: return undo()) to name
        }
        for ((part, name) in fresh) placed += docs.rename(part, name) ?: return undo()
        if (!record(placed.toList())) return undo()
        aside.forEach { (doc, _) -> docs.delete(doc) }
        return placed.toList()
    }

    /**
     * A file [aside] that a swap stopped part-way left under its set-aside name (INV-618): put back as [name] when that
     * name is free, so the earlier copy is whole and its record finds it again; otherwise [current] already holds a
     * newer copy under that name and the set-aside one is deleted. Whether it was settled.
     */
    fun <D> settle(docs: Docs<D>, aside: D, name: String, current: D?): Boolean =
        if (current == null) docs.rename(aside, name) != null else docs.delete(aside)

    /**
     * The name a set-aside file had before its run set it aside (INV-904): the name the run [journaled] with it, or,
     * for an entry from before names were journaled, the set-aside name without its suffix. Never guessed from the
     * name's shape: `track.deadbeef.previous` without a journaled name is `track.deadbeef`.
     */
    fun originalOf(aside: String, journaled: String?): String = journaled ?: aside.removeSuffix(ASIDE)
}
