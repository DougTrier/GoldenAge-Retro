/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Blocking off-main IPC facade. An uncertain request is never retried or run locally. */
internal object ScreenScraperRequests {
    val isHandler: Boolean get() = Application.getProcessName().endsWith(":screenscraper")
    @Volatile private var context = java.lang.ref.WeakReference<Context>(null)
    @Volatile private var binder: IBinder? = null
    @Volatile private var epoch = java.util.UUID.randomUUID().toString()
    private var connection: ServiceConnection? = null
    private var ready = CountDownLatch(1)

    fun configure(value: Context) { context = java.lang.ref.WeakReference(value.applicationContext) }
    private fun bind(): IBinder {
        check(Looper.myLooper() != Looper.getMainLooper())
        val app = checkNotNull(context.get())
        val waiting = synchronized(this) {
            if (binder?.isBinderAlive == true) return checkNotNull(binder)
            if (connection == null) {
                ready = CountDownLatch(1)
                val latch = ready
                val next = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        synchronized(this@ScreenScraperRequests) { if (connection === this) binder = service }
                        latch.countDown()
                    }
                    override fun onServiceDisconnected(name: ComponentName?) { discard(this, app); latch.countDown() }
                    override fun onBindingDied(name: ComponentName?) { discard(this, app); latch.countDown() }
                    override fun onNullBinding(name: ComponentName?) { discard(this, app); latch.countDown() }
                }
                connection = next
                if (!app.bindService(Intent(app, ScreenScraperRequestService::class.java), next,
                    Context.BIND_AUTO_CREATE)) {
                    connection = null; latch.countDown()
                }
            }
            ready
        }
        if (!waiting.await(15, TimeUnit.SECONDS)) {
            synchronized(this) { if (ready === waiting) connection?.let { discard(it, app) } }
            error("binding unavailable")
        }
        return checkNotNull(binder).also { check(it.isBinderAlive) }
    }
    @Synchronized private fun discard(value: ServiceConnection, app: Context) {
        if (connection === value) {
            binder = null
            connection = null
            runCatching { app.unbindService(value) }
        }
    }

    private fun <T> call(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): T {
        val remote = bind(); val input = Parcel.obtain(); val output = Parcel.obtain()
        return try {
            input.writeInterfaceToken(ScreenScraperParcel.DESCRIPTOR); write(input)
            check(input.dataSize() <= ScreenScraperParcel.MAX_PARCEL)
            check(remote.transact(code, input, output, 0)); output.readException()
            check(output.dataSize() <= ScreenScraperParcel.MAX_PARCEL)
            read(output).also { check(output.dataAvail() == 0) }
        } finally { input.recycle(); output.recycle() }
    }
    private fun <T> request(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): ScraperResult<T> = try {
        call(code, write) { ScreenScraperParcel.result(it) { read(it) } }
    } catch (_: Exception) { ScraperResult.Unreachable("request unavailable") }

    fun account(user: String, password: String): ScraperResult<ScraperAccount> = request(ScreenScraperParcel.ACCOUNT,
        { ScreenScraperParcel.login(it, ScraperLogin.Saved(user, password)) }, ScreenScraperParcel::account)
    fun infrastructure(): ScraperResult<Int> = request(ScreenScraperParcel.INFRASTRUCTURE, {}, Parcel::readInt)
    fun game(login: ScraperLogin.Saved?, system: Int, name: String, size: Long?,
        fingerprint: Fingerprint?): ScraperResult<ScrapedGame> =
        gameRequest(login, system, name, size, fingerprint)

    private fun gameRequest(login: ScraperLogin.Saved?, system: Int, name: String, size: Long?,
        fingerprint: Fingerprint?): ScraperResult<ScrapedGame> {
        val issued = epoch
        return when (val result = request(ScreenScraperParcel.GAME, { out ->
            ScreenScraperParcel.login(out, login); out.writeInt(system); out.writeString(name);
                out.writeString(size?.toString())
            out.writeInt(if (fingerprint == null) 0 else 1)
            fingerprint?.let { out.writeLong(it.size); out.writeString(it.crc32); out.writeString(it.md5)
                out.writeString(it.sha1); out.writeString(it.innerName) }
        }, ScreenScraperParcel::game)) {
            is ScraperResult.Ok -> ScraperResult.Ok(result.value.copy(media = result.value.media.mapValues { (_,
                file) ->
                file.copy(url = "$issued:${file.url}")
            }))
            else -> result
        }
    }

    fun download(reference: String): ByteArray? = try {
        val prefix = "$epoch:"
        check(reference.startsWith(prefix))
        call(ScreenScraperParcel.MEDIA, { it.writeString(reference.removePrefix(prefix)) }) { input ->
            when (input.readInt()) {
                0 -> null
                1 -> ScreenScraperMediaTransfer.read(input)
                else -> error("invalid media marker")
            }
        }
    } catch (_: Exception) { null }

    /** Local invalidation is fail-closed and cleanly resets the binding on failure so subsequent calls recover. */
    fun clear() {
        epoch = java.util.UUID.randomUUID().toString()
        try {
            if (binder != null) call(ScreenScraperParcel.CLEAR, {}) { check(it.readInt() == 1) }
        } catch (_: Exception) {
            val app = context.get()
            synchronized(this) {
                val active = connection
                if (active != null && app != null) discard(active, app)
                else { binder = null; connection = null }
            }
        }
    }
}
