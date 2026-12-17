/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.Context
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.art.IgdbArt
import com.goldenageretro.launcher.art.KeyedArt
import com.goldenageretro.launcher.art.SteamGridArt
import com.goldenageretro.launcher.art.TheGamesDbArt
import com.goldenageretro.launcher.keys.RaSummary
import com.goldenageretro.launcher.keys.RaResult
import com.goldenageretro.launcher.keys.RetroAchievementsClient
import com.goldenageretro.launcher.keys.UserKeyLogin
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.launcher.scrape.ScreenScraperClient
import com.goldenageretro.launcher.smb.SmbShares
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.security.http.BoundedHttps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * An account sent from the computer's File Transfer page (IMP-32.21; Doug, 2026-11-04: "it is a lot quicker and easier to
 * copy and paste rather then trying to key in long passwords or username"), for every account Goldenage keeps:
 * RetroAchievements, ScreenScraper and each keyed art source. Only a paired session with its CSRF header and the page's
 * own origin reaches it ([TransferServer]). Each is checked with its service exactly as the handheld's own page checks
 * it, and kept only when the service accepts it, in the same protected vault (INV-113); it is never echoed back, logged
 * or put in an address, and a refused send keeps nothing (INV-795).
 */
internal class TransferAccounts(context: Context,
    private val checkRetroAchievements: (BoundedHttps, String, String) -> RaResult<RaSummary> =
        RetroAchievementsClient::summary,
) {
    private val app = context.applicationContext

    /** Distinct folder-registration outcome when a NAS share is saved with `use = true` (INV-EX-04). */
    internal enum class FolderAttachState(val wire: String) {
        NotRequested("not_requested"),
        Added("added"),
        AlreadyIncluded("already_included"),
        ScanRunning("scan_running"),
        Failed("failed"),
    }

    sealed interface Outcome {
        data class Kept(
            val label: String,
            val folderState: FolderAttachState = FolderAttachState.NotRequested,
            val folderLabel: String? = null,
            val shareId: String? = null,
            val shareFolder: String? = null,
        ) : Outcome
        /** Why it was not kept; [reason] is a short code the page turns into words, never what was sent. */
        data class Refused(val reason: String) : Outcome
    }

    /** The route's answer for [body]: the account it was kept for, or why not. */
    fun receive(body: JSONObject?): Response = if (body?.optString("account") == NAS && body.optBoolean("find")) find(body)
        // A blocking bridge: File Transfer's server runs each request on its own pool thread, never in a coroutine.
        else when (val outcome = runBlocking {
        if (body == null) Outcome.Refused(BAD_REQUEST)
        else if (body.optString("account") == NAS && body.optBoolean("attachOnly")) attachSavedFolder(
            body.optString("shareId"), body.optString("folder"),
        )
        else if (body.optString("account") == NAS) share(body.optString("host"), body.optString("share"),
            body.optString("domain"), body.optString("user"), body.optString("secret"), body.optBoolean("use"))
        else add(body.optString("account"), body.optString("user"), body.optString("secret"))
    }) {
        is Outcome.Kept -> Response.json(JSONObject().apply {
            put("kept", outcome.label)
            if (outcome.folderState != FolderAttachState.NotRequested) {
                put("credentialOutcome", "kept")
                put("folderOutcome", outcome.folderState.wire)
                outcome.folderLabel?.let { put("folder", it) }
                outcome.shareId?.let { put("shareId", it) }
                outcome.shareFolder?.let { put("shareFolder", it) }
            }
        })
        is Outcome.Refused -> Response.json(JSONObject().put("refused", outcome.reason), status = 422)
    }

    suspend fun add(account: String, userText: String, secretText: String): Outcome {
        val user = userText.trim()
        val secret = secretText.trim()
        if (secret.isEmpty() || user.length > MAX || secret.length > MAX || (user + secret).any { it.isISOControl() }) {
            return Outcome.Refused(ENTRY)
        }
        return when (account) {
            RETRO_ACHIEVEMENTS -> retroAchievements(user, secret)
            SCREEN_SCRAPER -> screenScraper(user, secret)
            else -> KEYED[account]?.let { keyed(it, user, secret) } ?: Outcome.Refused(ACCOUNT)
        }
    }

    /**
     * A network share (IMP-31.05): a real sign-in and a listing of its top folder prove it, then it is kept as the
     * handheld's own Add a share keeps it (INV-823). The password is never trimmed: a share's password may end in a space.
     */
    suspend fun share(host: String, share: String, domain: String, user: String, password: String, use: Boolean = false): Outcome {
        if (host.length > MAX || share.length > MAX || domain.length > MAX || user.length > MAX || password.length > MAX ||
            (host + share + domain + user + password).any { it.isISOControl() }) return Outcome.Refused(ENTRY)
        return SmbShares.get(app).add(host, share, user, domain, password).fold(
            onSuccess = { added -> withFolder(added, use).also { AccountArrivals.arrived() } },
            onFailure = { failure -> Outcome.Refused(when ((failure as? SmbShares.Refused)?.refusal) {
                SmbShares.Refusal.Entry -> ENTRY
                SmbShares.Refusal.SignIn -> SIGN_IN
                SmbShares.Refusal.NoShare -> NO_SHARE
                SmbShares.Refusal.NoFolder -> NO_FOLDER
                SmbShares.Refusal.NoEncryption -> NO_ENCRYPTION
                SmbShares.Refusal.Unreachable -> NAS_UNREACHABLE
                SmbShares.Refusal.NotLocal -> NOT_LOCAL
                SmbShares.Refusal.Full -> NAS_FULL
                SmbShares.Refusal.ListUnreadable -> NAS_LIST_UNREADABLE
                SmbShares.Refusal.DomainLeft -> NAS_DOMAIN_LEFT
                SmbShares.Refusal.KeyLeft -> NAS_KEY_LEFT
                SmbShares.Refusal.Unconfirmed -> NAS_UNCONFIRMED
                SmbShares.Refusal.PendingUnreadable -> NAS_PENDING
                else -> VAULT
            }) })
    }

    /**
     * The server's shares for the page's list (INV-825): signed in to list them, nothing kept; the password goes no
     * further than that sign-in and is never echoed.
     */
    private fun find(body: JSONObject): Response {
        val host = body.optString("host"); val user = body.optString("user"); val domain = body.optString("domain")
        val password = body.optString("secret"); val path = body.optString("path")
        if ((host + user + domain + password + path).let { it.length > 5 * MAX || it.any { c -> c.isISOControl() } }) {
            return Response.json(JSONObject().put("refused", ENTRY), status = 422)
        }
        // A blocking bridge: File Transfer's server runs each request on its own pool thread, never in a coroutine.
        // DSH-AUDIT-N3: the browse is bounded inside SmbClient (5 s connect, 20 s socket read, 30 s per call), which a
        // coroutine timeout cannot add to: blocking socket I/O ignores cancellation.
        return runBlocking { SmbShares.get(app).browse(host, path, user, domain, password) }.fold(
            onSuccess = { folders -> Response.json(JSONObject().put("folders", org.json.JSONArray(folders))) },
            onFailure = { failure -> Response.json(JSONObject().put("refused", when ((failure as? SmbShares.Refused)?.refusal) {
                SmbShares.Refusal.Entry -> ENTRY
                SmbShares.Refusal.SignIn -> SIGN_IN
                SmbShares.Refusal.NoShare -> NO_SHARE
                SmbShares.Refusal.NoFolder -> NO_FOLDER
                SmbShares.Refusal.NoEncryption -> NO_ENCRYPTION
                SmbShares.Refusal.NotLocal -> NOT_LOCAL
                else -> NAS_UNREACHABLE
            }), status = 422) })
    }

    /**
     * Retries adding a folder under an already-saved NAS share without re-entering credentials (INV-EX-04).
     */
    private suspend fun attachSavedFolder(shareId: String, folderText: String): Outcome {
        if (!SmbShares.validId(shareId) || folderText.length > MAX || folderText.any { it.isISOControl() }) {
            return Outcome.Refused(ENTRY)
        }
        val clean = cleanRelativeShareFolder(folderText) ?: return Outcome.Refused(ENTRY)
        val saved = SmbShares.get(app).all().firstOrNull { it.id == shareId } ?: return Outcome.Refused(NO_SHARE)
        return withFolder(SmbShares.Added(saved, clean), use = true)
    }

    /**
     * A folder named in the path is added to Game folders through the same admission as a folder picked on the
     * handheld (it is not scanned until the person chooses Scan games); otherwise the share is chosen on the handheld.
     * Reports credential persistence and folder registration separately so a scan-in-progress or refused folder
     * addition is never masked as full success (INV-EX-04).
     */
    private suspend fun withFolder(added: SmbShares.Added, use: Boolean): Outcome.Kept {
        // Use this folder on the page adds even a share's top folder; a typed share alone only keeps the share.
        if (added.folder.isEmpty() && !use) {
            return Outcome.Kept(
                label = added.share.label,
                folderState = FolderAttachState.NotRequested,
                shareId = added.share.id,
                shareFolder = added.folder,
            )
        }
        val folder = if (added.folder.isEmpty()) added.share.label else added.share.label + "\\" + added.folder.replace('/', '\\')
        val scanRunning = com.goldenageretro.launcher.ScanSession.running.value
        val outcome = if (scanRunning) null else {
            val shares = SmbShares.get(app)
            val tree = android.provider.DocumentsContract.buildTreeDocumentUri(app.packageName + ".ownedfolders",
                com.goldenageretro.persistence.NetworkShares.rootId(added.share.id) + added.folder)
            try {
                // Serialize Game Library folder registration with SMB share retirement (INV-5D-03).
                shares.withShareOwnershipLock {
                    if (shares.presence(added.share.id) != SmbShares.SharePresence.PRESENT) null
                    else com.goldenageretro.persistence.LibraryFolderSelection.open(app).accept(android.content.Intent().setData(tree))
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
        }
        val folderState = classifyFolderAttach(scanRunning, outcome)
        val label = if (folderState == FolderAttachState.Added || folderState == FolderAttachState.AlreadyIncluded) {
            app.getString(com.goldenageretro.launcher.R.string.smb_kept_folder, folder)
        } else {
            added.share.label
        }
        return Outcome.Kept(
            label = label,
            folderState = folderState,
            folderLabel = folder,
            shareId = added.share.id,
            shareFolder = added.folder,
        )
    }

    /** As the RetroAchievements page: the summary call proves the username and web API key, then they are kept. */
    private suspend fun retroAchievements(user: String, key: String): Outcome {
        if (user.isEmpty() || key.any { it.isWhitespace() }) return Outcome.Refused(ENTRY)
        val login = UserKeyLogin.retroAchievements(app)
        val expected = (login.observe() as? CredentialResult.Success)?.value ?: return Outcome.Refused(VAULT)
        val https = AppProviderPauses.client(app)
        return when (withContext(Dispatchers.IO) { checkRetroAchievements(https, user, key) }) {
            is RaResult.Ok -> keep(login, expected, user, key, "RetroAchievements")
            RaResult.WrongKey -> Outcome.Refused(WRONG)
            RaResult.Unavailable -> Outcome.Refused(UNREACHABLE)
        }
    }

    /** As the ScreenScraper sign-in: the account call proves the username and password, then they are kept. */
    private suspend fun screenScraper(user: String, password: String): Outcome {
        if (user.isEmpty()) return Outcome.Refused(ENTRY)
        val login = ScraperLogin(app)
        val expected = (login.observe() as? CredentialResult.Success)?.value ?: return Outcome.Refused(VAULT)
        val result = try {
            LibraryBackgroundWork.run { withContext(Dispatchers.IO) { ScreenScraperClient.account(user, password) } }
        } catch (_: LibraryBackgroundBusyException) { return Outcome.Refused(BUSY) }
        return when (result) {
            is ScraperResult.Ok -> {
                if (login.save(expected, user, password) is CredentialResult.Success) Outcome.Kept("ScreenScraper")
                    .also { AccountArrivals.arrived() }
                else Outcome.Refused(VAULT)
            }
            ScraperResult.WrongLogin -> Outcome.Refused(WRONG)
            else -> Outcome.Refused(UNREACHABLE)
        }
    }

    /** As the Find art with your keys dialog: the source checks the key, then it is kept under its account. */
    private suspend fun keyed(art: KeyedArt, account: String, key: String): Outcome {
        if (!art.validEntry(account, key)) return Outcome.Refused(ENTRY)
        val login = art.login(app)
        val expected = (login.observe() as? CredentialResult.Success)?.value ?: return Outcome.Refused(VAULT)
        val https = AppProviderPauses.client(app)
        val name = app.getString(art.name)
        return when (withContext(Dispatchers.IO) { art.check(https, account, key) }) {
            is RaResult.Ok -> keep(login, expected, account.ifEmpty { name }, key, name)
            RaResult.WrongKey -> Outcome.Refused(WRONG)
            RaResult.Unavailable -> Outcome.Refused(UNREACHABLE)
        }
    }

    private suspend fun keep(login: UserKeyLogin, expected: UserKeyLogin.Observed,
        user: String, key: String, label: String): Outcome {
        return if (login.save(expected, user, key) is CredentialResult.Success) Outcome.Kept(label).also { AccountArrivals.arrived() }
            else Outcome.Refused(VAULT)
    }

    companion object {
        const val RETRO_ACHIEVEMENTS = "retroachievements"
        const val SCREEN_SCRAPER = "screenscraper"
        private val KEYED: Map<String, KeyedArt> = mapOf("steamgriddb" to SteamGridArt, "thegamesdb" to TheGamesDbArt, "igdb" to IgdbArt)
        /** Longer than any of these services' names, passwords and keys; a paste of something else is refused. */
        const val MAX = 512
        const val BAD_REQUEST = "request"
        const val ACCOUNT = "account"
        const val ENTRY = "entry"
        const val WRONG = "wrong"
        const val UNREACHABLE = "unreachable"
        const val BUSY = "busy"
        const val VAULT = "vault"
        const val NAS = "nas"
        const val SIGN_IN = "signin"
        const val NO_SHARE = "noshare"
        const val NO_FOLDER = "nofolder"
        const val NO_ENCRYPTION = "noencryption"
        const val NAS_UNREACHABLE = "nasunreachable"
        const val NOT_LOCAL = "notlocal"
        const val NAS_FULL = "nasfull"
        const val NAS_LIST_UNREADABLE = "naslist"
        const val NAS_DOMAIN_LEFT = "nasdomain"
        const val NAS_KEY_LEFT = "naskeyleft"
        const val NAS_UNCONFIRMED = "nasunconfirmed"
        const val NAS_PENDING = "naspending"

        internal fun classifyFolderAttach(
            scanRunning: Boolean,
            outcome: com.goldenageretro.persistence.LibraryFolderSelectionResult?,
        ): FolderAttachState = when {
            scanRunning -> FolderAttachState.ScanRunning
            outcome is com.goldenageretro.persistence.LibraryFolderSelectionResult.Ready -> FolderAttachState.Added
            outcome is com.goldenageretro.persistence.LibraryFolderSelectionResult.AlreadyAdded ||
                outcome is com.goldenageretro.persistence.LibraryFolderSelectionResult.AlreadyIncluded ->
                FolderAttachState.AlreadyIncluded
            else -> FolderAttachState.Failed
        }

        internal fun cleanRelativeShareFolder(raw: String): String? {
            if (raw.isEmpty()) return ""
            val normalized = raw.replace('\\', '/').trim('/')
            if (normalized.isEmpty()) return ""
            val parts = normalized.split('/')
            if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
            return parts.joinToString("/")
        }
    }
}
