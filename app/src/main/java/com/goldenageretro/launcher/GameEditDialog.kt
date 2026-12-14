/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.art.CoverRefusal
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.GameEditWrites
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.launcher.art.GameMedia
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The drafts of one game's edit window, held with the game view (INV-659) so a rotation shows the same text; null until
 * the window has read the game's details. [dirty] is set by the person's first change: opening and closing writes nothing.
 */
internal class GameEditDrafts {
    val title = mutableStateOf<String?>(null)
    val description = mutableStateOf<String?>(null)
    val dirty = mutableStateOf(false)
    fun clear() { title.value = null; description.value = null; dirty.value = false }
}

/**
 * Edit a game's details by hand (IMP-32.04): its title, its description and a cover from a picture on the device. Every
 * change is kept by itself, with no Save (INV-687); the line under the fields says whether the latest change is kept, and
 * a change that could not be written stays in its field. An emptied field, or one changed back to what was found, means
 * the game has no own value there, so the found one shows again; each field also says what was found.
 */
@Composable
internal fun GameEditDialog(theme: Theme, game: LibraryGamePreview, art: GameArt, drafts: GameEditDrafts,
    open: MutableState<Boolean>, onCoverChanged: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val id = game.gameId.toString()
    val label = GameTitles.split(game.title ?: "").first
    val scope = rememberCoroutineScope()
    var coverRevision by remember(id) { mutableIntStateOf(0) }
    // What was found and the person's own edits, read again whenever the game's art changes (a scrape, a save here).
    var found by remember(id) { mutableStateOf<GameMedia?>(null) }
    var own by remember(id) { mutableStateOf<GameMedia?>(null) }
    var loaded by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id, art.version(id), coverRevision) {
        val edits = art.edits(id)
        val base = art.found(id)
        found = base; own = edits
        if (drafts.title.value == null) {
            drafts.title.value = edits?.title ?: base?.title ?: label
            drafts.description.value = edits?.description ?: base?.description ?: ""
        }
        loaded = true
    }
    var ticket by remember(id) { mutableStateOf<Long?>(null) }
    val states by GameEditWrites.states.collectAsState()
    var coverLine by remember(id) { mutableStateOf<Int?>(null) }
    var coverWorking by remember(id) { mutableStateOf(false) }

    // What to keep for the drafts: nothing for a field equal to what was found, so a later scrape still fills it.
    fun commit() {
        if (!drafts.dirty.value || !loaded) return
        val base = found
        val title = drafts.title.value?.let(GameEdits::cleanTitle)
        val description = drafts.description.value?.let(GameEdits::cleanDescription)
        val baseTitle = (base?.title ?: label).let(GameEdits::cleanTitle)
        val baseDescription = base?.description?.let(GameEdits::cleanDescription)
        ticket = GameEditWrites.saveText(context, id, title.takeIf { it != baseTitle }, description.takeIf { it != baseDescription })
    }
    val latestCommit by rememberUpdatedState(::commit)
    // Kept a moment after typing pauses; whatever is still waiting when the window closes is kept then (INV-687).
    LaunchedEffect(drafts.title.value, drafts.description.value) {
        if (!drafts.dirty.value) return@LaunchedEffect
        delay(SETTLE_MS)
        latestCommit()
    }
    // A window closed by a rotation keeps the drafts (held with the view) and writes what is waiting.
    DisposableEffect(id) { onDispose { if (drafts.dirty.value) latestCommit() } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coverWorking = true; coverLine = R.string.edit1073_cover_working
        val change = GameEditWrites.changeCover(context, id) { it.importCover(id, uri) }
        scope.launch {
            val refusal = change.await()
            coverWorking = false
            coverLine = coverRefusalLine(refusal)
            if (refusal == null) { coverRevision++; onCoverChanged() }
        }
    }

    val overlayPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coverWorking = true; coverLine = R.string.edit1073_cover_working
        val change = GameEditWrites.changeCover(context, id) { edits ->
            val bytes = try { context.contentResolver.openInputStream(uri)?.use { GameEdits.bounded(it) } }
                catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }
            if (bytes == null) CoverRefusal.Unreadable else edits.storeOverlay(id, bytes)
        }
        scope.launch {
            val refusal = change.await()
            coverWorking = false
            coverLine = if (refusal == null) R.string.overlays1077_kept else coverRefusalLine(refusal)
            if (refusal == null) { coverRevision++; onCoverChanged() }
        }
    }
    val hasOverlay = remember(id, coverRevision, own) { GameEdits(context).overlayFile(id) != null }

    fun close() { latestCommit(); open.value = false; drafts.clear() }

    Dialog(
        onDismissRequest = ::close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        OwnedDialogInput()
        com.goldenageretro.launcher.typewriter.TypewriterDialogHost {
        BoxWithConstraints(Modifier.systemBarsPadding().imePadding()) {
            val wide = maxWidth >= WIDE_DP.dp
            val roomy = maxHeight >= ROOMY_DP.dp
            Column(
                Modifier.widthIn(max = 760.dp).padding(12.dp).themedSurface(theme)
                    .border(
                        theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT),
                        RoundedCornerShape(theme.metric(MetricRole.CORNER).dp),
                    )
                    .then(if (roomy) Modifier else Modifier.verticalScroll(rememberScrollState()))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Copy(
                    stringResource(R.string.edit1073_heading), theme,
                    MetricRole.TITLE, ColorRole.ACCENT, weight = 700, maxLines = 1,
                )
                Column(
                    Modifier.editBodyModifier1185(roomy, this),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GameEditBodySection(
                        theme = theme, loaded = loaded, wide = wide, viewportHeight = this@BoxWithConstraints.maxHeight,
                        art = art, found = found, own = own, label = label, drafts = drafts,
                        coverRevision = coverRevision, coverWorking = coverWorking, hasOverlay = hasOverlay,
                        coverLine = coverLine,
                        onChooseCover = { if (!coverWorking) picker.launch(arrayOf("image/*")) },
                        onRemoveCover = {
                            if (coverWorking) return@GameEditBodySection
                            coverWorking = true
                            val change = GameEditWrites.changeCover(context, id) {
                                if (it.removeCover(id)) null else CoverRefusal.NotSaved
                            }
                            scope.launch {
                                val refusal = change.await()
                                coverWorking = false
                                coverLine = if (refusal == null) R.string.edit1073_cover_removed
                                else coverRefusalLine(refusal)
                                if (refusal == null) { coverRevision++; onCoverChanged() }
                            }
                        },
                        onChooseOverlay = { if (!coverWorking) overlayPicker.launch(arrayOf("image/*")) },
                        onRemoveOverlay = {
                            if (coverWorking) return@GameEditBodySection
                            coverWorking = true
                            val change = GameEditWrites.changeCover(context, id) {
                                if (it.removeOverlay(id)) null else CoverRefusal.NotSaved
                            }
                            scope.launch {
                                val refusal = change.await()
                                coverWorking = false
                                coverLine = if (refusal == null) R.string.overlays1077_removed
                                else coverRefusalLine(refusal)
                                if (refusal == null) { coverRevision++; onCoverChanged() }
                            }
                        },
                    )
                }
                saveLine(drafts.dirty.value, ticket, states[id])?.let {
                    Copy(
                        stringResource(it), theme, MetricRole.CAPTION,
                        if (it == R.string.edit1073_not_saved) ColorRole.ACCENT else ColorRole.MUTED, maxLines = 3,
                    )
                }
                Action(
                    stringResource(R.string.edit1073_close), theme, Modifier.fillMaxWidth(),
                    primary = true, action = ::close,
                )
            }
        }
        }
    }
}

