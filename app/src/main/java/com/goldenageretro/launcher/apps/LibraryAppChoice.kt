/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import android.content.Context
import android.os.Process
import android.os.UserManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One decision for Apps, Native Ports and Android game details. Remove also suppresses auto-discovery. */
internal enum class LibraryAppChoice {
    ADD, PIN, REMOVE;

    fun update(packageName: String, previous: PortChoices): PortChoices = when (this) {
        ADD -> previous.copy(hidden = previous.hidden - packageName)
        PIN -> PortChoices(previous.pinned + packageName, previous.hidden - packageName)
        REMOVE -> PortChoices(previous.pinned - packageName, previous.hidden + packageName)
    }

    /**
     * Take turns in input order before switching dispatchers. Leaving the dialog cannot interrupt a
     * started write between the two stores or cancel the subsequent provider refresh.
     */
    suspend fun save(context: Context, packageName: String, expectedSerial: Long? = null): Boolean =
        edits.withLock {
            withContext(Dispatchers.IO + NonCancellable) {
                val app = context.applicationContext
                val serial = currentSerial(app) ?: return@withContext false
                if (expectedSerial != null && expectedSerial != serial) return@withContext false
                try {
                    val games = AndroidGameChoices(app)
                    val ports = NativePortsStore(app)
                    val wasAdded = (packageName to serial) in games.added()
                    val saved = persist(wasAdded, { games.set(packageName, serial, it) }) {
                        ports.update(packageName, this@LibraryAppChoice)
                    }
                    if (saved) AndroidGameList.refreshUnified(app, discover = this@LibraryAppChoice != REMOVE)
                    saved
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
            }
        }

    internal fun persist(wasAdded: Boolean, setAdded: (Boolean) -> Boolean, storePorts: () -> Boolean): Boolean {
        val add = this != REMOVE
        if (!setAdded(add)) return false
        if (storePorts()) return true
        if (wasAdded != add) setAdded(wasAdded)
        return false
    }

    companion object {
        private val edits = Mutex()

        fun currentSerial(context: Context): Long? = try {
            context.getSystemService(UserManager::class.java)
                ?.getSerialNumberForUser(Process.myUserHandle())?.takeIf { it >= 0 }
        } catch (_: RuntimeException) {
            null
        }
    }
}

internal data class PortChoices(val pinned: Set<String>, val hidden: Set<String>)

/** Leave line fitting to the UI and retain searchable text without cutting a UTF-16 surrogate pair. */
internal fun shelfAppLabel(label: String): String = label.take(120).dropLastWhile { it.isHighSurrogate() }
