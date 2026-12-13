/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.edit
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.ControllerMatch
import com.goldenageretro.launcher.controls.ControllerPad
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.EmulatorSafVault
import java.io.IOException
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Persistent first-launch onboarding status (INV-912: never keyed to appVersionCode). */
enum class OnboardingStatus { NOT_STARTED, COMPLETED, DISMISSED }

/** Per-emulator pre-launch update prompt policy (INV-913). */
enum class PreLaunchUpdatePolicy { ASK, DONT_ASK_AGAIN }

/** Per-emulator controller mapping status (INV-913, INV-919). */
enum class EmulatorMappingStatus { NEVER_PROMPTED, MAPPED, DONT_ASK_AGAIN }

internal enum class ControlsOperation { PICK_FOLDER, WRONG_FOLDER, NO_BACKUP, RESTORE, SECONDARY, APPLY }

/** A manual choice follows the user. A catalog hint belongs only to the currently detected pad. */
internal class ControllerLayoutChoice(saved: ControllerFaceLayout?, match: ControllerMatch?) {
    val pad = match?.controller
    val layout = saved ?: match?.takeUnless { it.needsBottomButtonProbe }?.inferredLayout
        ?: ControllerFaceLayout.NINTENDO

    /** Keep only a comparison digest across the system picker, even if Android recreates the activity. */
    fun reviewKey(): String {
        val identity = listOf(
            layout.name, pad?.id, pad?.controllerNumber, pad?.vendorId, pad?.productId, pad?.name, pad?.descriptor,
            pad?.supportedKeys?.sorted(), pad?.motionAxes?.sorted(), pad?.motionAxisSources?.toSortedMap(),
        ).joinToString("\u0000")
        return EmulatorSafVault.sha256Hex(identity.toByteArray())
    }

    fun requireReviewed(key: String?) {
        if (key != reviewKey()) throw ControllerPad.Unavailable()
    }
}

/** Durable checkpoint so returning from external installers or force-stop resumes the exact setup place. */
data class SetupResumeCheckpoint(
    val stepName: String,
    val getMoreOpen: Boolean = false,
    val controlTargetIndex: Int = 0,
    /** Only comparison digests. Null means an older numeric checkpoint still needs its first discovery. */
    val handledProfiles: List<String>? = null,
)

private fun JSONObject.handledProfiles(): List<String>? {
    if (!has("handledProfiles")) return null
    // An unreadable new list cannot grant permission to skip a row by its old position.
    val entries = optJSONArray("handledProfiles") ?: return emptyList()
    if (entries.length() > MAX_HANDLED_PROFILES) return emptyList()
    return List(entries.length()) { entries.opt(it) as? String ?: return emptyList() }
        .takeIf { it.all(::isProfileDigest) } ?: emptyList()
}

private fun isProfileDigest(value: String) =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

/** Bound retained progress across repeated reinstalls. Forgetting old completions only offers them again. */
internal const val MAX_HANDLED_PROFILES = 64

/** Durable per-emulator automation record surviving both app and emulator upgrades. */
data class EmulatorAutomationRecord(
    val packageName: String,
    val mappingStatus: EmulatorMappingStatus = EmulatorMappingStatus.NEVER_PROMPTED,
    val mappedFirstInstallTime: Long = 0L,
    val mappedControllerKey: String = "",
    val mappedLayout: String = "",
    val mappedSecondaryOnly: Boolean = false,
    val lastBackupRelPath: String? = null,
    val updatePolicy: PreLaunchUpdatePolicy = PreLaunchUpdatePolicy.ASK,
    val dismissedUpdateVersion: String? = null,
    val primarySha256: String? = null,
    val secondarySha256: String? = null,
    val lastEditedBackupRelPath: String? = null,
    val controlsPending: Boolean = false,
    val pendingDisplacedBackupRelPath: String? = null,
    val controlsPrimaryPath: String? = null,
    val controlsSecondaryPath: String? = null,
    /** A restore may confirm the backup folder without choosing it for new profiles. */
    val controlsNeedFolderChoice: Boolean = false,
)

