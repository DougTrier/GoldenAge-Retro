/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.Context
import android.os.UserManager
import android.system.ErrnoException
import android.system.OsConstants
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import kotlin.coroutines.CoroutineContext
import com.goldenageretro.persistence.CredentialIo
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Shared read-only Android failure boundary; cancellation/programming errors are not partial success. */
internal object VaultObservationBoundary {
    suspend fun <T> read(context: Context, action: (CoroutineContext) -> T): VaultFileResult<T> =
        withContext(CredentialIo) {
            try {
                demand(!context.isDeviceProtectedStorage, VaultFileFailure.InvalidInput)
                demand(context.getSystemService(UserManager::class.java)?.isUserUnlocked == true,
                    VaultFileFailure.TemporarilyUnavailable)
                val coroutine = currentCoroutineContext()
                coroutine.ensureActive()
                val result = action(coroutine)
                coroutine.ensureActive()
                VaultFileResult.Success(result)
            } catch (error: VaultObservationFailure) {
                VaultFileResult.Failure(error.reason)
            } catch (error: ErrnoException) {
                val reason = when (error.errno) {
                    OsConstants.ENOENT -> VaultFileFailure.Missing
                    OsConstants.ELOOP, OsConstants.ENOTDIR -> VaultFileFailure.CorruptOrUnsafe
                    else -> VaultFileFailure.TemporarilyUnavailable
                }
                VaultFileResult.Failure(reason)
            } catch (_: DirectoryIteratorException) {
                VaultFileResult.Failure(VaultFileFailure.TemporarilyUnavailable)
            } catch (_: IOException) {
                VaultFileResult.Failure(VaultFileFailure.TemporarilyUnavailable)
            } catch (_: SecurityException) {
                VaultFileResult.Failure(VaultFileFailure.TemporarilyUnavailable)
            }
        }
}
