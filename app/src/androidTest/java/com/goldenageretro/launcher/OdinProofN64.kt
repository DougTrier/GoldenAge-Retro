/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

/** Odin live proof for one route (see [OdinLaunchProof]). */
@RunWith(AndroidJUnit4::class)
internal class OdinProofN64 : OdinLaunchProof("nintendo-64", "nintendo 64 games", "org.mupen64plusae.v3.fzurita") {
    @Test fun choosingAnN64GameSendsItAndTheReturnIsHandledOnce() = prove()
}
