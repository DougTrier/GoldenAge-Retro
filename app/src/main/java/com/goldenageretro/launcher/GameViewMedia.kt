/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import android.view.View
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.ManualPage
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

import com.goldenageretro.launcher.appearance.MotionSound
import com.goldenageretro.launcher.transfer.LauncherAudioFocus

@Composable
internal fun BigPicture(theme: Theme, art: GameArt, uri: android.net.Uri, modifier: Modifier = Modifier,
    revision: Int = 0,
    turns: Boolean = false) {
    val turning = turns && MotionSound.moving(
        MotionSound.rememberOn(MotionSound.Choice.COVER_SPIN), LocalReducedMotion.current)
    val angle = if (turning) rememberInfiniteTransition(label = "disc-turn").animateFloat(0f, 360f,
        infiniteRepeatable(tween(MotionSound.TURN_MS, easing = LinearEasing)),
        label = "disc-turn-angle").value else 0f
    var width by remember { mutableIntStateOf(0) }
    // A choice of source swaps the file under the same name, so its size and time are part of the key (INV-655).
    val file = uri.path?.let { java.io.File(it) }
    val stamp = Triple(revision, file?.length(), file?.lastModified())
    var failed by remember(uri, width, stamp) { mutableStateOf(false) }
    val picture by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, uri, width, stamp) {
        if (width > 0) { value = art.picture(uri, width); failed = value == null }
    }
    Box(modifier.fillMaxSize().clipToBounds().onSizeChanged { width = it.width }, contentAlignment = Alignment.Center) {
        picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = angle }) }
            ?: if (width > 0) Copy(stringResource(if (failed) R.string.view401_picture_unreadable else R.string
                .view_loading),
                theme, MetricRole.CAPTION, ColorRole.MUTED) else Unit
    }
}

/** Library401: one same-display modal; Back restores the exact game/tab, never dispatching or closing Library. */
@Composable
internal fun FullScreenMedia(
    theme: Theme,
    art: GameArt,
    uri: android.net.Uri,
    title: String,
    kind: MediaKind,
    tabs: List<MediaKind>,
    gameFileName: String?,
    revision: Int,
    viewOccurrence: Any,
    onStep: (Int) -> Unit,
    onBackToGame: () -> Unit,
) {
    val occurrence = remember(viewOccurrence) { Any() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var host by remember { mutableStateOf<View?>(null) }
    var containerFocused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    fun admitted(pressed: Any) = pressed === occurrence && host?.hasWindowFocus() == true && liveStarted(lifecycle)
    val canStep = tabs.size > 1
    val currentIndex = tabs.indexOf(kind).takeIf { it >= 0 } ?: 0
    val kindLabel = tabLabel(kind, gameFileName)
    val heading = if (canStep) {
        stringResource(R.string.view401_asset_heading, title, kindLabel, currentIndex + 1, tabs.size)
    } else {
        title
    }
    val prevLabel = stringResource(R.string.view401_prev_asset)
    val nextLabel = stringResource(R.string.view401_next_asset)
    CompanionDialog(onDismissRequest = { if (admitted(occurrence)) onBackToGame() }) {
        LibraryDialogInput()
        val view = LocalView.current
        val window = LocalWindowInfo.current
        DisposableEffect(view) { host = view; onDispose { if (host === view) host = null } }
        LaunchedEffect(occurrence, view, window.isWindowFocused) {
            if (window.isWindowFocused && !screenReaderNavigating(view.context)) runCatching { focus.requestFocus() }
        }
        Column(
            Modifier.fillMaxSize()
                .testTag("media401-fullscreen")
                .background(theme.ink(ColorRole.BACKGROUND))
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .onPreviewKeyEvent {
                    if (!canStep || !admitted(occurrence)) return@onPreviewKeyEvent false
                    val delta = when (it.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_BUTTON_L1 -> -1
                        KeyEvent.KEYCODE_BUTTON_R1 -> 1
                        KeyEvent.KEYCODE_DPAD_LEFT -> if (containerFocused) -1 else return@onPreviewKeyEvent false
                        KeyEvent.KEYCODE_DPAD_RIGHT -> if (containerFocused) 1 else return@onPreviewKeyEvent false
                        else -> return@onPreviewKeyEvent false
                    }
                    if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) onStep(delta)
                    true
                }
                .onFocusChanged { containerFocused = it.isFocused }
                .focusRequester(focus)
                .focusable()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ViewTab(theme, stringResource(R.string.view_back_to_game), false, occurrence) {
                    if (admitted(it)) onBackToGame()
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Copy(heading, theme, MetricRole.CAPTION, ColorRole.ACCENT, maxLines = 1)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (kind == MediaKind.VIDEO) {
                    androidx.compose.runtime.key(uri) {
                        VideoPreview(theme, uri, occurrence, ::admitted)
                    }
                } else {
                    BigPicture(
                        theme,
                        art,
                        uri,
                        revision = revision,
                        turns = kind == MediaKind.PHYSICAL && GameFormat.isDisc(gameFileName ?: ""),
                    )
                }
                if (canStep) {
                    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                    FullScreenStepArrow(
                        theme = theme,
                        symbol = if (rtl) "▶" else "◀",
                        label = prevLabel,
                        tag = "media401-prev",
                        occurrence = occurrence,
                        modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 6.dp),
                    ) { if (admitted(it)) onStep(-1) }
                    FullScreenStepArrow(
                        theme = theme,
                        symbol = if (rtl) "◀" else "▶",
                        label = nextLabel,
                        tag = "media401-next",
                        occurrence = occurrence,
                        modifier = Modifier.align(Alignment.CenterEnd).padding(horizontal = 6.dp),
                    ) { if (admitted(it)) onStep(1) }
                }
            }
        }
    }
}

