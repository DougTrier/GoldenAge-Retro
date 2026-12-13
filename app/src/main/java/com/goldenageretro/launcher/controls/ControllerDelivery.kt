/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.setup.hasPersistedControlsAccess
import com.goldenageretro.launcher.update.DeviceSetupDecisions
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import java.io.IOException

internal enum class ControllerAction { APPLY, SECONDARY, ORIGINAL, LATEST, ACTIVATE }

/** Consent is scoped to the files and operation the user reviewed, never to the entire tree. */
internal data class ControllerReview(
    val tree: Uri,
    val action: ControllerAction,
    val record: EmulatorAutomationRecord,
    val installedAt: Long,
    val layout: ControllerFaceLayout,
    val primary: String,
    val secondary: String?,
    val approvedOutput: String,
    val destination: EmulatorMappingSpec,
    val controller: DetectedController?,
    val targetRecord: EmulatorAutomationRecord = record,
) {
    /** Display only. Authorization compares the complete URI and destination, never the shortened label. */
    fun pspFileLabel(): String? {
        if (!EmulatorMappingProfiles.isPpsspp(destination.id) ||
            !EmulatorSafVault.isAuthorityAllowed(tree.authority, null) ||
            !DocumentsContract.isTreeUri(tree) || action == ControllerAction.SECONDARY
        ) return null
        val folder = DocumentsContract.getTreeDocumentId(tree).trimEnd('/')
        if (folder.any { it.isISOControl() || it.category == CharCategory.FORMAT ||
                it == '\u2028' || it == '\u2029' }) return null
        val brief = if (folder.length <= 60) folder else folder.take(20) + "…/" + folder.takeLast(34)
        return brief + "/" + destination.primaryRelPath.joinToString("/")
    }

    /** Activation uses a newly generated active section only when the saved extra still matches its generator. */
    fun checkApproval(
        approval: ControllerReview?,
        needsReview: Boolean,
        sameDestination: Boolean,
        presetDigest: String,
    ) {
        if (action == ControllerAction.ACTIVATE &&
            (!sameDestination || record != targetRecord || !record.mappedSecondaryOnly || record.controlsPending ||
                record.mappingStatus != EmulatorMappingStatus.MAPPED ||
                !DeviceSetupDecisions.controlsBelongTo(record, installedAt) || record.mappedLayout != layout.name ||
                secondary != presetDigest || record.secondarySha256 != presetDigest)
        ) throw ControllerDelivery.ChangedExtra()
        if (approval != null && approval != this) throw IOException("The reviewed controls changed.")
        // An unchanged shared file can outlive a switch to a private Memory Stick. An inspection
        // digest, saved grant or previous successful write cannot confirm the current native folder.
        val pspApply = action == ControllerAction.APPLY && EmulatorMappingProfiles.isPpsspp(destination.id)
        if (approval == null && (pspApply || action == ControllerAction.ACTIVATE ||
                record.controlsPending || needsReview)) {
            throw ReviewControls(this)
        }
    }
}

internal class ReviewControls(val review: ControllerReview) : IOException()

/**
 * One I/O operation spans the snapshot, backup, durable recovery information, writes and final receipt.
 * An interrupted operation can be verified later without rewriting either file.
 */
internal object ControllerDelivery {
    class LegacyProfileConflict(val relativePath: String) : IOException("A live RetroArch profile differs.")
    class ChangedExtra : IOException("The saved extra profile no longer matches the current setup.")

    /** Older releases placed a competing profile beside the active cfg. It may contain the user's edits. */
    internal fun checkLegacyProfile(context: Context, tree: Uri, spec: EmulatorMappingSpec, intended: String) {
        val legacy = ControllerDestinations.legacyLiveProfile(spec) ?: return
        val current = EmulatorSafVault.inspectSecondary(context, tree, legacy)
        if (current.primaryExists && current.existingSha256 != intended) {
            throw LegacyProfileConflict(legacy.secondaryRelPath.joinToString("/"))
        }
    }

