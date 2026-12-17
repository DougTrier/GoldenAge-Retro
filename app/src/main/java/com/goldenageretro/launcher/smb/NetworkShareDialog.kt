/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.InsetRow
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.StorageDialogInput
import com.goldenageretro.launcher.WrapRow
import com.goldenageretro.launcher.fadeWhenMoreBelow
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.launcher.themedSurface
import com.goldenageretro.launcher.tight
import com.goldenageretro.persistence.StorageBrowserFolder
import com.goldenageretro.persistence.StorageFolderBrowser
import com.goldenageretro.persistence.StorageSourceKind
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The handheld's own route to a network share (IMP-31.05): the shares already added, a folder on one to add to the
 * library, or a share typed in here. A folder is chosen through [choose], the same admission the folder picker's
 * result goes through, so a share's folder is kept, scanned and listed like any other.
 */
private data class ShareStatusMessage(val text: String, val color: ColorRole)

@Composable
internal fun NetworkShareDialog(theme: Theme, browser: StorageFolderBrowser, choose: suspend (Intent) -> Boolean,
    close: () -> Unit) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val shares = remember(context) { SmbShares.get(context) }
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var path by remember { mutableStateOf<List<StorageBrowserFolder>>(emptyList()) }
    var rows by remember { mutableStateOf<List<StorageBrowserFolder>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<ShareStatusMessage?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val first = remember { FocusRequester() }
    val current = path.lastOrNull()
    LaunchedEffect(path, revision, adding) {
        if (adding) return@LaunchedEffect
        loaded = false; failed = false; rows = emptyList()
        try {
            rows = if (current == null) browser.locations().filter { it.sourceKind == StorageSourceKind.NetworkShare }
                else browser.children(current).folders
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        loaded = true
        runCatching { first.requestFocus() }
    }
    Dialog(onDismissRequest = { if (!busy) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        StorageDialogInput()
        com.goldenageretro.launcher.typewriter.TypewriterDialogHost {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(theme.metric(MetricRole.PADDING).dp).themedSurface(theme)
            .padding(theme.metric(MetricRole.GAP).dp).testTag(TAG), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            if (adding) {
                AddShareForm(theme, shares, first, onDone = { added ->
                    adding = false
                    // Browse opens the server it signed in to at once: its shares, then their folders (Doug, 2026-11-05:
                    // "I picture entering in IP address, Username, Password then "Browse" so you can find the share
                    // folder you want").
                    if (added != null) scope.launch {
                        val root = com.goldenageretro.persistence.NetworkShares.rootId(added.share.id)
                        val row = try { browser.locations().firstOrNull { it.document == root } }
                            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
                        if (row != null) { message = null; path = listOf(row) } else revision++
                    } else revision++
                })
                return@Column
            }
            Copy(current?.name ?: stringResource(R.string.smb_title), theme, size = MetricRole.HEAD)
            if (current == null) Copy(stringResource(R.string.smb_note), theme, size = MetricRole.CAPTION, color = ColorRole.MUTED)
            WrapRow(theme.tight(), theme.tight(), Modifier.fillMaxWidth()) {
                Action(stringResource(if (current == null) R.string.smb_close else R.string.smb_back), theme,
                    Modifier.focusRequester(first)) { if (!busy) { if (current == null) close() else { path = path.dropLast(1); message = null } } }
                if (current == null) Action(stringResource(R.string.smb_add), theme) { message = null; adding = true }
                if (current != null && loaded && !failed) Action(stringResource(R.string.storage_choose), theme, primary = true) {
                    if (!busy) {
                        busy = true
                        scope.launch {
                            try {
                                val selected = browser.selection(current)
                                val shareId = com.goldenageretro.persistence.NetworkShares.parse(current.document)?.first
                                val accepted = if (selected != null && shareId != null) {
                                    // Serialize Game Library folder registration with SMB share retirement (INV-5D-03).
                                    shares.withShareOwnershipLock {
                                        if (shares.presence(shareId) != SmbShares.SharePresence.PRESENT) false
                                        else choose(selected)
                                    }
                                } else {
                                    selected != null && choose(selected)
                                }
                                if (accepted) close()
                                else message = ShareStatusMessage(
                                    resources.getString(R.string.storage_unavailable), ColorRole.ACCENT,
                                )
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) {
                                message = ShareStatusMessage(
                                    resources.getString(R.string.storage_unavailable), ColorRole.ACCENT,
                                )
                            }
                            finally { busy = false }
                        }
                    }
                }
                if (current != null && path.size == 1) Action(stringResource(R.string.smb_forget), theme) {
                    if (!busy) {
                        busy = true
                        val share = com.goldenageretro.persistence.NetworkShares.parse(current.document)?.first
                        scope.launch {
                            try {
                                val gateResult = if (share != null) {
                                    // Serialize manual Forget with both Hop profile ownership and Game Library folder registration (INV-5D-03).
                                    shares.withShareOwnershipLock {
                                        com.goldenageretro.launcher.hop.HopNetworkLibraryManager.shared(context)
                                            .withVerifiedShareUnusedByHop(share) {
                                                val expectedAuthority = "${context.packageName}.ownedfolders"
                                                val gameFolders = com.goldenageretro.persistence.LibraryFolderSelection.open(context).foldersStrict()
                                                val usedByGames = gameFolders == null || gameFolders.any { folder ->
                                                    SmbShares.isTreeLocationOwnedByShare(
                                                        location = folder.location,
                                                        shareId = share,
                                                        expectedAuthority = expectedAuthority,
                                                    )
                                                }
                                                if (usedByGames) SmbShares.Forgetting.NOT_FORGOTTEN
                                                else shares.forgetting(share)
                                            }
                                    }
                                } else {
                                    com.goldenageretro.launcher.hop.HopShareOwnershipGateResult.Allowed(
                                        SmbShares.Forgetting.NOT_FORGOTTEN,
                                    )
                                }
                                when (gateResult) {
                                    is com.goldenageretro.launcher.hop.HopShareOwnershipGateResult.BlockedInUse -> {
                                        message = ShareStatusMessage(
                                            "Used by The Hop Network Music (${gateResult.profileNames.joinToString(", ")}) — remove it in The Hop Network Libraries first.",
                                            ColorRole.ACCENT,
                                        )
                                        return@launch
                                    }
                                    is com.goldenageretro.launcher.hop.HopShareOwnershipGateResult.BlockedUnreadable -> {
                                        message = ShareStatusMessage(
                                            gateResult.reason,
                                            ColorRole.ACCENT,
                                        )
                                        return@launch
                                    }
                                    is com.goldenageretro.launcher.hop.HopShareOwnershipGateResult.Allowed -> {
                                        val ended = gateResult.value
                                        message = when (ended) {
                                            SmbShares.Forgetting.FORGOTTEN -> ShareStatusMessage(
                                                resources.getString(R.string.smb_forgotten, current.name), ColorRole.MUTED,
                                            )
                                            SmbShares.Forgetting.UNCONFIRMED -> ShareStatusMessage(
                                                resources.getString(R.string.smb_forget_unconfirmed, current.name),
                                                ColorRole.ACCENT,
                                            )
                                            SmbShares.Forgetting.NOT_FORGOTTEN -> ShareStatusMessage(
                                                resources.getString(R.string.smb_forget_failed), ColorRole.ACCENT,
                                            )
                                        }
                                        if (ended != SmbShares.Forgetting.NOT_FORGOTTEN) path = emptyList()
                                    }
                                }
                            } finally { busy = false }
                        }
                    }
                }
            }
            message?.let { (text, color) -> Copy(text, theme, size = MetricRole.CAPTION, color = color) }
            when {
                busy || !loaded -> Copy(stringResource(R.string.folder_status_loading), theme)
                failed -> Copy(stringResource(R.string.smb_unreadable), theme, color = ColorRole.ACCENT)
                rows.isEmpty() && current == null -> Copy(stringResource(R.string.smb_none), theme, color = ColorRole.MUTED)
                rows.isEmpty() -> Copy(stringResource(R.string.storage_empty), theme, color = ColorRole.MUTED)
            }
            val list = androidx.compose.foundation.lazy.rememberLazyListState()
            LazyColumn(Modifier.heightIn(max = (theme.metric(MetricRole.ACTION) * 5).dp).fadeWhenMoreBelow(list),
                state = list, verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                items(rows, key = { it.location + "\u0000" + it.document }) { folder ->
                    InsetRow(theme, onClick = if (!busy && path.size < 64) ({ path = path + folder; message = null }) else null) {
                        Copy(folder.name, theme)
                    }
                }
            }
        }
        }
    }
}

/** The share typed on the handheld: kept only after a real sign-in succeeds (INV-823). */
@Composable
private fun AddShareForm(theme: Theme, shares: SmbShares, first: FocusRequester, onDone: (SmbShares.Added?) -> Unit) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var formRev by remember { mutableStateOf(0L) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    fun browse() {
        if (busy) return
        val hostSnap = host
        val userSnap = user
        val domainSnap = domain
        val passwordSnap = password
        val ticket = formRev
        busy = true; problem = resources.getString(R.string.smb_checking)
        scope.launch {
            try {
                // The whole server: signed in and kept, then its shares are what Browse shows (INV-825). A server name
                // typed with a share or folder after it still goes straight there.
                shares.add(hostSnap, "", userSnap, domainSnap, passwordSnap).fold(
                    onSuccess = {
                        if (ticket == formRev) {
                            password = ""
                            onDone(it)
                        }
                    },
                    onFailure = { failure ->
                        if (ticket == formRev) {
                            problem = resources.getString(when ((failure as? SmbShares.Refused)?.refusal) {
                                SmbShares.Refusal.Entry -> R.string.smb_refused_entry
                                SmbShares.Refusal.SignIn -> R.string.smb_refused_signin
                                SmbShares.Refusal.NoShare -> R.string.smb_refused_share
                                SmbShares.Refusal.NoFolder -> R.string.smb_refused_folder
                                SmbShares.Refusal.NoEncryption -> R.string.smb_refused_encryption
                                SmbShares.Refusal.Unreachable -> R.string.smb_refused_unreachable
                                SmbShares.Refusal.NotLocal -> R.string.smb_refused_not_local
                                SmbShares.Refusal.Full -> R.string.smb_refused_full
                                SmbShares.Refusal.ListUnreadable -> R.string.smb_refused_list_unreadable
                                SmbShares.Refusal.DomainLeft -> R.string.smb_refused_domain_left
                                SmbShares.Refusal.KeyLeft -> R.string.smb_refused_key_left
                                SmbShares.Refusal.Unconfirmed -> R.string.smb_refused_unconfirmed
                                SmbShares.Refusal.PendingUnreadable -> R.string.smb_refused_pending
                                else -> R.string.smb_refused_vault
                            })
                        }
                    },
                )
            } finally { busy = false }
        }
    }
    // The title and both actions first, so they are never under the screen's edge (found on the Thor 2026-11-05: Add
    // share and Back were cut off below the fields, with nothing to scroll to).
    androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.tight()),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { Copy(stringResource(R.string.smb_add_title), theme, size = MetricRole.HEAD) }
        Action(stringResource(R.string.smb_back), theme, Modifier.focusRequester(first)) { if (!busy) onDone(null) }
        Action(stringResource(R.string.smb_browse), theme, primary = true) { browse() }
    }
    Copy(problem ?: stringResource(R.string.smb_browse_hint), theme, size = MetricRole.CAPTION,
        color = if (problem == null || busy) ColorRole.MUTED else ColorRole.ACCENT)
    val scroll = androidx.compose.foundation.rememberScrollState()
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Two boxes to a line where each keeps a readable width; one where the screen is narrow (INV-810).
        val pairs = maxWidth >= FORM_TWO_COLUMNS
        Column(Modifier.fillMaxWidth().heightIn(max = (theme.metric(MetricRole.ACTION) * FORM_VISIBLE_ROWS).dp)
            .fadeWhenMoreBelow(scroll).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(theme.tight())) {
            @Composable fun line(a: @Composable () -> Unit, b: (@Composable () -> Unit)?) {
                if (pairs && b != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(theme.tight())) {
                    androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { a() }
                    androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { b() }
                } else { a(); b?.invoke() }
            }
            line({ SignInField(theme, stringResource(R.string.smb_server), host, secret = false) {
                if (!busy) {
                    val next = it.take(1024)
                    if (next != host) { host = next; password = ""; problem = null; formRev++ }
                }
            } }, null)
            line({ SignInField(theme, stringResource(R.string.smb_user), user, secret = false) {
                if (!busy) {
                    val next = it.take(256)
                    if (next != user) { user = next; password = ""; problem = null; formRev++ }
                }
            } },
                { SignInField(theme, stringResource(R.string.smb_password), password, secret = true) {
                    if (!busy) { password = it.take(512); problem = null; formRev++ }
                } })
            line({ SignInField(theme, stringResource(R.string.smb_domain), domain, secret = false) {
                if (!busy) { domain = it.take(256); problem = null; formRev++ }
            } }, null)
        }
    }
}

private val FORM_TWO_COLUMNS = 640.dp
private const val FORM_VISIBLE_ROWS = 4

internal const val NETWORK_SHARE_DIALOG = "network-share-dialog"
private const val TAG = NETWORK_SHARE_DIALOG
