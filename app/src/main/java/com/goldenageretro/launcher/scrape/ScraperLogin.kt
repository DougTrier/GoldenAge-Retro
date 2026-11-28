/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.persistence.ProviderAuthentication
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderNetworkScope
import com.goldenageretro.security.CredentialFailure
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.security.ProviderCredentialSnapshot
import com.goldenageretro.security.ProviderCredentials
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Artwork menus expose ScreenScraper only after a local, readable sign-in is observed. */
@Composable
internal fun rememberScreenScraperArtworkReady(active: Boolean = true): Boolean {
    if (!active || !ScreenScraperCredentials.available) return false
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    val change by ScraperLogin.artworkChanges.collectAsState()
    val ready = remember(context, state, change) { mutableStateOf(false) }
    LaunchedEffect(context, state, change) {
        ready.value = state.isAtLeast(Lifecycle.State.RESUMED) && ScraperLogin(context).artworkAccount() != null
    }
    return ready.value
}

/** Vault-owned login. Legacy ciphertext is migration input only; errors never mean signed out. */
internal class ScraperLogin(context: Context, legacyAlias: String = LegacyScraperLogin.ALIAS) {
    private val context = context.applicationContext
    private val legacy = LegacyScraperLogin(this.context, legacyAlias)

    /** Used only inside a structured request callback; diagnostics never name either value. */
    class Saved(val user: String, val password: String) { override fun toString() = "ScraperLogin" }

    /** Nonsecret frozen state retains the snapshot needed to sign out even after a legacy error. */
    class Observed internal constructor(internal val owner: ProviderCredentials,
        internal val snapshot: ProviderCredentialSnapshot, val user: String?, val problem: CredentialFailure?) {
        val signedIn: Boolean get() = snapshot.hasCredential && problem == null
        /** Nonsecret frozen comparison metadata; use(expected) still owns actual credential access. */
        val credentialBinding: String get() = snapshot.observationFingerprint
        val credentialRevision: Long get() = snapshot.revision
        override fun toString() = "ScraperLoginObservation"
    }

    /** Opens/reconciles on IO, migrating only proven never-configured state. No external request. */
    suspend fun observe(): CredentialResult<Observed> = guarded {
        when (val opened = ProviderCredentials.open(context)) {
            is CredentialResult.Success -> observe(opened.value)
            is CredentialResult.Failure -> opened
            CredentialResult.Absent -> CredentialResult.Failure(CredentialFailure.RecoveryRequired)
        }
    }

    suspend fun artworkAccount(): Observed? {
        if (!ScreenScraperCredentials.available) return null
        return (observe() as? CredentialResult.Success)?.value?.takeIf { it.signedIn }
    }

    private suspend fun observe(owner: ProviderCredentials): CredentialResult<Observed> {
        val initial = owner.observe(PROVIDER)
        if (initial !is CredentialResult.Success) return failure(initial)
        val migrated = migrate(owner, initial.value)
        if (migrated !is CredentialResult.Success) return problem(owner, initial.value, migrated)
        val snapshot = migrated.value
        if (snapshot.revision > 0L) {
            val cleanup = guarded {
                if (legacy.cleanupNeeded()) legacy.remove()
                CredentialResult.Success(Unit)
            }
            if (cleanup !is CredentialResult.Success) return problem(owner, snapshot, cleanup)
        }
        if (snapshot.pending) return problem(owner, snapshot, CredentialResult.Failure(CredentialFailure.RecoveryRequired))
        return when (val user = owner.use(snapshot, scope()) { LoginPayload.decode(it)?.user }) {
            is CredentialResult.Success -> if (user.value == null)
                problem(owner, snapshot, CredentialResult.Failure(CredentialFailure.ReauthenticationRequired))
                else CredentialResult.Success(Observed(owner, snapshot, user.value, null))
            CredentialResult.Absent -> CredentialResult.Success(Observed(owner, snapshot, null, null))
            is CredentialResult.Failure -> problem(owner, snapshot, user)
        }
    }

