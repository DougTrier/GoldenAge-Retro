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
 * The bundled Manual's original fifteen topics plus append-only current launcher help, as the search sees them (baseline 169; the six setup topics, baseline 175):
 * each stable id, which never changes with its label, bound to the app's own title and text resources, in the Manual's
 * reading order. The text is read unchanged from the app's resources; nothing here opens, changes or dispatches
 * anything.
 */
internal object ManualSearchTopics {
    /** Stable id, title resource and text resource, in reading order; private, so nothing outside can change it. */
    private val SOURCES: List<Triple<String, Int, Int>> = listOf(
        Triple("manual.home", R.string.manual_title, R.string.manual_message),
        Triple("manual.leaving", R.string.manual_leaving_title, R.string.manual_leaving),
        Triple("manual.arrange", R.string.manual_arrange_title, R.string.manual_arrange),
        Triple("manual.keep", R.string.manual_keep_title, R.string.manual_keep),
        Triple("manual.remembering", R.string.manual_remembering_title, R.string.manual_remembering),
        Triple("manual.not_remembered", R.string.manual_not_remembered_title, R.string.manual_not_remembered),
        Triple("manual.unconfirmed", R.string.manual_unconfirmed_title, R.string.manual_unconfirmed),
        Triple("manual.unavailable", R.string.manual_unavailable_title, R.string.manual_unavailable),
        Triple("manual.folders", R.string.manual_folders_title, R.string.manual_folders),
        Triple("manual.scanning", R.string.manual_scanning_title, R.string.manual_scanning),
        Triple("manual.controller", R.string.manual_controller_title, R.string.manual_controller),
        Triple("manual.voice", R.string.manual_voice_title, R.string.manual_voice),
        Triple("manual.scraper", R.string.manual_scraper_title, R.string.manual_scraper),
        Triple("manual.appearance", R.string.manual_appearance_title, R.string.manual_appearance),
        Triple("manual.artwork", R.string.manual_artwork_title, R.string.manual_artwork),
    ) + ManualAdditionalTopics.ALL.map { topic -> Triple(topic.id, topic.title, topic.body) }

    /** The index over [resources]' current text, or the reason the catalog was refused. */
    fun catalog(resources: Resources): ManualCatalog = snapshot(resources).catalog()

    fun snapshot(resources: Resources): ManualSearch.Snapshot = ManualSearch.Snapshot(
        SOURCES.map { (id, title, body) -> ManualTopic(id, resources.getString(title), resources.getString(body)) })
}
