/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.pm.PackageInstaller

/**
 * Why an update stopped, named for the person who asked for it (IMPLEMENTATION-BASELINE-495). Every one of them
 * leaves the installed app and its data as they were, and none is retried by itself: the next attempt is the user's.
 */
internal enum class UpdateFailure {
    SELF_UNKNOWN, OFFLINE, RATE_LIMITED, SOURCE_MOVED, NO_RELEASE, SERVICE, FEED_UNREADABLE, NOT_THIS_SOURCE, NO_DIGEST,
    REDIRECT_REFUSED, DOWNLOAD_REFUSED, TOO_LARGE, INCOMPLETE, INTERRUPTED, STORAGE, DIGEST_MISMATCH,
    NOT_AN_APP, WRONG_APP, RELEASE_MISMATCH, NOT_NEWER, SIGNATURE_UNREADABLE, WRONG_SIGNER, TEST_BUILD, ALTERED,
    CANCELLED, INSTALL_BLOCKED, INSTALL_CONFLICT, INSTALL_INCOMPATIBLE, INSTALL_INVALID, INSTALL_STORAGE,
    INSTALL_FAILED;

    companion object {
        fun of(refusal: ReleaseFeed.Refusal): UpdateFailure = when (refusal) {
            ReleaseFeed.Refusal.NOT_PUBLISHED, ReleaseFeed.Refusal.NO_APK -> NO_RELEASE
            ReleaseFeed.Refusal.INSECURE_URL, ReleaseFeed.Refusal.FOREIGN_HOST, ReleaseFeed.Refusal.FOREIGN_SOURCE -> NOT_THIS_SOURCE
            ReleaseFeed.Refusal.NO_DIGEST -> NO_DIGEST
            ReleaseFeed.Refusal.TOO_LARGE, ReleaseFeed.Refusal.MALFORMED, ReleaseFeed.Refusal.BAD_TAG,
            ReleaseFeed.Refusal.SEVERAL_APKS, ReleaseFeed.Refusal.BAD_ASSET, ReleaseFeed.Refusal.BAD_SIZE,
            ReleaseFeed.Refusal.BAD_DIGEST -> FEED_UNREADABLE
        }

        fun of(failure: StagingFailure): UpdateFailure = when (failure) {
            StagingFailure.TOO_LARGE -> TOO_LARGE
            StagingFailure.INCOMPLETE -> INCOMPLETE
            StagingFailure.INTERRUPTED -> INTERRUPTED
            StagingFailure.STORAGE -> STORAGE
        }

        fun of(refusal: UpdateRefusal): UpdateFailure = when (refusal) {
            UpdateRefusal.TOO_LARGE -> TOO_LARGE
            UpdateRefusal.INCOMPLETE -> INCOMPLETE
            UpdateRefusal.DIGEST_MISMATCH -> DIGEST_MISMATCH
            UpdateRefusal.NOT_AN_APP -> NOT_AN_APP
            UpdateRefusal.WRONG_APP -> WRONG_APP
            UpdateRefusal.VERSION_MISMATCH -> RELEASE_MISMATCH
            UpdateRefusal.NOT_NEWER -> NOT_NEWER
            UpdateRefusal.NO_SIGNER -> SIGNATURE_UNREADABLE
            UpdateRefusal.SEVERAL_SIGNERS, UpdateRefusal.WRONG_SIGNER -> WRONG_SIGNER
            UpdateRefusal.DEBUG_SIGNER, UpdateRefusal.DEBUGGABLE -> TEST_BUILD
        }

        /** Android installer's final status for a session, or null when it is not a failure. */
        fun ofInstallerStatus(status: Int): UpdateFailure? = when (status) {
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_PENDING_USER_ACTION -> null
            PackageInstaller.STATUS_FAILURE_ABORTED -> CANCELLED
            PackageInstaller.STATUS_FAILURE_BLOCKED -> INSTALL_BLOCKED
            PackageInstaller.STATUS_FAILURE_CONFLICT -> INSTALL_CONFLICT
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> INSTALL_INCOMPATIBLE
            PackageInstaller.STATUS_FAILURE_INVALID -> INSTALL_INVALID
            PackageInstaller.STATUS_FAILURE_STORAGE -> INSTALL_STORAGE
            else -> INSTALL_FAILED
        }
    }
}
