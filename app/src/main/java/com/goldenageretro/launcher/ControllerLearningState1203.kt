/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Bundle
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class ControllerLoad1203 { Loading, Ready, Failed, Unknown }
internal enum class ControllerFeedback1203 { Pending, ReadFailed, WriteFailed, Unknown, RetentionFailed }

/**
 * Main-confined desired controller choices and exact unresolved attempts (INV-89–92/96).
 * ControllerLayouts alone owns durable rows. The IO mutex orders actual writes, not just feedback;
 * stale queued attempts are refused before entering that writer. Closing a question never cancels this owner.
 */
internal class ControllerLearningState1203(private val scope: CoroutineScope,
    private val access: ControllerLearningAccess, restored: Bundle? = null) {
    private val restoration = ControllerLearningSnapshot1203.decode(restored)
    private val writer = Mutex()
    private var attempts by mutableStateOf(restoration.attempts.associateBy { it.digest })
    private var retentionFailed by mutableStateOf(restoration.unavailable)
    private var readPending by mutableStateOf(false)
    var known: Map<String, Int> = restoration.attempts.associate { it.digest to it.key }
        private set
    var load by mutableStateOf(ControllerLoad1203.Loading)
        private set
    private var readJob: Job? = null
    val initialRead: Job = scope.launch(Dispatchers.IO) { read() }.also { readJob = it }

    val feedback: ControllerFeedback1203? get() = when {
        retentionFailed -> ControllerFeedback1203.RetentionFailed
        attempts.values.any { it.state == ControllerWrite1203.Failed } -> ControllerFeedback1203.WriteFailed
        attempts.values.any { it.state == ControllerWrite1203.Unknown } -> ControllerFeedback1203.Unknown
        load == ControllerLoad1203.Failed || load == ControllerLoad1203.Unknown -> ControllerFeedback1203.ReadFailed
        readPending || attempts.values.any { it.state == ControllerWrite1203.Pending } -> ControllerFeedback1203.Pending
        else -> null
    }
    val canRetry: Boolean get() = load == ControllerLoad1203.Failed || load == ControllerLoad1203.Unknown ||
        attempts.values.any { it.state != ControllerWrite1203.Pending }

    fun accept(digest: String, key: Int) {
        main()
        require(ControllerLearningSnapshot1203.validDigest(digest) && ControllerLearningSnapshot1203.validKey(key))
        known = known + (digest to key)
        submit(ControllerAttempt1203(digest, key, ControllerWrite1203.Pending))
    }

    fun retry() {
        main()
        if ((load == ControllerLoad1203.Failed || load == ControllerLoad1203.Unknown) && readJob?.isActive != true) {
            readPending = true
            load = ControllerLoad1203.Loading
            readJob = scope.launch(Dispatchers.IO) { read() }
        }
        attempts.values.filter { it.state != ControllerWrite1203.Pending }.forEach {
            submit(ControllerAttempt1203(it.digest, it.key, ControllerWrite1203.Pending))
        }
    }

    fun snapshot(): Bundle {
        main()
        val saved = ControllerLearningSnapshot1203.encode(attempts.values, retentionFailed)
        if (saved.getBoolean("unavailable")) retentionFailed = true
        return saved
    }

    private fun submit(attempt: ControllerAttempt1203) {
        attempts = attempts + (attempt.digest to attempt)
        scope.launch(Dispatchers.IO) {
            try {
                writer.withLock {
                    val current = withContext(Dispatchers.Main) { attempts[attempt.digest] === attempt }
                    if (current) {
                        access.learn(attempt.digest, attempt.key)
                        withContext(Dispatchers.Main) {
                            if (attempts[attempt.digest] === attempt) {
                                attempts = attempts - attempt.digest
                                if (attempts.isEmpty() && !restoration.unavailable) retentionFailed = false
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                unresolved(attempt, ControllerWrite1203.Unknown)
                throw cancelled
            } catch (_: Exception) {
                // The public store may refuse through SQLite/IO/runtime boundaries; expose failure, never success.
                unresolved(attempt, ControllerWrite1203.Failed)
            }
        }
    }

    private suspend fun unresolved(attempt: ControllerAttempt1203, state: ControllerWrite1203) {
        // Presentation cleanup only: never put ordinary reads/writes in NonCancellable.
        withContext(NonCancellable + Dispatchers.Main) {
            if (attempts[attempt.digest] === attempt) {
                attempts = attempts + (attempt.digest to ControllerAttempt1203(attempt.digest, attempt.key, state))
            }
        }
    }

    private suspend fun read() {
        try {
            val loaded = access.all()
            withContext(Dispatchers.Main) {
                known = loaded + known
                load = ControllerLoad1203.Ready
                readPending = false
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.Main) {
                load = ControllerLoad1203.Unknown
                readPending = false
            }
            throw cancelled
        } catch (_: Exception) {
            // A store read refusal is an explicit UI outcome, never an empty controller-layout database.
            withContext(Dispatchers.Main) {
                load = ControllerLoad1203.Failed
                readPending = false
            }
        }
    }

    private fun main() = check(Looper.myLooper() == Looper.getMainLooper())
}