@Composable
private fun GameEditBodySection(
    theme: Theme,
    loaded: Boolean,
    wide: Boolean,
    viewportHeight: Dp,
    art: GameArt,
    found: GameMedia?,
    own: GameMedia?,
    label: String,
    drafts: GameEditDrafts,
    coverRevision: Int,
    coverWorking: Boolean,
    hasOverlay: Boolean,
    coverLine: Int?,
    onChooseCover: () -> Unit,
    onRemoveCover: () -> Unit,
    onChooseOverlay: () -> Unit,
    onRemoveOverlay: () -> Unit,
) {
    @Composable
    fun Cover(thumbnail: Boolean) {
        val shown = own?.ownCover ?: found?.kinds?.get(com.goldenageretro.launcher.art.MediaKind.BOX) ?: found?.image
        val picture by produceState<ImageBitmap?>(null, shown, coverRevision) {
            value = shown?.let { art.picture(it, COVER_WIDTH * 3) }
        }
        Box(
            Modifier.width((if (thumbnail) THUMBNAIL_WIDTH else COVER_WIDTH).dp).aspectRatio(COVER_ASPECT)
                .background(theme.ink(ColorRole.INSET), RoundedCornerShape(theme.tight())),
            contentAlignment = Alignment.Center,
        ) {
            picture?.let { Image(it, null, Modifier.fillMaxSize().padding(4.dp), contentScale = ContentScale.Fit) }
                ?: Copy(
                    stringResource(R.string.edit1073_no_cover), theme,
                    MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2, centred = true,
                )
        }
    }

    @Composable
    fun CoverActions() {
        Action(
            stringResource(R.string.edit1073_choose), theme, Modifier.fillMaxWidth(),
            compact = true, action = onChooseCover,
        )
        if (own?.ownCover != null) {
            Action(
                stringResource(R.string.edit1073_found_cover), theme, Modifier.fillMaxWidth(),
                compact = true, action = onRemoveCover,
            )
        }
        Action(
            stringResource(R.string.overlays1077_choose_game), theme, Modifier.fillMaxWidth(),
            compact = true, action = onChooseOverlay,
        )
        if (hasOverlay) {
            Action(
                stringResource(R.string.overlays1077_remove), theme, Modifier.fillMaxWidth(),
                compact = true, action = onRemoveOverlay,
            )
        }
        coverLine?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 4) }
    }

    @Composable
    fun Fields() {
        val foundTitle = found?.title ?: label
        EditField(
            theme, stringResource(R.string.edit1073_title), drafts.title.value.orEmpty(), foundTitle,
            GameEdits.MAX_TITLE, singleLine = true, viewportHeight = viewportHeight,
        ) { drafts.title.value = it; drafts.dirty.value = true }
        if (drafts.title.value?.let(GameEdits::cleanTitle) != GameEdits.cleanTitle(foundTitle)) {
            FoundLine(theme, foundTitle, R.string.edit1073_found_title) {
                drafts.title.value = foundTitle; drafts.dirty.value = true
            }
        }
        val foundDescription = found?.description
        EditField(
            theme, stringResource(R.string.edit1073_description), drafts.description.value.orEmpty(),
            stringResource(R.string.edit1073_description_empty), GameEdits.MAX_DESCRIPTION,
            singleLine = false, viewportHeight = viewportHeight,
        ) { drafts.description.value = it; drafts.dirty.value = true }
        if (foundDescription != null &&
            drafts.description.value?.let(GameEdits::cleanDescription) != GameEdits.cleanDescription(foundDescription)
        ) {
            FoundLine(theme, foundDescription, R.string.edit1073_found_description) {
                drafts.description.value = foundDescription; drafts.dirty.value = true
            }
        }
    }

    Copy(stringResource(R.string.edit1073_intro), theme, MetricRole.CAPTION, ColorRole.MUTED)
    when {
        !loaded -> Copy(stringResource(R.string.edit1073_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
        wide -> Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(Modifier.width(COVER_WIDTH.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Copy(
                    stringResource(R.string.edit1073_cover), theme,
                    MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1,
                )
                Cover(thumbnail = false)
                CoverActions()
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { Fields() }
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Fields()
            Copy(
                stringResource(R.string.edit1073_cover), theme,
                MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(thumbnail = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { CoverActions() }
            }
        }
    }
}

/** Preserve a placement boundary when the short viewport removes this section's inner scrolling. */
@Composable
private fun Modifier.editBodyModifier1185(roomy: Boolean, scope: ColumnScope): Modifier = with(scope) {
    if (roomy) this@editBodyModifier1185.weight(1f, fill = false).verticalScroll(rememberScrollState())
    else this@editBodyModifier1185.wrapContentHeight(Alignment.Top)
}

/** The save line for this window's latest change; nothing before the person changes anything. */
internal fun saveLine(dirty: Boolean, ticket: Long?, state: GameEditWrites.State?): Int? = when {
    !dirty || ticket == null -> null
    state == null || state.ticket < ticket || state is GameEditWrites.State.Saving -> R.string.edit1073_saving
    state is GameEditWrites.State.Failed -> R.string.edit1073_not_saved
    else -> R.string.edit1073_saved
}

private fun coverRefusalLine(refusal: CoverRefusal?): Int = when (refusal) {
    null -> R.string.edit1073_cover_kept
    CoverRefusal.TooLarge -> R.string.edit1073_cover_too_large
    CoverRefusal.TooManyPixels -> R.string.edit1073_cover_too_many_pixels
    CoverRefusal.Unreadable -> R.string.edit1073_cover_unreadable
    CoverRefusal.NotAPicture -> R.string.edit1073_cover_not_picture
    CoverRefusal.NoRoom -> R.string.edit1073_cover_no_room
    CoverRefusal.NotSaved -> R.string.edit1073_cover_not_saved
    CoverRefusal.NoSeeThrough -> R.string.overlays1077_no_see_through
}

/** One labelled field; the keyboard opens only when asked (INV-307). Input past [max] characters is not taken. */
@Composable
private fun EditField(theme: Theme, label: String, value: String, placeholder: String, max: Int, singleLine: Boolean,
    viewportHeight: Dp, onValue: (String) -> Unit) {
    val entry = rememberKeyboardOnRequest()
    val shape = RoundedCornerShape(theme.tight())
    Copy(label, theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700, maxLines = 1)
    Box(Modifier.fillMaxWidth().gameEditReveal1184(entry.typing, viewportHeight)
        .heightIn(min = if (singleLine) 44.dp else 132.dp)
        .background(theme.ink(ColorRole.INSET), shape).keyboardHost(entry)
        .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(if (entry.typing) ColorRole.FOCUS else ColorRole.INSET), shape)
        .padding(horizontal = 12.dp, vertical = 10.dp)) {
        if (value.isEmpty()) Copy(placeholder, theme, MetricRole.BODY, ColorRole.MUTED, maxLines = if (singleLine) 1 else 3)
        BasicTextField(value, { onValue(if (it.length > max) it.take(max) else it) },
            Modifier.fillMaxWidth().keyboardField(entry).semantics { contentDescription = label },
            singleLine = singleLine, maxLines = if (singleLine) 1 else DESCRIPTION_LINES,
            textStyle = TextStyle(color = theme.ink(ColorRole.TEXT), fontSize = theme.metric(MetricRole.BODY).sp),
            cursorBrush = SolidColor(theme.ink(ColorRole.FOCUS)),
            keyboardOptions = KeyboardOptions(imeAction = if (singleLine) ImeAction.Done else ImeAction.Default))
    }
}

/** What was found for a field, and the way back to it. */
@Composable
private fun FoundLine(theme: Theme, found: String, action: Int, onUse: () -> Unit) {
    Copy(stringResource(R.string.edit1073_found, found), theme, MetricRole.CAPTION, ColorRole.MUTED, maxLines = 2)
    Action(stringResource(action), theme, compact = true, action = onUse)
}

private const val SETTLE_MS = 600L
private const val COVER_WIDTH = 168
private const val THUMBNAIL_WIDTH = 96
/** At least this wide, the cover sits beside the fields. */
private const val WIDE_DP = 560
/** At least this tall, the save line and Close stay fixed below the scrolling fields. */
private const val ROOMY_DP = 340
private const val COVER_ASPECT = 0.72f
private const val DESCRIPTION_LINES = 12
