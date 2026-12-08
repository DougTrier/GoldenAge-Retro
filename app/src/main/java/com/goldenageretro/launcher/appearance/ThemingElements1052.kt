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
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.ElementStyle
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeColor
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@StringRes internal fun elementName1052(element: ThemeElement): Int = when (element) {
    ThemeElement.BUTTON -> R.string.theming1052_el_button
    ThemeElement.PRIMARY_BUTTON -> R.string.theming1052_el_primary
    ThemeElement.PLAY_BUTTON -> R.string.theming1052_el_play
    ThemeElement.FAVORITE_BUTTON -> R.string.theming1052_el_favorite
    ThemeElement.GAME_CARD -> R.string.theming1052_el_card
    ThemeElement.PLATFORM_ROW -> R.string.theming1052_el_row
    ThemeElement.TAB -> R.string.theming1052_el_tab
    ThemeElement.PANEL -> R.string.theming1052_el_panel
    ThemeElement.DIALOG -> R.string.theming1052_el_dialog
    ThemeElement.SEARCH_FIELD -> R.string.theming1052_el_search
    ThemeElement.FOCUS_RING -> R.string.theming1052_el_focus
    ThemeElement.OVERLAY -> R.string.theming1052_el_overlay
}

@StringRes private fun propertyName(property: ElementProperty): Int = when (property) {
    ElementProperty.FILL -> R.string.theming1052_fill
    ElementProperty.CONTENT -> R.string.theming1052_content
    ElementProperty.BORDER -> R.string.theming1052_border
    ElementProperty.ROUND -> R.string.theming1052_round
    ElementProperty.HEIGHT -> R.string.theming1052_height
    ElementProperty.WIDTH -> R.string.theming1052_width
    ElementProperty.OPACITY -> R.string.theming1052_opacity
}

@StringRes internal fun labelName1052(label: ThemeLabel): Int = when (label) {
    ThemeLabel.PLAY -> R.string.card_play
    ThemeLabel.FAVORITE -> R.string.browser_favorite
    ThemeLabel.TAB_BBS -> R.string.bbs_tab
    ThemeLabel.TAB_LIBRARY -> R.string.library
    ThemeLabel.TAB_APPS -> R.string.apps
    ThemeLabel.TAB_MANUAL -> R.string.manual
    ThemeLabel.TAB_SETTINGS -> R.string.settings
    ThemeLabel.ALL_PLATFORMS -> R.string.browser_all_platforms
    ThemeLabel.FAVORITES -> R.string.browser_favorites_row
    ThemeLabel.SEARCH -> R.string.browser_search
}

/** A readable name for an element, "Match all" or word value ("Play button: Fill"), or null for any other key. */
internal fun themingPartName1052(context: Context, key: String): String? {
    val parts = key.split('.')
    fun property(k: String) = ElementProperty.entries.firstOrNull { it.key == k }?.let { context.getString(propertyName(it)) }
    return when {
        parts.size == 3 && parts[0] == "el" -> {
            val element = ThemeElement.entries.firstOrNull { it.key == parts[1] } ?: return null
            context.getString(elementName1052(element)) + ": " + (property(parts[2]) ?: return null)
        }
        parts.size == 2 && parts[0] == "all" ->
            context.getString(R.string.theming1052_all_elements) + ": " + (property(parts[1]) ?: return null)
        parts.size == 2 && parts[0] == "label" -> {
            val label = ThemeLabel.entries.firstOrNull { it.key == parts[1] } ?: return null
            context.getString(R.string.theming1052_words) + ": " + context.getString(labelName1052(label))
        }
        // A platform's cover overlay (IMP-32.09).
        parts.size == 2 && parts[0] == "overlay" ->
            context.getString(R.string.overlays1077_part, com.goldenageretro.persistence.SearchLibrary.systemName(parts[1]))
        // A Library view (IMP-32.05): the default, or one platform's.
        parts.size == 2 && parts[0] == "view" -> context.getString(R.string.look1075_view_of,
            if (parts[1] == com.goldenageretro.theme.ThemeResolver.VIEW_DEFAULT) context.getString(R.string.look1075_view_default_name)
            else com.goldenageretro.persistence.SearchLibrary.systemName(parts[1]))
        else -> null
    }
}

/**
 * Elements (baseline 1052): choose one, see it as drawn, and change each property it has with sliders. "Match all" sets
 * a property for every element at once and lets go of each one's own value; unticking keeps this element's value as its
 * own. A colour changed to stay readable says so, with the colour asked for (never silently).
 */
