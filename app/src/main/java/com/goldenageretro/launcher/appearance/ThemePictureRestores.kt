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
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Existing native picture destinations only; never a path or an arbitrary browser-defined property. */
internal object ThemePictureTargets {
    val keys: Set<String> by lazy { LookParts955.supported.filterTo(sortedSetOf()) {
        it.startsWith("backdrop.") || ThemeResolver.isOverlayKey(it)
    } }
    val hash = Regex("[0-9a-f]{64}")
    val identity = Regex("[0-9a-f]{32}")
}

/** Immutable restore values under Appearance's lock; no storage, decoder, authorization or independent writer. */
internal class ThemePictureRestores private constructor(private val entries: Map<String, PictureRestore>) {
    fun json(): JSONObject = JSONObject().put("schema", 1).put("entries", JSONArray(entries.values.map { it.json() }))

    fun offer(look: Look, key: String): String? = entries[key]?.takeIf { it.matches(look) }?.id

    fun retained(look: Look): ThemePictureRestores = ThemePictureRestores(entries.filterValues { it.matches(look) })

    /** A no-op cannot erase a previously promised restoration by remembering the installed value as its own past. */
    fun dropped(before: Look, next: Look, key: String, id: String): ThemePictureRestores? {
        val value = key.takeIf(ThemePictureTargets.keys::contains)?.let { LookParts955.value(next, it) }
            ?.takeIf(ThemePictureTargets.hash::matches)
        if (!ThemePictureTargets.identity.matches(id) || value == null) return null
        return if (LookParts955.value(before, key) == value) this else {
            val record = PictureRestore(id, key, LookParts955.select(before, LookScope955(setOf(key))), value,
                LookParts955.allocation(next)[key], pictureFallback(before, key))
            val result = ThemePictureRestores(retained(next).entries + (key to record))
            result.takeIf { read(it.json()) != null }
        }
    }

    /** Merge precisely the selected component and its attribution; unrelated edits never come from a saved snapshot. */
    fun restored(look: Look, key: String, id: String): Look? {
        val record = entries[key]?.takeIf { it.id == id && it.matches(look) } ?: return null
        val merged = LookParts955.merge(look, record.previous, LookScope955(setOf(key)), emptySet())
        return merged.look.takeIf { merged.refused.isEmpty() }
    }

    companion object {
        const val MAX_BYTES = 1024 * 1024
        val EMPTY = ThemePictureRestores(emptyMap())

        /** Malformed persisted state is unavailable, never repaired by accepting a subset of its records. */
        fun read(json: JSONObject): ThemePictureRestores? = try {
            require(json.toString().toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
            require(json.keys().asSequence().toSet() == setOf("schema", "entries") && json.opt("schema") == 1)
            val source = json.getJSONArray("entries")
            require(source.length() <= ThemePictureTargets.keys.size)
            val records = (0 until source.length()).map { PictureRestore.read(source.getJSONObject(it)) }
            require(records.map { it.key }.toSet().size == records.size)
            ThemePictureRestores(records.associateBy { it.key })
        } catch (_: IllegalArgumentException) { null } catch (_: JSONException) { null }
    }
}

private data class PictureRestore(val id: String, val key: String, val previous: Look, val installed: String,
    val credits: LookCredits897?, val fallback: Map<String, String?>) {
    fun matches(look: Look): Boolean = LookParts955.value(look, key) == installed &&
        LookParts955.allocation(look)[key] == credits &&
        fallback.all { (name, value) -> LookParts955.value(look, name) == value }

    fun json(): JSONObject = JSONObject().put("id", id).put("key", key).put("previous", previous.toJson())
        .put("installed", installed).put("credits", credits?.toJson() ?: JSONObject.NULL)
        .put("fallback", JSONObject().also { json ->
            fallback.forEach { (key, value) -> json.put(key, value ?: JSONObject.NULL) }
        })

    companion object {
        fun read(json: JSONObject): PictureRestore {
            require(json.keys().asSequence().toSet() ==
                setOf("id", "key", "previous", "installed", "credits", "fallback"))
            val id = text(json, "id"); val key = text(json, "key"); val installed = text(json, "installed")
            require(ThemePictureTargets.identity.matches(id) && key in ThemePictureTargets.keys)
            require(ThemePictureTargets.hash.matches(installed))
            val previous = previous(json.getJSONObject("previous"), key)
            val credits = if (json.get("credits") === JSONObject.NULL) null else
                LookCredits897.fromLook(JSONObject().put("sourceCredits", json.getJSONObject("credits")))
            val raw = json.getJSONObject("fallback")
            val fallback = raw.keys().asSequence().associateWith { name ->
                raw.get(name).takeUnless { it === JSONObject.NULL }?.let { require(it is String); it }
            }
            require(validFallback(previous, key, fallback))
            return PictureRestore(id, key, previous, installed, credits, fallback)
        }

        private fun previous(json: JSONObject, key: String): Look {
            require(json.keys().asSequence().all {
                it in setOf("overrides", "backdrops", "sourceCredits", "elementCredits")
            })
            val overrides = json.getJSONObject("overrides"); val backdrops = json.getJSONObject("backdrops")
            require(overrides.keys().asSequence().all { it == key && overrides.get(it) is String })
            require(backdrops.keys().asSequence().all { "backdrop.$it" == key && backdrops.get(it) is String })
            val look = Look.of(json)
            require(look.elementCredits.keys.all { it == key })
            require(LookParts955.value(look, key)?.let(ThemePictureTargets.hash::matches) != false)
            return look
        }

        private fun validFallback(previous: Look, key: String, fallback: Map<String, String?>): Boolean {
            if (!key.startsWith("backdrop.") || LookParts955.value(previous, key) != null) return fallback.isEmpty()
            val shared = key != "backdrop.BOTH"
            val inherited = fallback["backdrop.BOTH"]
            val expected = if (shared && inherited != null) setOf("backdrop.BOTH")
                else if (shared) setOf("backdrop.BOTH", "image.backdrop") else setOf("image.backdrop")
            return fallback.keys == expected && (inherited == null || ThemePictureTargets.hash.matches(inherited)) &&
                fallback["image.backdrop"] in setOf(null, "arcade", "none")
        }

        private fun text(json: JSONObject, key: String): String = json.get(key).let { require(it is String); it }
    }
}

private fun pictureFallback(look: Look, key: String): Map<String, String?> {
    if (!key.startsWith("backdrop.") || LookParts955.value(look, key) != null) return emptyMap()
    val fallback = linkedMapOf<String, String?>()
    if (key != "backdrop.BOTH") {
        fallback["backdrop.BOTH"] = look.backdrops[ScreenScope.BOTH]
    }
    if (fallback["backdrop.BOTH"] == null) fallback["image.backdrop"] = look.overrides["image.backdrop"]
    return fallback
}

/** Installing verified art and explicitly clearing a picture use the same native component representation. */
internal fun workspacePictureCandidate(look: Look, key: String, hash: String?): Look =
    if (key.startsWith("backdrop.")) {
    val scope = ScreenScope.valueOf(key.removePrefix("backdrop."))
    look.copy(backdrops = if (hash == null) look.backdrops - scope else look.backdrops + (scope to hash))
} else look.copy(overrides = if (hash == null) look.overrides - key else look.overrides + (key to hash))