/**
 * Pure decision helper for upgrade-safe onboarding and pre-launch policies (INV-912, INV-913, INV-919).
 */
internal object DeviceSetupDecisions {

    /** A persisted grant can survive the emulator. Only a known, matching install can reuse the choice. */
    fun controlsBelongTo(record: EmulatorAutomationRecord, installedAt: Long, restore: Boolean = false): Boolean =
        installedAt > 0L && record.mappedFirstInstallTime == installedAt &&
            (restore || !record.controlsNeedFolderChoice)

    /** A restore that needs a new grant must resume that same restore on the original tree. */
    fun controlsOperation(
        record: EmulatorAutomationRecord,
        restore: Boolean,
        savedTree: String?,
        selectedTree: String?,
        hasSavedAccess: Boolean,
    ): ControlsOperation = when {
        restore && record.lastBackupRelPath.isNullOrBlank() &&
            record.lastEditedBackupRelPath.isNullOrBlank() -> ControlsOperation.NO_BACKUP
        selectedTree == null && (savedTree == null || !hasSavedAccess) -> ControlsOperation.PICK_FOLDER
        selectedTree != null && savedTree != null && selectedTree != savedTree &&
            (restore || record.controlsPending || !record.lastBackupRelPath.isNullOrBlank() ||
                !record.lastEditedBackupRelPath.isNullOrBlank()) -> ControlsOperation.WRONG_FOLDER
        restore -> ControlsOperation.RESTORE
        record.mappedSecondaryOnly -> ControlsOperation.SECONDARY
        else -> ControlsOperation.APPLY
    }

    /** Reapplying over our own controls must not replace the original user's restore point. */
    fun backupForMapping(previous: String?, savedTree: String?, targetTree: String, newBackup: String?): String? =
        previous?.takeIf { it.isNotBlank() && savedTree == targetTree } ?: newBackup

    fun afterRestore(record: EmulatorAutomationRecord): EmulatorAutomationRecord = record.copy(
        mappingStatus = EmulatorMappingStatus.DONT_ASK_AGAIN,
        mappedFirstInstallTime = 0L,
        mappedControllerKey = "",
        mappedLayout = "",
        mappedSecondaryOnly = false,
        lastBackupRelPath = null,
        lastEditedBackupRelPath = null,
        primarySha256 = null,
        controlsPrimaryPath = null,
        controlsSecondaryPath = null,
        secondarySha256 = null,
        controlsPending = false,
        pendingDisplacedBackupRelPath = null,
    )

    /**
     * INV-912: Existing users who already have ROM folders or library games NEVER see first-run
     * onboarding after an app update; onboarding only auto-opens when status is NOT_STARTED AND library is empty.
     */
    fun shouldAutoOpenOnboarding(
        storedStatus: OnboardingStatus?,
        hasExistingFoldersOrGames: Boolean,
    ): Boolean {
        if (storedStatus == OnboardingStatus.COMPLETED || storedStatus == OnboardingStatus.DISMISSED) return false
        if (hasExistingFoldersOrGames) return false
        return true
    }

    /**
     * INV-919: If an emulator was uninstalled and reinstalled (changing `firstInstallTime` or revoking
     * its persisted SAF grant), reset ONLY that single emulator's mapping state so Just-In-Time recovery works.
     */
    fun effectiveMappingStatus(
        record: EmulatorAutomationRecord,
        currentFirstInstallTime: Long,
        hasPersistedSafGrant: Boolean,
    ): EmulatorMappingStatus {
        if (record.controlsPending) return EmulatorMappingStatus.DONT_ASK_AGAIN
        if (record.mappingStatus != EmulatorMappingStatus.MAPPED) return record.mappingStatus
        if (!controlsBelongTo(record, currentFirstInstallTime) || !hasPersistedSafGrant) {
            return EmulatorMappingStatus.NEVER_PROMPTED
        }
        return EmulatorMappingStatus.MAPPED
    }

