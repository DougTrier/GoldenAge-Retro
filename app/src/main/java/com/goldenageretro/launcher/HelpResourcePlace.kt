/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualRestored
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** One independent slot on the existing navigation lane; the original Manual workspace is never opened here. */
internal object HelpResourcePlaces {
    private val WORKSPACE = UUID.nameUUIDFromBytes("goldenage.help-resources.workspace".toByteArray(Charsets.UTF_8))
    @Volatile private var keeper: ManualPlaceKeeper? = null

    fun shared(context: Context): ManualPlaceKeeper = keeper ?: synchronized(this) {
        keeper ?: ManualPlaceKeeper({ ManualPlaces.open(context.applicationContext, WORKSPACE) },
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)).also { keeper = it }
    }
}

/** Passive IDs and anchors only. Neither restoration nor a kept place ever contains an external launch command. */
internal class HelpResourcePlace(
    private val keeper: ManualPlaceKeeper,
    val catalog: HelpResourcesCatalog,
    private val saved: MutableState<ManualPlace>,
    private val known: MutableState<Boolean>,
) {
    var place by saved
        private set
    var restored by mutableStateOf(false)
        private set
    var backs by mutableIntStateOf(0)
        private set
    private var actions = 0

    val device: HelpResourceDevice? get() = catalog.devices.firstOrNull { it.navigationId == place.reading?.topic }
    val category: String? get() = if (device != null) "your-device" else
        place.reading?.topic?.removePrefix("help.category.")
        ?.takeIf { id -> catalog.categories.any { it.id == id } }
    val resource: HelpResource? get() = catalog.resource(place.open)
    val inList: Boolean get() = category != null || place.query.isNotBlank()

    fun userActed() { actions++; keeper.userActed() }

    private fun change(next: ManualPlace, continuous: Boolean = false) {
        if (next == place) return
        userActed()
        place = next
        known.value = true
        keeper.keep(next, catalog.facts, continuous)
    }

    fun choose(category: String) {
        if (catalog.categories.none { it.id == category }) return
        change(ManualPlace(reading = ManualAnchor("help.category.$category", 0)))
    }

    /** Returns to the top-level Help & Resources category overview. */
    fun resetHome() = change(ManualPlace())

    fun chooseDevice(device: HelpResourceDevice) {
        if (catalog.devices.none { it === device }) return
        change(ManualPlace(reading = ManualAnchor(device.navigationId, 0)))
    }

    fun type(query: String) = change(ManualPlaceRules.typed(place, query), continuous = true)
    fun clear() = change(ManualPlaceRules.cleared(place))

    fun open(resource: HelpResource) {
        if (catalog.resource(resource.navigationId) !== resource) return
        change(ManualPlaceRules.opened(place, resource.navigationId))
    }

    /** Detail → its list, then category/search → category index. The caller owns leaving Resources itself. */
    fun back(): Boolean = when {
        place.open != null -> { change(place.copy(open = null, article = null)); backs++; true }
        device != null -> { choose("your-device"); true }
        inList -> { change(ManualPlace()); true }
        else -> false
    }

    fun moved(anchor: ManualAnchor, article: Boolean) {
        if (!restored) return
        val next = if (article && anchor.topic == place.open) place.copy(article = anchor)
            else if (!article) place.copy(results = anchor) else place
        if (next == place) return
        place = next
        known.value = true
        keeper.keep(next, catalog.facts, continuous = true)
    }

    suspend fun restore() {
        if (known.value) {
            keeper.keep(place, catalog.facts, continuous = false)
        } else if (actions == 0) {
            val before = actions
            val found = keeper.restore(catalog.facts)
            if (actions == before) when (found) {
                is ManualRestored.Place -> { place = found.place; known.value = true }
                is ManualRestored.Contents -> { place = ManualPlace(query = found.query); known.value = true }
                ManualRestored.FirstUse -> known.value = true
                ManualRestored.Superseded, ManualRestored.Unavailable -> Unit
            }
        }
        restored = true
    }
}
