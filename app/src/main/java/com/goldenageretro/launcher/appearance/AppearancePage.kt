/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.HapticCue
import com.goldenageretro.launcher.HapticFeedbackEngine
import com.goldenageretro.launcher.HapticIntensity
import com.goldenageretro.launcher.OwnedAction
import com.goldenageretro.launcher.PlatformButtonStyle
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.rememberArcadeRumbleEnabled
import com.goldenageretro.launcher.rememberPolishedButtons
import com.goldenageretro.launcher.rememberUiHapticIntensity
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.BuiltInLooks
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ImageRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The person's background picture for [scope] behind the page, when one is chosen; false when none is, so the caller
 * draws the theme's own backdrop. Decoded once at the screen's size from the kept derivative (IMP-08.02). An animated
 * GIF or WebP plays only while this screen is in front with Android's animations on; otherwise its first frame shows as
 * a still (T85, INV-85: motion follows Reduce motion and stops when the screen is not shown).
 */
@Composable
internal fun appearanceBackdrop(theme: Theme, scope: ScreenScope): Boolean {
    val look by Appearance.shown.collectAsState()
    val hash = look.backdrops[scope] ?: look.backdrops[ScreenScope.BOTH] ?: return false
    val context = LocalContext.current.applicationContext
    val window = LocalWindowInfo.current.containerSize
    val side = maxOf(window.width, window.height)
    val bitmap by produceState<Bitmap?>(null, hash, side) { value = withContext(Dispatchers.IO) { AppearancePictures.derived(context, hash, side) } }
    val animation by produceState<android.graphics.drawable.AnimatedImageDrawable?>(null, hash, side) {
        value = withContext(Dispatchers.IO) { AppearancePictures.animated(context, hash, side) }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val moving = animation
    var plays by remember(moving, lifecycle, context) { mutableStateOf(false) }
    val owner = remember(moving, lifecycle, context) {
        moving?.let { BackdropMotionOwner(it, context.contentResolver, lifecycle) { allowed -> plays = allowed } }
    }
    androidx.compose.runtime.DisposableEffect(owner) {
        owner?.attach()
        onDispose { owner?.close() }
    }
    val shown = bitmap
    if (shown == null && !plays) return false
    Box(Modifier.fillMaxSize()) {
        if (plays && moving != null && owner != null) {
            androidx.compose.ui.viewinterop.AndroidView({ android.widget.ImageView(it).apply {
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            } }, Modifier.fillMaxSize(), update = { view ->
                if (view.drawable !== moving) view.setImageDrawable(moving)
                owner.presented(true)
            })
            androidx.compose.runtime.DisposableEffect(owner) { onDispose { owner.presented(false) } }
        } else if (shown != null) {
            Image(shown.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        theme.overlay().let { (shade, strength) -> Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(shade).copy(alpha = strength))) }
    }
    return true
}

/** When an animated background moves (T85, INV-85): only an animated picture, with Android's animations on, in front. */
internal object BackdropMotion {
    fun plays(animated: Boolean, animatorScale: Float, inFront: Boolean): Boolean =
        animated && inFront && animatorScale.isFinite() && animatorScale > 0f
}

/**
 * Settings, Appearance (IMP-08.02 to IMP-08.05; THEMING.md "Ordinary-user experience"): colours, sizes, fonts and the
 * background for each screen, each kept as soon as it changes with Undo, Reset this and Reset all; Name this look for
 * reuse; Export and Import a look with a compatibility preview that becomes a labelled trial until kept.
 */
@Composable
internal fun AppearancePage(theme: Theme) {
    val navigation = LocalThemeContextHost.current
    var computerEditor by rememberSaveable { mutableStateOf(navigation?.retained == true) }
    if (computerEditor) ThemeColorScreen(theme) { computerEditor = false }
    else NativeAppearancePage(theme) { computerEditor = true }
}

@Composable
private fun AppearanceStyleAndHapticsBar(theme: Theme, openComputer: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val polishedButtons = rememberPolishedButtons()
    val hapticIntensity = rememberUiHapticIntensity()
    val arcadeRumble = rememberArcadeRumbleEnabled()
    val hapticView = LocalView.current
    var hapticCaps by remember(context) { mutableStateOf<com.goldenageretro.launcher.HapticCapabilities?>(null) }
    LaunchedEffect(context) {
        hapticCaps = withContext(Dispatchers.IO) { HapticFeedbackEngine.probeCapabilities(context) }
    }
    AppearanceButtons872(theme) {
        Action(stringResource(R.string.theme_color_title), theme, compact = true, action = openComputer)
        Action(
            stringResource(
                if (polishedButtons) R.string.look_button_style_polished
                else R.string.look_button_style_classic,
            ),
            theme,
            compact = true,
        ) {
            PlatformButtonStyle.setPolished(context, !polishedButtons)
        }
        Action(
            stringResource(
                when (hapticIntensity) {
                    HapticIntensity.OFF -> R.string.haptics_ui_off
                    HapticIntensity.LIGHT -> R.string.haptics_ui_light
                    HapticIntensity.MEDIUM -> R.string.haptics_ui_medium
                    HapticIntensity.STRONG -> R.string.haptics_ui_strong
                },
            ),
            theme,
            compact = true,
        ) {
            val next = hapticIntensity.next()
            HapticFeedbackEngine.setUiIntensity(context, next)
            if (next != HapticIntensity.OFF) {
                HapticFeedbackEngine.emit(hapticView, context, HapticCue.PLATFORM_SWITCH)
            }
        }
        Action(
            stringResource(
                if (arcadeRumble) R.string.haptics_arcade_on else R.string.haptics_arcade_off,
            ),
            theme,
            compact = true,
        ) {
            val next = !arcadeRumble
            HapticFeedbackEngine.setArcadeRumbleEnabled(context, next)
            if (next) {
                HapticFeedbackEngine.emit(hapticView, context, HapticCue.SLOT_REEL_STOP)
            }
        }
    }
    val caps = hapticCaps
    if (caps != null) {
        Copy(
            when {
                !caps.canPulse -> stringResource(R.string.haptics_hw_tv_fallback)
                caps.rumbleControllers > 0 -> pluralStringResource(
                    R.plurals.haptics_hw_device_and_controller, caps.rumbleControllers, caps.rumbleControllers,
                )
                else -> stringResource(R.string.haptics_hw_device_only)
            },
            theme, MetricRole.CAPTION, ColorRole.MUTED,
        )
    }
}

@Composable
private fun NativeAppearancePage(theme: Theme, openComputer: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val look by Appearance.shown.collectAsState()
    val trying by Appearance.trying.collectAsState()
    val editorGeneration by Appearance.editorGeneration.collectAsState()
    var status by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(trying) {
        status = status.takeUnless { it == R.string.look_named_kept }
    }
    var pictureScope by rememberSaveable { mutableStateOf(ScreenScope.BOTH) }
    var pendingPictureScope by rememberSaveable { mutableStateOf<ScreenScope?>(null) }
    var lookName by rememberSaveable { mutableStateOf("") }
    var author by rememberSaveable { mutableStateOf("") }
    var credits by rememberSaveable { mutableStateOf("") }
    var preview by remember { mutableStateOf<PackageRead?>(null) }
    var exportSelection by remember { mutableStateOf<LookScope955?>(null) }
    var importSelection by remember(preview) { mutableStateOf((preview as? PackageRead.Ready)?.selection) }
    var named by remember { mutableStateOf(Appearance.names()) }
    val refused = remember(look) { Appearance.refused(look) }
    fun kept(ok: Boolean) { status = if (ok) null else R.string.look_not_saved }
    val picture = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val scopeSnapshot = pendingPictureScope ?: pictureScope
        pendingPictureScope = null
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val (hash, refusal) = withContext(Dispatchers.IO) { AppearancePictures.import(context, uri) }
            status = when {
                hash != null -> if (Appearance.setBackdrop(scopeSnapshot, hash)) null else R.string.look_not_saved
                refusal == PictureRefusal.TooLarge -> R.string.look_picture_too_large
                refusal == PictureRefusal.TooManyPixels -> R.string.look_picture_too_many_pixels
                refusal == PictureRefusal.NoRoom -> R.string.look_picture_no_room
                else -> R.string.look_picture_unreadable
            }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch { preview = withContext(Dispatchers.IO) { LookPackages.read(context, uri) } }
    }
    var colourName by rememberSaveable { mutableStateOf(ColorRole.BACKGROUND.name) }
    var metricName by rememberSaveable { mutableStateOf(MetricRole.BODY.name) }
    var fontName by rememberSaveable { mutableStateOf(TypeRole.BODY.name) }
    var selectedNamed by remember { mutableStateOf<NamedLook?>(null) }
    val colour = ColorRole.entries.firstOrNull { it.name == colourName } ?: ColorRole.BACKGROUND
    val metric = MetricRole.entries.firstOrNull { it.name == metricName } ?: MetricRole.BODY
    val font = TypeRole.entries.firstOrNull { it.name == fontName } ?: TypeRole.BODY
    val drafts = remember(editorGeneration) { ColourDrafts872() }
    val icons = rememberIconPackPanel872(theme)
    AppearanceShell872(theme, listOf(look, trying, status), header = { section ->
        AppearancePanel872(theme) {
            val incoming = preview
            if (section == AppearanceSection872.Share && incoming != null) {
                ImportPreviewActions(theme, incoming, trying?.first, status, onTry = { ready ->
                    if (preview === ready) {
                        val selected = importSelection
                        if (selected == null) Appearance.startTrial(ready.name.ifBlank { "Imported look" }, ready.look)
                        else {
                            val result = Appearance.startScopedTrial955(ready.name.ifBlank { "Imported look" }, ready, selected)
                            status = if (result.refused.isEmpty()) null else R.string.look955_kept_refused
                        }
                        preview = null
                    }
                }, onBack = { if (preview === incoming) preview = null })
            } else {
            trying?.let { (label, _) ->
                Copy(stringResource(R.string.look_trying, label), theme, color = ColorRole.ACCENT)
                AppearanceButtons872(theme) {
                    Action(stringResource(R.string.look_keep), theme, compact = true, primary = true) { kept(Appearance.keepTrial()) }
                    Action(stringResource(R.string.look_cancel_trial), theme, compact = true) { Appearance.cancelTrial() }
                }
            }
            AppearanceStyleAndHapticsBar(theme, openComputer)
            if (Appearance.unreadable()) {
                Copy(stringResource(R.string.look_unreadable), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            }
            AppearanceButtons872(theme) {
                Action(stringResource(R.string.look_undo), theme, compact = true) { kept(Appearance.undo() || !Appearance.canUndo()) }
                Action(stringResource(R.string.look_reset_all), theme, compact = true) { kept(Appearance.resetAll()) }
            }
            if (refused.isNotEmpty()) Copy(stringResource(R.string.look_refused, refused.joinToString()), theme, MetricRole.CAPTION, ColorRole.ACCENT)
            status?.let {
                Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                }
            }
            Copy(stringResource(R.string.look_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
            if (section == AppearanceSection872.Elements) {
                Copy(stringResource(R.string.theming1052_elements_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            if (section == AppearanceSection872.Colours) {
                Copy(stringResource(R.string.look_colours_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            if (section == AppearanceSection872.Background) {
                Copy(stringResource(R.string.look_animated_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            if (section == AppearanceSection872.Icons) icons.information()
            }
        }
    }) { section ->
        key(editorGeneration) { when (section) {
            AppearanceSection872.Elements -> ElementsEditor1052(theme, look, ::kept)
            AppearanceSection872.Words -> LabelsEditor1052(theme, look, ::kept)
            AppearanceSection872.Colours -> ColourEditor872(theme, look, colour, drafts,
                { colourName = it.name }, ::kept)
            AppearanceSection872.Sizes -> MetricEditor872(theme, look, metric,
                { metricName = it.name }, ::kept)
            AppearanceSection872.Fonts -> FontEditor872(theme, look, font,
                { fontName = it.name }, ::kept)
            AppearanceSection872.Background -> {
        AppearancePanel872(theme) {
            LookDropdown872(theme, stringResource(scopeName(pictureScope)),
                ScreenScope.entries.map { LookOption872(it.name, stringResource(scopeName(it))) },
                pictureScope.name, listOf(look, pictureScope)) { pictureScope = ScreenScope.valueOf(it) }
            Copy(stringResource(if (look.backdrops[pictureScope] != null) R.string.look_picture_yours else R.string.look_picture_theme),
                theme, MetricRole.CAPTION, ColorRole.MUTED)
            AppearanceButtons872(theme) {
                Action(stringResource(R.string.look_choose_picture), theme, compact = true, primary = true) {
                    pendingPictureScope = pictureScope
                    picture.launch(arrayOf("image/*"))
                }
                if (look.backdrops[pictureScope] != null) Action(stringResource(R.string.look_remove_picture), theme, compact = true) {
                    kept(Appearance.setBackdrop(pictureScope, null))
                }
                val arcade = theme.image(ImageRole.BACKDROP) == "arcade"
                Action(stringResource(if (arcade) R.string.look_backdrop_none else R.string.look_backdrop_arcade), theme, compact = true) {
                    kept(Appearance.set("image.${ImageRole.BACKDROP.key}", if (arcade) "none" else "arcade"))
                }
            }
        }
            }
            AppearanceSection872.Icons -> icons.content()
            AppearanceSection872.Sound -> MotionSoundSection1083(theme)
            AppearanceSection872.Named -> AppearanceNamedSection(
                theme = theme, look = look, lookName = lookName, trying = trying != null,
                named = named, selectedNamed = selectedNamed,
                onLookNameChange = {
                    lookName = it
                    status = status.takeUnless { previous -> previous == R.string.look_named_kept }
                },
                onNamedResult = { status = it; named = Appearance.names() },
                onSelectNamed = { selectedNamed = it },
                onKept = ::kept,
            )
            AppearanceSection872.Share -> AppearanceShareSection(
                theme = theme, look = look, preview = preview, lookName = lookName, author = author,
                credits = credits, exportSelection = exportSelection, importSelection = importSelection,
                onLookNameChange = { lookName = it }, onAuthorChange = { author = it },
                onCreditsChange = { credits = it }, onExportSelectionChange = { exportSelection = it },
                onImportSelectionChange = { importSelection = it },
                onImportClick = { importer.launch(arrayOf("application/json", "*/*")) },
                onStatus = { status = it },
            )
        }
        }
    }
}

@Composable
private fun AppearanceNamedSection(
    theme: Theme,
    look: Look,
    lookName: String,
    trying: Boolean,
    named: List<NamedLook>,
    selectedNamed: NamedLook?,
    onLookNameChange: (String) -> Unit,
    onNamedResult: (Int) -> Unit,
    onSelectNamed: (NamedLook?) -> Unit,
    onKept: (Boolean) -> Unit,
) {
    AppearancePanel872(theme) {
        Copy(stringResource(R.string.looks1075_heading), theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700)
        Copy(stringResource(R.string.looks1075_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
        AppearanceButtons872(theme) {
            for (builtIn in remember { BuiltInLooks.all() }) {
                Action(stringResource(R.string.looks1075_try, builtIn.name), theme, compact = true) {
                    Appearance.startTrial(builtIn.name, Look(builtIn.overrides, emptyMap()))
                }
            }
        }
    }
    AppearancePanel872(theme) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                NativeLookNaming(theme, lookName, trying, onChange = onLookNameChange, onResult = onNamedResult)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                if (named.isEmpty()) Copy(stringResource(R.string.look872_no_named), theme)
                else {
                    val selected = named.firstOrNull { it == selectedNamed }
                    LookDropdown872(
                        theme, selected?.name ?: stringResource(R.string.look872_select_named),
                        named.map { LookOption872(it.name, it.name) }, selected?.name,
                        listOf(look, named, selectedNamed),
                    ) { name -> onSelectNamed(named.firstOrNull { it.name == name }) }
                    selected?.let { saved ->
                        key(saved) {
                            Action(stringResource(R.string.look_use_named, saved.name), theme, compact = true) {
                                onKept(Appearance.use(saved))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppearanceShareSection(
    theme: Theme,
    look: Look,
    preview: PackageRead?,
    lookName: String,
    author: String,
    credits: String,
    exportSelection: LookScope955?,
    importSelection: LookScope955?,
    onLookNameChange: (String) -> Unit,
    onAuthorChange: (String) -> Unit,
    onCreditsChange: (String) -> Unit,
    onExportSelectionChange: (LookScope955?) -> Unit,
    onImportSelectionChange: (LookScope955?) -> Unit,
    onImportClick: () -> Unit,
    onStatus: (Int) -> Unit,
) {
    AppearancePanel872(theme) {
        if (preview == null) {
            var offerable by remember { mutableStateOf<Uri?>(null) }
            val exporter = rememberLookExport900(theme) { published ->
                onStatus(if (published != null) R.string.look_exported else R.string.look_not_exported)
                offerable = published
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    SignInField(
                        theme, stringResource(R.string.look_name_field), lookName,
                        secret = false, onValue = onLookNameChange,
                    )
                    SignInField(
                        theme, stringResource(R.string.look_author), author,
                        secret = false, onValue = onAuthorChange,
                    )
                    SignInField(
                        theme, stringResource(R.string.look_credits), credits,
                        secret = false, onValue = onCreditsChange,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                    Copy(stringResource(R.string.look_share_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    AppearanceButtons872(theme) {
                        LookScopePicker955(
                            theme, look, LookParts955.supported, exportSelection, onPick = onExportSelectionChange,
                        )
                        LookExportButton900(
                            theme, exporter,
                            LookExportInput900(lookName.ifBlank { "My look" }, author, credits, look, exportSelection),
                        )
                        Action(stringResource(R.string.look_import), theme, compact = true, action = onImportClick)
                        ImageShare1014(
                            theme,
                            ImageInput1006(lookName.ifBlank { "My look" }, author, credits, look, exportSelection),
                        )
                    }
                }
            }
            offerable?.let { LookBbsOffer1079(theme, it) }
        } else {
            if (preview is PackageRead.Ready) {
                LookScopePicker955(
                    theme, preview, preview.selection?.ids ?: (LookParts955.supported - IconDependency984.KEY),
                    importSelection, allowWhole = preview.selection == null, onPick = onImportSelectionChange,
                )
            }
            ImportPreview(theme, preview, importSelection, look)
        }
    }
}

/** Naming is optional reuse metadata; a trial must first be explicitly kept or cancelled. */
@Composable
private fun NativeLookNaming(theme: Theme, name: String, trying: Boolean,
    onChange: (String) -> Unit, onResult: (Int) -> Unit) {
    SignInField(theme, stringResource(R.string.look_name_field), name, secret = false, onValue = onChange)
    if (trying) Copy(stringResource(R.string.look_name_after_trial), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    else AppearanceButtons872(theme) {
        Action(stringResource(R.string.look_name_this), theme, compact = true) {
            onResult(when {
                Appearance.nameRefusal(name) == Appearance.NameRefusal.TOO_LONG -> R.string.look_name_too_long
                Appearance.nameRefusal(name) == Appearance.NameRefusal.FULL -> R.string.look_names_full
                Appearance.name(name) -> R.string.look_named_kept
                else -> R.string.look_not_saved
            })
        }
    }
}

@Composable
internal fun AppearanceButtons872(theme: Theme, content: @Composable () -> Unit) = FlowRow(Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(theme.tight()), verticalArrangement = Arrangement.spacedBy(theme.tight())) { content() }

@Composable
private fun ImportPreviewActions(theme: Theme, read: PackageRead, trialLabel: String?, status: Int?,
    onTry: (PackageRead.Ready) -> Unit, onBack: () -> Unit) {
    val current by rememberUpdatedState(read)
    val host = LocalView.current
    // This preview's Back is the existing return to sharing, preserving its drafts and any earlier trial.
    BackHandler(onBack = onBack)
    AppearanceButtons872(theme) {
        if (read is PackageRead.Ready) {
            OwnedAction(stringResource(R.string.look_import_try), theme, read, compact = true, primary = true) { owner ->
                val shown = current
                if (shown is PackageRead.Ready && owner === shown && host.hasWindowFocus()) onTry(shown)
            }
        }
        OwnedAction(stringResource(R.string.look_import_back), theme, read, compact = true) { owner ->
            if (owner === current && host.hasWindowFocus()) onBack()
        }
    }
    Copy(stringResource(R.string.look_import_preview_only), theme, MetricRole.CAPTION, ColorRole.MUTED)
    trialLabel?.let { Copy(stringResource(R.string.look_trying, it), theme, color = ColorRole.ACCENT) }
    status?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
}

@Composable
private fun ImportPreview(theme: Theme, read: PackageRead, selection: LookScope955?, base: Look) {
    when (read) {
        is PackageRead.Ready -> {
            Copy(stringResource(R.string.look_import_name, read.name.ifBlank { "—" }, read.author.ifBlank { "—" }), theme)
            read.look.iconDependency?.let { icon ->
                val label = when {
                    icon.packageName == null -> stringResource(R.string.look984_icon_own)
                    read.missingIconPack -> stringResource(R.string.look984_icon_missing, icon.packageName)
                    else -> stringResource(R.string.look984_icon_dependency, icon.packageName)
                }
                Copy(label, theme, MetricRole.CAPTION, if (read.missingIconPack) ColorRole.ACCENT else ColorRole.MUTED)
            }
            val accepted = remember(read) { Appearance.acceptedProperties(read.look) }
            Copy(stringResource(R.string.look_import_counts, accepted, read.look.backdrops.size),
                theme, MetricRole.CAPTION)
            val merged = selection?.let {
                LookParts955.merge(base, read.look, it, read.refused + read.unavailable)
            }
            if (selection != null && merged != null) {
                val changed = selection.ids.count { LookParts955.value(base, it) != LookParts955.value(merged.look, it) }
                val retained = LookParts955.present(base).count { it !in selection.ids }
                Copy(stringResource(R.string.look955_import_summary, changed, retained, merged.refused.size),
                    theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
            ImportNotes896(theme, if (merged == null) read else PackageRead.Ready(read.name, read.author,
                read.credits, read.look, read.refused + merged.refused, read.unknownFields,
                read.missingPictures, read.selection, read.unavailable, read.missingIconPack))
        }
        PackageRead.NotAPackage -> Copy(stringResource(R.string.look_import_not_package), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        PackageRead.Newer -> Copy(stringResource(R.string.look_import_newer), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        PackageRead.TooLarge -> Copy(stringResource(R.string.look_import_too_large), theme, MetricRole.CAPTION, ColorRole.ACCENT)
    }
}

private fun scopeName(scope: ScreenScope): Int = when (scope) {
    ScreenScope.BOTH -> R.string.look_scope_both
    ScreenScope.MAIN -> R.string.look_scope_main
    ScreenScope.COMPANION -> R.string.look_scope_companion
}

/** On an app's actions, retain unfinished icon intent independently of the view (INV-87/90/91). */
@Composable
internal fun AppIconChoice(theme: Theme, component: android.content.ComponentName) {
    OwnedIconChoice1001(theme, component)
}
