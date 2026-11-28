/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Current platform authority, never a persisted preference or a remembered permission-dialog answer (INV-328). */
object LocalNetworkAccess {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < 37 ||
        context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
}
