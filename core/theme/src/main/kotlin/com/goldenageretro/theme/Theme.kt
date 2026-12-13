/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.theme

import java.io.InputStream
import java.util.Collections
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

/** These foundation roles are deliberately smaller than the later production import schema. */
enum class ColorRole(val key: String) {
    BACKGROUND("background"), SURFACE("surface"), TEXT("text"), MUTED("muted"), ACCENT("accent"), FOCUS("focus"),
    /** Rows, chips and results inside a panel (concept R001, IMPLEMENTATION-BASELINE-50). */
    INSET("inset"),
    /**
     * The BBS's terminal screen, its text in the 1990s look, and its text in the Green screen look (the approved BBS
     * drawings, DOC-26.06; IMPLEMENTATION-BASELINE-77). Both texts must read on the screen colour.
     */
    TERMINAL("terminal"), TERMINAL_TEXT("terminalText"), TERMINAL_GREEN("terminalGreen"),
    /** The header's record dot (baseline 656, INV-559): a graphic, at least 3:1 against the background. */
    RECORD("record"),
    /**
     * The Random game's slot-machine cabinet (baseline 677, Doug's reference of a classic chrome cabinet, October 15,
     * 2026): its body, gold trim, chrome and chrome shade, reel paper and reel text, payline, marquee bulbs, lever knob,
     * and the belly glass's night and neon. The texts must read on what they sit on, or the theme is refused.
     */
    CABINET("cabinet"), TRIM("trim"), CHROME("chrome"), CHROME_SHADE("chromeShade"), REEL("reel"), REEL_TEXT("reelText"),
    PAYLINE("payline"), BULB("bulb"), LEVER("lever"), NIGHT("night"), NEON("neon")
}

/**
 * A themed size or strength, read with [Theme.metric]. [key] is its theme-data name after `metric.`; its `Sp` or
 * `Dp` ending names the unit the value is meant in. [permitted] is the inclusive range a value must fall in: a bundled
 * default outside it is refused, and an override outside it, not a number or not finite is rejected and keeps the
 * default.
 */
enum class MetricRole(val key: String, val permitted: ClosedFloatingPointRange<Float>) {
    BODY("bodySp", 16f..32f), TITLE("titleSp", 24f..64f), BRAND("brandSp", 24f..72f),
    GAP("gapDp", 8f..32f), PADDING("paddingDp", 12f..48f), CORNER("cornerDp", 0f..32f),
    ACTION("actionDp", 48f..96f), OUTLINE("outlineDp", 2f..6f),
    /** A panel's state heading, secondary lines, and a compact button's drawn height (its touch target stays ACTION; baseline 50). */
    HEAD("headSp", 20f..48f), CAPTION("captionSp", 12f..24f), COMPACT("compactDp", 36f..72f),
    /**
     * How strongly the backdrop is dimmed by the background colour, and how opaque glass panels are over it (baseline 55,
     * the approved C27 look). The floors keep text readable over any backdrop picture.
     */
    BACKDROP_SHADE("backdropShade", 0.5f..0.95f), GLASS("glassOpacity", 0.6f..1f),
    /**
     * Scanlines over every screen (IMP-32.07, INV-692): how dark one line in every three device pixels is drawn, 0 for
     * none. At most 0.4, so text under them stays readable.
     */
    SCANLINES("scanlines", 0f..0.4f)
}

/** A bundled picture a theme names; only the listed values are accepted (a custom picture is the import schema's job). */
enum class ImageRole(val key: String, val permitted: Set<String>) {
    /** The picture behind every page: Goldenage's original arcade-room art (goldenage-arcade-r017), or none. */
    BACKDROP("backdrop", setOf("arcade", "none")),
    /** The Random game cabinet: Doug's picture of a chrome machine (baseline 677), or the drawn cabinet. */
    CABINET("cabinet", setOf("neon", "drawn"))
}

/**
 * How a platform's games are laid out in the Library (IMP-32.05, INV-690): the list of cards with their details, a grid
 * of covers, or a carousel, one row of large covers. A look value, `view.default` or `view.<platform>`, so a shared look
 * carries it.
 */
