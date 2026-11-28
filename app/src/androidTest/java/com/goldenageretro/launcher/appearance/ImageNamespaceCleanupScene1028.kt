/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals

internal class ImageNamespaceCleanupScene1028 : AutoCloseable {
    val scene = ImageScene1008()
    val context get() = scene.context
    val store = ImageStoreFault1008()
    val journal = ImageJournal1007(context)
    val root = File(context.noBackupFilesDir, "image-exports")
    val record: ImageJournalRecord1007
    val namespace: File
    val receipt: String
    val selector get() = receipt + "/active.json"
    val snapshot get() = File(namespace, "snapshot-" + record.plan.snapshot)
    val service get() = ImageService1014(context, store)
    val input get() = ImageInput1006("CleanupOwner1028", "", "", scene.look, LookScope955(setOf("backdrop.BOTH")))

    init {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-namespace-cleanup1028-mode"))
        val maintenance = ImageMaintenance1009(context)
        record = (ImagePublisher1008(context, store).confirm(scene.ready()) as ImageSaved1008).record
        assertEquals(ImageRetired1009, maintenance.retire(record))
        receipt = checkNotNull(maintenance.archives()).names.single()
        val prepared = scene.ready()
        val current = imageRecord1008(prepared)
        check(journal.create(current))
        ImageFrozen1008(context, current.plan).promote(prepared)
        val marker = File(root, "active.json.recovery").apply { check(mkdir()) }
        File(marker, "ready").writeText("UNKNOWN1028")
        assertEquals(ImageRecoveryPreserved1009,
            maintenance.preserveUnready(checkNotNull(maintenance.inspect()).token))
        namespace = File(context.noBackupFilesDir, checkNotNull(maintenance.archives()).namespaces.single())
    }

    fun reclaim1028(checkpoint: (String) -> Unit = {}) =
        ImageNamespaceCleanup1028(context, checkpoint).reclaim(namespace.name, selector, record)

    fun files1028(directory: File = context.noBackupFilesDir) = directory.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(directory).path to (it.lastModified() to it.readBytes().toList()) }

    fun leases1028(): Int = File("/proc/self/fd").listFiles()!!.count { fd ->
        val target = try { Os.readlink(fd.path) } catch (_: android.system.ErrnoException) { "" }
        target.startsWith(context.noBackupFilesDir.canonicalPath)
    }

    override fun close() { scene.close() }
}
