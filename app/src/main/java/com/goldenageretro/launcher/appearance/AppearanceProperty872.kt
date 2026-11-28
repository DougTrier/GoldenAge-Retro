/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole

/** Font families as theme data writes them (Theme.kt `family:weight`). */
private val FAMILIES = listOf("sans", "serif", "selawik", "monoton", "mono", "vt323")

@Composable
internal fun ColourEditor872(theme: Theme, look: Look, colour: ColorRole, drafts: ColourDrafts872,
    onSelect: (ColorRole) -> Unit, kept: (Boolean) -> Unit) {
        AppearancePanel872(theme) {
            LookDropdown872(theme, stringResource(colourLabel872(colour)),
                ColorRole.entries.map { LookOption872(it.name, stringResource(colourLabel872(it))) },
                colour.name, listOf(look, colour)) { onSelect(ColorRole.valueOf(it)) }
            key(colour) { ColourRow(theme, colour, look, drafts) { value ->
                kept(Appearance.set("color.${colour.key}", value))
            } }
        }
}

@Composable
internal fun MetricEditor872(theme: Theme, look: Look, metric: MetricRole,
    onSelect: (MetricRole) -> Unit, kept: (Boolean) -> Unit) {
    val decimals = remember { java.text.NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 } }
        AppearancePanel872(theme) {
            LookDropdown872(theme, stringResource(metricLabel872(metric)),
                MetricRole.entries.map { LookOption872(it.name, stringResource(metricLabel872(it))) },
                metric.name, listOf(look, metric)) { onSelect(MetricRole.valueOf(it)) }
            key(metric) { val role = metric
                val key = "metric.${role.key}"
                val value = theme.metric(role)
                val step = (role.permitted.endInclusive - role.permitted.start) / 10f
                // A slider over the size's permitted range (baseline 1052), kept once it settles.
                ThemeSlider(theme, stringResource(metricLabel872(role)), value, role.permitted, step,
                    { decimals.format(it) + if (key in look.overrides) " *" else "" }) {
                    kept(Appearance.set(key, it.coerceIn(role.permitted).toString()))
                }
                AppearanceButtons872(theme) {
                    if (key in look.overrides) Action(stringResource(R.string.look_reset_this), theme, compact = true) {
                        kept(Appearance.set(key, null))
                    }
                }
            }
        }
}

@Composable
internal fun FontEditor872(theme: Theme, look: Look, font: TypeRole,
    onSelect: (TypeRole) -> Unit, kept: (Boolean) -> Unit) {
        AppearancePanel872(theme) {
            LookDropdown872(theme, stringResource(fontLabel872(font)),
                TypeRole.entries.map { LookOption872(it.name, stringResource(fontLabel872(it))) },
                font.name, listOf(look, font)) { onSelect(TypeRole.valueOf(it)) }
            key(font) { val role = font
                val key = "font.${role.key}"
                val now = theme.typography(role)
                val family = now.family.name.lowercase()
                Copy("${stringResource(fontLabel872(role))}: $family ${now.weight}" +
                    if (key in look.overrides) " *" else "", theme, MetricRole.CAPTION)
                AppearanceButtons872(theme) {
                    Action(stringResource(R.string.look_next_font), theme, compact = true) {
                        val next = FAMILIES[(FAMILIES.indexOf(family) + 1).mod(FAMILIES.size)]
                        kept(Appearance.set(key, "$next:${now.weight}"))
                    }
                    Action(stringResource(R.string.look_bolder), theme, compact = true) {
                        val weight = if (now.weight >= MAX_WEIGHT) DEFAULT_WEIGHT else now.weight + WEIGHT_STEP
                        kept(Appearance.set(key, "$family:$weight"))
                    }
                    if (key in look.overrides) Action(stringResource(R.string.look_reset_this), theme, compact = true) {
                        kept(Appearance.set(key, null))
                    }
                }
            }
        }
}

/** One colour: its current value, a field for a new one, and Reset when it is the person's own. */
@Composable
private fun ColourRow(theme: Theme, role: ColorRole, look: Look, drafts: ColourDrafts872, onSet: (String?) -> Unit) {
    val key = "color.${role.key}"
    val baseline = look.overrides[key] ?: String.format(java.util.Locale.ROOT, "#%06X", theme.color(role) and 0xFFFFFF)
    val typed = drafts.value(role, baseline)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
        SignInField(theme, stringResource(colourLabel872(role)), typed, secret = false) { text ->
            val next = text.take(7)
            drafts.update(role, baseline, next)
            if (Regex("#[0-9a-fA-F]{6}").matches(next)) onSet(next.uppercase())
        }
        // Sliders and swatches (baseline 1052) beside the code, which stays for those who know it.
        val shown = com.goldenageretro.theme.ThemeColor.parse(baseline) ?: theme.color(role)
        ColourPicker(theme, stringResource(colourLabel872(role)), shown, showCode = false, onChange = {}) { hex ->
            drafts.update(role, baseline, hex); onSet(hex)
        }
        AppearanceButtons872(theme) {
        Copy(stringResource(if (key in look.overrides) R.string.look872_your_value else R.string.look872_theme_value),
            theme, MetricRole.CAPTION, ColorRole.MUTED)
        if (key in look.overrides) Action(stringResource(R.string.look_reset_this), theme, compact = true) {
            onSet(null)
        }
        }
    }
}


private const val MAX_WEIGHT = 900
private const val DEFAULT_WEIGHT = 400
private const val WEIGHT_STEP = 100
