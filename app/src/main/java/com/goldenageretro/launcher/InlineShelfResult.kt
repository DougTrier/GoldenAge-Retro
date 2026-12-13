/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException

/** The grid, phone footer and companion read the same results. Sidebar rows retain the full catalog size. */
internal data class InlineShelfResult<T>(
    val items: List<T>? = null,
    val total: Int? = items?.size,
    val failed: Boolean = false,
    val query: String = "",
) {
    val shown: Int? get() = items?.size
    val matched: Int? get() = shown?.takeIf { query.isNotEmpty() }

    fun search(words: String, matches: (T, String) -> Boolean): InlineShelfResult<T> {
        val term = words.trim()
        if (term.isEmpty() || items == null) return this
        return copy(items = items.filter { matches(it, term) }, query = term)
    }

    companion object {
        /** Package manager failures must not close Library or replace the other shelf with a false empty state. */
        fun <T> read(load: () -> List<T>): InlineShelfResult<T> = try {
            InlineShelfResult(load())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            InlineShelfResult(failed = true)
        }
    }
}

@Composable
internal fun InlineShelfError(theme: Theme, retry: () -> Unit) {
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Copy(stringResource(R.string.inline_shelf_unavailable), theme, centred = true)
        Action(stringResource(R.string.browser_retry), theme, compact = true, action = retry)
    }
}