enum class LibraryView(val key: String) { LIST("list"), GRID("grid"), CAROUSEL("carousel") }

/** TERMINAL is the BBS's fixed-width face (baseline 77). */
enum class TypeRole(val key: String) { BODY("body"), TITLE("title"), BRAND("brand"), TERMINAL("terminal") }
/** MONO is the platform's fixed-width family; VT323 the bundled terminal face (SIL OFL; Doug approved 2026-09-29). */
enum class Typeface { SANS, SERIF, SELAWIK, MONOTON, MONO, VT323 }

/**
 * A family and weight for one [TypeRole]. Theme data writes it `family:weight`, for example `selawik:700`: the family
 * is `sans`, `serif`, `selawik`, `monoton`, `mono` or `vt323`, and the weight a multiple of 100 from 400 to 900.
 * Anything else is rejected (an override keeps the default; a bundled default is refused). The class itself checks
 * nothing: [ThemeResolver] does.
 */
data class Typography(val family: Typeface, val weight: Int)

/**
 * One complete look: a value for every [ColorRole], [MetricRole], [TypeRole] and [ImageRole], and the [brand] title
 * treatment. Only this module builds one (the constructor is internal): from the bundled default, then through
 * [ThemeResolver.resolve]. It keeps its own copies of the maps it is given, so later changes to them do not reach it.
 *
 * The accessors never fail for a Theme this module built, because every path that builds one fills every role. A
 * missing role would throw [NoSuchElementException]; that would be a defect here, not a theme-data outcome.
 *
 * @property brand how the brand title is drawn: gradient, shadow, strokes, swash and neon initials.
 */