@Composable
internal fun ElementsEditor1052(theme: Theme, look: Look, kept: (Boolean) -> Unit) {
    var elementName by rememberSaveable { mutableStateOf(ThemeElement.PRIMARY_BUTTON.name) }
    val element = ThemeElement.entries.firstOrNull { it.name == elementName } ?: ThemeElement.PRIMARY_BUTTON
    var preview by rememberSaveable { mutableStateOf<String?>(null) }
    var previewKey by rememberSaveable { mutableStateOf<String?>(null) }
    // The live preview: this look with the value being slid, before it is kept.
    val activePreview = preview
    val activePreviewKey = previewKey
    val shownTheme = if (activePreview != null && activePreviewKey != null)
        Appearance.theme(theme, look.copy(overrides = look.overrides + (activePreviewKey to activePreview))) else theme
    val style = shownTheme.element(element)
    AppearancePanel872(theme) {
        LookDropdown872(theme, stringResource(elementName1052(element)),
            ThemeElement.entries.map { LookOption872(it.name, stringResource(elementName1052(it))) },
            element.name, listOf(look, element)) { elementName = it; preview = null; previewKey = null }
        ElementPreview(shownTheme, style)
        if (style.adjusted.isNotEmpty()) style.adjusted.forEach { property ->
            Copy(stringResource(R.string.theming1052_adjusted, stringResource(propertyName(property)),
                style.requested[property].orEmpty()), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        }
        key(element) {
            // One property open at a time, chosen from a row of buttons, so a controller never scrolls past every picker.
            val properties = ElementProperty.entries.filter(element::applies)
            var propertyName by rememberSaveable { mutableStateOf(properties.first().name) }
            val property = properties.firstOrNull { it.name == propertyName } ?: properties.first()
            AppearanceButtons872(theme) {
                for (each in properties) Action(stringResource(propertyName(each)), theme, compact = true,
                    primary = each == property) { propertyName = each.name; preview = null; previewKey = null }
            }
            key(property) {
                PropertyEditor(theme, look, element, property, style,
                    onPreview = { k, v -> previewKey = k; preview = v }) { changes ->
                    preview = null; previewKey = null
                    kept(Appearance.setMany(changes))
                }
            }
            val own = ElementProperty.entries.map { "el.${element.key}.${it.key}" }.filter { it in look.overrides }
            if (own.isNotEmpty()) Action(stringResource(R.string.theming1052_reset_element), theme, compact = true) {
                kept(Appearance.setMany(own.associateWith { null }))
            }
        }
    }
}

/** One property: its "Match all" box and Reset first, then a colour picker or a slider. */
@Composable
private fun PropertyEditor(theme: Theme, look: Look, element: ThemeElement, property: ElementProperty, style: ElementStyle,
    onPreview: (String, String) -> Unit, onKeep: (Map<String, String?>) -> Unit) {
    val ownKey = "el.${element.key}.${property.key}"
    val allKey = "all.${property.key}"
    val matched = ownKey !in look.overrides && allKey in look.overrides
    val target = if (matched) allKey else ownKey
    // Ticking "Match all" makes this value everyone's and lets go of each element's own for this property.
    fun keepValue(value: String) = onKeep(if (matched) mapOf(allKey to value) else mapOf(ownKey to value))
    val name = stringResource(propertyName(property))
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AppearanceButtons872(theme) {
            // The box: on, every element shares this value; off, this element keeps its own.
            Action(stringResource(if (matched) R.string.theming1052_match_all_on else R.string.theming1052_match_all_off), theme,
                compact = true, description = stringResource(R.string.theming1052_match_all_hint, name.lowercase())) {
                val value = look.overrides[ownKey] ?: look.overrides[allKey] ?: currentText(theme, element, property, style)
                if (!matched) onKeep(mapOf(allKey to value) + ThemeElement.entries.map { "el.${it.key}.${property.key}" to null })
                else onKeep(mapOf(ownKey to value))
            }
            if (ownKey in look.overrides || (matched)) Action(stringResource(R.string.look_reset_this), theme, compact = true) {
                onKeep(mapOf(target to null))
            }
            Copy(stringResource(when { ownKey in look.overrides -> R.string.look872_your_value; matched -> R.string.theming1052_matched
                else -> R.string.look872_theme_value }), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }
        when (property) {
            ElementProperty.FILL, ElementProperty.CONTENT, ElementProperty.BORDER -> {
                val now = when (property) { ElementProperty.FILL -> style.fill; ElementProperty.CONTENT -> style.content
                    else -> style.border } ?: theme.color(ColorRole.SURFACE)
                ColourPicker(theme, name, now, onChange = { onPreview(target, ThemeColor.hex(it)) }) { keepValue(it) }
                if (property == ElementProperty.FILL) Action(stringResource(R.string.theming1052_no_fill), theme, compact = true) {
                    keepValue(Theme.NO_FILL)
                }
            }
            else -> {
                val range = element.range(property) ?: return@Column
                val now = when (property) { ElementProperty.ROUND -> style.round; ElementProperty.HEIGHT -> style.height
                    ElementProperty.WIDTH -> style.width; else -> style.opacity } ?: defaultNumber(theme, element, property, range)
                val step = if (property == ElementProperty.OPACITY) 0.05f else if (property == ElementProperty.ROUND) 2f else 4f
                ThemeSlider(theme, name, now, range, step, { if (property == ElementProperty.OPACITY) "${(it * 100).roundToInt()}%"
                    else if (property == ElementProperty.ROUND) "${it.roundToInt()}%" else "${it.roundToInt()} dp" },
                    onChange = { onPreview(target, it.toString()) }) { keepValue(it.toString()) }
            }
        }
    }
}

internal fun defaultNumber(theme: Theme, element: ThemeElement, property: ElementProperty, range: ClosedFloatingPointRange<Float>): Float =
    when (property) {
        ElementProperty.OPACITY -> if (element == ThemeElement.OVERLAY) theme.metric(MetricRole.BACKDROP_SHADE) else range.endInclusive
        ElementProperty.HEIGHT -> theme.metric(MetricRole.ACTION).coerceIn(range.start, range.endInclusive)
        ElementProperty.ROUND -> (theme.metric(MetricRole.CORNER) / theme.metric(MetricRole.ACTION) * 100f).coerceIn(range.start, range.endInclusive)
        else -> range.start
    }

private fun currentText(theme: Theme, element: ThemeElement, property: ElementProperty, style: ElementStyle): String = when (property) {
    ElementProperty.FILL -> style.fill?.let(ThemeColor::hex) ?: Theme.NO_FILL
    ElementProperty.CONTENT -> ThemeColor.hex(style.content ?: theme.color(ColorRole.TEXT))
    ElementProperty.BORDER -> ThemeColor.hex(style.border ?: theme.color(ColorRole.ACCENT))
    else -> (element.range(property)?.let { defaultNumber(theme, element, property, it) } ?: 0f).toString()
}

/** The element drawn as it will look: its fill, outline, roundness, size and a sample of its text. */
@Composable
internal fun ElementPreview(theme: Theme, style: ElementStyle) {
    val shape = elementShape(theme, style.round)
    val sample = stringResource(R.string.theming1052_sample)
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.background(Color(style.fill ?: theme.color(style.element.readOn)).copy(alpha = style.opacity ?: 1f), shape)
            .border(theme.metric(MetricRole.OUTLINE).dp, Color(style.border ?: theme.color(ColorRole.MUTED)).copy(
                alpha = if (style.border != null) 1f else 0.3f), shape)
            .width((style.width ?: 180f).dp).height((style.height ?: 64f).dp), contentAlignment = Alignment.Center) {
            Copy(sample, theme, ink = style.content ?: theme.color(ColorRole.TEXT), maxLines = 1)
        }
    }
}

