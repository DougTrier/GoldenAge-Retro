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
import com.goldenageretro.theme.BuiltInLooks
import com.goldenageretro.launcher.R
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Native snapshots only. A browser cannot construct a candidate or substitute its own Look data. */
internal sealed interface ThemeLookChoice {
    fun current(named: List<NamedLook>): Look?
    fun forUse(named: List<NamedLook>): Look? = if (this is Bundled) null else current(named)

    data object Default : ThemeLookChoice {
        override fun current(named: List<NamedLook>): Look = Look.EMPTY
    }

    data class Bundled(val snapshot: BuiltInLooks.BuiltIn) : ThemeLookChoice {
        override fun current(named: List<NamedLook>): Look = Look(snapshot.overrides, emptyMap())
    }

    data class Saved(val snapshot: NamedLook) : ThemeLookChoice {
        override fun current(named: List<NamedLook>): Look? = named.firstOrNull { it == snapshot }?.look
    }
}

/** All access is under the owning ThemeColorSession's peer lock; selectors confer no authorization. */
internal class ThemeLookOffers {
    private var offered = emptyMap<String, ThemeLookChoice>()
    private val bundled = BuiltInLooks.all()

    fun clear() { offered = emptyMap() }
    fun find(selector: String?): ThemeLookChoice? = selector?.let(offered::get)

    fun json(context: Context?, state: ThemeWorkspaceState): JSONObject {
        val choices = listOf(ThemeLookChoice.Default) + state.named.map { ThemeLookChoice.Saved(it) } +
            bundled.map { ThemeLookChoice.Bundled(it) }
        check(choices.size <= MAX_CHOICES)
        val next = linkedMapOf<String, ThemeLookChoice>()
        val options = choices.map { choice ->
            val selector = offered.entries.firstOrNull { it.value == choice }?.key
                ?: UUID.randomUUID().toString().replace("-", "")
            next[selector] = choice
            val label = when (choice) {
                ThemeLookChoice.Default -> context?.getString(R.string.theme_workspace_default_look) ?: "look.default"
                is ThemeLookChoice.Saved -> choice.snapshot.name
                is ThemeLookChoice.Bundled -> choice.snapshot.name
            }
            JSONObject().put("value", selector).put("label", label)
                .put("kind", when (choice) {
                    is ThemeLookChoice.Saved -> "saved"
                    is ThemeLookChoice.Bundled -> "bundled"
                    ThemeLookChoice.Default -> "default"
                })
        }
        offered = next
        return JSONObject().put("options", JSONArray(options))
            .put("savedAvailable", state.savedLooksAvailable).put("naming", true).put("trials", true)
    }

    private companion object { const val MAX_CHOICES = 32 }
}
