/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import android.content.Context
import com.goldenageretro.launcher.storage.BoundedRead
import com.goldenageretro.launcher.apps.AndroidGameList
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.persistence.ListedGameEntry
import com.goldenageretro.persistence.ListedGameSource
import com.goldenageretro.persistence.ListedGameSync
import com.goldenageretro.persistence.ListedGameSyncResult
import com.goldenageretro.persistence.providers.MoonlightAppListParser
import com.goldenageretro.persistence.providers.MoonlightAppListResult
import com.goldenageretro.persistence.providers.MoonlightApplication
import com.goldenageretro.persistence.providers.MoonlightGameLocator
import com.goldenageretro.persistence.providers.MoonlightHostFence
import com.goldenageretro.security.gamestream.GameStreamHostClient
import com.goldenageretro.security.gamestream.GameStreamPairing
import com.goldenageretro.security.gamestream.GameStreamPairingResult
import com.goldenageretro.security.http.AddressKind
import com.goldenageretro.security.http.ProviderDestination
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.Base64
import java.util.UUID
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * A Sunshine host paired with this device: its address, the name it gave, and the certificate pinned at pairing; with
 * the host's own unique ID and its titles' names once Find games has read them (baseline 1147), which Moonlight is
 * given to start a title.
 */
internal class GameStreamHost(val id: UUID, val address: String, val name: String, val certificate: ByteArray,
    val uniqueId: String? = null, val apps: Map<Int, String> = emptyMap(), val libraryId: UUID = id) {
    fun with(uniqueId: String?, apps: Map<Int, String>) =
        GameStreamHost(id, address, name, certificate, uniqueId, apps, libraryId)
    override fun toString(): String = "GameStreamHost"
}

/** What checking an address before pairing found. */
internal sealed interface GameStreamCheck {
    data class Ready(val address: InetAddress, val name: String?, val uniqueId: String? = null) : GameStreamCheck
    data object NotAnAddress : GameStreamCheck
    data object NotPrivate : GameStreamCheck
    data object NoHost : GameStreamCheck
    data object TooOld : GameStreamCheck
}

/** What one games refresh did; counts are of listed titles, never of playable ones. */
internal sealed interface GameStreamGames {
    data class Read(val titles: Int, val added: Int) : GameStreamGames
    data object NotKept : GameStreamGames
    data object Unreachable : GameStreamGames
    data object Refused : GameStreamGames
}

/**
 * Sunshine hosts paired with this device (IMP-30.04, baseline 646; docs/plans/SUNSHINE-PAIRING-DESIGN.md). Only an
 * address the person typed, and only a private one, is ever contacted (INV-549). A host is kept only after pairing
 * verifies (INV-550); the file holds its address, name and public certificate, never a PIN or key. Its games go into the
 * provider store as Moonlight titles by their numeric GameStream IDs; a title missing from a later list keeps its game
 * (INV-553). Nothing on the host is changed but this device's pairing. Blocking; call off the main thread.
 */
internal object GameStreamHosts {
    private const val MAX = 16

    private fun file(context: Context) =
        KeptAtomicFile(File(context.applicationContext.filesDir, "gamestream-hosts.json"))

    /** What the hosts file holds: none yet, its hosts, or something that cannot all be read. */
    private sealed interface Hosts {
        data object Missing : Hosts
        class Ready(val hosts: List<GameStreamHost>) : Hosts
        data object Unreadable : Hosts
    }

