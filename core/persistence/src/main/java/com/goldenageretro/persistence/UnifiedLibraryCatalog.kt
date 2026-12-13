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
import java.util.UUID

/**
 * App-facing bounded session over the one complete unified head. Opening is read-only: it neither discovers
 * providers nor rebuilds the Library. A changed selection starts a new session; private continuation tokens
 * remain owned by the strict reader. This facade supplies no external-provider access or launch proof.
 */
class UnifiedLibraryCatalog private constructor(private val reader: UnifiedLibraryBrowseReader) {
    suspend fun first(scope: UnifiedLibraryScope = UnifiedLibraryScope.LIBRARY_VISIBLE,
        selection: UnifiedLibrarySelection = UnifiedLibrarySelection.All, letter: String? = null,
        collection: LibraryCollectionSelector? = null): UnifiedLibraryView = UnifiedLibraryPresentation.view(
            reader.begin(UnifiedLibraryPresentation.scope(scope), UnifiedLibraryPresentation.selector(selection),
                letter, collection))

    suspend fun next(token: UUID): UnifiedLibraryView = UnifiedLibraryPresentation.view(reader.next(token))

    /** Retire this session without closing the process-owned store or changing durable state. */
    fun close() = reader.close()

    companion object {
        suspend fun open(context: Context,
            localeTag: String = Locale.getDefault().toLanguageTag()): UnifiedLibraryCatalog =
            forStore(DurableStore.open(context.applicationContext, "goldenage-retro.db"), localeTag)

        /** Only the player-facing grid ranks All platforms. Search and publication keep their title order. */
        internal suspend fun forLibrary(context: Context): UnifiedLibraryCatalog =
            UnifiedLibraryCatalog(UnifiedLibraryBrowseReader.forStore(
                DurableStore.open(context.applicationContext, "goldenage-retro.db"),
                Locale.getDefault().toLanguageTag(), rankAllPlatforms = true))

        internal suspend fun forSearch(context: Context, stamp: EffectiveGenreStamp): UnifiedLibraryCatalog =
            forStore(DurableStore.open(context.applicationContext, "goldenage-retro.db"),
                Locale.getDefault().toLanguageTag(), stamp)

        internal suspend fun forStore(store: DurableStore, localeTag: String,
            genreStamp: EffectiveGenreStamp? = null): UnifiedLibraryCatalog =
            UnifiedLibraryCatalog(UnifiedLibraryBrowseReader.forStore(store, localeTag, genreStamp))

        internal suspend fun forTesting(store: DurableStore, localeTag: String,
            beforeRead: suspend () -> Unit): UnifiedLibraryCatalog =
            UnifiedLibraryCatalog(UnifiedLibraryBrowseReader.forTesting(store, localeTag, beforeRead))
    }
}
