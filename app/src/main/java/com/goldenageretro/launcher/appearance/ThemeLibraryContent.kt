/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryPages
import com.goldenageretro.persistence.providers.GameProviderKind

/** Eligibility comes from the actual rendered Library, without changing its search, rows or native behavior. */
internal data class ThemeLibraryContent(val words: String, val heard: Boolean, val talk: TalkState,
    val interrupted: Boolean, val cards: List<LibraryGamePreview>, val providerRows: List<Pair<String, Long>>) {
    fun detailsSafe(): Boolean = words.isBlank() && !heard && quiet() && !interrupted

    fun safe(): Boolean = detailsSafe() &&
        cards.none { card -> card.providerKinds.any { it in PRIVATE_PROVIDERS } } &&
        providerRows.none { it.first in PRIVATE_ROWS }

    private fun quiet(): Boolean = when (talk) {
        TalkState.Idle, is TalkState.Unavailable, is TalkState.Failed -> true
        else -> false
    }

    private companion object {
        val PRIVATE_PROVIDERS = setOf(GameProviderKind.ANDROID, GameProviderKind.APP_SHORTCUT)
        val PRIVATE_ROWS = PRIVATE_PROVIDERS.map(LibraryPages::providerKey).toSet()
    }
}

/** Apply before drawing. Missing/disposed producers deny; a safe return must acquire a fresh source identity. */
@Composable
internal fun LibraryThemeViewPrivacy(content: ThemeLibraryContent) {
    val privacy = LocalThemeContextHost.current?.libraryPrivacy
    val eligible = content.safe()
    DisposableEffect(privacy, eligible) {
        val producer = privacy?.producer()
        producer?.publish(eligible)
        onDispose { producer?.close() }
    }
    LibraryThemeDetailsOffers(content)
}