    /**
     * The hosts file, strictly (the pre-audit sweep before Codex's fourteenth re-audit): more hosts than are kept, or
     * one that cannot be read, makes the whole file unreadable rather than shorter, and a file Android reports "not
     * found" for while something stands at its name is unreadable, not missing. An unreadable file is shown as no hosts
     * and never written over, so no paired host is forgotten by a later pairing, Forget or Find games.
     */
    private fun read(context: Context): Hosts {
        val target = file(context)
        val bytes = try { target.readFully() } catch (_: java.io.FileNotFoundException) {
            val absent = try {
                listOf(target.baseFile, File(target.baseFile.path + ".bak"))
                    .all { java.nio.file.Files.notExists(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) }
            } catch (_: SecurityException) { false }
            return if (absent) Hosts.Missing else Hosts.Unreadable
        } catch (_: IOException) { return Hosts.Unreadable }
        return try {
            val list = WholeJson.array(String(bytes, Charsets.UTF_8))
            if (list.length() > MAX) return Hosts.Unreadable
            val hosts = (0 until list.length()).map { i ->
                val o = list.opt(i) as? JSONObject ?: return Hosts.Unreadable
                // Each field that names the host is text as written, never a number or null read as text.
                val id = o.opt("id") as? String ?: return Hosts.Unreadable
                val address = o.opt("address") as? String ?: return Hosts.Unreadable
                val name = o.opt("name") as? String ?: return Hosts.Unreadable
                val certificate = o.opt("certificate") as? String ?: return Hosts.Unreadable
                // A host's titles are names it gave, kept for Moonlight: one that cannot be read is left out.
                val apps = o.optJSONObject("apps")?.let { a ->
                    a.keys().asSequence().take(MAX_APPS).mapNotNull { k ->
                        k.toIntOrNull()?.takeIf { it > 0 }?.let { id ->
                            a.optString(k).take(MAX_NAME).takeIf { it.isNotBlank() }?.let { id to it }
                        }
                    }.toMap()
                }.orEmpty()
                val libraryId = if (o.has("libraryId")) o.opt("libraryId") as? String ?: return Hosts.Unreadable else id
                GameStreamHost(UUID.fromString(id), address, name, Base64.getDecoder().decode(certificate),
                    o.optString("uniqueid").takeIf(::validUniqueId), apps, UUID.fromString(libraryId))
            }
            // Two rows with one ID or one address cannot say which is meant: unreadable, so Forget never removes
            // both or asks the wrong pairing to forget this device (Codex release re-audit 14, finding 14-03).
            val ambiguous =
                hosts.distinctBy { it.id }.size != hosts.size || hosts.distinctBy { it.address }.size != hosts.size
            if (ambiguous) Hosts.Unreadable else Hosts.Ready(hosts)
        } catch (_: JSONException) { Hosts.Unreadable } catch (_: IllegalArgumentException) { Hosts.Unreadable }
    }

    /** The paired hosts that can be read, for showing; none when the file cannot be read. */
    fun all(context: Context): List<GameStreamHost> = (read(context) as? Hosts.Ready)?.hosts.orEmpty()

    /** Whether another host can be kept, asked before pairing so no host trusts a pairing never kept here. */
    enum class Room { OPEN, FULL, UNREADABLE }

    /** Whether a host at [address] can be kept: one already paired there is replaced, so it always can. */
    fun room(context: Context, address: String): Room = when (val now = read(context)) {
        Hosts.Missing -> Room.OPEN
        Hosts.Unreadable -> Room.UNREADABLE
        is Hosts.Ready ->
            if (now.hosts.size >= MAX && now.hosts.none { it.address == address }) Room.FULL else Room.OPEN
    }

    // Every change reads the file and writes it whole: one at a time, so a Find games never writes back a host a
    // Forget just removed.
    private val changes = Any()

    /** The hosts to change: null when the file cannot be read, which is never written over. */
    private fun changeable(context: Context): List<GameStreamHost>? = when (val now = read(context)) {
        Hosts.Missing -> emptyList()
        is Hosts.Ready -> now.hosts
        Hosts.Unreadable -> null
    }

    private fun json(host: GameStreamHost): JSONObject {
        val entry = JSONObject().put("id", host.id.toString()).put("address", host.address).put("name", host.name)
            .put("certificate", Base64.getEncoder().encodeToString(host.certificate))
        host.uniqueId?.let { u -> entry.put("uniqueid", u) }
        entry.put("libraryId", host.libraryId.toString())
        if (host.apps.isNotEmpty()) {
            entry.put("apps", JSONObject().apply { host.apps.forEach { (k, v) -> put(k.toString(), v) } })
        }
        return entry
    }

