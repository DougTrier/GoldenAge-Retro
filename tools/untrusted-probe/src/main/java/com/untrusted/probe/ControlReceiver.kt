/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.untrusted.probe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The control for the guarded-receiver test, and the reason its green means anything.
 *
 * `UntrustedCallerTest` concludes that the launcher's guarded receiver never ran by observing
 * that an ordered broadcast's result code came back untouched. On its own that is a weak
 * argument: a broadcast that silently went nowhere for any reason at all -- a wrong component
 * name, a typo in an action, a receiver that simply declines to set a code -- produces exactly
 * the same untouched result. The test would pass while measuring nothing.
 *
 * This receiver closes that hole. It belongs to the probe, is not exported, and does one thing:
 * it sets a distinctive result code. A test that broadcasts to it and sees the code change has
 * shown the apparatus can detect a receiver that runs, which is what makes the untouched code
 * elsewhere evidence of a guard rather than evidence of a dead test.
 */
class ControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        resultCode = RAN
    }

    companion object {
        const val ACTION = "com.untrusted.probe.action.CONTROL"
        const val RAN = 4242
    }
}
