/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

import java.io.File

/** Three fixed-depth locations; the current live recovery marker is never admitted. */
internal data class ImageKeptLocation1029(val namespace: String?, val group: String) {
    fun validate() {
        require(namespace == null || imageNamespaceName1025(namespace))
        require(imageNestedKind1027(group) == ImageArchiveKind1016.Receipt ||
            (namespace != null && group == "active.json.recovery"))
    }

    fun <T> held(parent: File, action: (File, List<Pair<Long, Long>>) -> T): T {
        validate()
        imageRecoveryDirectory1009(parent)
        return imageNamespaceHeld1026(File(parent, namespace ?: "image-exports")) { base ->
            imageNamespaceHeld1026(File(base, group)) { child ->
                action(child, listOf(identity1029(base), identity1029(child)))
            }
        }
    }
}

internal fun imageKeptRole1029(name: String): String? = IMAGE_NAMESPACE_FILES1026.firstOrNull { role ->
    name.startsWith("kept-$role-") &&
        Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").matches(name.removePrefix("kept-$role-"))
}

private fun identity1029(file: File): Pair<Long, Long> =
    android.system.Os.stat(file.path).let { it.st_dev to it.st_ino }
