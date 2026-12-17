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
import com.goldenageretro.launcher.scrape.LoginPayload
import com.goldenageretro.persistence.ProviderAuthentication
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderNetworkScope
import com.goldenageretro.security.CredentialFailure
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.security.ProviderCredentialSnapshot
import com.goldenageretro.security.ProviderCredentials
import com.goldenageretro.persistence.CredentialIo
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.UUID

/**
 * A user-supplied account name and key kept in the protected vault (INV-49, INV-113): the same owner, journal and
 * leases as the ScreenScraper login, without its legacy migration. The app is free, so a service the person wants
 * (RetroAchievements, Steam) is reached with their own key; the key never leaves the structured [use] callback, is never
 * logged, and an error never means "signed out".
 */
internal class UserKeyLogin(context: Context, private val provider: UUID, private val name: String,
    private val origin: String, private val privateLan: Boolean = false) {
    private val context = context.applicationContext

    /** The account name and key, only inside [use]'s callback. */
    class Saved(val user: String, val key: String) { override fun toString() = "UserKeyLogin" }

    /** Nonsecret frozen state; [user] is the saved account name when there is one. */
    class Observed internal constructor(internal val owner: ProviderCredentials,
        internal val snapshot: ProviderCredentialSnapshot, val user: String?, val problem: CredentialFailure?) {
        val signedIn: Boolean get() = snapshot.hasCredential && problem == null && user != null
        override fun toString() = "UserKeyObservation"
    }

    suspend fun observe(): CredentialResult<Observed> = guarded {
        when (val opened = ProviderCredentials.open(context)) {
            is CredentialResult.Success -> {
                val owner = opened.value
                when (val snapshot = owner.observe(provider)) {
                    is CredentialResult.Success -> {
                        if (snapshot.value.pending) {
                            CredentialResult.Success(Observed(owner, snapshot.value, null, CredentialFailure.RecoveryRequired))
                        } else when (val user = owner.use(snapshot.value, scope()) { LoginPayload.decode(it)?.user }) {
                            is CredentialResult.Success -> CredentialResult.Success(Observed(owner, snapshot.value, user.value,
                                if (user.value == null) CredentialFailure.ReauthenticationRequired else null))
                            CredentialResult.Absent -> CredentialResult.Success(Observed(owner, snapshot.value, null, null))
                            is CredentialResult.Failure -> CredentialResult.Success(Observed(owner, snapshot.value, null, user.reason))
                        }
                    }
                    is CredentialResult.Failure -> snapshot
                    CredentialResult.Absent -> CredentialResult.Failure(CredentialFailure.RecoveryRequired)
                }
            }
            is CredentialResult.Failure -> opened
            CredentialResult.Absent -> CredentialResult.Failure(CredentialFailure.RecoveryRequired)
        }
    }

    /**
     * Keeps [user] and [key]; [exactKey] keeps the key exactly as typed (a network share's password, whose spaces are
     * its own), where an API key pasted with spaces around it is trimmed.
     */
    suspend fun save(expected: Observed, user: String, key: String, exactKey: Boolean = false): CredentialResult<Unit> =
        guarded {
        val bytes = LoginPayload.encode(user.trim(), if (exactKey) key else key.trim())
            ?: return@guarded CredentialResult.Failure(CredentialFailure.Invalid)
        try { expected.owner.put(configuration(true), expected.snapshot, bytes) } finally { bytes.fill(0) }
    }

    suspend fun forget(expected: Observed): CredentialResult<Unit> = guarded {
        expected.owner.forget(expected.snapshot, configuration(false))
    }

    /** Runs [action] with the saved account; Absent when none is saved, a failure when it cannot be read. */
    suspend fun <T> use(expected: Observed, action: suspend (Saved) -> T): CredentialResult<T> {
        expected.problem?.let { return CredentialResult.Failure(it) }
        return guarded {
            expected.owner.use(expected.snapshot, scope()) { bytes ->
                val saved = LoginPayload.decode(bytes) ?: throw IOException("unreadable key")
                action(Saved(saved.user, saved.password))
            }
        }
    }

    // A network share's sign-in (IMP-31.05) is bound to its own server on the person's network, as a basic sign-in.
    private fun configuration(enabled: Boolean) = checkNotNull(if (privateLan) ProviderConnection.create(provider, name, enabled,
        origin, ProviderNetworkScope.ExplicitPrivateLan, ProviderAuthentication.Basic)
        else ProviderConnection.create(provider, name, enabled, origin, ProviderNetworkScope.PublicInternet,
            ProviderAuthentication.HeaderToken, "x-user-key"))

    private fun scope() = checkNotNull(configuration(true).credentialScope())

    /**
     * [action] off the main thread, its errors as failures. The protected store refuses a second caller with Busy rather
     * than waiting, and a Busy refusal changes nothing, so it is tried again a few times before it is reported (INV-803):
     * two Settings tiles read together had one fail as "could not be read" on the Thor.
     */
    private suspend fun <T> guarded(action: suspend () -> CredentialResult<T>): CredentialResult<T> =
        BusyRetry.run(BUSY_TRIES, BUSY_PAUSE_MS) { once(action) }

    private suspend fun <T> once(action: suspend () -> CredentialResult<T>): CredentialResult<T> =
        withContext(CredentialIo) {
            try { action() }
            catch (_: IOException) { CredentialResult.Failure(CredentialFailure.OutcomeUnknown) }
            catch (_: android.system.ErrnoException) { CredentialResult.Failure(CredentialFailure.OutcomeUnknown) }
            catch (_: GeneralSecurityException) { CredentialResult.Failure(CredentialFailure.ReauthenticationRequired) }
            catch (_: SecurityException) { CredentialResult.Failure(CredentialFailure.TemporarilyUnavailable) }
            catch (_: android.database.sqlite.SQLiteException) { CredentialResult.Failure(CredentialFailure.OutcomeUnknown) }
        }

    companion object {
        private const val BUSY_TRIES = 10
        private const val BUSY_PAUSE_MS = 100L

        /** RetroAchievements (IMP-26.06): the person's username and web API key. */
        fun retroAchievements(context: Context) = UserKeyLogin(context,
            UUID.fromString("5f2b6a3e-7c1d-4e8a-9b0c-2d4e6f8a1b3c"), "RetroAchievements", "https://retroachievements.org")

        /** Steam (IMP-26.05): the person's Steam ID and Steam Web API key. */
        fun steam(context: Context) = UserKeyLogin(context,
            UUID.fromString("8a1c4e7b-2f5d-4b9e-a3c6-0e2d4f6b8a1d"), "Steam", "https://api.steampowered.com")
    }
}

/** Tries [attempt] again while the protected store answers Busy, which changes nothing, at most [tries] times (INV-803). */
internal object BusyRetry {
    suspend fun <T> run(tries: Int, pauseMs: Long, attempt: suspend () -> CredentialResult<T>): CredentialResult<T> {
        var result = attempt()
        var made = 1
        while (result is CredentialResult.Failure && result.reason == CredentialFailure.Busy && made < tries) {
            kotlinx.coroutines.delay(pauseMs)
            result = attempt()
            made++
        }
        return result
    }
}
