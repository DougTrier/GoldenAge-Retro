/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

/** Capability result, separate from the later activity result (INV-375). No hardware/model inputs. */
internal enum class FolderPickerRoute { System, App, Unavailable, LaunchFailed }

/** Framework placeholders resolve successfully but implement no selection capability. */
internal fun functionalFolderPicker(name: String, stub: Boolean, enabled: Boolean, exported: Boolean,
    unguarded: Boolean): Boolean = enabled && exported && unguarded && !stub &&
    name != "com.android.tv.frameworkpackagestubs.Stubs\$DocumentsStub"

/** Resolve once, then launch once. Failure never retries an uncertain external dispatch. */
internal fun <T : Any> chooseFolderPicker(resolve: () -> T?, launch: (T) -> Unit): FolderPickerRoute {
    val target = try { resolve() } catch (_: RuntimeException) { return FolderPickerRoute.Unavailable }
        ?: return FolderPickerRoute.Unavailable
    return try { launch(target); FolderPickerRoute.System }
    catch (_: RuntimeException) { FolderPickerRoute.LaunchFailed }
}
