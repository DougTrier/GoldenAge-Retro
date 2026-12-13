/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Local state and synchronous callbacks only. No Android installation session is created. */
@RunWith(AndroidJUnit4::class)
class UpdateCallbackOrderTest {
    private val release = ReleaseFeed.Release(
        "v1.0.0+2", ReleaseFeed.Version(1, 0, 0, 2L), ReleaseFeed.Asset("test.apk", "", 1L), null, null,
    )
    private val verifying = UpdateState.Verifying(release)
    private val feed = MutableStateFlow<UpdateState>(verifying)
    private val friend = MutableStateFlow<FriendUpdateState>(FriendUpdateState.Checking)

    private fun deliver(session: Int, status: Int, prompt: Intent? = null) {
        UpdateController.installerAnswered(session, status, prompt, feed)
        FriendUpdate.installerAnswered(session, status, prompt, friend)
    }

    @Test fun missingDeniedCancelledAndStalePickersLeaveAnAdmittedFileAlone() {
        val ready = FriendUpdateState.Ready("1.0.0", File("candidate.apk"), Admission.Admitted(2, "a".repeat(64), 1))
        friend.value = ready
        assertFalse(FriendUpdate.openPicker(ready, friend) { throw ActivityNotFoundException() })
        assertSame(ready, friend.value)
        assertFalse(FriendUpdate.openPicker(ready, friend) { throw SecurityException() })
        assertSame(ready, friend.value)
        // A cancelled picker returns no file, so the callback makes no new selection.
        assertTrue(FriendUpdate.openPicker(ready, friend) {})
        assertSame(ready, friend.value)
        val confirming = FriendUpdateState.Confirming(38, null)
        friend.value = confirming
        assertFalse(FriendUpdate.openPicker(ready, friend) { error("Stale picker opened") })
        assertFalse(FriendUpdate.openPicker(confirming, friend) { error("Busy picker opened") })
        assertSame(confirming, friend.value)
    }

    @Test fun bothOwnersKeepTheirOwnPromptWhenCallbacksArriveBeforeReturn() {
        val first = Intent()
        val second = Intent()
        UpdateController.handoff(verifying, feed).submit({ error("Unexpected cleanup") }) { claim ->
            assertTrue(claim(31))
            deliver(31, PackageInstaller.STATUS_PENDING_USER_ACTION, first)
            UpdateInstaller.Started.Committed(31)
        }
        FriendUpdate.handoff(friend).submit({ error("Unexpected cleanup") }) { claim ->
            assertTrue(claim(42))
            deliver(42, PackageInstaller.STATUS_PENDING_USER_ACTION, second)
            deliver(53, PackageInstaller.STATUS_SUCCESS)
            UpdateInstaller.Started.Committed(42)
        }
        assertSame(first, (feed.value as UpdateState.Confirming).prompt)
        assertSame(second, (friend.value as FriendUpdateState.Confirming).prompt)
        deliver(31, PackageInstaller.STATUS_FAILURE_ABORTED)
        deliver(42, PackageInstaller.STATUS_SUCCESS)
        assertEquals(UpdateState.Failed(UpdateFailure.CANCELLED), feed.value)
        assertEquals(FriendUpdateState.Installed, friend.value)
    }

    @Test fun neitherOwnerReplacesAnEarlyTerminalResultWithConfirming() {
        UpdateController.handoff(verifying, feed).submit({ error("Unexpected cleanup") }) { claim ->
            assertTrue(claim(31))
            deliver(31, PackageInstaller.STATUS_SUCCESS)
            UpdateInstaller.Started.Committed(31)
        }
        FriendUpdate.handoff(friend).submit({ error("Unexpected cleanup") }) { claim ->
            assertTrue(claim(42))
            deliver(42, PackageInstaller.STATUS_FAILURE_ABORTED)
            UpdateInstaller.Started.Committed(42)
        }
        deliver(42, PackageInstaller.STATUS_PENDING_USER_ACTION, Intent())
        assertEquals(UpdateState.Installed(release), feed.value)
        assertEquals(FriendUpdateState.Failed(UpdateFailure.CANCELLED), friend.value)
    }

    @Test fun failedCommitReleasesOnlyItsOwnState() {
        var cleared = 0
        UpdateController.handoff(verifying, feed).submit({ cleared++ }) { claim ->
            assertTrue(claim(31))
            throw SecurityException("Blocked commit")
        }
        assertEquals(UpdateState.Failed(UpdateFailure.INSTALL_BLOCKED), feed.value)
        friend.value = FriendUpdateState.Confirming(42, null)
        FriendUpdate.handoff(friend).submit({ cleared++ }) { claim ->
            assertFalse(claim(42))
            UpdateInstaller.Started.Failed(UpdateFailure.INSTALL_FAILED)
        }
        assertEquals(FriendUpdateState.Confirming(42, null), friend.value)
        assertEquals(1, cleared)
    }

