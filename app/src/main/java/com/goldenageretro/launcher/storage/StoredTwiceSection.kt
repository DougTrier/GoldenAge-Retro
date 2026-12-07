/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.content.Context
import com.goldenageretro.launcher.art.GameArt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.persistence.GameAliases
import com.goldenageretro.persistence.CollectionEditorEdit
import com.goldenageretro.persistence.CollectionEditorStatus
import com.goldenageretro.persistence.CollectionMemberEditorOpen
import com.goldenageretro.persistence.LibraryCollectionMemberEditors
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.persistence.ShownOnce
import com.goldenageretro.persistence.StoredTwiceDifference
import com.goldenageretro.persistence.StoredTwiceCollection
import com.goldenageretro.persistence.StoredTwicePair
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first

/** What one Show once or Show both again did, said plainly. */
internal enum class StoredTwiceOutcome { DONE, CHANGED, NOT_SAVED, DIFFERENT }

/**
 * Games stored twice (slice 2 of docs/plans/LIBRARY-ALIASES-DESIGN.md; INV-541): only through the Library's own
 * commands, each with its receipts, counts and Undo. Visibility and the copy relationship publish together.
 */
internal object StoredTwice {
    /** The copy's favorite and collections join the kept game, then the copy is hidden and the pair recorded. */
    suspend fun showOnce(context: Context, pair: StoredTwicePair): StoredTwiceOutcome {
        if (pair.differences.isNotEmpty()) return StoredTwiceOutcome.DIFFERENT
        val shelf = LibraryShelf.open(context)
        if (pair.copy.favorite == true && pair.kept.favorite != true) {
            outcome(shelf.favorite(pair.kept, true))?.let { return it }
        }
        for (collection in pair.copyCollections.filterNot { it.keptPresent }) {
            joinCollection(context, collection, pair.kept)?.let { return it }
        }
        outcome(GameAliases.open(context).confirmShownOnce(pair))?.let { return it }
        // The copy's scraped art fills in for the kept game when it has none of its own; neither file is a game file.
        com.goldenageretro.launcher.scrape.ScrapedMedia(context).adopt(pair.copy.gameId.toString(), pair.kept.gameId.toString())
        GameArt.shared(context).changed(pair.kept.gameId.toString())
        return StoredTwiceOutcome.DONE
    }

    /** The displayed membership and this editor's own acknowledgment authorize the later Hide, never queue admission. */
    private suspend fun joinCollection(context: Context, shown: StoredTwiceCollection,
        kept: LibraryGamePreview): StoredTwiceOutcome? {
        val editor = (LibraryCollectionMemberEditors.open(context, shown.collectionId, kept.gameId,
            kept.identityLinkRevision) as? CollectionMemberEditorOpen.Opened)?.editor
            ?: return StoredTwiceOutcome.CHANGED
        try {
            val before = editor.state.value
            return when {
                before.pairRevision != shown.keptMemberRevision || before.durable != shown.keptPresent ->
                    StoredTwiceOutcome.CHANGED
                editor.setPresent(true) != CollectionEditorEdit.Accepted -> StoredTwiceOutcome.CHANGED
                else -> {
                    val settled = editor.state.first { it.status != CollectionEditorStatus.PENDING }
                    val acknowledged = settled.status == CollectionEditorStatus.KEPT &&
                        settled.pairRevision > before.pairRevision
                    val desiredSaved = settled.desired && settled.durable
                    if (acknowledged && desiredSaved) null else StoredTwiceOutcome.NOT_SAVED
                }
            }
        } finally { editor.close() }
    }

    /** The copy is shown again and the pair is never offered again; the kept game keeps what it has. */
    suspend fun showBoth(context: Context, shown: ShownOnce): StoredTwiceOutcome {
        outcome(GameAliases.open(context).restoreShownCopy(shown))?.let { return it }
        return StoredTwiceOutcome.DONE
    }

    private fun outcome(write: ShelfWrite): StoredTwiceOutcome? = when (write) {
        ShelfWrite.Saved -> null
        ShelfWrite.ChangedElsewhere -> StoredTwiceOutcome.CHANGED
        ShelfWrite.NotSaved -> StoredTwiceOutcome.NOT_SAVED
    }
}

/**
 * Settings, Storage: games stored twice, proven byte-for-byte the same. Show once keeps the copy on this device's own
 * storage (it plays offline) and hides the other; a pair whose choices differ is listed with the difference and left
 * to the person, so no correction is ever dropped. Copies shown once can be shown again.
 */
@Composable
internal fun StoredTwiceSection(theme: Theme) { rememberStoredTwiceContent873(theme).content() }

