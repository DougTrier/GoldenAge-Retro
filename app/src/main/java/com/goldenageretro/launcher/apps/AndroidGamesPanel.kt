/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import com.goldenageretro.launcher.launch.BorrowedEmulatorPackages
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.storage.BoundedRead
import com.goldenageretro.launcher.storage.ListEdit
import com.goldenageretro.launcher.storage.StoredList
import com.goldenageretro.launcher.storage.StoredListFile
import com.goldenageretro.launcher.LibraryDialogInput
import com.goldenageretro.launcher.RegisterLocalCompanionInput
import com.goldenageretro.launcher.themedSurface
import com.goldenageretro.launcher.backup.BackupFileWrites
import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.shortcuts.PcSteamCatalog
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.persistence.NativeGameSync
import com.goldenageretro.persistence.NativeGameSyncResult
import com.goldenageretro.persistence.UnifiedLibraryLeftOut
import com.goldenageretro.persistence.UnifiedLibraryRefresh
import com.goldenageretro.persistence.providers.AndroidGameGroup
import com.goldenageretro.persistence.providers.AndroidGameInventory
import com.goldenageretro.persistence.providers.AndroidGameLocator
import com.goldenageretro.persistence.providers.leavingOut
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

/**
 * The apps a person added to the Library by hand (IMP-07.07 slice 4; INV-503): package and profile, one per line, kept
 * in one small file replaced whole, so the choice is durable as soon as it is pressed. Re-reading installed apps never
 * changes it; removing one leaves the app installed and its Goldenage history as it was. Game-tagged apps are not kept
 * here: they leave the Library through Hide. Kept as a [StoredListFile] (INV-854; the pre-audit sweep before Codex's
 * fourteenth re-audit): a file that is there but cannot be read, or a line that cannot, is unreadable and never written
 * over, so one Add or Remove never forgets every other app added by hand.
 */
internal class AndroidGameChoices(context: Context) {
    private val file = KeptAtomicFile(File(context.applicationContext.filesDir, "android-games-added"))
    private val list = StoredListFile(LOCK, { BoundedRead.atomic(file, MAX_BYTES) },
        { BoundedRead.replaceChecked(file, it, MAX_BYTES) }, ::decode) { rows ->
        rows.joinToString("\n") { "${it.first}|${it.second}" }.toByteArray(Charsets.UTF_8)
    }

    /** The apps added by hand that can be read; none when the file cannot be read. */
    fun added(): Set<Pair<String, Long>> = list.read().rows.toSet()

    /** What the file holds, unreadable included, for a backup that must not record an unreadable list as none. */
    fun stored(): StoredList<Pair<String, Long>> = list.read()

    /** Adds or removes [packageName] in profile [userSerial]; true once the whole file is replaced on disk. */
    fun set(packageName: String, userSerial: Long, add: Boolean): Boolean =
        BackupFileWrites.changing {
            list.edit { rows ->
                val now = rows.toSet()
                (if (add) now + (packageName to userSerial) else now - (packageName to userSerial)).toList()
            } == ListEdit.SAVED
        }

    private companion object {
        val LOCK = Any()
        const val MAX_BYTES = 1 shl 20

        /** Every line "package|profile"; one that is not makes the whole file unreadable. */
        fun decode(bytes: ByteArray): List<Pair<String, Long>> =
            String(bytes, Charsets.UTF_8).lines().filter { it.isNotEmpty() }.map { line ->
                val bar = line.lastIndexOf('|')
                val serial = if (bar <= 0) null else line.substring(bar + 1).toLongOrNull()
                serial?.let { line.substring(0, bar) to it } ?: throw IOException("not an added app")
            }
    }
}

/** One installed Android game as the Android view lists it. */
internal data class AndroidGameRow(val title: String, val locator: AndroidGameLocator)

/** Resuming the Thor's main display can race initial discovery. Never downgrade a queued edit or import. */
internal enum class ProviderRefresh {
    CHECK, PUBLISH, DISCOVER, DISCOVER_AND_PUBLISH;

    fun merge(pending: ProviderRefresh?): ProviderRefresh = when {
        pending == null || pending == CHECK || pending == this -> this
        this == CHECK -> pending
        else -> DISCOVER_AND_PUBLISH
    }

    /** An unchanged discovery still needs the live exclusion and installation check against the complete head. */
    suspend fun canSkip(discover: suspend () -> NativeGameSyncResult?, current: suspend () -> Boolean): Boolean {
        if (this == DISCOVER || this == DISCOVER_AND_PUBLISH) {
            val sync = discover()
            if (sync !is NativeGameSyncResult.Done || !AndroidGameList.canCheckCurrent(sync)) return false
        }
        return (this == CHECK || this == DISCOVER) && current()
    }
}

/**
 * The installed Android games: game-tagged apps and the ones added by hand, read through the one Android source, then
 * brought into the provider store so they join the unified Library as it grows (slice 1). A partial read lists what it
 * read; nothing is ever removed by a read (INV-504). Blocking; call it off the main thread.
 */
