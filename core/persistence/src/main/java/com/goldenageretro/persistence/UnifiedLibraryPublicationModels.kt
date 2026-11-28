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

/** Explicit candidate abandonment needs the exact current candidate and its build revision. */
internal data class UnifiedLibraryRestart(val activeId: UUID, val revision: Long)

/** Publication never grants a launch, availability or required product-test result. */
internal sealed interface UnifiedLibraryPublication {
    data class Published(val indexId: UUID, val source: UnifiedLibrarySourceStamp, val gameCount: Long) : UnifiedLibraryPublication
    data class RestartRequired(val activeId: UUID, val revision: Long) : UnifiedLibraryPublication
    data object Changed : UnifiedLibraryPublication
    data object SourceChanged : UnifiedLibraryPublication
    data object InvalidSnapshot : UnifiedLibraryPublication
    data object LimitReached : UnifiedLibraryPublication
    data object PublicationUncertain : UnifiedLibraryPublication
    data object Cancelled : UnifiedLibraryPublication
    data object Closed : UnifiedLibraryPublication
}
