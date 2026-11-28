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
import com.goldenageretro.launcher.R
import org.json.JSONArray
import org.json.JSONObject

/** Existing native image targets and scoped restore offers, without filesystem paths or arbitrary hash authority. */
internal object ThemePictureCatalog {
    fun json(context: Context?, state: ThemeWorkspaceState): JSONArray = JSONArray(ThemePictureTargets.keys.map { key ->
        val own = LookParts955.value(state.look, key) != null
        JSONObject().put("key", key).put("label", label(context, key)).put("own", own)
            .put("imageId", hash(state.look, key) ?: JSONObject.NULL)
            .put("hasPicture", hash(state.look, key) != null).put("advanced", key.startsWith("overlay."))
            .put("source", if (own) "own" else if (hash(state.look, key) != null) "shared" else "theme")
            .put("restore", state.pictures.offer(state.look, key) ?: JSONObject.NULL)
    })

    fun hash(look: Look, key: String): String? {
        if (key !in ThemePictureTargets.keys) return null
        val value = if (key.startsWith("backdrop.")) {
            val scope = ScreenScope.valueOf(key.removePrefix("backdrop."))
            look.backdrops[scope] ?: look.backdrops[ScreenScope.BOTH]
        } else look.overrides[key]
        return value?.takeIf(ThemePictureTargets.hash::matches)
    }

    private fun label(context: Context?, key: String): String = context?.let {
        when (key) {
            "backdrop.BOTH" -> it.getString(R.string.look_scope_both)
            "backdrop.MAIN" -> it.getString(R.string.look_scope_main)
            "backdrop.COMPANION" -> it.getString(R.string.look_scope_companion)
            else -> propertyName900(it, key)
        }
    } ?: key
}
