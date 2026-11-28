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
internal class OdinProofDs : OdinLaunchProof("nintendo-ds", "nintendo ds games", "com.dsemu.drastic") {
    @Test fun choosingADsGameSendsItAndTheReturnIsHandledOnce() = prove()
}
