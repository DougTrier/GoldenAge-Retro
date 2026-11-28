/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.util.Collections

/**
 * The append-only reading order shared by the renderer, literal catalog and task phrases (baseline259).
 * Existing twenty-nine positions are unchanged; the October 2026 pages' topics follow the thirty-five (baseline 618). Snapshot the topic list and each producer's phrase list;
 * reading this data has no application, storage, provider or navigation effect.
 */
internal object ManualAdditionalTopics {
    val ALL: List<ManualBundledTopic> = Collections.unmodifiableList(
        (ManualLibraryTopics.ALL + ManualAppsBbsTopics.ALL + ManualLauncherTopics.ALL + ManualFeatureTopics.ALL).map { topic ->
            topic.copy(phrases = Collections.unmodifiableList(ArrayList(topic.phrases)))
        })
}
