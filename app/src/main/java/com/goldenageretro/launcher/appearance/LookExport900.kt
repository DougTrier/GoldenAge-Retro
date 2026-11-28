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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Opening captures one immutable revision reference; preflight copies its bounded accepted maps before review. */
internal data class LookExportInput900(val name: String, val author: String, val notes: String, val look: Look,
    val selection: LookScope955? = null)

internal class LookExportPreview900(val input: LookExportInput900, val author: String, val credits: String,
    val properties: List<Pair<String, String>>, val backgrounds: List<Pair<ScreenScope, Boolean>>,
    val pictures: Int, val problem: Int?) {
    val name: String get() = input.name.take(NAME_LIMIT)
    val canPublish: Boolean get() = problem == null
    companion object { private const val NAME_LIMIT = 48 }
}

/** No write or decoder; the existing property/credit/art owners decide admission, once per requested dependency. */
internal suspend fun prepareLookExport900(context: Context, input: LookExportInput900): LookExportPreview900 {
    currentCoroutineContext().ensureActive()
    val chosen = input.selection?.let { LookParts955.select(input.look, it) } ?: input.look
    val valid = ThemeResolver.bundled().resolve(chosen.overrides).rejectedKeys.isEmpty()
    val frozen = if (valid) chosen.copy(overrides = chosen.overrides.toMap(),
        backdrops = chosen.backdrops.toMap(), elementCredits = chosen.elementCredits.toMap()) else Look.EMPTY
    val attribution = LookCredits897.forExport(chosen.sourceCredits, input.author, input.notes)
    val portable = attribution?.let { LookReferences902.portable(input.name, it) } != false
    val originals = LinkedHashMap<String, Boolean>()
    for (hash in frozen.pictureHashes()) {
        currentCoroutineContext().ensureActive()
        originals[hash] = AppearancePictures.original(context, hash) != null
    }
    currentCoroutineContext().ensureActive()
    val iconNeeded = input.selection == null || IconDependency984.KEY in input.selection.ids
    val iconUnreadable = iconNeeded && input.look.iconDependency == null && Appearance.iconProblem984(context)
    val problem = when {
        iconUnreadable -> R.string.look984_icon_unreadable
        !valid -> R.string.look900_invalid_properties
        attribution == null -> R.string.look900_credits_full
        !portable -> R.string.look902_private_references
        originals.values.any { !it } -> R.string.look900_missing_art
        else -> null
    }
    return LookExportPreview900(input.copy(look = frozen), attribution?.author.orEmpty(),
        attribution?.credits ?: input.look.sourceCredits?.credits.orEmpty(), frozen.overrides.toSortedMap().toList(),
        ScreenScope.entries.filter { it in frozen.backdrops }.map { it to (originals[frozen.backdrops[it]] == true) },
        originals.values.count { it }, problem)
}

/** Main-thread occurrence owner. Async jobs, old windows and repeated confirms never borrow another opening. */
internal class LookExportOwner900 {
    var preparing by mutableStateOf(false)
        private set
    var preview by mutableStateOf<LookExportPreview900?>(null)
        private set
    var publishing by mutableStateOf(false)
        private set
    private var live = true
    private var occurrence: Any? = null

    fun open(): Any? {
        if (!live || occurrence != null) return null
        return Any().also { occurrence = it; preparing = true }
    }

    fun prepared(token: Any, ready: LookExportPreview900) {
        if (live && occurrence === token && preparing) { preparing = false; preview = ready }
    }

    fun begin(ready: LookExportPreview900): Any? {
        if (!accepts(ready) || publishing || !ready.canPublish) return null
        return Any().also { occurrence = it; publishing = true }
    }

    fun cancel(ready: LookExportPreview900) {
        if (accepts(ready) && !publishing) { preview = null; occurrence = null }
    }

    fun completed(token: Any, ready: LookExportPreview900): Boolean {
        if (!accepts(ready) || !publishing || occurrence !== token) return false
        publishing = false; preview = null; occurrence = null
        return true
    }

    fun close() { live = false; occurrence = null; preparing = false; preview = null; publishing = false }

    private fun accepts(ready: LookExportPreview900): Boolean = live && preview === ready
}
