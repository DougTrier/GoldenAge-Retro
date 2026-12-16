/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.Context
import android.net.ConnectivityManager
import com.goldenageretro.launcher.keys.PendingKeyRemovals
import com.goldenageretro.launcher.keys.UserKeyLogin
import com.goldenageretro.launcher.storage.BoundedRead
import com.goldenageretro.launcher.storage.ListEdit
import com.goldenageretro.launcher.storage.StoredList
import com.goldenageretro.launcher.storage.StoredListFile
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.security.CredentialResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** The services with guided setup (Doug, October 9: stream keys only, no in-app sign-in), and Custom. */
internal enum class StreamService(val label: String, val server: String?) {
    YouTube("YouTube", "rtmps://a.rtmps.youtube.com/live2"),
    Twitch("Twitch", "rtmps://live.twitch.tv/app"),
    Facebook("Facebook", "rtmps://live-api-s.facebook.com:443/rtmp"),
    // Kick shows each streamer's own server URL in its creator dashboard.
    Kick("Kick", null),
    Custom("Custom", null),
}

/** How an add, remove or choice of a stream destination ended (INV-854, INV-855). */
internal enum class StreamEdit {
    SAVED, FULL, UNREADABLE, KEY_NOT_SAVED, KEY_NOT_FORGOTTEN, NOT_SAVED, KEY_LEFT,

    /** The list was written but could not be read back: the destination may or may not be kept (16-05). */
    UNCONFIRMED,

    /** The list of keys waiting to be removed could not be read or is full, so nothing was kept (16-01). */
    PENDING_UNREADABLE,

    /** More than one saved destination matches the requested service and server without an explicit ID (INV-EX-02). */
    AMBIGUOUS,
}

internal data class StreamKeyUpdate(val result: StreamEdit, val replaced: Boolean = false)

/** Resolution of a computer-sent stream key against existing destinations (INV-EX-02). */
internal sealed interface ComputerDestinationMatch {
    data object None : ComputerDestinationMatch
    data class Unique(val destination: StreamDestination) : ComputerDestinationMatch
    data object Ambiguous : ComputerDestinationMatch
}

/**
 * Resolves which destination a computer-sent key may update (INV-EX-02): replaces automatically only when exactly
 * one saved destination matches `(service, server)` (or matches an explicit [targetId]); multiple matches without an
 * explicit ID are refused as [ComputerDestinationMatch.Ambiguous] so the wrong destination is never overwritten.
 */
internal fun matchComputerDestination(
    rows: List<StreamDestination>,
    service: StreamService,
    server: String,
    targetId: UUID? = null,
): ComputerDestinationMatch {
    if (targetId != null) {
        val exact = rows.firstOrNull { it.id == targetId && it.service == service && it.server == server }
        return if (exact != null) ComputerDestinationMatch.Unique(exact) else ComputerDestinationMatch.Ambiguous
    }
    val matches = rows.filter { it.service == service && it.server == server }
    return when (matches.size) {
        0 -> ComputerDestinationMatch.None
        1 -> ComputerDestinationMatch.Unique(matches.single())
        else -> ComputerDestinationMatch.Ambiguous
    }
}

/**
 * Adding a destination with its key (INV-855), apart from Android: nothing is written to an unreadable or full list.
 * The key's vault address is recorded first ([record]; Codex release re-audit 16, finding 16-01), then the key kept,
 * then the list, so a process stopped at any step leaves a record the next change finds. A list that does not take the
 * destination has its key forgotten again, so no key is left in the vault without a destination to show it, and the
 * record taken away ([clear]); a key that cannot be forgotten then is said and stays recorded, to be forgotten before
 * the next change ([StreamEdit.KEY_LEFT]; 14-02, 15-02). A list write that reported failure may still be on storage
 * (only its read-back failed): the list as it reads now ([present]) decides, and while it cannot be read the key and
 * its record both stay, [StreamEdit.UNCONFIRMED], never a key forgotten under a destination that is kept (16-05).
 */