    @Synchronized
    fun recover(context: Context, store: DeviceSetupStore, spec: EmulatorMappingSpec): EmulatorAutomationRecord {
        val plan = store.recordFor(spec.packageName)
        if (!plan.controlsPending) return plan
        val tree = store.savedSafTreeUri(spec.packageName)?.toUri() ?: return plan
        val restoring = plan.mappingStatus != EmulatorMappingStatus.MAPPED
        if (!DeviceSetupDecisions.controlsBelongTo(plan, store.firstInstallTime(spec.packageName), restoring) ||
            !context.hasPersistedControlsAccess(tree)) {
            return plan
        }
        val backups = listOfNotNull(
            plan.lastBackupRelPath, plan.lastEditedBackupRelPath, plan.pendingDisplacedBackupRelPath,
        )
        // Keep the pending state if a reference needs attention. An independently verified
        // restore from another backup must still be available in Manage.
        try {
            val saved = ControllerDestinations.forRecovery(spec, plan)
            if (!matches(context, tree, saved, plan)) return plan
            if (backups.any { EmulatorSafVault.backupDigest(context, tree, saved, it) == null }) return plan
        } catch (_: IllegalArgumentException) {
            return plan
        } catch (_: IOException) {
            return plan
        } catch (_: SecurityException) {
            return plan
        }
        return store.finishControls(plan, tree)
    }

