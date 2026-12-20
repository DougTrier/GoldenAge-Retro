/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import com.goldenageretro.launcher.BindSettingsDeckDialog
import com.goldenageretro.launcher.storage.BoundedRead
import com.goldenageretro.launcher.storage.ListEdit
import com.goldenageretro.launcher.storage.OwnedDownloads
import com.goldenageretro.launcher.storage.StoredListFile
import com.goldenageretro.launcher.themedSurface
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.AtomicFile
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.window.DialogProperties
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.ink
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.OptionsOutcome
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * One emulator's control guidance (IMP-26.08; EMULATOR-CONTROLS.md): where its per-game, per-system and global controls
 * are set, and how a mapping kit gets in. [checkedVersion] is the emulator version it was checked against; null until
 * checked on a device, so it reads as not checked for any version (INV-149).
 */
internal data class ControlsGuide(val name: String, val checkedVersion: String?, val game: String, val system: String,
    val everything: String, val importNote: String, val source: String, val setupNote: String)

/** A shipped mapping kit: for one emulator on one device model, checked with one emulator version. */
internal data class MappingKit(val packageName: String, val emulator: String, val model: String, val checkedVersion: String,
    val asset: String, val fileName: String)

/** How a guide's version reads for the installed emulator. */
internal sealed interface GuideVersion {
    data class Checked(val version: String) : GuideVersion
    data class NotChecked(val installed: String?) : GuideVersion
}

/**
 * The shipped guidance table and kit index, read from the app's own assets. This dialog only explains the controls.
 * It cannot apply a profile (INV-147) or change a game's route (INV-148).
 */
internal object ControlsGuidance {
    @Volatile private var guides: Map<String, ControlsGuide>? = null
    @Volatile private var kits: List<MappingKit>? = null

    fun guide(context: Context, packageName: String): ControlsGuide? = (guides ?: load(context).also { guides = it })[packageName]

    private fun load(context: Context): Map<String, ControlsGuide> = try {
        val json = JSONObject(context.assets.open("controls-guidance.json").use { String(it.readBytes(), Charsets.UTF_8) })
        val list = json.getJSONArray("emulators")
        buildMap {
            for (index in 0 until list.length()) {
                val entry = list.getJSONObject(index)
                val guide = ControlsGuide(entry.getString("name"),
                    if (entry.isNull("checkedVersion")) null else entry.getString("checkedVersion"),
                    entry.optString("game"), entry.optString("system"), entry.optString("everything"),
                    entry.optString("importNote"), entry.optString("source"), entry.optString("setupNote"))
                val packages = entry.getJSONArray("packages")
                for (p in 0 until packages.length()) put(packages.getString(p), guide)
            }
        }
    } catch (_: IOException) { emptyMap() } catch (_: JSONException) { emptyMap() }

    /** Kits for [packageName] on this device's model; none ship until a device and emulator version are tested. */
    fun kits(context: Context, packageName: String): List<MappingKit> =
        (kits ?: loadKits(context).also { kits = it }).filter { it.packageName == packageName && it.model == Build.MODEL }

    private fun loadKits(context: Context): List<MappingKit> = try {
        val list = JSONObject(context.assets.open("mapping-kits.json").use { String(it.readBytes(), Charsets.UTF_8) }).getJSONArray("kits")
        (0 until list.length()).map { index ->
            val kit = list.getJSONObject(index)
            MappingKit(kit.getString("package"), kit.getString("emulator"), kit.getString("model"),
                kit.getString("checkedVersion"), kit.getString("asset"), kit.getString("fileName"))
        }
    } catch (_: IOException) { emptyList() } catch (_: JSONException) { emptyList() }

    fun installedVersion(context: Context, packageName: String): String? = try {
        context.packageManager.getPackageInfo(packageName, 0).versionName
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }

    fun version(guide: ControlsGuide, installed: String?): GuideVersion =
        if (guide.checkedVersion != null && guide.checkedVersion == installed) GuideVersion.Checked(guide.checkedVersion)
        else GuideVersion.NotChecked(installed)

    /** Only the package Play would use without asking for a choice (INV-819). */
    suspend fun emulatorOf(context: Context, gameId: String, platformId: String): String? {
        val read = GameLauncher.open(context).use { it.readOptions(LaunchTarget(gameId, platformId)) }
        return (read as? OptionsOutcome.Ready)?.choices?.directPlayOption?.packageName
    }