internal suspend fun addKeyed(stored: StoredList<*>, max: Int, saveKey: suspend () -> Boolean, edit: () -> ListEdit,
    forget: suspend () -> Boolean, record: () -> Boolean, clear: () -> Unit, present: () -> Boolean?): StreamEdit {
    if (stored is StoredList.Unreadable) return StreamEdit.UNREADABLE
    if (stored.rows.size >= max) return StreamEdit.FULL
    // Nothing is kept for a key that could not be recorded first.
    if (!record()) return StreamEdit.PENDING_UNREADABLE
    // A save the vault refused may still have left a pending change under this key: it is taken back too (15-02).
    if (!saveKey()) return if (forget()) StreamEdit.KEY_NOT_SAVED.also { clear() } else StreamEdit.KEY_LEFT
    val result = edit()
    val published = when (result) {
        ListEdit.SAVED -> true
        // Written, and the list could not then be read: asked once more.
        ListEdit.UNCONFIRMED -> present()
        // Declined, unreadable, or read back without it: not kept.
        ListEdit.REFUSED, ListEdit.UNREADABLE, ListEdit.NOT_SAVED -> false
    }
    if (published == true) return StreamEdit.SAVED.also { clear() }
    if (published == null) return StreamEdit.UNCONFIRMED
    if (!forget()) return StreamEdit.KEY_LEFT
    clear()
    return when (result) {
        ListEdit.REFUSED -> StreamEdit.FULL
        ListEdit.UNREADABLE -> StreamEdit.UNREADABLE
        ListEdit.SAVED, ListEdit.NOT_SAVED, ListEdit.UNCONFIRMED -> StreamEdit.NOT_SAVED
    }
}

/**
 * Removing a destination (INV-855), apart from Android: the key first, then the entry. A key that cannot be forgotten
 * keeps its destination, so no key is hidden; an entry that cannot then be removed stays, shown without a key, and
 * Remove again finishes it. An unreadable list is not touched. A removal written but not read back is said as such,
 * never as not done (Codex release re-audit 17, finding 17-07).
 */
internal suspend fun removeKeyed(stored: StoredList<*>, forget: suspend () -> Boolean,
    edit: () -> ListEdit): StreamEdit {
    if (stored is StoredList.Unreadable) return StreamEdit.UNREADABLE
    if (!forget()) return StreamEdit.KEY_NOT_FORGOTTEN
    return when (edit()) {
        ListEdit.SAVED -> StreamEdit.SAVED
        ListEdit.UNREADABLE -> StreamEdit.UNREADABLE
        ListEdit.UNCONFIRMED -> StreamEdit.UNCONFIRMED
        ListEdit.REFUSED, ListEdit.NOT_SAVED -> StreamEdit.NOT_SAVED
    }
}

/** One destination: its service, server address and whether it is chosen for the next stream. */
internal data class StreamDestination(val id: UUID, val service: StreamService, val server: String, val selected: Boolean) {
    val url: RtmpUrl? get() = RtmpUrl.parse(server)
    /** Usable: a valid rtmps:// address (CAP-13). */
    val usable: Boolean get() = url != null
}

/**
 * Stream destinations (IMP-24.02, IMP-24.06): the addresses and choices in one file replaced whole, the keys only in the
 * protected vault (INV-113), each key scoped to its own destination. One stream can go to several chosen destinations
 * from one encode; one failing never stops the others or a recording (CAP-10).
 */
internal class StreamDestinations(context: Context) {
    private val app = context.applicationContext
    // Found lazily: Android's filesDir touches storage on first use, and a screen may make this store on the main
    // thread (INV-856; StreamingMainThreadTest caught it on the emulator).
    private val file by lazy { KeptAtomicFile(File(app.filesDir, "stream-destinations.json")) }

    /** The destinations' file: missing, read, or unreadable, and never written over while unreadable (INV-854). */
    private val list = StoredListFile(LIST_LOCK, { BoundedRead.atomic(file, MAX_BYTES) },
        { BoundedRead.replaceChecked(file, it, MAX_BYTES) }, ::decode, ::encode)

    /** What the destinations' file holds. */
    fun stored(): StoredList<StreamDestination> = list.read()

    /** The destinations to show; none when the file is missing or cannot be read. */
    fun read(): List<StreamDestination> = stored().rows

    /**
     * Adds [destination] with its [secret] key (INV-855): its record, then the key, then the list ([addKeyed]). When
     * the list cannot take it, the key is forgotten again, so no key is left in the vault without a destination to show
     * it.
     */
    suspend fun add(destination: StreamDestination, secret: String): StreamEdit = COMMANDS.withLock {
        retryPending()
        addLocked(stored(), destination, secret)
    }