class Theme internal constructor(
    colors: Map<ColorRole, Long>, metrics: Map<MetricRole, Float>, typography: Map<TypeRole, Typography>, val brand: BrandTreatment,
    images: Map<ImageRole, String>,
    /** Accepted element values by key (`el.<element>.<property>`, `all.<property>`); baseline 1052. */
    elements: Map<String, String> = emptyMap(),
    labels: Map<ThemeLabel, String> = emptyMap(),
    /** Accepted Library views by platform, [ThemeResolver.VIEW_DEFAULT] for every other (IMP-32.05). */
    views: Map<String, LibraryView> = emptyMap(),
    /** Accepted cover overlays by platform: the SHA-256 of a managed picture (IMP-32.09). */
    overlays: Map<String, String> = emptyMap(),
) {
    private val colors = colors.toMap()
    private val metrics = metrics.toMap()
    private val typography = typography.toMap()
    private val images = images.toMap()
    private val elements = elements.toMap()
    private val labels = labels.toMap()
    private val views = views.toMap()
    private val overlays = overlays.toMap()
    // At most one resolved style per element. Each immutable Theme owns its own lazy cache.
    private val styles = ConcurrentHashMap<ThemeElement, ElementStyle>()

    /** The managed picture drawn over [platform]'s covers, by its SHA-256; null for none (IMP-32.09, INV-695). */
    fun overlay(platform: String?): String? = platform?.let { overlays[it] }

    /** The Library view for [platform]: its own, else the look's default, else the list (INV-690). */
    fun view(platform: String?): LibraryView =
        platform?.let { views[it] } ?: views[ThemeResolver.VIEW_DEFAULT] ?: LibraryView.LIST

    /** Whether [platform] has a view of its own in this look, rather than the default. */
    fun ownsView(platform: String): Boolean = platform in views

    /** The words a person gave [label], or null to show the original (INV-636). */
    fun label(label: ThemeLabel): String? = labels[label]

    /** The element value set for [element] itself, or by "Match all", as theme data writes it; null when unset. */
    fun elementValue(element: ThemeElement, property: ElementProperty): String? =
        elements["el.${element.key}.${property.key}"] ?: elements["all.${property.key}"]

    /** Whether [element] has its own value for [property], rather than "Match all" or the theme's. */
    fun ownsValue(element: ThemeElement, property: ElementProperty): Boolean = "el.${element.key}.${property.key}" in elements

    /**
     * How [element] is drawn (INV-633 to INV-635): each value is the person's own for it, else their "Match all" value,
     * else the theme's role. Its text is kept readable on what it sits on (4.5:1), and a focus ring visible (3:1), by the
     * smallest change; an adjusted property is named, with the colour the person asked for.
     */
    fun element(element: ThemeElement): ElementStyle =
        styles[element] ?: styles.computeIfAbsent(element, ::resolveElement)

    private fun resolveElement(element: ThemeElement): ElementStyle {
        fun colour(property: ElementProperty, role: ColorRole?): Long? {
            if (!element.applies(property)) return null
            val set = elementValue(element, property) ?: return role?.let(::color)
            return if (set == NO_FILL) null else ThemeColor.parse(set) ?: role?.let(::color)
        }
        fun number(property: ElementProperty): Float? {
            val range = element.range(property) ?: return null
            return elementValue(element, property)?.toFloatOrNull()?.coerceIn(range.start, range.endInclusive)
        }
        val adjusted = mutableSetOf<ElementProperty>()
        val requested = mutableMapOf<ElementProperty, String>()
        var fill = colour(ElementProperty.FILL, element.fill)
        if (element == ThemeElement.DIALOG) fill?.let { wanted ->
            val shown = surfaceFill(wanted)
            if (shown != wanted) { fill = shown; adjusted += ElementProperty.FILL; requested[ElementProperty.FILL] = ThemeColor.hex(wanted) }
        }
        var content = colour(ElementProperty.CONTENT, element.content)
        var border = colour(ElementProperty.BORDER, element.border)
        val behind = fill ?: color(element.readOn)
        content?.let { wanted ->
            val shown = ThemeColor.readable(wanted, behind, TEXT_RATIO)
            if (shown != wanted) { content = shown; adjusted += ElementProperty.CONTENT; requested[ElementProperty.CONTENT] = ThemeColor.hex(wanted) }
        }
        if (element == ThemeElement.FOCUS_RING) border = color(ColorRole.FOCUS)
        if (element == ThemeElement.FOCUS_RING) elementValue(element, ElementProperty.BORDER)?.let(ThemeColor::parse)?.let { wanted ->
            if (focusRing != wanted) { adjusted += ElementProperty.BORDER; requested[ElementProperty.BORDER] = ThemeColor.hex(wanted) }
        }
        return ElementStyle(element, fill, content, border, number(ElementProperty.ROUND), number(ElementProperty.HEIGHT),
            number(ElementProperty.WIDTH), number(ElementProperty.OPACITY),
            Collections.unmodifiableSet(adjusted), Collections.unmodifiableMap(requested))
    }

    /**
     * The colour for [role] as opaque ARGB (`0xFFRRGGBB`); theme data writes it `#RRGGBB`. The focus colour follows the
     * focus-ring element when the person set one (baseline 1052), kept at 3:1 on the background, panels and rows so focus
     * stays visible everywhere it is drawn.
     */
    fun color(role: ColorRole): Long {
        if (role == ColorRole.FOCUS) focusRing?.let { return it }
        return colors.getValue(role)
    }

    private val focusRing: Long? by lazy {
        val set = elementValue(ThemeElement.FOCUS_RING, ElementProperty.BORDER)?.let(ThemeColor::parse) ?: return@lazy null
        ThemeColor.readableOnAll(set, listOf(ColorRole.BACKGROUND, ColorRole.SURFACE, ColorRole.INSET).map(colors::getValue), FOCUS_RATIO)
    }

    /**
     * [wanted] as a surface the theme's own texts sit on (text, muted and accent at 4.5:1), changed as little as that
     * needs: for dialogs and the panels drawn without their own text colour (baseline 1052).
     */
    fun surfaceFill(wanted: Long): Long =
        ThemeColor.readableOnAll(wanted, listOf(ColorRole.TEXT, ColorRole.MUTED, ColorRole.ACCENT).map(colors::getValue), TEXT_RATIO)

    /** The colour and strength of the shade over the backdrop picture: the overlay element's, else the theme's. */
    fun overlay(): Pair<Long, Float> {
        val style = element(ThemeElement.OVERLAY)
        return (style.fill ?: color(ColorRole.BACKGROUND)) to (style.opacity ?: metric(MetricRole.BACKDROP_SHADE))
    }

    /** The value for [role], inside [MetricRole.permitted]. */
    fun metric(role: MetricRole): Float = metrics.getValue(role)

    /** The family and weight for [role]. */
    fun typography(role: TypeRole): Typography = typography.getValue(role)

    /** The bundled picture named for [role], one of [ImageRole.permitted]. */
    fun image(role: ImageRole): String = images.getValue(role)

    /** The same look with element values and labels added (the resolver's last step). */
    internal fun with(elements: Map<String, String>, labels: Map<ThemeLabel, String>) =
        Theme(colors, metrics, typography, brand, images, elements, labels, views, overlays)

    /** The same look with Library views and cover overlays added (IMP-32.05, IMP-32.09). */
    internal fun withViews(views: Map<String, LibraryView>, overlays: Map<String, String> = this.overlays) =
        Theme(colors, metrics, typography, brand, images, elements, labels, views, overlays)

    companion object {
        /** A fill written as no fill: the element shows what it sits on. */
        const val NO_FILL = "none"
        private const val TEXT_RATIO = 4.5
        private const val FOCUS_RATIO = 3.0
    }
}

