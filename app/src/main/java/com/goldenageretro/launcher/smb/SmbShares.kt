/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import android.util.AtomicFile
import androidx.core.net.toUri
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.launcher.keys.PendingKeyRemovals
import com.goldenageretro.launcher.keys.UserKeyLogin
import com.goldenageretro.launcher.storage.WholeJson
import com.goldenageretro.persistence.KeptAtomicFile
import com.goldenageretro.persistence.NetworkShareBackend
import com.goldenageretro.persistence.NetworkShareListing
import com.goldenageretro.persistence.NetworkShares
import com.goldenageretro.persistence.ProviderOrigin
import com.goldenageretro.security.CredentialResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.UUID

/**
 * One server or share the person added: where it is and who signs in. The password is only in the vault (INV-823). An
 * empty [share] is the whole server: its shares are its folders (INV-825).
 */
internal class SmbShare(val id: String, val host: String, val port: Int, val share: String, val domain: String,
    val user: String) {
    val label: String get() = if (share.isEmpty()) "\\\\$host" else "\\\\$host\\$share"

    fun json(): JSONObject = JSONObject().put("id", id).put("host", host).put("port", port).put("share", share)
        .put("domain", domain).put("user", user)

    companion object {
        /**
         * A row exactly as written: each field text and the port a whole number, never a null or a number read as text
         * or a fraction rounded (Codex release re-audit 14, finding 14-06), so a later change never rewrites a row it
         * could not read; null otherwise. A row with no domain has none.
         */
        fun from(o: JSONObject): SmbShare? {
            val id = o.opt("id") as? String ?: return null
            val host = o.opt("host") as? String ?: return null
            val port = o.opt("port") as? Int ?: return null
            val share = o.opt("share") as? String ?: return null
            val domain = if (o.has("domain")) o.opt("domain") as? String ?: return null else ""
            val user = o.opt("user") as? String ?: return null
            return SmbShare(id, host, port, share, domain, user)
                .takeIf { SmbShares.validId(it.id) && SmbShares.validHost(it.host) && it.port in 1..65535 }
        }
    }
}

/**
 * The shares the person added (IMP-31.05) and the client behind them, registered as the owned provider's backend.
 * A share is kept only after a real sign-in and folder listing succeed; then its sign-in is in the protected vault,
 * bound to that server on the person's own network, and its place in a small list written whole. Forgetting a share
 * removes both. Each pooled SMB connection carries one request at a time.
 */
