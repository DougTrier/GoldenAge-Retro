/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock

/** Private request owner. Never started, exported, or allowed to execute arbitrary URLs. */
class ScreenScraperRequestService : Service() {
    private val references = ScreenScraperMediaReferences(SystemClock::elapsedRealtime)
    override fun onCreate() { super.onCreate(); ScreenScraperClient.configure(this) }
    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) { reply?.writeString(ScreenScraperParcel.DESCRIPTOR); return true }
            if (Binder.getCallingUid() != Process.myUid()
                || Looper.myLooper() == Looper.getMainLooper()) throw SecurityException()
            val output = Parcel.obtain()
            try {
                check(reply != null && flags and IBinder.FLAG_ONEWAY == 0 && !data.hasFileDescriptors()
                    && data.dataSize() <= ScreenScraperParcel.MAX_PARCEL)
                data.enforceInterface(ScreenScraperParcel.DESCRIPTOR)
                when (code) {
                    ScreenScraperParcel.ACCOUNT -> {
                        val login = checkNotNull(ScreenScraperParcel.login(data)); finished(data)
                        ScreenScraperParcel.result(output, ScreenScraperClient.account(login.user,
                            login.password)) { ScreenScraperParcel.account(output, it) }
                    }
                    ScreenScraperParcel.INFRASTRUCTURE -> {
                        finished(data); ScreenScraperParcel.result(output, ScreenScraperClient.infrastructure(),
                            output::writeInt)
                    }
                    ScreenScraperParcel.GAME -> {
                        val login = ScreenScraperParcel.login(data)
                        val system = data.readInt(); check(system > 0)
                        val name = ScreenScraperParcel.text(data)
                        val size = ScreenScraperParcel.optional(data, 24)?.toLong()?.also { check(it >= 0) }
                        val fingerprint = when (data.readInt()) {
                            0 -> null
                            1 -> Fingerprint(data.readLong().also { check(it >= 0) }, ScreenScraperParcel.text(data, 8),
                                ScreenScraperParcel.text(data, 32), ScreenScraperParcel.text(data, 40),
                                    ScreenScraperParcel.optional(data))
                            else -> error("invalid fingerprint marker")
                        }
                        finished(data)
                        ScreenScraperParcel.result(output, ScreenScraperClient.game(login, system, name, size,
                            fingerprint)) {
                            ScreenScraperParcel.game(output, it, references)
                        }
                    }
                    ScreenScraperParcel.MEDIA -> {
                        val reference = ScreenScraperParcel.text(data,
                            ScreenScraperMediaReferences.MAX_REFERENCE); finished(data)
                        val bytes = references.open(reference)?.let(ScreenScraperClient::download)
                        output.writeInt(if (bytes == null) 0 else 1)
                        if (bytes != null) try { ScreenScraperMediaTransfer.write(output, bytes,
                            cacheDir) } finally { bytes.fill(0) }
                    }
                    ScreenScraperParcel.CLEAR -> { finished(data); references.clear(); output.writeInt(1) }
                    else -> error("invalid operation")
                }
                check(output.dataSize() <= ScreenScraperParcel.MAX_PARCEL)
                reply.writeNoException(); reply.appendFrom(output, 0, output.dataSize())
            } catch (_: Exception) {
                // Stable failure only. Do not serialize exceptions, URLs or request arguments.
                reply?.setDataSize(0); reply?.writeException(SecurityException())
            } finally { output.recycle() }
            return true
        }
    }
    override fun onBind(intent: Intent?): IBinder = binder
    private fun finished(data: Parcel) { check(data.dataAvail() == 0) }

}
