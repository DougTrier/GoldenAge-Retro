/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.recovery

import com.goldenageretro.hardware.StartupLevel
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeResolver

/**
 * What a start sheds at each level of the ladder (RECOVERY-PATTERNS §3; IMPLEMENTATION-BASELINE-56). Nothing is deleted at
 * any level: a shed part is simply not read this start, and the next verified start reads it again.
 */
internal object StartupShedding {
    /**
     * Level 1 and above: the built-in default theme with no custom payload. No custom themes exist yet, so every start uses
     * the built-in theme today; this is where an imported theme is left out when themes arrive.
     */
    fun theme(level: StartupLevel): Theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    /** Level 2 and above: the library's projection and browse data are not read this start (they are derived and rebuildable). */
    fun libraryPaused(level: StartupLevel): Boolean = level >= StartupLevel.NoProjection && level != StartupLevel.Minimal
}
