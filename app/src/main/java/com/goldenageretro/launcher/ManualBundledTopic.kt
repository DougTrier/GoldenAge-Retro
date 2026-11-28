/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

/** A passive bundled help binding; its producers supply immutable topic and phrase lists (baseline259). */
internal data class ManualBundledTopic(val id: String, val title: Int, val body: Int, val phrases: List<String>)