    private suspend fun migrate(owner: ProviderCredentials,
        snapshot: ProviderCredentialSnapshot): CredentialResult<ProviderCredentialSnapshot> {
        if (snapshot.revision != 0L) return CredentialResult.Success(snapshot)
        return when (val source = legacy.read()) {
            is CredentialResult.Success -> source.value.use { input ->
                val result = owner.migrate(configuration(true), snapshot, input.plain, input.operation)
                if (result !is CredentialResult.Success) return failure(result)
                // The core verifies scope and bytes by a lease before durable acknowledgment.
                val refreshed = owner.observe(PROVIDER)
                if (refreshed is CredentialResult.Success) {
                    val cleanup = guarded { legacy.remove(input.sealed); CredentialResult.Success(Unit) }
                    if (cleanup !is CredentialResult.Success) return failure(cleanup)
                }
                refreshed
            }
            is CredentialResult.Failure -> source
            CredentialResult.Absent -> CredentialResult.Success(snapshot)
        }
    }

    /** Caller freezes [expected] before checking this new login with the provider. */
    suspend fun save(expected: Observed, user: String, password: String): CredentialResult<Unit> = guarded {
        val bytes = LoginPayload.encode(user, password) ?: return@guarded CredentialResult.Failure(CredentialFailure.Invalid)
        try {
            val result = expected.owner.put(configuration(true), expected.snapshot, bytes)
            if (result is CredentialResult.Success) { ScreenScraperRequests.clear(); legacy.remove() }
            result
        } finally {
            bytes.fill(0)
            artworkChange.value = Any()
        }
    }

    /** Revokes/records the exact choice before removing only this login's old file/key. */
    suspend fun forget(expected: Observed): CredentialResult<Unit> = guarded {
        try {
            val result = expected.owner.forget(expected.snapshot, configuration(false))
            if (result is CredentialResult.Success) { ScreenScraperRequests.clear(); legacy.remove() }
            result
        } finally {
            artworkChange.value = Any()
        }
    }

    /**
     * The person's explicit Reset sign-in. Repairs the protected store only if it cannot be used —
     * the damaged one is kept, untouched — then signs out of a remembered login that still cannot be
     * read, so the account can be entered again. A login that reads correctly is kept. A refusal is
     * returned as it is and never means signed out; the library and settings are not touched.
     */
    suspend fun reset(): CredentialResult<Observed> = guarded {
        when (val recovered = ProviderCredentials.recover(context)) {
            is CredentialResult.Success -> {
                val state = observe(recovered.value)
                val unusable = (state as? CredentialResult.Success)?.value?.takeIf { it.problem != null }
                if (unusable == null || forget(unusable) !is CredentialResult.Success) state
                else observe(recovered.value)
            }
            is CredentialResult.Failure -> recovered
            CredentialResult.Absent -> CredentialResult.Failure(CredentialFailure.RecoveryRequired)
        }
    }

    /** Password strings stay in the structured callback, rather than cached between requests. */
    suspend fun <T> use(expected: Observed, action: suspend (Saved) -> T): CredentialResult<T> {
        expected.problem?.let { return CredentialResult.Failure(it) }
        return expected.owner.use(expected.snapshot, scope()) { bytes ->
            val saved = LoginPayload.decode(bytes) ?: throw LoginUnavailable()
            action(saved)
        }
    }

    /** Only proven never-configured absence permits anonymous use; retained sign-out and failures refuse. */
    suspend fun <T> request(action: suspend (Saved?) -> ScraperResult<T>): ScraperResult<T> = withContext(Dispatchers.IO) {
        try {
            when (val state = observe()) {
                is CredentialResult.Success -> when (val result = use(state.value) { action(it) }) {
                    is CredentialResult.Success -> result.value
                    // A retained row is deliberate configuration/sign-out history (INV-159), not first use.
                    CredentialResult.Absent -> if (state.value.snapshot.revision == 0L) action(null)
                        else ScraperResult.CredentialsUnavailable
                    is CredentialResult.Failure -> ScraperResult.CredentialsUnavailable
                }
                else -> ScraperResult.CredentialsUnavailable
            }
        } catch (_: LoginUnavailable) { ScraperResult.CredentialsUnavailable }
    }

