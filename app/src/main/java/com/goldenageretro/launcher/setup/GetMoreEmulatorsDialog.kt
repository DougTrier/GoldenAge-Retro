/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.launcher.CompanionLaunches
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.LocalPrimary
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.ApkDownloadProgressBanner
import com.goldenageretro.launcher.apps.InlineDialogFrame
import com.goldenageretro.launcher.apps.ObservePackageChanges
import com.goldenageretro.launcher.apps.ObtainiumBridge
import com.goldenageretro.launcher.apps.ObtainiumPreparation
import com.goldenageretro.launcher.apps.ObtainiumStatus
import com.goldenageretro.launcher.apps.obtainiumStatusText
import com.goldenageretro.launcher.elementShape
import com.goldenageretro.launcher.fadeWhenMoreBelow
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorDownloadProgress
import com.goldenageretro.launcher.update.EmulatorInstallChannel
import com.goldenageretro.launcher.update.EmulatorInstallEvent
import com.goldenageretro.launcher.update.EmulatorPackageInstaller
import com.goldenageretro.launcher.update.EmulatorReleaseEntry
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.update.GithubReleaseFetchResult
import com.goldenageretro.launcher.update.ObtainiumPackExporter
import com.goldenageretro.security.http.BodyRole
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.Failure
import com.goldenageretro.security.http.HttpsRequest
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.HttpsTarget
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class GetMoreFilter(@StringRes val title: Int) {
    NOT_INSTALLED(R.string.emulator_catalog_available),
    DIRECT_ONLY(R.string.emulator_catalog_direct),
    ALL(R.string.emulator_catalog_all),
    OBTAINIUM(R.string.emulator_catalog_obtainium),
}

/** Obtainium is not an emulator. Its installation can change while the set of emulators remains identical. */
@Composable
internal fun rememberObtainiumInstalled(check: () -> Boolean): Boolean? {
    var refresh by remember { mutableIntStateOf(0) }
    var installed by remember { mutableStateOf<Boolean?>(null) }
    ObservePackageChanges { refresh++ }
    LaunchedEffect(refresh) {
        installed = withContext(Dispatchers.IO) { check() }
    }
    return installed
}

/**
 * Calm Midnight-Glass modal opened directly over Step 1 of [DeviceSetupPanel] (INV-916, INV-918).
 *
 * Normal tabs (`Not Installed`, `Direct Install`, `All`) show one clear action per emulator so new
 * users are never confused by secondary tools. Power users can switch to the dedicated `Obtainium`
 * tab for bulk pack export or single-app Obtainium tracking.
 */
