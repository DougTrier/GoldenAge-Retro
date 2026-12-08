/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.saveable.listSaver
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibraryCollectionSelector
import java.util.UUID

/** One temporary Library view; nullable membership stays distinct from an absent filter (254). */
internal data class PlatformLibraryView(val scope: LibraryBrowseScope, val filter: LibraryPlatformFilter?, val collection: LibraryCollectionSelector? = null) {
    companion object {
        /** Small scoped view scalars only; no rows, proof, paths, queries or heard text reach saved state. */
        val Saver = listSaver<PlatformLibraryView?, Any>(
            save = { view ->
                if (view == null) emptyList()
                else if (view.collection == null) listOf(view.scope.name,
                    if (view.filter == null) "all" else if (view.filter.platformId == null) "unknown" else "platform",
                    view.filter?.platformId.orEmpty())
                else listOf("collection2", view.scope.name,
                    if (view.filter == null) "all" else if (view.filter.platformId == null) "unknown" else "platform",
                    view.filter?.platformId.orEmpty(),
                    view.collection.collectionId.toString().lowercase())
            },
            restore = { saved ->
                val first = saved.getOrNull(0) as? String
                val isCollection = first == "collection2"
                val scopeName = if (isCollection) saved.getOrNull(1) as? String else first
                val kind = if (isCollection) saved.getOrNull(2) as? String else saved.getOrNull(1) as? String
                val id = if (isCollection) saved.getOrNull(3) as? String else saved.getOrNull(2) as? String
                val uuidString = if (isCollection) saved.getOrNull(4) as? String else null

                val expectedSize = if (isCollection) 5 else 3
                if (saved.size != expectedSize || scopeName == null || kind == null || id == null) null
                else if (isCollection && uuidString == null) null
                else {
                    val scope = LibraryBrowseScope.entries.firstOrNull { it.name == scopeName }
                    val valid = id.length <= 256 && id.none { it.isISOControl() } &&
                        id.toByteArray(Charsets.UTF_8).size <= 256
                    val collection = if (isCollection) {
                        val validUuid = uuidString != null && uuidString.length == 36 &&
                            uuidString.all { it.isLowerCase() || it.isDigit() || it == '-' }
                        if (validUuid) {
                            try {
                                val parsed = UUID.fromString(uuidString)
                                if (parsed.toString().lowercase() == uuidString) {
                                    LibraryCollectionSelector(parsed)
                                } else null
                            } catch (e: Exception) { null }
                        } else null
                    } else null

                    if (scope == null || !valid || (isCollection && collection == null)) null else when (kind) {
                        "all" -> if (id.isEmpty()) PlatformLibraryView(scope, null, collection) else null
                        "unknown" -> if (id.isEmpty()) PlatformLibraryView(scope, LibraryPlatformFilter(null), collection) else null
                        "platform" -> id.takeIf { it.isNotEmpty() }?.let { PlatformLibraryView(scope, LibraryPlatformFilter(it), collection) }
                        else -> null
                    }
                }
            },
        )
    }
}

/** Closed, memory-only request after current backend/query checks. Taken once; never a game launch request. */
internal class PlatformLibraryRequest(val view: PlatformLibraryView)