    /** Restoring the original must not displace a distinct edit from the latest-edit slot. */
    private fun isOriginal(
        context: Context, tree: Uri, spec: EmulatorMappingSpec, record: EmulatorAutomationRecord, digest: String,
    ): Boolean {
        val path = record.lastBackupRelPath ?: return false
        return try {
            EmulatorSafVault.backupDigest(context, tree, spec, path) == digest
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun matches(
        context: Context, tree: Uri, spec: EmulatorMappingSpec, plan: EmulatorAutomationRecord,
    ): Boolean {
        val primary = EmulatorSafVault.inspectReadOnly(context, tree, spec)
        if (plan.primarySha256 != primary.existingSha256) return false
        if (plan.mappingStatus != EmulatorMappingStatus.MAPPED) return true
        if (!plan.mappedSecondaryOnly) checkLegacyProfile(context, tree, spec, primary.existingSha256)
        val secondary = EmulatorSafVault.inspectSecondary(context, tree, spec)
        return secondary.primaryExists && secondary.existingDocumentId != primary.existingDocumentId &&
            secondary.existingSha256 == plan.secondarySha256
    }

    fun destinationForWrite(
        spec: EmulatorMappingSpec,
        tree: Uri,
        pad: DetectedController?,
        readPads: () -> List<DetectedController> = AndroidControllerProbe::detectRealControllers,
    ): EmulatorMappingSpec {
        val attached = ControllerPad.requireCompatible(spec, pad, readPads)
        return ControllerDestinations.forWrite(spec, DocumentsContract.getTreeDocumentId(tree), pad, attached)
    }

    private data class Prepared(
        val review: ControllerReview,
        val preset: String,
        val output: String,
        val digest: String,
        val edited: Boolean,
        val customExtra: Boolean,
        val activeNeedsReview: Boolean,
        val sameDestination: Boolean,
    )

    /** A review of existing files does not select their tree for a different installation. */
    private fun requireConfirmedFolder(
        store: DeviceSetupStore,
        record: EmulatorAutomationRecord,
        tree: Uri,
        installedAt: Long,
        pickedFlags: Int?,
        restore: Boolean = false,
    ) {
        if (pickedFlags != null) return // persistAccess checks the returned grant before the first write.
        val saved = store.savedSafTreeUri(record.packageName)
        if (saved == null && !record.controlsNeedFolderChoice &&
            record.mappingStatus != EmulatorMappingStatus.MAPPED && !record.controlsPending &&
            record.lastBackupRelPath == null && record.lastEditedBackupRelPath == null) return
        if (saved != tree.toString() || !DeviceSetupDecisions.controlsBelongTo(record, installedAt, restore)) {
            throw DeviceSetupStore.InstallationChanged()
        }
    }

    /** The wizard can show the exact proposed change while it still has only a temporary grant. */
    @Synchronized
    fun reviewPspWrite(
        context: Context,
        store: DeviceSetupStore,
        spec: EmulatorMappingSpec,
        tree: Uri,
        pad: DetectedController?,
        layout: ControllerFaceLayout,
        inspectedPrimary: String,
        expectedInstalledAt: Long,
    ): ControllerReview {
        require(EmulatorMappingProfiles.isPpsspp(spec.id))
        store.requireInstallation(spec.packageName, expectedInstalledAt)
        val destination = destinationForWrite(spec, tree, pad)
        val prepared = prepare(context, store, destination, tree, pad, layout, ControllerAction.APPLY, inspectedPrimary,
            bulk = false, record = recover(context, store, spec), expectedInstalledAt = expectedInstalledAt)
        // Keep the wizard limited to a normal application. Manage handles a pending recovery or edited extra.
        if (prepared.review.record.controlsPending || prepared.customExtra) throw ReviewControls(prepared.review)
        return prepared.review
    }

    @Synchronized
    fun apply(
        context: Context,
        store: DeviceSetupStore,
        spec: EmulatorMappingSpec,
        tree: Uri,
        pad: DetectedController?,
        layout: ControllerFaceLayout,
        secondaryOnly: Boolean,
        inspectedPrimary: String? = null,
        approval: ControllerReview? = null,
        bulk: Boolean = false,
        activateExtra: Boolean = false,
        pickedFlags: Int? = null,
        readPads: () -> List<DetectedController> = AndroidControllerProbe::detectRealControllers,
        expectedInstalledAt: Long,
    ): SafWriteReceipt {
        store.requireInstallation(spec.packageName, expectedInstalledAt)
        require(!activateExtra || (!secondaryOnly && !bulk && inspectedPrimary == null))
        require(!bulk || (approval == null && inspectedPrimary == null && pickedFlags == null))
        val action = when {
            activateExtra -> ControllerAction.ACTIVATE
            secondaryOnly -> ControllerAction.SECONDARY
            else -> ControllerAction.APPLY
        }
        val record = recover(context, store, spec)
        requireConfirmedFolder(store, record, tree, expectedInstalledAt, pickedFlags)
        val destination = destinationForWrite(spec, tree, pad, readPads)
        EmulatorSafVault.requireProfileFolder(context, tree, destination)
        val prepared = prepare(context, store, destination, tree, pad, layout, action, inspectedPrimary, bulk, record,
            expectedInstalledAt)
        prepared.review.checkApproval(approval, prepared.customExtra || prepared.activeNeedsReview,
            prepared.sameDestination, prepared.digest)
        // Android's temporary grant suffices for review. Refusing a different destination or a
        // changed snapshot must never leave durable access to an unselected configuration tree.
        fun checkTarget() {
            ControllerPad.requireCompatible(destination, pad, readPads)
            store.requireInstallation(spec.packageName, expectedInstalledAt)
        }
        checkTarget()
        if (pickedFlags != null) EmulatorSafVault.persistAccess(context, tree, spec, pickedFlags, ::checkTarget)
        return publish(context, store, prepared, ::checkTarget)
    }

    private fun prepare(
        context: Context,
        store: DeviceSetupStore,
        spec: EmulatorMappingSpec,
        tree: Uri,
        pad: DetectedController?,
        layout: ControllerFaceLayout,
        action: ControllerAction,
        inspectedPrimary: String?,
        bulk: Boolean,
        record: EmulatorAutomationRecord,
        expectedInstalledAt: Long,
    ): Prepared {
        val secondaryOnly = action == ControllerAction.SECONDARY
        val sameTree = store.savedSafTreeUri(spec.packageName) == tree.toString()
        val installTime = store.requireInstallation(spec.packageName, expectedInstalledAt)
        val base = checkNotNull(EmulatorMappingProfiles.specForPackage(spec.packageName))
        val path = spec.primaryRelPath.joinToString("/")
        val prior = ControllerDestinations.forRecovery(base, record)
        val sameDestination = sameTree && spec == prior
        val saved = store.recordForDestination(spec.packageName, tree, path)
        val sameInstall = DeviceSetupDecisions.controlsBelongTo(saved, installTime)
        if (record.controlsPending && (!sameTree || spec.primaryRelPath != prior.primaryRelPath)) {
            throw IOException("Review the interrupted setup first.")
        }
        if (!sameTree && (record.lastBackupRelPath != null || record.lastEditedBackupRelPath != null)) {
            throw IOException("Reconnect the folder with the original controls.")
        }
        if (bulk && (!sameDestination || !sameInstall || record.mappingStatus != EmulatorMappingStatus.MAPPED ||
                record.mappedSecondaryOnly != secondaryOnly || !context.hasPersistedControlsAccess(tree))) {
            throw IOException("The saved setup changed.")
        }
        val active = EmulatorSafVault.inspectReadOnly(context, tree, spec)
        if (inspectedPrimary != null && active.existingSha256 != inspectedPrimary) {
            throw IOException("The active controls changed during review.")
        }
        val extra = EmulatorSafVault.inspectSecondary(context, tree, spec)
        val preset = EmulatorMappingProfiles.generateProfile(spec, pad, layout, isSecondary = true)
        val digest = EmulatorSafVault.sha256Hex(preset.toByteArray(Charsets.UTF_8))
        val output = if (secondaryOnly) "" else
            EmulatorMappingProfiles.generateProfile(spec, pad, layout, isSecondary = false)
        val activeDigest = EmulatorSafVault.sha256Hex(output.toByteArray(Charsets.UTF_8))
        if (!secondaryOnly) checkLegacyProfile(context, tree, spec, activeDigest)
        val proposed = digest + activeDigest
        val snapshot = ControllerReview(tree, action, record, installTime, layout, active.existingSha256,
            extra.existingSha256, proposed, spec, pad, saved)
        val edited = active.primaryExists && (!sameInstall || saved.primarySha256 != snapshot.primary ||
            saved.mappedSecondaryOnly)
        val sameExtra = sameTree && spec.secondaryRelPath == prior.secondaryRelPath
        val owner = if (sameExtra) record else saved
        val customExtra = extra.primaryExists && extra.existingSha256 != digest &&
            (!DeviceSetupDecisions.controlsBelongTo(owner, installTime) ||
                ControllerDestinations.forRecovery(base, owner).secondaryRelPath != spec.secondaryRelPath ||
                owner.secondarySha256 != snapshot.secondary)
        val activeNeedsReview = !secondaryOnly && inspectedPrimary == null && (edited ||
            (active.primaryExists && (!sameDestination || saved.mappingStatus != EmulatorMappingStatus.MAPPED)) ||
            (bulk && snapshot.primary != saved.primarySha256))
        return Prepared(snapshot, preset, output, digest, edited, customExtra, activeNeedsReview, sameDestination)
    }

    private fun publish(
        context: Context,
        store: DeviceSetupStore,
        prepared: Prepared,
        checkTarget: () -> Unit,
    ): SafWriteReceipt {
        val snapshot = prepared.review
        val spec = snapshot.destination
        val tree = snapshot.tree
        val installTime = snapshot.installedAt
        val saved = snapshot.targetRecord
        val secondaryOnly = snapshot.action == ControllerAction.SECONDARY
        val extra = checkNotNull(snapshot.secondary)
        if (prepared.customExtra) EmulatorSafVault.backupSecondary(context, tree, spec, extra, checkTarget)

        var staged: EmulatorAutomationRecord? = null
        fun checkpoint(backup: String?, target: String) {
            val edited = prepared.edited && (!saved.controlsPending || saved.lastEditedBackupRelPath == null) &&
                !isOriginal(context, tree, spec, saved, snapshot.primary)
            if (!secondaryOnly) checkLegacyProfile(context, tree, spec, target)
            // Even readback of a backup can give the player time to disconnect or switch pads.
            checkTarget()
            staged = store.saveMapping(
                spec.packageName, tree, snapshot.controller?.name, snapshot.layout, secondaryOnly, backup, target,
                prepared.digest,
                edited = edited,
                pending = true,
                controlsPrimaryPath = spec.primaryRelPath.joinToString("/"),
                controlsSecondaryPath = spec.secondaryRelPath.joinToString("/"),
                expectedInstalledAt = installTime,
            )
        }
        val receipt = if (secondaryOnly) {
            checkpoint(null, snapshot.primary)
            EmulatorSafVault.applySecondaryProfile(context, tree, spec, prepared.preset, extra, checkTarget)
        } else {
            EmulatorSafVault.applyAndMakeDefaultWithBackup(
                context, tree, spec, prepared.preset, prepared.output, inspectedSha256 = snapshot.primary,
                inspectedSecondarySha256 = extra, beforeProfileWrite = checkTarget, beforePrimary = ::checkpoint,
            )
        }
        val plan = checkNotNull(staged)
        if (!matches(context, tree, spec, plan)) {
            throw IOException("The saved controls could not be verified.")
        }
        store.finishControls(plan, tree)
        return receipt
    }

    @Synchronized
    fun restore(
        context: Context,
        store: DeviceSetupStore,
        spec: EmulatorMappingSpec,
        tree: Uri,
        latest: Boolean,
        approval: ControllerReview?,
        pickedFlags: Int? = null,
        expectedInstalledAt: Long,
    ): Boolean {
        store.requireInstallation(spec.packageName, expectedInstalledAt)
        val record = recover(context, store, spec)
        if (store.savedSafTreeUri(spec.packageName) != tree.toString()) return false
        requireConfirmedFolder(store, record, tree, expectedInstalledAt, pickedFlags, restore = true)
        val destination = ControllerDestinations.forRecovery(spec, record)
        return restoreSaved(
            context, store, destination, tree, latest, approval, record, pickedFlags, expectedInstalledAt,
        )
    }

    private fun restoreSaved(
        context: Context,
        store: DeviceSetupStore,
        spec: EmulatorMappingSpec,
        tree: Uri,
        latest: Boolean,
        approval: ControllerReview?,
        record: EmulatorAutomationRecord,
        pickedFlags: Int?,
        expectedInstalledAt: Long,
    ): Boolean {
        val path = (if (latest) record.lastEditedBackupRelPath else record.lastBackupRelPath) ?: return false
        val active = EmulatorSafVault.inspectReadOnly(context, tree, spec)
        val action = if (latest) ControllerAction.LATEST else ControllerAction.ORIGINAL
        val sourceDigest = EmulatorSafVault.backupDigest(context, tree, spec, path) ?: return false
        fun checkInstallation() {
            store.requireInstallation(spec.packageName, expectedInstalledAt)
        }
        checkInstallation()
        val snapshot = ControllerReview(tree, action, record, expectedInstalledAt,
            store.preferredFaceLayout(), active.existingSha256, null, sourceDigest, spec, null)
        if (approval == null) throw ReviewControls(snapshot)
        if (approval != snapshot) throw IOException("The reviewed controls changed.")
        if (pickedFlags != null) EmulatorSafVault.persistAccess(context, tree, spec, pickedFlags, ::checkInstallation)
        var staged: EmulatorAutomationRecord? = null
        val restored = EmulatorSafVault.rollbackFromBackup(
            context, tree, spec, path, active.existingSha256, beforeProfileWrite = ::checkInstallation,
        ) { backup, digest ->
            if (digest != sourceDigest) throw IOException("The backup changed during review.")
            val edited = record.primarySha256 != active.existingSha256 || record.mappedSecondaryOnly ||
                record.mappingStatus != EmulatorMappingStatus.MAPPED
            val keep = edited && active.existingSha256 != digest &&
                (!record.controlsPending || record.lastEditedBackupRelPath == null) &&
                !isOriginal(context, tree, spec, record, active.existingSha256)
            staged = store.stageRestore(spec.packageName, tree, backup.takeIf { keep }, digest, expectedInstalledAt)
        }
        if (restored) {
            val plan = checkNotNull(staged)
            if (!matches(context, tree, spec, plan)) {
                throw IOException("Restored controls could not be verified.")
            }
            store.finishControls(plan, tree)
        }
        return restored
    }
}
