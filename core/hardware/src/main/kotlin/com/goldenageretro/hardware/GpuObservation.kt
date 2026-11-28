/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/**
 * Whose view of the GPU a reading is. There is one: Goldenage's own process, which reaches only the device's system
 * driver. A custom driver is loaded inside an emulator's own process by that emulator (libadrenotools: each app "must
 * explicitly make use of" it), so no reading Goldenage makes is ever an emulator's selected or loaded driver
 * (docs/baselines/IMPLEMENTATION-BASELINE-557.md, proposed invariant INV-A).
 */
enum class GpuView { LauncherProcess }

/**
 * The GPU family, taken from the OpenGL ES renderer string only, never from a model, brand or catalog name (INV-125).
 * Only unambiguous vendor prefixes are recognised; anything else is [Other], which is never treated as any named family.
 */
enum class GpuFamily {
    Adreno, Mali, PowerVR, Xclipse, Other;

    companion object {
        /** The family [renderer] names: "Adreno (TM) 650", "Mali-G68 MC4", "PowerVR B-Series BXE-4-32", "Samsung Xclipse 920". */
        fun of(renderer: String): GpuFamily {
            val name = renderer.trim()
            return when {
                name.startsWith("Adreno") -> Adreno
                name.startsWith("Mali-") -> Mali
                name.startsWith("PowerVR") -> PowerVR
                name.startsWith("Samsung Xclipse") -> Xclipse
                else -> Other
            }
        }
    }
}

/**
 * The Vulkan features the platform declares (PackageManager FEATURE_VULKAN_*). A null field is not declared. The
 * platform's compatibility rules require a device with Vulkan to declare [hardwareVersion], so a null version means this
 * device declares no Vulkan; it says nothing about which driver any app loads.
 */
data class VulkanFeatures(
    /** FEATURE_VULKAN_HARDWARE_VERSION: the packed VK_MAKE_API_VERSION of the highest supported API. */
    val hardwareVersion: Int?,
    /** FEATURE_VULKAN_HARDWARE_LEVEL. */
    val hardwareLevel: Int?,
    /** FEATURE_VULKAN_HARDWARE_COMPUTE. */
    val hardwareCompute: Int?,
    /** FEATURE_VULKAN_DEQP_LEVEL: the date-encoded conformance test level the system driver passes. */
    val deqpLevel: Int?,
) {
    val declared: Boolean get() = hardwareVersion != null

    /** "1.3.0" from [hardwareVersion] (major bits 22–28, minor 12–21, patch 0–11), or null when not declared. */
    val apiVersion: String? get() = hardwareVersion?.let { "${(it ushr 22) and 0x7F}.${(it ushr 12) and 0x3FF}.${it and 0xFFF}" }
}

/**
 * What Goldenage's own process reads about the GPU and its system driver: OpenGL ES strings from an off-screen context it
 * creates itself, and the platform's Vulkan feature declarations. Always [GpuView.LauncherProcess]: it describes the
 * device and its system driver, never an emulator's selected or loaded driver (proposed INV-A), and no emulator's
 * renderer or driver is inferred from it. [fingerprint] is the system build the reading belongs to.
 */
data class GpuObservation(
    val glVendor: Observed<String>,
    val glRenderer: Observed<String>,
    /** GL_VERSION, which on some vendors carries the system driver's build (Mali: "OpenGL ES 3.2 v1.r26p0-..."). */
    val glVersion: Observed<String>,
    val vulkan: Observed<VulkanFeatures>,
    val fingerprint: Observed<String>,
) {
    /** Whose view this is; there is no other. */
    val view: GpuView get() = GpuView.LauncherProcess

    /** Derived from [glRenderer] only, so nothing else can set it; unknown when the renderer is unknown. */
    val family: Observed<GpuFamily> get() = when (val renderer = glRenderer) {
        is Observed.Known -> Observed.Known(GpuFamily.of(renderer.value))
        is Observed.Unknown -> renderer
    }

    companion object {
        /** The longest driver string kept; longer text is cut, never trusted as structure. */
        const val MAX_TEXT = 256

        /** A driver-supplied string as data: control characters removed, at most [MAX_TEXT] characters, blank is unknown. */
        fun text(raw: String?): Observed<String> =
            Observed.text(raw?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
                ?.trim()?.take(MAX_TEXT))
    }
}
