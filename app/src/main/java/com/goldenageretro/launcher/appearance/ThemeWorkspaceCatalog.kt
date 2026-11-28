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
import com.goldenageretro.persistence.RegisteredPlatforms
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.ImageRole
import com.goldenageretro.theme.LibraryView
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeColor
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import com.goldenageretro.theme.ThemeResolver
import com.goldenageretro.theme.TypeRole
import com.goldenageretro.theme.Typeface
import java.util.Locale
import java.util.Properties
import org.json.JSONArray
import org.json.JSONObject

/** Native schema inventory, not a browser-defined settings or filesystem interface. */
internal object ThemeWorkspaceCatalog {
    private val baseline by lazy { ThemeResolver.bundled().resolve(emptyMap()).theme }
    private val defaults: Map<String, String> by lazy {
        val bytes = checkNotNull(ThemeResolver::class.java.getResourceAsStream("/themes/default.properties")).use {
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            var count = it.read(buffer)
            while (count > 0) {
                check(output.size() + count <= 8192)
                output.write(buffer, 0, count)
                count = it.read(buffer)
            }
            check(count == -1)
            output.toByteArray()
        }
        val properties = Properties().apply { bytes.inputStream().reader(Charsets.UTF_8).use(::load) }
        properties.stringPropertyNames().filter { it != "schema" }.sorted().associateWith(properties::getProperty)
    }

    private const val MAX_FIELDS = 512
    private const val MAX_LAYOUT_SCOPES = 256
    private const val MAX_LAYOUT_KEY_LENGTH = 64
    private const val MAX_LAYOUT_LABEL_LENGTH = 256
    private val fontOptions = Typeface.entries.flatMap { family -> (400..900 step 100).map { weight ->
        "${family.name.lowercase(Locale.ROOT)}:$weight"
    } }

    private val knownKeys by lazy {
        defaults.keys + IconDependency984.KEY + ThemeLabel.entries.map { "label.${it.key}" } +
            ElementProperty.entries.map { "all.${it.key}" } + ThemeElement.entries.flatMap { element ->
                ElementProperty.entries.filter(element::applies).map { "el.${element.key}.${it.key}" }
            }
    }

    fun accepts(key: String): Boolean = key in knownKeys || ThemeResolver.isViewKey(key)

    fun json(context: Context?, state: ThemeWorkspaceState, device: String): JSONObject {
        val theme = Appearance.theme(baseline, state.look)
        val rejected = Appearance.refused(state.look)
        val fields = defaults.keys.map { roleField(context, state.look, theme, it, rejected) } +
            elementFields(context, state.look, theme) + sharedFields(state.look) +
            labelFields(context, state.look, theme) + viewFields(state.look, theme) + iconField(state.look)
        check(fields.size <= MAX_FIELDS)
        val seed = ThemeColor.hex(theme.color(ColorRole.SURFACE))
        for (field in fields) {
            if (context != null) field.put("label", propertyName900(context, field.getString("key")))
            if (field.getString("kind") == "color") {
                val color = ThemeColor.parse(field.optString("desired"))
                    ?: ThemeColor.parse(field.optString("effective"))
                field.put("pickerColor", color?.let(ThemeColor::hex) ?: seed)
            }
        }
        return JSONObject().put("revision", state.revision).put("device", device)
            .put("canUndo", state.canUndo).put("undoDepth", state.undoDepth).put("fields", JSONArray(fields))
            .put("pictures", ThemePictureCatalog.json(context, state))
            .put("layoutScopes", layoutScopes(context))
            .put("trial", state.trial?.let { JSONObject().put("id", it.id).put("label", it.label) } ?: JSONObject.NULL)
    }

    /** Shipped metadata only; no user's library or installed applications are enumerated. */
    private fun layoutScopes(context: Context?): JSONArray {
        val keys = RegisteredPlatforms.ids.map(ThemeResolver::viewKey).sorted()
        check(keys.size <= MAX_LAYOUT_SCOPES && keys.distinct().size == keys.size)
        return JSONArray(keys.map { key ->
            check(key.length <= MAX_LAYOUT_KEY_LENGTH && ThemeResolver.isViewKey(key))
            val label = context?.let { propertyName900(it, key) } ?: key
            check(label.isNotBlank() && label.length <= MAX_LAYOUT_LABEL_LENGTH)
            JSONObject().put("key", key).put("label", label).put("inherits", ThemeResolver.viewKey(null))
        })
    }


    private fun elementFields(context: Context?, look: Look, theme: Theme): List<JSONObject> =
        ThemeElement.entries.flatMap { element ->
            ElementProperty.entries.filter(element::applies).map { property ->
                val key = "el.${element.key}.${property.key}"
                val shared = "all.${property.key}"
                val wanted = look.overrides[key] ?: look.overrides[shared]
                val effective = elementValue(theme, element, property)
                val name = context?.let { themingPartName1052(it, key) } ?: key
                val kind = if (element.range(property) == null) "color" else "number"
                elementField(key, name, look, effective, element.range(property), property)
                    .put("element", element.key).put("requested", wanted ?: JSONObject.NULL)
                    .put("elementLabel", context?.getString(elementName1052(element)) ?: element.key)
                    .put("source", source(look, key, shared))
                    .put("adjusted", wanted != null && !equivalent(wanted, effective, kind))
            }
        }

    private fun source(look: Look, key: String, shared: String): String = when {
        key in look.overrides -> "own"
        shared in look.overrides -> "all"
        else -> "default"
    }

