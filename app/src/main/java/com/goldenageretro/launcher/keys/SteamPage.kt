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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Steam page last heard. */
private enum class SteamStatus {
    Idle, Checking, StoreUnavailable, WrongKey, Unavailable, Private, BadEntry, KeyRequiredForNewId, Listed, NotKept, NotCleared,
}

/**
 * Resolution of a Steam Refresh/Sign-in action against the edited fields and saved account (INV-EX-09).
 * Prevents silently querying saved account A while the Steam ID field shows edited account B.
 */
internal sealed interface SteamRefreshPlan {
    data object BadEntry : SteamRefreshPlan
    data class KeyRequiredForDifferentId(val savedId: String) : SteamRefreshPlan
    data class RefreshSaved(val savedId: String) : SteamRefreshPlan
    data class QueryTyped(val steamId: String, val key: String) : SteamRefreshPlan
}

internal fun planSteamRefresh(
    signedIn: Boolean,
    storedId: String?,
    enteredId: String,
    enteredKey: String,
): SteamRefreshPlan {
    val id = enteredId.trim()
    val typed = enteredKey.trim()
    val saved = storedId?.trim().orEmpty()
    if (!SteamClient.validId(id)) return SteamRefreshPlan.BadEntry
    if (typed.isNotEmpty()) {
        return if (SteamClient.validKey(typed)) SteamRefreshPlan.QueryTyped(id, typed)
        else SteamRefreshPlan.BadEntry
    }
    if (!signedIn || saved.isEmpty()) return SteamRefreshPlan.BadEntry
    if (id != saved) return SteamRefreshPlan.KeyRequiredForDifferentId(saved)
    return SteamRefreshPlan.RefreshSaved(saved)
}

