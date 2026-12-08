/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.theme.ThemeResolver
import org.json.JSONException
import org.json.JSONObject

/** A frozen explicit selection. Absence in its payload means inherit, never replace the entire look. */
internal class LookScope955(ids: Collection<String>) {
    val ids: Set<String> = ids.toSortedSet()
    init { require(this.ids.isNotEmpty() && this.ids.all { it in LookParts955.supported }) }
}

internal data class LookMerge955(val look: Look, val refused: Set<String>)

/** One catalog shared by envelope admission, merge and the scope chooser. */
internal object LookParts955 {
    const val MAX_COMPONENTS = 128
    private const val MAX_CREDIT_ID_LENGTH = 80
    private val resolver by lazy { ThemeResolver.bundled() }
    val supported: Set<String> = ThemeResolver.propertyKeys() + ScreenScope.entries.map { picture(it) } +
        IconDependency984.KEY +
        // Library views (IMP-32.05): the default and one for each shipped platform, so a shared look carries them.
        ThemeResolver.viewKeys(com.goldenageretro.persistence.RegisteredPlatforms.ids) +
        // Cover overlays (IMP-32.09): one for each shipped platform, with their pictures.
        ThemeResolver.overlayKeys(com.goldenageretro.persistence.RegisteredPlatforms.ids)
    fun picture(scope: ScreenScope): String = "backdrop.${scope.name}"
    fun value(look: Look, key: String): String? = if (key == IconDependency984.KEY)
        look.iconDependency?.packageName.orEmpty().takeIf { look.iconDependency != null }
        else if (key.startsWith("backdrop."))
        look.backdrops[ScreenScope.valueOf(key.removePrefix("backdrop."))] else look.overrides[key]
    fun present(look: Look): Set<String> = look.overrides.keys + look.backdrops.keys.map { picture(it) } +
        if (look.iconDependency != null) setOf(IconDependency984.KEY) else emptySet()
    private val Look.attributed: Set<String>
        get() = present(this) + elementCredits.keys.intersect(supported)

    fun select(look: Look, selection: LookScope955): Look = look.copy(
        overrides = look.overrides.filterKeys { it in selection.ids },
        backdrops = look.backdrops.filterKeys { picture(it) in selection.ids },
        sourceCredits = attribution(look, selection.ids),
        elementCredits = look.elementCredits.filterKeys { it in selection.ids },
        iconDependency = if (IconDependency984.KEY in selection.ids)
            look.iconDependency ?: IconDependency984(null) else null)

    /** Legacy attribution is conservatively assigned to existing elements; no source text is discarded. */
    fun allocation(look: Look): Map<String, LookCredits897> = look.attributed.associateWith {
        look.elementCredits[it] ?: look.sourceCredits ?: LookCredits897("", "")
    }

    fun attribution(look: Look, ids: Set<String>): LookCredits897? {
        val selected = ids.intersect(look.attributed)
        return when {
            selected.isEmpty() -> null
            look.elementCredits.isEmpty() -> look.sourceCredits
            else -> combine(selected.mapNotNull { look.elementCredits[it] ?: look.sourceCredits })
                ?: throw IllegalArgumentException("Protected attribution exceeds portable bounds")
        }
    }

    private fun combine(values: Collection<LookCredits897>): LookCredits897? {
        val sources = values.filter { it.author.isNotBlank() || it.credits.isNotEmpty() }.distinct()
        var result: LookCredits897? = sources.firstOrNull() ?: LookCredits897("", "")
        val remaining = sources.drop(1).iterator()
        while (remaining.hasNext() && result != null) {
            val source = remaining.next()
            result = LookCredits897.forExport(result, source.author, source.credits)
        }
        return result
    }