    // Keys an earlier failed add could not take back out, forgotten before each change (15-02).
    private val pending by lazy { PendingKeyRemovals(app) }

    private fun pendingEntry(destination: StreamDestination) = PendingKeyRemovals.Entry(destination.id,
        destination.service.label, destination.url?.host?.let { host -> "https://$host" } ?: UNREADABLE_ORIGIN, false)

    /** Tries the recorded keys again, never one a destination kept now names; not while the list cannot be read. */
    private suspend fun retryPending() {
        val now = when (val read = stored()) {
            is StoredList.Read -> read.rows
            StoredList.Missing -> emptyList()
            is StoredList.Unreadable -> return
        }
        pending.retry(now.map { it.id }.toSet(), privateLan = false)
    }

    /** Decide and keep the key while concurrent adds and removes are excluded (INV-768, INV-855, INV-EX-02). */
    suspend fun saveFromComputer(service: StreamService, server: String, secret: String): StreamKeyUpdate =
        COMMANDS.withLock {
            retryPending()
            val current = stored()
            if (current is StoredList.Unreadable) return@withLock StreamKeyUpdate(StreamEdit.UNREADABLE)
            when (val match = matchComputerDestination(current.rows, service, server)) {
                ComputerDestinationMatch.None -> {
                    val destination = StreamDestination(UUID.randomUUID(), service, server, selected = false)
                    StreamKeyUpdate(addLocked(current, destination, secret))
                }
                is ComputerDestinationMatch.Unique -> {
                    val existing = match.destination
                    if (saveKey(existing, secret)) StreamKeyUpdate(StreamEdit.SAVED, replaced = true)
                    else StreamKeyUpdate(StreamEdit.KEY_NOT_SAVED)
                }
                ComputerDestinationMatch.Ambiguous -> StreamKeyUpdate(StreamEdit.AMBIGUOUS)
            }
        }

    private suspend fun addLocked(current: StoredList<StreamDestination>, destination: StreamDestination,
        secret: String): StreamEdit {
        // Whether the vault was asked to keep the key at all: a vault that could not even be opened kept nothing, so
        // there is nothing to take back and "the key could not be kept" holds (15-02).
        var asked = false
        val entry = pendingEntry(destination)
        return addKeyed(current, MAX, { saveKey(destination, secret) { asked = true } },
            { list.edit { rows -> if (rows.size >= MAX) null else rows + destination } },
            { !asked || forget(destination) }, { pending.remember(entry) }, { pending.clear(entry) },
            {
                when (val now = stored()) {
                    is StoredList.Read -> now.rows.any { it.id == destination.id }
                    StoredList.Missing -> false
                    is StoredList.Unreadable -> null
                }
            })
    }

    /**
     * Removes [destination] (INV-855): its key first, then the list entry. A key that cannot be forgotten keeps the
     * destination, so no key is hidden; a list that cannot then be saved shows the destination with no key, and
     * Remove again finishes it.
     */
    suspend fun remove(destination: StreamDestination): StreamEdit = COMMANDS.withLock {
        retryPending()
        removeKeyed(stored(), { forget(destination) },
            { list.edit { current -> current.filterNot { it.id == destination.id } } })
    }

    /** Sets whether [id] is chosen for the next stream, on the list as it is on storage now. */
    fun choose(id: UUID, selected: Boolean): StreamEdit =
        when (list.edit { current -> current.map { if (it.id == id) it.copy(selected = selected) else it } }) {
            ListEdit.SAVED -> StreamEdit.SAVED
            ListEdit.UNREADABLE -> StreamEdit.UNREADABLE
            ListEdit.UNCONFIRMED -> StreamEdit.UNCONFIRMED
            ListEdit.REFUSED, ListEdit.NOT_SAVED -> StreamEdit.NOT_SAVED
        }

    /**
     * The vault entry for [destination]'s key. The entry is the destination's own, found by its ID; an address that no
     * longer reads still reaches it, by an origin nothing is ever sent to, so Remove never leaves its key behind.
     */
    fun key(destination: StreamDestination): UserKeyLogin {
        val origin = destination.url?.host?.let { "https://$it" } ?: UNREADABLE_ORIGIN
        return UserKeyLogin(app, destination.id, destination.service.label, origin)
    }