    private fun withHost(test: suspend CoroutineScope.(LifecycleRegistry) -> Unit) =
        runBlocking(Dispatchers.Main.immediate) {
            val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            try {
                test(owner.lifecycle)
            } finally {
                owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            }
        }

    @Test fun pausedObserversWaitForResumeAndOnlyOneLaunchesEachPrompt() = withHost { lifecycle ->
        val first = UpdateState.Confirming(release, 31, Intent())
        val second = FriendUpdateState.Confirming(42, Intent())
        feed.value = first
        friend.value = second
        val opened = mutableListOf<Intent>()
        val feedObservers = List(2) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                UpdateController.showPrompt(lifecycle, first, feed) { opened += it }
            }
        }
        val friendObservers = List(2) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                FriendUpdate.showPrompt(lifecycle, second, friend) { opened += it }
            }
        }
        assertTrue(opened.isEmpty())
        assertEquals(first, feed.value)
        assertEquals(second, friend.value)
        lifecycle.currentState = Lifecycle.State.RESUMED
        (feedObservers + friendObservers).forEach { it.join() }
        assertEquals(2, opened.size)
        assertEquals(setOf(first.prompt, second.prompt), opened.toSet())
        assertEquals(first.copy(prompt = null), feed.value)
        assertEquals(second.copy(prompt = null), friend.value)
    }

    @Test fun obsoletePromptsCannotLaunchAfterAReplacementOrTerminalResult() = withHost { lifecycle ->
        val first = UpdateState.Confirming(release, 31, Intent())
        val second = FriendUpdateState.Confirming(42, Intent())
        feed.value = first
        friend.value = second
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            UpdateController.showPrompt(lifecycle, first, feed) { error("Opened an obsolete prompt") }
            FriendUpdate.showPrompt(lifecycle, second, friend) { error("Opened after completion") }
        }
        val newer = Intent()
        deliver(31, PackageInstaller.STATUS_PENDING_USER_ACTION, newer)
        deliver(42, PackageInstaller.STATUS_SUCCESS)
        lifecycle.currentState = Lifecycle.State.RESUMED
        observer.join()
        assertSame(newer, (feed.value as UpdateState.Confirming).prompt)
        assertEquals(FriendUpdateState.Installed, friend.value)
    }

    @Test fun anOldPromptFailureCannotDismissANewerConfirmation() = withHost { lifecycle ->
        lifecycle.currentState = Lifecycle.State.RESUMED
        val first = UpdateState.Confirming(release, 31, Intent())
        val second = FriendUpdateState.Confirming(42, Intent())
        feed.value = first
        friend.value = second
        val newer = Intent()
        UpdateController.showPrompt(lifecycle, first, feed) {
            deliver(31, PackageInstaller.STATUS_PENDING_USER_ACTION, newer)
            throw SecurityException()
        }
        FriendUpdate.showPrompt(lifecycle, second, friend) {
            deliver(42, PackageInstaller.STATUS_PENDING_USER_ACTION, newer)
            throw ActivityNotFoundException()
        }
        assertSame(newer, (feed.value as UpdateState.Confirming).prompt)
        assertSame(newer, (friend.value as FriendUpdateState.Confirming).prompt)
        UpdateController.showPrompt(lifecycle, first.copy(prompt = newer), feed) { throw ActivityNotFoundException() }
        FriendUpdate.showPrompt(lifecycle, second.copy(prompt = newer), friend) { throw SecurityException() }
        assertEquals(UpdateState.Failed(UpdateFailure.INSTALL_FAILED), feed.value)
        assertEquals(FriendUpdateState.Failed(UpdateFailure.INSTALL_FAILED), friend.value)
    }

    private suspend fun withEmulatorPrompt(
        test: suspend (EmulatorInstallEvent.Confirming) -> Unit,
    ) {
        val owner = EmulatorPackageInstaller
        val offered = EmulatorInstallEvent.Confirming("first", 31, "First", Intent("test.confirm"))
        assertEquals(null, owner.events.value)
        assertTrue(owner.claimSession(offered))
        try {
            test(offered)
        } finally {
            owner.events.value?.let { owner.clearEvent(it) }
        }
    }

    @Test fun disposedEmulatorObserverLeavesThePromptForOneResumedHost() = withHost { lifecycle ->
        withEmulatorPrompt { offered ->
            val owner = EmulatorPackageInstaller
            val disposed = launch(start = CoroutineStart.UNDISPATCHED) {
                owner.showPrompt(lifecycle, offered) { error("Opened from a disposed screen") }
            }
            disposed.cancel()
            disposed.join()
            val opened = mutableListOf<String?>()
            val observers = List(2) {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    owner.showPrompt(lifecycle, offered) { opened += it.action }
                }
            }
            assertTrue(opened.isEmpty())
            assertSame(offered, owner.events.value)
            lifecycle.currentState = Lifecycle.State.RESUMED
            observers.forEach { it.join() }
            assertEquals(listOf("test.confirm"), opened)
            assertEquals(offered.copy(prompt = null), owner.events.value)
        }
    }

    @Test fun anEmulatorAnswerWhilePausedSupersedesThePrompt() = withHost { lifecycle ->
        withEmulatorPrompt { offered ->
            val owner = EmulatorPackageInstaller
            val observer = launch(start = CoroutineStart.UNDISPATCHED) {
                owner.showPrompt(lifecycle, offered) { error("Opened a cancelled installation") }
            }
            owner.installerAnswered(offered.sessionId, PackageInstaller.STATUS_FAILURE_ABORTED, null)
            lifecycle.currentState = Lifecycle.State.RESUMED
            observer.join()
            assertTrue(owner.events.value is EmulatorInstallEvent.Failed)
        }
    }

    @Test fun emulatorLaunchFailureKeepsTheSessionUntilAnExplicitMatchingRetry() = withHost { lifecycle ->
        lifecycle.currentState = Lifecycle.State.RESUMED
        withEmulatorPrompt { offered ->
            val owner = EmulatorPackageInstaller
            owner.showPrompt(lifecycle, offered) {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                throw ActivityNotFoundException()
            }
            val refused = owner.events.value as EmulatorInstallEvent.Confirming
            assertEquals(offered.copy(retryRequired = true), refused)
            assertEquals(0, refused.prompt?.flags)
            owner.showPrompt(lifecycle, refused) { error("Automatic retry loop") }
            assertFalse(owner.claimSession(offered.copy(entryId = "other", sessionId = 45)))
            assertFalse(owner.retryPrompt(refused, "other"))
            assertTrue(owner.retryPrompt(refused, offered.entryId))
            assertFalse(owner.retryPrompt(refused, offered.entryId))
            owner.showPrompt(lifecycle, offered) { error("The stale owner consumed a retry") }
            val retry = owner.events.value as EmulatorInstallEvent.Confirming
            assertFalse(retry.retryRequired)
            assertEquals(offered.sessionId, retry.sessionId)
            owner.showPrompt(lifecycle, retry) {
                assertEquals("test.confirm", it.action)
                owner.installerAnswered(retry.sessionId, PackageInstaller.STATUS_SUCCESS, null)
                throw SecurityException()
            }
            assertTrue(owner.events.value is EmulatorInstallEvent.Installed)
        }
    }

    @Test fun emulatorConfirmationIsExclusiveAndSurvivesStaleObservers() {
        val owner = EmulatorPackageInstaller
        val pending = EmulatorInstallEvent.Confirming("first", 31, "First", null)
        val other = EmulatorInstallEvent.Confirming("second", 42, "Second", null)
        assertEquals(null, owner.events.value)
        try {
            assertTrue(owner.claimSession(pending))
            assertFalse(owner.claimSession(other))
            owner.installerAnswered(42, PackageInstaller.STATUS_SUCCESS, null)
            assertEquals(pending, owner.events.value)
            val prompt = Intent()
            owner.installerAnswered(31, PackageInstaller.STATUS_PENDING_USER_ACTION, prompt)
            val offered = pending.copy(prompt = prompt)
            assertTrue(owner.takePrompt(offered))
            assertFalse(owner.takePrompt(offered))
            assertFalse(owner.claimSession(other))
            owner.installerAnswered(31, PackageInstaller.STATUS_SUCCESS, null)
            val installed = checkNotNull(owner.events.value)
            assertTrue(installed is EmulatorInstallEvent.Installed)
            assertTrue(owner.claimSession(other))
            owner.clearEvent(installed)
            owner.installerAnswered(31, PackageInstaller.STATUS_FAILURE, null)
            assertEquals(other, owner.events.value)
        } finally {
            owner.events.value?.let { owner.clearEvent(it) }
        }
    }
}
