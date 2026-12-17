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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.AppProviderPauses
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.SignInField
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the RetroAchievements page is: idle, checking, the protected store unavailable, or what the service said. */
private sealed interface RaStatus {
    data object Idle : RaStatus
    data object Checking : RaStatus
    data object StoreUnavailable : RaStatus
    data class Answer(val result: RaResult<RaSummary>, val user: String) : RaStatus
}

/** Page-owned nonsecret state; only a newly typed key is held, and only until it is checked and kept. */
private class RaPageState(private val login: UserKeyLogin, private val context: Context, private val scope: CoroutineScope) {
    var observed by mutableStateOf<UserKeyLogin.Observed?>(null)
        private set
    private val entryDraft = AccountEntryDraft()
    val storedUser: String get() = entryDraft.storedName(observed?.user)
    var user: String
        get() = entryDraft.user
        set(value) { entryDraft.user = value }
    var key: String
        get() = entryDraft.secret
        set(value) { entryDraft.secret = value }
    var signedIn by mutableStateOf(false)
        private set
    var status by mutableStateOf<RaStatus>(RaStatus.Idle)
        private set
    private var revision = 0L

    suspend fun load() {
        val request = ++revision
        status = RaStatus.Checking
        val state = login.observe()
        if (request != revision) return
        if (state is CredentialResult.Success) {
            observed = state.value
            entryDraft.restoreName(state.value.user.orEmpty())
            signedIn = state.value.signedIn
            status = if (state.value.problem != null) RaStatus.StoreUnavailable else RaStatus.Idle
            if (entryDraft.canCheckStored(signedIn)) check()
        } else status = RaStatus.StoreUnavailable
    }

    /** Checks the typed username and key, keeping them only when RetroAchievements accepts them; or the kept ones. */
    fun check() {
        if (status == RaStatus.Checking) return
        val expected = observed ?: return
        if (user.isBlank() || (key.isEmpty() && !signedIn)) return
        val request = ++revision
        status = RaStatus.Checking
        val name = user.trim(); val typed = key.trim()
        val answerUser = entryDraft.requestedName(expected.user, typed.isEmpty())
        val entryTicket = entryDraft.captureEntry()
        scope.launch {
            val https = AppProviderPauses.client(context)
            val result = if (typed.isEmpty()) when (val used = login.use(expected) { saved ->
                withContext(Dispatchers.IO) { RetroAchievementsClient.summary(https, saved.user, saved.key) }
            }) {
                is CredentialResult.Success -> used.value
                else -> { if (request == revision) status = RaStatus.StoreUnavailable; return@launch }
            } else withContext(Dispatchers.IO) { RetroAchievementsClient.summary(https, name, typed) }
            if (request != revision) return@launch
            if (typed.isNotEmpty() && result is RaResult.Ok) {
                val saved = login.save(expected, name, typed)
                if (request != revision) return@launch
                if (saved !is CredentialResult.Success) {
                    status = RaStatus.StoreUnavailable; return@launch
                }
                entryDraft.acceptedEntry(entryTicket)
                val state = login.observe()
                if (request != revision) return@launch
                if (state is CredentialResult.Success) { observed = state.value; signedIn = state.value.signedIn }
            }
            status = RaStatus.Answer(result, answerUser)
        }
    }

    fun signOut() {
        val expected = observed ?: return
        val request = ++revision
        status = RaStatus.Checking
        val entryTicket = entryDraft.captureEntry()
        scope.launch {
            val result = login.forget(expected)
            val state = login.observe()
            if (request != revision) return@launch
            if (state is CredentialResult.Success) { observed = state.value; signedIn = state.value.signedIn }
            if (result is CredentialResult.Success) { entryDraft.forgottenEntry(entryTicket); status = RaStatus.Idle }
            else status = RaStatus.StoreUnavailable
        }
    }
}

/**
 * RetroAchievements in Settings (IMP-26.06): the person's own username and web API key on the left, their points and
 * recently played games on the right. Optional and read only; the key is typed into a hidden field, checked against
 * RetroAchievements, and kept only encrypted on this device when it is accepted (INV-49, INV-113, INV-199).
 */
@Composable
internal fun RetroAchievementsPage(theme: Theme) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val state = remember { RaPageState(UserKeyLogin.retroAchievements(context), context, scope) }
    // Read again when an account arrives from the computer's page (INV-799).
    val arrived by com.goldenageretro.launcher.transfer.AccountArrivals.revision.collectAsState()
    LaunchedEffect(state, arrived) { state.load() }
    AccountPageLayout(theme, stringResource(R.string.ra_title), stringResource(R.string.ra_details),
        entry = AccountEntry875(information = {
            Copy(stringResource(R.string.ra_message), theme, MetricRole.CAPTION, ColorRole.MUTED)
        }, fields = {
            SignInField(theme, stringResource(R.string.ra_user), state.user, secret = false) { state.user = it }
            SignInField(theme, stringResource(if (state.signedIn) R.string.ra_key_kept else R.string.ra_key), state.key,
                secret = true) { state.key = it }
        }), actions = {
            Action(stringResource(if (state.signedIn) R.string.scraper_check else R.string.scraper_sign_in),
                theme, primary = true) { state.check() }
            if (state.signedIn) Action(stringResource(R.string.scraper_sign_out), theme) { state.signOut() }
        }, details = { RaDetails(theme, state) })
}