@Composable
internal fun GetMoreEmulatorsDialog(
    theme: Theme,
    installedPackages: Set<String>,
    onInstalledChanged: () -> Unit,
    onDismiss: () -> Unit,
    scannedPlatforms: Set<String> = emptySet(),
) {
    val context = LocalContext.current
    val resources by rememberUpdatedState(LocalResources.current)
    val installedChanged by rememberUpdatedState(onInstalledChanged)
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { DeviceSetupStore(context) }
    val bridge = remember(context) { ObtainiumBridge(context) }
    val obtainiumInstalled = rememberObtainiumInstalled { isObtainiumPresent(context) }
    var exporting by remember { mutableStateOf(false) }
    val installEvent by EmulatorPackageInstaller.events.collectAsState()
    val downloadProgress by EmulatorPackageInstaller.progress.collectAsState()
    var busyId by remember { mutableStateOf<String?>(null) }
    var filterName by rememberSaveable { mutableStateOf(GetMoreFilter.NOT_INSTALLED.name) }
    val filter = GetMoreFilter.entries.firstOrNull { it.name == filterName } ?: GetMoreFilter.NOT_INSTALLED
    var showAllPlatforms by rememberSaveable { mutableStateOf(false) }
    val activeScannedPlatforms = if (showAllPlatforms) emptySet() else scannedPlatforms
    var status by remember { mutableStateOf("") }
    val catalogEntryIds = remember { EmulatorUpdateCatalog.ENTRIES.map { it.id }.toSet() }

    // Automatically re-detect newly installed emulators the moment the user returns to this dialog.
    ObservePackageChanges { installedChanged() }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(installEvent, lifecycle, activity, context) {
        val ev = installEvent ?: return@LaunchedEffect
        if (ev.entryId !in catalogEntryIds) return@LaunchedEffect
        when (ev) {
            is EmulatorInstallEvent.Confirming -> {
                if (ev.retryRequired) {
                    status = resources.getString(R.string.emulator_catalog_prompt_failed, ev.label)
                    busyId = null
                } else EmulatorPackageInstaller.showPrompt(lifecycle, ev) { prompt ->
                    if (activity != null) activity.startActivity(prompt)
                    else context.startActivity(prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            is EmulatorInstallEvent.Installed -> {
                status = resources.getString(R.string.emulator_catalog_installed_app, ev.label)
                busyId = null
                EmulatorPackageInstaller.clearEvent(ev)
                installedChanged()
            }
            is EmulatorInstallEvent.Failed -> {
                status = resources.getString(ev.reason, ev.label)
                busyId = null
                EmulatorPackageInstaller.clearEvent(ev)
            }
        }
    }

    fun exportOrGetObtainium() {
        if (exporting || obtainiumInstalled == null) return
        if (!obtainiumInstalled) {
            val result = ObtainiumStatus.Website(bridge.openWebsite())
            status = resources.getString(requireNotNull(obtainiumStatusText(result)))
            return
        }
        exporting = true
        status = resources.getString(R.string.emulator_catalog_exporting)
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { ObtainiumPackExporter.exportToDownloads(context) }
                // Only publish the actual filename. The user chooses whether and where to import it.
                status = when {
                    !saved.saved -> resources.getString(R.string.emulator_catalog_export_failed)
                    saved.fileName.isBlank() -> resources.getString(R.string.emulator_catalog_saved_no_name)
                    else -> resources.getQuantityString(
                        R.plurals.emulator_catalog_saved, saved.appCount, saved.appCount, saved.fileName,
                    )
                }
            } finally {
                exporting = false
            }
        }
    }

    fun handleEntry(entry: EmulatorReleaseEntry) {
        if (busyId != null || exporting) return
        val send = filter == GetMoreFilter.OBTAINIUM
        busyId = entry.id
        status = resources.getString(R.string.emulator_catalog_checking, entry.label)
        scope.launch {
            try {
                val result = if (send) {
                    val source = requireNotNull(entry.obtainiumSourceUrl)
                    val prepared = withContext(Dispatchers.IO) { bridge.prepare(source) }
                    val sent = when (prepared) {
                        is ObtainiumPreparation.Prepared -> bridge.dispatch(prepared)
                        is ObtainiumPreparation.Refusal -> prepared.result
                    }
                    resources.getString(requireNotNull(obtainiumStatusText(ObtainiumStatus.Sent(sent))))
                } else runDirectInstallOrPage(context, store, entry) { resources }
                if (busyId == entry.id) status = result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = resources.getString(R.string.emulator_catalog_request_failed, entry.label)
            } finally {
                if (busyId == entry.id) busyId = null
            }
        }
    }

    InlineDialogFrame(theme = theme, onDismiss = onDismiss, maxWidth = 880.dp, heightFraction = 0.94f) { closeFocus ->
        GetMoreCatalog(
            theme = theme, installedPackages = installedPackages, obtainiumInstalled = obtainiumInstalled,
            filter = filter, status = status, busyId = busyId, exporting = exporting,
            progress = downloadProgress?.takeIf { it.entryId in catalogEntryIds },
            closeFocus = closeFocus, onFilter = {
                filterName = it.name
                status = ""
            },
            onExport = ::exportOrGetObtainium, onEntry = ::handleEntry, onDismiss = onDismiss,
            scannedPlatforms = activeScannedPlatforms,
            hasScannedPlatforms = scannedPlatforms.isNotEmpty(),
            showingAllPlatforms = showAllPlatforms,
            onToggleShowAllPlatforms = { showAllPlatforms = !showAllPlatforms },
        )
    }
}

/**
 * INV-ONB-16 / INV-ONB-20: Filters the catalog to only emulators covering [scannedPlatforms] (when
 * provided) and ranks the single community-consensus #1 emulator per platform family first
 * (RetroArch #1, then direct-install consensus picks, then Play/site consensus picks), followed by
 * alternate forks below the divider and already-installed emulators last.
 */
internal fun emulatorCatalogEntries(
    installed: Set<String>,
    scannedPlatforms: Set<String> = emptySet(),
): Map<GetMoreFilter, List<EmulatorReleaseEntry>> {
    val pool = if (scannedPlatforms.isEmpty()) {
        EmulatorUpdateCatalog.ENTRIES
    } else {
        EmulatorUpdateCatalog.ENTRIES.filter { entry ->
            EmulatorRoutes.supportedPlatformsForPackage(entry.packageName).any { it in scannedPlatforms }
        }.ifEmpty { EmulatorUpdateCatalog.ENTRIES }
    }
    val all = pool.sortedWith(
        compareBy<EmulatorReleaseEntry> { it.packageName in installed }
            .thenByDescending { it.id == "retroarch" }
            .thenByDescending { it.id in EmulatorUpdateCatalog.RECOMMENDED_IDS }
            .thenByDescending { it.releaseApiUrl != null }
            .thenBy { it.label.lowercase() },
    )
    val available = all.filterNot { it.packageName in installed }
    val obtainium = all.filter { it.obtainiumSourceUrl != null }.sortedWith(
        compareBy<EmulatorReleaseEntry> { it.packageName in installed }
            .thenByDescending { it.id in EmulatorUpdateCatalog.RECOMMENDED_IDS }
            .thenBy { it.label.lowercase() },
    )
    return mapOf(
        GetMoreFilter.NOT_INSTALLED to available,
        GetMoreFilter.DIRECT_ONLY to available.filter { it.releaseApiUrl != null },
        GetMoreFilter.ALL to all,
        GetMoreFilter.OBTAINIUM to obtainium,
    )
}

/** Failure-first classification of an official emulator download page probe (INV-ONB-18). */
internal enum class OfficialPageReachability { Reachable, BrokenLink, OfflineOrUnreachable }

internal fun classifyOfficialPageResult(result: HttpsResult): OfficialPageReachability = when (result) {
    is HttpsResult.Answered -> when {
        result.status == 404 || result.status == 410 -> OfficialPageReachability.BrokenLink
        result.status in 200..299 || result.status == 403 || result.status == 416 ->
            OfficialPageReachability.Reachable
        else -> OfficialPageReachability.OfflineOrUnreachable
    }
    is HttpsResult.Redirected, is HttpsResult.Throttled, is HttpsResult.Paused -> OfficialPageReachability.Reachable
    is HttpsResult.Failed -> if (result.failure == Failure.TooLarge) OfficialPageReachability.Reachable
        else OfficialPageReachability.OfflineOrUnreachable
    is HttpsResult.Refused -> OfficialPageReachability.OfflineOrUnreachable
}

/**
 * Close owns initial focus and stays reachable even when filters alone exceed the display height.
 * The remaining controls and entries share a finite scroll area, including empty and error states.
 */
@Composable
internal fun GetMoreCatalog(
    theme: Theme,
    installedPackages: Set<String>,
    obtainiumInstalled: Boolean?,
    filter: GetMoreFilter,
    status: String,
    busyId: String?,
    exporting: Boolean,
    progress: EmulatorDownloadProgress?,
    closeFocus: FocusRequester,
    onFilter: (GetMoreFilter) -> Unit,
    onExport: () -> Unit,
    onEntry: (EmulatorReleaseEntry) -> Unit,
    onDismiss: () -> Unit,
    scannedPlatforms: Set<String> = emptySet(),
    hasScannedPlatforms: Boolean = false,
    showingAllPlatforms: Boolean = false,
    onToggleShowAllPlatforms: (() -> Unit)? = null,
) {
    val groups = remember(installedPackages, scannedPlatforms) {
        emulatorCatalogEntries(installedPackages, scannedPlatforms)
    }
    val visible = groups.getValue(filter)
    val obtainium = filter == GetMoreFilter.OBTAINIUM
    val busy = busyId != null || exporting || progress != null
    val list = rememberLazyListState()
    LaunchedEffect(filter, status, progress?.entryId) {
        if (status.isNotEmpty() || progress != null) list.scrollToItem(0)
    }
    // Do not also attach the Close requester to a selected filter or an Install button.
    CompositionLocalProvider(LocalPrimary provides null) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxWidth < (theme.metric(MetricRole.ACTION) * 10).dp ||
                maxHeight < (theme.metric(MetricRole.ACTION) * 5).dp || LocalDensity.current.fontScale > 1.2f
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        val title = if (compact) R.string.apps_cat_emulators else R.string.action_get_more_emulators
                        Copy(stringResource(title), theme, if (compact) MetricRole.CAPTION else MetricRole.HEAD,
                            ColorRole.ACCENT, weight = 700)
                    }
                    Action(stringResource(R.string.view_close), theme, Modifier.focusRequester(closeFocus),
                        compact = true, action = onDismiss)
                }
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth().fadeWhenMoreBelow(list),
                    state = list,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (progress != null || status.isNotEmpty()) {
                        item(key = "catalog-status") {
                            if (progress != null) ApkDownloadProgressBanner(theme, progress)
                            else Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                                Copy(status, theme, MetricRole.CAPTION, ColorRole.FOCUS, scale = 0.9f)
                            }
                        }
                    }
                    item(key = "catalog-filters") {
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            GetMoreFilter.entries.forEach { choice ->
                                val active = filter == choice
                                Action(
                                    stringResource(choice.title, groups.getValue(choice).size),
                                    theme, Modifier.semantics { selected = active },
                                    primary = active, compact = true, action = { onFilter(choice) },
                                )
                            }
                            if (obtainium && obtainiumInstalled != null && !busy) {
                                val label = if (obtainiumInstalled) R.string.emulator_catalog_export
                                    else R.string.emulator_catalog_get_obtainium
                                Action(stringResource(label), theme, compact = true, action = onExport)
                            }
                            if (hasScannedPlatforms && onToggleShowAllPlatforms != null) {
                                val scopeLabel = if (showingAllPlatforms) R.string.emulator_catalog_only_my_platforms
                                    else R.string.emulator_catalog_show_all_platforms
                                Action(stringResource(scopeLabel), theme, compact = true,
                                    action = onToggleShowAllPlatforms)
                            }
                        }
                    }
                    if (scannedPlatforms.isNotEmpty() && progress == null && status.isEmpty()) {
                        item(key = "catalog-platform-scope") {
                            Copy(
                                stringResource(R.string.emulator_catalog_for_your_games, scannedPlatforms.size),
                                theme, MetricRole.CAPTION, ColorRole.ACCENT, scale = 0.9f,
                            )
                        }
                    }
                    if (progress == null && status.isEmpty()) {
                        item(key = "catalog-guide") {
                            val help = when {
                                !obtainium -> R.string.emulator_catalog_help
                                obtainiumInstalled == null -> R.string.obtainium_checking
                                obtainiumInstalled -> R.string.emulator_catalog_import_help
                                else -> R.string.emulator_catalog_get_help
                            }
                            Copy(stringResource(help), theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.9f)
                        }
                    }
                    if (visible.isEmpty()) {
                        item(key = "catalog-empty") {
                            Copy(stringResource(R.string.emulator_catalog_empty), theme,
                                MetricRole.BODY, ColorRole.MUTED)
                        }
                    } else {
                        catalogEmulatorRows(
                            theme = theme, visible = visible, filter = filter,
                            installedPackages = installedPackages, compact = compact, obtainium = obtainium,
                            obtainiumInstalled = obtainiumInstalled == true, busy = busy, busyId = busyId,
                            progressEntryId = progress?.entryId, onEntry = onEntry,
                        )
                    }
                }
            }
        }
    }
}

