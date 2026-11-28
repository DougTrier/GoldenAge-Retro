/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.util.Locale

/** Coherent projection input only; source membership never proves provider availability or launch. */
internal class UnifiedLibrarySources private constructor(
    private val store: DurableStore,
    private val titles: LibraryBrowseTitles,
) {
    /** One pinned shared-store transaction covers local and retained provider evidence, including continuation. */
    suspend fun page(after: UnifiedLibrarySourceCursor? = null): UnifiedLibrarySourceRead =
        store.assetTransaction { meta ->
            UnifiedLibrarySourceQueries.page(this, meta, titles, after)
        }

    companion object {
        /** Uses the process-shared library store; this facade never closes it or owns a second library. */
        suspend fun open(
            context: Context,
            localeTag: String = Locale.getDefault().toLanguageTag(),
        ): UnifiedLibrarySources {
            val titles = LibraryBrowseTitles(localeTag)
            val store = DurableStore.open(context.applicationContext, "goldenage-retro.db")
            return UnifiedLibrarySources(store, titles)
        }

        internal fun forTesting(store: DurableStore, localeTag: String): UnifiedLibrarySources =
            UnifiedLibrarySources(store, LibraryBrowseTitles(localeTag))
    }
}