@Composable
private fun ColumnScope.RaDetails(theme: Theme, state: RaPageState) {
    when (val status = state.status) {
        RaStatus.Idle -> Copy(stringResource(if (state.signedIn) R.string.ra_signed_in else R.string.ra_signed_out, state.storedUser),
            theme, color = if (state.signedIn) ColorRole.ACCENT else ColorRole.MUTED)
        RaStatus.Checking -> Copy(stringResource(R.string.scraper_checking), theme, color = ColorRole.MUTED)
        RaStatus.StoreUnavailable -> Copy(stringResource(R.string.scraper_credentials_unavailable), theme, color = ColorRole.ACCENT)
        is RaStatus.Answer -> when (val result = status.result) {
            is RaResult.Ok -> {
                Copy(stringResource(R.string.ra_connected, status.user), theme, color = ColorRole.ACCENT)
                result.value.points?.let { Copy(stringResource(R.string.ra_points, it), theme, MetricRole.CAPTION) }
                if (result.value.recent.isEmpty()) Copy(stringResource(R.string.ra_no_recent), theme, MetricRole.CAPTION, ColorRole.MUTED)
                result.value.recent.forEach { game -> Copy(raLine(game), theme, MetricRole.CAPTION, maxLines = 2) }
            }
            RaResult.WrongKey -> Copy(stringResource(R.string.ra_wrong_key), theme, color = ColorRole.ACCENT)
            RaResult.Unavailable -> Copy(stringResource(R.string.ra_unavailable), theme, color = ColorRole.ACCENT)
        }
    }
}

/** One recently played game: its title and console, with its progress when RetroAchievements gave it. */
@Composable
internal fun raLine(game: RaRecentGame): String =
    if (game.achieved != null && game.total != null && game.total > 0)
        stringResource(R.string.ra_recent_progress, game.title, game.console, game.achieved, game.total)
    else stringResource(R.string.ra_recent, game.title, game.console)

/** What asking for one game's achievements found. */
internal sealed interface RaGameOutcome {
    data class Progress(val achieved: Int, val total: Int) : RaGameOutcome
    data object NotSignedIn : RaGameOutcome
    data object NoSystem : RaGameOutcome
    data object NotFound : RaGameOutcome
    data object WrongKey : RaGameOutcome
    data object Unavailable : RaGameOutcome
}

/**
 * One game's achievement progress (IMP-26.06): the console's game list from RetroAchievements, matched by the file's
 * hash in RetroAchievements' own form (RaHash, INV-802), or by title when there is none; then the person's progress in
 * the match. The game file is only read. Blocking network: call it off the main thread.
 */
internal object RaGameLookup {
    suspend fun progress(context: Context, gameId: String, platformId: String?, title: String): RaGameOutcome {
        val login = UserKeyLogin.retroAchievements(context)
        val observed = (login.observe() as? CredentialResult.Success)?.value ?: return RaGameOutcome.Unavailable
        if (!observed.signedIn) return RaGameOutcome.NotSignedIn
        val console = RetroAchievementsClient.console(platformId) ?: return RaGameOutcome.NoSystem
        // The whole file's cached MD5 where that is the hash; otherwise RetroAchievements' own form of it (INV-802).
        val md5 = withContext(Dispatchers.IO) {
            if (RetroAchievementsClient.hashesWholeFile(console)) OneGameScrape(context).fingerprint(gameId)?.md5
            else OneGameScrape(context).raHash(gameId, console)
        }
        val https = AppProviderPauses.client(context)
        val used = login.use(observed) { saved ->
            withContext(Dispatchers.IO) {
                when (val games = RetroAchievementsClient.games(https, saved.key, console)) {
                    is RaResult.Ok -> games.value.match(md5, title)?.let { id ->
                        when (val progress = RetroAchievementsClient.progress(https, saved.user, saved.key, id)) {
                            is RaResult.Ok -> RaGameOutcome.Progress(progress.value.achieved, progress.value.total)
                            RaResult.WrongKey -> RaGameOutcome.WrongKey
                            RaResult.Unavailable -> RaGameOutcome.Unavailable
                        }
                    } ?: RaGameOutcome.NotFound
                    RaResult.WrongKey -> RaGameOutcome.WrongKey
                    RaResult.Unavailable -> RaGameOutcome.Unavailable
                }
            }
        }
        return (used as? CredentialResult.Success)?.value ?: RaGameOutcome.Unavailable
    }

    /** The person's recently played games for the Library panel, or nothing when not signed in or unreachable. */
    suspend fun recent(context: Context): List<RaRecentGame> {
        val login = UserKeyLogin.retroAchievements(context)
        val observed = (login.observe() as? CredentialResult.Success)?.value ?: return emptyList()
        if (!observed.signedIn) return emptyList()
        val https = AppProviderPauses.client(context)
        val used = login.use(observed) { saved ->
            withContext(Dispatchers.IO) { RetroAchievementsClient.summary(https, saved.user, saved.key) }
        }
        return ((used as? CredentialResult.Success)?.value as? RaResult.Ok)?.value?.recent.orEmpty()
    }
}
