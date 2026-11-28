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
import android.os.StatFs
import com.goldenageretro.security.VaultResultAccess.cryptoValue

/** Called only inside opening admission before unpublished intent effects; never provisions or sweeps keys. */
internal object VaultReplacementAdmission {
    fun requireCapacity(context: Context, snapshot: VaultLayoutSnapshot) {
        val inventory = cryptoValue(KeystoreAccess(context).inventory(), VaultJournalFailure.RecoveryRequired)
        val available = try { StatFs(context.noBackupFilesDir.path).availableBytes }
        catch (_: IllegalArgumentException) { VaultAdmission.reject(VaultJournalFailure.TemporarilyUnavailable) }
        demand(VaultReplacementCapacity.permits(snapshot, inventory, available), VaultFileFailure.BudgetExceeded)
    }
}
