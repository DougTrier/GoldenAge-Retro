/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.CollectionEditorFailure

/** DRAFT_KEPT acknowledges raw text only; effective-name difference does not establish invalidity. */
internal enum class CollectionNoticePhase { PENDING, KEPT, DRAFT_KEPT, UNCERTAIN, FAILED }

/** Presentation evidence only: no retry, navigation, write or launch capability. */
internal data class CollectionStatusNotice(val phase: CollectionNoticePhase,
    val failure: CollectionEditorFailure? = null)
