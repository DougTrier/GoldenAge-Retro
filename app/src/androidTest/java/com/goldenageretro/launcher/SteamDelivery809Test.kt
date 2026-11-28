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
import com.goldenageretro.launcher.keys.RaResult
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Actual private page-state delivery plus newer real load; no provider request or supplied credential. */
@RunWith(AndroidJUnit4::class)
class SteamDelivery809Test {
    @Test fun aCurrentSavedListReportsListed() = scenario809("current-kept", true, false)
    @Test fun bCurrentFailedWriteReportsNotKept() = scenario809("current-failed", false, false)
    @Test fun cLateSavedListCannotReplaceTheNewerLoadStatus() = scenario809("late-kept", true, true)
    @Test fun dLateFailedWriteCannotReplaceTheNewerLoadStatus() = scenario809("late-failed", false, true)

    private fun scenario809(label809: String, writable809: Boolean, newer809: Boolean) {
        val app809 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", app809.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("steam809-mode"))
        val root809 = File(app809.filesDir, "steam809-$label809-" + java.util.UUID.randomUUID())
        assertFalse(root809.exists()); assertTrue(root809.mkdir())
        val parent809 = if (writable809) root809 else File(root809, "not-directory").apply { writeText("owned809") }
        val context809 = object : ContextWrapper(app809) { override fun getFilesDir(): File = parent809 }
        val cache809 = SteamGamesCache(context809)
        val queue809 = DeliveryQueue809()
        val scope809 = CoroutineScope(SupervisorJob() + queue809)
        val type809 = Class.forName("com.goldenageretro.launcher.keys.SteamPageState")
        val state809 = type809.getDeclaredConstructor(UserKeyLogin::class.java, SteamGamesCache::class.java,
            Context::class.java, CoroutineScope::class.java).apply { isAccessible = true }
            .newInstance(UserKeyLogin.steam(app809), cache809, app809, scope809)
        val owned809 = listOf(SteamGame(8091, "result809", 7))
        try {
            val old809 = scope809.async { invoke809(state809, "publishResult", 0L, RaResult.Ok(owned809), "") }
            assertTrue(queue809.step809(old809))
            queue809.await809 { queue809.has809(old809) }
            var latest809: String? = null
            if (newer809) {
                val load809 = scope809.async { invoke809(state809, "load") }
                queue809.finish809(load809)
                assertNotNull(type809.getDeclaredMethod("getObserved").apply { isAccessible = true }.invoke(state809))
                latest809 = status809(state809)
                assertEquals("Idle", latest809)
                assertEquals(if (writable809) owned809 else emptyList<SteamGame>(), cache809.read())
            }
            queue809.finish809(old809)
            assertEquals(latest809 ?: if (writable809) "Listed" else "NotKept", status809(state809))
            assertEquals(if (writable809) owned809 else emptyList<SteamGame>(), cache809.read())
        } finally {
            scope809.cancel()
            root809.deleteRecursively()
        }
    }

    private fun status809(state809: Any): String = checkNotNull(state809.javaClass.getDeclaredMethod("getStatus")
        .apply { isAccessible = true }.invoke(state809)).toString()

    private suspend fun invoke809(state809: Any, method809: String, vararg arguments809: Any?) {
        val target809 = state809.javaClass.declaredMethods.single { it.name == method809 }
            .apply { isAccessible = true }
        suspendCoroutineUninterceptedOrReturn<Any?> { continuation809 ->
            target809.invoke(state809, *arguments809, continuation809)
        }
    }

    private class DeliveryQueue809 : CoroutineDispatcher() {
        private data class Work809(val owner809: Job?, val block809: Runnable)
        private val work809 = mutableListOf<Work809>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(work809) { work809.add(Work809(context[Job], block)) }
        }
        fun has809(owner809: Job): Boolean = synchronized(work809) { work809.any { it.owner809 === owner809 } }
        fun step809(owner809: Job): Boolean {
            val next809 = synchronized(work809) {
                val index809 = work809.indexOfFirst { it.owner809 === owner809 }
                if (index809 < 0) null else work809.removeAt(index809)
            } ?: return false
            next809.block809.run(); return true
        }
        fun await809(condition809: () -> Boolean) {
            val deadline809 = SystemClock.elapsedRealtime() + 15_000
            while (!condition809()) {
                check(SystemClock.elapsedRealtime() < deadline809) { "owned delivery deadline" }
                SystemClock.sleep(10)
            }
        }
        fun finish809(owner809: Deferred<*>) {
            await809 { step809(owner809); owner809.isCompleted }
            runBlocking { owner809.await() }
        }
    }
}