private fun LazyListScope.catalogEmulatorRows(
    theme: Theme,
    visible: List<EmulatorReleaseEntry>,
    filter: GetMoreFilter,
    installedPackages: Set<String>,
    compact: Boolean,
    obtainium: Boolean,
    obtainiumInstalled: Boolean,
    busy: Boolean,
    busyId: String?,
    progressEntryId: String?,
    onEntry: (EmulatorReleaseEntry) -> Unit,
) {
    val splitSections = filter == GetMoreFilter.NOT_INSTALLED || filter == GetMoreFilter.DIRECT_ONLY
    if (!splitSections) {
        itemsIndexed(visible, key = { _, entry -> entry.id }) { index, entry ->
            GetMoreEmulatorRow(
                theme = theme, entry = entry, isFirst = index == 0, compact = compact,
                installed = entry.packageName in installedPackages, obtainiumMode = obtainium,
                obtainiumInstalled = obtainiumInstalled, busy = busy,
                busyHere = busyId == entry.id || progressEntryId == entry.id,
                onClick = { onEntry(entry) },
            )
        }
        return
    }
    val recommended = visible.filter { it.id in EmulatorUpdateCatalog.RECOMMENDED_IDS }
    val alternatives = visible.filterNot { it.id in EmulatorUpdateCatalog.RECOMMENDED_IDS }
    if (recommended.isNotEmpty()) {
        item(key = "section-recommended") {
            Copy(
                stringResource(R.string.emulator_catalog_section_recommended, recommended.size),
                theme, MetricRole.CAPTION, ColorRole.ACCENT, weight = 700,
            )
        }
        itemsIndexed(recommended, key = { _, entry -> entry.id }) { index, entry ->
            GetMoreEmulatorRow(
                theme = theme, entry = entry, isFirst = index == 0, compact = compact,
                installed = false, obtainiumMode = false, obtainiumInstalled = obtainiumInstalled,
                busy = busy, busyHere = busyId == entry.id || progressEntryId == entry.id,
                onClick = { onEntry(entry) },
            )
        }
    } else {
        item(key = "section-recommended-done") {
            Copy(
                stringResource(R.string.emulator_catalog_all_recommended_done),
                theme, MetricRole.CAPTION, ColorRole.FOCUS, weight = 700,
            )
        }
    }
    if (alternatives.isNotEmpty()) {
        item(key = "section-alternatives-header") {
            Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(theme.ink(ColorRole.MUTED).copy(alpha = 0.35f)))
                Copy(
                    stringResource(R.string.emulator_catalog_section_alternatives, alternatives.size),
                    theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 700,
                )
            }
        }
        itemsIndexed(alternatives, key = { _, entry -> entry.id }) { _, entry ->
            GetMoreEmulatorRow(
                theme = theme, entry = entry, isFirst = false, compact = compact,
                installed = false, obtainiumMode = false, obtainiumInstalled = obtainiumInstalled,
                busy = busy, busyHere = busyId == entry.id || progressEntryId == entry.id,
                onClick = { onEntry(entry) },
            )
        }
    }
}

