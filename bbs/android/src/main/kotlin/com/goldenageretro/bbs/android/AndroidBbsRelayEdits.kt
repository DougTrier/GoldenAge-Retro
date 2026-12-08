/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.BbsState
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException

/**
 * Coalesced process-local reservation and foreground retry coordinator for BBS relay-policy and name/welcome edits,
 * extracted from [AndroidBbs].
 */
internal class AndroidBbsRelayEdits(private val elapsed: () -> Long) {
    private class PendingRelayEdit(val owner: BbsState, val edit: BbsState.RelayEdit, val at: Long)
    private class SubmittedRelayEdit(
        val pending: PendingRelayEdit,
        val engine: BbsEngine,
        val receipt: BbsEngine.RelaySaveReceipt,
    )

    enum class RelayDrain { IDLE, ATTEMPTED, UNKNOWN }

    private val relaySaves = Any()
    private var pendingRelayEdit: PendingRelayEdit? = null
    private var submittedRelayEdit: SubmittedRelayEdit? = null
    private var nameEdit: AndroidBbs.NameEditView? = null
    private var uncertainNameOwner: BbsEngine? = null

    fun editRelayPolicy(
        owner: BbsState?,
        draft: String,
        consent: BbsState.RelayConsent,
    ): AndroidBbs.RelayEditResult = synchronized(relaySaves) {
        val current = owner ?: return@synchronized AndroidBbs.RelayEditResult.UNAVAILABLE
        when (val reserved = current.reserveRelayEdit(draft, consent)) {
            is BbsState.RelayEditRequest.Reserved -> {
                pendingRelayEdit = PendingRelayEdit(current, reserved.edit, elapsed())
                AndroidBbs.RelayEditResult.ACCEPTED
            }
            BbsState.RelayEditRequest.TooLarge -> AndroidBbs.RelayEditResult.TOO_LARGE
            BbsState.RelayEditRequest.InvalidText -> AndroidBbs.RelayEditResult.INVALID_TEXT
            BbsState.RelayEditRequest.InvalidPermission -> AndroidBbs.RelayEditResult.INVALID_PERMISSION
        }
    }

    fun editName(owner: BbsState?, name: String, welcome: String): AndroidBbs.NameEdit? = synchronized(relaySaves) {
        val current = owner ?: return@synchronized null
        AndroidBbs.NameEdit(current, name, welcome).also {
            nameEdit = AndroidBbs.NameEditView(it, AndroidBbs.NameEditWrite.PENDING)
        }
    }

    fun readyNameEdit(edit: AndroidBbs.NameEdit) = synchronized(relaySaves) {
        if (nameEdit?.edit === edit) edit.ready = true
    }

    fun nameEditForUi(currentOwner: BbsState?): AndroidBbs.NameEditView? = synchronized(relaySaves) {
        nameEdit?.takeIf { it.edit.owner === currentOwner }
    }

    fun noNameSaves(): Boolean = synchronized(relaySaves) {
        uncertainNameOwner == null &&
            nameEdit?.write !in setOf(AndroidBbs.NameEditWrite.PENDING, AndroidBbs.NameEditWrite.FAILED)
    }

    fun drainNameEdit(engine: BbsEngine?, state: BbsState): Boolean {
        val uncertain = uncertainNameOwner
        if (uncertain != null) {
            if (uncertain !== engine) {
                if (!uncertain.stopped) return false
            } else try {
                uncertain.inspect { _, _ -> Unit }
            } catch (_: IllegalStateException) {
                return false
            } catch (_: TimeoutException) {
                return false
            }
            uncertainNameOwner = null
        }
        val pending = synchronized(relaySaves) {
            nameEdit?.takeIf {
                it.edit.ready && it.write in setOf(AndroidBbs.NameEditWrite.PENDING, AndroidBbs.NameEditWrite.FAILED)
            }
        } ?: return true
        val edit = pending.edit
        if (edit.owner !== state) return false
        val result = try {
            val saved = if (engine != null) engine.rename(edit.name, edit.welcome)
            else state.rename(edit.name, edit.welcome).also { if (it) state.persist() }
            if (saved) AndroidBbs.NameEditWrite.SAVED else AndroidBbs.NameEditWrite.NOT_SAVED
        } catch (_: BbsEngine.ActionStillRunning) {
            uncertainNameOwner = engine
            return false
        } catch (_: BbsEngine.BbsOff) {
            AndroidBbs.NameEditWrite.FAILED
        } catch (_: TimeoutException) {
            AndroidBbs.NameEditWrite.FAILED
        } catch (_: IOException) {
            AndroidBbs.NameEditWrite.FAILED
        } catch (failed: ExecutionException) {
            if (failed.cause is IOException) AndroidBbs.NameEditWrite.FAILED else throw failed
        }
        synchronized(relaySaves) {
            if (nameEdit?.edit === edit) nameEdit = AndroidBbs.NameEditView(edit, result)
        }
        return true
    }