    /**
     * Writes [hosts] whole, then reads them back: Android's AtomicFile only logs a rename that failed. More than [MAX]
     * is refused, never cut short. Whether they were kept.
     */
    private fun save(context: Context, hosts: List<GameStreamHost>): Boolean = saveChecked(context, hosts) == Kept.SAVED

    /** How a [saveChecked] ended. */
    private enum class Kept {
        SAVED, NOT_SAVED,

        /** Written, but the file could not then be read back: it may or may not hold them (16-05). */
        UNCONFIRMED,
    }

    /** [save], telling a write not kept from one whose read-back failed. */
    private fun saveChecked(context: Context, hosts: List<GameStreamHost>): Kept {
        if (hosts.size > MAX) return Kept.NOT_SAVED
        val target = file(context)
        val stream = try { target.startWrite() } catch (_: IOException) { return Kept.NOT_SAVED }
        try {
            stream.write(JSONArray(hosts.map(::json)).toString().toByteArray(Charsets.UTF_8))
            target.finishWrite(stream)
        } catch (_: IOException) { target.failWrite(stream); return Kept.NOT_SAVED }
        return when (val now = read(context)) {
            is Hosts.Ready -> if (now.hosts.size == hosts.size && now.hosts.zip(hosts).all { (read, written) ->
                identity(read) == identity(written) && read.uniqueId == written.uniqueId && read.apps == written.apps
            }) Kept.SAVED else Kept.NOT_SAVED
            Hosts.Missing -> Kept.NOT_SAVED
            Hosts.Unreadable -> Kept.UNCONFIRMED
        }
    }

    /** What makes a host the one paired: its ID, address, name and pinned certificate. */
    private fun identity(host: GameStreamHost): List<String> =
        listOf(host.id.toString(), host.libraryId.toString(), host.address, host.name,
            Base64.getEncoder().encodeToString(host.certificate))

    /**
     * Library games follow a verified PC across pairings. The row ID still identifies one pairing for Forget and
     * running-session actions. The binding includes the pinned certificate and the server UUID when supplied.
     * An address or display name alone never identifies a library. Only older random binding IDs need a local
     * mapping after Forget. It holds an opaque fingerprint and an ID, never the PC address or trust material.
     */
    private fun fingerprint(certificate: ByteArray, uniqueId: String?): UUID {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        digest.update(uniqueId.orEmpty().lowercase(java.util.Locale.ROOT).toByteArray(Charsets.US_ASCII))
        digest.update(0.toByte())
        val hash = java.nio.ByteBuffer.wrap(digest.digest(certificate))
        return UUID(hash.long, hash.long)
    }

    private fun bindingFile(context: Context, key: UUID) =
        KeptAtomicFile(File(context.applicationContext.filesDir, "gamestream-library-$key.id"))

    private fun binding(context: Context, key: UUID): UUID {
        val bytes = BoundedRead.atomic(bindingFile(context, key), 36) ?: return key
        val value = String(bytes, Charsets.US_ASCII)
        if (!validUniqueId(value)) throw IOException("Unreadable PC library identity")
        return UUID.fromString(value)
    }

    /** Preserve a legacy game's original identity before its only verified host row is replaced or removed. */
    private fun rememberBinding(context: Context, key: UUID, libraryId: UUID): Boolean =
        key == libraryId || BoundedRead.replaceChecked(bindingFile(context, key),
            libraryId.toString().toByteArray(Charsets.US_ASCII), 36)

