/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.StorageDialogInput
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.launcher.typewriter.TypewriterDialogHost
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.launch

private val NetPanelBg = Color(0xFF17120E)
private val NetCardBg = Color(0xFF231B14)
private val NetBorder = Color(0xFF6B5334)
private val NetGold = Color(0xFFE3C16F)
private val NetCream = Color(0xFFF3E6C8)
private val NetMuted = Color(0xFFA8967B)
private val NetGreen = Color(0xFF4AD27C)
private val NetAmber = Color(0xFFF0AD4E)
private val NetRed = Color(0xFFE26658)

private sealed interface NetDialogPage {
    data object Overview : NetDialogPage
    data class EditProfile(val profileId: String? = null) : NetDialogPage
    data class BrowseSaved(val profileId: String, val share: String, val subfolder: String) : NetDialogPage
}

/**
 * Unified Network Music Libraries dialog shared by BOTH Settings → The Hop → Network Libraries AND
 * The Hop's vintage hi-fi Network button (`INV-HOP-NET-008`).
 */
@Composable
internal fun HopNetworkLibraryDialog(
    theme: Theme,
    onClose: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val manager = remember(context) { HopNetworkLibraryManager.shared(context) }
    val profiles by manager.profilesFlow.collectAsState()
    val roots by manager.rootsFlow.collectAsState()
    val availability by manager.availabilityFlow.collectAsState()
    val progress by manager.scanProgressFlow.collectAsState()
    var page by remember { mutableStateOf<NetDialogPage>(NetDialogPage.Overview) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        com.goldenageretro.launcher.RegisterLocalCompanionInput()
        StorageDialogInput()
        TypewriterDialogHost {
            Box(
                Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .padding(14.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(NetPanelBg)
                    .border(1.5.dp, NetBorder, RoundedCornerShape(12.dp))
                    .padding(14.dp),
            ) {
                when (val cur = page) {
                    NetDialogPage.Overview -> NetworkOverviewBody(
                        theme = theme,
                        manager = manager,
                        profiles = profiles,
                        roots = roots,
                        availability = availability,
                        progress = progress,
                        statusBanner = statusBanner,
                        onStatus = { statusBanner = it },
                        onAddProfile = { statusBanner = null; page = NetDialogPage.EditProfile(null) },
                        onEditProfile = { statusBanner = null; page = NetDialogPage.EditProfile(it.id) },
                        onBrowseProfile = { prof ->
                            if (!prof.enabled) {
                                statusBanner = "Reconnect ${prof.displayName} before browsing folders."
                            } else {
                                statusBanner = null
                                page = NetDialogPage.BrowseSaved(prof.id, prof.boundShare, "")
                            }
                        },
                        onClose = onClose,
                    )
                    is NetDialogPage.EditProfile -> {
                        val liveExisting = cur.profileId?.let { id -> profiles.firstOrNull { it.id == id } }
                        if (cur.profileId != null && liveExisting == null) {
                            LaunchedEffect(cur.profileId) { page = NetDialogPage.Overview }
                        } else {
                            NetworkProfileFormBody(
                                theme = theme,
                                manager = manager,
                                existing = liveExisting,
                                onSaved = { msg ->
                                    statusBanner = msg
                                    page = NetDialogPage.Overview
                                },
                                onBack = { page = NetDialogPage.Overview },
                            )
                        }
                    }
                    is NetDialogPage.BrowseSaved -> {
                        val liveProfile = profiles.firstOrNull { it.id == cur.profileId }
                        if (liveProfile == null || !liveProfile.enabled) {
                            LaunchedEffect(cur.profileId, liveProfile?.enabled) { page = NetDialogPage.Overview }
                        } else {
                            NetworkBrowseSavedBody(
                                theme = theme,
                                manager = manager,
                                profile = liveProfile,
                                initialShare = cur.share,
                                initialSubfolder = cur.subfolder,
                                onFolderAdded = { msg ->
                                    statusBanner = msg
                                    page = NetDialogPage.Overview
                                },
                                onBack = { page = NetDialogPage.Overview },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NetworkOverviewBody(
    theme: Theme,
    manager: HopNetworkLibraryManager,
    profiles: List<HopNetworkProfile>,
    roots: List<HopNetworkFolderRoot>,
    availability: Map<String, HopLibraryAvailability>,
    progress: Map<String, HopNetworkScanProgress>,
    statusBanner: String?,
    onStatus: (String) -> Unit,
    onAddProfile: () -> Unit,
    onEditProfile: (HopNetworkProfile) -> Unit,
    onBrowseProfile: (HopNetworkProfile) -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(
            Modifier.fillMaxWidth(),
            itemVerticalAlignment = Alignment.CenterVertically,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f).widthIn(min = 200.dp)) {
                BasicText(
                    "THE HOP · NETWORK MUSIC LIBRARIES",
                    style = TextStyle(color = NetGold, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 15.sp),
                )
                BasicText(
                    "SMB 3.1.1 encrypted shares · Vault-protected credentials · Read-only streaming",
                    style = TextStyle(color = NetMuted, fontSize = 10.5.sp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("+ Add Server", theme, primary = true, compact = true, action = onAddProfile)
                Action("Close", theme, compact = true, action = onClose)
            }
        }
        statusBanner?.let { msg ->
            BasicText(msg, style = TextStyle(color = NetGreen, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold))
        }
        val profileIds = remember(profiles) { profiles.mapTo(HashSet()) { it.id } }
        val orphanRoots = remember(roots, profileIds) { roots.filter { it.profileId !in profileIds } }
        if (orphanRoots.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(NetCardBg)
                    .border(1.dp, NetGold, RoundedCornerShape(8.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BasicText(
                    "Orphaned Folder References (${orphanRoots.size}) — parent server was removed. Remove these references safely (remote files are untouched):",
                    style = TextStyle(color = NetGold, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold),
                )
                orphanRoots.forEach { orphan ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            "${orphan.displayName} (${orphan.share}/${orphan.subfolder})",
                            style = TextStyle(color = NetCream, fontSize = 11.sp),
                            modifier = Modifier.weight(1f),
                        )
                        Action("Remove", theme, compact = true) {
                            scope.launch {
                                when (val res = manager.removeFolderRoot(orphan.id)) {
                                    is HopNetworkOpResult.Ok -> onStatus("Removed orphaned folder reference '${orphan.displayName}'.")
                                    is HopNetworkOpResult.Failed -> onStatus(res.message)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (profiles.isEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(NetCardBg)
                    .border(1.dp, NetBorder.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                    .padding(14.dp),
            ) {
                BasicText(
                    "No network music servers saved yet. Tap '+ Add Server' (or use the Local Hub PC webpage) to connect your NAS, Windows share, or Samba server. Use a dedicated read-only account whenever possible.",
                    style = TextStyle(color = NetCream, fontSize = 12.sp, lineHeight = 17.sp),
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(profiles, key = { it.id }) { profile ->
                    val state = availability[profile.id] ?: if (profile.enabled) HopLibraryAvailability.UNKNOWN else HopLibraryAvailability.DISCONNECTED
                    val profileRoots = roots.filter { it.profileId == profile.id }
                    ProfileOverviewCard(
                        theme = theme,
                        profile = profile,
                        state = state,
                        roots = profileRoots,
                        progress = progress,
                        onAddFolder = { onBrowseProfile(profile) },
                        onEdit = { onEditProfile(profile) },
                        onToggleConnect = {
                            scope.launch {
                                if (profile.enabled) {
                                    when (val res = manager.disconnectProfile(profile.id)) {
                                        is HopNetworkOpResult.Ok -> onStatus("Disconnected ${profile.displayName} (cached albums kept).")
                                        is HopNetworkOpResult.Failed -> onStatus(res.message)
                                    }
                                } else {
                                    when (val res = manager.reconnectProfile(profile.id)) {
                                        is HopNetworkOpResult.Ok -> onStatus("Reconnected ${profile.displayName}.")
                                        is HopNetworkOpResult.Failed -> onStatus(res.message)
                                    }
                                }
                            }
                        },
                        onRemoveProfile = {
                            scope.launch {
                                when (val res = manager.removeProfile(profile.id, forgetCredentials = true)) {
                                    is HopNetworkOpResult.Ok -> onStatus(res.value.userMessage())
                                    is HopNetworkOpResult.Failed -> onStatus(res.message)
                                }
                            }
                        },
                        onToggleRoot = { root ->
                            scope.launch { manager.updateFolderRoot(root.id, enabled = !root.enabled) }
                        },
                        onToggleRecursive = { root ->
                            scope.launch { manager.updateFolderRoot(root.id, recursive = !root.recursive) }
                        },
                        onRescanRoot = { root ->
                            if (progress[root.id]?.running == true) {
                                manager.cancelScan(root.id)
                            } else {
                                when (manager.startRescanRoot(root.id)) {
                                    HopScanAdmission.ROOT_DISABLED -> onStatus("Enable '${root.displayName}' before scanning it.")
                                    HopScanAdmission.PROFILE_DISABLED -> onStatus("Reconnect '${profile.displayName}' before scanning.")
                                    else -> Unit
                                }
                            }
                        },
                        onRemoveRoot = { root ->
                            scope.launch {
                                when (val res = manager.removeFolderRoot(root.id)) {
                                    is HopNetworkOpResult.Ok -> onStatus("Removed folder '${root.displayName}' from library (physical files untouched).")
                                    is HopNetworkOpResult.Failed -> onStatus(res.message)
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileOverviewCard(
    theme: Theme,
    profile: HopNetworkProfile,
    state: HopLibraryAvailability,
    roots: List<HopNetworkFolderRoot>,
    progress: Map<String, HopNetworkScanProgress>,
    onAddFolder: () -> Unit,
    onEdit: () -> Unit,
    onToggleConnect: () -> Unit,
    onRemoveProfile: () -> Unit,
    onToggleRoot: (HopNetworkFolderRoot) -> Unit,
    onToggleRecursive: (HopNetworkFolderRoot) -> Unit,
    onRescanRoot: (HopNetworkFolderRoot) -> Unit,
    onRemoveRoot: (HopNetworkFolderRoot) -> Unit,
) {
    val (badgeText, badgeColor) = when (state) {
        HopLibraryAvailability.ONLINE -> "● ONLINE" to NetGreen
        HopLibraryAvailability.UNAVAILABLE -> "● UNAVAILABLE" to NetRed
        HopLibraryAvailability.DISCONNECTED -> "DISCONNECTED" to NetAmber
        HopLibraryAvailability.UNKNOWN -> "SAVED" to NetMuted
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(NetCardBg)
            .border(1.dp, NetBorder, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                BasicText(
                    "${profile.displayName}  ·  ${profile.sourceKind.label}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = NetGold, fontWeight = FontWeight.Bold, fontSize = 13.5.sp),
                )
                BasicText(
                    "${profile.serverLabel}  (${profile.user})",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = NetMuted, fontSize = 11.sp),
                )
            }
            BasicText(badgeText, style = TextStyle(color = badgeColor, fontWeight = FontWeight.ExtraBold, fontSize = 10.5.sp))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Action("+ Add Folders", theme, primary = true, compact = true, action = onAddFolder)
            Action(if (profile.enabled) "Disconnect" else "Reconnect", theme, compact = true, action = onToggleConnect)
            Action("Edit", theme, compact = true, action = onEdit)
            Action("Remove", theme, compact = true, action = onRemoveProfile)
        }
        if (roots.isEmpty()) {
            BasicText(
                "No music folders selected on this server yet. Tap '+ Add Folders' to browse shares without re-entering credentials.",
                style = TextStyle(color = NetMuted, fontSize = 11.sp),
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                roots.forEach { root ->
                    val prog = progress[root.id]
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color(0xFF14100C))
                            .border(1.dp, NetBorder.copy(alpha = 0.55f), RoundedCornerShape(7.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                BasicText(
                                    root.displayName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(color = if (root.enabled) NetCream else NetMuted, fontWeight = FontWeight.Bold, fontSize = 12.sp),
                                )
                                val partialSuffix = if (root.lastScanTruncated) " · PARTIAL (select narrower subfolders)" else ""
                                val detail = prog?.message?.takeIf { it.isNotBlank() }
                                    ?: "${root.uncPath(profile.host)} · ${root.trackCount} tracks (${root.albumCount} albums)$partialSuffix"
                                val isPartial = prog?.truncated == true || root.lastScanTruncated
                                BasicText(
                                    detail,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(color = if (isPartial) Color(0xFFE6A23C) else NetMuted, fontSize = 10.5.sp),
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Action(if (root.enabled) "Enabled" else "Disabled", theme, compact = true) { onToggleRoot(root) }
                            Action(if (root.recursive) "Recursive: On" else "Recursive: Off", theme, compact = true) { onToggleRecursive(root) }
                            Action(if (prog?.running == true) "Cancel Scan" else "Rescan", theme, compact = true) { onRescanRoot(root) }
                            Action("Remove Folder", theme, compact = true) { onRemoveRoot(root) }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NetworkProfileFormBody(
    theme: Theme,
    manager: HopNetworkLibraryManager,
    existing: HopNetworkProfile?,
    onSaved: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var displayName by remember { mutableStateOf(existing?.displayName.orEmpty()) }
    var host by remember { mutableStateOf(existing?.host.orEmpty()) }
    var share by remember { mutableStateOf(existing?.boundShare.orEmpty()) }
    var subfolder by remember { mutableStateOf("") }
    var user by remember { mutableStateOf(existing?.user.orEmpty()) }
    var domain by remember { mutableStateOf(existing?.domain.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(existing?.sourceKind ?: HopSourceKind.NAS) }
    var busy by remember { mutableStateOf(false) }
    var formRev by remember { mutableStateOf(0L) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackError by remember { mutableStateOf(false) }
    var browsedFolders by remember { mutableStateOf<List<String>?>(null) }
    var browsePath by remember { mutableStateOf<List<String>>(emptyList()) }

    fun runTest() {
        if (busy) return
        val ticket = formRev
        val hostSnap = host; val shareSnap = share; val subSnap = subfolder
        val userSnap = user; val domainSnap = domain; val passSnap = password
        busy = true; feedbackError = false; feedback = "Testing SMB 3.1.1 encrypted connection..."
        scope.launch {
            try {
                val res = manager.testConnection(hostSnap, shareSnap, subSnap, userSnap, domainSnap, passSnap)
                if (ticket == formRev) {
                    when (res) {
                        is HopNetworkOpResult.Ok -> { feedbackError = false; feedback = "Connected! Found ${res.value.size} entries." }
                        is HopNetworkOpResult.Failed -> { feedbackError = true; feedback = res.message }
                    }
                }
            } finally { busy = false }
        }
    }

    fun runBrowse() {
        if (busy) return
        val ticket = formRev
        val hostSnap = host; val shareSnap = share; val subSnap = subfolder
        val userSnap = user; val domainSnap = domain; val passSnap = password
        busy = true; feedbackError = false; feedback = "Browsing shares..."
        scope.launch {
            try {
                val parsed = HopNetworkPaths.parseInput(hostSnap, shareSnap, subSnap)
                val hostOnly = parsed?.host ?: hostSnap.trim()
                val startPath = listOfNotNull(parsed?.share?.takeIf { it.isNotEmpty() }) +
                    parsed?.subfolder?.takeIf { it.isNotEmpty() }?.split('/').orEmpty()
                val res = manager.browseUnregistered(hostOnly, startPath.joinToString("/"), userSnap, domainSnap, passSnap)
                if (ticket == formRev) {
                    when (res) {
                        is HopNetworkOpResult.Ok -> {
                            browsePath = startPath; browsedFolders = res.value; feedbackError = false
                            feedback = if (startPath.isEmpty()) "Select a share:" else "Browsing /${startPath.joinToString("/")}"
                        }
                        is HopNetworkOpResult.Failed -> { feedbackError = true; feedback = res.message }
                    }
                }
            } finally { busy = false }
        }
    }

    fun runSave() {
        if (busy) return
        val ticket = formRev
        val nameSnap = displayName; val hostSnap = host; val shareSnap = share; val subSnap = subfolder
        val userSnap = user; val domainSnap = domain; val passSnap = password; val kindSnap = kind
        if (existing != null && passSnap.isEmpty()) {
            val connectionEdited = !hostSnap.trim().equals(existing.host, ignoreCase = true) ||
                !userSnap.trim().equals(existing.user, ignoreCase = true) ||
                !domainSnap.trim().equals(existing.domain, ignoreCase = true) ||
                !shareSnap.trim().equals(existing.boundShare, ignoreCase = true) || subSnap.isNotBlank()
            if (connectionEdited) {
                feedbackError = true; feedback = "Enter the server password to update host, share, or account details."
                return
            }
            busy = true
            scope.launch {
                try {
                    val res = manager.updateProfile(existing.id, displayName = nameSnap, sourceKind = kindSnap)
                    if (ticket == formRev) when (res) {
                        is HopNetworkOpResult.Ok -> onSaved("Updated ${res.value.displayName}.")
                        is HopNetworkOpResult.Failed -> { feedbackError = true; feedback = res.message }
                    }
                } finally { busy = false }
            }
            return
        }
        busy = true; feedbackError = false; feedback = "Authenticating & storing in Vault..."
        scope.launch {
            try {
                val res = manager.saveProfile(
                    displayName = nameSnap, hostInput = hostSnap, shareInput = shareSnap, subfolderInput = subSnap,
                    user = userSnap, domain = domainSnap, password = passSnap, sourceKind = kindSnap,
                    existingProfileId = existing?.id, addInitialRoot = true, triggerScan = true,
                )
                if (ticket == formRev) when (res) {
                    is HopNetworkOpResult.Ok -> {
                        password = ""
                        onSaved(formatSavedProfileMessage(res.value))
                    }
                    is HopNetworkOpResult.Failed -> { feedbackError = true; feedback = res.message }
                }
            } finally { busy = false }
        }
    }

    fun stepBrowse(nextPath: List<String>) {
        if (busy) return
        val ticket = formRev
        val hostOnly = HopNetworkPaths.parseInput(host)?.host ?: host.trim()
        val userSnap = user; val domainSnap = domain; val passSnap = password
        busy = true
        scope.launch {
            try {
                val r = manager.browseUnregistered(hostOnly, nextPath.joinToString("/"), userSnap, domainSnap, passSnap)
                if (ticket == formRev) when (r) {
                    is HopNetworkOpResult.Ok -> { browsePath = nextPath; browsedFolders = r.value; feedbackError = false }
                    is HopNetworkOpResult.Failed -> { feedbackError = true; feedback = r.message }
                }
            } finally { busy = false }
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            Modifier.fillMaxWidth(),
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BasicText(
                if (existing == null) "ADD NETWORK SERVER" else "EDIT ${existing.displayName.uppercase()}",
                style = TextStyle(color = NetGold, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 14.sp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Action("Test", theme, compact = true, action = ::runTest)
                Action("Browse", theme, compact = true, action = ::runBrowse)
                Action("Save", theme, primary = true, compact = true, action = ::runSave)
                Action("Back", theme, compact = true) { if (!busy) onBack() }
            }
        }
        BasicText(
            "Supports NAS hostname, Windows PC, IPv4/IPv6, or full UNC path (e.g. \\\\NAS\\Share\\Music). Use a dedicated read-only account. Requires SMB 3.1.1 encryption.",
            style = TextStyle(color = NetMuted, fontSize = 10.5.sp),
        )
        feedback?.let { Copy(it, theme, MetricRole.CAPTION, if (feedbackError) ColorRole.ACCENT else ColorRole.MUTED) }
        NetworkProfileFormFields(
            theme = theme, existing = existing, busy = busy, displayName = displayName, kind = kind,
            host = host, share = share, subfolder = subfolder, user = user, domain = domain, password = password,
            onDisplayName = { displayName = it.take(120); formRev++ },
            onToggleKind = { kind = if (kind == HopSourceKind.NAS) HopSourceKind.NETWORK_SHARE else HopSourceKind.NAS; formRev++ },
            onHost = {
                val next = it.take(512)
                if (next != host) { host = next; password = ""; browsedFolders = null; feedback = null; formRev++ }
            },
            onShare = { share = it.take(255); formRev++ },
            onSubfolder = { subfolder = it.take(255); formRev++ },
            onUser = {
                val next = it.take(256)
                if (next != user) { user = next; password = ""; browsedFolders = null; feedback = null; formRev++ }
            },
            onDomain = { domain = it.take(256); formRev++ },
            onPassword = { password = it.take(512); feedback = null; formRev++ },
        )
        val dirs = browsedFolders
        if (dirs != null) {
            NetworkUnregisteredBrowsePanel(
                theme = theme,
                browsePath = browsePath,
                dirs = dirs,
                busy = busy,
                onUp = { stepBrowse(browsePath.dropLast(1)) },
                onUseFolder = {
                    if (busy) return@NetworkUnregisteredBrowsePanel
                    val hostOnly = HopNetworkPaths.parseInput(host)?.host ?: host.trim()
                    host = hostOnly; share = browsePath.first(); subfolder = browsePath.drop(1).joinToString("/")
                    browsedFolders = null; feedbackError = false
                    feedback = "Selected \\\\$hostOnly\\$share" + if (subfolder.isNotEmpty()) "\\$subfolder" else ""
                    formRev++
                },
                onOpenDir = { dir -> stepBrowse(browsePath + dir) },
            )
        }
    }
}

private fun formatSavedProfileMessage(receipt: HopSavedProfileReceipt): String {
    val prof = receipt.profile
    val root = receipt.initialRoot
    return when {
        root != null && receipt.scanStarted -> "Saved ${prof.displayName} & scanning ${root.displayName}."
        root != null && receipt.scanAdmission == HopScanAdmission.ROOT_DISABLED ->
            "Saved ${prof.displayName}. Folder '${root.displayName}' is disabled — enable it to scan."
        root != null -> "Saved ${prof.displayName} (${root.displayName})."
        else -> "Saved ${prof.displayName}. Tap '+ Add Folders' to choose music folders."
    }
}

@Composable
private fun NetworkProfileFormFields(
    theme: Theme,
    existing: HopNetworkProfile?,
    busy: Boolean,
    displayName: String,
    kind: HopSourceKind,
    host: String,
    share: String,
    subfolder: String,
    user: String,
    domain: String,
    password: String,
    onDisplayName: (String) -> Unit,
    onToggleKind: () -> Unit,
    onHost: (String) -> Unit,
    onShare: (String) -> Unit,
    onSubfolder: (String) -> Unit,
    onUser: (String) -> Unit,
    onDomain: (String) -> Unit,
    onPassword: (String) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SignInField(theme, "Friendly Name (e.g. Studio NAS)", displayName, secret = false) { if (!busy) onDisplayName(it) } }
        Action("Type: ${kind.label}", theme, compact = true) { if (!busy) onToggleKind() }
    }
    SignInField(theme, "Server / IP / UNC (e.g. NAS or \\\\192.168.1.100\\Share\\Music)", host, secret = false) { if (!busy) onHost(it) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) { SignInField(theme, "SMB Share (optional)", share, secret = false) { if (!busy) onShare(it) } }
        Box(Modifier.weight(1f)) { SignInField(theme, "Subfolder (optional)", subfolder, secret = false) { if (!busy) onSubfolder(it) } }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) { SignInField(theme, "Username", user, secret = false) { if (!busy) onUser(it) } }
        Box(Modifier.weight(1f)) { SignInField(theme, "Domain / Workgroup (optional)", domain, secret = false) { if (!busy) onDomain(it) } }
    }
    SignInField(theme, if (existing == null) "Password" else "Password (leave blank to keep existing)", password, secret = true) {
        if (!busy) onPassword(it)
    }
}

@Composable
private fun NetworkUnregisteredBrowsePanel(
    theme: Theme,
    browsePath: List<String>,
    dirs: List<String>,
    busy: Boolean,
    onUp: () -> Unit,
    onUseFolder: () -> Unit,
    onOpenDir: (String) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(NetCardBg).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                "Path: /${browsePath.joinToString("/")}",
                Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = NetGold, fontSize = 11.sp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (browsePath.isNotEmpty()) {
                    Action("Up", theme, compact = true, action = onUp)
                    Action("Use Folder", theme, primary = true, compact = true, action = onUseFolder)
                }
            }
        }
        if (dirs.isEmpty()) {
            BasicText(
                if (busy) "Loading..." else "No subfolders here — tap 'Use Folder' to select this music directory.",
                style = TextStyle(color = NetMuted, fontSize = 11.5.sp),
            )
        }
        dirs.forEach { dir ->
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(Color(0xFF14100C))
                    .clickable { onOpenDir(dir) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                BasicText("▸ $dir", style = TextStyle(color = NetCream, fontSize = 12.sp))
            }
        }
    }
}

@Composable
private fun NetworkBrowseSavedBody(
    theme: Theme,
    manager: HopNetworkLibraryManager,
    profile: HopNetworkProfile,
    initialShare: String,
    initialSubfolder: String,
    onFolderAdded: (String) -> Unit,
    onBack: () -> Unit,
) {
    // Replacing a profile resets every draft and cancels its old browse, even if its ID is reused.
    androidx.compose.runtime.key(profile.id, profile.endpointFingerprint) {
        val scope = rememberCoroutineScope()
        val roots by manager.rootsFlow.collectAsState()
        val saved = remember(roots, profile.id) {
            roots.filter { it.profileId == profile.id }.mapTo(hashSetOf()) { it.canonicalRootPath }
        }
        var path by remember { mutableStateOf(HopFolderChoice(initialShare, initialSubfolder)) }
        var selection by remember { mutableStateOf(HopFolderSelection()) }
        var folders by remember { mutableStateOf<List<String>>(emptyList()) }
        var loading by remember { mutableStateOf(true) }
        var saving by remember { mutableStateOf(false) }
        var reviewing by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var listed by remember { mutableStateOf(false) }
        fun load(next: HopFolderChoice) {
            if (saving) return
            loading = true
            error = null
            scope.launch {
                try {
                    when (val result = manager.browseProfile(profile.id, next.share, next.subfolder)) {
                        is HopNetworkOpResult.Ok -> {
                            path = next
                            folders = result.value
                            listed = true
                        }
                        is HopNetworkOpResult.Failed -> error = result.message
                    }
                } finally { loading = false }
            }
        }
        LaunchedEffect(Unit) { load(path) }
        fun submit(snapshot: HopFolderSelection) {
            if (saving || loading || snapshot.folders.isEmpty()) return
            saving = true
            error = null
            scope.launch {
                try {
                    when (val result = manager.addSelectedFolders(profile, snapshot)) {
                        is HopNetworkOpResult.Ok -> onFolderAdded(result.value)
                        is HopNetworkOpResult.Failed -> error = result.message
                    }
                } finally { saving = false }
            }
        }
        val canGoUp = path.subfolder.isNotEmpty() || (profile.boundShare.isEmpty() && path.share.isNotEmpty())
        fun back() {
            when {
                saving -> Unit
                reviewing -> reviewing = false
                loading -> onBack()
                canGoUp -> load(if (path.subfolder.isEmpty()) HopFolderChoice("") else path.copy(subfolder = path.subfolder.substringBeforeLast('/', "")))
                else -> onBack()
            }
        }
        androidx.activity.compose.BackHandler { back() }
        val count = selection.folders.size
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f)) {
                    BasicText(if (reviewing) "SELECTED FOLDERS" else "ADD MUSIC FOLDERS", style = TextStyle(
                        color = NetGold, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 14.sp,
                    ))
                    BasicText(if (reviewing) profile.displayName else "${profile.displayName} / ${path.path}",
                        maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = NetMuted, fontSize = 11.sp))
                }
                if (!saving) {
                    if (!loading && (reviewing || canGoUp)) Action(if (reviewing) "Browse" else "Up", theme, compact = true) { back() }
                    Action("Cancel", theme, compact = true, action = onBack)
                }
            }
            error?.let { BasicText(it, style = TextStyle(color = NetRed, fontSize = 12.sp)) }
            when {
                saving -> BasicText("Saving folders…", style = TextStyle(color = NetMuted))
                loading -> BasicText("Loading folders…", style = TextStyle(color = NetMuted))
                !listed -> Action("Retry", theme, compact = true) { if (!loading) load(path) }
                else -> {
                    val choices = remember(path, folders) {
                        folders.mapNotNull { name ->
                            if (path.share.isEmpty()) HopNetworkPaths.sanitizeShareName(name)?.let { HopFolderChoice(it) }
                            else path.child(name)
                        }.distinctBy { it.key }
                    }
                    val canSelect = path.share.isNotEmpty()
                    val selectable = remember(choices, saved) { choices.filterNot { it.key in saved } }
                    val items = if (reviewing) selection.folders else choices
                    androidx.compose.runtime.key(path, reviewing) {
                        LazyColumn(
                            Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 340.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (items.isEmpty()) item {
                                BasicText(if (canSelect) "No subfolders here." else "No available shares.", style = TextStyle(color = NetMuted))
                            }
                            items(items, key = { it.key }) { item ->
                                FolderChoiceRow(
                                    theme, item, reviewing, canSelect || reviewing, item.key in saved,
                                    selection.selected(item), selection.covered(item),
                                    onOpen = { if (!loading && !saving) load(item) },
                                    onToggle = {
                                        if (!loading && !saving) {
                                            selection = selection.toggle(item)
                                            if (selection.folders.isEmpty()) reviewing = false
                                            error = null
                                        }
                                    },
                                )
                            }
                        }
                    }
                    FolderChoiceActions(
                        theme, count, reviewing, path.takeIf { canSelect && it.key !in saved },
                        canSelect && !reviewing && selectable.any { !selection.selected(it) && !selection.covered(it) },
                        onSelectAll = {
                            selection = selectable.fold(selection) { draft, item ->
                                if (draft.selected(item)) draft else draft.toggle(item)
                            }
                        },
                        onClear = { selection = HopFolderSelection(); reviewing = false; error = null },
                        onReview = { reviewing = true },
                        onSubmit = { submit(if (count == 0) selection.toggle(path) else selection) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FolderChoiceActions(
    theme: Theme,
    count: Int,
    reviewing: Boolean,
    current: HopFolderChoice?,
    showAll: Boolean,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onReview: () -> Unit,
    onSubmit: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (count > 0) {
            Action(if (count == 1) "Add 1 folder" else "Add $count folders", theme, primary = true, compact = true, action = onSubmit)
            if (!reviewing) Action("Review", theme, compact = true, action = onReview)
            Action("Clear", theme, compact = true, description = "Clear selection", action = onClear)
        } else if (current != null) {
            Action("Add this folder", theme, compact = true, action = onSubmit)
        }
        if (showAll) Action("Select all here", theme, compact = true, action = onSelectAll)
    }
}

@Composable
private fun FolderChoiceRow(
    theme: Theme,
    folder: HopFolderChoice,
    reviewing: Boolean,
    canSelect: Boolean,
    saved: Boolean,
    selected: Boolean,
    covered: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val label = if (reviewing) folder.path else folder.path.substringAfterLast('/')
    val selectable = canSelect && !covered && (!saved || selected)
    val interaction = when {
        selectable -> Modifier.toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
        else -> Modifier.clickable(onClick = onOpen)
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(6.dp))
                .background(if (selected) NetGold.copy(alpha = 0.16f) else NetCardBg)
                .border(if (focused) 2.dp else 1.dp, if (focused || selected) NetGold else NetBorder, RoundedCornerShape(6.dp))
                .onFocusChanged { focused = it.isFocused }.then(interaction)
                .heightIn(min = 44.dp).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (selectable) {
                Box(
                    Modifier.size(21.dp).clip(RoundedCornerShape(4.dp))
                        .background(if (selected) NetGold else NetPanelBg)
                        .border(1.dp, if (selected) NetGold else NetMuted, RoundedCornerShape(4.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) BasicText("✓", style = TextStyle(color = NetPanelBg, fontWeight = FontWeight.Bold))
                }
            }
            BasicText(
                label, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = NetCream, fontSize = 13.sp),
            )
            if (!selectable) {
                BasicText(when {
                    saved -> "Saved"
                    covered -> "Included"
                    else -> "Open ›"
                }, style = TextStyle(color = NetGold, fontSize = 12.sp))
            }
        }
        if (!reviewing && canSelect) {
            Action("Open ›", theme, compact = true, description = "Open $label", action = onOpen)
        }
    }
}
