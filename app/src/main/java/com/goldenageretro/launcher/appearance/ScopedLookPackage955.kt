/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.goldenageretro.theme.ThemeResolver
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Version2 is explicit selected replacement, never a sparse version1 whole-look package. */
internal object ScopedLookPackage955 {
    fun read(context: Context, json: JSONObject, withIcons: Boolean = false): PackageRead {
        val declared: Set<String>
        val attribution: Map<String, LookCredits897>
        try {
            declared = declaredScope(json)
            validateMembership(json, declared)
            if (withIcons != (IconDependency984.KEY in declared) || !withIcons && json.has(IconDependency984.FIELD))
                throw JSONException("Icon dependency outside its format/scope")
            LookCredits897.fromPackage(json) // Refuse malformed metadata before original storage.
            attribution = LookParts955.readCredits(json, declared)
        } catch (_: JSONException) { return PackageRead.NotAPackage }
        val supported = declared.intersect(LookParts955.supported)
        if (supported.isEmpty()) return PackageRead.NotAPackage
        val icon = if (withIcons) try { IconDependency984.read(json) } catch (_: JSONException) { null } else null
        val read = LookPackages.readContents955(context, json) as? PackageRead.Ready ?: return PackageRead.NotAPackage
        val credits = supported.associateWith { attribution[it] ?: read.look.sourceCredits ?: LookCredits897("", "") }
        val refused = read.refused + if (withIcons && icon == null) setOf(IconDependency984.KEY) else emptySet()
        val look = read.look.copy(elementCredits = credits, iconDependency = icon)
        val unknown = read.unknownFields - setOf("scope", "elementCredits", IconDependency984.FIELD) +
            (declared - supported).map { "scope:$it" }
        return PackageRead.Ready(read.name, read.author, read.credits, look, refused,
            unknown, read.missingPictures, LookScope955(supported), read.unavailable,
            icon?.packageName?.let { pack -> IconPacks.installed(context).none { it.packageName == pack } } == true)
    }

    private fun declaredScope(json: JSONObject): Set<String> {
        val list = json.getJSONArray("scope")
        if (list.length() !in 1..LookParts955.MAX_COMPONENTS) throw JSONException("Invalid selected scope size")
        val ids = (0 until list.length()).map { index ->
            val value = list.get(index)
            if (value !is String || value.isBlank() || value.length > 80) throw JSONException("Invalid selected identity")
            value
        }.toSet()
        if (ids.size != list.length()) throw JSONException("Duplicate selected identity")
        return ids
    }

    private fun validateMembership(json: JSONObject, declared: Set<String>) {
        val properties = json.getJSONObject("overrides")
        val backgrounds = json.getJSONObject("backdrops")
        val pictures = json.getJSONObject("pictures")
        if (properties.length() > ThemeResolver.MAX_LOOK_VALUES || backgrounds.length() > LookParts955.MAX_COMPONENTS) {
            throw JSONException("Selected payload exceeds bounds")
        }
        for (key in properties.keys()) {
            val value = properties.get(key)
            if (key !in declared || key.startsWith("backdrop.") || key.length > 64 ||
                value !is String || value.length > 128) throw JSONException("Out-of-scope property")
        }
        // Cover overlays name their pictures in their values (IMP-32.09).
        val hashes = properties.keys().asSequence().filter(ThemeResolver::isOverlayKey)
            .mapNotNull { properties.opt(it) as? String }.toMutableSet()
        for (key in backgrounds.keys()) {
            val value = backgrounds.get(key)
            if ("backdrop.$key" !in declared || value !is String) throw JSONException("Out-of-scope picture")
            hashes += value
        }
        if (pictures.keys().asSequence().any { it !in hashes || pictures.get(it) !is String }) {
            throw JSONException("Unselected picture bytes")
        }
    }

    fun export(context: Context, name: String, author: String, notes: String, look: Look,
        selection: LookScope955, whole: Boolean = false, onPublished: (Uri) -> Unit = {}): Boolean {
        val hasIcon = IconDependency984.KEY in selection.ids
        if (hasIcon && look.iconDependency == null && Appearance.iconProblem984(context)) return false
        val chosen = try { LookParts955.select(look, selection).let { if (whole) it.copy(sourceCredits = look.sourceCredits) else it } }
            catch (_: IllegalArgumentException) { return false }
        if (ThemeResolver.bundled().resolve(chosen.overrides).rejectedKeys.isNotEmpty()) return false
        val attribution = LookCredits897.forExport(chosen.sourceCredits, author, notes)
            ?.takeIf { LookReferences902.portable(name, it) } ?: return false
        val parts = JSONObject()
        for (id in selection.ids) {
            val source = look.elementCredits[id] ?: if (id in LookParts955.present(look)) look.sourceCredits else null
            val protected = LookCredits897.forExport(source, author, notes) ?: return false
            if (!LookReferences902.portable(name, protected)) return false
            parts.put(id, protected.toJson())
        }
        val pictures = JSONObject()
        for (hash in chosen.pictureHashes()) {
            val bytes = AppearancePictures.original(context, hash) ?: return false
            pictures.put(hash, Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
        val version = if (hasIcon) 3 else 2
        val json = JSONObject().put("schemaVersion", version).put("minimumFeatureVersion", version)
            .put("scope", JSONArray(selection.ids.toList())).put("elementCredits", parts)
            .put("name", name.take(48)).put("author", attribution.author).put("credits", attribution.credits)
            .put("overrides", JSONObject(chosen.overrides as Map<*, *>))
            .put("backdrops", JSONObject(chosen.backdrops.mapKeys { it.key.name } as Map<*, *>))
            .put("pictures", pictures)
        if (hasIcon) json.put(IconDependency984.FIELD, checkNotNull(chosen.iconDependency).packageName.orEmpty())
        return LookPackages.publish955(context, name, json, onPublished)
    }
}
