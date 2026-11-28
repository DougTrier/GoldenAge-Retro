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

/** A browse hint is never authority to remove anything. Repeated under the publication lock on cleanup. */
internal fun imageNamespaceCleanupHint1028(parent: File, child: File,
    record: ImageJournalRecord1007?): Boolean = imageGuard1014(false) {
    val expected = requireNotNull(record)
    require(expected.phase == ImageJournalPhase1007.Completed)
    val reader = ImageJournalFiles1007(parent)
    require(reader.readFile1007(File(child, "ready")).contentEquals("retire".toByteArray(Charsets.US_ASCII)))
    require(ImageJournalCodec1007.decode(reader.readFile1007(File(child, "active.json"))) == expected)
    true
}

internal fun imageNamespaceAuthority1028(parent: File, namespace: File, group: String,
    expected: ImageJournalRecord1007) {
    require(imageNestedKind1027(group) == ImageArchiveKind1016.Receipt)
    ImageJournalCodec1007.encode(expected)
    imageNamespaceHeld1026(File(namespace, group)) { child ->
        require(imageNamespaceCleanupHint1028(parent, child, expected))
    }
}
