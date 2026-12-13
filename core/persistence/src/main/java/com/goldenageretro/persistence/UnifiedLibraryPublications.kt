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

/** One-shot output publication on the process-shared store; never closes or replaces its durable authority. */
internal class UnifiedLibraryPublications private constructor(
    private val progress: UnifiedLibraryPublicationProgress,
) {
    /** A partial candidate requires an explicit exact restart; a source publication grants no launch proof. */
    suspend fun publish(restart: UnifiedLibraryRestart? = null): UnifiedLibraryPublication = progress.publish(restart)

    suspend fun currentForInventory(): Boolean = progress.currentForInventory()

    companion object {
        suspend fun open(
            context: Context,
            localeTag: String = Locale.getDefault().toLanguageTag(),
            leftOut: UnifiedLibraryLeftOut = UnifiedLibraryLeftOut.NONE,
        ): UnifiedLibraryPublications {
            // Validate collation before opening a store, just as the coherent source facade does.
            LibraryBrowseTitles(localeTag)
            val store = DurableStore.open(context.applicationContext, "goldenage-retro.db")
            return UnifiedLibraryPublications(UnifiedLibraryPublicationProgress.leavingOut(store, localeTag, leftOut))
        }
    }
}