    fun noRelaySaves(): Boolean = synchronized(relaySaves) {
        pendingRelayEdit == null && submittedRelayEdit == null
    }

    fun relaySettingsWaiting(currentEngine: BbsEngine?): Boolean = synchronized(relaySaves) {
        submittedRelayEdit?.let {
            !it.receipt.isDone ||
                (currentEngine !== it.engine || !it.engine.isOn || it.engine.relaySettingsOwnerFinalized) &&
                !it.engine.relaySettingsOwnerEnded
        } == true
    }

    fun drainRelayEdit(engine: BbsEngine?, state: BbsState): RelayDrain {
        val submitted = synchronized(relaySaves) { submittedRelayEdit }
        if (submitted != null) {
            val ownerBusy = (engine !== submitted.engine || !submitted.engine.isOn ||
                submitted.engine.relaySettingsOwnerFinalized) && !submitted.engine.relaySettingsOwnerEnded
            if (!submitted.receipt.isDone || ownerBusy) return RelayDrain.UNKNOWN
            var retry = false
            try {
                submitted.receipt.result()
            } catch (failure: ExecutionException) {
                when (val cause = failure.cause) {
                    is IOException, is BbsEngine.RelaySaveRejected -> retry = true
                    is Error -> throw cause
                    is RuntimeException -> throw cause
                    else -> throw failure
                }
            }
            synchronized(relaySaves) {
                if (submittedRelayEdit === submitted) {
                    submittedRelayEdit = null
                    if (retry && pendingRelayEdit == null) {
                        pendingRelayEdit = PendingRelayEdit(submitted.pending.owner, submitted.pending.edit, elapsed())
                    }
                }
            }
        }
        val pending = synchronized(relaySaves) {
            val next = pendingRelayEdit ?: return@synchronized null
            if (elapsed() - next.at < RELAY_EDIT_PAUSE_MS) null else next
        } ?: return RelayDrain.IDLE
        if (pending.owner !== state) return RelayDrain.UNKNOWN
        if (engine != null) {
            synchronized(relaySaves) {
                if (pendingRelayEdit !== pending || submittedRelayEdit != null) return RelayDrain.IDLE
                val receipt = engine.saveRelayEdit(pending.edit)
                submittedRelayEdit = SubmittedRelayEdit(pending, engine, receipt)
                pendingRelayEdit = null
            }
        } else {
            try {
                if (state.applyRelayEdit(pending.edit)) state.persist()
                synchronized(relaySaves) { if (pendingRelayEdit === pending) pendingRelayEdit = null }
            } catch (_: IOException) {
                // The exact state revision keeps its error for foreground retry.
            }
        }
        return RelayDrain.ATTEMPTED
    }

    fun swapNameEdit(next: AndroidBbs.NameEditView?): AndroidBbs.NameEditView? = synchronized(relaySaves) {
        nameEdit.also { nameEdit = next }
    }

    fun clearForTesting() = synchronized(relaySaves) {
        pendingRelayEdit = null
        submittedRelayEdit = null
        nameEdit = null
        uncertainNameOwner = null
    }

    companion object {
        private const val RELAY_EDIT_PAUSE_MS = 600L
    }
}
