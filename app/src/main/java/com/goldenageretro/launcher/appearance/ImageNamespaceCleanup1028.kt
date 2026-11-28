/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.system.Os
import java.io.File
import java.nio.file.Files

/** Only fixed verified private artifacts; source metadata and public stores are never cleanup targets. */
internal class ImageNamespaceCleanup1028(private val context: Context,
    private val checkpoint: (String) -> Unit = {}) {
    private val parent = context.noBackupFilesDir
    private val journal = ImageJournal1007(context)

    fun reclaim(name: String, selector: String, expected: ImageJournalRecord1007): ImagePublication1008 =
        ImagePublicationLane1008.run(journal) {
            synchronized(ImageJournal1007.lock1007) {
                require(imageNamespaceName1025(name))
                val location = requireNotNull(imageNamespaceLocation1027(selector))
                require(location.kind == ImageArchiveKind1016.Receipt && location.leaf == "active.json")
                val group = checkNotNull(location.group)
                imageRecoveryDirectory1009(parent)
                val original = File(parent, name)
                imageNamespaceHeld1026(original) { namespace ->
                    val identity = Os.stat(namespace.path).let { it.st_dev to it.st_ino }
                    val guard = {
                        require(imageCleanupIdentity1028(original) == identity)
                        imageNamespaceAuthority1028(parent, namespace, group, expected)
                        ImageNamespaceReferences1028(context, expected.plan.snapshot).requireClear(namespace)
                    }
                    guard()
                    remove(namespace, expected.plan, guard)
                }
                ImageReclaimed1010
            }
        }

    private fun remove(namespace: File, plan: ImageJournalPlan1007, guard: () -> Unit) {
        val target = File(namespace, "snapshot-" + plan.snapshot)
        if (!imageNamespaceAbsent1026(target)) imageNamespaceHeld1026(target) { held ->
            val identity = Os.stat(held.path).let { it.st_dev to it.st_ino }
            val artifacts = imageNamespaceArtifacts1026(plan, context.packageName)
            imageNamespaceNames1026(held, artifacts.keys)
            for ((slot, artifact) in artifacts) verify(File(held, slot), artifact)
            checkpoint("verified")
            for ((slot, artifact) in artifacts) {
                checkpoint("before:" + slot)
                guard()
                require(imageCleanupIdentity1028(target) == identity)
                imageNamespaceNames1026(held, artifacts.keys)
                for ((remaining, value) in artifacts) verify(File(held, remaining), value)
                val file = File(held, slot)
                if (verify(file, artifact)) {
                    Files.delete(file.toPath())
                    sync1001(File(held, "."))
                    checkpoint(slot)
                }
            }
            guard()
            require(imageCleanupIdentity1028(target) == identity)
            Files.delete(target.toPath())
        }
        sync1001(File(namespace, "."))
    }

    private fun verify(file: File, artifact: ImageJournalArtifact1007): Boolean {
        val present = !imageNamespaceAbsent1026(file)
        if (present) require(imageNamespaceVerified1026(file, artifact))
        return present
    }
}

internal fun imageCleanupIdentity1028(file: File): Pair<Long, Long> {
    imageRecoveryDirectory1009(file)
    return Os.stat(file.path).let { it.st_dev to it.st_ino }
}
