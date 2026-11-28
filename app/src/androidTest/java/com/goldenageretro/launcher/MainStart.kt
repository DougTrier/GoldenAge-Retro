/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry

/**
 * How a test starts Main: as Android starts it. On Android 11 a Home app's Main lives in the Home task from the first
 * Home press, and a Main started from a launcher icon can never become it (October 14, INV-184, INV-515), so while
 * this app holds the Home role there, Main starts through Home. Everywhere else, the launcher start as before.
 */
internal fun mainStart(): Intent {
    val main = ComponentName(InstrumentationRegistry.getInstrumentation().targetContext, MainActivity::class.java)
    return if (mainStartsThroughHome()) Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(main)
    else Intent.makeMainActivity(main)
}

/** Android 11 with this app holding the Home role. */
internal fun mainStartsThroughHome(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
    InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(RoleManager::class.java)
        ?.isRoleHeld(RoleManager.ROLE_HOME) == true
