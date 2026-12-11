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
import com.goldenageretro.hardware.ControllerFaceLayout
import org.json.JSONObject

/** Persistent first-launch onboarding status (INV-912: never keyed to appVersionCode). */
enum class OnboardingStatus { NOT_STARTED, COMPLETED, DISMISSED }

/** Per-emulator pre-launch update prompt policy (INV-913). */
enum class PreLaunchUpdatePolicy { ASK, DONT_ASK_AGAIN }

/** Per-emulator controller mapping status (INV-913, INV-919). */
enum class EmulatorMappingStatus { NEVER_PROMPTED, MAPPED, DONT_ASK_AGAIN }

/** Durable checkpoint so returning from external installers or force-stop resumes the exact setup place. */
data class SetupResumeCheckpoint(
    val stepName: String,
    val getMoreOpen: Boolean = false,
    val controlTargetIndex: Int = 0,
)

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
)

/**
 * Pure decision helper for upgrade-safe onboarding and pre-launch policies (INV-912, INV-913, INV-919).
 */
internal object DeviceSetupDecisions {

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
        if (record.mappingStatus != EmulatorMappingStatus.MAPPED) return record.mappingStatus
        val reinstalled = record.mappedFirstInstallTime > 0L &&
            currentFirstInstallTime > 0L &&
            currentFirstInstallTime != record.mappedFirstInstallTime
        if (reinstalled || !hasPersistedSafGrant) {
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

    /** True when an already-mapped emulator used a different A/B face layout and can be updated via saved SAF access. */
    fun needsLayoutUpdate(
        record: EmulatorAutomationRecord,
        desiredLayout: ControllerFaceLayout,
        hasPersistedSafGrant: Boolean,
    ): Boolean {
        if (!hasPersistedSafGrant || record.mappingStatus != EmulatorMappingStatus.MAPPED) return false
        if (record.mappedLayout.isBlank()) return false
        return !record.mappedLayout.equals(desiredLayout.name, ignoreCase = true)
    }
}

/**
 * Upgrade-safe local preferences store for onboarding, per-emulator mapping receipts, and cached update status.
 */
internal class DeviceSetupStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun onboardingStatus(): OnboardingStatus? {
        val raw = prefs.getString(KEY_ONBOARDING_STATUS, null) ?: return null
        return OnboardingStatus.entries.firstOrNull { it.name == raw }
    }

    fun setOnboardingStatus(status: OnboardingStatus) {
        prefs.edit().putString(KEY_ONBOARDING_STATUS, status.name).apply()
    }

    fun preferredFaceLayout(): ControllerFaceLayout {
        val raw = prefs.getString(KEY_FACE_LAYOUT, null)
        return ControllerFaceLayout.entries.firstOrNull { it.name == raw } ?: ControllerFaceLayout.NINTENDO
    }

    fun setPreferredFaceLayout(layout: ControllerFaceLayout) {
        prefs.edit().putString(KEY_FACE_LAYOUT, layout.name).apply()
    }

    /** Persists the active setup location synchronously so even an immediate force-stop returns here. */
    fun saveResumeCheckpoint(checkpoint: SetupResumeCheckpoint) {
        val obj = JSONObject().apply {
            put("stepName", checkpoint.stepName)
            put("getMoreOpen", checkpoint.getMoreOpen)
            put("controlTargetIndex", checkpoint.controlTargetIndex)
        }
        prefs.edit().putString(KEY_RESUME_CHECKPOINT, obj.toString()).commit()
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
            )
        } catch (_: Exception) {
            null
        }
    }

    fun clearResumeCheckpoint() {
        prefs.edit().remove(KEY_RESUME_CHECKPOINT).commit()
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
        return try {
            val obj = JSONObject(raw)
            EmulatorAutomationRecord(
                packageName = packageName,
                mappingStatus = EmulatorMappingStatus.entries.firstOrNull {
                    it.name == obj.optString("mappingStatus")
                } ?: EmulatorMappingStatus.NEVER_PROMPTED,
                mappedFirstInstallTime = obj.optLong("mappedFirstInstallTime", 0L),
                mappedControllerKey = obj.optString("mappedControllerKey", ""),
                mappedLayout = obj.optString("mappedLayout", ""),
                mappedSecondaryOnly = obj.optBoolean("mappedSecondaryOnly", false),
                lastBackupRelPath = obj.optString("lastBackupRelPath").ifEmpty { null },
                updatePolicy = PreLaunchUpdatePolicy.entries.firstOrNull {
                    it.name == obj.optString("updatePolicy")
                } ?: PreLaunchUpdatePolicy.ASK,
                dismissedUpdateVersion = obj.optString("dismissedUpdateVersion").ifEmpty { null },
            )
        } catch (_: Exception) {
            EmulatorAutomationRecord(packageName)
        }
    }

    fun saveRecord(record: EmulatorAutomationRecord) {
        val obj = JSONObject().apply {
            put("mappingStatus", record.mappingStatus.name)
            put("mappedFirstInstallTime", record.mappedFirstInstallTime)
            put("mappedControllerKey", record.mappedControllerKey)
            put("mappedLayout", record.mappedLayout)
            put("mappedSecondaryOnly", record.mappedSecondaryOnly)
            put("lastBackupRelPath", record.lastBackupRelPath ?: "")
            put("updatePolicy", record.updatePolicy.name)
            put("dismissedUpdateVersion", record.dismissedUpdateVersion ?: "")
        }
        prefs.edit().putString(KEY_EMU_PREFIX + record.packageName, obj.toString()).apply()
    }

    fun savedSafTreeUri(packageName: String): String? =
        prefs.getString(KEY_TREE_PREFIX + packageName, null)

    fun saveSafTreeUri(packageName: String, uriString: String) {
        prefs.edit().putString(KEY_TREE_PREFIX + packageName, uriString).apply()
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
        prefs.edit().putString(KEY_REL_PREFIX + release.packageName, obj.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "goldenage_device_setup_v1"
        private const val KEY_ONBOARDING_STATUS = "onboarding_status"
        private const val KEY_FACE_LAYOUT = "preferred_face_layout"
        private const val KEY_RESUME_CHECKPOINT = "setup_resume_checkpoint"
        private const val KEY_EMU_PREFIX = "emu_rec_"
        private const val KEY_TREE_PREFIX = "saf_tree_"
        private const val KEY_REL_PREFIX = "rel_cache_"
    }
}
