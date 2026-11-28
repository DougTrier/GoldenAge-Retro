/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.keys.SteamGame
import com.goldenageretro.launcher.keys.SteamGamesCache
import com.goldenageretro.launcher.keys.UserKeyLogin
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Actual cache-read delivery and competing real loads; no provider request, credential seed or revision mutation. */
@RunWith(AndroidJUnit4::class)
class SteamLoad810Test {
    @Test fun aCurrentLoadReadsItsStoredRows() = scenario810("current", false, false, false)
    @Test fun bOldRowsCannotReplaceNewerRows() = scenario810("replace", true, false, false)
    @Test fun cOldEmptyReadCannotEraseNewerRows() = scenario810("old-empty", true, true, false)
    @Test fun dOldRowsCannotResurrectAfterNewerEmptyLoad() = scenario810("new-empty", true, false, true)

    private fun scenario810(label810: String, newer810: Boolean, oldEmpty810: Boolean, newEmpty810: Boolean) {
        val app810 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", app810.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("steam810-mode"))
        val root810 = File(app810.filesDir, "steam810-$label810-" + java.util.UUID.randomUUID())
        assertFalse(root810.exists()); assertTrue(root810.mkdir())
        val context810 = object : ContextWrapper(app810) { override fun getFilesDir(): File = root810 }
        val cache810 = SteamGamesCache(context810)
        val old810 = if (oldEmpty810) emptyList() else listOf(SteamGame(8101, "old810", 1))
        val new810 = if (newEmpty810) emptyList() else listOf(SteamGame(8102, "new810", 2))
        assertTrue(cache810.save(old810)); assertEquals(old810, cache810.read())
        val queue810 = DeliveryQueue810()
        val scope810 = CoroutineScope(SupervisorJob() + queue810)
        val type810 = Class.forName("com.goldenageretro.launcher.keys.SteamPageState")
        val state810 = type810.getDeclaredConstructor(UserKeyLogin::class.java, SteamGamesCache::class.java,
            Context::class.java, CoroutineScope::class.java).apply { isAccessible = true }
            .newInstance(UserKeyLogin.steam(app810), cache810, app810, scope810)
        try {
            val first810 = scope810.async { invoke810(state810, "load") }
            assertTrue(queue810.step810(first810))
            queue810.await810 { queue810.has810(first810) }
            if (newer810) {
                assertTrue(cache810.save(new810)); assertEquals(new810, cache810.read())
                val latest810 = scope810.async { invoke810(state810, "load") }
                queue810.finish810(latest810)
                assertEquals(new810, getter810(state810, "getGames"))
                assertEquals("Idle", getter810(state810, "getStatus").toString())
            }
            queue810.finish810(first810)
            val expected810 = if (newer810) new810 else old810
            assertEquals("older read must not replace the current list", expected810, getter810(state810, "getGames"))
            assertEquals(expected810, cache810.read())
            assertEquals("Idle", getter810(state810, "getStatus").toString())
        } finally {
            scope810.cancel()
            root810.deleteRecursively()
        }
    }

    private fun getter810(state810: Any, name810: String): Any = checkNotNull(state810.javaClass
        .getDeclaredMethod(name810).apply { isAccessible = true }.invoke(state810))

    private suspend fun invoke810(state810: Any, method810: String, vararg arguments810: Any?) {
        val target810 = state810.javaClass.declaredMethods.single { it.name == method810 }
            .apply { isAccessible = true }
        suspendCoroutineUninterceptedOrReturn<Any?> { continuation810 ->
            target810.invoke(state810, *arguments810, continuation810)
        }
    }

    private class DeliveryQueue810 : CoroutineDispatcher() {
        private data class Work810(val owner810: Job?, val block810: Runnable)
        private val work810 = mutableListOf<Work810>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(work810) { work810.add(Work810(context[Job], block)) }
        }
        fun has810(owner810: Job): Boolean = synchronized(work810) { work810.any { it.owner810 === owner810 } }
        fun step810(owner810: Job): Boolean {
            val next810 = synchronized(work810) {
                val index810 = work810.indexOfFirst { it.owner810 === owner810 }
                if (index810 < 0) null else work810.removeAt(index810)
            } ?: return false
            next810.block810.run(); return true
        }
        fun await810(condition810: () -> Boolean) {
            val deadline810 = SystemClock.elapsedRealtime() + 15_000
            while (!condition810()) {
                check(SystemClock.elapsedRealtime() < deadline810) { "owned delivery deadline" }
                SystemClock.sleep(10)
            }
        }
        fun finish810(owner810: Deferred<*>) {
            await810 { step810(owner810); owner810.isCompleted }
            runBlocking { owner810.await() }
        }
    }
}
