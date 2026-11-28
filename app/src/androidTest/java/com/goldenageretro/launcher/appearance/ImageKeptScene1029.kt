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
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Actual copy/resume/preservation APIs create the fragment and import evidence. Only proof data is touched. */
internal class ImageKeptScene1029(mode: String = "root") : AutoCloseable {
    val fixture = ImageNamespaceScene1026()
    val context get() = fixture.context
    val location: ImageKeptLocation1029
    val directory: File
    val kept: File

    init {
        assertTrue(fixture.restore1026 {
            if (it == "namespace-created:payload") throw IOException("CUT1029 empty payload")
        } is ImagePending1008)
        if (mode == "early" || mode == "recovery") interruptedResume(mode) else
            assertTrue(fixture.maintenance.resume() is ImageRecovered1009)
        if (mode == "nested") {
            check(fixture.marker.mkdir())
            File(fixture.marker, "ready").writeText("UNKNOWN1029 preservation only")
        }
        if (mode != "root") assertEquals(ImageRecoveryPreserved1009,
            fixture.maintenance.preserveUnready(checkNotNull(fixture.maintenance.inspect()).token))
        val parent = context.noBackupFilesDir
        if (mode == "nested" || mode == "recovery") {
            val namespace = parent.listFiles()!!.single { file ->
                imageNamespaceName1025(file.name) && file.walkTopDown().any { it.name.startsWith("kept-payload-") }
            }
            directory = if (mode == "recovery") File(namespace, "active.json.recovery") else
                namespace.listFiles()!!.single { it.name.startsWith("active.json.preserved-") }
            location = ImageKeptLocation1029(namespace.name, directory.name)
        } else {
            directory = fixture.root.listFiles()!!.single { it.name.startsWith("active.json.preserved-") }
            location = ImageKeptLocation1029(null, directory.name)
        }
        kept = directory.listFiles()!!.single { it.name.startsWith("kept-payload-") }
        assertEquals(0L, kept.length())
    }

    private fun interruptedResume(mode: String) {
        val cut = if (mode == "early") "namespace-kept:payload" else "namespace-ready"
        val result = ImagePublicationLane1008.run(fixture.journal) {
            synchronized(ImageJournal1007.lock1007) {
                imageGuard1014<ImagePublication1008>(ImagePending1008(fixture.journal.read())) {
                    ImageNamespaceImport1026(context.noBackupFilesDir, context.packageName, checkpoint = {
                        if (it == cut) throw IOException("CUT1029 $cut")
                    }).resume()
                    ImageNamespaceRestored1026
                }
            }
        }
        assertTrue(result is ImagePending1008)
    }

    fun review() = ImageKeptRead1029(context).read(location)
    fun choice() = checkNotNull(review().entries.single { it.name == kept.name }.choice)
    fun files() = fixture.files1026(context.noBackupFilesDir)
    override fun close() { fixture.close() }
}
