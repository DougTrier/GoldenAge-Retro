/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.typewriter

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.LocalReducedMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Wraps Compose [androidx.compose.ui.window.Dialog] content so dialog windows also receive
 * [TypewriterTextInputInterceptor], controller navigation, and a bottom-docked [PrimaryTypewriterOverlay]
 * when not hosted on the secondary Command Center display.
 */
@Composable
internal fun TypewriterDialogHost(
    content: @Composable () -> Unit,
) {
    val controller = LocalTypewriterController.current
    if (controller == null) {
        content()
        return
    }
    val hostToken = remember { Any() }
    DisposableEffect(controller, hostToken) {
        controller.enterDialogHost(hostToken)
        onDispose { controller.exitDialogHost(hostToken) }
    }
    val hostView = LocalView.current
    // Do NOT nest a second TypewriterTextInputInterceptor — FoundationShell's interceptor already propagates into Dialogs.
    Column(
        Modifier
            .fillMaxWidth()
            .onPreviewKeyEvent { event ->
                if (controller.active) {
                    controller.handleControllerKey(event.nativeKeyEvent, controller.currentRows, hostView)
                } else false
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.weight(1f, fill = false).fillMaxWidth(), contentAlignment = Alignment.Center) {
            content()
        }
        PrimaryTypewriterOverlay(
            controller = controller,
            forDialogHost = true,
            dialogHostToken = hostToken,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Primary-screen animated bottom-docked mechanical typewriter surface.
 * Automatically hidden when [controller.hostedOnSecondary] is true or when a [TypewriterDialogHost]
 * owns the overlay so neither single-screen dialogs nor dual-screen setups ever render duplicate keyboards.
 */
@Composable
internal fun PrimaryTypewriterOverlay(
    controller: TypewriterController,
    modifier: Modifier = Modifier,
    forDialogHost: Boolean = false,
    dialogHostToken: Any? = null,
) {
    val reducedMotion = LocalReducedMotion.current
    val ownedByThisHost = if (forDialogHost) {
        controller.isTopDialogHost(dialogHostToken)
    } else {
        controller.dialogHostCount == 0
    }
    val visible = controller.active && !controller.hostedOnSecondary && ownedByThisHost
    AnimatedVisibility(
        visible = visible,
        enter = if (reducedMotion) fadeIn() else slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
        exit = if (reducedMotion) fadeOut() else slideOutVertically(targetOffsetY = { it / 2 }) + fadeOut(),
        modifier = modifier,
    ) {
        TypewriterKeyboardSurface(
            controller = controller,
            onSecondaryDisplay = false,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Reusable, responsive vintage seafoam-green & ivory mechanical typewriter keyboard.
 * Renders cleanly from 640×480 (Anbernic RG DS / RG Rotate baseline) through 1240×1080
 * dual-screen decks up to 1920×1080 handhelds and smartphones.
 */
@Composable
internal fun TypewriterKeyboardSurface(
    controller: TypewriterController,
    onSecondaryDisplay: Boolean,
    modifier: Modifier = Modifier,
) {
    val cfg = rememberTypewriterConfig()
    val reducedMotion = LocalReducedMotion.current
    val animationsAllowed = cfg.animationsEnabled && !(cfg.respectReducedMotion && reducedMotion)

    BoxWithConstraints(modifier) {
        val availW = maxWidth.value
        val availH = maxHeight.value
        val presentation = resolveTypewriterPresentation(
            requested = cfg.presentation,
            availableWidthDp = availW,
            availableHeightDp = availH,
            onSecondaryDisplay = onSecondaryDisplay,
        )
        val showNumberRow = (onSecondaryDisplay && availH >= 450f) || (!onSecondaryDisplay && availH >= 680f)
        val baseRows = remember(
            controller.layer,
            controller.shiftState,
            showNumberRow,
            controller.imeOptions,
            controller.multiline,
            controller.voiceAvailable,
            controller.editToolsOpen,
        ) {
            TypewriterLayouts.buildRows(
                layer = controller.layer,
                shift = controller.shiftState,
                includeNumberRow = showNumberRow,
                imeOptions = controller.imeOptions,
                multiline = controller.multiline,
                voiceAvailable = controller.voiceAvailable,
                editToolsOpen = controller.editToolsOpen,
            )
        }
        val rows = remember(baseRows, controller.editToolsOpen) {
            if (controller.editToolsOpen) listOf(TypewriterLayouts.buildEditToolRow()) + baseRows else baseRows
        }
        SideEffect { controller.currentRows = rows }

        val mechanicalHeaderHeight = when (presentation) {
            TypewriterPresentation.FULL_MECHANICAL -> {
                if (onSecondaryDisplay) (availH * 0.34f).coerceIn(104f, 162f)
                else (availH * 0.25f).coerceIn(88f, 134f)
            }
            TypewriterPresentation.COMPACT -> 44f
            TypewriterPresentation.KEYS_ONLY, TypewriterPresentation.AUTO -> 0f
        }
        val keyHeight = computeKeyHeight(
            rowCount = rows.size,
            availableHeightDp = availH,
            mechanicalHeaderHeightDp = mechanicalHeaderHeight,
            presentation = presentation,
            onSecondaryDisplay = onSecondaryDisplay,
            sizeScale = cfg.size.scaleFactor,
        )

        val housingShape = if (onSecondaryDisplay) {
            RoundedCornerShape(0.dp)
        } else {
            RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
        }
        Column(
            Modifier
                .then(if (onSecondaryDisplay) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                .clip(housingShape)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            TypewriterPalette.EnamelLight,
                            TypewriterPalette.EnamelMid,
                            TypewriterPalette.EnamelDark,
                        ),
                    ),
                )
                .border(
                    width = 1.5.dp,
                    color = TypewriterPalette.BrassBright.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                )
                .then(if (!onSecondaryDisplay) Modifier.navigationBarsPadding() else Modifier)
                .padding(horizontal = if (availW < 460f) 4.dp else 8.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            when (presentation) {
                TypewriterPresentation.FULL_MECHANICAL -> {
                    FullMechanicalAssembly(
                        controller = controller,
                        animationsAllowed = animationsAllowed,
                        heightDp = mechanicalHeaderHeight,
                    )
                }
                TypewriterPresentation.COMPACT -> {
                    CompactMechanicalStrip(
                        controller = controller,
                        animationsAllowed = animationsAllowed,
                    )
                }
                TypewriterPresentation.KEYS_ONLY, TypewriterPresentation.AUTO -> Unit
            }

            // Recessed dark enamel keybed well so key stems & ivory circular keycaps pop cleanly
            val rowGap = if (availH < 340f) 4.dp else 6.dp
            val colGap = when {
                availW >= 620f -> 7.dp
                availW >= 420f -> 5.dp
                else -> 3.dp
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(if (onSecondaryDisplay) Modifier.weight(1f) else Modifier)
                    .clip(RoundedCornerShape(10.dp))
                    .background(TypewriterPalette.KeybedWell.copy(alpha = 0.90f))
                    .border(1.dp, Color.Black.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .padding(horizontal = if (availW < 460f) 4.dp else 8.dp, vertical = 6.dp),
                verticalArrangement = if (onSecondaryDisplay) Arrangement.SpaceEvenly else Arrangement.spacedBy(rowGap),
            ) {
                rows.forEachIndexed { rowIdx, rowKeys ->
                    val stagger = if (rowKeys.size == 9 && rowKeys.first().style == TypewriterKeyStyle.ROUND) {
                        if (availW >= 620f) 24.dp else 14.dp
                    } else 0.dp
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = stagger),
                        horizontalArrangement = Arrangement.spacedBy(colGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        rowKeys.forEachIndexed { colIdx, spec ->
                            val isFocused = controller.controllerFocusActive &&
                                controller.focusRow == rowIdx &&
                                controller.focusCol == colIdx
                            val isPressed = controller.pressedKeyId == spec.id
                            TypewriterKeyCap(
                                spec = spec,
                                focused = isFocused,
                                externallyPressed = isPressed,
                                keyHeight = keyHeight,
                                narrowPortrait = availW < 420f,
                                repeatEnabled = cfg.keyRepeatEnabled && spec.repeatable,
                                animationsAllowed = animationsAllowed,
                                sessionIdProvider = { controller.activeSessionId },
                                onPress = { view -> controller.pressKey(spec, view) },
                                modifier = Modifier.weight(spec.weight),
                            )
                        }
                    }
                }
            }

            // Compact controller legend & quick Android IME badge on roomy screens
            if (availH >= 310f || onSecondaryDisplay) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    BasicText(
                        text = "D-Pad Keys · A Type · X Backspace · Y Space · L1 Shift · R1 Go · B Close",
                        style = TextStyle(
                            color = TypewriterPalette.PaperCream.copy(alpha = 0.80f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        maxLines = 1,
                    )
                    Spacer(Modifier.weight(0.1f))
                }
            }
        }
    }
}

private fun computeKeyHeight(
    rowCount: Int,
    availableHeightDp: Float,
    mechanicalHeaderHeightDp: Float,
    presentation: TypewriterPresentation,
    onSecondaryDisplay: Boolean,
    sizeScale: Float,
): Dp {
    // On single-screen FULL_MECHANICAL, allow the typewriter to rise cleanly up to just below the Search Bar (~76% of screen height).
    // On dual-screen secondary display, use the full lower deck height with zero dead space below the keys.
    val totalTargetHeight = when {
        onSecondaryDisplay -> availableHeightDp
        presentation == TypewriterPresentation.FULL_MECHANICAL -> (availableHeightDp * 0.76f).coerceAtLeast(248f)
        presentation == TypewriterPresentation.COMPACT -> availableHeightDp * 0.56f
        else -> availableHeightDp * 0.50f
    }
    val chromeAllowance = mechanicalHeaderHeightDp + 34f + (rowCount * 6f)
    val budget = (totalTargetHeight - chromeAllowance).coerceAtLeast(rowCount * 38f)
    val raw = (budget / rowCount.coerceAtLeast(1)) * sizeScale
    return raw.coerceIn(38f, 58f).dp
}

/**
 * Single vintage mechanical keycap with a generous invisible rectangular touch target around
 * circular ivory keycaps, physical press depression, champagne-gold focus halo, and optional repeat.
 */
@Composable
private fun TypewriterKeyCap(
    spec: TypewriterKeySpec,
    focused: Boolean,
    externallyPressed: Boolean,
    keyHeight: Dp,
    narrowPortrait: Boolean,
    repeatEnabled: Boolean,
    animationsAllowed: Boolean,
    sessionIdProvider: () -> Long,
    onPress: (android.view.View) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val latestOnPress by rememberUpdatedState(onPress)
    val latestSessionIdProvider by rememberUpdatedState(sessionIdProvider)
    var touchPressed by remember { mutableStateOf(false) }
    val pressed = touchPressed || externallyPressed

    val normalPath = spritePathFor(spec.style, focused = false, pressed = false)
    val focusedPath = spritePathFor(spec.style, focused = true, pressed = false)
    val pressedPath = spritePathFor(spec.style, focused = false, pressed = true)

    val normalBmp = rememberTypewriterSprite(normalPath)
    val focusedBmp = rememberTypewriterSprite(focusedPath)
    val pressedBmp = rememberTypewriterSprite(pressedPath)

    val activeBmp = when {
        pressed && pressedBmp != null -> pressedBmp
        (focused || spec.activeHighlight) && focusedBmp != null -> focusedBmp
        else -> normalBmp
    }
    val depressionDp = if (pressed && animationsAllowed) 2.5.dp else 0.dp
    // Exact optical vertical center of each WebP keycap's top ivory face (measured from sprite RGBA bounds:
    // round keycap ivory face sits at 37.9% down because of the 3D lower stem/shadow, space at 43.3%, wide at 45%).
    val labelOpticalOffsetY = when (spec.style) {
        TypewriterKeyStyle.ROUND -> -(keyHeight * 0.12f)
        TypewriterKeyStyle.SPACE -> -(keyHeight * 0.06f)
        else -> -(keyHeight * 0.05f)
    }
    val labelColor = when (spec.style) {
        TypewriterKeyStyle.SEARCH, TypewriterKeyStyle.UTILITY -> TypewriterPalette.PaperCream
        else -> TypewriterPalette.InkCharcoal
    }
    val fontSize = when {
        spec.label.length >= 6 -> if (narrowPortrait) 9.sp else 11.sp
        spec.label.length >= 4 -> if (narrowPortrait) 10.sp else 12.sp
        spec.label.length >= 2 -> if (narrowPortrait) 11.5.sp else 13.sp
        else -> (keyHeight.value * 0.40f).coerceIn(15f, 22f).sp
    }

    // Fat-finger friendly key cell with a 1 dp inner edge gutter so brushing between caps never hits two keys at once.
    val spokenDesc = spec.descriptionRes?.let { stringResource(it) } ?: spec.label
    Box(
        modifier
            .height(keyHeight)
            .padding(horizontal = 1.dp)
            .semantics {
                role = Role.Button
                contentDescription = spokenDesc
                onClick(label = spokenDesc) {
                    latestOnPress(view)
                    true
                }
            }
            .pointerInput(spec.id, spec.action, repeatEnabled) {
                detectTapGestures(
                    onPress = {
                        touchPressed = true
                        val pressSessionId = latestSessionIdProvider()
                        latestOnPress(view)
                        val repeatJob = if (repeatEnabled) {
                            scope.launch {
                                delay(360L)
                                while (touchPressed && latestSessionIdProvider() == pressSessionId) {
                                    latestOnPress(view)
                                    delay(65L)
                                }
                            }
                        } else null
                        try {
                            tryAwaitRelease()
                        } finally {
                            repeatJob?.cancel()
                            touchPressed = false
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        // Subtle dark mechanical key stem beneath circular keycaps
        if (spec.style == TypewriterKeyStyle.ROUND) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .height(8.dp)
                    .fillMaxWidth(0.24f)
                    .background(Color(0xFF0A0F0F), RoundedCornerShape(2.dp)),
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .offset(y = depressionDp),
            contentAlignment = Alignment.Center,
        ) {
            if (activeBmp != null) {
                Image(
                    bitmap = activeBmp,
                    contentDescription = null,
                    contentScale = if (spec.style == TypewriterKeyStyle.ROUND) ContentScale.Fit else ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize().padding(vertical = 1.dp),
                )
            } else {
                ProceduralKeyCapFallback(
                    style = spec.style,
                    focused = focused || spec.activeHighlight,
                    pressed = pressed,
                )
            }
            BasicText(
                text = spec.label,
                style = TextStyle(
                    color = labelColor,
                    fontSize = fontSize,
                    fontWeight = FontWeight.Bold,
                    fontFamily = if (spec.style == TypewriterKeyStyle.ROUND) FontFamily.Serif else FontFamily.SansSerif,
                ),
                maxLines = 1,
                modifier = Modifier.offset(y = labelOpticalOffsetY),
            )
        }
    }
}

@Composable
private fun ProceduralKeyCapFallback(
    style: TypewriterKeyStyle,
    focused: Boolean,
    pressed: Boolean,
) {
    val shape = if (style == TypewriterKeyStyle.ROUND) CircleShape else RoundedCornerShape(8.dp)
    val fill = when (style) {
        TypewriterKeyStyle.SEARCH -> Color(0xFF2D6A54)
        TypewriterKeyStyle.UTILITY -> Color(0xFF25282A)
        else -> if (pressed) TypewriterPalette.IvoryPressed else TypewriterPalette.IvoryLight
    }
    val edge = if (focused) TypewriterPalette.FocusGold else TypewriterPalette.BrassDeep
    Box(
        Modifier
            .fillMaxSize()
            .padding(2.dp)
            .clip(shape)
            .background(fill, shape)
            .border(if (focused) 2.dp else 1.2.dp, edge, shape),
    )
}

private fun spritePathFor(style: TypewriterKeyStyle, focused: Boolean, pressed: Boolean): String = when (style) {
    TypewriterKeyStyle.ROUND -> when {
        pressed -> TypewriterAssetKeys.ROUND_PRESSED
        focused -> TypewriterAssetKeys.ROUND_FOCUSED
        else -> TypewriterAssetKeys.ROUND_NORMAL
    }
    TypewriterKeyStyle.NARROW -> when {
        pressed -> TypewriterAssetKeys.NARROW_PRESSED
        focused -> TypewriterAssetKeys.NARROW_FOCUSED
        else -> TypewriterAssetKeys.NARROW_NORMAL
    }
    TypewriterKeyStyle.WIDE -> when {
        pressed -> TypewriterAssetKeys.WIDE_PRESSED
        focused -> TypewriterAssetKeys.WIDE_FOCUSED
        else -> TypewriterAssetKeys.WIDE_NORMAL
    }
    TypewriterKeyStyle.SEARCH -> when {
        pressed -> TypewriterAssetKeys.SEARCH_PRESSED
        focused -> TypewriterAssetKeys.SEARCH_FOCUSED
        else -> TypewriterAssetKeys.SEARCH_NORMAL
    }
    TypewriterKeyStyle.SPACE -> when {
        pressed -> TypewriterAssetKeys.SPACE_PRESSED
        focused -> TypewriterAssetKeys.SPACE_FOCUSED
        else -> TypewriterAssetKeys.SPACE_NORMAL
    }
    TypewriterKeyStyle.UTILITY -> when {
        pressed -> TypewriterAssetKeys.UTILITY_PRESSED
        focused -> TypewriterAssetKeys.UTILITY_FOCUSED
        else -> TypewriterAssetKeys.UTILITY_NORMAL
    }
}
