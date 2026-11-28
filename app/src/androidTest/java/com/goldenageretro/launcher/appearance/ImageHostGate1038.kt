/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher

/** A hidden keyboard alone cannot prove that its still-focused editor returned control to the outer host. */
internal fun imageHostReturned1038(input: ImageFormInput1034, field: SemanticsMatcher, hidden: Boolean): Boolean =
    hidden && input.target(field).let { editor ->
        editor.config.getOrNull(SemanticsProperties.Focused) == false && nearestHostFocused1038(editor)
    }

private fun nearestHostFocused1038(editor: SemanticsNode): Boolean {
    var next = editor.parent
    repeat(ANCESTORS1038) {
        val current = next ?: return false
        val focus = current.config.getOrNull(SemanticsProperties.Focused)
        if (focus != null) return focus
        next = current.parent
    }
    error("Image1038 unexpected semantic ancestor depth")
}

private const val ANCESTORS1038 = 24