    fun readCredits(json: JSONObject, elements: Set<String>): Map<String, LookCredits897> {
        if (!json.has("elementCredits")) return emptyMap()
        val source = json.getJSONObject("elementCredits")
        if (source.length() > MAX_COMPONENTS) throw JSONException("Too many component credits")
        return source.keys().asSequence().associateWith { key ->
            if (key !in elements || key.length > MAX_CREDIT_ID_LENGTH) throw JSONException("Unbound component credits")
            LookCredits897.fromLook(JSONObject().put("sourceCredits", source.getJSONObject(key)))
                ?: throw JSONException("Unreadable component credits for $key")
        }
    }

    /** Allocation and summary travel through current/history/named/backup using the existing Look serializer. */
    private fun compose(base: Look, incoming: Look, ids: Set<String>): Look? {
        if (ids.isEmpty()) return base
        val properties = base.overrides.toMutableMap()
        val pictures = base.backdrops.toMutableMap()
        val credits = allocation(base).toMutableMap()
        var icon = base.iconDependency
        for (key in ids) {
            if (key == IconDependency984.KEY) icon = incoming.iconDependency ?: IconDependency984(null)
            else if (key.startsWith("backdrop.")) {
                val screen = ScreenScope.valueOf(key.removePrefix("backdrop."))
                incoming.backdrops[screen]?.let { pictures[screen] = it } ?: pictures.remove(screen)
            } else incoming.overrides[key]?.let { properties[key] = it } ?: properties.remove(key)
            credits[key] = incoming.elementCredits[key] ?: incoming.sourceCredits ?: LookCredits897("", "")
        }
        val elements = properties.keys + pictures.keys.map { picture(it) } + supported
        val bound = credits.filterKeys { it in elements }
        return if (bound.size > MAX_COMPONENTS || bound.keys.any { it.length > MAX_CREDIT_ID_LENGTH }) null
        else combine(bound.values + listOfNotNull(base.sourceCredits?.takeIf {
            IconDependency984.KEY in ids && allocation(base).values.all { source ->
                source.author.isBlank() && source.credits.isEmpty()
            }
        }))?.let { summary ->
            Look(properties, pictures, summary.takeUnless { it.author.isBlank() && it.credits.isEmpty() }, bound, icon)
        }
    }

    fun merge(base: Look, incoming: Look, selection: LookScope955, unavailable: Set<String>): LookMerge955 {
        val refused = unavailable.intersect(selection.ids).toMutableSet()
        var accepted = selection.ids - refused
        val next = compose(base, incoming, accepted) ?: return LookMerge955(base, selection.ids)
        val rejected = resolver.resolve(next.overrides).rejectedKeys
        refused += rejected.intersect(accepted)
        // A partial colour edit/default can invalidate an unselected colour. Preserve all selected colours then.
        if (rejected.any { it.startsWith("color.") }) refused += accepted.filter { it.startsWith("color.") }
        if (rejected.any { it.startsWith("brand.") }) refused += accepted.filter { it.startsWith("brand.") }
        accepted -= refused
        return compose(base, incoming, accepted)?.let { LookMerge955(it, refused) }
            ?: LookMerge955(base, selection.ids)
    }

    /** Ordinary edits retain old behavior unless a mixed composition already owns component attribution. */
    fun localEdit(before: Look, after: Look, key: String): Look? {
        if (before == after) return after
        if (key == IconDependency984.KEY) {
            val credits = allocation(before) + (key to LookCredits897("", ""))
            return after.copy(elementCredits = credits).takeIf { credits.size <= MAX_COMPONENTS }
        }
        if (before.elementCredits.isEmpty()) return after
        val credits = allocation(after).toMutableMap()
        credits[key] = LookCredits897("", "")
        val elements = present(after) + supported
        val bound = credits.filterKeys { it in elements }
        val summary = if (bound.size <= MAX_COMPONENTS && bound.keys.all { it.length <= MAX_CREDIT_ID_LENGTH })
            combine(bound.values) else null
        return summary?.let { after.copy(sourceCredits = it.takeUnless { it.author.isBlank() && it.credits.isEmpty() },
            elementCredits = bound) }
    }
}