/** Page-owned nonsecret state; only a newly typed key is held, and only until it is checked and kept. */
private class SteamPageState(private val login: UserKeyLogin, private val cache: SteamGamesCache, private val context: Context,
    private val scope: CoroutineScope) {
    var observed by mutableStateOf<UserKeyLogin.Observed?>(null)
        private set
    private val entryDraft = AccountEntryDraft()
    val storedUser: String get() = entryDraft.storedName(observed?.user)
    var steamId: String
        get() = entryDraft.user
        set(value) { entryDraft.user = value }
    var key: String
        get() = entryDraft.secret
        set(value) { entryDraft.secret = value }
    var signedIn by mutableStateOf(false)
        private set
    var status by mutableStateOf(SteamStatus.Idle)
        private set
    var games by mutableStateOf<List<SteamGame>>(emptyList())
        private set
    var listedAccount by mutableStateOf("")
        private set
    var started by mutableStateOf<SteamStart?>(null)
    private var revision = 0L

    suspend fun load() {
        val request = ++revision
        status = SteamStatus.Checking
        val kept = withContext(Dispatchers.IO) { cache.readKept() }
        if (request != revision) return
        val state = login.observe()
        if (request != revision) return
        // Only the signed-in account's own list is shown (18-07): a list kept for another account, or for one signed
        // out, is not.
        games = kept.forAccount((state as? CredentialResult.Success)?.value?.takeIf { it.signedIn }?.user)
        if (state is CredentialResult.Success) {
            observed = state.value
            entryDraft.restoreName(state.value.user.orEmpty())
            signedIn = state.value.signedIn
            status = if (state.value.problem != null) SteamStatus.StoreUnavailable else SteamStatus.Idle
        } else status = SteamStatus.StoreUnavailable
    }

    /** Lists the owned games with the typed ID and key, keeping them only when Steam accepts them; or with the kept ones. */
    fun refresh() {
        if (status == SteamStatus.Checking) return
        val expected = observed ?: return
        val plan = planSteamRefresh(signedIn, expected.user, steamId, key)
        when (plan) {
            SteamRefreshPlan.BadEntry -> { status = SteamStatus.BadEntry; return }
            is SteamRefreshPlan.KeyRequiredForDifferentId -> { status = SteamStatus.KeyRequiredForNewId; return }
            is SteamRefreshPlan.RefreshSaved, is SteamRefreshPlan.QueryTyped -> Unit
        }
        val request = ++revision
        status = SteamStatus.Checking
        val entryTicket = entryDraft.captureEntry()
        scope.launch {
            val https = AppProviderPauses.client(context)
            val result = when (plan) {
                is SteamRefreshPlan.RefreshSaved -> when (val used = login.use(expected) { saved ->
                    withContext(Dispatchers.IO) { SteamClient.owned(https, saved.user, saved.key) }
                }) {
                    is CredentialResult.Success -> used.value
                    else -> { if (request == revision) status = SteamStatus.StoreUnavailable; return@launch }
                }
                is SteamRefreshPlan.QueryTyped -> withContext(Dispatchers.IO) { SteamClient.owned(https, plan.steamId, plan.key) }
                SteamRefreshPlan.BadEntry, is SteamRefreshPlan.KeyRequiredForDifferentId -> return@launch
            }
            if (request != revision) return@launch
            if (plan is SteamRefreshPlan.QueryTyped && result is RaResult.Ok) {
                // A refused sign-in keeps the previous account's offline games. The cache checks its owner on read,
                // including after a process stop between the saved sign-in and the replacement list.
                val saved = login.save(expected, plan.steamId, plan.key)
                if (request != revision) return@launch
                if (saved !is CredentialResult.Success) { status = SteamStatus.StoreUnavailable; return@launch }
                entryDraft.acceptedEntry(entryTicket)
                val state = login.observe()
                if (request != revision) return@launch
                if (state is CredentialResult.Success) { observed = state.value; signedIn = state.value.signedIn }
            }
            val queriedAccount = when (plan) {
                is SteamRefreshPlan.RefreshSaved -> plan.savedId
                is SteamRefreshPlan.QueryTyped -> plan.steamId
                SteamRefreshPlan.BadEntry, is SteamRefreshPlan.KeyRequiredForDifferentId -> ""
            }
            publishResult(request, result, queriedAccount)
        }
    }

    private suspend fun publishResult(request: Long, result: RaResult<List<SteamGame>?>, account: String) {
        if (request != revision) return
        val nextStatus = when (result) {
            is RaResult.Ok -> result.value?.let { owned ->
                games = owned
                listedAccount = account
                val kept = withContext(Dispatchers.IO) { cache.save(owned, account) }
                if (kept) SteamStatus.Listed else SteamStatus.NotKept
            } ?: run {
                // A private profile has no list to show: none is kept for it, and no other account's stays (18-07).
                games = emptyList()
                listedAccount = account
                val kept = withContext(Dispatchers.IO) { cache.save(emptyList(), account) }
                if (kept) SteamStatus.Private else SteamStatus.NotKept
            }
            RaResult.WrongKey -> SteamStatus.WrongKey
            RaResult.Unavailable -> SteamStatus.Unavailable
        }
        if (request == revision) status = nextStatus
    }

    fun signOut() {
        val expected = observed ?: return
        val request = ++revision
        status = SteamStatus.Checking
        val entryTicket = entryDraft.captureEntry()
        scope.launch {
            // The games list goes first and the key only once it is gone: a stop between them leaves the account
            // signed in with no list, which its next refresh lists again, never a list kept for no account.
            val previous = withContext(Dispatchers.IO) { cache.clearForSignOut(expected.user) }
            if (previous == null) {
                if (request == revision) status = SteamStatus.NotCleared
                return@launch
            }
            val result = login.forget(expected)
            // A refresh that was saving its list as Sign out began may have written it back: cleared again.
            if (result is CredentialResult.Success) withContext(Dispatchers.IO) { cache.clearForSignOut(expected.user) }
            val state = login.observe()
            if (request != revision) return@launch
            if (state is CredentialResult.Success) { observed = state.value; signedIn = state.value.signedIn }
            val remaining = (state as? CredentialResult.Success)?.value?.takeIf { it.signedIn }?.user
            val keptGames = withContext(Dispatchers.IO) {
                if (result !is CredentialResult.Success && remaining != null && remaining == expected.user) {
                    cache.restoreAfterRefusal(previous, remaining)
                }
                cache.read(remaining)
            }
            if (request != revision) return@launch
            games = keptGames
            if (result is CredentialResult.Success) {
                entryDraft.forgottenEntry(entryTicket); status = SteamStatus.Idle
            } else status = SteamStatus.StoreUnavailable
        }
    }
}