/**
 * What [ThemeResolver.resolve] produced. [theme] is always complete and readable. [rejectedKeys] names every override
 * that was not applied: an unknown key, a value its role does not accept, or a colour discarded with an unreadable
 * palette. When the whole override set was refused for its size, it is exactly `package-size`. Empty means all applied.
 */
data class ThemeResolution(val theme: Theme, val rejectedKeys: Set<String>)

/**
 * Values live in the same bundled data used by the Android renderer and host tests.
 *
 * Resolves partial themes against [defaults]: every unset or rejected value inherits the default (INV-80).
 * [resolve] has no side effects and keeps nothing between calls, so one resolver may be shared.
 *
 * @constructor Takes the theme every value inherits from. Throws [IllegalArgumentException] if [defaults] fail the
 *   readability rules that [resolve] enforces.
 */
class ThemeResolver(private val defaults: Theme) {
    init { require(isReadable(defaults)) { "Bundled theme fails readability requirements" } }

    /**
     * Applies [overrides] (theme-data keys such as `color.text`, `metric.titleSp`, `font.body`, `image.backdrop` or
     * `brand.stroke`, with their text values) over the defaults. It never throws on theme data: every refusal is
     * reported in [ThemeResolution.rejectedKeys], and the returned theme is always complete and readable.
     *
     * - More than 64 overrides, a key longer than 64 characters or a value longer than 128 refuses the whole set before
     *   any value is parsed: the result is the defaults, and `package-size` is the only rejected key.
     * - An unknown key, or a value its role does not accept, is rejected alone; that role keeps its default.
     * - If the colours together are unreadable (under 4.5:1 for text, muted and accent on background, surface and
     *   inset, or for either terminal text on the terminal; under 3:1 for focus on any of those four; or any of the
     *   slot-machine cabinet's pairs, see [cabinetReadable]), every
     *   `color.*` override is rejected, even one valid alone, and the default palette is kept whole. Other accepted
     *   values still apply.
     *
     * Neither [overrides] nor the defaults change, and later changes to [overrides] do not reach the result.
     */
    fun resolve(overrides: Map<String, String>): ThemeResolution {
        // Element and label settings (baseline 1052) have their own budget, so a full element theme never crowds out the
        // role settings, which keep theirs.
        // Library views (IMP-32.05) have their own budget too, one per platform at most.
        val viewPart = overrides.filterKeys(::isViewKey)
        // Cover overlays (IMP-32.09) have their own budget as well.
        val overlayPart = overrides.filterKeys(::isOverlayKey)
        val (elementPart, rolePart) = overrides.entries.filter { !isViewKey(it.key) && !isOverlayKey(it.key) }
            .partition { isElementKey(it.key) }
            .let { (e, r) -> e.associate { it.key to it.value } to r.associate { it.key to it.value } }
        if (exceedsPackageBounds(rolePart) || exceedsElementBounds(elementPart) || exceedsViewBounds(viewPart) ||
            exceedsViewBounds(overlayPart)) {
            return ThemeResolution(defaults, setOf("package-size"))
        }
        val roles = resolveRoles(rolePart)
        val elementValues = HashMap<String, String>()
        val labels = HashMap<ThemeLabel, String>()
        val rejected = roles.rejectedKeys.toMutableSet()
        for ((key, value) in elementPart) {
            if (key.startsWith("label.")) {
                val label = ThemeLabel.entries.find { "label.${it.key}" == key }
                if (label != null && ThemeLabel.valid(value)) labels[label] = value else rejected += key
            } else if (validElementValue(key, value)) elementValues[key] = value else rejected += key
        }
        val views = HashMap<String, LibraryView>()
        for ((key, value) in viewPart) {
            val view = LibraryView.entries.firstOrNull { it.key == value }
            if (view != null) views[key.removePrefix(VIEW_PREFIX)] = view else rejected += key
        }
        val overlays = HashMap<String, String>()
        for ((key, value) in overlayPart) {
            if (PICTURE_HASH.matches(value)) overlays[key.removePrefix(OVERLAY_PREFIX)] = value else rejected += key
        }
        return ThemeResolution(roles.theme.with(elementValues, labels).withViews(views, overlays), rejected)
    }

