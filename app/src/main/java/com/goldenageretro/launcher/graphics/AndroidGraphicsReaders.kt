/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.goldenageretro.hardware.GpuObservation
import com.goldenageretro.hardware.Observed
import com.goldenageretro.hardware.UnknownReason
import com.goldenageretro.hardware.VulkanFeatures
import java.io.Closeable
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Goldenage's own reading of the GPU and its system driver (IMP-04.01/.02; DRIVER-INTERFACES-550 §3): OpenGL ES strings
 * from a 1×1 off-screen context this process creates and destroys, and the platform's Vulkan feature declarations. It
 * describes the system driver in this process only, never an emulator's selected or loaded driver (proposed INV-A).
 */
internal object AndroidGpuReader {
    fun read(context: Context): GpuObservation {
        val strings = try { glStrings() } catch (_: RuntimeException) { null }
        return GpuObservation(
            glVendor = strings?.let { GpuObservation.text(it[0]) } ?: Observed.Unknown(UnknownReason.ReadFailed),
            glRenderer = strings?.let { GpuObservation.text(it[1]) } ?: Observed.Unknown(UnknownReason.ReadFailed),
            glVersion = strings?.let { GpuObservation.text(it[2]) } ?: Observed.Unknown(UnknownReason.ReadFailed),
            vulkan = vulkan(context.packageManager),
            fingerprint = GpuObservation.text(Build.FINGERPRINT),
        )
    }

    /** GL_VENDOR, GL_RENDERER and GL_VERSION from an ES 2 pbuffer context; everything it made is released. */
    private fun glStrings(): List<String?>? {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return null
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
        try {
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val wanted = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
            if (!EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, count, 0) || count[0] < 1) return null
            val config = configs[0] ?: return null
            val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            if (context == EGL14.EGL_NO_CONTEXT) return null
            val surface = EGL14.eglCreatePbufferSurface(display, config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            try {
                if (surface == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display, surface, surface, context)) return null
                return listOf(GLES20.glGetString(GLES20.GL_VENDOR), GLES20.glGetString(GLES20.GL_RENDERER),
                    GLES20.glGetString(GLES20.GL_VERSION))
            } finally {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                EGL14.eglDestroyContext(display, context)
            }
        } finally {
            EGL14.eglTerminate(display)
        }
    }

    private fun vulkan(pm: PackageManager): Observed<VulkanFeatures> = try {
        val features = pm.systemAvailableFeatures.orEmpty()
        fun version(name: String) = features.firstOrNull { it.name == name }?.version
        Observed.Known(VulkanFeatures(
            hardwareVersion = version(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION),
            hardwareLevel = version(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL),
            hardwareCompute = version(PackageManager.FEATURE_VULKAN_HARDWARE_COMPUTE),
            deqpLevel = version(PackageManager.FEATURE_VULKAN_DEQP_LEVEL)))
    } catch (_: RuntimeException) {
        Observed.Unknown(UnknownReason.ReadFailed)
    }
}

/**
 * One installed emulator build as Goldenage can know it (proposed INV-B): package, label, version name and code, and the
 * SHA-256 of every current signing certificate, sorted as a set. Historical rotation certificates are not current
 * signers, and a certificate hash alone does not establish publisher trust.
 */
internal data class EmulatorBuild(val packageName: String, val label: String, val versionName: String,
    val versionCode: Long, val signerSha256: List<String>)

internal object EmulatorBuilds {
    /** The installed build of [packageName], or null when it is not installed or cannot be read. */
    fun read(context: Context, packageName: String): EmulatorBuild? = try {
        val pm = context.packageManager
        val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signers = info.signingInfo?.apkContentsSigners.orEmpty().map { cert ->
            MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }.distinct().sorted()
        val label = info.applicationInfo?.let { pm.getApplicationLabel(it).toString() } ?: packageName
        EmulatorBuild(packageName, label.take(64), (info.versionName ?: "").take(64), info.longVersionCode, signers)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

/**
 * The bytes of a driver package the user picked in the system picker, read only (IMP-04.01): a file descriptor the
 * picker granted, read at positions through its channel. Nothing is copied, extracted, mapped executable or run.
 */
internal class PickedPackageBytes private constructor(private val descriptor: ParcelFileDescriptor,
    private val input: FileInputStream, override val size: Long) : PackageBytes, Closeable {
    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int =
        input.channel.read(ByteBuffer.wrap(into, offset, length), position)

    override fun close() {
        try { input.close() } finally { descriptor.close() }
    }

    sealed interface Opening {
        class Ready(val bytes: PickedPackageBytes) : Opening
        data class Refused(val reason: DriverPackageRefusal) : Opening
    }

    companion object {
        /** Nullable compatibility view; production uses [openChecked] to retain the refusal's identity. */
        fun open(context: Context, uri: Uri): PickedPackageBytes? =
            (openChecked(context, uri) as? Opening.Ready)?.bytes

        /** Only content documents enter the resolver; ownership transfers only after reader setup succeeds. */
        fun openChecked(context: Context, uri: Uri): Opening {
            if (uri.scheme != "content" || uri.authority.isNullOrBlank()) {
                return Opening.Refused(DriverPackageRefusal.NotAPickedDocument)
            }
            return try {
                context.contentResolver.openFileDescriptor(uri, "r")?.let { descriptor ->
                    var handedOff = false
                    try {
                        val size = descriptor.statSize
                        if (size < 0) Opening.Refused(DriverPackageRefusal.NotSeekable) else {
                            val bytes = PickedPackageBytes(descriptor, FileInputStream(descriptor.fileDescriptor), size)
                            handedOff = true
                            Opening.Ready(bytes)
                        }
                    } finally { if (!handedOff) descriptor.close() }
                } ?: Opening.Refused(DriverPackageRefusal.Unreadable)
            } catch (_: IOException) {
                Opening.Refused(DriverPackageRefusal.Unreadable)
            } catch (_: RuntimeException) {
                Opening.Refused(DriverPackageRefusal.Unreadable)
            }
        }

        /** The picker's display name for [uri], bounded, or null. */
        fun displayName(context: Context, uri: Uri): String? = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.take(128) else null
            }
        } catch (_: RuntimeException) {
            null
        }
    }
}
