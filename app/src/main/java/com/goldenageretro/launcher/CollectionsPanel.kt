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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionEditorEdit
import com.goldenageretro.persistence.CollectionEditorOpen
import com.goldenageretro.persistence.CollectionEditorStatus
import com.goldenageretro.persistence.CollectionWrite
import com.goldenageretro.persistence.CollectionListCursor
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.CollectionMemberCursor
import com.goldenageretro.persistence.CollectionMemberEditorOpen
import com.goldenageretro.persistence.CollectionMembersRead
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.LibraryCollectionEditors
import com.goldenageretro.persistence.LibraryCollectionMemberEditors
import com.goldenageretro.persistence.LibraryCollectionView
import com.goldenageretro.persistence.LibraryCollections
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Reads and edits collections through the store's own reads, create path and editors (baselines 282 to 290, 511); every
 * edit is the store's queued, durable write, and nothing here changes a game, a Favorite or another collection.
 */
internal object CollectionAccess {
    /** Every collection, active ones first in their order, then deleted ones (recoverable). */
    suspend fun all(context: Context): List<LibraryCollectionView> {
        val store = LibraryCollections.open(context)
        val result = ArrayList<LibraryCollectionView>()
        var cursor: CollectionListCursor? = null
        do {
            val page = store.list(includeInactive = true, after = cursor) as? CollectionListRead.Ready ?: break
            result += page.items
            cursor = page.next
        } while (cursor != null)
        return result.sortedWith(compareBy<LibraryCollectionView>({ !it.active }, { it.position }, { it.name.lowercase() }))
    }

    suspend fun members(context: Context, collection: LibraryCollectionView): List<UUID> {
        val store = LibraryCollections.open(context)
        val result = ArrayList<UUID>()
        var cursor: CollectionMemberCursor? = null
        do {
            val page = store.members(collection, cursor) as? CollectionMembersRead.Ready ?: break
            result += page.items.map { it.gameId }
            cursor = page.next
        } while (cursor != null)
        return result
    }

    suspend fun create(context: Context, name: String, position: Long): Boolean {
        val accepted = LibraryCollectionCreate.submit(context, name.trim().take(80), position)
            as? CollectionCreateAdmission.Accepted
        val outcome = accepted?.handle?.await() as? CollectionCreateOutcome.Written
        return outcome?.write is CollectionWrite.Durable
    }

    /** True only after this editor's own command acknowledgment; admission and current-value equality cannot save. */
    suspend fun edit(context: Context, collection: LibraryCollectionView,
        edit: suspend (com.goldenageretro.persistence.LibraryCollectionEditor) -> CollectionEditorEdit): Boolean {
        val opened = LibraryCollectionEditors.open(context, collection.collectionId) as? CollectionEditorOpen.Opened ?: return false
        val editor = opened.editor
        return try {
            if (edit(editor) != CollectionEditorEdit.Accepted) false else {
                val settled = editor.state.first {
                    it.name.status != CollectionEditorStatus.PENDING &&
                        it.position.status != CollectionEditorStatus.PENDING &&
                        it.active.status != CollectionEditorStatus.PENDING
                }
                settled.name.status == CollectionEditorStatus.KEPT &&
                    settled.position.status == CollectionEditorStatus.KEPT &&
                    settled.active.status == CollectionEditorStatus.KEPT
            }
        } finally { editor.close() }
    }

    suspend fun setMember(context: Context, collectionId: UUID, game: LibraryGamePreview, present: Boolean): Boolean {
        val opened = LibraryCollectionMemberEditors.open(context, collectionId, game.gameId, game.identityLinkRevision)
            as? CollectionMemberEditorOpen.Opened ?: return false
        val editor = opened.editor
        return try {
            if (editor.setPresent(present) != CollectionEditorEdit.Accepted) false else {
                val settled = editor.state.first { it.status != CollectionEditorStatus.PENDING }
                settled.status == CollectionEditorStatus.KEPT &&
                    settled.desired == present && settled.durable == present
            }
        } finally { editor.close() }
    }
}

/**
 * Collections in the Library (IMP-07.03; the collection controls, approved as recommended on October 13): the list in
 * its order, New collection, and in one collection its games with Play and Remove, Rename, Move up and down, and
 * Delete; a deleted collection keeps its name, place and members and can be recovered. Controller and touch reach
 * every control (INV-51); nothing is removed from the Library by any of it.
 */