    private fun exceedsViewBounds(part: Map<String, String>): Boolean =
        part.size > MAX_VIEW_PROPERTIES || part.any { it.key.length > 64 || it.value.length > 128 }

    private fun isElementKey(key: String) = key.startsWith("el.") || key.startsWith("all.") || key.startsWith("label.")

    /** `el.<element>.<property>` for a property the element has, or `all.<property>`, with a value its kind accepts. */
    private fun validElementValue(key: String, value: String): Boolean {
        val parts = key.split('.')
        val (element, property) = when {
            parts.size == 3 && parts[0] == "el" ->
                (ThemeElement.entries.find { it.key == parts[1] } ?: return false) to
                    (ElementProperty.entries.find { it.key == parts[2] } ?: return false)
            parts.size == 2 && parts[0] == "all" -> null to (ElementProperty.entries.find { it.key == parts[1] } ?: return false)
            else -> return false
        }
        if (element != null && !element.applies(property)) return false
        return when (property) {
            ElementProperty.FILL -> value == Theme.NO_FILL || ThemeColor.parse(value) != null
            ElementProperty.CONTENT, ElementProperty.BORDER -> ThemeColor.parse(value) != null
            else -> {
                val number = value.toFloatOrNull()?.takeIf { it.isFinite() } ?: return false
                // "Match all" sizes are kept inside each element's own range when drawn; an element's own must fit its range.
                val range = element?.range(property) ?: ThemeElement.entries.mapNotNull { it.range(property) }
                    .let { ranges -> if (ranges.isEmpty()) return false else ranges.minOf { it.start }..ranges.maxOf { it.endInclusive } }
                number in range
            }
        }
    }

    private fun exceedsElementBounds(part: Map<String, String>): Boolean =
        part.size > MAX_ELEMENT_PROPERTIES || part.any { it.key.length > 64 || it.value.length > 128 }

