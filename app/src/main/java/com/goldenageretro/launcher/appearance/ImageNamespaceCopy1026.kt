/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.nio.file.Files
import java.util.UUID

/** Only newly owned staging is repaired; replaced partial bytes are kept, never truncated or deleted. */
internal class ImageNamespaceCopy1026(private val parent: File, private val owner: String,
    private val available: () -> Long, private val checkpoint: (String) -> Unit) {
    private val root = File(parent, "image-exports")
    private val marker = File(root, "active.json.recovery")

    fun install(intent: ImageNamespaceIntent1026, blobs: Map<String, ImageBlob1006>) {
        imageRecoveryDirectory1009(root)
        imageRecoveryDirectory1009(marker)
        val stage = File(marker, "namespace-snapshot")
        val target = File(root, "snapshot-" + intent.target)
        require(imageNamespaceAbsent1026(stage) || imageNamespaceAbsent1026(target))
        if (!imageNamespaceAbsent1026(target)) verify(target, intent) else {
            if (imageNamespaceAbsent1026(stage)) {
                if (!stage.mkdir()) imageFailure1008("Namespace copy unavailable")
                sync1001(marker)
            }
            imageRecoveryDirectory1009(stage)
            imageNamespaceNames1026(stage, intent.keys)
            val artifacts = imageNamespaceArtifacts1026(intent.derived.plan, owner)
            val needed = intent.keys.filter { !imageNamespaceVerified1026(File(stage, it), artifacts.getValue(it)) }
            requireSpace(needed.sumOf { artifacts.getValue(it).bytes })
            for (slot in intent.keys) copy1026(stage, slot, artifacts.getValue(slot), blobs.getValue(slot))
            verify(stage, intent)
            sync1001(stage)
            checkpoint("namespace-before-snapshot-install")
            imageRecoveryDirectory1009(root)
            imageRecoveryDirectory1009(marker)
            require(imageNamespaceAbsent1026(target))
            Files.move(stage.toPath(), target.toPath())
            sync1001(marker)
            sync1001(root)
            checkpoint("namespace-snapshot-installed")
        }
    }

    private fun copy1026(stage: File, slot: String, artifact: ImageJournalArtifact1007, blob: ImageBlob1006) {
        imageRecoveryDirectory1009(stage)
        imageRecoveryDirectory1009(marker)
        val target = File(stage, slot)
        if (!imageNamespaceVerified1026(target, artifact)) {
            if (!imageNamespaceAbsent1026(target)) keep1026(target, artifact.bytes)
            requireSpace(artifact.bytes)
            imageNamespaceWrite1026(target, { checkpoint("namespace-created:" + slot) }) { blob.copyVerifiedTo(it) }
            require(imageNamespaceVerified1026(target, artifact))
            sync1001(stage)
            checkpoint("namespace-copied:" + slot)
        }
        imageNamespaceSeal1026(target)
    }

    private fun keep1026(file: File, limit: Long) {
        val stat = Os.lstat(file.path)
        require(stat.st_uid == Process.myUid() && stat.st_nlink == 1L && OsConstants.S_ISREG(stat.st_mode))
        require(stat.st_size in 0..limit)
        val kept = File(marker, "kept-" + file.name + "-" + UUID.randomUUID())
        Files.move(file.toPath(), kept.toPath())
        sync1001(checkNotNull(file.parentFile) { "Copied file has no parent directory" })
        sync1001(marker)
        checkpoint("namespace-kept:" + file.name)
    }

    fun verify(directory: File, intent: ImageNamespaceIntent1026) = imageNamespaceHeld1026(directory) { held ->
        imageNamespaceNames1026(held, intent.keys)
        val artifacts = imageNamespaceArtifacts1026(intent.derived.plan, owner)
        for (slot in intent.keys) {
            val file = File(held, slot)
            require(imageNamespaceVerified1026(file, artifacts.getValue(slot)))
            imageNamespaceSeal1026(file)
        }
    }

    fun requireSpace(bytes: Long) { require(bytes >= 0 && available() >= bytes + CONTROL_RESERVE1026) }

    companion object { private const val CONTROL_RESERVE1026 = 1_048_576L }
}