@Composable
private fun GetMoreEmulatorRow(
    theme: Theme,
    entry: EmulatorReleaseEntry,
    isFirst: Boolean,
    compact: Boolean,
    installed: Boolean,
    obtainiumMode: Boolean,
    obtainiumInstalled: Boolean,
    busy: Boolean,
    busyHere: Boolean,
    onClick: () -> Unit,
) {
    val shape = elementShape(theme, theme.element(ThemeElement.BUTTON).round)
    val edge = theme.ink(if (installed || busyHere) ColorRole.FOCUS else ColorRole.MUTED)
        .copy(alpha = if (installed || busyHere) 0.45f else 0.25f)
    FlowRow(
        Modifier
            .fillMaxWidth()
            .background(theme.ink(ColorRole.INSET).copy(alpha = 0.84f), shape)
            .border(1.dp, edge, shape)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Column(Modifier.fillMaxWidth(if (compact) 1f else 0.58f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Copy(entry.label, theme, MetricRole.CAPTION, ColorRole.TEXT, weight = 700)
            Copy(entry.systemsSummary, theme, MetricRole.CAPTION, ColorRole.MUTED, scale = 0.86f)
        }
        if (installed) {
            Copy(stringResource(R.string.emulator_catalog_installed), theme, MetricRole.CAPTION, ColorRole.FOCUS)
        }
        val action = when {
            busy -> null
            obtainiumMode && obtainiumInstalled && entry.obtainiumSourceUrl != null -> R.string.emulator_catalog_send
            obtainiumMode || installed -> null
            entry.releaseApiUrl != null -> R.string.update495_install
            entry.channel == EmulatorInstallChannel.GOOGLE_PLAY_ONLY -> R.string.emulator_catalog_play
            else -> R.string.emulator_catalog_site
        }
        if (action != null) {
            val label = stringResource(action)
            Action(
                label, theme, primary = isFirst && !installed && (obtainiumMode || entry.releaseApiUrl != null),
                compact = true, description = stringResource(R.string.emulator_catalog_action, label, entry.label),
                action = onClick,
            )
        } else if (busyHere) {
            Copy(stringResource(R.string.emulator_catalog_working), theme, MetricRole.CAPTION, ColorRole.ACCENT)
        }
    }
}

private suspend fun runDirectInstallOrPage(
    context: Context,
    store: DeviceSetupStore,
    entry: EmulatorReleaseEntry,
    resources: () -> Resources,
): String {
    if (entry.releaseApiUrl != null) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            val permission = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                "package:${context.packageName}".toUri(),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                context.startActivity(permission)
                resources().getString(R.string.emulator_catalog_permission)
            } catch (_: RuntimeException) {
                resources().getString(R.string.emulator_catalog_permission_failed)
            }
        }
        val cached = store.cachedRelease(entry.packageName)
        val fetch = withContext(Dispatchers.IO) {
            EmulatorUpdateCatalog.fetchLatestGithubReleaseStatus(entry, previousEtag = cached?.etag)
        }
        val downloadUrl = when (fetch) {
            is GithubReleaseFetchResult.Found -> {
                store.saveCachedRelease(fetch.release)
                fetch.release.downloadUrl
            }
            GithubReleaseFetchResult.NotModified -> cached?.downloadUrl
            GithubReleaseFetchResult.RateLimited ->
                return resources().getString(R.string.emulator_catalog_rate_limited, entry.label)
            is GithubReleaseFetchResult.Unavailable -> null
        }
        if (!downloadUrl.isNullOrBlank()) {
            return withContext(Dispatchers.IO) {
                EmulatorPackageInstaller.downloadAndInstallVerified(context, entry, downloadUrl)
            }
        }
    }
    val pageUrl = entry.officialPageUrl
    if (!pageUrl.startsWith("https://")) {
        return resources().getString(R.string.emulator_catalog_page_failed, entry.label)
    }
    // INV-ONB-18: Failure-first bounded reachability check before opening external download links.
    val target = HttpsTarget.parse(pageUrl)
        ?: return resources().getString(R.string.emulator_catalog_page_failed, entry.label)
    val reachability = withContext(Dispatchers.IO) {
        val probe = BoundedHttps().download(
            HttpsRequest(
                target = target,
                role = BodyRole.Api,
                userAgent = "GoldenageRetro/${BuildConfig.VERSION_NAME}",
                header = "Range" to "bytes=0-1023",
            ),
            64L * 1024,
        ) { _, _ -> }
        classifyOfficialPageResult(probe)
    }
    when (reachability) {
        OfficialPageReachability.BrokenLink ->
            return resources().getString(R.string.emulator_catalog_link_broken, entry.label)
        OfficialPageReachability.OfflineOrUnreachable ->
            return resources().getString(R.string.emulator_catalog_offline, entry.label)
        OfficialPageReachability.Reachable -> Unit
    }
    val view = Intent(Intent.ACTION_VIEW, pageUrl.toUri())
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        CompanionLaunches.start(context, view)
        resources().getString(R.string.emulator_catalog_page_opened, entry.label)
    } catch (_: RuntimeException) {
        resources().getString(R.string.emulator_catalog_page_failed, entry.label)
    }
}

private fun isObtainiumPresent(context: Context): Boolean = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.getPackageInfo("dev.imranr.obtainium", PackageManager.PackageInfoFlags.of(0L))
    } else {
        // The typed PackageInfoFlags API requires Android 13.
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo("dev.imranr.obtainium", 0)
    }
    true
} catch (_: PackageManager.NameNotFoundException) {
    false
}