    /**
     * [typed] as an address to contact: an IPv4 or IPv6 literal only, so no name is looked up, and only in a private
     * network (RFC 1918 or unique-local). Then the host's public `serverinfo` must answer as GameStream version 7 or later.
     */
    fun check(typed: String): GameStreamCheck {
        val text = typed.trim()
        val literal = IPV4.matches(text) || (':' in text && text.length <= 45 && IPV6_CHARS.matches(text))
        if (!literal) return GameStreamCheck.NotAnAddress
        val address = try { InetAddress.getByName(text) } catch (_: IOException) { return GameStreamCheck.NotAnAddress }
        if (ProviderDestination.classify(address.address) !in setOf(AddressKind.Private, AddressKind.UniqueLocal)) {
            return GameStreamCheck.NotPrivate
        }
        val info = GameStreamHostClient(address, null).serverInfo() ?: return GameStreamCheck.NoHost
        if (info.majorVersion < 7) return GameStreamCheck.TooOld
        return GameStreamCheck.Ready(address, info.hostName?.trim()?.take(80)?.takeIf { it.isNotEmpty() },
            info.uniqueId?.takeIf(::validUniqueId))
    }

    /**
     * Pairs with [pin], which the person types on the host; the host is kept only when every step verified. Whether a
     * host is already kept at this address is read before anything is sent, and for one that is (or a list that cannot
     * be read, which may hold one) nothing in this attempt ever sends unpair: not the protocol on its own failures,
     * not a pairing that is then not kept here, so the earlier pairing it keeps, on the same device certificate, is
     * never asked away (Codex release re-audit 15, finding 15-03, and 16, finding 16-02). A newly paired host not kept
     * here is asked to forget this device, so "nothing was kept" holds for both; one whose list was written but could
     * not be read back is never asked, and that is said ([GameStreamPairingResult.Unconfirmed], 16-05).
     */
    fun pair(context: Context, ready: GameStreamCheck.Ready, pin: String): GameStreamPairingResult =
        synchronized(remote(ready.address.hostAddress.orEmpty())) {
        val address = ready.address.hostAddress.orEmpty()
        // Read under this address's lock, which every pairing and Forget here holds, so it holds for the whole attempt.
        val earlier = synchronized(changes) { changeable(context)?.any { it.address == address } ?: true }
        val identity = GameStreamIdentity.obtain() ?: return@synchronized GameStreamPairingResult.Failed(0)
        val result = GameStreamPairing().pair(GameStreamHostClient(ready.address, identity.keyManagers), identity, pin,
            unpairOnFailure = !earlier)
        if (result !is GameStreamPairingResult.Paired) return@synchronized result
        // Kept with the ID the PC gave when checked, which Moonlight is given to start a title (INV-836); Find games
        // reads it again.
        var unreadable = false
        val saved = synchronized(changes) registry@{
            val kept = changeable(context)
            unreadable = kept == null
            if (kept == null) return@registry Kept.NOT_SAVED
            val old = kept.firstOrNull { it.address == address }
            val host = pairedRow(context, old, ready, result.hostCertificate, kept) ?: return@registry Kept.NOT_SAVED
            saveChecked(context, kept.filterNot { it.address == address } + host)
        }
        when (saved) {
            Kept.SAVED -> result
            Kept.UNCONFIRMED -> GameStreamPairingResult.Unconfirmed
            Kept.NOT_SAVED -> {
                // A list that cannot be read now may hold a host at this address: its pairing is never asked away.
                if (!earlier && !unreadable) {
                    try { GameStreamHostClient(ready.address, null).unpair() } catch (_: IOException) { }
                }
                GameStreamPairingResult.Failed(6)
            }
        }
    }

