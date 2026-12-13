/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistedControlsAccessTest {
    @Test fun unavailableOrRevokedPermissionsAuthorizeNoTree() {
        assertTrue(readControlsGrants { emptyList() }.isEmpty())
        assertTrue(readControlsGrants { throw SecurityException("profile permission revoked") }.isEmpty())
        assertTrue(readControlsGrants { throw IllegalStateException("service unavailable") }.isEmpty())
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNeverTreatedAsARevocation() {
        readControlsGrants { throw CancellationException() }
    }
}