/**
 * PC and Steam in Settings (IMP-26.05): the person's own Steam ID and Steam Web API key on the left, the games they own
 * on the right, most played first. A game starts through an installed app: a Steam link where one is handled, otherwise
 * Steam Link. Optional and read only; the key is typed into a hidden field and kept only encrypted on this device once
 * Steam accepts it (INV-49, INV-113, INV-199). The list is kept on this device so it shows without the network.
 */
@Composable
internal fun SteamPage(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val state = remember { SteamPageState(UserKeyLogin.steam(context), SteamGamesCache(context), context, scope) }
    LaunchedEffect(state) { state.load() }
    AccountPageLayout(theme, stringResource(R.string.steam_title), stringResource(R.string.steam_games),
        entry = AccountEntry875(information = {
            Copy(stringResource(R.string.steam_message), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }, fields = {
            SignInField(theme, stringResource(R.string.steam_id), state.steamId, secret = false) { state.steamId = it }
            SignInField(theme, stringResource(if (state.signedIn) R.string.steam_key_kept else R.string.steam_key), state.key,
                secret = true) { state.key = it }
        }, feedback = {
            Copy(statusLine(state), theme, MetricRole.CAPTION,
                if (state.status == SteamStatus.Listed || state.status == SteamStatus.Idle) ColorRole.MUTED else ColorRole.ACCENT)
        }), actions = {
            Action(stringResource(if (state.signedIn) R.string.steam_refresh else R.string.scraper_sign_in),
                theme, primary = true) { state.refresh() }
            if (state.signedIn) Action(stringResource(R.string.scraper_sign_out), theme) { state.signOut() }
        }, details = {
            state.started?.let { Copy(stringResource(when (it) {
                SteamStart.Sent -> R.string.steam_started
                SteamStart.OpenedSteamLink -> R.string.steam_opened_link
                SteamStart.NoSteamApp -> R.string.steam_no_app
            }), theme, MetricRole.CAPTION, ColorRole.ACCENT) }
            if (state.games.isEmpty()) Copy(stringResource(R.string.steam_no_games), theme, MetricRole.CAPTION, ColorRole.MUTED)
            state.games.take(SHOWN).forEach { game ->
                Action(if (game.minutes > 0)
                    stringResource(R.string.steam_game_played, game.name, game.minutes / MINUTES_PER_HOUR) else game.name,
                    theme, Modifier.fillMaxWidth()) { state.started = SteamLauncher.start(context, game.appId) }
            }
        })
}

@Composable
private fun statusLine(state: SteamPageState): String = when (state.status) {
    SteamStatus.Idle -> if (state.signedIn) stringResource(R.string.steam_signed_in, state.storedUser) else stringResource(R.string.steam_signed_out)
    SteamStatus.Checking -> stringResource(R.string.scraper_checking)
    SteamStatus.StoreUnavailable -> stringResource(R.string.scraper_credentials_unavailable)
    SteamStatus.WrongKey -> stringResource(R.string.steam_wrong_key)
    SteamStatus.Unavailable -> stringResource(R.string.steam_unavailable)
    SteamStatus.Private -> stringResource(R.string.steam_private)
    SteamStatus.BadEntry -> stringResource(R.string.steam_bad_entry)
    SteamStatus.KeyRequiredForNewId -> stringResource(R.string.steam_key_required_for_new_id, state.storedUser)
    SteamStatus.Listed -> stringResource(R.string.steam_listed, state.listedAccount.ifEmpty { state.storedUser }, state.games.size)
    SteamStatus.NotKept -> stringResource(R.string.steam_not_kept, state.listedAccount.ifEmpty { state.storedUser }, state.games.size)
    SteamStatus.NotCleared -> stringResource(R.string.steam_not_cleared)
}

/** The most played games shown as rows; a library of thousands stays responsive on the Odin. */
private const val SHOWN = 300

/** Steam reports playtime in minutes; the existing game row displays whole hours. */
private const val MINUTES_PER_HOUR = 60