    private fun sharedFields(look: Look): List<JSONObject> = ElementProperty.entries.map { property ->
        val key = "all.${property.key}"
        val range = ThemeElement.entries.mapNotNull { it.range(property) }.takeIf { it.isNotEmpty() }
            ?.let { it.minOf { range -> range.start }..it.maxOf { range -> range.endInclusive } }
        elementField(key, key, look, look.overrides[key], range, property)
    }

    private fun labelFields(context: Context?, look: Look, theme: Theme): List<JSONObject> =
        ThemeLabel.entries.map { label ->
            val key = "label.${label.key}"
            val original = context?.getString(labelName1052(label))
            field(key, original ?: key, "text", "text", look, theme.label(label) ?: original)
                .put("maxLength", ThemeLabel.MAX_LENGTH)
        }

    private fun viewFields(look: Look, theme: Theme): List<JSONObject> =
        (setOf(ThemeResolver.viewKey(null)) + look.overrides.keys.filter(ThemeResolver::isViewKey))
            .sorted().map { key ->
            val platform = key.removePrefix("view.").takeUnless { it == ThemeResolver.VIEW_DEFAULT }
            field(key, key, "layout", "select", look, theme.view(platform).key)
                .put("options", JSONArray(LibraryView.entries.map { it.key }))
                .put("advanced", platform != null)
        }

    private fun roleField(context: Context?, look: Look, theme: Theme, key: String,
        rejected: Set<String>): JSONObject = when {
        key.startsWith("color.") -> ColorRole.entries.first { key == "color.${it.key}" }.let {
            field(key, context?.getString(colourLabel872(it)) ?: key, "colors", "color", look,
                ThemeColor.hex(theme.color(it)))
        }
        key.startsWith("metric.") -> MetricRole.entries.first { key == "metric.${it.key}" }.let {
            number(field(key, context?.getString(metricLabel872(it)) ?: key, "sizes", "number", look,
                theme.metric(it).toString()), it.permitted)
        }
        key.startsWith("font.") -> TypeRole.entries.first { key == "font.${it.key}" }.let {
            val typography = theme.typography(it)
            field(key, context?.getString(fontLabel872(it)) ?: key, "text", "select", look,
                "${typography.family.name.lowercase(Locale.ROOT)}:${typography.weight}")
                .put("options", JSONArray(fontOptions))
        }
        key.startsWith("image.") -> ImageRole.entries.first { key == "image.${it.key}" }.let {
            field(key, key, "pictures", "select", look, theme.image(it))
                .put("options", JSONArray(it.permitted.sorted()))
        }
        else -> brandField(look, key, defaults[key], rejected)
    }

    private fun elementValue(theme: Theme, element: ThemeElement, property: ElementProperty): String {
        val style = theme.element(element)
        return when (property) {
            ElementProperty.FILL -> style.fill?.let(ThemeColor::hex) ?: Theme.NO_FILL
            ElementProperty.CONTENT -> ThemeColor.hex(style.content ?: theme.color(ColorRole.TEXT))
            ElementProperty.BORDER -> ThemeColor.hex(style.border ?: theme.color(ColorRole.ACCENT))
            else -> {
                val own = when (property) {
                    ElementProperty.ROUND -> style.round
                    ElementProperty.HEIGHT -> style.height
                    ElementProperty.WIDTH -> style.width
                    else -> style.opacity
                }
                (own ?: defaultNumber(theme, element, property, checkNotNull(element.range(property)))).toString()
            }
        }
    }

    private fun elementField(key: String, label: String, look: Look, effective: String?,
        range: ClosedFloatingPointRange<Float>?, property: ElementProperty): JSONObject {
        val kind = if (range == null) "color" else "number"
        return field(key, label, "elements", kind, look, effective).also {
            if (range != null) number(it, range)
            it.put("property", property.key).put("allowsNone", property == ElementProperty.FILL)
        }
    }

}

/** A portable desired reference, never a statement about this device's installed applications. */
private fun iconField(look: Look): JSONObject = JSONObject()
    .put("key", IconDependency984.KEY).put("label", "Icon pack").put("group", "icons").put("kind", "text")
    .put("desired", look.iconDependency?.packageName.orEmpty().takeIf { look.iconDependency != null }
        ?: JSONObject.NULL)
    .put("effective", JSONObject.NULL).put("inherited", look.iconDependency == null).put("adjusted", false)
    .put("maxLength", IconDependency984.MAX_PACKAGE).put("advanced", true).put("declaredDependency", true)

private fun field(key: String, label: String, group: String, kind: String, look: Look,
    effective: String?): JSONObject {
    val desired = look.overrides[key]
    val equivalent = equivalent(desired, effective, kind)
    return JSONObject().put("key", key).put("label", label).put("group", group).put("kind", kind)
        .put("desired", desired ?: JSONObject.NULL).put("effective", effective ?: JSONObject.NULL)
        .put("inherited", desired == null).put("adjusted", desired != null && !equivalent)
}

private fun equivalent(desired: String?, effective: String?, kind: String): Boolean =
    desired == effective || when (kind) {
        "number" -> desired?.toFloatOrNull()?.let { it == effective?.toFloatOrNull() } ?: false
        "color" -> desired?.let(ThemeColor::parse)?.let { it == effective?.let(ThemeColor::parse) } ?: false
        else -> false
    }

private fun number(field: JSONObject, range: ClosedFloatingPointRange<Float>): JSONObject =
    field.put("min", range.start).put("max", range.endInclusive)

/** Brand fields use the native serialized format and native resolver, never browser CSS. */
private fun brandField(look: Look, key: String, baseline: String?, rejected: Set<String>): JSONObject {
    val current = look.overrides[key]?.takeUnless { key in rejected } ?: baseline
    return field(key, key, "brand", if (key == "brand.shadow") "color" else "text", look, current)
        .put("advanced", true)
}