/** Touch arrow overlay for stepping through a game's assets in full screen (controller uses D-pad/L1/R1). */
@Composable
internal fun FullScreenStepArrow(
    theme: Theme,
    symbol: String,
    label: String,
    tag: String,
    occurrence: Any,
    modifier: Modifier = Modifier,
    onClick: (Any) -> Unit,
) {
    val border = theme.ink(ColorRole.ACCENT).copy(alpha = 0.72f)
    val fill = theme.ink(ColorRole.SURFACE).copy(alpha = 0.86f)
    Box(
        modifier = modifier
            .testTag(tag)
            .size(width = 48.dp, height = 64.dp)
            .background(fill, RoundedCornerShape(12.dp))
            .border(1.dp, border, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button) { onClick(occurrence) }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.clearAndSetSemantics {}) {
            Copy(symbol, theme, MetricRole.HEAD, ColorRole.ACCENT, weight = 700, maxLines = 1)
        }
    }
}

/**
 * A scraper's video, playing on a loop while its tab is shown (IMP-09.12), with its sound (Doug 2026-09-28: "Where is
 * the
 * audio on the video?") and a Sound on/off that the device remembers. Drawn inside the view through a TextureView: a
 * VideoView's SurfaceView cut a hole through the full-screen game view and the library showed through it (found on the
 * Odin 2026-09-28; INV-206). The user's file is only read; Android's own player, so no new library. Sound on/off is
 * owned by the view's [occurrence] and acts only when [admitted] (260 C4).
 */
