/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.app.Activity
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.transfer.ThemeColorSession
import com.goldenageretro.launcher.transfer.TransferServer
import com.goldenageretro.launcher.transfer.TransferStore
import java.io.File
import java.net.InetAddress
import org.json.JSONObject

/** Opt-in pinned loopback proof; its private completion marker never changes the theme. */
internal fun themeElementBrowserProof(activity: Activity, root: File, wait: (File) -> Unit) {
    val nonce = InstrumentationRegistry.getArguments().getString("browserElementNonce") ?: return
    check(nonce.matches(Regex("[0-9a-f]{32}")))
    val completion = File(activity.cacheDir, "element-browser-$nonce.done")
    check(!completion.exists())
    val server = TransferServer(activity, InetAddress.getByName("127.0.0.1"),
        TransferStore(activity, File(root, "element-browser-journal.jsonl")), ThemeColorSession(activity)) { }
    try {
        server.start()
        val state = JSONObject().put("origin", server.origin).put("fingerprint", server.fingerprint)
            .put("code", server.code).put("nonce", nonce)
        InstrumentationRegistry.getInstrumentation().sendStatus(0,
            Bundle().apply { putString("goldenageBrowserElement", state.toString()) })
        wait(completion)
    } finally { server.stop(); completion.delete() }
}