internal object AndroidGameList {
    private data class Discovery(val groups: List<AndroidGameGroup>, val sync: NativeGameSyncResult?)

    suspend fun read(context: Context): List<AndroidGameRow> =
        discover(context, publishImports = true).groups.mapNotNull { group ->
            group.targets.firstOrNull()?.let { AndroidGameRow(group.observedTitle, it) }
        }.sortedBy { it.title.lowercase() }

    private suspend fun discover(context: Context, publishImports: Boolean): Discovery {
        // Emulators tag themselves as games but open games rather than being one (found on the Odin, October 14:
        // AetherSX2, ARMSX2, Dolphin and DraStic listed as Android games). They are left out before anything is admitted
        // or listed; one added by hand stays (baseline 615).
        val inventory = NativeAndroidGames(context).read()
            .leavingOut(excludedPackages(context), AndroidGameChoices(context).added())
        val groups = when (inventory) {
            AndroidGameInventory.Unavailable -> return Discovery(emptyList(), NativeGameSyncResult.Unavailable)
            is AndroidGameInventory.Complete -> inventory.catalog.groups
            is AndroidGameInventory.Partial -> inventory.catalog.groups
        }
        val result = try {
            val synced = NativeGameSync.open(context).sync(inventory)
            // Games newly admitted join the unified index now, not at the next scan, and once a run for games admitted
            // before this run (docs/plans/UNIFIED-LIBRARY-UI.md); on its own job, so the list is never held up by it.
            if (publishImports && synced is NativeGameSyncResult.Done &&
                (synced.imported > 0 || !refreshedThisRun.get())
            ) {
                refreshUnified(context, checkCurrent = canCheckCurrent(synced))
            }
            synced
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
            // The store's copy catches up on the next read; the list below is Android's own answer.
            null
        }
        return Discovery(groups, result)
    }

    internal fun canCheckCurrent(sync: NativeGameSyncResult.Done): Boolean =
        sync.imported == 0 && sync.refused == 0 && !sync.partial

    private val refreshing = MutableStateFlow(false)
    private val pendingRefresh = java.util.concurrent.atomic.AtomicReference<ProviderRefresh?>(null)
    private val refreshScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /**
     * One unified refresh at a time; a failed one is left for the next scan, which publishes the index anyway. The
     * Library's kept lists (shortcuts, Steam) use it too after a new admission.
     */
    internal fun refreshUnified(context: Context, discover: Boolean = false, checkCurrent: Boolean = false) {
        val request = when {
            discover -> ProviderRefresh.DISCOVER
            checkCurrent -> ProviderRefresh.CHECK
            else -> ProviderRefresh.PUBLISH
        }
        pendingRefresh.updateAndGet { request.merge(it) }
        startRefreshWorker(context.applicationContext)
    }

    private fun startRefreshWorker(app: Context) {
        if (!refreshing.compareAndSet(false, true)) return
        refreshScope.launch {
            try {
                while (true) {
                    val request = pendingRefresh.getAndSet(null) ?: break
                    // A manually added app may never have been imported. Publishing alone cannot create its card.
                    val unchanged = request.canSkip(
                        discover = { discover(app, publishImports = false).sync },
                        current = { UnifiedLibraryRefresh.currentForInventory(app, unifiedLeftOut(app)) },
                    )
                    if (unchanged) {
                        refreshedThisRun.set(true)
                        continue
                    }
                    val outcome = UnifiedLibraryRefresh.now(app, unifiedLeftOut(app))
                    if (outcome == UnifiedLibraryRefresh.Outcome.PUBLISHED) {
                        refreshedThisRun.set(true)
                    }
                    notePublished(outcome)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            } finally {
                refreshing.value = false
                // A producer may have observed this worker between the last empty poll and release.
                if (pendingRefresh.get() != null) startRefreshWorker(app)
            }
        }
    }

    private val refreshedThisRun = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * How many times this process has published the unified index (INV-747): the open Library reloads on each, since its
     * change watch reads only the scanned library's clocks (the Thor, 2026-11-03: Find games' titles waited for a restart).
     */
    private val published = MutableStateFlow(0L)
    val unifiedPublished: StateFlow<Long> get() = published

    internal fun notePublished(outcome: UnifiedLibraryRefresh.Outcome) {
        if (outcome == UnifiedLibraryRefresh.Outcome.PUBLISHED) published.update { it + 1 }
    }

    /** A refused read during startup may race publication. A failed or stalled refresh still offers Retry. */
    internal suspend fun publicationSuperseded(
        before: Long,
        running: StateFlow<Boolean> = refreshing,
        sequence: StateFlow<Long> = unifiedPublished,
        limitMs: Long = 6_000L,
    ): Boolean {
        if (sequence.value == before && running.value) {
            withTimeoutOrNull(limitMs) { running.first { !it } }
        }
        return sequence.value != before
    }

    @Volatile private var emulatorList: Set<String>? = null

    /** The Apps dialog, fallback Android list and unified index must agree about removable games. */
    internal fun excludedPackages(context: Context): Set<String> =
        emulatorPackages(context) + PcSteamCatalog.LAUNCHER_PACKAGES + NativePortsStore(context).hiddenPackages()