    /** Display label of the direct-play route shown on the game card footer (INV-ONB-14). */
    suspend fun emulatorLabelOf(context: Context, gameId: String, platformId: String): String? {
        val read = GameLauncher.open(context).use { it.readOptions(LaunchTarget(gameId, platformId)) }
        return (read as? OptionsOutcome.Ready)?.choices?.directPlayOption?.label
    }
}

/**
 * Writes a mapping kit as a new file into Download/Goldenage/Button mappings/<Emulator>/<Device>/ (INV-158): Android
 * names a colliding file anew, so nothing existing is ever overwritten, and nothing is written into an emulator's own
 * folders (INV-147). The person imports it with the emulator's own feature.
 */
internal object MappingKitWriter {
    fun write(context: Context, kit: MappingKit): Boolean {
        val bytes = try { context.assets.open(kit.asset).use { it.readBytes() } } catch (_: IOException) { return false }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, kit.fileName)
            put(MediaStore.Downloads.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOWNLOADS}/Goldenage/Button mappings/${safe(kit.emulator)}/${safe(kit.model)}")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = OwnedDownloads.insert(context, values) ?: return false
        return try {
            resolver.openOutputStream(uri, "w")?.use { it.write(bytes) } ?: throw IOException("no stream")
            // Written only once it is visible (the sweep after Codex's eighteenth re-audit, 18-06's pattern).
            check(OwnedDownloads.publish(context, uri))
            true
        } catch (_: Exception) {
            // A half-written kit is removed while still pending; one already published whole is kept and written.
            OwnedDownloads.settle(context, uri) == OwnedDownloads.State.VISIBLE
        }
    }

    private fun safe(name: String) = name.replace(Regex("[^A-Za-z0-9 ._-]"), "_").take(64)
}

/** Emulators whose kit note the person has dismissed: shown once per emulator, never again after (EMULATOR-CONTROLS.md). */
internal class KitNotes(context: Context) {
    private val file = KeptAtomicFile(File(context.applicationContext.filesDir, "mapping-kit-notes"))

    // Read before the write starts and read back after (the pre-audit sweep before Codex's fourteenth re-audit): a read
    // between Android's own AtomicFile startWrite and finishWrite deleted the file being written, so every dismissal
    // after the first was said kept and never was. A file that cannot be read is never written over (INV-854).
    private val list = StoredListFile(LOCK, { BoundedRead.atomic(file, MAX_BYTES) },
        { BoundedRead.replaceChecked(file, it, MAX_BYTES) },
        { bytes -> String(bytes, Charsets.UTF_8).lines().filter { it.isNotBlank() } },
        { rows -> rows.joinToString("\n").toByteArray(Charsets.UTF_8) })

    fun dismissed(): Set<String> = list.read().rows.toSet()

    fun dismiss(packageName: String): Boolean =
        list.edit { rows -> if (packageName in rows) rows else rows + packageName } == ListEdit.SAVED

    private companion object {
        val LOCK = Any()
        const val MAX_BYTES = 1 shl 20
    }
}

/** What the Controls dialog found for the game. */
private sealed interface ControlsState {
    data object Reading : ControlsState
    data object NoRoute : ControlsState
    data class NoGuide(val packageName: String) : ControlsState
    data class Guide(val packageName: String, val guide: ControlsGuide, val version: GuideVersion, val kits: List<MappingKit>,
        val noteDue: Boolean) : ControlsState
}

/**
 * "Controls for this game" (IMP-26.08): where the game's own emulator sets per-game, per-system and global controls,
 * with the emulator version the guidance was checked against, or "not checked for this version" (INV-149); a mapping
 * kit for this device when one ships, saved as a new file for the person to import (INV-147, INV-158).
 */