internal class SmbShares private constructor(context: Context,
    private val file: AtomicFile = KeptAtomicFile(File(context.applicationContext.filesDir, "network-shares.json")),
    private val forgetFixture: (suspend (SmbShare) -> Boolean)? = null,
) : NetworkShareBackend, NetworkShareListing {
    private val app = context.applicationContext
    private class ShareConnections {
        // Two stable file lanes permit independent descriptors to progress without sharing a wire session.
        // Lane locks live as long as this registration, including across a reconnect or a credential change.
        val files = listOf(HashMap<String, SmbClient>(), HashMap<String, SmbClient>())
        private var next = 0
        @Synchronized fun fileLane(): HashMap<String, SmbClient> {
            val lane = files[next]
            next = (next + 1) % files.size
            return lane
        }
        val listings = List(3) { HashMap<String, SmbClient>() }
        private var nextListing = 0
        @Synchronized fun listingLane(): HashMap<String, SmbClient> {
            val lane = listings[nextListing]
            nextListing = (nextListing + 1) % listings.size
            return lane
        }
    }

    private val connections = HashMap<String, ShareConnections>()
    private val registrationWrites = Mutex()
    /**
     * Cross-owner SMB share ownership lock serializing Game Library folder registration, Hop profile retirement,
     * and manual Forget so an SMB login can never be retired while a game folder is being registered (INV-5D-03).
     * Lock hierarchy: `ownershipMutex` -> `HopNetworkLibraryManager.writeMutex` -> `LibraryFolderSelection.edits` -> `registrationWrites`.
     */
    internal val ownershipMutex = Mutex()
    private val retiring = mutableSetOf<String>()

    /** Runs [block] under the process-wide SMB share ownership lock (INV-5D-03). */
    internal suspend fun <T> withShareOwnershipLock(block: suspend () -> T): T = ownershipMutex.withLock { block() }

    /** Authoritative presence of a share ID in the registry (INV-FA-09): never conflates unreadable with absent. */
    enum class SharePresence { PRESENT, ABSENT, RETIRING, UNREADABLE }

    fun all(): List<SmbShare> = synchronized(this) { read().filterNot { it.id in retiring } }

    /**
     * Reports whether [id] is actively present, retiring, authoritatively absent, or unknown because the share registry
     * is unreadable (INV-FA-09). Callers retiring credentials must only treat [SharePresence.ABSENT] as already gone.
     */
    fun presence(id: String): SharePresence = synchronized(this) {
        if (id in retiring) return@synchronized SharePresence.RETIRING
        when (val current = registry()) {
            Registry.Missing -> SharePresence.ABSENT
            is Registry.Ready -> if (current.shares.any { it.id == id }) SharePresence.PRESENT else SharePresence.ABSENT
            Registry.Unreadable -> SharePresence.UNREADABLE
        }
    }

    /** What the share list holds: none yet, its shares, or something that cannot all be read. */
    private sealed interface Registry {
        data object Missing : Registry
        class Ready(val shares: List<SmbShare>) : Registry
        data object Unreadable : Registry
    }

    /**
     * The share list, strictly (Codex release re-audit 13's pattern, found by the pre-audit sweep): more shares than
     * are kept, or one row that cannot be read, makes the whole list unreadable rather than shorter, and a list Android
     * reports "not found" for while something stands at its name (refused permission, a folder) is unreadable, not
     * missing. An unreadable list is shown as no shares and never written over, so no share and no vault sign-in is
     * forgotten by an Add or a Forget.
     */
    private fun registry(): Registry {
        val bytes = try { file.readFully() } catch (_: java.io.FileNotFoundException) {
            val absent = try {
                listOf(file.baseFile, File(file.baseFile.path + ".bak"))
                    .all { java.nio.file.Files.notExists(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) }
            } catch (_: SecurityException) { false }
            return if (absent) Registry.Missing else Registry.Unreadable
        } catch (_: java.io.IOException) { return Registry.Unreadable }
        return try {
            val array = WholeJson.array(String(bytes, Charsets.UTF_8))
            if (array.length() > MAX_SHARES) return Registry.Unreadable
            val shares = (0 until array.length()).map { i ->
                (array.opt(i) as? JSONObject)?.let(SmbShare::from) ?: return Registry.Unreadable
            }
            if (shares.map { it.id }.toSet().size != shares.size) Registry.Unreadable else Registry.Ready(shares)
        } catch (_: org.json.JSONException) { Registry.Unreadable }
    }

    /** The shares that can be read, for showing; none when the list cannot be read. */
    private fun read(): List<SmbShare> = (registry() as? Registry.Ready)?.shares.orEmpty()

    /** The shares to change: an unreadable list is never written over. */
    private fun changeable(): List<SmbShare> = when (val now = registry()) {
        Registry.Missing -> emptyList()
        is Registry.Ready -> now.shares
        Registry.Unreadable -> throw java.io.IOException("the share list cannot be read")
    }

    /** Writes [shares] whole and reads them back: Android's AtomicFile only logs a rename that failed. */
    private fun write(shares: List<SmbShare>) {
        val out = file.startWrite()
        try {
            out.write(JSONArray(shares.map { it.json() }).toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (failure: java.io.IOException) { file.failWrite(out); throw failure }
        val kept = (registry() as? Registry.Ready)?.shares?.map { it.json().toString() }
        if (kept != shares.map { it.json().toString() }) throw java.io.IOException("the share list was not kept")
    }

    private fun find(id: String): SmbShare? = all().singleOrNull { it.id == id }

    override fun known(share: String): Boolean = find(share) != null
    override fun label(share: String): String? = find(share)?.label
    override fun shares(): List<Pair<String, String>> = all().map { it.id to it.label }

    private fun login(share: SmbShare) = UserKeyLogin(app, UUID.nameUUIDFromBytes("goldenage-smb:${share.id}".toByteArray()),
        "Network share", "https://${share.host.lowercase(java.util.Locale.ROOT)}", privateLan = true)

    // Sign-ins an earlier failed add could not take back out, forgotten before each change (15-02).
    private val pending by lazy { PendingKeyRemovals(app) }

    /** Takes [login]'s entry back out of the vault; whether nothing is left under it. */
    private suspend fun takeBack(login: UserKeyLogin): Boolean {
        val fresh = (login.observe() as? CredentialResult.Success)?.value ?: return false
        if (!fresh.snapshot.hasCredential && !fresh.snapshot.pending) return true
        return login.forget(fresh) is CredentialResult.Success
    }

    /** Tries the recorded sign-ins again, never one a share kept now names; not while the list cannot be read. */
    private suspend fun retryPending() {
        // A test's own share list never stands for the app's: it must not forget sign-ins the real list names.
        if (forgetFixture != null) return
        val now = when (val read = synchronized(this) { registry() }) {
            Registry.Missing -> emptyList()
            is Registry.Ready -> read.shares
            Registry.Unreadable -> return
        }
        pending.retry(now.map { providerOf(it.id) }.toSet(), privateLan = true)
    }

    private fun providerOf(id: String): UUID = UUID.nameUUIDFromBytes("goldenage-smb:$id".toByteArray())

    private fun pendingEntry(share: SmbShare) = PendingKeyRemovals.Entry(
        UUID.nameUUIDFromBytes("goldenage-smb:${share.id}".toByteArray()), "Network share",
        "https://${share.host.lowercase(java.util.Locale.ROOT)}", true)

    /**
     * Signs in to [shareName] on [share]'s server with its kept sign-in; [IPC] is the server itself. A blocking
     * bridge: Android's documents provider contract is blocking, so its callers wait here.
     */
    private fun connect(share: SmbShare, shareName: String): SmbClient = runBlocking {
        val login = login(share)
        val observed = (login.observe() as? CredentialResult.Success)?.value
            ?: throw SmbFailure(SmbProblem.SignInRefused, "sign-in unavailable")
        when (val used = login.use(observed) { saved ->
            val (domain, user) = SmbCredentialAtomicity.signIn(saved.user, share.domain)
            if (shareName == IPC) SmbClient.connectServer(share.host, share.port, user, domain, saved.key)
            else SmbClient.connect(share.host, share.port, shareName, user, domain, saved.key) }) {
            is CredentialResult.Success -> used.value
            else -> throw SmbFailure(SmbProblem.SignInRefused, "sign-in unavailable")
        }
    }

    /** What the vault keeps as a sign-in's user: its domain and user together ([SmbCredentialAtomicity.signIn]). */
    private fun vaultUser(share: SmbShare): String = SmbCredentialAtomicity.vaultUser(share.domain, share.user)

    private fun connections(id: String): ShareConnections =
        synchronized(connections) { connections.getOrPut(id) { ShareConnections() } }


    /**
     * Which share of [entry] the document [path] is on, and its path inside that share; null for a server's own top
     * folder, whose folders are its shares.
     */
    private fun resolve(entry: SmbShare, path: String): Pair<String, String>? = when {
        entry.share.isNotEmpty() -> entry.share to path
        path.isEmpty() -> null
        else -> path.substringBefore('/') to (if ('/' in path) path.substringAfter('/') else "")
    }

    /** [action] on the share's connection; a dropped connection is made again once, then the failure stands. */
    private fun <T> withClient(id: String, shareName: String? = null, listing: Boolean = false,
        files: HashMap<String, SmbClient>? = null, isCancelled: () -> Boolean = { false }, action: (SmbClient) -> T): T {
        val shareConnections = connections(id)
        val clients = if (listing) shareConnections.listingLane() else files ?: shareConnections.fileLane()
        synchronized(clients) {
            val share = entry(id)
            val name = shareName ?: share.share
            // A whole-server registration may browse many trees. Keep only one directory session per registration.
            if (listing) clients.keys.filter { it != name }.forEach { clients.remove(it)?.close() }
            for (attempt in 0..1) {
                val client = clients[name]?.takeIf { it.isOpen } ?: try { connect(share, name).also { clients[name] = it } }
                    catch (failure: SmbFailure) { throw failure }
                    catch (failure: Exception) { throw SmbFailure(SmbProblem.SignInRefused, "sign-in unavailable", failure) }
                try { return action(client) }
                catch (failure: SmbFailure) {
                    // A missing file or folder is an answer, not a broken connection: the session stays.
                    if (failure.problem in setOf(SmbProblem.NotFound, SmbProblem.NotAFolder, SmbProblem.AccessDenied)) throw failure
                    val dropped = failure.problem in setOf(SmbProblem.Unreachable, SmbProblem.TimedOut, SmbProblem.Closed)
                    client.close(); clients.remove(name)
                    if (!dropped || attempt == 1 || Thread.currentThread().isInterrupted || isCancelled()) throw failure
                }
            }
            throw SmbFailure(SmbProblem.Closed)
        }
    }

    private fun entry(id: String) = find(id) ?: throw SmbFailure(SmbProblem.NoSuchShare)

    /**
     * Whether the server behind [share] answers now, for the document [path] on it (INV-830): one real request on its
     * connection, made again once if dropped. A missing file or folder is still an answer; an unreachable server, a
     * refused sign-in or a forgotten share is not.
     */
    fun answers(share: String, path: String): Boolean = try {
        val name = resolve(entry(share), path)?.first ?: IPC
        withClient(share, name, listing = true) { c -> c.stat(""); true }
    } catch (failure: SmbFailure) {
        failure.problem in setOf(SmbProblem.NotFound, SmbProblem.NotAFolder, SmbProblem.AccessDenied)
    } catch (_: java.io.IOException) { false }

    override fun stat(share: String, path: String): NetworkShareBackend.Entry {
        val (name, inner) = resolve(entry(share), path) ?: return NetworkShareBackend.Entry("", true, 0, 0)
        return withClient(share, name, listing = true) { c ->
            val s = c.stat(inner)
            NetworkShareBackend.Entry(path.substringAfterLast('/'), s.directory, s.size, s.modifiedMillis)
        }
    }

    override fun list(share: String, path: String, signal: CancellationSignal?): List<NetworkShareBackend.Entry> {
        signal?.throwIfCanceled()
        val target = resolve(entry(share), path)
        return withClient(share, target?.first ?: IPC, listing = true, isCancelled = { signal?.isCanceled == true }) { client ->
            signal?.throwIfCanceled()
            signal?.setOnCancelListener { runCatching { client.close() } }
            try {
                val entries = if (target == null) {
                    client.listShares().map { NetworkShareBackend.Entry(it, true, 0, 0) }
                } else {
                    client.list(target.second).map { NetworkShareBackend.Entry(it.name, it.directory, it.size, it.modifiedMillis) }
                }
                signal?.throwIfCanceled()
                entries
            } finally {
                signal?.setOnCancelListener(null)
            }
        }
    }

    /**
     * A seekable read-only descriptor backed by the share (Android's proxy file descriptor): each read is one or more
     * SMB reads at that offset. A read on a dropped connection opens the file again once; any other failure is EIO.
     */
    override fun open(share: String, path: String): ParcelFileDescriptor {
        val storage = app.getSystemService(StorageManager::class.java)
        val (name, inner) = resolve(entry(share), path) ?: throw SmbFailure(SmbProblem.NotAFolder)
        val files = connections(share).fileLane()
        var file = withClient(share, name, files = files) { it.openFile(inner) }
        val size = file.size
        val modified = file.modifiedMillis
        val thread = try {
            HandlerThread("smb-file").apply { start() }
        } catch (err: Throwable) {
            runCatching { synchronized(files) { file.close() } }
            throw err
        }
        val cache = SmbReadAheadCache(size) { off, target, len ->
            synchronized(files) {
                try { file.read(off, target, 0, len) }
                catch (failure: SmbFailure) {
                    if (failure.problem !in setOf(SmbProblem.Unreachable, SmbProblem.TimedOut, SmbProblem.Closed)) {
                        throw failure
                    }
                    try { file.close() } catch (_: java.io.IOException) { }
                    val reopened = withClient(share, name, files = files) { it.openFile(inner) }
                    if (reopened.size != size || (modified > 0L && reopened.modifiedMillis > 0L && reopened.modifiedMillis != modified)) {
                        runCatching { reopened.close() }
                        throw SmbFailure(SmbProblem.Closed, "remote file changed during streaming")
                    }
                    file = reopened
                    file.read(off, target, 0, len)
                }
            }
        }
        val callback = object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = size
            override fun onRead(offset: Long, length: Int, data: ByteArray): Int =
                try { cache.read(offset, length, data) }
                catch (_: java.io.IOException) {
                    cache.clear()
                    throw ErrnoException("read", OsConstants.EIO)
                }
            override fun onRelease() {
                try {
                    cache.clear()
                    synchronized(files) { file.close() }
                } catch (_: Throwable) {
                } finally {
                    thread.quitSafely()
                }
            }
        }
        return try { storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(thread.looper)) }
        catch (failure: Exception) {
            thread.quitSafely()
            try { synchronized(files) { file.close() } } catch (_: java.io.IOException) { }
            throw failure
        }
    }

    /** Why [add] kept nothing, as a short code the pages turn into words; never what was typed. */
    enum class Refusal {
        Entry, Unreachable, SignIn, NoShare, NoFolder, NoEncryption, Vault, NotLocal, Full, ListUnreadable, DomainLeft,
        KeyLeft,

        /** The list was written but could not be read back, so whether the change is kept is not known (16-05). */
        Unconfirmed,

        /** The list of sign-ins waiting to be removed could not be read or is full, so nothing was kept (16-01). */
        PendingUnreadable,
    }

    /** What was added: the server or share, and the folder on it that was named, "" for none. */
    class Added(val share: SmbShare, val folder: String)

    /**
     * Checks the server or share with a real sign-in and a listing, then keeps it (INV-823): the sign-in in the vault
     * first, then the list. Nothing is kept on any failure. With no share named, the whole server is kept and its shares
     * are listed to prove the sign-in (INV-825). A share or server already added (same server, share and user) keeps
     * its ID and gets the new password.
     */
    suspend fun add(hostText: String, shareText: String, userText: String, domainText: String, password: String,
        defaultPort: Int = SmbClient.PORT): Result<Added> {
        val target = target(hostText, shareText, defaultPort) ?: return Result.failure(Refused(Refusal.Entry))
        registrationWrites.withLock { retryPending() }
        val user = userText.trim()
        val domain = domainText.trim()
        if (user.isEmpty() || user.length > 256 || domain.length > 256 || password.isEmpty() || password.length > 512 ||
            (user + domain).any { it.isISOControl() || it == '/' || it == '\\' }) {
            return Result.failure(Refused(Refusal.Entry))
        }
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (target.share.isEmpty()) SmbClient.connectServer(target.host, target.port, user, domain, password).use { it.listShares() }
                else SmbClient.connect(target.host, target.port, target.share, user, domain, password).use { client ->
                    if (target.folder.isNotEmpty() && !client.stat(target.folder).directory) throw SmbFailure(SmbProblem.NotFound)
                    client.list(target.folder)
                }
            }
        } catch (failure: SmbFailure) {
            return Result.failure(Refused(when (failure.problem) {
                SmbProblem.SignInRefused -> Refusal.SignIn
                SmbProblem.NoSuchShare, SmbProblem.AccessDenied -> Refusal.NoShare
                SmbProblem.NotFound, SmbProblem.NotAFolder -> Refusal.NoFolder
                SmbProblem.NeedsSmb3Encryption -> Refusal.NoEncryption
                SmbProblem.NotLocal -> Refusal.NotLocal
                else -> Refusal.Unreachable
            }))
        }
        return registrationWrites.withLock {
            val existing = when (val now = synchronized(this) { registry() }) {
                Registry.Missing -> emptyList()
                is Registry.Ready -> now.shares
                // Nothing is kept over a list that cannot be read: neither a sign-in nor a row (no vault entry is left
                // that no row names).
                Registry.Unreadable -> return@withLock Result.failure(Refused(Refusal.ListUnreadable))
            }
            val same = existing.firstOrNull { it.host.equals(target.host, true) && it.share.equals(target.share, true) &&
                it.user == user && it.port == target.port }
            // A share past the most that are kept is refused before its sign-in is kept, never kept and then dropped.
            if (same == null && existing.size >= MAX_SHARES) return@withLock Result.failure(Refused(Refusal.Full))
            val share = SmbShare(same?.id ?: newId(existing), target.host, target.port, target.share, domain, user)
            val login = login(share)
            val observed = (login.observe() as? CredentialResult.Success)?.value
                ?: return@withLock Result.failure(Refused(Refusal.Vault))
            val refusal = if (same != null) again(login, observed, same, share, password)
                else first(login, observed, share, password)
            if (refusal != null) return@withLock Result.failure(Refused(refusal))
            dropClients(share.id)
            Result.success(Added(share, target.folder))
        }
    }

    /**
     * Keeps a new [share] (INV-823): its sign-in's vault address is recorded first (Codex release re-audit 16, finding
     * 16-01), then the sign-in kept, then the row, so a process stopped at any step leaves a record the next add or
     * Forget finds; the record goes once the row is kept or the sign-in is gone again. A sign-in that cannot be taken
     * back is said and stays recorded (15-02). A row write that reported failure may still be on storage (only its
     * read-back failed): the list as it reads now decides, and while it cannot be read the sign-in and its record both
     * stay (16-05). Null when kept, else why not. Call holding [registrationWrites].
     */
    private suspend fun first(login: UserKeyLogin, observed: UserKeyLogin.Observed, share: SmbShare,
        password: String): Refusal? {
        val entry = pendingEntry(share)
        if (!pending.remember(entry)) return Refusal.PendingUnreadable
        val saved = SmbCredentialAtomicity.saveWithRollback(
            isNewShare = true,
            saveVault = {
                login.save(observed, vaultUser(share), password, exactKey = true) is CredentialResult.Success
            },
            writeJson = { synchronized(this) { write(changeable().filter { it.id != share.id } + share) } },
            rollbackVault = { takeBack(login) },
            published = { holds(share) },
        )
        return when (saved) {
            SmbCredentialAtomicity.Saved.KEPT -> null.also { pending.clear(entry) }
            SmbCredentialAtomicity.Saved.NOT_KEPT -> Refusal.Vault.also { pending.clear(entry) }
            SmbCredentialAtomicity.Saved.KEY_LEFT -> Refusal.KeyLeft
            SmbCredentialAtomicity.Saved.UNCONFIRMED -> Refusal.Unconfirmed
        }
    }

    /**
     * Keeps a share added again, [same] as it is kept, with the new [password] and domain (Codex release re-audit 17,
     * finding 17-04): the sign-in with its domain is kept in one vault entry first, so whatever stops after it, a
     * connection uses the new domain with the new password, and before it the old ones together; never one of each.
     * Only then is the list's row written with the new domain, for showing. A sign-in that cannot be kept changes
     * nothing. A row that cannot be written, or not read back, is said: the new sign-in is kept and used either way.
     * Null when kept, else why not.
     */
    private suspend fun again(login: UserKeyLogin, observed: UserKeyLogin.Observed, same: SmbShare, share: SmbShare,
        password: String): Refusal? {
        // Connections signed in as the earlier sign-in are retired whatever the save says, since a save reported failed
        // may still have landed, and whatever the row's write does next, so the next browse signs in as the vault holds
        // it (Codex release re-audit 18, finding 18-04); also when the save is cancelled, which may land too (19-05).
        // Retiring one only makes the next browse connect again. A connection is made and pooled under its pool's lock,
        // which this takes, so one made from the earlier sign-in while the save ran is retired here too.
        val saved = try {
            login.save(observed, vaultUser(share), password, exactKey = true)
        } finally {
            dropClients(share.id)
        }
        if (saved !is CredentialResult.Success) return Refusal.Vault
        if (same.domain == share.domain) return null
        return when (replaceRow(share)) {
            true -> null
            false -> Refusal.DomainLeft
            null -> Refusal.Unconfirmed
        }
    }

    /** Writes [share] in place of the row with its ID: true kept, false not, null when the list then cannot be read. */
    private fun replaceRow(share: SmbShare): Boolean? {
        synchronized(this) {
            // A list that cannot be read is never written over: nothing was written.
            val rows = try { changeable() } catch (_: java.io.IOException) { return false }
            try {
                write(rows.filter { it.id != share.id } + share)
                return true
            } catch (_: java.io.IOException) {
                // Decided below by the list as it reads now.
            }
        }
        return holds(share)
    }

    /** Whether the list as it reads now holds [share] exactly: null when it cannot be read. */
    private fun holds(share: SmbShare): Boolean? = when (val now = synchronized(this) { registry() }) {
        Registry.Missing -> false
        is Registry.Ready -> now.shares.any { it.json().toString() == share.json().toString() }
        Registry.Unreadable -> null
    }

    /**
     * What a page browses before anything is kept (INV-825): with [path] empty, a server's folder shares; otherwise the
     * folders at [path] ("share/folder/..."). Each is a real sign-in, and nothing is written anywhere.
     */
    suspend fun browse(hostText: String, path: String, userText: String, domainText: String, password: String,
        defaultPort: Int = SmbClient.PORT): Result<List<String>> {
        val target = target(hostText, path, defaultPort) ?: return Result.failure(Refused(Refusal.Entry))
        val user = userText.trim()
        if (user.isEmpty() || user.length > 256 || domainText.length > 256 || password.isEmpty() || password.length > 512) {
            return Result.failure(Refused(Refusal.Entry))
        }
        return try {
            Result.success(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (target.share.isEmpty()) SmbClient.connectServer(target.host, target.port, user, domainText.trim(), password)
                    .use { it.listShares() }
                else SmbClient.connect(target.host, target.port, target.share, user, domainText.trim(), password).use { client ->
                    client.list(target.folder).filter { it.directory }.map { it.name }.sortedBy { it.lowercase(java.util.Locale.ROOT) }
                }
            })
        } catch (failure: SmbFailure) {
            Result.failure(Refused(when (failure.problem) {
                SmbProblem.SignInRefused -> Refusal.SignIn
                SmbProblem.NoSuchShare, SmbProblem.AccessDenied -> Refusal.NoShare
                SmbProblem.NotFound, SmbProblem.NotAFolder -> Refusal.NoFolder
                SmbProblem.NeedsSmb3Encryption -> Refusal.NoEncryption
                SmbProblem.NotLocal -> Refusal.NotLocal
                else -> Refusal.Unreachable
            }))
        }
    }

    /** Closes any pooled SMB connections for [id] without removing its kept share or vault sign-in. */
    fun disconnect(id: String) = dropClients(id)

    private fun dropClients(id: String, prune: Boolean = false) {
        val shareConnections = synchronized(connections) {
            if (prune) connections.remove(id) else connections[id]
        } ?: return
        for (clients in shareConnections.files + shareConnections.listings) {
            synchronized(clients) {
                clients.values.forEach(SmbClient::close)
                clients.clear()
            }
        }
    }

    /** How a [forgetting] ended. */
    enum class Forgetting {
        FORGOTTEN, NOT_FORGOTTEN,

        /** Its sign-in is gone, and its row was written away but the list could not then be read (17-07). */
        UNCONFIRMED,
    }

    /** Whether [id] was forgotten: [forgetting], with an unconfirmed removal never called done. */
    suspend fun forget(id: String): Boolean = forgetting(id) == Forgetting.FORGOTTEN

    /**
     * Retire every connection before vault work. Keep the row until the vault confirms removal. A row
     * written away whose read-back failed is decided by the list as it reads now (Codex release re-audit 17, finding
     * 17-07): gone is forgotten, still there is not, and a list that still cannot be read is said as unconfirmed.
     */
    suspend fun forgetting(id: String): Forgetting = withContext(Dispatchers.IO) {
        registrationWrites.withLock {
            retryPending()
            try {
                val share = synchronized(this@SmbShares) {
                    changeable().singleOrNull { it.id == id }?.also { retiring.add(id) }
                } ?: return@withLock Forgetting.NOT_FORGOTTEN
                dropClients(id, prune = true)
                if (!(forgetFixture?.invoke(share) ?: forgetLogin(share))) return@withLock Forgetting.NOT_FORGOTTEN
                val rows = synchronized(this@SmbShares) { changeable() }
                try {
                    synchronized(this@SmbShares) { write(rows.filter { it.id != id }) }
                    Forgetting.FORGOTTEN
                } catch (_: java.io.IOException) {
                    when (val now = synchronized(this@SmbShares) { registry() }) {
                        Registry.Missing -> Forgetting.FORGOTTEN
                        is Registry.Ready ->
                            if (now.shares.none { it.id == id }) Forgetting.FORGOTTEN else Forgetting.NOT_FORGOTTEN
                        Registry.Unreadable -> Forgetting.UNCONFIRMED
                    }
                }
            } catch (_: java.io.IOException) {
                Forgetting.NOT_FORGOTTEN
            } finally {
                synchronized(this@SmbShares) { retiring.remove(id) }
            }
        }
    }

    private suspend fun forgetLogin(share: SmbShare): Boolean {
        val login = login(share)
        val expected = (login.observe() as? CredentialResult.Success)?.value ?: return false
        return SmbCredentialAtomicity.forgetIdempotent(
            hasCredential = expected.snapshot.hasCredential,
            forgetVault = { login.forget(expected) is CredentialResult.Success },
        )
    }

    class Refused(val refusal: Refusal) : Exception(refusal.name)

    private fun newId(existing: List<SmbShare>): String {
        val random = SecureRandom()
        // Never the ID of a sign-in still waiting to be forgotten, which a retry would take from the new share.
        val waiting = pending.waiting().map { it.provider }.toSet()
        while (true) {
            val id = "%08x".format(random.nextInt())
            if (existing.none { it.id == id } && providerOf(id) !in waiting) return id
        }
    }

    companion object {
        private const val MAX_SHARES = 32
        // One registry for the process; it holds only the application context, which lives as long as the process.
        @android.annotation.SuppressLint("StaticFieldLeak")
        @Volatile private var instance: SmbShares? = null

        fun get(context: Context): SmbShares = instance ?: synchronized(this) {
            instance ?: SmbShares(context).also { instance = it }
        }

        fun forForgetTest(context: Context, file: AtomicFile, forget: suspend (SmbShare) -> Boolean): SmbShares {
            check(BuildConfig.DEBUG)
            return SmbShares(context, file, forget)
        }

        fun validId(id: String) = id.matches(Regex("[0-9a-f]{8}"))

        /** The server's own connection, used to list its shares. */
        const val IPC = "IPC$"

        /** Where a typed server and share point: the share is "" for the whole server, the folder "" for its top. */
        class Target(val host: String, val port: Int, val share: String, val folder: String)

        /**
         * Reads what was typed as a computer would (Doug, 2026-11-05: "do we have to have the full path, it is not
         * clear"): the server box may hold just a name or address, "server:port", or a whole path such as
         * \\server\share\folder or smb://server/share/folder; the share box a share's name or a path starting with it.
         * Each folder must be a plain name; null when anything is not.
         */
        fun target(hostText: String, shareText: String, defaultPort: Int = SmbClient.PORT): Target? {
            fun parts(text: String) = text.trim().replace('\\', '/').removePrefix("smb:").split('/').filter { it.isNotEmpty() }
            val hostParts = parts(hostText)
            val all = hostParts.drop(1) + parts(shareText)
            val typed = hostParts.firstOrNull() ?: return null
            val colon = typed.lastIndexOf(':')
            val host = if (colon > 0 && typed.count { it == ':' } == 1) typed.substring(0, colon) else typed
            val port = if (host === typed) defaultPort else typed.substring(colon + 1).toIntOrNull() ?: return null
            if (!validHost(host) || port !in 1..65535 || all.size > 64) return null
            val names = try { all.map { SmbPaths.plainName(it) } } catch (_: SmbMalformed) { return null }
            val share = names.firstOrNull() ?: ""
            if (share.length > 80) return null
            return Target(host, port, share, names.drop(1).joinToString("/"))
        }

        /** A server name or address the vault can bind a sign-in to; never a path, port or user part. */
        fun validHost(host: String): Boolean = host.isNotEmpty() && host.length <= 253 &&
            ProviderOrigin.parse("https://${host.lowercase(java.util.Locale.ROOT)}") != null

        /**
         * Determines whether a persisted SAF tree [location] URI belongs to SMB [shareId] (X01 / INV-5D-05).
         * Decodes Android's percent-encoded `/tree/<docId>` segment (`smb-<id>%3A...`) so both encoded SAF grants
         * and unencoded forms resolve identically on Android and JVM tests, while verifying exact provider authority
         * (when supplied) and exact `smb-<id>:` prefix boundaries.
         */
        fun isTreeLocationOwnedByShare(
            location: String?,
            shareId: String,
            expectedAuthority: String? = null,
        ): Boolean {
            val raw = location?.trim().orEmpty()
            if (raw.isEmpty() || shareId.isBlank()) return false
            val prefix = NetworkShares.rootId(shareId)
            val authority = extractContentAuthority(raw)
            if (!expectedAuthority.isNullOrBlank() && authority != null && !authority.equals(expectedAuthority, ignoreCase = true)) {
                return false
            }
            val androidDocId = runCatching {
                android.provider.DocumentsContract.getTreeDocumentId(raw.toUri())
            }.getOrNull()
            if (androidDocId != null) {
                return androidDocId.startsWith(prefix)
            }
            val decodedTreeId = extractDecodedTreeDocumentId(raw) ?: return false
            return decodedTreeId.startsWith(prefix)
        }

        private fun extractContentAuthority(uriText: String): String? {
            if (!uriText.startsWith("content://", ignoreCase = true)) return null
            val rest = uriText.substring("content://".length)
            val slash = rest.indexOf('/')
            val auth = if (slash >= 0) rest.substring(0, slash) else rest
            return auth.takeIf { it.isNotEmpty() }
        }

        private fun extractDecodedTreeDocumentId(uriText: String): String? {
            val marker = "/tree/"
            val idx = uriText.indexOf(marker)
            if (idx < 0) return null
            val after = uriText.substring(idx + marker.length)
            val end = after.indexOfFirst { it == '/' || it == '?' || it == '#' }
            val segment = if (end >= 0) after.substring(0, end) else after
            if (segment.isEmpty()) return null
            return percentDecodeUtf8(segment)
        }

        private fun percentDecodeUtf8(encoded: String): String? {
            val out = java.io.ByteArrayOutputStream(encoded.length)
            var i = 0
            while (i < encoded.length) {
                val c = encoded[i]
                if (c == '%') {
                    if (i + 2 >= encoded.length) return null
                    val hi = Character.digit(encoded[i + 1], 16)
                    val lo = Character.digit(encoded[i + 2], 16)
                    if (hi < 0 || lo < 0) return null
                    out.write((hi shl 4) or lo)
                    i += 3
                } else {
                    val bytes = c.toString().toByteArray(Charsets.UTF_8)
                    out.write(bytes, 0, bytes.size)
                    i++
                }
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }
}

/**
 * Atomicity helpers for SMB share credentials and JSON registration (GA-IND-010, Claude N8):
 * - Rolls back a newly saved vault credential if persisting `network-shares.json` fails with IOException, unless the
 *   registration is on storage after all ([saveWithRollback]'s `published`, Codex release re-audit 16, finding 16-05).
 * - Treats an already-absent vault credential during `forgetLogin` as idempotent success so retries after partial
 *   forget remove the JSON registration cleanly.
 */
internal object SmbCredentialAtomicity {
    /**
     * The domain and user a kept sign-in is for (Codex release re-audit 17, finding 17-04): its own, kept with the
     * password in one vault entry ([vaultUser]), so a connection never takes the domain from one update and the
     * password from another; a sign-in kept before, with no domain of its own, is for [rowDomain]. Neither a domain nor
     * a user ever holds a backslash, so the first one divides them.
     */
    fun signIn(saved: String, rowDomain: String): Pair<String, String> {
        val split = saved.indexOf('\\')
        return if (split < 0) rowDomain to saved else saved.substring(0, split) to saved.substring(split + 1)
    }

    /** What the vault keeps as a sign-in's user: [domain] and [user] together, read back by [signIn]. */
    fun vaultUser(domain: String, user: String): String = "$domain\\$user"

    /** How a [saveWithRollback] ended. */
    enum class Saved {
        /** The credential and its registration are both kept. */
        KEPT,

        /** Neither is kept: nothing was saved, or a new share's credential was taken back out. */
        NOT_KEPT,

        /** The registration is not kept and the new share's credential could not be taken back out. */
        KEY_LEFT,

        /** The registration was written but could not be read back: the credential stays beside it. */
        UNCONFIRMED,
    }

    /**
     * [saveVault], then [writeJson]. A write that failed is checked against storage ([published]: true kept, false not,
     * null cannot tell); only one not kept has a new share's credential taken back ([rollbackVault], true once nothing
     * is left), and a refused vault save is taken back too, for the pending change it may have left (15-02).
     */
    suspend fun saveWithRollback(
        isNewShare: Boolean,
        saveVault: suspend () -> Boolean,
        writeJson: () -> Unit,
        rollbackVault: suspend () -> Boolean,
        published: () -> Boolean?,
    ): Saved {
        if (!saveVault()) return if (!isNewShare || takeBack(rollbackVault)) Saved.NOT_KEPT else Saved.KEY_LEFT
        try {
            writeJson()
            return Saved.KEPT
        } catch (_: java.io.IOException) {
            // Decided below by what is on storage now.
        }
        return when (published()) {
            true -> Saved.KEPT
            null -> Saved.UNCONFIRMED
            false -> if (!isNewShare || takeBack(rollbackVault)) Saved.NOT_KEPT else Saved.KEY_LEFT
        }
    }

    private suspend fun takeBack(rollbackVault: suspend () -> Boolean): Boolean = try {
        rollbackVault()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    suspend fun forgetIdempotent(
        hasCredential: Boolean,
        forgetVault: suspend () -> Boolean,
    ): Boolean {
        if (!hasCredential) return true
        return forgetVault()
    }
}

/** Registers the share backend as the app's process starts, before any folder is read (providers start first). */
internal class SmbShareRegistration : ContentProvider() {
    override fun onCreate(): Boolean {
        NetworkShares.backend = SmbShares.get(requireNotNull(context))
        return true
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
