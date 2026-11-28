/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Qualifies the actually loaded app engine; no owner database or activity is used. */
class SQLiteRuntimeIdentityTest {
    @Test fun loadedAppEngineHasTheFixedVersion() {
        assertResourceCleanup()
        assertEquals("3.53.4", query("SELECT sqlite_version()"))
    }

    @Test fun loadedAppEngineHasTheExactReviewedSource() {
        assertEquals(
            "2026-07-24 19:02:57 bf7c7f30031888f4e796e429ab3978879485813aaca6f641c7b33e4e09459bcc",
            query("SELECT sqlite_source_id()")
        )
    }

    private fun query(sql: String): String = closed(BundledSQLiteDriver().open(":memory:")) { db ->
        closed(db.prepare(sql)) { statement -> assertTrue(statement.step()); statement.getText(0) }
    }

    /** Test-only scope avoids calls into a cleanup helper removed from the optimized target. */
    private inline fun <T : AutoCloseable, R> closed(resource: T, body: (T) -> R): R {
        var primary: Throwable? = null
        try {
            return body(resource)
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            if (primary == null) resource.close()
            else try {
                resource.close()
            } catch (closeFailure: Throwable) {
                SQLiteIdentityResources.suppress(primary, closeFailure)
            }
        }
    }

    private class CloseProbe(val failure: Throwable? = null) : AutoCloseable {
        var calls = 0
        override fun close() { calls++; failure?.let { throw it } }
    }

    private fun caught(probe: CloseProbe, primary: Throwable? = null): Throwable? {
        try {
            closed(probe) { if (primary != null) throw primary }
        } catch (failure: Throwable) {
            return failure
        }
        return null
    }

    /** Independent success/body/close/both probes; each resource closes once, preserving error identities. */
    private fun assertResourceCleanup() {
        val success = CloseProbe()
        assertNull(caught(success))
        assertEquals(1, success.calls)
        val bodyFailure = IllegalStateException("body")
        val body = CloseProbe()
        assertSame(bodyFailure, caught(body, bodyFailure))
        assertEquals(1, body.calls)
        val closeFailure = IllegalArgumentException("close")
        val close = CloseProbe(closeFailure)
        assertSame(closeFailure, caught(close))
        assertEquals(1, close.calls)
        val primary = IllegalStateException("primary")
        val secondary = IllegalArgumentException("secondary")
        val both = CloseProbe(secondary)
        assertSame(primary, caught(both, primary))
        assertArrayEquals(arrayOf(secondary), SQLiteIdentityResources.suppressed(primary))
        assertEquals(1, both.calls)
        val self = CloseProbe(primary)
        assertSame(primary, caught(self, primary))
        assertEquals(1, self.calls)
        assertArrayEquals(arrayOf(secondary), SQLiteIdentityResources.suppressed(primary))
    }
}
