/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.fontFamily
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.keyboardField
import com.goldenageretro.launcher.keyboardHost
import com.goldenageretro.launcher.rememberKeyboardOnRequest
import com.goldenageretro.security.gamestream.GameStreamPairing
import com.goldenageretro.security.gamestream.GameStreamPairingResult
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.TypeRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where pairing with a typed address stands. */
private sealed interface PairStep {
    data object Idle : PairStep
    data object Checking : PairStep
    data class Waiting(val pin: String) : PairStep
}

/**
 * Your PC through Sunshine, in PC and Steam (IMP-30.04, baseline 646). The person types the PC's address and presses
 * Pair; Goldenage shows a four-digit PIN for them to type in Sunshine's own page on the PC, and keeps the PC only when
 * pairing verifies (INV-550). A paired PC's games come in with Find games and start from Moonlight, as its shortcuts
 * do. Pairing starts only from a press; nothing is contacted but the address typed here (INV-549).
 */
@Composable
internal fun GameStreamSection(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf("") }
    var step by remember { mutableStateOf<PairStep>(PairStep.Idle) }
    var status by remember { mutableStateOf<String?>(null) }
    var hosts by remember { mutableStateOf<List<GameStreamHost>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    val res = context.resources
    LaunchedEffect(refresh) {
        hosts = withContext(Dispatchers.IO) { GameStreamHosts.all(context) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Copy(stringResource(R.string.gamestream_title), theme, MetricRole.HEAD)
        Copy(stringResource(R.string.gamestream_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
        hosts.forEach { host ->
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Copy(host.name, theme, MetricRole.BODY)
                Action(stringResource(R.string.gamestream_find_games), theme, compact = true, primary = true) {
                    status = res.getString(R.string.gamestream_finding, host.name)
                    scope.launch {
                        status = when (val read = withContext(Dispatchers.IO) { GameStreamHosts.refresh(context, host) }) {
                            is GameStreamGames.Read -> res.getQuantityString(R.plurals.gamestream_found, read.titles,
                                read.titles, host.name)
                            GameStreamGames.NotKept -> res.getString(R.string.gamestream_games_not_kept, host.name)
                            GameStreamGames.Unreachable -> res.getString(R.string.gamestream_unreachable, host.name)
                            GameStreamGames.Refused -> res.getString(R.string.gamestream_list_refused, host.name)
                        }
                    }
                }
                Action(stringResource(R.string.gamestream_forget), theme, compact = true) {
                    scope.launch {
                        status = when (withContext(Dispatchers.IO) { GameStreamHosts.forget(context, host) }) {
                            GameStreamHosts.Forgetting.FORGOTTEN ->
                                res.getString(R.string.gamestream_forgotten, host.name)
                            GameStreamHosts.Forgetting.CHANGED -> res.getString(R.string.gamestream_changed, host.name)
                            GameStreamHosts.Forgetting.NOT_SAVED -> res.getString(R.string.gamestream_not_saved)
                            GameStreamHosts.Forgetting.UNCONFIRMED ->
                                res.getString(R.string.gamestream_forget_unconfirmed, host.name)
                        }
                        refresh++
                    }
                }
            }
        }
        when (val now = step) {
            PairStep.Idle -> {
                AddressField(theme, draft) { draft = it }
                Action(stringResource(R.string.gamestream_pair), theme, Modifier.fillMaxWidth(), primary = true) {
                    val addressDraft = draft.trim()
                    step = PairStep.Checking
                    status = null
                    scope.launch {
                        val checked = withContext(Dispatchers.IO) { GameStreamHosts.check(addressDraft) }
                        if (checked !is GameStreamCheck.Ready) {
                            status = res.getString(when (checked) {
                                GameStreamCheck.NotAnAddress -> R.string.gamestream_not_address
                                GameStreamCheck.NotPrivate -> R.string.gamestream_not_private
                                GameStreamCheck.NoHost -> R.string.gamestream_no_host
                                else -> R.string.gamestream_too_old
                            })
                            step = PairStep.Idle
                            return@launch
                        }
                        // A host that could not be kept here is never paired.
                        val address = checked.address.hostAddress.orEmpty()
                        val room = withContext(Dispatchers.IO) { GameStreamHosts.room(context, address) }
                        if (room != GameStreamHosts.Room.OPEN) {
                            status = res.getString(if (room == GameStreamHosts.Room.FULL) R.string.gamestream_full
                                else R.string.gamestream_list_unreadable)
                            step = PairStep.Idle
                            return@launch
                        }
                        val pin = GameStreamPairing.newPin()
                        step = PairStep.Waiting(pin)
                        val result = withContext(Dispatchers.IO) { GameStreamHosts.pair(context, checked, pin) }
                        status = when (result) {
                            is GameStreamPairingResult.Paired -> res.getString(R.string.gamestream_paired,
                                checked.name ?: addressDraft)
                            GameStreamPairingResult.WrongPin -> res.getString(R.string.gamestream_wrong_pin)
                            GameStreamPairingResult.AlreadyPairing -> res.getString(R.string.gamestream_busy)
                            GameStreamPairingResult.BadSignature -> res.getString(R.string.gamestream_bad_signature)
                            is GameStreamPairingResult.Failed -> res.getString(R.string.gamestream_failed)
                            GameStreamPairingResult.Unconfirmed -> res.getString(R.string.gamestream_unconfirmed)
                        }
                        step = PairStep.Idle
                        refresh++
                    }
                }
            }
            PairStep.Checking -> Copy(stringResource(R.string.gamestream_checking), theme, MetricRole.CAPTION, ColorRole.MUTED)
            is PairStep.Waiting -> {
                Copy(stringResource(R.string.gamestream_pin_label), theme, MetricRole.CAPTION, ColorRole.MUTED)
                Copy(now.pin, theme, MetricRole.TITLE, ColorRole.ACCENT)
                Copy(stringResource(R.string.gamestream_pin_help), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
        }
        status?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
    }
}

/** The PC's address: A, the D-pad centre or a touch opens the keyboard; focus alone never does (INV-307). */
@Composable
private fun AddressField(theme: Theme, draft: String, onEdit: (String) -> Unit) {
    val entry = rememberKeyboardOnRequest()
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(theme.metric(MetricRole.CORNER).dp)
    val body = theme.typography(TypeRole.BODY)
    val name = stringResource(R.string.gamestream_address_label)
    Box(Modifier.fillMaxWidth().defaultMinSize(minHeight = theme.metric(MetricRole.ACTION).dp)
        .background(theme.ink(ColorRole.INSET), shape)
        .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(if (focused || entry.typing) ColorRole.FOCUS else ColorRole.SURFACE), shape)
        .onFocusChanged { focused = it.isFocused }
        .keyboardHost(entry).padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
        if (draft.isEmpty()) Copy(stringResource(R.string.gamestream_address_hint), theme, color = ColorRole.MUTED)
        BasicTextField(draft, { onEdit(it.take(45)) }, Modifier.fillMaxWidth().keyboardField(entry)
            .semantics { contentDescription = name },
            textStyle = TextStyle(color = theme.ink(ColorRole.TEXT), fontSize = theme.metric(MetricRole.BODY).sp,
                fontFamily = fontFamily(body), fontWeight = FontWeight(body.weight)),
            cursorBrush = SolidColor(theme.ink(ColorRole.FOCUS)), singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }))
    }
}