    private fun resolveRoles(overrides: Map<String, String>): ThemeResolution {
        val colors = ColorRole.entries.associateWith { defaults.color(it) }.toMutableMap()
        val metrics = MetricRole.entries.associateWith { defaults.metric(it) }.toMutableMap()
        val typography = TypeRole.entries.associateWith { defaults.typography(it) }.toMutableMap()
        val brand = defaults.brand.values().toMutableMap()
        val images = ImageRole.entries.associateWith { defaults.image(it) }.toMutableMap()
        val rejected = mutableSetOf<String>()
        for ((key, value) in overrides) {
            val role = ColorRole.entries.find { "color.${it.key}" == key }
            val metric = MetricRole.entries.find { "metric.${it.key}" == key }
            val type = TypeRole.entries.find { "font.${it.key}" == key }
            val image = ImageRole.entries.find { "image.${it.key}" == key }
            when {
                image != null -> value.takeIf { it in image.permitted }?.let { images[image] = it } ?: rejected.add(key)
                role != null -> parseColor(value)?.let { colors[role] = it } ?: rejected.add(key)
                metric != null -> value.toFloatOrNull()?.takeIf { it.isFinite() && it in metric.permitted }
                    ?.let { metrics[metric] = it } ?: rejected.add(key)
                type != null -> parseTypography(value)?.let { typography[type] = it } ?: rejected.add(key)
                key in BrandTreatment.KEYS -> BrandTreatment.validate(key, value)?.let { brand[key] = it } ?: rejected.add(key)
                else -> rejected.add(key)
            }
        }
        val treatment = BrandTreatment.build(brand)
        val candidate = Theme(colors, metrics, typography, treatment, images)
        // A readable fallback is atomic: do not combine two independently valid but conflicting palettes.
        if (!isReadable(candidate)) {
            rejected.addAll(overrides.keys.filter { it.startsWith("color.") })
            return ThemeResolution(Theme(ColorRole.entries.associateWith { defaults.color(it) }, metrics, typography, treatment, images), rejected.toSet())
        }
        return ThemeResolution(candidate, rejected.toSet())
    }

    /** Counts explicitly selected accepted properties, including valid values equal to their defaults. */
    fun acceptedPropertyCount(overrides: Map<String, String>): Int {
        val (elementPart, rolePart) = overrides.keys.filter { !isViewKey(it) && !isOverlayKey(it) }.partition(::isElementKey)
        if (exceedsPackageBounds(overrides.filterKeys { it in rolePart }) ||
            exceedsElementBounds(overrides.filterKeys { it in elementPart }) ||
            exceedsViewBounds(overrides.filterKeys(::isViewKey)) ||
            exceedsViewBounds(overrides.filterKeys(::isOverlayKey))) return 0
        val refused = resolve(overrides).rejectedKeys
        return overrides.keys.count { it !in refused }
    }

    private fun exceedsPackageBounds(overrides: Map<String, String>): Boolean =
        overrides.size > MAX_PROPERTIES || overrides.any { it.key.length > 64 || it.value.length > 128 }