    /** Builds a new row only after the pairing protocol has verified its certificate, under the registry lock. */
    internal fun pairedRow(context: Context, old: GameStreamHost?, ready: GameStreamCheck.Ready,
        certificate: ByteArray, hosts: List<GameStreamHost> = emptyList()): GameStreamHost? {
        val address = ready.address.hostAddress ?: return null
        val same = old?.takeIf { it.certificate.contentEquals(certificate) &&
            (it.uniqueId == null || ready.uniqueId == null || it.uniqueId.equals(ready.uniqueId, ignoreCase = true)) }
        // A previously paired address may still hold the only verified binding for an older library.
        val alias = if (same == null && ready.uniqueId != null) hosts.filter {
            it.certificate.contentEquals(certificate) && ready.uniqueId.equals(it.uniqueId, ignoreCase = true)
        }.distinctBy { it.libraryId }.singleOrNull() else null
        val previous = same ?: alias
        val unique = ready.uniqueId ?: previous?.uniqueId
        val key = fingerprint(certificate, unique)
        if (old != null && !rememberBinding(context, fingerprint(old.certificate, old.uniqueId), old.libraryId)) {
            return null
        }
        val libraryId = previous?.libraryId ?: try { binding(context, key) }
            catch (_: IOException) { return null }
        return GameStreamHost(UUID.randomUUID(), address, ready.name ?: address, certificate,
            unique, previous?.apps.orEmpty(), libraryId)
    }

    // A pairing and a Forget at one address one at a time (15-03): a Forget waiting on a pairing then finds its row
    // replaced and changes nothing. Other addresses never wait.
    private val remotes = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private fun remote(address: String): Any = remotes.computeIfAbsent(address) { Any() }

    /** What a [forget] did. */
    enum class Forgetting {
        /** Forgotten here. The PC keeps trusting this device until the person removes it there (19-02). */
        FORGOTTEN,

        /** The host shown is no longer kept as it was shown (paired again, or forgotten): nothing was changed. */
        CHANGED,

        /** Not forgotten: the change could not be saved, or the hosts file cannot be read. */
        NOT_SAVED,

        /**
         * Its row was written away, but the hosts file could not then be read to confirm it left (Codex release
         * re-audit 17, finding 17-03).
         */
        UNCONFIRMED,
    }

    /**
     * Forgets [host], the row the page showed, here. Only that row, kept exactly as shown (its ID, address, name and
     * certificate), is removed: a row since paired again under a new ID, or already forgotten, is
     * [Forgetting.CHANGED] (Codex release re-audit 14, finding 14-03). A change that cannot be saved here leaves the
     * host as it was. A removal written whose read-back failed is decided by the file as it reads now (17-03).
     *
     * Nothing is sent to the PC (Codex release re-audit 19, findings 19-02 to 19-04, and Doug's release-bar decision of
     * November 27, 2026): Sunshine has no unpair request (its `nvhttp` answers `/unpair` as not found) and ends a
     * client's trust only from its own web page, which the page tells the person. Asking anyway could only reach the
     * wrong PC, or one still kept here under another address, and could never be confirmed. This address's lock is
     * held throughout, so a pairing at this address and a Forget never interleave.
     */
    fun forget(context: Context, host: GameStreamHost): Forgetting =
        synchronized(remote(host.address)) { forgetHeld(context, host) }

    private fun forgetHeld(context: Context, host: GameStreamHost): Forgetting = synchronized(changes) {
        val kept = changeable(context) ?: return@synchronized Forgetting.NOT_SAVED
        if (kept.none { identity(it) == identity(host) }) return@synchronized Forgetting.CHANGED
        val current = kept.first { it.id == host.id }
        if (!rememberBinding(context, fingerprint(current.certificate, current.uniqueId), current.libraryId)) {
            return@synchronized Forgetting.NOT_SAVED
        }
        when (saveChecked(context, kept.filterNot { it.id == host.id })) {
            Kept.SAVED -> Forgetting.FORGOTTEN
            Kept.NOT_SAVED -> Forgetting.NOT_SAVED
            Kept.UNCONFIRMED -> when (val now = read(context)) {
                Hosts.Missing -> Forgetting.FORGOTTEN
                is Hosts.Ready ->
                    if (now.hosts.none { it.id == host.id }) Forgetting.FORGOTTEN else Forgetting.NOT_SAVED
                Hosts.Unreadable -> Forgetting.UNCONFIRMED
            }
        }
    }