@Composable
internal fun rememberStoredTwiceContent873(theme: Theme): StorageContent873 {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var pairs by remember { mutableStateOf<List<StoredTwicePair>>(emptyList()) }
    var shown by remember { mutableStateOf<List<ShownOnce>>(emptyList()) }
    var said by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    // How many of each list are read: 48, and 48 more each time the person asks, so none is out of reach (Codex
    // release re-audit 3).
    var limit by remember { mutableIntStateOf(GameAliases.MAX) }
    var more by remember { mutableStateOf(false) }
    LaunchedEffect(refresh, limit) {
        withContext(Dispatchers.IO) {
            try {
                val aliases = GameAliases.open(context)
                pairs = aliases.pairs(limit)
                val once = aliases.shownOnce(limit)
                more = limit < GameAliases.MAX_SHOWN && (pairs.size == limit || once.size == limit)
                // A copy whose file is no longer on this device is not offered back: there is nothing to show again.
                shown = once.filterNot { DuplicateCleanup.gone(context, it.copy.gameId) }
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
                pairs = emptyList(); shown = emptyList(); said = R.string.twice_unreadable
            }
            loaded = true
        }
    }
    fun act(work: suspend () -> StoredTwiceOutcome) {
        if (busy) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try { work() } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { StoredTwiceOutcome.NOT_SAVED }
            }
            said = when (result) {
                StoredTwiceOutcome.DONE -> null
                StoredTwiceOutcome.CHANGED -> R.string.twice_changed
                StoredTwiceOutcome.NOT_SAVED -> R.string.twice_not_saved
                StoredTwiceOutcome.DIFFERENT -> R.string.twice_different
            }
            busy = false
            refresh++
        }
    }
    fun title(game: com.goldenageretro.persistence.LibraryGamePreview) = game.title ?: game.gameId.toString().take(8)
    val internalName = stringResource(R.string.cleanup_internal_place)
    val cardName = stringResource(R.string.cleanup_card_place)
    fun place(folder: String) = DuplicateCleanup.folderName(folder, internalName, cardName)
    return StorageContent873(said, busy) {
    if (!loaded) Copy(stringResource(R.string.storage873_reading_matches), theme, MetricRole.CAPTION)
    // A first page whose rows were all filtered out still offers Show more (Codex release re-audit 4).
    else if (pairs.isEmpty() && shown.isEmpty() && said == null && !more) {
        Copy(stringResource(R.string.storage873_no_matches), theme, MetricRole.CAPTION)
    } else Panel(theme) {
        Copy(stringResource(R.string.twice_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
        Copy(stringResource(R.string.twice_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
        val offered = pairs.filter { it.differences.isEmpty() }
        if (offered.size > 1) {
            Action(androidx.compose.ui.res.pluralStringResource(R.plurals.twice_show_all_once, offered.size, offered.size),
                theme, Modifier.fillMaxWidth()) {
                act {
                    for (pair in offered) StoredTwice.showOnce(context, pair).let { if (it != StoredTwiceOutcome.DONE) return@act it }
                    StoredTwiceOutcome.DONE
                }
            }
        }
        pairs.forEach { pair ->
            Copy(stringResource(R.string.twice_pair, title(pair.kept), place(pair.keptFolder), place(pair.copyFolder)), theme, MetricRole.CAPTION)
            if (pair.differences.isEmpty()) {
                Action(stringResource(R.string.twice_show_once), theme, Modifier.fillMaxWidth()) {
                    act { StoredTwice.showOnce(context, pair) }
                }
            } else {
                val names = pair.differences.joinToString(", ") {
                    context.getString(when (it) {
                        StoredTwiceDifference.EMULATOR -> R.string.twice_differs_emulator
                        StoredTwiceDifference.GENRES -> R.string.twice_differs_genres
                        StoredTwiceDifference.SCREEN_ORDER -> R.string.twice_differs_screens
                    })
                }
                Copy(stringResource(R.string.twice_differs, names), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
        }
        shown.forEach { once ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Copy(stringResource(R.string.twice_shown_once, title(once.copy), place(once.copyFolder)), theme, MetricRole.CAPTION)
                }
                Action(stringResource(R.string.twice_show_both), theme, compact = true) {
                    act { StoredTwice.showBoth(context, once) }
                }
            }
        }
        if (more) {
            Action(stringResource(R.string.twice_show_more), theme, Modifier.fillMaxWidth()) {
                if (!busy) limit = (limit + GameAliases.MAX).coerceAtMost(GameAliases.MAX_SHOWN)
            }
        }
        said?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
    }
    }
}
