/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.keys.RaResult
import com.goldenageretro.launcher.keys.UserKeyLogin
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a key dialog last said. */
private enum class KeyStatus { Idle, Checking, Kept, WrongKey, BadEntry, Unavailable, StoreUnavailable, Forgotten }

/**
 * Artwork actions are available only for keys already accepted and readable from the vault.
 * Observing a key for presentation does not dispatch a provider request.
 */
@Composable
internal fun rememberEligibleArtworkKeys(active: Boolean): List<KeyedArt> {
    if (!active) return emptyList()
    val context = LocalContext.current.applicationContext
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val arrived by com.goldenageretro.launcher.transfer.AccountArrivals.revision.collectAsState()
    var eligible by remember(context, lifecycle, arrived) { mutableStateOf(emptyList<KeyedArt>()) }
    LaunchedEffect(context, lifecycle, arrived) {
        if (lifecycle.isAtLeast(Lifecycle.State.RESUMED)) {
            eligible = KeyedArt.ALL.filter { source ->
                (source.login(context).observe() as? CredentialResult.Success)?.value?.signedIn == true
            }
        }
    }
    return eligible
}

@Composable
internal fun ArtworkKeySettings(theme: Theme, onClose: () -> Unit) {
    val eligible = rememberEligibleArtworkKeys(true)
    var keyFor by remember { mutableStateOf<KeyedArt?>(null) }
    keyFor?.let { art -> KeyedArtKeyDialog(theme, art) { keyFor = null } }
    if (keyFor == null) Dialog(onDismissRequest = onClose) {
        Panel(theme) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Copy(stringResource(R.string.keyed1086_title), theme, MetricRole.HEAD, ColorRole.ACCENT)
                Copy(stringResource(R.string.keyed1086_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
                for (art in KeyedArt.ALL) {
                    Copy(stringResource(art.name), theme, MetricRole.BODY, ColorRole.ACCENT)
                    Copy(stringResource(if (art in eligible) R.string.keyed1086_has_key else R.string.keyed1086_no_key),
                        theme, MetricRole.CAPTION, ColorRole.MUTED)
                    Action(stringResource(R.string.keyed1086_your_key), theme, compact = true) { keyFor = art }
                }
                Action(stringResource(R.string.keyed1086_close), theme, compact = true) { onClose() }
            }
        }
    }
}

/**
 * The person's own key for [art], asked for where it is used: typed into a hidden field, checked with the source, and
 * kept only encrypted on this device once it is accepted (INV-49, INV-113, INV-706). Forget the key removes it.
 */
@Composable
internal fun KeyedArtKeyDialog(theme: Theme, art: KeyedArt, onClose: (Boolean) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val login = remember(art) { art.login(context) }
    var observed by remember { mutableStateOf<UserKeyLogin.Observed?>(null) }
    var account by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var formRev by remember { mutableStateOf(0L) }
    // Checking until the vault answers, so a press before then is never silently dropped.
    var status by remember { mutableStateOf(KeyStatus.Checking) }
    LaunchedEffect(login) {
        val read = login.observe()
        if (read is CredentialResult.Success) { observed = read.value; status = KeyStatus.Idle } else status = KeyStatus.StoreUnavailable
    }
    val kept = observed?.signedIn == true
    fun keep() {
        if (status == KeyStatus.Checking) return
        val expected = observed ?: return
        val typedAccount = account.trim()
        val typed = key.trim()
        if (!art.validEntry(typedAccount, typed)) { status = KeyStatus.BadEntry; return }
        val ticket = formRev
        status = KeyStatus.Checking
        scope.launch {
            val checked = withContext(Dispatchers.IO) { art.check(AppProviderPauses.client(context), typedAccount, typed) }
            val nextStatus = when (checked) {
                is RaResult.Ok -> if (login.save(expected, typedAccount.ifEmpty { context.getString(art.name) }, typed)
                    is CredentialResult.Success) {
                    if (ticket == formRev) key = ""
                    com.goldenageretro.launcher.transfer.AccountArrivals.arrived()
                    (login.observe() as? CredentialResult.Success)?.value?.let { observed = it }
                    KeyStatus.Kept
                } else KeyStatus.StoreUnavailable
                RaResult.WrongKey -> KeyStatus.WrongKey
                RaResult.Unavailable -> KeyStatus.Unavailable
            }
            if (ticket == formRev) status = nextStatus else if (status == KeyStatus.Checking) status = KeyStatus.Idle
        }
    }
    fun forget() {
        if (status == KeyStatus.Checking) return
        val expected = observed ?: return
        val ticket = ++formRev
        status = KeyStatus.Checking
        art.forgetKey()
        scope.launch {
            val result = login.forget(expected)
            if (result is CredentialResult.Success) com.goldenageretro.launcher.transfer.AccountArrivals.arrived()
            (login.observe() as? CredentialResult.Success)?.value?.let { observed = it }
            if (ticket == formRev) {
                status = if (result is CredentialResult.Success) KeyStatus.Forgotten else KeyStatus.StoreUnavailable
            } else if (status == KeyStatus.Checking) {
                status = KeyStatus.Idle
            }
        }
    }
    val name = stringResource(art.name)
    Dialog(onDismissRequest = { onClose(kept) }) {
        com.goldenageretro.launcher.typewriter.TypewriterDialogHost {
        Panel(theme) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Copy(stringResource(R.string.keyed1086_key_title, name), theme, MetricRole.HEAD, ColorRole.ACCENT)
                Copy(stringResource(art.about), theme, MetricRole.CAPTION, ColorRole.MUTED)
                art.accountLabel?.let { label ->
                    SignInField(theme, stringResource(label), account, secret = false) {
                        if (status != KeyStatus.Checking) {
                            if (it != account) { account = it; key = ""; formRev++; if (status != KeyStatus.Idle) status = KeyStatus.Idle }
                        }
                    }
                }
                SignInField(theme, if (kept) stringResource(R.string.keyed1086_key_kept) else stringResource(art.keyLabel), key,
                    secret = true) {
                    if (status != KeyStatus.Checking) {
                        key = it; formRev++; if (status != KeyStatus.Idle) status = KeyStatus.Idle
                    }
                }
                Copy(when (status) {
                    KeyStatus.Idle -> stringResource(if (kept) R.string.keyed1086_has_key else R.string.keyed1086_no_key)
                    KeyStatus.Checking -> stringResource(R.string.scraper_checking)
                    KeyStatus.Kept -> stringResource(R.string.keyed1086_kept, name)
                    KeyStatus.WrongKey -> stringResource(R.string.keyed1086_wrong, name)
                    KeyStatus.BadEntry -> stringResource(R.string.keyed1086_bad_entry, name)
                    KeyStatus.Unavailable -> stringResource(R.string.keyed1086_unavailable, name)
                    KeyStatus.StoreUnavailable -> stringResource(R.string.scraper_credentials_unavailable)
                    KeyStatus.Forgotten -> stringResource(R.string.keyed1086_forgotten)
                }, theme, MetricRole.CAPTION, ColorRole.ACCENT)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Action(stringResource(R.string.keyed1086_keep), theme, primary = true) { keep() }
                    if (kept) Action(stringResource(R.string.keyed1086_forget), theme) { forget() }
                    Action(stringResource(R.string.keyed1086_close), theme) { onClose(kept) }
                }
            }
        }
        }
    }
}