@Composable
internal fun ControlsForGameDialog(theme: Theme, gameId: String, platformId: String, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var state by remember(gameId, platformId) { mutableStateOf<ControlsState>(ControlsState.Reading) }
    var kitStatus by remember(gameId, platformId) { mutableStateOf<Int?>(null) }
    LaunchedEffect(gameId, platformId) {
        state = withContext(Dispatchers.IO) {
            val packageName = try { ControlsGuidance.emulatorOf(context, gameId, platformId) }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            when {
                packageName == null -> ControlsState.NoRoute
                else -> ControlsGuidance.guide(context, packageName)?.let { guide ->
                    val kits = ControlsGuidance.kits(context, packageName)
                    ControlsState.Guide(packageName, guide, ControlsGuidance.version(guide, ControlsGuidance.installedVersion(context, packageName)),
                        kits, kits.isNotEmpty() && packageName !in KitNotes(context).dismissed())
                } ?: ControlsState.NoGuide(packageName)
            }
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BindSettingsDeckDialog()
        Column(Modifier.widthIn(max = 600.dp).padding(16.dp)
            .themedSurface(theme)
            .border(theme.metric(MetricRole.OUTLINE).dp, theme.ink(ColorRole.ACCENT), RoundedCornerShape(theme.metric(MetricRole.CORNER).dp))
            .padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Copy(stringResource(R.string.controls_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
            when (val shown = state) {
                ControlsState.Reading -> Copy(stringResource(R.string.controls_reading), theme, MetricRole.CAPTION, ColorRole.MUTED)
                ControlsState.NoRoute -> Copy(stringResource(R.string.controls_no_route), theme, MetricRole.CAPTION)
                is ControlsState.NoGuide -> Copy(stringResource(R.string.controls_no_guide), theme, MetricRole.CAPTION)
                is ControlsState.Guide -> {
                    val guide = shown.guide
                    val target = EmulatorMappingProfiles.specForPlatform(shown.packageName, platformId)
                    Copy(target?.label ?: guide.name, theme, MetricRole.BODY, ColorRole.TEXT, weight = 600)
                    Copy(when (val version = shown.version) {
                        is GuideVersion.Checked -> stringResource(R.string.controls_checked, version.version)
                        is GuideVersion.NotChecked -> version.installed?.let { stringResource(R.string.controls_not_checked_version, it) }
                            ?: stringResource(R.string.controls_not_checked)
                    }, theme, MetricRole.CAPTION, if (shown.version is GuideVersion.Checked) ColorRole.MUTED else ColorRole.ACCENT)
                    if (guide.game.isNotBlank()) { Copy(stringResource(R.string.controls_this_game), theme, MetricRole.CAPTION, ColorRole.MUTED); Copy(guide.game, theme) }
                    if (guide.system.isNotBlank()) { Copy(stringResource(R.string.controls_this_system), theme, MetricRole.CAPTION, ColorRole.MUTED); Copy(guide.system, theme) }
                    if (guide.everything.isNotBlank()) { Copy(stringResource(R.string.controls_every_game), theme, MetricRole.CAPTION, ColorRole.MUTED); Copy(guide.everything, theme) }
                    val installed = when (val version = shown.version) {
                        is GuideVersion.Checked -> version.version
                        is GuideVersion.NotChecked -> version.installed
                    }
                    if (target != null && !EmulatorMappingProfiles.canRequestControllerTree(target, installed)) {
                        Copy(stringResource(R.string.controls_dolphin_older), theme, MetricRole.CAPTION)
                    } else if (target != null) {
                        if (guide.setupNote.isNotBlank()) Copy(guide.setupNote, theme, MetricRole.CAPTION)
                        Copy(stringResource(R.string.controls_manage_hint, stringResource(R.string.emulators_hub_title),
                            stringResource(R.string.emulators_hub_manage)), theme, MetricRole.CAPTION)
                    }
                    if (shown.kits.isNotEmpty()) {
                        if (shown.noteDue) Copy(stringResource(R.string.controls_kit_ready, guide.name), theme, MetricRole.CAPTION, ColorRole.ACCENT)
                        if (guide.importNote.isNotBlank()) Copy(guide.importNote, theme, MetricRole.CAPTION)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            shown.kits.forEach { kit ->
                                Action(stringResource(R.string.controls_save_kit, kit.checkedVersion), theme, compact = true) {
                                    scope.launch {
                                        val saved = withContext(Dispatchers.IO) { MappingKitWriter.write(context, kit) }
                                        kitStatus = if (saved) R.string.controls_kit_saved else R.string.controls_kit_not_saved
                                    }
                                }
                            }
                            if (shown.noteDue) Action(stringResource(R.string.controls_kit_dismiss), theme, compact = true) {
                                scope.launch {
                                    if (withContext(Dispatchers.IO) { KitNotes(context).dismiss(shown.packageName) }) state = shown.copy(noteDue = false)
                                }
                            }
                        }
                        kitStatus?.let { Copy(stringResource(it), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
                    }
                }
            }
            Action(stringResource(R.string.reel_close), theme, Modifier.fillMaxWidth(), action = onClose)
        }
    }
}