    /** Reads [host]'s app list over HTTPS to its pinned certificate and brings its titles into the provider store. */
    suspend fun refresh(context: Context, host: GameStreamHost): GameStreamGames {
        val identity = GameStreamIdentity.obtain() ?: return GameStreamGames.Refused
        val address = try { InetAddress.getByName(host.address) } catch (_: IOException) { return GameStreamGames.Unreachable }
        val bytes = GameStreamHostClient(address, identity.keyManagers, host.certificate).appList()
            ?: return GameStreamGames.Unreachable
        val apps = when (val parsed = MoonlightAppListParser.parse(MoonlightHostFence(host.libraryId, 1, 1), bytes)) {
            is MoonlightAppListResult.Observed -> parsed.observation.apps
            else -> return GameStreamGames.Refused
        }
        val entries = apps.mapNotNull { app ->
            app.observedLabel?.let { label ->
                val locator = MoonlightGameLocator(host.libraryId, MoonlightApplication.VerifiedId(app.appId))
                ListedGameEntry(locator, label)
            }
        }
        // What Moonlight is given to start a title (INV-836): the host's own unique ID, read from its public serverinfo,
        // and each title's name. A host that does not say keeps what it had; Moonlight then finds the PC by name.
        val unique = host.uniqueId ?: GameStreamHostClient(address, null).serverInfo()
            ?.uniqueId?.takeIf(::validUniqueId)
        val names = apps.mapNotNull { a -> a.observedLabel?.take(MAX_NAME)?.let { a.appId to it } }.take(MAX_APPS).toMap()
        val kept = synchronized(changes) {
            val hosts = changeable(context) ?: return@synchronized false
            val current = hosts.firstOrNull { it.id == host.id } ?: return@synchronized false
            if (unique == current.uniqueId && names == current.apps) true
            else save(context, hosts.map { if (it.id == current.id) current.with(unique, names) else it })
        }
        if (!kept) return GameStreamGames.NotKept
        val synced = ListedGameSync.open(context, ListedGameSource.SUNSHINE).sync(entries)
            as? ListedGameSyncResult.Done ?: return GameStreamGames.NotKept
        val added = synced.imported
        if (added > 0) AndroidGameList.refreshUnified(context.applicationContext)
        if (synced.refused > 0) return GameStreamGames.NotKept
        return GameStreamGames.Read(entries.size, added)
    }

    /** The app [host] is streaming, 0 for none, null when it did not answer (baseline 1149, INV-838). */
    fun running(host: GameStreamHost): Int? = try {
        GameStreamHostClient(InetAddress.getByName(host.address), null).serverInfo()?.runningApp
    } catch (_: IOException) { null }

    /**
     * The app [host] is streaming as proven over its pinned HTTPS channel with active pairing (INV-EX-12), 0 for
     * none, or null when unauthenticated/unreachable.
     */
    fun verifiedRunning(host: GameStreamHost): Int? {
        val identity = GameStreamIdentity.obtain() ?: return null
        return try {
            val info = GameStreamHostClient(InetAddress.getByName(host.address), identity.keyManagers, host.certificate)
                .authenticatedServerInfo()
            if (info != null && info.paired) info.runningApp else null
        } catch (_: IOException) { null }
    }

    /** Asks [host] to quit what it streams, over its pinned HTTPS: true quit, false refused, null no answer. */
    fun quit(host: GameStreamHost): Boolean? {
        val identity = GameStreamIdentity.obtain() ?: return null
        return try { GameStreamHostClient(InetAddress.getByName(host.address), identity.keyManagers, host.certificate).quit() }
        catch (_: IOException) { null }
    }

    private const val MAX_APPS = 500
    private const val MAX_NAME = 120

    /** A host unique ID as GameStream gives it: a UUID, which Moonlight also keys the PC by. */
    fun validUniqueId(value: String?): Boolean = value != null && value.length == 36 &&
        runCatching { UUID.fromString(value) }.isSuccess

    private val IPV6_CHARS = Regex("[0-9A-Fa-f:.]+")
    private val IPV4 = Regex("(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}")
}
