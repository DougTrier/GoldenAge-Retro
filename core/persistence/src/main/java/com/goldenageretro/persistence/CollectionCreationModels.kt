/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Admission is distinct from the later exact CREATE result; Accepted never means durably created. */
sealed interface CollectionCreateAdmission {
    data class Accepted(val handle: LibraryCollectionCreateHandle) : CollectionCreateAdmission
    data class Refused(val reason: CollectionCreateRefusal) : CollectionCreateAdmission
}

/** Why creating a collection was not admitted; nothing was written. */
enum class CollectionCreateRefusal { INVALID, BUSY, CLOSED, RECOVERY_REQUIRED, STORAGE }

/** The original writer result, or an uncertain reply requiring this command's retained receipt. */
sealed interface CollectionCreateOutcome {
    data class Written(val write: CollectionWrite) : CollectionCreateOutcome
    data object Unknown : CollectionCreateOutcome
}

/** Store-owned work survives its observer; neither a view nor restored scalars can replay it. */
sealed interface CollectionCreateState {
    data object Pending : CollectionCreateState
    data class Finished(val result: CollectionCreateOutcome) : CollectionCreateState
}