    /** Keeps [secret] as [destination]'s key; true once it is in the vault. */
    suspend fun saveKey(destination: StreamDestination, secret: String, asking: () -> Unit = {}): Boolean {
        // A key is kept only for a usable address; the entry an unusable one reaches is only for forgetting.
        if (!destination.usable) return false
        val login = key(destination)
        val observed = (login.observe() as? CredentialResult.Success)?.value ?: return false
        asking()
        return login.save(observed, destination.service.label, secret) is CredentialResult.Success
    }

    suspend fun hasKey(destination: StreamDestination): Boolean {
        val login = key(destination)
        return (login.observe() as? CredentialResult.Success)?.value?.signedIn == true
    }

    /** Runs [action] with [destination]'s key; null when none is kept. */
    suspend fun <T> withKey(destination: StreamDestination, action: suspend (String) -> T): T? {
        if (!destination.usable) return null
        val login = key(destination)
        val observed = (login.observe() as? CredentialResult.Success)?.value ?: return null
        if (!observed.signedIn) return null
        return (login.use(observed) { action(it.key) } as? CredentialResult.Success)?.value
    }

    /**
     * Forgets [destination]'s key; true once no key is kept for it (forgotten now, or none was there), false when the
     * vault could not be read or did not forget it.
     */
    suspend fun forget(destination: StreamDestination): Boolean {
        val login = key(destination)
        val observed = (login.observe() as? CredentialResult.Success)?.value ?: return false
        if (!observed.snapshot.hasCredential && !observed.snapshot.pending) return true
        return login.forget(observed) is CredentialResult.Success
    }

    companion object {
        const val MAX = 8
        // The origin a key is reached by when its destination's address no longer reads; nothing is sent to it.
        private const val UNREADABLE_ORIGIN = "https://stream-destination.invalid"

        /** Eight destinations at their longest addresses fit well inside this; a larger file is unreadable. */
        private const val MAX_BYTES = 64 * 1024

        /** Every editor of the destinations' file in this process shares one lock (INV-854). */
        private val LIST_LOCK = Any()

        /** One add, remove or computer key update at a time, key and list together (INV-855). */
        private val COMMANDS = Mutex()

        /** Every row decoded, or [IOException]: a dropped row would be lost on the next save (INV-854). */
        internal fun decode(bytes: ByteArray): List<StreamDestination> = try {
            val array = WholeJson.array(String(bytes, Charsets.UTF_8))
            if (array.length() > MAX) throw IOException("More than $MAX stream destinations")
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                val service = StreamService.entries.firstOrNull { it.name == o.getString("service") }
                    ?: throw IOException("Unknown stream service")
                // An address or choice that was never written reads as empty or not chosen, as it always has: writing
                // it back loses nothing. The ID and service are required; without them the row cannot be kept.
                // Present, each is read only as its own kind, never a number or null read as text (15-05's rule).
                val server = if (o.has("server")) o.opt("server") as? String ?: throw IOException("Bad server") else ""
                val selected = if (o.has("selected")) o.opt("selected") as? Boolean ?: throw IOException("Bad choice")
                    else false
                StreamDestination(UUID.fromString(o.getString("id")), service, server, selected)
            }
        } catch (error: JSONException) {
            throw IOException("Unreadable stream destinations", error)
        } catch (error: IllegalArgumentException) {
            throw IOException("Unreadable stream destination ID", error)
        }

        private fun encode(list: List<StreamDestination>): ByteArray = JSONArray().apply {
            list.forEach { d ->
                put(JSONObject().put("id", d.id.toString()).put("service", d.service.name).put("server", d.server)
                    .put("selected", d.selected))
            }
        }.toString().toByteArray(Charsets.UTF_8)

        /**
         * The upload needed for [count] destinations at [bitsPerSecond] each, against Android's estimate of this network's
         * upload; true when the estimate is known and too small (IMP-24.06: warn before going live).
         */
        fun tooSlow(context: Context, bitsPerSecond: Long, count: Int): Boolean {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
            val upKbps = capabilities.linkUpstreamBandwidthKbps
            if (upKbps <= 0) return false
            return bitsPerSecond / 1000 * count > upKbps * 8 / 10
        }
    }
}
