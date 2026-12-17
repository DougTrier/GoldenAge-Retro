/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.Panel
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.tight
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * Serializes backup restore execution and binds each confirmed restore to an immutable snapshot of [selected] sections
 * captured before coroutine dispatch so toggles during suspension cannot alter scope (INV-5D-02).
 */
internal class BackupRestoreCoordinator {
    private val lock = Mutex()

    data class Outcome(
        val results: List<SectionResult>?,
        val failure: Backups.Failure?,
    )

    suspend fun runRestore(
        selectedSnapshot: Set<BackupSection>,
        execute: suspend (Set<BackupSection>, (Backups.Failure) -> Unit) -> List<SectionResult>?,
    ): Outcome {
        val frozen = selectedSnapshot.toSet()
        if (frozen.isEmpty()) return Outcome(null, Backups.Failure.BUSY)
        if (!lock.tryLock()) return Outcome(null, Backups.Failure.BUSY)
        return try {
            var failure: Backups.Failure? = null
            val results = execute(frozen) { failure = it }
            Outcome(results, failure)
        } finally {
            lock.unlock()
        }
    }
}

/**
 * Settings, Backup (IMP-11.01 to IMP-11.04): Back up now writes a new backup file; Restore reads one, checks it whole
 * and shows its sections with their counts, each chosen separately; Restore chosen first keeps a recovery backup of the
 * current state, then reports what was applied, what this device does not have and what failed.
 */
@Composable
internal fun BackupPage(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val coordinator = remember { BackupRestoreCoordinator() }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var staged by remember { mutableStateOf<StagedBackup?>(null) }
    var chosen by remember { mutableStateOf(emptySet<BackupSection>()) }
    var results by remember { mutableStateOf<List<SectionResult>?>(null) }
    val resources = androidx.compose.ui.platform.LocalResources.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || busy) return@rememberLauncherForActivityResult
        busy = true; results = null; staged = null; status = null
        scope.launch {
            try {
                val (read, refusal) = withContext(Dispatchers.IO) { Backups.stage(context, uri) }
                staged = read
                chosen = read?.sections?.keys?.filter { it != BackupSection.FOLDERS }?.toSet().orEmpty()
                status = refusal?.let { resources.getString(refusalText(it)) }
            } finally {
                busy = false
            }
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Panel(theme) {
            Copy(stringResource(R.string.backup_title), theme, MetricRole.TITLE, ColorRole.ACCENT)
            Copy(stringResource(R.string.backup_subtitle), theme, MetricRole.CAPTION, ColorRole.MUTED)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(theme.tight()), verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                Action(stringResource(R.string.backup_now), theme, compact = true, primary = true) {
                    if (busy) return@Action
                    busy = true; status = null
                    scope.launch {
                        try {
                            var why: Backups.Failure? = null
                            val counts = withContext(Dispatchers.IO) { Backups.export(context) { why = it } }
                            status = when {
                                counts != null -> resources.getString(R.string.backup_written, counts.values.sum())
                                why == Backups.Failure.TOO_LARGE -> resources.getString(R.string.backup_too_large_to_write)
                                else -> resources.getString(R.string.backup_not_written)
                            }
                        } finally {
                            busy = false
                        }
                    }
                }
                Action(stringResource(R.string.backup_restore), theme, compact = true) {
                    if (!busy) picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                }
            }
            if (busy) Copy(stringResource(R.string.backup_working), theme, MetricRole.CAPTION, ColorRole.MUTED)
            status?.let { Copy(it, theme, MetricRole.CAPTION, ColorRole.ACCENT) }
        }
        staged?.let { backup ->
            Panel(theme) {
                Copy(stringResource(R.string.backup_preview, DateFormat.getDateTimeInstance().format(Date(backup.created)), backup.appVersion),
                    theme, MetricRole.HEAD)
                Copy(stringResource(R.string.backup_preview_line), theme, MetricRole.CAPTION, ColorRole.MUTED)
                backup.sections.keys.forEach { section ->
                    val count = backup.counts[section] ?: 0
                    if (section == BackupSection.FOLDERS) {
                        Copy(stringResource(R.string.backup_folders, count), theme, MetricRole.CAPTION)
                    } else {
                        val on = section in chosen
                        val state = stringResource(if (on) R.string.panels_on else R.string.panels_off)
                        Action("${stringResource(sectionName(section))} ($count): $state", theme, Modifier.fillMaxWidth()) {
                            if (busy) return@Action
                            chosen = if (on) chosen - section else chosen + section
                        }
                    }
                }
                Action(stringResource(R.string.backup_restore_chosen), theme, Modifier.fillMaxWidth(), primary = true) {
                    val selectedSnapshot = chosen.toSet()
                    if (busy || selectedSnapshot.isEmpty()) return@Action
                    busy = true
                    scope.launch {
                        try {
                            val outcome = coordinator.runRestore(selectedSnapshot) { frozen, onFailure ->
                                withContext(NonCancellable + Dispatchers.IO) {
                                    Backups.restore(context, backup, frozen, onFailure)
                                }
                            }
                            if (outcome.results == null) {
                                status = when (outcome.failure) {
                                    Backups.Failure.TOO_LARGE -> resources.getString(R.string.backup_no_recovery_too_large)
                                    Backups.Failure.BUSY -> resources.getString(R.string.backup_working)
                                    null -> resources.getString(R.string.backup_no_recovery)
                                }
                            } else {
                                results = outcome.results
                                staged = null
                            }
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        }
        results?.let { list ->
            Panel(theme) {
                Copy(stringResource(R.string.backup_results), theme, MetricRole.HEAD)
                list.forEach { result ->
                    Copy(stringResource(R.string.backup_result_line, stringResource(sectionName(result.section)), result.applied,
                        result.notFound, result.failed), theme, MetricRole.CAPTION)
                    // Named, never a bare failure count: the device keeps at most so many collections (INV-614).
                    if (result.full > 0) Copy(pluralStringResource(R.plurals.backup_collections_full, result.full, result.full,
                        com.goldenageretro.persistence.LibraryCollections.MAX_COLLECTIONS.toInt()), theme, MetricRole.CAPTION)
                }
                Copy(stringResource(R.string.backup_recovery_kept), theme, MetricRole.CAPTION, ColorRole.MUTED)
            }
        }
    }
}

private fun sectionName(section: BackupSection): Int = when (section) {
    BackupSection.APPEARANCE -> R.string.backup_section_appearance
    BackupSection.SETTINGS -> R.string.backup_section_settings
    BackupSection.FAVORITES -> R.string.backup_section_favorites
    BackupSection.HIDDEN -> R.string.backup_section_hidden
    BackupSection.COLLECTIONS -> R.string.backup_section_collections
    BackupSection.ANDROID_GAMES -> R.string.backup_section_android
    BackupSection.CUSTOM_SOURCE -> R.string.backup_section_custom
    BackupSection.FOLDERS -> R.string.backup_section_folders
    BackupSection.GAME_EDITS -> R.string.backup_section_game_edits
}

private fun refusalText(refusal: BackupRefusal): Int = when (refusal) {
    BackupRefusal.NotABackup -> R.string.backup_not_backup
    BackupRefusal.Newer -> R.string.backup_newer
    BackupRefusal.Damaged -> R.string.backup_damaged
    BackupRefusal.TooLarge -> R.string.backup_too_large
    BackupRefusal.Unsafe -> R.string.backup_unsafe
}
