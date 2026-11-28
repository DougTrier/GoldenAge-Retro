/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID

/** Exact user collection identity; display names and order never determine query membership. */
data class LibraryCollectionSelector(val collectionId: UUID)

/** One transaction's collection authority. It grants neither content access nor a launch. */
data class LibraryCollectionScopeProof(val generation: UUID, val epoch: Long, val collectionId: UUID,
    val collectionsRevision: Long, val collectionRevision: Long)
