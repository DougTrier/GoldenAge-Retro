/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import com.goldenageretro.theme.Theme

/** Two local book sections, never a third workspace pane or a hidden live reader. */
@Composable
internal fun ManualBookSection(theme: Theme, resources: Boolean, onSection: (Boolean) -> Unit,
    active: Boolean, onActive: () -> Unit, onInputActive: () -> Unit, showHeader: Boolean,
    embedded: Boolean = false, categoryRequest: HelpResourceCategoryRequest? = null,
    onCategoriesLoaded: (List<ManualDeckEntry>) -> Unit = {},
    onActiveCategoryChanged: (String?, String?) -> Unit = { _, _ -> },
    inlineHeaderSearch: Boolean = false,
    onHeaderSearchChanged: (HelpResourceHeaderSearch?) -> Unit = {},
    compactInput: Boolean = false,
    instructions: @Composable () -> Unit) {
    val sections = rememberSaveableStateHolder()
    ManualViewport945(theme, "book-section", resources, spaceAfterHeader = !compactInput, header = {
        if (showHeader && !compactInput) {
            FlowRow(Modifier.fillMaxWidth().onSizeChanged(rememberManualFloorListener("book-section")),
                horizontalArrangement = Arrangement.spacedBy(theme.tight()),
                verticalArrangement = Arrangement.spacedBy(theme.tight())) {
                ManualBookActions(theme, resources) { selected ->
                    onActive()
                    onSection(selected)
                }
            }
        }
    }) {
        if (resources) sections.SaveableStateProvider("resources") {
            HelpResourcesPane(theme, active, onActive, onInputActive, embedded = embedded,
                categoryRequest = categoryRequest, onCategoriesLoaded = onCategoriesLoaded,
                onActiveCategoryChanged = onActiveCategoryChanged,
                inlineHeaderSearch = inlineHeaderSearch,
                onHeaderSearchChanged = onHeaderSearchChanged) { onSection(false) }
        } else sections.SaveableStateProvider("instructions") { instructions() }
    }
}

@Composable
internal fun ManualBookActions(theme: Theme, resources: Boolean, onSection: (Boolean) -> Unit) {
    Action(stringResource(R.string.help_instructions), theme, primary = !resources, compact = true) {
        onSection(false)
    }
    Action(stringResource(R.string.help_resources), theme, primary = resources, compact = true) {
        onSection(true)
    }
}

/** An explicit Manual topic chooses Instructions without changing the active workspace pane. */
@Composable
internal fun ManualRequestedInstructions(request: ManualTopicRequest?, follow: ManualTopicRequest?,
    onSection: (Boolean) -> Unit) {
    LaunchedEffect(request, follow) {
        if (request != null || follow != null) onSection(false)
    }
}
