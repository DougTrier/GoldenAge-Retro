/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.theme

/**
 * What one element of the interface lets a person change (baseline 1052, THEMING.md element inventory). Each is written in
 * theme data as `el.<element>.<property>`, or for every element at once as `all.<property>` ("Match all").
 */
enum class ElementProperty(val key: String) {
    /** The colour it is filled with; an element with no fill shows what it sits on. */
    FILL("fill"),
    /** The colour of its text and icons. */
    CONTENT("content"),
    /** The colour of its outline. */
    BORDER("border"),
    /** How round its corners are: 0 square to 50 a pill, as a percent of its shorter side. */
    ROUND("round"),
    /** Its height in dp, inside the element's own range. */
    HEIGHT("height"),
    /** Its width in dp, inside the element's own range. */
    WIDTH("width"),
    /** How opaque it is, 0 to 1, inside the element's own range. */
    OPACITY("opacity"),
}

/**
 * The interface elements a person can style one by one (baseline 1052). [fill], [content] and [border] are the theme
 * roles an element uses until the person sets its own value; null means it has none by default. [height], [width] and
 * [opacity] are the ranges a person may choose in (null: that property does not apply), chosen so a control stays big
 * enough to use with a controller and fits the screen. [readOn] is what an element without a fill is read against.
 */
enum class ThemeElement(
    val key: String,
    val fill: ColorRole?,
    val content: ColorRole?,
    val border: ColorRole?,
    val height: ClosedFloatingPointRange<Float>? = null,
    val width: ClosedFloatingPointRange<Float>? = null,
    val opacity: ClosedFloatingPointRange<Float>? = null,
    val readOn: ColorRole = ColorRole.SURFACE,
    /** False for an element with no corners to round (the overlay). */
    val shaped: Boolean = true,
) {
    BUTTON("button", null, ColorRole.TEXT, ColorRole.ACCENT, height = 48f..96f),
    PRIMARY_BUTTON("primaryButton", ColorRole.ACCENT, ColorRole.BACKGROUND, ColorRole.ACCENT, height = 48f..96f),
    // The Library card's two buttons: a faint fill and a muted outline unless the person sets their own (38 x 64 dp).
    PLAY_BUTTON("playButton", null, ColorRole.TEXT, ColorRole.MUTED, height = 38f..72f, width = 64f..160f),
    FAVORITE_BUTTON("favoriteButton", null, ColorRole.TEXT, ColorRole.MUTED, height = 38f..72f, width = 64f..160f),
    // The card's size follows the Library's layout (Cover style), so only its look is themed here.
    GAME_CARD("gameCard", ColorRole.SURFACE, ColorRole.TEXT, ColorRole.SURFACE),
    PLATFORM_ROW("platformRow", null, ColorRole.TEXT, null, height = 36f..72f),
    TAB("tab", null, ColorRole.TEXT, null, height = 36f..72f),
    PANEL("panel", ColorRole.SURFACE, ColorRole.TEXT, null, opacity = 0.6f..1f),
    // A dialog's text keeps the theme's text colours, so its fill is the one kept readable under them.
    DIALOG("dialog", ColorRole.SURFACE, null, null, opacity = 0.8f..1f),
    SEARCH_FIELD("searchField", ColorRole.INSET, ColorRole.TEXT, ColorRole.ACCENT, height = 48f..80f),
    FOCUS_RING("focusRing", null, null, ColorRole.FOCUS, readOn = ColorRole.BACKGROUND),
    OVERLAY("overlay", ColorRole.BACKGROUND, null, null, opacity = 0.5f..0.95f, readOn = ColorRole.BACKGROUND, shaped = false);

    fun applies(property: ElementProperty): Boolean = when (property) {
        ElementProperty.FILL -> fill != null || this == BUTTON || this == PLAY_BUTTON || this == FAVORITE_BUTTON || this == PLATFORM_ROW || this == TAB
        ElementProperty.CONTENT -> content != null
        ElementProperty.BORDER -> border != null || fill != null && this != OVERLAY
        ElementProperty.ROUND -> shaped
        ElementProperty.HEIGHT -> height != null
        ElementProperty.WIDTH -> width != null
        ElementProperty.OPACITY -> opacity != null
    }

    /** The range [property] is chosen in, for the number properties. */
    fun range(property: ElementProperty): ClosedFloatingPointRange<Float>? = when (property) {
        ElementProperty.ROUND -> if (shaped) 0f..50f else null
        ElementProperty.HEIGHT -> height
        ElementProperty.WIDTH -> width
        ElementProperty.OPACITY -> opacity
        else -> null
    }
}

/**
 * The words on an element that a person may change (baseline 1052). Only what is shown changes: screen readers, voice
 * commands and search keep the original name, so a renamed label never breaks finding or reaching it.
 */
enum class ThemeLabel(val key: String) {
    PLAY("play"), FAVORITE("favorite"),
    TAB_BBS("tabBbs"), TAB_LIBRARY("tabLibrary"), TAB_APPS("tabApps"), TAB_MANUAL("tabManual"), TAB_SETTINGS("tabSettings"),
    ALL_PLATFORMS("allPlatforms"), FAVORITES("favorites"), SEARCH("search");

    companion object {
        const val MAX_LENGTH = 32

        /** A label is kept as typed when it is 1 to [MAX_LENGTH] characters with no control or format characters. */
        fun valid(text: String): Boolean = text.isNotBlank() && text.length <= MAX_LENGTH &&
            text.none { Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() }
    }
}

/**
 * One element as it will be drawn: each value is the person's own for that element, else their "Match all" value, else
 * the theme's role. [adjusted] names the properties changed so the element stays readable, with the value the person
 * asked for in [requested]; the editor shows both (THEMING.md accessibility rules).
 */
data class ElementStyle(
    val element: ThemeElement,
    val fill: Long?,
    val content: Long?,
    val border: Long?,
    /** Percent of the shorter side, 0 to 50; null keeps the theme's corner size. */
    val round: Float?,
    val height: Float?,
    val width: Float?,
    val opacity: Float?,
    val adjusted: Set<ElementProperty> = emptySet(),
    val requested: Map<ElementProperty, String> = emptyMap(),
)