@Composable
internal fun VideoPreview(
    theme: Theme,
    uri: android.net.Uri,
    occurrence: Any,
    admitted: (Any) -> Boolean,
    requireWindowFocus: Boolean = true,
    playbackAllowed: Boolean = true,
    soundOverride: Boolean? = null,
    onSoundChange: ((Boolean) -> Unit)? = null,
    onExpand: (() -> Unit)? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var localSound by remember { mutableStateOf(VideoSound.on(context)) }
    val sound = soundOverride ?: localSound
    var aspect by remember(uri) { mutableStateOf<Float?>(null) }
    val player = remember(uri) { android.media.MediaPlayer() }
    val surfaceHolder = remember(player) { arrayOfNulls<android.view.Surface>(1) }
    // The preview's sound asks for focus while it plays and gives it back at once (IMP-16.06).
    val focus = remember(player) {
        LauncherAudioFocus(context) { runCatching { if (player.isPlaying) player.pause() } }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = LocalWindowInfo.current
    var prepared by remember(player) { mutableStateOf(false) }
    var started by remember(lifecycle) { mutableStateOf(liveStarted(lifecycle)) }
    var failed by remember(player) { mutableStateOf(false) }
    val liveSound by rememberUpdatedState(sound)
    val liveAdmission by rememberUpdatedState(admitted)
    val expand = rememberOwnedPress(occurrence) { if (admitted(it)) onExpand?.invoke() }
    val expandLabel = stringResource(R.string.view401_full_screen)
    val liveRequireWindowFocus by rememberUpdatedState(requireWindowFocus)
    val livePlaybackAllowed by rememberUpdatedState(playbackAllowed)
    val hostView = LocalView.current
    fun canPlayNow(): Boolean =
        started && livePlaybackAllowed && (!liveRequireWindowFocus || window.isWindowFocused) &&
            liveAdmission(occurrence)
    fun applyAudioFocusAndStart(target: android.media.MediaPlayer) {
        val audible = liveSound && focus.take()
        target.setVolume(if (audible) 1f else 0f, if (audible) 1f else 0f)
        target.start()
    }
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            started = liveStarted(lifecycle)
            // Prepared is not Paused: Android rejects pause() before the first start (physical Thor401).
            if (!started && prepared) runCatching { if (player.isPlaying) player.pause(); focus.release() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(player, prepared, started, window.isWindowFocused, requireWindowFocus, playbackAllowed) {
        if (prepared) runCatching {
            if (canPlayNow()) applyAudioFocusAndStart(player)
            else { if (player.isPlaying) player.pause(); focus.release() }
        }
    }
    DisposableEffect(player) {
        onDispose {
            focus.release()
            runCatching { player.setSurface(null) }
            surfaceHolder[0]?.release()
            surfaceHolder[0] = null
            player.release()
        }
    }
    LaunchedEffect(sound) {
        val playing = runCatching { player.isPlaying }.getOrDefault(false)
        val audible = if (!sound) {
            focus.release()
            false
        } else if (playing) {
            focus.take()
        } else true
        runCatching { player.setVolume(if (audible) 1f else 0f, if (audible) 1f else 0f) }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        androidx.compose.ui.viewinterop.AndroidView(factory = { viewContext ->
            android.view.TextureView(viewContext).apply {
                surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(
                        texture: android.graphics.SurfaceTexture, width: Int, height: Int,
                    ) {
                        try {
                            prepared = false
                            failed = false
                            surfaceHolder[0]?.release()
                            val surface = android.view.Surface(texture)
                            surfaceHolder[0] = surface
                            player.reset()
                            player.setSurface(surface)
                            player.setDataSource(viewContext, uri)
                            player.isLooping = true
                            player.setOnPreparedListener { ready ->
                                runCatching {
                                    if (ready.videoHeight > 0) aspect = ready.videoWidth.toFloat() / ready.videoHeight
                                    prepared = true
                                    if (canPlayNow()) {
                                        applyAudioFocusAndStart(ready)
                                    } else {
                                        ready.setVolume(if (liveSound) 1f else 0f, if (liveSound) 1f else 0f)
                                    }
                                }
                            }
                            // An unreadable file is explained without closing the game or falling back to another
                            // title.
                            player.setOnErrorListener { _, _, _ -> failed = true; prepared = false; true }
                            player.prepareAsync()
                        } catch (_: Exception) { failed = true }
                    }
                    override fun onSurfaceTextureSizeChanged(
                        texture: android.graphics.SurfaceTexture, width: Int, height: Int,
                    ) = Unit
                    override fun onSurfaceTextureDestroyed(texture: android.graphics.SurfaceTexture): Boolean {
                        prepared = false
                        focus.release()
                        runCatching { if (player.isPlaying) player.stop() }
                        runCatching { player.reset() }
                        runCatching { player.setSurface(null) }
                        surfaceHolder[0]?.release()
                        surfaceHolder[0] = null
                        return true
                    }
                    override fun onSurfaceTextureUpdated(texture: android.graphics.SurfaceTexture) = Unit
                }
            }
        }, modifier = (aspect?.let { Modifier.fillMaxSize().wrapContentSize().aspectRatio(it) } ?: Modifier
            .fillMaxSize())
            .then(if (onExpand != null) Modifier.testTag("media403-video-surface").ownedPress(expand, Role.Button)
                .semantics { contentDescription = expandLabel } else Modifier))
        if (failed) Copy(stringResource(R.string.view401_video_unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        Box(Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
            OwnedAction(
                stringResource(if (sound) R.string.video_sound_on else R.string.video_sound_off),
                theme, occurrence, compact = true,
                inFront = { (!liveRequireWindowFocus || hostView.hasWindowFocus()) && liveAdmission(occurrence) },
            ) {
                if (admitted(it)) {
                    val next = !sound
                    if (onSoundChange != null) {
                        onSoundChange(next)
                    } else {
                        localSound = next
                        VideoSound.set(context, next)
                    }
                }
            }
        }
    }
}

/** The video tab's Sound on/off, kept on the device; on unless the user turns it off. */
internal object VideoSound {
    private const val FILE = "video-sound-off"
    fun on(context: android.content.Context): Boolean = !java.io.File(context.filesDir, FILE).exists()
    fun set(context: android.content.Context, on: Boolean) {
        val file = java.io.File(context.filesDir, FILE)
        try { if (on) file.delete() else file.createNewFile() } catch (_: java.io
            .IOException) { /* stays as it was; the button shows it */ }
    }
}

/**
 * The manual, a page at a time; the page buttons work by touch and D-pad; Read opens it full screen at this page. Every
 * control is owned by the view's [occurrence] and acts only when [admitted] (260 C4).
 */
@Composable
internal fun ManualPages(theme: Theme, art: GameArt, uri: android.net.Uri, occurrence: Any, admitted: (Any) -> Boolean,
    onRead: (Int) -> Unit) {
    // The page asked for, and whether it could be read, one per manual (INV-869).
    val pages = remember(uri) { ManualPageCursor() }
    val index by pages::index
    val failed by pages::failed
    val picture = rememberOwnedPress(occurrence) { if (admitted(it)) onRead(index) }
    var width by remember { mutableIntStateOf(0) }
    val page by produceState<ManualPage?>(null, uri, index, width) {
        if (width > 0) { val read = art.manualPage(uri, index, width); pages.read(read != null); value = read ?: value }
    }
    Column(Modifier.fillMaxSize().padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { width = it.width },
            contentAlignment = Alignment.Center) {
            val currentPage = page
            when {
                failed -> Copy(stringResource(R.string.view_manual_unreadable), theme, MetricRole.CAPTION,
                    ColorRole.ACCENT)
                currentPage != null -> Image(
                    currentPage.image, contentDescription = null, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().ownedPress(picture, Role.Button))
            }
        }
        page?.let { p ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ViewTab(theme, stringResource(R.string.view_page_back), false, occurrence) {
                    if (admitted(it)) pages.back(p.index)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    ViewTab(theme, stringResource(R.string.view_read, p.index + 1, p.count), false, occurrence) {
                        if (admitted(it)) onRead(p.index)
                    }
                }
                ViewTab(theme, stringResource(R.string.view_page_next), false, occurrence) {
                    if (admitted(it)) pages.next(p.index, p.count)
                }
            }
        }
    }
}

/**
 * The manual full screen, readable: each page drawn at the screen's width and scrolled when taller than the screen
 * (Doug,
 * 2026-09-27: "open up full so it is readable but we have a return to card and return to game list options"). Back to
 * game
 * returns to the game view; Back to games closes both. L1/R1 or the D-pad's left and right turn pages; B is Back to
 * game.
 */
@Composable
internal fun ManualReader(
    theme: Theme,
    art: GameArt,
    uri: android.net.Uri,
    title: String,
    start: Int,
    hasOtherAssets: Boolean = false,
    onPrevAsset: (() -> Unit)? = null,
    onNextAsset: (() -> Unit)? = null,
    onBackToGame: () -> Unit,
    onBackToList: () -> Unit,
) {
    // The page asked for, from the one the view was on, and whether it could be read (INV-869).
    val pages = remember(uri) { ManualPageCursor(start) }
    val index by pages::index
    val failed by pages::failed
    var width by remember { mutableIntStateOf(0) }
    val page by produceState<ManualPage?>(null, uri, index, width) {
        if (width > 0) { val read = art.manualPage(uri, index, width); pages.read(read != null); value = read ?: value }
    }
    // Pinch to zoom and drag to move (Doug, 2026-09-27); a double tap zooms in or back out; each page starts as the
    // whole page. Its zoom and position, one per page, with their rules (INV-869); the screen's measured size stays
    // here.
    val pageZoom = remember(index) { ManualZoom() }
    var box by remember { mutableStateOf(IntSize.Zero) }
    fun size() = page?.let { PageSize(it.image.width, it.image.height) }
    LaunchedEffect(page, box) { pageZoom.fit(box, size()) }
    // Zoom by a step about the screen's centre: the buttons and L2/R2 (Doug: "a zoom in / zoom out").
    fun zoomBy(factor: Float) = pageZoom.zoomBy(factor, box, size())
    // The reader itself takes focus when it opens, so the controller's keys reach it before any button is chosen.
    val reader = remember { FocusRequester() }
    fun turn(by: Int) = pages.turn(by, page?.count)
    val prevAssetLabel = stringResource(R.string.view401_prev_asset)
    val nextAssetLabel = stringResource(R.string.view401_next_asset)
    // The reader owns its own window and controls (260 C4): one occurrence per opening, and its own window in front
    // with
    // the page started, never the game view's window it covers.
    val occurrence = remember { Any() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var host by remember { mutableStateOf<View?>(null) }
    var readerFocused by remember { mutableStateOf(false) }
    fun admitted(pressed: Any): Boolean = pressed === occurrence && host?.hasWindowFocus() == true &&
        liveStarted(lifecycle)
    CompanionDialog(onDismissRequest = { if (admitted(occurrence)) onBackToGame() },
        dismissOnClickOutside = true) {
        LibraryDialogInput()
        val view = LocalView.current
        val window = LocalWindowInfo.current
        DisposableEffect(view) {
            host = view
            onDispose { if (host === view) host = null }
        }
        LaunchedEffect(occurrence, view, window.isWindowFocused) {
            if (window.isWindowFocused && !screenReaderNavigating(view.context)) runCatching { reader.requestFocus() }
        }
        Column(Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND))
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .onPreviewKeyEvent {
                val down = it.type == KeyEventType.KeyDown
                when (it.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_BUTTON_L2 -> {
                        if (down) zoomBy(1f / ManualZoom.STEP); return@onPreviewKeyEvent true
                    }
                    KeyEvent.KEYCODE_BUTTON_R2 -> { if (down) zoomBy(ManualZoom.STEP); return@onPreviewKeyEvent true }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        // When zoomed out, allow DPAD_UP to reach the top bar (Back / Prev / Next asset buttons).
                        if (pageZoom.zoom <= 1.001f) return@onPreviewKeyEvent false
                        if (down) pageZoom.scroll(up = true, box, size()); return@onPreviewKeyEvent true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (pageZoom.zoom <= 1.001f) return@onPreviewKeyEvent false
                        if (down) pageZoom.scroll(up = false, box, size()); return@onPreviewKeyEvent true
                    }
                }
                val by = when (it.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_BUTTON_L1 -> -1
                    KeyEvent.KEYCODE_BUTTON_R1 -> 1
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (readerFocused) -1 else return@onPreviewKeyEvent false
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (readerFocused) 1 else return@onPreviewKeyEvent false
                    else -> return@onPreviewKeyEvent false
                }
                if (it.type == KeyEventType.KeyDown) turn(by)
                true
            }
            .onFocusChanged { readerFocused = it.isFocused }
            .focusRequester(reader).focusable()
            .padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ViewTab(theme, stringResource(R.string.view_back_to_game), false,
                    occurrence) { if (admitted(it)) onBackToGame() }
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                if (hasOtherAssets && onPrevAsset != null) {
                    Box(Modifier.testTag("media401-manual-prev")) {
                        ViewTab(theme, if (rtl) "▶" else "◀", false, occurrence, description = prevAssetLabel) {
                            if (admitted(it)) onPrevAsset()
                        }
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val pageTitle = page?.let {
                        stringResource(R.string.view_manual_page, title, it.index + 1, it.count)
                    } ?: title
                    Copy(pageTitle, theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 600, maxLines = 1)
                }
                if (hasOtherAssets && onNextAsset != null) {
                    Box(Modifier.testTag("media401-manual-next")) {
                        ViewTab(theme, if (rtl) "◀" else "▶", false, occurrence, description = nextAssetLabel) {
                            if (admitted(it)) onNextAsset()
                        }
                    }
                }
                ViewTab(theme, stringResource(R.string.view_back_to_list), false,
                    occurrence) { if (admitted(it)) onBackToList() }
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { width = it.width; box = it }
                .pointerInput(index) {
                    // Zoom about the fingers: the point under them stays under them.
                    detectTransformGestures { centroid, pan, gesture, _ ->
                        pageZoom.pinch(centroid, pan, gesture, box, size())
                    }
                }
                .pointerInput(index) {
                    // A double tap zooms in to read, or back out to the whole page.
                    detectTapGestures(onDoubleTap = { tap -> pageZoom.doubleTap(tap, box, size()) })
                }, contentAlignment = Alignment.TopStart) {
                val currentPage = page
                when {
                    failed -> Copy(stringResource(R.string.view_manual_unreadable), theme, MetricRole.CAPTION,
                        ColorRole.ACCENT)
                    currentPage != null -> Image(currentPage.image, contentDescription = null,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                            .graphicsLayer {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = pageZoom.zoom; scaleY = pageZoom.zoom
                                alpha = if (pageZoom.zoom == 0f) 0f else 1f
                                translationX = pageZoom.offset.x; translationY = pageZoom.offset.y
                            })
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ViewTab(theme, stringResource(R.string.view_page_back), false,
                    occurrence) { if (admitted(it)) turn(-1) }
                ViewTab(theme, stringResource(R.string.view_zoom_out), false, occurrence) {
                    if (admitted(it)) zoomBy(1f / ManualZoom.STEP)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Copy(stringResource(R.string.view_reader_keys), theme, MetricRole.CAPTION, ColorRole.MUTED,
                        maxLines = 1, scale = HINT)
                }
                ViewTab(theme, stringResource(R.string.view_zoom_in), false, occurrence) {
                    if (admitted(it)) zoomBy(ManualZoom.STEP)
                }
                ViewTab(theme, stringResource(R.string.view_page_next), false, occurrence) { if (admitted(it)) turn(1) }
            }
        }
    }
}
