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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** IMPLEMENTATION-BASELINE-495: Android installer statuses become named reasons; a cancel is a cancel, never a success. */
class UpdateFailureTest {
    @Test fun installerStatusesAreNamed() {
        assertNull(UpdateFailure.ofInstallerStatus(PackageInstaller.STATUS_SUCCESS))
        assertNull(UpdateFailure.ofInstallerStatus(PackageInstaller.STATUS_PENDING_USER_ACTION))
        assertEquals(UpdateFailure.CANCELLED, UpdateFailure.ofInstallerStatus(PackageInstaller.STATUS_FAILURE_ABORTED))
        assertEquals(UpdateFailure.INSTALL_BLOCKED, UpdateFailure.ofInstallerStatus(PackageInstaller.STATUS_FAILURE_BLOCKED))
        assertEquals(UpdateFailure.INSTALL_CONFLICT, UpdateFailure.ofInstallerStatus(PackageInstaller.STATUS_FAILURE_CONFLICT))
        assertEquals(UpdateFailure.INSTALL_INCOMPATIBLE, UpdateFailure.ofInstallerStatus(PackageInstaller.STATUS_FAILURE_INCOMPATIBLE))
        assertEquals(UpdateFailure.INSTALL_INVALID, UpdateFailure.ofInstallerStatus(PackageInstaller.STATUS_FAILURE_INVALID))
        assertEquals(UpdateFailure.INSTALL_STORAGE, UpdateFailure.ofInstallerStatus(PackageInstaller.STATUS_FAILURE_STORAGE))
        assertEquals(UpdateFailure.INSTALL_FAILED, UpdateFailure.ofInstallerStatus(PackageInstaller.STATUS_FAILURE))
        assertEquals(UpdateFailure.INSTALL_FAILED, UpdateFailure.ofInstallerStatus(99))
    }

    @Test fun signerAndTestBuildRefusalsStayDistinct() {
        assertEquals(UpdateFailure.SIGNATURE_UNREADABLE, UpdateFailure.of(UpdateRefusal.NO_SIGNER))
        for (refusal in listOf(UpdateRefusal.SEVERAL_SIGNERS, UpdateRefusal.WRONG_SIGNER)) {
            assertEquals(refusal.name, UpdateFailure.WRONG_SIGNER, UpdateFailure.of(refusal))
        }
        assertEquals(UpdateFailure.TEST_BUILD, UpdateFailure.of(UpdateRefusal.DEBUG_SIGNER))
        assertEquals(UpdateFailure.TEST_BUILD, UpdateFailure.of(UpdateRefusal.DEBUGGABLE))
        assertEquals(UpdateFailure.NOT_NEWER, UpdateFailure.of(UpdateRefusal.NOT_NEWER))
        assertEquals(UpdateFailure.NOT_THIS_SOURCE, UpdateFailure.of(ReleaseFeed.Refusal.FOREIGN_SOURCE))
        assertEquals(UpdateFailure.NO_DIGEST, UpdateFailure.of(ReleaseFeed.Refusal.NO_DIGEST))
        assertEquals(UpdateFailure.INCOMPLETE, UpdateFailure.of(StagingFailure.INCOMPLETE))
    }
}
