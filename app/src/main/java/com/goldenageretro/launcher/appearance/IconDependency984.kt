/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import org.json.JSONException
import org.json.JSONObject

/** Desired decoration only: null package means explicit app-own icons; absent Look field means legacy/unselected. */
internal data class IconDependency984(val packageName: String?) {
    init { require(packageName == null || valid(packageName)) }
    companion object {
        const val KEY = "icon.pack"
        const val FIELD = "iconPack"
        const val MAX_PACKAGE = 256
        private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        fun valid(value: String): Boolean = value.length <= MAX_PACKAGE && PACKAGE.matches(value)
        fun read(json: JSONObject): IconDependency984? {
            if (!json.has(FIELD)) return null
            val raw = json.get(FIELD)
            if (raw !is String || raw.isNotEmpty() && !valid(raw)) throw JSONException("Invalid icon dependency")
            return IconDependency984(raw.ifEmpty { null })
        }
    }
}

internal sealed interface IconDependencyRead984 {
    data class Known(val choice: IconDependency984) : IconDependencyRead984
    data object Unavailable : IconDependencyRead984
}