    /**
     * What the unified Library leaves out (INV-540): emulators and PC/streaming launchers (unless added by hand),
     * apps the user explicitly removed from the Library/Native Ports shelf, and packages uninstalled from Android.
     */
    internal fun unifiedLeftOut(context: Context): UnifiedLibraryLeftOut {
        val app = context.applicationContext
        val excluded = excludedPackages(app)
        val addedByHand = AndroidGameChoices(app).added()
        val mySerial = runCatching {
            app.getSystemService(android.os.UserManager::class.java)
                ?.getSerialNumberForUser(android.os.Process.myUserHandle())
        }.getOrNull()
        val installedCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        return UnifiedLibraryLeftOut { locator ->
            val pkg = locator.packageName
            val keptByHand = (pkg to locator.userSerial) in addedByHand
            val excludedApp = pkg in excluded && !keptByHand
            val uninstalled = (mySerial == null || locator.userSerial == mySerial) &&
                !installedCache.computeIfAbsent(pkg) { NativePortsCatalog.isPackageInstalled(app, it) }
            excludedApp || uninstalled
        }
    }

    /** Goldenage's own route packages and the bundled emulator list (assets/emulator-packages.txt, baseline 615). */
    internal fun emulatorPackages(context: Context,
        borrowed: () -> Boolean = { BorrowedEmulatorPackages.installed(context) }): Set<String> {
        val ordinary = emulatorList ?: run {
            val bundled = try {
                context.assets.open(EMULATOR_LIST).bufferedReader().useLines { lines ->
                    lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
                }
            } catch (_: IOException) { emptySet() }
            val routes = EmulatorRoutes.ALL.map { it.packageName }
            val catalog = EmulatorUpdateCatalog.ENTRIES.map { it.packageName }
            (bundled + routes + catalog).filterNot(BorrowedEmulatorPackages::conditional)
                .toSet().also { emulatorList = it }
        }
        return if (borrowed()) ordinary + BorrowedEmulatorPackages.PACKAGE else ordinary
    }

    private const val EMULATOR_LIST = "emulator-packages.txt"
}

/**
 * Android in the Library (IMP-07.07 slice 2): the installed Android games, each with its own launcher icon until
 * artwork is added (INV-502), started only from a press while Goldenage is in front through the exact component and
 * profile (INV-501). A refusal is said on the row's line, never claimed as playing.
 */
@Composable
internal fun AndroidGamesPanel(theme: Theme, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val icons = remember { AndroidGameIcons(context) }
    val starts = remember { AndroidGameStarts(PlatformAndroidGameStartPort(context)) { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) } }
    var games by remember { mutableStateOf<List<AndroidGameRow>?>(null) }
    var status by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        games = withContext(Dispatchers.IO) {
            try { AndroidGameList.read(context) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LibraryDialogInput()
        RegisterLocalCompanionInput()
        Column(Modifier.widthIn(max = 640.dp).padding(16.dp)
            .themedSurface(theme)
            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Copy(stringResource(R.string.android_games_title), theme, MetricRole.TITLE, ColorRole.ACCENT) }
                Action(stringResource(R.string.reel_close), theme, compact = true, action = onClose)
            }
            status?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (val list = games) {
                    null -> Copy(stringResource(R.string.android_games_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    else -> if (list.isEmpty()) Copy(stringResource(R.string.android_games_empty), theme, MetricRole.CAPTION, ColorRole.MUTED)
                    else list.forEach { game ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            AndroidGameIcon(icons, game.locator)
                            Action(game.title, theme, Modifier.weight(1f)) {
                                status = when (val started = starts.start(game.locator)) {
                                    AndroidGameStart.HandoffSent -> { onClose(); null }
                                    is AndroidGameStart.Refused -> refusalText(started.reason)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The app's own icon at the row's size, read off the main thread; nothing shown while it loads or when it fails. */
@Composable
private fun AndroidGameIcon(icons: AndroidGameIcons, locator: AndroidGameLocator) {
    val sizePx = with(LocalDensity.current) { ICON.dp.roundToPx() }
    val look by com.goldenageretro.launcher.appearance.Appearance.shown.collectAsState()
    val iconChanges by com.goldenageretro.launcher.appearance.IconPacks.changes.collectAsState()
    val bitmap by produceState<android.graphics.Bitmap?>(null, locator, sizePx, look.iconDependency, iconChanges) {
        value = null
        value = withContext(Dispatchers.IO) { icons.icon(locator, sizePx) }
    }
    bitmap?.let { Image(it.asImageBitmap(), null, Modifier.size(ICON.dp)) }
}

internal fun refusalText(reason: AndroidGameRefusal): Int = when (reason) {
    AndroidGameRefusal.NOT_IN_FRONT -> R.string.android_games_not_in_front
    AndroidGameRefusal.UNAVAILABLE -> R.string.android_games_unavailable
    AndroidGameRefusal.NOT_ALLOWED -> R.string.android_games_not_allowed
    AndroidGameRefusal.FAILED -> R.string.android_games_failed
}

private const val ICON = 40
