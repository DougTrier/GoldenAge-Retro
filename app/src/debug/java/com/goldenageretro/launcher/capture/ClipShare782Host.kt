/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/** Debug-only, non-exported result host; it never launches any personal share target. */
class ClipShare782Host : ComponentActivity() {
    private val result782 = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        answer782 = it.data?.getBundleExtra("clip782.report")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(packageName == "com.goldenageretro.launcher.proof")
        setContentView(View(this))
    }

    /** Dispatches only the explicit disposable receiver and resets the one response slot. */
    fun dispatch782(payload: Intent) {
        check(payload.component == ComponentName(packageName + ".test",
            "com.goldenageretro.launcher.capture.ClipShare782Receiver"))
        answer782 = null
        result782.launch(payload)
    }

    /** Instrumentation observes a bounded in-memory result after Android returns to this host. */
    companion object {
        /** One in-flight, local test response; never durable data or an exported control channel. */
        @Volatile var answer782: Bundle? = null
            private set
    }
}