    companion object {
        private const val MAX_PROPERTIES = 64
        private const val MAX_ELEMENT_PROPERTIES = 256
        private const val MAX_VIEW_PROPERTIES = 200
        private const val MAX_BYTES = 8192
        private const val VIEW_PREFIX = "view."
        private val PLATFORM = Regex("[a-z0-9][a-z0-9-]{0,47}")

        /** The view key every platform without its own view takes (IMP-32.05). */
        const val VIEW_DEFAULT = "default"

        private const val OVERLAY_PREFIX = "overlay."
        private val PICTURE_HASH = Regex("[0-9a-f]{64}")

        /** Every value one look may carry: the role, element, view and overlay values (baselines 1052, 1075, 1077). */
        const val MAX_LOOK_VALUES = MAX_PROPERTIES + MAX_ELEMENT_PROPERTIES + MAX_VIEW_PROPERTIES * 2

        /** The look key of [platform]'s cover overlay (IMP-32.09, INV-695). */
        fun overlayKey(platform: String): String = OVERLAY_PREFIX + platform

        /** Whether [key] is a well-formed overlay key: `overlay.` and a platform ID in lowercase letters, digits and hyphens. */
        fun isOverlayKey(key: String): Boolean = key.startsWith(OVERLAY_PREFIX) && PLATFORM.matches(key.removePrefix(OVERLAY_PREFIX))

        /** The overlay keys for each of [platforms], for scoped exchange (IMP-32.09). */
        fun overlayKeys(platforms: Collection<String>): Set<String> = platforms.map { OVERLAY_PREFIX + it }.filter(::isOverlayKey).toSet()

        /** The look key of [platform]'s Library view, or of the default view when [platform] is null (INV-690). */
        fun viewKey(platform: String?): String = VIEW_PREFIX + (platform ?: VIEW_DEFAULT)

        /** Whether [key] is a well-formed view key: `view.default` or `view.` and a platform ID in lowercase letters, digits and hyphens. */
        fun isViewKey(key: String): Boolean = key.startsWith(VIEW_PREFIX) && PLATFORM.matches(key.removePrefix(VIEW_PREFIX))

        /** The view keys for the default and each of [platforms], for scoped exchange (IMP-32.05). */
        fun viewKeys(platforms: Collection<String>): Set<String> =
            (listOf(VIEW_DEFAULT) + platforms).map { VIEW_PREFIX + it }.filter(::isViewKey).toSet()

        /** Explicit role identities for scoped exchange; never infer future roles from a prefix. */
        fun propertyKeys(): Set<String> = (ColorRole.entries.map { "color.${it.key}" } +
            MetricRole.entries.map { "metric.${it.key}" } + TypeRole.entries.map { "font.${it.key}" } +
            ImageRole.entries.map { "image.${it.key}" } + BrandTreatment.KEYS + elementKeys()).toSet()

        /** Every element, "Match all" and label key (baseline 1052). */
        fun elementKeys(): Set<String> = (ThemeElement.entries.flatMap { e ->
            ElementProperty.entries.filter(e::applies).map { "el.${e.key}.${it.key}" }
        } + ElementProperty.entries.map { "all.${it.key}" } + ThemeLabel.entries.map { "label.${it.key}" }).toSet()

        /**
         * The resolver for the default theme bundled at `/themes/default.properties` on the class path. Each call reads
         * and checks the resource again.
         *
         * @throws IllegalStateException if the resource is missing.
         * @throws IllegalArgumentException if the bundled default is over 8,192 bytes, does not name exactly the keys
         *   this build declares, has a schema other than 1, holds an invalid value, fails the readability rules or has
         *   a malformed Unicode escape (from [Properties.load]), or if a read of it makes no progress.
         * @throws java.io.IOException if reading the resource fails.
         */
        fun bundled(): ThemeResolver = ThemeResolver::class.java.getResourceAsStream("/themes/default.properties")
            ?.use { ThemeResolver(readDefault(it)) } ?: error("Bundled default theme is missing")

        internal fun readDefault(input: InputStream): Theme {
            // Explicit bounded reads also work on Android 11 without Java 9 stream APIs.
            val buffer = ByteArray(MAX_BYTES + 1)
            var size = 0
            while (size < buffer.size) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                require(count > 0) { "Theme stream made no progress" }
                size += count
            }
            require(size <= MAX_BYTES) { "Theme exceeds byte limit" }
            val bytes = buffer.copyOf(size)
            val properties = Properties().apply { bytes.inputStream().reader(Charsets.UTF_8).use { load(it) } }
            val required = setOf("schema") + ColorRole.entries.map { "color.${it.key}" } + MetricRole.entries.map { "metric.${it.key}" } + TypeRole.entries.map { "font.${it.key}" } + BrandTreatment.KEYS +
                ImageRole.entries.map { "image.${it.key}" }
            require(properties.stringPropertyNames() == required) { "Default role set is incomplete or unknown" }
            require(properties.getProperty("schema") == "1") { "Unsupported theme schema" }
            val colors = ColorRole.entries.associateWith {
                requireNotNull(parseColor(properties.getProperty("color.${it.key}"))) { "Invalid default color" }
            }
            val metrics = MetricRole.entries.associateWith {
                val value = properties.getProperty("metric.${it.key}").toFloatOrNull()
                require(value != null && value.isFinite() && value in it.permitted) { "Invalid default metric" }
                value
            }
            val typography = TypeRole.entries.associateWith {
                requireNotNull(parseTypography(properties.getProperty("font.${it.key}"))) { "Invalid default typography" }
            }
            val brand = BrandTreatment.build(BrandTreatment.KEYS.associateWith {
                requireNotNull(BrandTreatment.validate(it, properties.getProperty(it))) { "Invalid default $it" }
            })
            val images = ImageRole.entries.associateWith {
                requireNotNull(properties.getProperty("image.${it.key}")?.takeIf { v -> v in it.permitted }) { "Invalid default image" }
            }
            return Theme(colors, metrics, typography, brand, images).also { require(isReadable(it)) { "Unreadable default theme" } }
        }

