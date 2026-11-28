/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import java.util.Collections

/**
 * What a navigation descriptor names: a Goldenage page, a setting, or a manual topic (which is never a direct
 * target).
 */
enum class NavigationKind(internal val prefix: String) { PAGE("page."), SETTING("setting."), MANUAL("manual.") }

/**
 * One shipped navigation descriptor (IMP-28.08, baseline 126): a stable [key] of its [kind], its display [label] and
 * up to eight [aliases], and whether it is [exposed]. It names a place, never a value, intent, URI or action. The
 * caller's [aliases] collection is read once, bounded, when a catalog is frozen.
 */
data class NavigationTarget(val kind: NavigationKind, val key: String, val label: String,
    val aliases: Collection<String> = emptyList(), val exposed: Boolean = true)

/** Where a navigation goes: a kind and a stable key only. */
data class NavigationRoute(val kind: NavigationKind, val key: String)

/** One found descriptor: its route and shipped display label. */
data class NavigationHit(val route: NavigationRoute, val label: String)

/** Why a catalog or query was refused; never any of the refused text. */
enum class NavigationRefusal {
    TOO_MANY_TARGETS, TOO_MANY_ALIASES, DUPLICATE_KEY, INVALID_KEY, TEXT_TOO_LONG, INVALID_TEXT, BLANK_TEXT,
    QUERY_TOO_LONG, NORMALIZED_TOO_LONG, QUERY_TOO_MANY_WORDS,
}

/** A frozen catalog, or why the descriptors given could not be one. */
sealed interface NavigationCatalogFreeze {
    /** Every descriptor was valid and is now held as an immutable snapshot. */
    data class Frozen(val catalog: NavigationCatalog) : NavigationCatalogFreeze

    /** One descriptor or the collection itself was invalid: no partial catalog exists. */
    data class Refused(val reason: NavigationRefusal) : NavigationCatalogFreeze
}

/**
 * An immutable snapshot of shipped navigation descriptors, each with its normalized names, built only by [freeze].
 * Unexposed descriptors are validated like the rest and kept out of every search and target.
 */
class NavigationCatalog private constructor(internal val entries: List<Entry>) {
    /** One descriptor as frozen: its hit and its normalized label and distinct names (label first). */
    internal class Entry(val hit: NavigationHit, val exposed: Boolean, val normalizedLabel: String,
        val names: List<String>)

    /** How many descriptors the catalog holds, unexposed ones included. */
    val size: Int get() = entries.size

    /** The catalog's bounds, and [freeze], the only way to make one. */
    companion object {
        /** The most descriptors one catalog holds. */
        const val MAX_TARGETS = 128

        /** The most aliases one descriptor has. */
        const val MAX_ALIASES = 8

        /** The longest label or alias, in UTF-16 units. */
        const val MAX_TEXT = 128

        private const val MAX_KEY = 96
        private val KEY = Regex("[a-z0-9][a-z0-9.-]{0,95}")

        /**
         * [targets] validated and frozen, or the first reason they cannot be. A reported size over [MAX_TARGETS] is
         * refused before reading, and reading stops at the first descriptor past it, so at most one more is visited
         * whatever the collection claims; aliases are bounded the same way.
         */
        fun freeze(targets: Collection<NavigationTarget>): NavigationCatalogFreeze {
            val entries = ArrayList<Entry>()
            val refusal = collect(targets, entries)
            return if (refusal != null) NavigationCatalogFreeze.Refused(refusal)
            else NavigationCatalogFreeze.Frozen(NavigationCatalog(Collections.unmodifiableList(entries)))
        }

        private fun collect(targets: Collection<NavigationTarget>, into: MutableList<Entry>): NavigationRefusal? {
            var refusal = if (targets.size > MAX_TARGETS) NavigationRefusal.TOO_MANY_TARGETS else null
            val keys = HashSet<String>()
            val iterator = targets.iterator()
            while (refusal == null && iterator.hasNext()) {
                val target = iterator.next()
                refusal = when {
                    into.size == MAX_TARGETS -> NavigationRefusal.TOO_MANY_TARGETS
                    !validKey(target) -> NavigationRefusal.INVALID_KEY
                    !keys.add(target.key) -> NavigationRefusal.DUPLICATE_KEY
                    else -> entry(target, into)
                }
            }
            return refusal
        }

        /** A key of [MAX_KEY] characters at most, of the stable-key grammar, under its kind's own prefix. */
        private fun validKey(target: NavigationTarget): Boolean = target.key.length <= MAX_KEY &&
            KEY.matches(target.key) && target.key.startsWith(target.kind.prefix) &&
            target.key.length > target.kind.prefix.length

        /** Adds [target]'s entry to [into], or gives why its text cannot be frozen. */
        private fun entry(target: NavigationTarget, into: MutableList<Entry>): NavigationRefusal? {
            val texts = ArrayList<String>()
            texts += target.label
            var refusal = aliases(target.aliases, texts)
            val names = ArrayList<String>()
            val iterator = texts.iterator()
            while (refusal == null && iterator.hasNext()) {
                when (val normalized = NavigationText.normalize(iterator.next(), MAX_TEXT)) {
                    is NavigationText.Normalized ->
                        if (normalized.text.isEmpty()) refusal = NavigationRefusal.BLANK_TEXT
                        else names += normalized.text
                    is NavigationText.Refused -> refusal = normalized.reason
                }
            }
            if (refusal == null) {
                into += Entry(NavigationHit(NavigationRoute(target.kind, target.key), target.label), target.exposed,
                    names.first(), Collections.unmodifiableList(names.distinct()))
            }
            return refusal
        }

        /** Copies at most [MAX_ALIASES] of [aliases] into [into], visiting at most one more. */
        private fun aliases(aliases: Collection<String>, into: MutableList<String>): NavigationRefusal? {
            var refusal = if (aliases.size > MAX_ALIASES) NavigationRefusal.TOO_MANY_ALIASES else null
            val iterator = aliases.iterator()
            var count = 0
            while (refusal == null && iterator.hasNext()) {
                val alias = iterator.next()
                if (++count > MAX_ALIASES) refusal = NavigationRefusal.TOO_MANY_ALIASES else into += alias
            }
            return refusal
        }
    }
}
