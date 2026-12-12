/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Hands one admitted update to Android's own installer (IMP-17.04, IMPLEMENTATION-BASELINE-495; INV-138).
 *
 * The admitted file is streamed into a PackageInstaller session while it is hashed again, so the bytes Android receives
 * are the bytes that were admitted; any difference abandons the session before commit. The session always requires the
 * user's confirmation (`USER_ACTION_REQUIRED` from API 31; before it, an app that is not the system installer always
 * needs it), and Android verifies the APK signature against the installed app itself. The answer comes back to
 * [UpdateResultReceiver], which is not exported, through an explicit PendingIntent. It is mutable because the
 * installer must write its status into it (Android rejects an immutable one for apps targeting API 35+, AOSP change
 * 28993d22b3a9); being explicit, it cannot be redirected to another component.
 */
internal object UpdateInstaller {
    const val ACTION = "com.goldenageretro.launcher.update.INSTALL_RESULT"
    private const val CHUNK = 64 * 1024

    sealed interface Started {
        data class Committed(val session: Int) : Started
        data class Failed(val reason: UpdateFailure) : Started
    }

    fun start(context: Context, file: File, admitted: Admission.Admitted): Started {
        val installer = context.packageManager.packageInstaller
        // One update at a time: a session an earlier process created but never committed is abandoned, not reused.
        installer.mySessions.forEach { abandon(installer, it.sessionId) }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(admitted.bytes)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
            }
        }
        val id = try {
            installer.createSession(params)
        } catch (_: IOException) {
            return Started.Failed(UpdateFailure.INSTALL_STORAGE)
        } catch (_: SecurityException) {
            return Started.Failed(UpdateFailure.INSTALL_BLOCKED)
        }
        var committed = false
        try {
            installer.openSession(id).use { session ->
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                FileInputStream(file).use { input ->
                    session.openWrite("base.apk", 0, admitted.bytes).use { output ->
                        val buffer = ByteArray(CHUNK)
                        while (true) {
                            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), admitted.bytes - total + 1).toInt())
                            if (read < 0) break
                            total += read
                            if (total > admitted.bytes) return Started.Failed(UpdateFailure.ALTERED)
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                        }
                        session.fsync(output)
                    }
                }
                val expected = UpdateAdmission.hex(admitted.sha256) ?: return Started.Failed(UpdateFailure.ALTERED)
                if (total != admitted.bytes || !MessageDigest.isEqual(digest.digest(), expected)) {
                    return Started.Failed(UpdateFailure.ALTERED)
                }
                val pending = commitSessionSender(context, id)
                session.commit(pending)
                committed = true
                return Started.Committed(id)
            }
        } catch (_: IOException) {
            return Started.Failed(UpdateFailure.INSTALL_STORAGE)
        } catch (_: SecurityException) {
            return Started.Failed(UpdateFailure.INSTALL_BLOCKED)
        } finally {
            if (!committed) abandon(installer, id)
        }
    }

    /**
     * INV-387's one reviewed mutable PendingIntent (test_burn_tools.PendingIntentsAreImmutable pins it here):
     * the installer writes its status into it, so it cannot be immutable (AOSP 28993d22b3a9). The intent names
     * its class and package, and the receiver is not exported, so nothing can redirect it.
     */
    internal fun commitSessionSender(context: Context, sessionId: Int): android.content.IntentSender {
        val pending = PendingIntent.getBroadcast(
            context,
            sessionId,
            Intent(ACTION).setClass(context, UpdateResultReceiver::class.java).setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0),
        )
        return pending.intentSender
    }

    private fun abandon(installer: PackageInstaller, id: Int) {
        try {
            installer.abandonSession(id)
        } catch (_: SecurityException) {
            // Not this app's session, or already gone: nothing of ours to abandon.
        }
    }
}
