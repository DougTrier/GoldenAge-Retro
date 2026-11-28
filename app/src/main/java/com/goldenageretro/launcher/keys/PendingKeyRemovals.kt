/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.keys

import android.content.Context
import com.goldenageretro.launcher.storage.BoundedRead
import com.goldenageretro.launcher.storage.ListEdit
import com.goldenageretro.launcher.storage.StoredListFile
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.security.CredentialResult
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Keys that may be in the protected vault with no row to show them (Codex release re-audit 15, finding 15-02, and 16,
 * finding 16-01): a stream key or a new network share's sign-in. Each is recorded here before the vault is asked to
 * keep it ([remember]), and the record is taken away ([clear]) only once its row is kept or its key is gone again, so a
 * process stopped at any step leaves a record. Before the next change of its kind, [retry] stops recording an entry a
 * row now names (that row's key) and forgets every other one. Only the key's vault address is recorded, never the key.
 */
internal class PendingKeyRemovals(context: Context) {
    private val app = context.applicationContext

    /** One vault entry, by the provider ID, name and origin its [UserKeyLogin] is reached by. */
    data class Entry(val provider: UUID, val name: String, val origin: String, val privateLan: Boolean)

    private val file by lazy { KeptAtomicFile(File(app.filesDir, "pending-key-removals.json")) }
    private val list by lazy {
        StoredListFile(LOCK, { BoundedRead.atomic(file, MAX_BYTES) },
            { BoundedRead.replaceChecked(file, it, MAX_BYTES) }, ::decode, ::encode)
    }

    /** Records [entry] before its key is kept; whether it is recorded. Nothing is kept for an entry not recorded. */
    fun remember(entry: Entry): Boolean =
        list.edit { rows ->
            if (entry in rows) rows else if (rows.size >= MAX) null else rows + entry
        } == ListEdit.SAVED

    /**
     * Stops recording [entry]: its row is kept, or its key is gone. A record that cannot be taken away is harmless; the
     * next [retry] finds the row, or no key, and takes it away then.
     */
    fun clear(entry: Entry) {
        list.edit { rows -> if (entry in rows) rows - entry else null }
    }

    /** The entries still waiting to be forgotten. */
    fun waiting(): List<Entry> = list.read().rows

    /**
     * Forgets each recorded entry of one kind (network share sign-ins when [privateLan], else stream keys) that can be
     * forgotten now, and stops recording it once it is gone. Another kind's entries are left for that kind's own
     * retry, which alone knows its rows. An entry whose provider a row now names ([current]: a row a failed save did
     * publish after all) is that row's key: it is only stopped being recorded, never forgotten.
     */
    suspend fun retry(current: Set<UUID>, privateLan: Boolean) {
        for (entry in waiting().filter { it.privateLan == privateLan }) {
            if (entry.provider in current || forgotten(entry)) list.edit { rows -> rows - entry }
        }
    }

    private suspend fun forgotten(entry: Entry): Boolean {
        val login = UserKeyLogin(app, entry.provider, entry.name, entry.origin, entry.privateLan)
        val observed = (login.observe() as? CredentialResult.Success)?.value ?: return false
        if (!observed.snapshot.hasCredential && !observed.snapshot.pending) return true
        return login.forget(observed) is CredentialResult.Success
    }

    private companion object {
        val LOCK = Any()
        const val MAX = 64
        const val MAX_BYTES = 64 * 1024

        fun decode(bytes: ByteArray): List<Entry> = try {
            val array = WholeJson.array(String(bytes, Charsets.UTF_8))
            if (array.length() > MAX) throw IOException("More than $MAX pending keys")
            (0 until array.length()).map { i ->
                val o = array.opt(i) as? JSONObject ?: throw IOException("not a pending key")
                Entry(UUID.fromString(o.opt("provider") as? String ?: throw IOException("not a pending key")),
                    o.opt("name") as? String ?: throw IOException("not a pending key"),
                    o.opt("origin") as? String ?: throw IOException("not a pending key"),
                    o.opt("privateLan") as? Boolean ?: throw IOException("not a pending key"))
            }
        } catch (error: JSONException) {
            throw IOException("Unreadable pending keys", error)
        } catch (error: IllegalArgumentException) {
            throw IOException("Unreadable pending keys", error)
        }

        fun encode(rows: List<Entry>): ByteArray = JSONArray(rows.map {
            JSONObject().put("provider", it.provider.toString()).put("name", it.name).put("origin", it.origin)
                .put("privateLan", it.privateLan)
        }).toString().toByteArray(Charsets.UTF_8)
    }
}
