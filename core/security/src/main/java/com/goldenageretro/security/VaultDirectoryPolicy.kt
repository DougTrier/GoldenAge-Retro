/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.os.Process
import android.system.OsConstants
import android.system.StructStat

/**
 * Exact acquisition role of one directory; never a general permissive flag (INV-48, INV-113, INV-199).
 * Only the context-taking base entries assign AndroidManagedBase; every descendant is VaultOwned.
 */
internal enum class VaultDirectoryRole {
    /** Credential-vault directories this module creates: owner-only, no special, group or other bits. */
    VaultOwned,

    /** Only the exact Context.noBackupFilesDir parent, which Android itself creates as 0771. */
    AndroidManagedBase,
}

/** Shared read-only directory policy. It never chmods, resets, adopts or retries a weaker role. */
internal object VaultDirectoryPolicy {
    private const val PERMISSIONS = 511 // 0777
    private const val SPECIAL = 3584 // 07000: setuid, setgid and sticky.
    private const val VAULT_UNSAFE = 3647 // 07077: special, group and other bits.
    private const val PRIVATE = 448 // 0700
    private const val ANDROID_MANAGED = 505 // 0771: ContextImpl.ensurePrivateDirExists.

    fun accepts(role: VaultDirectoryRole, stat: StructStat): Boolean {
        val uid = Process.myUid()
        if (!OsConstants.S_ISDIR(stat.st_mode) || stat.st_ino == 0L || stat.st_uid != uid) return false
        return when (role) {
            VaultDirectoryRole.VaultOwned -> stat.st_mode and VAULT_UNSAFE == 0
            // Group bits are only tolerable when the group is this app's own per-user group.
            VaultDirectoryRole.AndroidManagedBase -> stat.st_mode and SPECIAL == 0 &&
                when (stat.st_mode and PERMISSIONS) {
                    PRIVATE -> true
                    ANDROID_MANAGED -> stat.st_gid == uid
                    else -> false
                }
        }
    }
}
