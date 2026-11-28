/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.apps

import android.content.ComponentName

/** Android accepted only the named handoff; never proof of installation/removal/role change. */
internal enum class AppManagementOutcome {
    OpenedAppInfo, OpenedHome, OpenedHomeSettings, Unavailable, Unsupported, Refused
}

/** Off-main admission of the exact launch activity and profile, sending nothing. */
internal sealed interface AppManagementPreparation {
    data class Prepared(val entry: AppEntry) : AppManagementPreparation
    data class Rejected(val outcome: AppManagementOutcome) : AppManagementPreparation
}

/** One current-profile Home component; label is presentation, never identity. */
internal data class AndroidHomeTarget(val label: String, val component: ComponentName)

/** Complete empty enumeration is not an unavailable read; adapter supplies immutable copied lists. */
internal sealed interface AndroidHomeRead {
    data class Complete(val targets: List<AndroidHomeTarget>) : AndroidHomeRead
    data class Failed(val outcome: AppManagementOutcome) : AndroidHomeRead
}