        private fun parseTypography(value: String): Typography? {
            val parts = value.split(':')
            if (parts.size != 2) return null
            val family = when (parts[0]) {
                "sans" -> Typeface.SANS; "serif" -> Typeface.SERIF; "selawik" -> Typeface.SELAWIK; "monoton" -> Typeface.MONOTON
                "mono" -> Typeface.MONO; "vt323" -> Typeface.VT323; else -> return null
            }
            val weight = parts[1].toIntOrNull()?.takeIf { it in 400..900 && it % 100 == 0 } ?: return null
            return Typography(family, weight)
        }

        private fun parseColor(value: String): Long? = if (value.matches(Regex("#[0-9a-fA-F]{6}"))) {
            0xff000000L or value.substring(1).toLong(16)
        } else null

        private fun luminance(color: Long): Double {
            fun channel(shift: Int): Double {
                val c = ((color shr shift) and 255) / 255.0
                return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
            }
            return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
        }

        private fun contrast(a: Long, b: Long): Double {
            val x = luminance(a); val y = luminance(b)
            return (maxOf(x, y) + .05) / (minOf(x, y) + .05)
        }

        private fun isReadable(theme: Theme): Boolean = listOf(ColorRole.BACKGROUND, ColorRole.SURFACE, ColorRole.INSET).all { surface ->
            listOf(ColorRole.TEXT, ColorRole.MUTED, ColorRole.ACCENT).all { foreground ->
                contrast(theme.color(foreground), theme.color(surface)) >= 4.5
            } && contrast(theme.color(ColorRole.FOCUS), theme.color(surface)) >= 3.0
        } && listOf(ColorRole.TERMINAL_TEXT, ColorRole.TERMINAL_GREEN).all {
            contrast(theme.color(it), theme.color(ColorRole.TERMINAL)) >= 4.5
        } && contrast(theme.color(ColorRole.FOCUS), theme.color(ColorRole.TERMINAL)) >= 3.0 &&
            contrast(theme.color(ColorRole.RECORD), theme.color(ColorRole.BACKGROUND)) >= 3.0 && cabinetReadable(theme)

        /** The cabinet's text and graphic pairs (baseline 677): text 4.5:1 on what it sits on, graphics and focus 3:1. */
        private fun cabinetReadable(theme: Theme): Boolean {
            fun at(foreground: ColorRole, background: ColorRole, ratio: Double) =
                contrast(theme.color(foreground), theme.color(background)) >= ratio
            return at(ColorRole.REEL_TEXT, ColorRole.REEL, 4.5) && at(ColorRole.TRIM, ColorRole.CABINET, 4.5) &&
                at(ColorRole.REEL, ColorRole.LEVER, 4.5) && at(ColorRole.CABINET, ColorRole.REEL, 4.5) &&
                at(ColorRole.CABINET, ColorRole.CHROME, 4.5) && at(ColorRole.NEON, ColorRole.NIGHT, 4.5) &&
                at(ColorRole.BULB, ColorRole.NIGHT, 4.5) && at(ColorRole.BULB, ColorRole.CABINET, 3.0) &&
                at(ColorRole.PAYLINE, ColorRole.REEL, 3.0) && at(ColorRole.FOCUS, ColorRole.CABINET, 3.0) &&
                at(ColorRole.FOCUS, ColorRole.NIGHT, 3.0)
        }
    }
}
