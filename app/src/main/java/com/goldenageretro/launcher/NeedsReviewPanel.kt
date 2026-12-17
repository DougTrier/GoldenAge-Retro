/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.persistence.NeedsReviewService.Group
import com.goldenageretro.persistence.NeedsReviewService.Load
import com.goldenageretro.persistence.NeedsReviewService.Result
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.launch

/**
 * Settings → Library → Needs review and Ignored files in the foundation shell (WF-04, IMPLEMENTATION-BASELINE-24).
 * Approved wording from string resources; colours and sizes from theme roles only. A choice is recorded, then the
 * library is rebuilt through the ordinary scan and publication, then this list reloads.
 */
private data class ReviewUndoNotice(val choice: NeedsReviewService.Choice, val message: String)

@Composable
internal fun NeedsReviewPanel(theme: Theme, review: NeedsReviewService, scans: LibraryScanController?, ignoredOnly: Boolean,
    // Read-only wiring seam; production always uses this default, commands and their refreshes remain real.
    readReview: suspend () -> Load = { review.load(groupIgnored = ignoredOnly) }, onLibrary880: (() -> Unit)? = null) {
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var load by remember(review) { mutableStateOf<Load?>(null) }
    val currentLoad by rememberUpdatedState(load)
    val host = LocalView.current
    var busy by remember { mutableStateOf(false) }
    var openGroup by remember { mutableStateOf<String?>(null) }
    var openFile by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    var undo by remember { mutableStateOf<ReviewUndoNotice?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    // Files a kept choice has settled (INV-797): each shows its confirmation for a moment, then leaves the list, before
    // the background scan that applies the choice has finished. Undo brings them back.
    var settled by remember { mutableStateOf(ReviewSettled()) }
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val reads = remember(review) { ReviewRead878() }
    val currentReads by rememberUpdatedState(reads)
    DisposableEffect(reads) { onDispose { reads.retire() } }
    suspend fun readCurrent() {
        val ticket = reads.begin()
        val result = readReview()
        if (reads === currentReads && reads.accepts(ticket)) load = result
    }
    LaunchedEffect(review) { readCurrent() }
    // When the background scan that applies the choices publishes, the list is read again.
    val finished by ScanSession.finished.collectAsState()
    LaunchedEffect(finished?.sequence) { if (finished != null && settled.any) readCurrent() }
    LaunchedEffect(settled.showing) { if (settled.showing.isNotEmpty()) { kotlinx.coroutines.delay(SETTLED_SHOWN_MS); settled = settled.shown() } }
    fun rescan() { if (scans != null) ScanSession.request(context) }

    fun apply(message: String, files: List<String> = emptyList(), block: suspend () -> Result) {
        if (busy) return
        busy = true
        notice = null
        reads.retire()
        scope.launch {
            try {
                when (val result = block()) {
                    is Result.Recorded -> {
                        undo = ReviewUndoNotice(result.choice, message)
                        openGroup = null; openFile = null
                        // Said where the person is looking, then gone from the list; the scan applies it meanwhile.
                        settled = settled.settle(files, message)
                        rescan()
                    }
                    is Result.Partial, Result.Conflict -> notice = res.getString(R.string.review_newer_choice)
                    Result.Unavailable -> notice = res.getString(R.string.review_unavailable)
                }
            } finally {
                busy = false
            }
        }
    }

    Copy(res.getString(if (ignoredOnly) R.string.ignored_open else R.string.review_title), theme, MetricRole.TITLE)
    undo?.let { (choice, message) ->
        Copy(message, theme, color = ColorRole.ACCENT)
        Action(res.getString(R.string.review_undo), theme) {
            if (busy) return@Action
            busy = true
            reads.retire()
            scope.launch {
                try {
                    when (val result = review.undo(choice)) {
                        is Result.Recorded -> { undo = null; settled = ReviewSettled(); rescan(); readCurrent() }
                        is Result.Partial -> {
                            val left = result.total - result.undone
                            notice = res.getQuantityString(R.plurals.review_undid_partial, left, result.undone, result.total, left)
                            undo = null; settled = ReviewSettled(); rescan(); readCurrent()
                        }
                        Result.Conflict -> notice = res.getString(R.string.review_newer_choice)
                        Result.Unavailable -> notice = res.getString(R.string.review_unavailable)
                    }
                } finally {
                    busy = false
                }
            }
        }
    }
    notice?.let { Copy(it, theme, color = ColorRole.ACCENT) }

    when (val state = load) {
        null -> {
            Copy(res.getString(R.string.review_checking), theme)
            Copy(res.getString(R.string.review_ready_meanwhile), theme, color = ColorRole.MUTED)
        }
        Load.NoLibrary -> Copy(res.getString(R.string.review_scan_first), theme)
        Load.Unavailable -> {
            Copy(res.getString(R.string.review_unavailable), theme, color = ColorRole.ACCENT)
            Action(res.getString(R.string.review_try_again), theme) { scope.launch { readCurrent() } }
        }
        is Load.Ready -> if (ignoredOnly) IgnoredList(theme, res, review, state.snapshot, openGroup, openFile,
            onOpenGroup = { openGroup = if (openGroup == it) null else it; openFile = null },
            onOpenFile = { openFile = if (openFile == it) null else it },
            ) { file, system ->
            apply(res.getQuantityString(R.plurals.review_set_done, 1, 1, system.displayName)) { review.chooseFile(file, system.platformId) }
        } else {
            val snapshot = state.snapshot
            if (snapshot.empty) {
                Copy(res.getString(R.string.review_empty_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
                Copy(res.getString(R.string.review_empty_body), theme)
                onLibrary880?.let { go ->
                    OwnedAction(res.getString(R.string.review880_library), theme, state, primary = true) { token ->
                        if (token === currentLoad && host.hasWindowFocus()) go()
                    }
                }
            } else {
                val left = settled.left(snapshot.unresolvedCount, snapshot.unresolved)
                Copy(listOfNotNull(
                    res.getQuantityString(R.plurals.review_need_system, left, left),
                    res.getQuantityString(R.plurals.review_disagreements, snapshot.disputedCount, snapshot.disputedCount),
                    res.getQuantityString(R.plurals.review_mismatches, snapshot.mismatchCount, snapshot.mismatchCount),
                ).joinToString(" · "), theme, color = ColorRole.MUTED)
                // One game at a time, one tap each (Doug, 2026-11-04: "we need simple and something a non techie can do"):
                // every game is its own row with its likeliest systems as buttons, its folder's own system first; Other
                // system opens the whole list. Setting a whole group is a second choice below it, never the only way (INV-793).
                Copy(res.getString(R.string.review1121_intro), theme, color = ColorRole.MUTED)
                val names = rememberEmulatorNames(review)
                for (group in snapshot.unresolved) {
                    val key = groupKey(group)
                    val open = settled.open(group.files)
                    if (open.isEmpty()) continue
                    val count = open.size
                    val folder = group.folderName ?: res.getString(R.string.review_unknown_folder)
                    val ext = group.key.ifEmpty { res.getString(R.string.review_no_extension) }
                    val quick = reviewQuickChoices(group)
                    val shown = if (key in expanded) open else open.take(REVIEW_ROWS_SHOWN)
                    // Pick, test, then keep (IMP-32.22): nothing is kept until the person says so.
                    for (file in shown) {
                        settled.said[file.documentId]?.let { said ->
                            val title = (file.name ?: file.documentId).let { it.substringBeforeLast('.', it) }
                            Copy(res.getString(R.string.saved1122_line, title, said), theme, MetricRole.BODY, ColorRole.ACCENT)
                        } ?: ReviewFileRow1122(theme, review, group, file, res.getString(R.string.review1121_where, ext, folder),
                            reviewQuickChoices(group, file), names = names) { system -> apply(res.getString(R.string.saved1122_as, system.displayName), listOf(file.documentId)) {
                                review.chooseFile(file, system.platformId) } }
                    }
                    if (shown.size < count) Action(res.getQuantityString(R.plurals.review1121_more, count - shown.size, count - shown.size),
                        theme) { expanded = expanded + key }
                    if (count > 1) {
                        val label = res.getQuantityString(R.plurals.review1121_all_same, count, count, ext, folder)
                        val (every, under) = emulatorChoices(review.allSystems(), names, res.getString(R.string.names1123_none))
                        ReviewSystemPicker879(theme, ReviewMenu879(review to group, label,
                            res.getQuantityString(R.plurals.review_group_title, count, count, ext, folder),
                            if (group.key.isNotEmpty()) res.getString(R.string.review_also_later, group.key, folder) else null,
                            quick, every, res.getQuantityString(R.plurals.review_apply_all, count, count), under)) { system ->
                            apply(res.getQuantityString(R.plurals.review_set_done, count, count, system.displayName),
                                open.map { it.documentId }) { review.chooseGroup(group, system.platformId) }
                        }
                    }
                }
                for (group in snapshot.disputed) {
                    val count = group.files.size
                    val chosen = review.allSystems().firstOrNull { it.platformId == group.key }?.displayName ?: group.key
                    val headers = group.headerSystems.joinToString(" · ") { it.displayName }
                    Copy(res.getQuantityString(R.plurals.review_dispute_title, count, chosen, count, headers), theme)
                    Copy(res.getString(R.string.review_dispute_still), theme, color = ColorRole.MUTED)
                    Action(res.getString(R.string.review_keep, chosen), theme) {
                        apply(res.getString(R.string.review_kept, chosen)) { review.keepChoice(group) }
                    }
                    for (header in group.headerSystems) Action(res.getString(R.string.review_use, header.displayName), theme) {
                        apply(res.getQuantityString(R.plurals.review_set_done, count, count, header.displayName)) { review.useHeaderSystem(group, header.platformId) }
                    }
                }
                for (group in snapshot.mismatched) {
                    val count = group.files.size
                    val system = group.likelySystems.firstOrNull()?.displayName ?: review.allSystems().firstOrNull { it.platformId == group.key }?.displayName ?: group.key
                    val folderSystem = group.folderSystem
                    Copy(res.getQuantityString(R.plurals.review_mismatch_title, count, count, system,
                        folderSystem?.displayName ?: group.folderName ?: res.getString(R.string.review_unknown_folder)), theme)
                    Copy(res.getString(R.string.review_mismatch_body, system), theme, color = ColorRole.MUTED)
                    Action(res.getString(R.string.review_keep_under, system), theme) {
                        apply(res.getQuantityString(R.plurals.review_set_done, count, count, system)) { review.chooseGroup(group, group.key) }
                    }
                    if (folderSystem != null) Action(res.getString(R.string.review_move_to, folderSystem.displayName), theme) {
                        apply(res.getQuantityString(R.plurals.review_set_done, count, count, folderSystem.displayName)) { review.chooseGroup(group, folderSystem.platformId) }
                    }
                }
                Copy(res.getString(R.string.review_nothing_applied), theme, color = ColorRole.MUTED)
            }
        }
    }
}

@Composable
private fun IgnoredList(theme: Theme, res: Resources, review: NeedsReviewService, snapshot: NeedsReviewService.Snapshot,
    openGroup: String?, openFile: String?, onOpenGroup: (String) -> Unit, onOpenFile: (String) -> Unit,
    choose: (NeedsReviewService.File, NeedsReviewService.System) -> Unit) {
    Copy(res.getString(R.string.ignored_title, snapshot.ignoredCount), theme)
    Copy(res.getString(R.string.ignored_body), theme, color = ColorRole.MUTED)
    for (group in snapshot.ignored) {
        val count = group.files.size
        Copy(res.getString(ignoredLabel(group.reason)), theme)
        Copy(res.getQuantityString(R.plurals.ignored_group_count, count, count, group.extensions.joinToString(" ")), theme, color = ColorRole.MUTED)
        Action(res.getString(R.string.ignored_show), theme) { onOpenGroup(group.reason) }
        if (openGroup == group.reason) for (file in group.files) {
            Copy(file.name ?: file.documentId, theme)
            Action(res.getString(R.string.ignored_is_game), theme) { onOpenFile(file.documentId) }
            if (openFile == file.documentId) {
                ReviewSystemPicker879(theme, ReviewMenu879(review to file, res.getString(R.string.review_choose),
                    file.name ?: file.documentId, null, review.likelySystems(file.name), review.allSystems(),
                    res.getString(R.string.review879_apply))) { choose(file, it) }
            }
        }
    }
    Copy(res.getString(R.string.ignored_footer), theme, color = ColorRole.MUTED)
}

private fun groupKey(group: Group) = "${group.kind}|${group.rootId}|${group.folderDocumentId}|${group.key}"

/** A group's one-tap choices: the system its folder names first, then the likeliest, at most [REVIEW_QUICK_CHOICES]. */
internal fun reviewQuickChoices(group: Group, file: NeedsReviewService.File? = null): List<NeedsReviewService.System> =
    // A file whose own contents narrowed it is offered only the systems that still fit (INV-805); Other system… lists all.
    file?.fits?.takeIf { it.isNotEmpty() }?.take(REVIEW_QUICK_CHOICES)
        ?: (listOfNotNull(group.folderSystem.takeUnless { folderRuledOut(group) }) + group.likelySystems)
            .distinctBy { it.platformId }.take(REVIEW_QUICK_CHOICES)

/**
 * The folder's system is not offered when the file type fits exactly one other system (INV-835; the Thor, 2026-11-05:
 * a `.steam` file, Windows PC only, in a folder named "pc" was offered DOS first). Other system… still lists every one.
 */
private fun folderRuledOut(group: Group): Boolean {
    val folder = group.folderSystem ?: return false
    val only = group.likelySystems.singleOrNull() ?: return false
    return only.platformId != folder.platformId
}

internal const val REVIEW_QUICK_CHOICES = 4
/**
 * Games a kept choice has settled (INV-797; Doug, 2026-11-04: "there needs to be clairificated that it saved then it needs
 * to dissapear from the needs review list so i can move to the next one"): each says so in its own row while [showing],
 * then leaves the list and the count, before the background scan that applies it has finished.
 */
internal data class ReviewSettled(val said: Map<String, String> = emptyMap(), val showing: Set<String> = emptySet()) {
    val any: Boolean get() = said.isNotEmpty()
    fun settle(documents: List<String>, message: String) = copy(said = said + documents.associateWith { message }, showing = documents.toSet())
    fun shown() = copy(showing = emptySet())
    fun open(files: List<NeedsReviewService.File>) = files.filter { it.documentId !in said || it.documentId in showing }
    fun left(count: Int, groups: List<Group>) = (count - groups.sumOf { g -> g.files.count { it.documentId in said } }).coerceAtLeast(0)
}

/** How long a kept game's confirmation stays in its row before it leaves the list (INV-797). */
internal const val SETTLED_SHOWN_MS = 4_000L
/** Rows shown per group before Show more, so a folder of hundreds stays quick to open. */
internal const val REVIEW_ROWS_SHOWN = 40


private fun ignoredLabel(reason: String): Int = when (reason) {
    "Save" -> R.string.ignored_Save
    "Image" -> R.string.ignored_Image
    "Document" -> R.string.ignored_Document
    "Music" -> R.string.ignored_Music
    "SystemFile" -> R.string.ignored_SystemFile
    "Shader" -> R.string.ignored_Shader
    "Configuration" -> R.string.ignored_Configuration
    "DiscSubchannel" -> R.string.ignored_DiscSubchannel
    "DiscCompanion" -> R.string.ignored_DiscCompanion
    "Video" -> R.string.ignored_Video
    "Installer" -> R.string.ignored_Installer
    "Playlist" -> R.string.ignored_Playlist
    "Shortcut" -> R.string.ignored_Shortcut
    "Bios" -> R.string.ignored_Bios
    "GameData" -> R.string.ignored_GameData
    else -> R.string.ignored_Other
}
