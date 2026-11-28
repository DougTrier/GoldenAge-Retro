/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.persistence.ScrapeRunOptions
import com.goldenageretro.persistence.ScrapeRunProvider
import com.goldenageretro.persistence.ScrapeRunRole

/** Explicit stable role mapping; presentation enum order is never the stored bit assignment. */
internal object ScrapeRunChoices {
    fun screen(choice: ScrapeChoice.Choice, observed: ScraperLogin.Observed): ScrapeRunOptions =
        ScrapeRunOptions(ScrapeRunProvider.SCREEN_SCRAPER,
            choice.kinds.fold(0) { mask, kind -> mask or ScrapeRunRole.valueOf(kind.name).bit }, choice.details,
            observed.credentialRevision, observed.credentialBinding)

    fun choice(options: ScrapeRunOptions): ScrapeChoice.Choice {
        require(options.provider == ScrapeRunProvider.SCREEN_SCRAPER)
        val kinds = MediaKind.entries.filter { options.roles and ScrapeRunRole.valueOf(it.name).bit != 0 }.toSet()
        return ScrapeChoice.Choice(kinds, options.details)
    }

    fun free(): ScrapeRunOptions = ScrapeRunOptions(ScrapeRunProvider.FREE_ART,
        ScrapeRunOptions.FREE_ROLES, false, ScrapeRunOptions.NO_CREDENTIAL)
}
