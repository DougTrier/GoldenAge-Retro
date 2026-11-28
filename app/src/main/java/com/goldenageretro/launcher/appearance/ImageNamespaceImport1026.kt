/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.os.StatFs
import java.io.File
import java.util.UUID

/** Called only within the shared publication lane and journal lock. Never accesses a public provider. */
internal class ImageNamespaceImport1026(private val parent: File, private val owner: String,
    available: () -> Long = { StatFs(parent.path).availableBytes }, private val checkpoint: (String) -> Unit = {}) {
    private val root = File(parent, "image-exports")
    private val marker = File(root, "active.json.recovery")
    private val reader = ImageJournalFiles1007(parent)
    private val copy = ImageNamespaceCopy1026(parent, owner, available, checkpoint)

    fun begin(name: String, slot: String, expected: ImageJournalRecord1007): Boolean {
        ImageNamespaceSource1026(parent, owner, name, slot, expected).verified { blobs ->
            copy.requireSpace(blobs.values.sumOf { it.size })
            val target = UUID.randomUUID().toString().replace("-", "")
            val mask = IMAGE_NAMESPACE_FILES1026.withIndex().sumOf { (index, key) ->
                if (key in blobs) 1 shl index else 0
            }
            val intent = ImageNamespaceIntent1026(name, slot, target, mask, expected)
            intent.encode()
            reader.createDirectory()
            require(IMAGE_RECOVERY_SLOTS1009.all { imageNamespaceAbsent1026(File(root, it)) })
            require(imageNamespaceAbsent1026(File(root, "active.json.discard")))
            require(imageNamespaceAbsent1026(File(root, "snapshot-" + target)))
            if (!marker.mkdir()) imageFailure1008("Namespace recovery already pending")
            imageRecoveryDirectory1009(marker)
            sync1001(root)
            write1026("namespace-source.json", ImageJournalCodec1007.encode(expected))
            write1026("selected", ImageJournalCodec1007.encode(intent.derived))
            write1026(IMAGE_NAMESPACE_BINDING1026, intent.encode())
            sync1001(marker)
            sync1001(root)
            checkpoint("namespace-prepared")
        }
        return resume()
    }

    fun resume(): Boolean {
        imageRecoveryDirectory1009(root)
        val intent = imageNamespaceIntent1026(parent, marker)
        validate1026(intent)
        return ImageNamespaceSource1026(parent, owner, intent.name, intent.slot, intent.source).verified { blobs ->
            require(blobs.keys == intent.keys)
            val ready = File(marker, "ready")
            if (imageNamespaceAbsent1026(ready)) {
                copy.install(intent, blobs)
                require(imageNamespaceIntent1026(parent, marker) == intent)
                validate1026(intent)
                write1026("ready", ready1026(intent))
                sync1001(marker)
                sync1001(root)
                checkpoint("namespace-ready")
            }
            require(reader.readFile1007(ready).contentEquals(ready1026(intent)))
            copy.verify(File(root, "snapshot-" + intent.target), intent)
            require(imageNamespaceIntent1026(parent, marker) == intent)
            validate1026(intent)
            val result = ImageRecovery1009(parent) { checkpoint("namespace-journal:" + it) }.resume()
            result && ImageJournalCodec1007.decode(reader.readFile1007(File(root, "active.json"))) == intent.derived
        }
    }

    private fun validate1026(intent: ImageNamespaceIntent1026) {
        require(imageNamespaceAbsent1026(File(root, "active.json.discard")))
        val selected = File(marker, "selected")
        val installed = imageNamespaceAbsent1026(selected)
        val record = if (installed) File(root, "active.json") else selected
        require(ImageJournalCodec1007.decode(reader.readFile1007(record)) == intent.derived)
        for (slot in IMAGE_RECOVERY_SLOTS1009) {
            if (!installed || slot != "active.json") require(imageNamespaceAbsent1026(File(root, slot)))
        }
        if (installed) require(reader.readFile1007(File(marker, "ready")).contentEquals(ready1026(intent)))
    }

    private fun ready1026(intent: ImageNamespaceIntent1026) =
        ("restore:" + imageRecoveryHash1009(ImageJournalCodec1007.encode(intent.derived)))
            .toByteArray(Charsets.US_ASCII)

    private fun write1026(slot: String, bytes: ByteArray) {
        copy.requireSpace(bytes.size.toLong())
        imageRecoveryDirectory1009(marker)
        val file = File(marker, slot)
        imageNamespaceWrite1026(file) { it.write(bytes) }
        require(reader.readFile1007(file).contentEquals(bytes))
    }
}

internal fun imageNamespaceImportPending1026(parent: File): Boolean = imageGuard1014(false) {
    imageRecoveryDirectory1009(parent)
    val root = File(parent, "image-exports")
    val marker = File(root, "active.json.recovery")
    if (imageNamespaceAbsent1026(root) || imageNamespaceAbsent1026(marker)) false else {
        imageRecoveryDirectory1009(root)
        imageRecoveryDirectory1009(marker)
        !imageNamespaceAbsent1026(File(marker, IMAGE_NAMESPACE_BINDING1026))
    }
}
