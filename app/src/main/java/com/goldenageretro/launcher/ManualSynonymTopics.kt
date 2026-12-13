/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources

/**
 * The bundled Manual's English task phrases (baseline 177): the reviewed phrases someone may type for each of the
 * original fifteen English topics and appended current launcher help, over the literal catalog `ManualSearchTopics` builds. The Manual ships in English
 * only, so this one table serves every device language that falls back to it; translated tables are later work. The
 * process or device locale is not consulted. A refused literal catalog is reported as such, never hidden behind an
 * empty search. The phrases only point at existing topics: they promise no action or feature.
 */
internal object ManualSynonymTopics {
    /** The reviewed English phrases by stable topic id, in reading order; private, so nothing outside can change it. */
    private val ENGLISH: Map<String, List<String>> = linkedMapOf(
        "manual.home" to listOf("help", "manual", "guide", "getting started"),
        "manual.leaving" to listOf("quit game", "exit game", "return to launcher", "emulator menu"),
        "manual.arrange" to listOf("second screen", "dual screen", "top screen", "bottom screen", "screen numbers"),
        "manual.keep" to listOf("layout preview", "undo layout", "preview timeout", "keep layout"),
        "manual.remembering" to listOf("saving layout", "pending layout", "is it saved"),
        "manual.not_remembered" to listOf("layout not saved", "failed save", "try again layout"),
        "manual.unconfirmed" to listOf("unknown save", "check saved layout", "unconfirmed layout"),
        "manual.unavailable" to listOf("missing screen", "storage unavailable", "lost second screen",
            "screen disconnected"),
        "manual.folders" to listOf("import games", "add games", "where are my games", "sd card", "game directory"),
        "manual.scanning" to listOf("scanning stuck", "scan progress", "incomplete scan", "find games",
            "start fresh scan"),
        "manual.controller" to listOf("gamepad", "d pad", "remap buttons", "nintendo buttons", "xbox buttons",
            "which button"),
        "manual.voice" to listOf("talk", "speak", "microphone", "hold y", "speech privacy"),
        "manual.scraper" to listOf("login", "account", "sign in", "sign out", "protected login", "scrape limit"),
        "manual.appearance" to listOf("theme", "colours", "skin", "bigger text", "wallpaper"),
        "manual.artwork" to listOf("missing covers", "box art", "cover images", "download art", "art sources"),
    ) + ManualAdditionalTopics.ALL.associate { topic -> topic.id to topic.phrases }

    /** The phrase search over [resources]' current Manual text, or which part was refused and why. */
    fun catalog(resources: Resources): ManualSynonymCatalog = fromLiteral(ManualSearchTopics.catalog(resources))

    /** Share the caller's checked, localized index when it also needs the original topics. */
    fun fromLiteral(topics: ManualCatalog): ManualSynonymCatalog = when (topics) {
        is ManualCatalog.Ready -> ManualSynonymSearch.build(topics.index, ENGLISH)
        is ManualCatalog.Invalid -> ManualSynonymCatalog.TopicsInvalid(topics.reason)
    }
}