    /**
     * INV-913: Pre-launch update prompt fires ONLY when a verified newer version is cached, policy is ASK,
     * and the user did not already decline that exact version string via "Don't update".
     */
    fun shouldOfferPreLaunchUpdate(
        record: EmulatorAutomationRecord,
        installedVersionName: String,
        cachedRelease: CachedEmulatorRelease?,
    ): Boolean {
        if (cachedRelease == null) return false
        if (record.updatePolicy == PreLaunchUpdatePolicy.DONT_ASK_AGAIN) return false
        val latest = cachedRelease.latestVersionName.trim()
        if (latest.isEmpty() || latest.equals(installedVersionName.trim(), ignoreCase = true)) return false
        if (record.dismissedUpdateVersion != null &&
            record.dismissedUpdateVersion.equals(latest, ignoreCase = true)
        ) {
            return false
        }
        if (EmulatorUpdateCatalog.compareVersionStrings(latest, installedVersionName) <= 0) return false
        return true
    }

    /** True when a saved SAF grant can update an emulator mapped to another A/B face layout. */
    fun needsLayoutUpdate(
        record: EmulatorAutomationRecord,
        desiredLayout: ControllerFaceLayout,
        hasPersistedSafGrant: Boolean,
    ): Boolean {
        if (!hasPersistedSafGrant || record.controlsPending ||
            record.mappingStatus != EmulatorMappingStatus.MAPPED) return false
        if (record.mappedLayout.isBlank()) return false
        return !record.mappedLayout.equals(desiredLayout.name, ignoreCase = true)
    }
}

/**
 * Upgrade-safe local preferences store for onboarding, per-emulator mapping receipts, and cached update status.
 */
