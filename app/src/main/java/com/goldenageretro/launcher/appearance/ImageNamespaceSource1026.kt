/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import java.io.File

/** Source leases cover the complete verification/copy; source paths never become write destinations. */
internal class ImageNamespaceSource1026(private val parent: File, private val owner: String,
    private val name: String, private val slot: String, private val expected: ImageJournalRecord1007) {
    fun <T> verified(action: (Map<String, ImageBlob1006>) -> T): T {
        require(imageNamespaceName1025(name))
        val location = checkNotNull(imageNamespaceLocation1027(slot))
        require(location.restorable)
        imageRecoveryDirectory1009(parent)
        return imageNamespaceHeld1026(File(parent, name)) { group ->
            val record = location.read(parent, group)
            require(record == expected)
            val snapshot = File(group, "snapshot-" + expected.plan.snapshot)
            if (imageNamespaceAbsent1026(snapshot)) {
                require(expected.phase < ImageJournalPhase1007.Staged ||
                    expected.phase >= ImageJournalPhase1007.CreditsInserted)
                action(emptyMap())
            } else imageNamespaceHeld1026(snapshot) { directory ->
                val blobs = imageNamespaceArtifacts1026(expected.plan, owner).mapNotNull { (key, artifact) ->
                    val file = File(directory, key)
                    if (imageNamespaceAbsent1026(file)) null else {
                        val blob = imageNamespaceBlob1026(file, artifact)
                        blob.copyVerifiedTo(imageNamespaceDiscard1026)
                        key to blob
                    }
                }.toMap()
                action(blobs)
            }
        }
    }

}

internal val IMAGE_NAMESPACE_SLOTS1026 = listOf("active.json", "active.json.new", "active.json.bak", "selected")
internal val IMAGE_NAMESPACE_FILES1026 = listOf("payload", "credits.json", "insert-image", "insert-credits")
