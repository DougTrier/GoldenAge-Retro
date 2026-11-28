/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.lifecycleScope
import com.goldenageretro.launcher.BuildConfig
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Proof-UID-only local continuation driver; absent from release, never checks or downloads a release. */
class UpdateProbe807Activity : ComponentActivity() {
    private data class Permit807(val folder: File, val permit: File, val used: File, val trace: File)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val permit807 = permit807() ?: run { finish(); return }
        lifecycleScope.launch {
            val ready807 = withContext(Dispatchers.IO) { admitted807(permit807.folder, permit807.permit) }
            check(permit807.permit.renameTo(permit807.used))
            show807(ready807, permit807.trace)
        }
    }

    private fun permit807(): Permit807? {
        if (!BuildConfig.DEBUG || packageName != "com.goldenageretro.launcher.proof" ||
            intent.getStringExtra("operator807") != "operator") return null
        val phase807 = intent.getStringExtra("phase807")
        val allowed807 = phase807 == "cancel" || phase807 == "confirm"
        val folder807 = File(noBackupFilesDir, "update807")
        val permit807 = File(folder807, if (phase807 == "cancel") "cancel-permit.json" else "confirm-permit.json")
        val used807 = File(folder807, if (phase807 == "cancel") "cancel-used.json" else "confirm-used.json")
        val trace807 = File(folder807, if (phase807 == "cancel") "cancel-trace.txt" else "confirm-trace.txt")
        val readable807 = allowed807 && permit807.isFile && permit807.length() <= MAX_PERMIT_BYTES
        return if (readable807 && !used807.exists()) Permit807(folder807, permit807, used807, trace807) else null
    }

    private fun show807(ready807: UpdateState.Ready, trace807: File) {
        val field807 = UpdateController::class.java.getDeclaredField("mutable").apply { isAccessible = true }
        MutableStateFlow::class.java.getMethod("setValue", Any::class.java)
            .invoke(field807.get(UpdateController), ready807)
        val theme807 = ThemeResolver.bundled().resolve(emptyMap()).theme
        setContent {
            LaunchedEffect(Unit) {
                UpdateController.state.collect { state807 ->
                    withContext(Dispatchers.IO) {
                        FileOutputStream(trace807, true).use { out807 ->
                            out807.write((stateLine807(state807) + "\n").toByteArray(Charsets.UTF_8)); out807.fd.sync()
                        }
                    }
                }
            }
            UpdatePage(theme807)
        }
    }

    private fun stateLine807(state807: UpdateState): String = when (state807) {
        is UpdateState.Ready -> "Ready"
        is UpdateState.Verifying -> "Verifying"
        is UpdateState.Confirming -> "Confirming:" + state807.session
        is UpdateState.Failed -> "Failed:" + state807.reason.name
        is UpdateState.Installed -> "Installed:" + state807.release.version.code
        else -> "Other"
    }

    private fun admitted807(folder807: File, permit807: File): UpdateState.Ready {
        val data807 = JSONObject(permit807.readText())
        val file807 = File(folder807, "candidate2.apk")
        check(file807.isFile && file807.length() in 1..ReleaseFeed.MAX_APK_BYTES)
        check(file807.canonicalFile.parentFile == folder807.canonicalFile)
        check(file807.length() == data807.getLong("bytes"))
        val digest807 = digest807(file807)
        check(digest807 == data807.getString("sha256"))
        val installed807 = checkNotNull(ApkInspector.installed(this))
        check(installed807.versionCode == 1L && !installed807.releaseBuild && UpdateFeed.available)
        val release807 = ReleaseFeed.Release("v1.0.0+2", ReleaseFeed.Version(1, 0, 0, 2),
            ReleaseFeed.Asset("proof2.apk",
                "https://github.com/fixture807/update/releases/download/v1.0.0+2/proof2.apk",
                file807.length()), digest807, null)
        val admitted807 = UpdateAdmission.admit(installed807, release807, digest807,
            StagedApk(file807.length(), digest807), ApkInspector.inspect(this, file807))
        check(admitted807 is Admission.Admitted)
        return UpdateState.Ready(release807, file807, admitted807)
    }

    private fun digest807(file807: File): String {
        val digest807 = MessageDigest.getInstance("SHA-256")
        file807.inputStream().use { input807 ->
            val buffer807 = ByteArray(64 * 1024)
            while (true) {
                val size807 = input807.read(buffer807)
                if (size807 < 0) break
                digest807.update(buffer807, 0, size807)
            }
        }
        return UpdateAdmission.hex(digest807.digest())
    }
    private companion object {
        const val MAX_PERMIT_BYTES = 16_384L
    }
}
