/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.faulty.emulator

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Process
import java.io.File
import java.util.concurrent.CountDownLatch

/**
 * One emulator entry point that receives a game the way every emulator route sends it, writes one receipt, then
 * misbehaves in its own way (IMPLEMENTATION-BASELINE-529, INV-177).
 *
 * The receipt is the launcher test's only window into this app: one line saying which fault ran, the action it was
 * started with, the game link it was handed and whether the read grant for that one file arrived with it. Each game
 * link carries a token of the test's own, so a test counts exactly the hand-offs it made, and a second line for the
 * same token is a second delivery. A recreation after a configuration change is not a hand-off and writes nothing.
 *
 * Receipts go to a file of this app's own, which the test reads through [ReceiptsProvider]; never to logcat
 * (INV-385). The line is written and closed before the fault, so a crash or a hang cannot lose it, and it outlives a
 * force-stop or the launcher's death for a phased test. Uninstalling the fixture removes it.
 */
abstract class FaultyActivity : Activity() {
    /** The fault, as the receipt names it. */
    protected abstract val fault: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receipt(intent)
    }

    private fun receipt(received: Intent) {
        val game = received.data
        val granted = game != null && checkUriPermission(game, Process.myPid(), Process.myUid(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
        val line = "received fault=$fault action=${received.action} granted=$granted game=$game\n"
        File(filesDir, RECEIPTS).appendText(line)
    }

    companion object {
        /** The file, in this app's own files folder, that every entry point appends its receipt to. */
        const val RECEIPTS = "receipts.txt"
    }
}

/** Closes before it shows anything: an emulator that returns at once. */
class ExitsAtOnceActivity : FaultyActivity() {
    override val fault = "exits"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
    }
}

/** Throws while starting, in a process of its own: an emulator that crashes on the game it was handed. */
class CrashesActivity : FaultyActivity() {
    override val fault = "crashes"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        throw IllegalStateException("Faulty Emulator crashes on every game it is handed")
    }
}

/**
 * Shows its first frame, then blocks its own main thread for good, in a process of its own: an emulator that hangs in
 * front of the player. Only a force-stop ends it.
 */
class HangsActivity : FaultyActivity() {
    override val fault = "hangs"

    override fun onResume() {
        super.onResume()
        window.decorView.post { NEVER.await() }
    }

    private companion object {
        /** Never counted down. */
        val NEVER = CountDownLatch(1)
    }
}

/** Stays in front, responsive and doing nothing, until it is force-stopped: an emulator ended from outside. */
class WaitsActivity : FaultyActivity() {
    override val fault = "waits"
}

/**
 * The entry point the test disables at the instant of the send, after the launcher's last check, so Android itself
 * refuses the start. Reaching it at all writes a receipt, which that test counts as a failure.
 */
class RefusesActivity : FaultyActivity() {
    override val fault = "refuses"
}