@Composable
internal fun CollectionsPanel(theme: Theme, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val launcher = remember { GameLauncher.open(context) }
    DisposableEffect(launcher) { onDispose { launcher.close() } }
    var refresh by remember { mutableIntStateOf(0) }
    var collections by remember { mutableStateOf<List<LibraryCollectionView>?>(null) }
    var games by remember { mutableStateOf<Map<UUID, LibraryGamePreview>>(emptyMap()) }
    var open by remember { mutableStateOf<UUID?>(null) }
    var members by remember { mutableStateOf<List<UUID>>(emptyList()) }
    var newName by remember { mutableStateOf("") }
    var rename by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var changing by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        val read = withContext(Dispatchers.IO) {
            try { CollectionAccess.all(context) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        }
        collections = read ?: emptyList()
        if (read == null) status = resources.getString(R.string.collections_unavailable)
        if (games.isEmpty()) games = withContext(Dispatchers.IO) {
            try { LibraryShelf.every(context, LibraryBrowseScope.SOURCE_ALL, null).associateBy { it.gameId } }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyMap() }
        }
        val shown = read?.firstOrNull { it.collectionId == open }
        members = if (shown != null) withContext(Dispatchers.IO) {
            try { CollectionAccess.members(context, shown) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
        } else emptyList()
    }
    /** Re-read after the exact write settles, never after an assumed storage delay. */
    fun change(onSaved: () -> Unit = {}, action: suspend () -> Boolean) {
        if (changing) return
        changing = true
        status = resources.getString(R.string.collections_saving)
        scope.launch {
            try {
                val ok = withContext(Dispatchers.IO) {
                    try { action() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
                }
                status = if (ok) null else resources.getString(R.string.collections_not_saved)
                if (ok) onSaved()
                refresh++
            } finally { changing = false }
        }
    }
    val deckBus = LocalThorDeckBus.current
    fun createTemplate(templateName: String) {
        val currentList = collections.orEmpty().filter { it.active }
        if (currentList.any { it.name.equals(templateName, ignoreCase = true) }) {
            val match = currentList.first { it.name.equals(templateName, ignoreCase = true) }
            open = match.collectionId; rename = match.name; refresh++
            return
        }
        change { CollectionAccess.create(context, templateName, (currentList.maxOfOrNull { it.position } ?: 0L) + 1) }
    }
    SideEffect {
        val activeList = collections.orEmpty().filter { it.active }
        deckBus?.collections = ThorCollectionsDeckState(
            activeCount = activeList.size,
            openCollectionName = collections?.firstOrNull { it.collectionId == open }?.name,
            onCreateTemplate = ::createTemplate,
            onClose = onClose,
        )
    }
    DisposableEffect(deckBus) { onDispose { deckBus?.collections = null } }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        RegisterLocalCompanionInput()
        LibraryDialogInput()
        Column(Modifier.widthIn(max = 720.dp).padding(16.dp)
            .themedSurface(theme)
            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val list = collections
            val current = list?.firstOrNull { it.collectionId == open }
            Copy(current?.name ?: stringResource(R.string.collections_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
            when {
                list == null -> Copy(stringResource(R.string.collections_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
                current == null -> {
                    val active = list.filter { it.active }
                    val templates = listOf(
                        stringResource(R.string.collection_tpl_classics),
                        stringResource(R.string.collection_tpl_pickups),
                        stringResource(R.string.collection_tpl_coop),
                        stringResource(R.string.collection_tpl_playing),
                    )
                    val existingNames = active.map { it.name.lowercase() }.toSet()
                    val remainingTemplates = templates.filter { it.lowercase() !in existingNames }
                    val tileShape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
                    if (active.isEmpty()) {
                        Copy(stringResource(R.string.collections_none), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    } else {
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val cols = if (maxWidth >= 480.dp) 2 else 1
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                active.chunked(cols).forEach { pair ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        pair.forEach { item ->
                                            var tileFocused by remember { mutableStateOf(false) }
                                            val tileBg = if (tileFocused) {
                                                theme.ink(ColorRole.FOCUS).copy(alpha = 0.16f)
                                            } else {
                                                theme.ink(ColorRole.INSET).copy(alpha = 0.85f)
                                            }
                                            val tileEdge = if (tileFocused) {
                                                theme.ink(ColorRole.FOCUS)
                                            } else {
                                                theme.ink(ColorRole.ACCENT).copy(alpha = 0.55f)
                                            }
                                            val rowLabel = stringResource(
                                                R.string.collections_row, item.name, item.memberCount,
                                            )
                                            Column(Modifier.weight(1f)
                                                .onFocusChanged { tileFocused = it.isFocused }
                                                .semantics(mergeDescendants = true) {
                                                    contentDescription = rowLabel
                                                }
                                                .background(tileBg, tileShape)
                                                .border(
                                                    if (tileFocused) 2.dp else 1.dp,
                                                    tileEdge,
                                                    tileShape,
                                                )
                                                .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                                    open = item.collectionId; rename = item.name; refresh++
                                                }
                                                .padding(horizontal = 14.dp, vertical = 12.dp),
                                                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Copy(item.name, theme, MetricRole.BODY,
                                                    if (tileFocused) ColorRole.FOCUS else ColorRole.TEXT,
                                                    weight = 700, maxLines = 1)
                                                val countText = stringResource(
                                                    R.string.deck_games_count, item.memberCount.toString(),
                                                )
                                                Copy(countText, theme, MetricRole.CAPTION, ColorRole.ACCENT,
                                                    maxLines = 1)
                                            }
                                        }
                                        if (cols == 2 && pair.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                    if (remainingTemplates.isNotEmpty()) {
                        Copy(stringResource(R.string.deck_collections_templates), theme,
                            MetricRole.CAPTION, ColorRole.FOCUS, weight = 700)
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            remainingTemplates.forEach { tpl ->
                                Action("+ $tpl", theme, compact = true) { createTemplate(tpl) }
                            }
                        }
                    }
                    SignInField(theme, stringResource(R.string.collections_new_name), newName, secret = false) { newName = it }
                    Action(stringResource(R.string.collections_new), theme, primary = true) {
                        val name = newName.trim()
                        if (name.isEmpty()) return@Action
                        val entered = newName
                        change(onSaved = { if (newName == entered) newName = "" }) {
                            CollectionAccess.create(context, name, (active.maxOfOrNull { it.position } ?: 0L) + 1)
                        }
                    }
                    list.filter { !it.active }.takeIf { it.isNotEmpty() }?.let { deleted ->
                        Copy(stringResource(R.string.collections_deleted), theme, MetricRole.CAPTION, ColorRole.MUTED)
                        deleted.forEach { item ->
                            Action(stringResource(R.string.collections_recover, item.name), theme, Modifier.fillMaxWidth()) {
                                change { CollectionAccess.edit(context, item) { it.setActive(true) } }
                            }
                        }
                    }
                }
                else -> {
                    if (members.isEmpty()) Copy(stringResource(R.string.collections_empty), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    members.forEach { id ->
                        val game = games[id]
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Action(game?.title ?: stringResource(R.string.collections_missing_game), theme, compact = true) {
                                val platform = game?.platformId ?: return@Action
                                scope.launch {
                                    val outcome = launcher.launch(LaunchTarget(id.toString(), platform), RETURN_LIBRARY, null)
                                    status = when (outcome) {
                                        is LaunchOutcome.Sent -> { onClose(); null }
                                        is LaunchOutcome.NeedsChoice -> resources.getString(R.string.reel_needs_choice)
                                        else -> launchMessage(resources, outcome, platform)
                                    }
                                }
                            }
                            if (game != null) Action(stringResource(R.string.collections_remove_game), theme, compact = true) {
                                change { CollectionAccess.setMember(context, current.collectionId, game, false) }
                            }
                        }
                    }
                    SignInField(theme, stringResource(R.string.collections_name), rename, secret = false) { rename = it }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action(stringResource(R.string.collections_rename), theme, compact = true) {
                            val name = rename.trim()
                            if (name.isNotEmpty()) change { CollectionAccess.edit(context, current) { it.rename(name) } }
                        }
                        val active = list.filter { it.active }
                        val index = active.indexOf(current)
                        if (index > 0) Action(stringResource(R.string.collections_up), theme, compact = true) {
                            change { CollectionAccess.edit(context, current) { it.reposition(active[index - 1].position - 1) } }
                        }
                        if (index in 0 until active.lastIndex) Action(stringResource(R.string.collections_down), theme, compact = true) {
                            change { CollectionAccess.edit(context, current) { it.reposition(active[index + 1].position + 1) } }
                        }
                        Action(stringResource(R.string.collections_delete), theme, compact = true) {
                            change(onSaved = { if (open == current.collectionId) open = null }) {
                                CollectionAccess.edit(context, current) { it.setActive(false) }
                            }
                        }
                        Action(stringResource(R.string.collections_back), theme, compact = true) { open = null; refresh++ }
                    }
                }
            }
            status?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
            GamepadHintBar(theme, stringResource(R.string.hint_collections_bar))
            Action(stringResource(R.string.reel_close), theme, Modifier.fillMaxWidth(), action = onClose)
        }
    }
}

/** A game's collections from its details: each active collection with Add or Remove for this game. */
@Composable
internal fun GameCollectionsDialog(theme: Theme, game: LibraryGamePreview, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<Pair<LibraryCollectionView, Boolean>>?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var changing by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        rows = withContext(Dispatchers.IO) {
            try {
                CollectionAccess.all(context).filter { it.active }.map { it to (game.gameId in CollectionAccess.members(context, it)) }
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.widthIn(max = 560.dp).padding(16.dp)
            .themedSurface(theme)
            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Copy(stringResource(R.string.collections_for_game, game.title ?: ""), theme, MetricRole.TITLE, ColorRole.ACCENT)
            when (val list = rows) {
                null -> Copy(stringResource(R.string.collections_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
                else -> {
                    if (list.isEmpty()) Copy(stringResource(R.string.collections_none_for_game), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    list.forEach { (collection, member) ->
                        Action(stringResource(if (member) R.string.collections_in else R.string.collections_add_to, collection.name), theme,
                            Modifier.fillMaxWidth(), primary = member) {
                            if (changing) return@Action
                            changing = true
                            status = resources.getString(R.string.collections_saving)
                            scope.launch {
                                try {
                                    val ok = withContext(Dispatchers.IO) {
                                        try { CollectionAccess.setMember(context, collection.collectionId, game, !member) }
                                        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
                                    }
                                    status = if (ok) null else resources.getString(R.string.collections_not_saved)
                                    refresh++
                                } finally { changing = false }
                            }
                        }
                    }
                }
            }
            status?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
            GamepadHintBar(theme, stringResource(R.string.hint_collections_bar))
            Action(stringResource(R.string.reel_close), theme, Modifier.fillMaxWidth(), action = onClose)
        }
    }
}