/**
 * Words (baseline 1052, INV-636): each element's text a person may change. Only what is shown changes; the original
 * stays the name screen readers, voice commands and search use.
 */
@Composable
internal fun LabelsEditor1052(theme: Theme, look: Look, kept: (Boolean) -> Unit) {
    AppearancePanel872(theme) {
        Copy(stringResource(R.string.theming1052_words_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
        for (label in ThemeLabel.entries) key(label) {
            val keyName = "label.${label.key}"
            val original = stringResource(labelName1052(label))
            // What is typed is kept once typing settles, so a word is one Undo step; an empty or unusable word waits.
            var pending by rememberSaveable { mutableStateOf<String?>(null) }
            val generation = remember { Appearance.editorGeneration.value }
            LaunchedEffect(pending) {
                val words = pending ?: return@LaunchedEffect
                delay(THEMING_SETTLE_MS)
                if (ThemeLabel.valid(words)) {
                    Appearance.keepEditorEdit(generation) {
                        kept(Appearance.set(keyName, if (words == original) null else words))
                    }
                    pending = null
                }
            }
            Copy(original, theme, MetricRole.CAPTION, ColorRole.MUTED)
            SignInField(theme, original, pending ?: look.overrides[keyName] ?: original, secret = false) { text ->
                pending = text.take(ThemeLabel.MAX_LENGTH)
            }
            if (keyName in look.overrides) Action(stringResource(R.string.theming1052_original, original), theme, compact = true) {
                pending = null; kept(Appearance.set(keyName, null))
            }
        }
    }
}
