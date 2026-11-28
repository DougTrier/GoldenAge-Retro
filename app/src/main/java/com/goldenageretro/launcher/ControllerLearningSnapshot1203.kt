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
import android.os.BadParcelableException
import android.view.KeyEvent

/** Unresolved presentation only; neither this state nor its transport grants input or write authority. */
internal enum class ControllerWrite1203(val wire: Int) { Pending(1), Failed(2), Unknown(3) }

/** Identity belongs to this owner instance; restored drafts get fresh identities and are never replayed. */
internal class ControllerAttempt1203(val digest: String, val key: Int, val state: ControllerWrite1203)

internal data class ControllerRestored1203(val attempts: List<ControllerAttempt1203>, val unavailable: Boolean)

/** Bounded Android saved state for supported recreation, not an acknowledged durable controller layout. */
internal object ControllerLearningSnapshot1203 {
    const val KEY = "controller-learning1203"
    private const val VERSION = 1
    private const val MAX_DRAFTS = 64

    // Validate the outer saved-state type instead of letting a typed getter turn a wrong type into absent state.
    @Suppress("DEPRECATION")
    fun fromActivity(saved: Bundle?): Bundle? = try {
        if (saved == null || !saved.containsKey(KEY)) null
        else (saved.get(KEY) as? Bundle) ?: encode(emptyList(), true)
    } catch (_: BadParcelableException) { encode(emptyList(), true) }

    fun encode(attempts: Collection<ControllerAttempt1203>, unavailable: Boolean): Bundle = Bundle().apply {
        putInt("version", VERSION)
        val refused = unavailable || attempts.size > MAX_DRAFTS
        putBoolean("unavailable", refused)
        if (!refused) {
            putStringArrayList("digests", ArrayList(attempts.map { it.digest }))
            putIntArray("keys", attempts.map { it.key }.toIntArray())
            putIntArray("states", attempts.map { it.state.wire }.toIntArray())
        }
    }

    fun decode(bundle: Bundle?): ControllerRestored1203 = try {
        decodeValues(bundle)
    } catch (_: BadParcelableException) { ControllerRestored1203(emptyList(), true) }

    // Raw values are checked below rather than accepting Bundle's typed-getter defaults for malformed data.
    @Suppress("DEPRECATION")
    private fun decodeValues(bundle: Bundle?): ControllerRestored1203 {
        if (bundle == null) return ControllerRestored1203(emptyList(), false)
        val invalid = ControllerRestored1203(emptyList(), true)
        if (bundle.get("version") != VERSION) return invalid
        val unavailable = bundle.get("unavailable") as? Boolean ?: return invalid
        if (unavailable) return invalid
        val digests = bundle.get("digests") as? ArrayList<*> ?: return invalid
        val keys = bundle.get("keys") as? IntArray ?: return invalid
        val states = bundle.get("states") as? IntArray ?: return invalid
        if (digests.size > MAX_DRAFTS || keys.size != digests.size || states.size != digests.size) return invalid
        val result = ArrayList<ControllerAttempt1203>()
        val seen = HashSet<String>()
        for (index in digests.indices) {
            val digest = digests[index] as? String ?: return invalid
            if (!validDigest(digest) || !seen.add(digest) || !validKey(keys[index])) return invalid
            val state = when (states[index]) {
                ControllerWrite1203.Failed.wire -> ControllerWrite1203.Failed
                ControllerWrite1203.Pending.wire, ControllerWrite1203.Unknown.wire -> ControllerWrite1203.Unknown
                else -> return invalid
            }
            result.add(ControllerAttempt1203(digest, keys[index], state))
        }
        return ControllerRestored1203(result, false)
    }

    fun validDigest(digest: String): Boolean = digest.length == 64 && digest.all { it in '0'..'9' || it in 'a'..'f' }

    fun validKey(key: Int): Boolean = key == KeyEvent.KEYCODE_BUTTON_X || key == KeyEvent.KEYCODE_BUTTON_Y
}
