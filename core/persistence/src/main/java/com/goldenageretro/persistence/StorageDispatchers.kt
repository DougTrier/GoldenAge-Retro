/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.goldenageretro.persistence

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

// IO views are elastic siblings of the default IO quota. Synchronous DocumentsProvider
// callers can occupy that entire quota while waiting for a credential-backed connection.
// Keep both the vault and its nested Room transactions off the callers' permits.
val CredentialIo: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(4)
internal val StoreIo: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(16)
