/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.system.ErrnoException
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals

internal class ImageNestedScene1027 : AutoCloseable {
    val base = ImageNamespaceScene1026()
    val context get() = base.context
    val namespace get() = base.archive
    val service get() = ImageService1014(context, base.store)
    val input get() = ImageInput1006("NestedOwner1027", "", "", base.scene.look, LookScope955(setOf("backdrop.BOTH")))

    init {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("image-namespace-nested1027-mode"))
    }

    fun group1027(index: Int, discarded: Boolean = false): File {
        val prefix = if (discarded) "active.json.discarded-" else "active.json.preserved-"
        val name = prefix + "00000000-0000-0000-0000-" + index.toString().padStart(12, '0')
        return File(namespace, name).apply {
            check(mkdir())
            File(this, if (discarded) "record" else "active.json").writeBytes(ImageJournalCodec1007.encode(base.record))
        }
    }

    fun work1027(snapshot: ImageOwnerSnapshot1013, operation: ImageOperation1013): ImageWork1013 =
        ImageWork1013(ImageTicket1013(input, true), operation, snapshot = snapshot,
            archive = checkNotNull(snapshot.archiveDetails).entries.single())

    fun browse1027(): ImageOwnerSnapshot1013 = service.inspectWork1022(work1027(service.inspect(),
        ImageOperation1013.BrowseNestedHistory))

    fun history1027(snapshot: ImageOwnerSnapshot1013) =
        checkNotNull(checkNotNull(snapshot.archiveDetails).entries.single().nestedHistory1027)

    fun leases1027(): Int = File("/proc/self/fd").listFiles()!!.count { fd ->
        val target = try { Os.readlink(fd.path) } catch (_: ErrnoException) { "" }
        target == namespace.canonicalPath || target.startsWith(namespace.canonicalPath + "/")
    }

    override fun close() { base.close() }
}