    /**
     * A batch retains this observation; replacement/revocation refuses instead of selecting a different account.
     * A busy vault (every one of its eight secret uses taken, by the run's workers and the screens that show the
     * account) is waited out with a short backoff, a few times, before it counts as unavailable: Busy is refused before
     * any secret is used, so the request is never sent twice, and a changed or revoked sign-in still stops at once
     * (INV-780; Doug, 2026-11-04: "it did it twice on me ... Nothing changed as the same log in works").
     */
    suspend fun <T> request(expected: Observed, action: suspend (Saved?) -> ScraperResult<T>): ScraperResult<T> =
        withContext(Dispatchers.IO) {
            try {
                var waits = 0
                var answer: ScraperResult<T>? = null
                while (answer == null) {
                    answer = when (val result = use(expected) { action(it) }) {
                        is CredentialResult.Success -> result.value
                        CredentialResult.Absent -> if (expected.snapshot.revision == 0L) action(null)
                            else ScraperResult.CredentialsUnavailable
                        is CredentialResult.Failure -> if (result.reason != CredentialFailure.Busy || waits >= BUSY_WAITS) {
                            ScraperResult.CredentialsUnavailable
                        } else {
                            kotlinx.coroutines.delay(BUSY_FIRST_WAIT_MS shl waits++)
                            null
                        }
                    }
                }
                answer
            } catch (_: LoginUnavailable) { ScraperResult.CredentialsUnavailable }
        }

    suspend fun account(): ScraperResult<ScraperAccount> = request { saved ->
        if (saved == null) ScraperResult.WrongLogin else ScreenScraperClient.account(saved.user, saved.password)
    }

    private suspend fun <T> guarded(action: suspend () -> CredentialResult<T>): CredentialResult<T> =
        withContext(Dispatchers.IO) {
            try { action() }
            catch (_: IOException) { CredentialResult.Failure(CredentialFailure.OutcomeUnknown) }
            catch (_: android.system.ErrnoException) { CredentialResult.Failure(CredentialFailure.OutcomeUnknown) }
            catch (_: GeneralSecurityException) { CredentialResult.Failure(CredentialFailure.ReauthenticationRequired) }
            catch (_: SecurityException) { CredentialResult.Failure(CredentialFailure.TemporarilyUnavailable) }
            catch (_: android.database.sqlite.SQLiteException) { CredentialResult.Failure(CredentialFailure.OutcomeUnknown) }
        }

    private fun <T> failure(result: CredentialResult<*>): CredentialResult<T> = when (result) {
        is CredentialResult.Failure -> result
        else -> CredentialResult.Failure(CredentialFailure.RecoveryRequired)
    }
    private fun problem(owner: ProviderCredentials, snapshot: ProviderCredentialSnapshot,
        result: CredentialResult<*>): CredentialResult<Observed> = CredentialResult.Success(Observed(owner, snapshot, null,
        (result as? CredentialResult.Failure)?.reason ?: CredentialFailure.RecoveryRequired))

    companion object {
        /** How many times a busy vault is waited out, first after [BUSY_FIRST_WAIT_MS], doubling (about 6 s in all). */
        const val BUSY_WAITS = 6
        const val BUSY_FIRST_WAIT_MS = 100L
        private val artworkChange = MutableStateFlow(Any())
        val artworkChanges = artworkChange.asStateFlow()
        private val PROVIDER = UUID.fromString("e68c570c-302f-418c-b30a-26c54b9d327f")
        private fun configuration(enabled: Boolean) = checkNotNull(ProviderConnection.create(PROVIDER, "ScreenScraper",
            enabled, "https://api.screenscraper.fr", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Basic))
        private fun scope() = checkNotNull(configuration(true).credentialScope())
    }
}

private class LoginUnavailable : Exception()

/** Strict bounded legacy-compatible grammar; malformed text never gets replacement characters. */
internal object LoginPayload {
    const val MAX = 57_319
    fun encode(user: String, password: String): ByteArray? {
        if (user.length > MAX || password.length > MAX || user.length + password.length >= MAX ||
            user.isBlank() || password.isEmpty() ||
            '\u0000' in user || '\u0000' in password) return null
        return try {
            val buffer = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap("$user\u0000$password"))
            try {
                if (buffer.remaining() > MAX) null else ByteArray(buffer.remaining()).also { buffer.get(it) }
            } finally { if (buffer.hasArray()) buffer.array().fill(0) }
        } catch (_: CharacterCodingException) { null }
    }
    fun decode(bytes: ByteArray): ScraperLogin.Saved? {
        if (bytes.size !in 3..MAX) return null
        return try {
            val chars = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
            val text = try { chars.toString() } finally { if (chars.hasArray()) chars.array().fill('\u0000') }
            val split = text.indexOf('\u0000')
            if (split <= 0 || split != text.lastIndexOf('\u0000') || split == text.lastIndex || text.take(split).isBlank()) null
                else ScraperLogin.Saved(text.substring(0, split), text.substring(split + 1))
        } catch (_: CharacterCodingException) { null }
    }
}
