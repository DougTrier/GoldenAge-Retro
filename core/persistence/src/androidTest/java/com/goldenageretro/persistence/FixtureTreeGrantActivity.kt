/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.DocumentsContract
import java.util.concurrent.CountDownLatch

/** Test-only host for a real DocumentsUI result; it never manufactures or grants a URI itself. */
internal class FixtureTreeGrantActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            // A public picker location hint, not a fabricated result or permission bypass.
            startActivityForResult(SafTreeGrantRequest.requestIntent().putExtra(
                DocumentsContract.EXTRA_INITIAL_URI,
                intent.data ?: DocumentsContract.buildDocumentUri(
                    "com.goldenageretro.persistence.test.saf-fixture", "goldenage-fixture-root"),
            ), REQUEST_TREE)
        }
    }

    @Deprecated("The test fixture deliberately exercises the platform activity-result boundary.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_TREE) return
        result = if (resultCode == RESULT_OK) SafTreeGrantRequest.resultFrom(data) else null
        completion.countDown()
        if (!intent.getBooleanExtra(KEEP_RESULT_HOST, false)) finish()
    }

    companion object {
        internal const val KEEP_RESULT_HOST = "keepResultHost"
        private const val REQUEST_TREE = 7
        @Volatile private var completion = CountDownLatch(0)
        @Volatile internal var result: SafTreeGrantResult? = null
            private set

        fun reset() {
            result = null
            completion = CountDownLatch(1)
        }

        fun awaitResult(timeoutMillis: Long): Boolean = completion.await(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
    }
}