internal class DeviceSetupStore(
    context: Context,
    private val readInstallTime: ((String) -> Long)? = null,
) {
    private val app = context.applicationContext
    private val prefs: SharedPreferences =
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun onboardingStatus(): OnboardingStatus? {
        val raw = prefs.getString(KEY_ONBOARDING_STATUS, null) ?: return null
        return OnboardingStatus.entries.firstOrNull { it.name == raw }
    }

    fun setOnboardingStatus(status: OnboardingStatus) {
        prefs.edit { putString(KEY_ONBOARDING_STATUS, status.name) }
    }

    fun savedFaceLayout(): ControllerFaceLayout? {
        val raw = prefs.getString(KEY_FACE_LAYOUT, null)
        return ControllerFaceLayout.entries.firstOrNull { it.name == raw }
    }

    fun controllerLayout(match: ControllerMatch?) = ControllerLayoutChoice(savedFaceLayout(), match)

    fun preferredFaceLayout(): ControllerFaceLayout = controllerLayout(null).layout

    fun setPreferredFaceLayout(layout: ControllerFaceLayout) {
        prefs.edit { putString(KEY_FACE_LAYOUT, layout.name) }
    }

    /** Persists the active setup location asynchronously so returning from installers resumes here. */
    fun saveResumeCheckpoint(checkpoint: SetupResumeCheckpoint) {
        // A step or installer transition can happen before the first discovery has returned.
        val progress = checkpoint.handledProfiles ?: pendingResumeCheckpoint()?.handledProfiles
        val obj = JSONObject().apply {
            put("stepName", checkpoint.stepName)
            put("getMoreOpen", checkpoint.getMoreOpen)
            put("controlTargetIndex", checkpoint.controlTargetIndex)
            progress?.let { handled ->
                val digests = handled.filter(::isProfileDigest).distinct().takeLast(MAX_HANDLED_PROFILES)
                put("handledProfiles", JSONArray(digests))
            }
        }
        prefs.edit { putString(KEY_RESUME_CHECKPOINT, obj.toString()) }
    }

    fun pendingResumeCheckpoint(): SetupResumeCheckpoint? {
        val raw = prefs.getString(KEY_RESUME_CHECKPOINT, null) ?: return null
        return try {
            val obj = JSONObject(raw)
            val step = obj.optString("stepName").ifBlank { return null }
            SetupResumeCheckpoint(
                stepName = step,
                getMoreOpen = obj.optBoolean("getMoreOpen", false),
                controlTargetIndex = obj.optInt("controlTargetIndex", 0).coerceAtLeast(0),
                handledProfiles = obj.handledProfiles(),
            )
        } catch (_: Exception) {
            null
        }
    }

    fun clearResumeCheckpoint() {
        prefs.edit { remove(KEY_RESUME_CHECKPOINT) }
    }

    /** Silently migrates existing users upgrading from prior versions so onboarding never ambushes them (INV-912). */
    fun ensureExistingUserMigrated(hasExistingFoldersOrGames: Boolean): Boolean {
        val current = onboardingStatus()
        if (current == null && hasExistingFoldersOrGames) {
            setOnboardingStatus(OnboardingStatus.COMPLETED)
            return false
        }
        return DeviceSetupDecisions.shouldAutoOpenOnboarding(current, hasExistingFoldersOrGames)
    }

    fun recordFor(packageName: String): EmulatorAutomationRecord {
        val raw = prefs.getString(KEY_EMU_PREFIX + packageName, null) ?: return EmulatorAutomationRecord(packageName)
        return decodeRecord(packageName, raw) ?: EmulatorAutomationRecord(packageName)
    }

    private fun decodeRecord(packageName: String, raw: String): EmulatorAutomationRecord? {
        return try {
            val obj = JSONObject(raw)
            val status = EmulatorMappingStatus.entries.firstOrNull {
                it.name == obj.optString("mappingStatus")
            } ?: EmulatorMappingStatus.NEVER_PROMPTED
            val installedAt = obj.optLong("mappedFirstInstallTime", 0L)
            val layout = obj.optString("mappedLayout", "")
            EmulatorAutomationRecord(
                packageName = packageName,
                mappingStatus = status,
                mappedFirstInstallTime = installedAt,
                mappedControllerKey = obj.optString("mappedControllerKey", ""),
                mappedLayout = layout,
                mappedSecondaryOnly = obj.optBoolean("mappedSecondaryOnly", false),
                lastBackupRelPath = obj.optString("lastBackupRelPath").ifEmpty { null },
                lastEditedBackupRelPath = obj.optString("lastEditedBackupRelPath").ifEmpty { null },
                primarySha256 = if (obj.has("primarySha256")) obj.getString("primarySha256") else null,
                secondarySha256 = if (obj.has("secondarySha256")) obj.getString("secondarySha256") else null,
                controlsPrimaryPath = obj.optString("controlsPrimaryPath").ifEmpty { null },
                controlsSecondaryPath = obj.optString("controlsSecondaryPath").ifEmpty { null },
                controlsPending = obj.optBoolean("controlsPending", false),
                // Older restores kept a transfer timestamp but no evidence of a new profile destination.
                controlsNeedFolderChoice = if (obj.has("controlsNeedFolderChoice")) {
                    obj.opt("controlsNeedFolderChoice") != false
                } else installedAt > 0L && status != EmulatorMappingStatus.MAPPED && layout.isBlank(),
                pendingDisplacedBackupRelPath = obj.optString("pendingDisplacedBackupRelPath").ifEmpty { null },
                updatePolicy = PreLaunchUpdatePolicy.entries.firstOrNull {
                    it.name == obj.optString("updatePolicy")
                } ?: PreLaunchUpdatePolicy.ASK,
                dismissedUpdateVersion = obj.optString("dismissedUpdateVersion").ifEmpty { null },
            )
        } catch (_: Exception) {
            null
        }
    }

    // Before per-controller profiles, each supported package had just one canonical target.
    private fun canonicalPath(pkg: String): String =
        EmulatorMappingProfiles.includingRestore(pkg)?.primaryRelPath?.joinToString("/").orEmpty()

    private fun destinationKey(pkg: String, tree: String, path: String?): String =
        "inactive_controls:$pkg:${tree.length}:$tree:${path ?: canonicalPath(pkg)}"

    /** Look up the exact primary, without switching the active Restore action or reviving an old update policy. */
    fun recordForDestination(packageName: String, tree: Uri, controlsPrimaryPath: String): EmulatorAutomationRecord =
        synchronized(recordLock) {
            val active = recordFor(packageName)
            val saved = savedSafTreeUri(packageName)
            val target = tree.toString()
            val key = destinationKey(packageName, target, controlsPrimaryPath)
            if (saved != null && key == destinationKey(packageName, saved, active.controlsPrimaryPath)) {
                return@synchronized active
            }
            val raw = prefs.getString(key, null)
            val inactive = when {
                raw != null -> {
                    val prior = decodeRecord(packageName, raw) ?: throw IOException("Invalid stored controls.")
                    val pathKey = destinationKey(packageName, target, prior.controlsPrimaryPath)
                    if (prior.controlsPending || pathKey != key) {
                        throw IOException("The stored controller destination changed.")
                    }
                    prior
                }
                controlsPrimaryPath == canonicalPath(packageName) -> EmulatorAutomationRecord(
                    packageName,
                    lastBackupRelPath = prefs.getString(inactiveBackupKey(packageName, target), null),
                    lastEditedBackupRelPath = prefs.getString(editedBackupKey(packageName, target), null),
                )
                else -> EmulatorAutomationRecord(packageName, controlsPrimaryPath = controlsPrimaryPath)
            }
            inactive.copy(updatePolicy = active.updatePolicy, dismissedUpdateVersion = active.dismissedUpdateVersion)
        }

    /** Commit the requested settings off the UI thread, preserving concurrent changes to the controller receipt. */
    fun updateRecord(packageName: String, transform: (EmulatorAutomationRecord) -> EmulatorAutomationRecord) =
        synchronized(recordLock) {
            val updated = transform(recordFor(packageName))
            require(updated.packageName == packageName)
            saveRecordAndTree(updated, null)
            updated
        }

    private fun saveRecordAndTree(
        record: EmulatorAutomationRecord,
        tree: String?,
        previousTree: String? = null,
        previous: EmulatorAutomationRecord? = null,
    ) {
        val obj = JSONObject().apply {
            put("mappingStatus", record.mappingStatus.name)
            put("mappedFirstInstallTime", record.mappedFirstInstallTime)
            put("mappedControllerKey", record.mappedControllerKey)
            put("mappedLayout", record.mappedLayout)
            put("mappedSecondaryOnly", record.mappedSecondaryOnly)
            put("lastBackupRelPath", record.lastBackupRelPath ?: "")
            put("lastEditedBackupRelPath", record.lastEditedBackupRelPath ?: "")
            put("primarySha256", record.primarySha256)
            put("secondarySha256", record.secondarySha256)
            put("controlsPending", record.controlsPending)
            put("controlsNeedFolderChoice", record.controlsNeedFolderChoice)
            put("controlsPrimaryPath", record.controlsPrimaryPath)
            put("controlsSecondaryPath", record.controlsSecondaryPath)
            put("pendingDisplacedBackupRelPath", record.pendingDisplacedBackupRelPath)
            // A failed commit can update the memory cache. Force each retry to reach disk.
            put("controlsWriteId", UUID.randomUUID().toString())
            put("updatePolicy", record.updatePolicy.name)
            put("dismissedUpdateVersion", record.dismissedUpdateVersion ?: "")
        }
        val editor = prefs.edit().apply {
            putString(KEY_EMU_PREFIX + record.packageName, obj.toString())
            if (tree != null) {
                if (previous != null) {
                    val pkg = record.packageName
                    val key = destinationKey(pkg, tree, record.controlsPrimaryPath)
                    if (previousTree != null) {
                        val old = destinationKey(pkg, previousTree, previous.controlsPrimaryPath)
                        if (old != key) putString(old, prefs.getString(KEY_EMU_PREFIX + pkg, null))
                    }
                    remove(key)
                    if (record.controlsPrimaryPath == null || record.controlsPrimaryPath == canonicalPath(pkg)) {
                        remove(inactiveBackupKey(pkg, tree))
                        remove(editedBackupKey(pkg, tree))
                    }
                }
                putString(KEY_TREE_PREFIX + record.packageName, tree)
            }
        }
        if (!editor.commit()) throw IOException("Could not persist the emulator settings.")
    }

    fun savedSafTreeUri(packageName: String): String? =
        prefs.getString(KEY_TREE_PREFIX + packageName, null)

    private fun inactiveBackupKey(packageName: String, tree: String) = "inactive_backup:$packageName:$tree"
    private fun editedBackupKey(packageName: String, tree: String) = "edited_backup:$packageName:$tree"

    fun firstInstallTime(packageName: String): Long = try {
        readInstallTime?.invoke(packageName) ?: app.packageManager.getPackageInfo(packageName, 0).let {
            if (it.applicationInfo?.enabled == true) it.firstInstallTime else 0L
        }
    } catch (_: PackageManager.NameNotFoundException) {
        0L
    } catch (_: SecurityException) {
        0L
    }

    class InstallationChanged : IOException("The emulator installation changed.")

    /** An uninstalled package and a failed lookup both yield zero. Neither can authorize a write. */
    fun requireInstallation(packageName: String, expectedInstalledAt: Long): Long {
        if (expectedInstalledAt <= 0L || firstInstallTime(packageName) != expectedInstalledAt) {
            throw InstallationChanged()
        }
        return expectedInstalledAt
    }

    /** Persist the recoverable plan before writing either destination. All callers run on I/O. */
    fun saveMapping(
        packageName: String,
        treeUri: Uri,
        controllerName: String?,
        layout: ControllerFaceLayout,
        secondaryOnly: Boolean,
        backupRelPath: String?,
        primarySha256: String? = null,
        secondarySha256: String? = null,
        edited: Boolean = false,
        pending: Boolean = false,
        controlsPrimaryPath: String? = null,
        controlsSecondaryPath: String? = null,
        expectedInstalledAt: Long = firstInstallTime(packageName),
    ) = synchronized(recordLock) {
        require(controlsPrimaryPath == null || controlsPrimaryPath.isNotBlank())
        require(controlsSecondaryPath == null || controlsSecondaryPath.isNotBlank())
        val existing = recordFor(packageName)
        val tree = treeUri.toString()
        val previousTree = savedSafTreeUri(packageName)
        val path = controlsPrimaryPath ?: canonicalPath(packageName)
        val samePath = path == (existing.controlsPrimaryPath ?: canonicalPath(packageName))
        check(!existing.controlsPending || (previousTree == tree && samePath))
        val target = recordForDestination(packageName, treeUri, path)
        val backup = DeviceSetupDecisions.backupForMapping(
            existing.lastBackupRelPath, previousTree?.takeIf { samePath }, tree,
            target.lastBackupRelPath ?: backupRelPath,
        )
        // A retry can archive a partial write or a genuine intervening edit. Both stay in the backup
        // folder. Keep Restore saved edits linked to the file displaced before the interruption.
        val latest = target.pendingDisplacedBackupRelPath ?: when {
            edited && backupRelPath != null && backupRelPath != backup -> backupRelPath
            else -> target.lastEditedBackupRelPath
        }
        val plan = existing.copy(
            mappingStatus = EmulatorMappingStatus.MAPPED,
            mappedFirstInstallTime = requireInstallation(packageName, expectedInstalledAt),
            mappedControllerKey = controllerName ?: "generic",
            mappedLayout = layout.name,
            mappedSecondaryOnly = secondaryOnly,
            lastBackupRelPath = backup,
            lastEditedBackupRelPath = latest,
            primarySha256 = primarySha256,
            secondarySha256 = secondarySha256,
            controlsPending = pending,
            controlsNeedFolderChoice = false,
            controlsPrimaryPath = controlsPrimaryPath,
            controlsSecondaryPath = controlsSecondaryPath,
            pendingDisplacedBackupRelPath = null,
        )
        saveRecordAndTree(plan, tree, previousTree, existing)
        plan
    }

    fun stageRestore(packageName: String, tree: Uri, displacedEdits: String?, digest: String,
        expectedInstalledAt: Long = firstInstallTime(packageName)) =
        synchronized(recordLock) {
            check(savedSafTreeUri(packageName) == tree.toString())
            val existing = recordFor(packageName)
            val plan = DeviceSetupDecisions.afterRestore(existing).copy(
                primarySha256 = digest,
                controlsPrimaryPath = existing.controlsPrimaryPath,
                controlsSecondaryPath = existing.controlsSecondaryPath,
                mappedFirstInstallTime = requireInstallation(packageName, expectedInstalledAt),
                controlsNeedFolderChoice = !DeviceSetupDecisions.controlsBelongTo(existing, expectedInstalledAt),
                lastBackupRelPath = existing.lastBackupRelPath,
                lastEditedBackupRelPath = existing.lastEditedBackupRelPath,
                pendingDisplacedBackupRelPath = existing.pendingDisplacedBackupRelPath ?: displacedEdits,
                controlsPending = true,
            )
            saveRecordAndTree(plan, tree.toString())
            plan
        }

    /** Finalize only the previously staged operation. Keep policy edits made since staging. */
    fun finishControls(plan: EmulatorAutomationRecord, tree: Uri) = synchronized(recordLock) {
        val latest = recordFor(plan.packageName)
        check(plan.controlsPending && savedSafTreeUri(plan.packageName) == tree.toString())
        val merged = plan.copy(
            updatePolicy = latest.updatePolicy, dismissedUpdateVersion = latest.dismissedUpdateVersion,
        )
        check(merged == latest)
        requireInstallation(plan.packageName, plan.mappedFirstInstallTime)
        val done = merged.copy(
            controlsPending = false,
            lastEditedBackupRelPath = merged.pendingDisplacedBackupRelPath ?: merged.lastEditedBackupRelPath,
            pendingDisplacedBackupRelPath = null,
        )
        val result = if (done.mappingStatus != EmulatorMappingStatus.MAPPED && done.lastEditedBackupRelPath == null) {
            DeviceSetupDecisions.afterRestore(done).copy(
                // Keep the restore's installation and its separate restriction on future profile saves.
                mappedFirstInstallTime = done.mappedFirstInstallTime,
                controlsPrimaryPath = done.controlsPrimaryPath, controlsSecondaryPath = done.controlsSecondaryPath,
            )
        } else done
        saveRecordAndTree(result, tree.toString())
        result
    }

    fun cachedRelease(packageName: String): CachedEmulatorRelease? {
        val raw = prefs.getString(KEY_REL_PREFIX + packageName, null) ?: return null
        return try {
            val obj = JSONObject(raw)
            CachedEmulatorRelease(
                packageName = packageName,
                latestVersionName = obj.optString("latestVersionName"),
                latestVersionCode = obj.optLong("latestVersionCode", 0L),
                downloadUrl = obj.optString("downloadUrl"),
                etag = obj.optString("etag").ifEmpty { null },
                checkedAtMs = obj.optLong("checkedAtMs", 0L),
            )
        } catch (_: Exception) {
            null
        }
    }

    fun saveCachedRelease(release: CachedEmulatorRelease) {
        val obj = JSONObject().apply {
            put("latestVersionName", release.latestVersionName)
            put("latestVersionCode", release.latestVersionCode)
            put("downloadUrl", release.downloadUrl)
            put("etag", release.etag ?: "")
            put("checkedAtMs", release.checkedAtMs)
        }
        prefs.edit { putString(KEY_REL_PREFIX + release.packageName, obj.toString()) }
    }

    companion object {
        private val recordLock = Any()
        private const val PREFS_NAME = "goldenage_device_setup_v1"
        private const val KEY_ONBOARDING_STATUS = "onboarding_status"
        private const val KEY_FACE_LAYOUT = "preferred_face_layout"
        private const val KEY_RESUME_CHECKPOINT = "setup_resume_checkpoint"
        private const val KEY_EMU_PREFIX = "emu_rec_"
        private const val KEY_TREE_PREFIX = "saf_tree_"
        private const val KEY_REL_PREFIX = "rel_cache_"
    }
}
