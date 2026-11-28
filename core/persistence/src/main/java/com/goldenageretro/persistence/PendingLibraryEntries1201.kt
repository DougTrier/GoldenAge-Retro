/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** The derived card cannot turn an unpublished source into a game through a folder or mapping hint. */
internal object PendingLibraryEntries1201 {
    fun project(entry: LibraryProjectionEntryRow, displayName: String?): LibraryProjectionEntryRow =
        if (NonGameFiles.unpublished(displayName.orEmpty())) {
            check(entry.candidateGameId == null && entry.reason == null)
            entry.copy(disposition = "ignored", classification = "NonGameFile",
                platformId = null, mappingId = null, mappingRevision = null)
        } else entry
}
