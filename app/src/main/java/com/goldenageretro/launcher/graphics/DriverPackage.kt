/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

/**
 * How far a package's metadata can be trusted. There is one answer: it is the package's own claim. A SHA-256 proves two
 * files are the same bytes, never who made them (INV-61).
 */
internal enum class MetadataTrust { SelfDeclared }

/** Where a package came from. */
internal sealed interface PackageSource {
    /** A file the user chose in the system picker; [displayName] is the picker's name for it, when it gave one. */
    data class PickedFile(val displayName: String?) : PackageSource
}

/**
 * One inspected driver package (IMP-04.01): its identity is [sha256] of the whole file, so duplicates are found by hash,
 * never by label. Null [sha256] means the file was not read whole (too large, unreadable or changed while read).
 */
internal data class DriverPackage(
    val sha256: String?,
    val sizeBytes: Long,
    val source: PackageSource,
    val inspection: PackageInspection,
    val inspectedAt: Long,
) {
    val trust: MetadataTrust get() = MetadataTrust.SelfDeclared
}
