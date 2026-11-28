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
import java.io.File
import java.nio.file.Files

internal data object ImageKeptRemoved1029 : ImagePublication1008
internal data object ImageKeptUnfinished1029 : ImagePublication1008

/** No public-store capability. Unlink and parent synchronization form one explicitly accepted attempt. */
internal class ImageKeptRemove1029(private val context: Context,
    private val checkpoint: (String) -> Unit = {}, private val sync: (File) -> Unit = { sync1001(it) }) {
    private val parent = context.noBackupFilesDir
    private val journal = ImageJournal1007(context)

    fun remove(choice: ImageKeptChoice1029): ImagePublication1008 = ImagePublicationLane1008.run(journal) {
        imageGuard1014<ImagePublication1008>(ImageKeptUnfinished1029) {
            synchronized(ImageJournal1007.lock1007) {
                requireClear()
                choice.location.held(parent) { directory, lineage ->
                    verify(directory, lineage, choice)
                    checkpoint("verified")
                    requireClear()
                    choice.location.held(parent) { named, current -> verify(named, current, choice) }
                    verify(directory, lineage, choice)
                    Files.delete(File(directory, choice.file.name).toPath())
                    checkpoint("unlinked")
                    sync(File(directory, "."))
                    checkpoint("synced")
                }
                ImageKeptRemoved1029
            }
        }
    }

    private fun verify(directory: File, lineage: List<Pair<Long, Long>>, choice: ImageKeptChoice1029) {
        val authority = imageKeptAuthority1029(parent, directory, choice.location, lineage)
        require(authority == choice.authority)
        require(imageKeptFile1029(directory, choice.file.name, authority, context.packageName) == choice.file)
    }

    private fun requireClear() {
        require(journal.read() != ImageJournalBlocked1007)
        val root = File(parent, "image-exports")
        if (!imageNamespaceAbsent1026(root)) imageNamespaceHeld1026(root) { held ->
            require(imageNamespaceAbsent1026(File(held, "active.json.recovery")))
            require(imageNamespaceAbsent1026(File(held, "active.json.discard")))
        }
    }
}
