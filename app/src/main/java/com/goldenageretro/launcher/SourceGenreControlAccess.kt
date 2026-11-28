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
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreControl
import com.goldenageretro.persistence.SourceGenreState
import com.goldenageretro.persistence.SourceGenreWrite

/**
 * The two accepted434 source-preference operations the control session needs, and nothing else (baseline 439): the
 * current ordinary state and one exact generation/receipt/source/provider-bound control. It is not vault, network,
 * credential or fetch authority, and it never enables anything by itself. Storage, recovery and cancellation
 * exceptions propagate from the facade unchanged.
 */
internal interface SourceGenreControlAccess {
    /** The current desired preference and ordinary authorization metadata, read now. */
    suspend fun state(): SourceGenreState

    /** Exactly [request], once; a repeat of the same request is answered from its retained receipt. */
    suspend fun control(request: SourceGenreControl): SourceGenreWrite

    companion object {
        /** The accepted facade itself, for real-store use and tests over a disposable store. */
        fun of(source: SourceGameGenres): SourceGenreControlAccess = FacadeAccess { source }

        /** The process-shared ordinary store, opened on first use (inside the session's IO work), never closed here. */
        fun open(context: Context): SourceGenreControlAccess {
            val app = context.applicationContext
            return FacadeAccess { ProviderStore.open(app, STORE).sourceGenres() }
        }

        private const val STORE = "goldenage-retro.db"
    }
}

/** Delegates directly to the accepted [SourceGameGenres]; no caching, retry, rebasing or second writer. */
private class FacadeAccess(facade: () -> SourceGameGenres) : SourceGenreControlAccess {
    private val source by lazy(facade)
    override suspend fun state(): SourceGenreState = source.state()
    override suspend fun control(request: SourceGenreControl): SourceGenreWrite = source.control(request)
}
