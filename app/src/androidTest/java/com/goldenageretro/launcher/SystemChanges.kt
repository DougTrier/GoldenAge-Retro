/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.LocaleManager
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue

/**
 * The system changes of AV-13 (INV-324; SUSTAINED-ABUSE-CONTRACT.md, baseline 552), each made through the route a
 * person's own change takes, so Android itself rebuilds MainActivity under the new configuration: dark mode by
 * `cmd uimode night`, font size by the system font_scale setting, display size by `wm density`, the app's language by
 * LocaleManager (Android 13 and later, the person's per-app language), and ActivityScenario's plain recreation as the
 * generic case. A plain recreation cannot find what a real change finds: resources and the width in dp change, so a
 * screen laid out by width can compose its state at another position, where Compose's saved state is not found.
 */
internal enum class SystemChange(val label: String) {
    RECREATE("recreation"), DARK_MODE("dark mode"), FONT_SIZE("font size"), DISPLAY_SIZE("display size"),
    LANGUAGE("language");

    /** Whether this Android can make the change; an app's own language needs Android 13. */
    val supported: Boolean get() = this != LANGUAGE || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
}

/**
 * One change, switched between the value found when opened and one other value. [flip] moves to the other value (or
 * back) and returns only when Android has rebuilt MainActivity under it; a change that rebuilt nothing fails as a
 * prerequisite, since its case would prove nothing. [close] always puts back exactly what was found, waits for the
 * rebuild that causes, and reads the setting back. Emulator hardware only: these are the device's own settings, and a
 * run that dies between a change and its close leaves them changed.
 */
internal class SystemChangeSwitch private constructor(
    val change: SystemChange,
    private val apply: (other: Boolean) -> Unit,
    private val shows: (Configuration, other: Boolean) -> Boolean,
    private val restore: () -> Unit,
    private val readBack: () -> Unit,
    /** False for the plain recreation: putting nothing back rebuilds nothing. */
    private val restoreRebuilds: Boolean = true,
) : AutoCloseable {
    private var other = false

    /** Applies the other value, or the found one again, and returns the MainActivity Android rebuilt under it. */
    fun flip(): MainActivity {
        val before = resumedMain()
        other = !other
        val wanted = other
        apply(wanted)
        return rebuilt(change, before) { shows(it, wanted) }
    }

    override fun close() {
        val wasOther = other
        other = false
        val before = if (wasOther && restoreRebuilds) resumedMainOrNull() else null
        restore()
        // Best effort: a failed case still puts the setting back, and the read-back below is what must hold.
        if (before != null) runCatching { rebuilt(change, before) { shows(it, false) } }
        readBack()
    }

    companion object {
        private val EMULATOR = setOf("ranchu", "goldfish")
        private const val LARGE_FONT = 1.3f
        private const val REBUILT_MS = 30_000L
        /** How long a put-back waits for Android 11's value to reappear in a deleted font scale, and how often it reads. */
        private const val WRITE_BACK_MS = 3_000L
        private const val WRITE_BACK_POLL_MS = 100L

        /** Opens [change] on the MainActivity in front; [recreate] is ActivityScenario's recreation for the generic case. */
        fun open(change: SystemChange, recreate: () -> Unit): SystemChangeSwitch {
            assertTrue("prerequisite: AV-13 changes run on emulator hardware only (ranchu/goldfish)",
                Build.HARDWARE in EMULATOR)
            assumeTrue("an app's own language can be set from Android 13", change.supported)
            val found = configuration(resumedMain())
            return when (change) {
                SystemChange.RECREATE -> SystemChangeSwitch(change, apply = { recreate() }, shows = { _, _ -> true },
                    restore = {}, readBack = {}, restoreRebuilds = false)
                SystemChange.DARK_MODE -> darkMode(found)
                SystemChange.FONT_SIZE -> fontSize(found)
                SystemChange.DISPLAY_SIZE -> displaySize(found)
                SystemChange.LANGUAGE -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) language(found)
                    else error("unreachable: assumed above")
            }
        }

        /** `cmd uimode night`, flipped against the night bit MainActivity shows now; put back to the mode found. */
        private fun darkMode(found: Configuration): SystemChangeSwitch {
            val shown = shell("cmd uimode night")
            val mode = Regex("""Night mode: (\S+)""").find(shown)?.groupValues?.get(1)
            assertTrue("prerequisite: a night mode that can be put back exactly ($shown)", mode in setOf("yes", "no", "auto"))
            val night = found.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val otherNight = if (night == Configuration.UI_MODE_NIGHT_YES) Configuration.UI_MODE_NIGHT_NO
                else Configuration.UI_MODE_NIGHT_YES
            val otherMode = if (otherNight == Configuration.UI_MODE_NIGHT_YES) "yes" else "no"
            return SystemChangeSwitch(SystemChange.DARK_MODE,
                apply = { other -> shell("cmd uimode night ${if (other) otherMode else mode}") },
                shows = { config, other -> (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == if (other) otherNight else night },
                restore = { shell("cmd uimode night $mode") },
                readBack = { assertEquals("dark mode put back", shown, shell("cmd uimode night")) })
        }

        /** The system font_scale setting: Large (1.3) unless that is the size now, then the default; put back as read. */
        private fun fontSize(found: Configuration): SystemChangeSwitch {
            val raw = shell("settings get system font_scale")
            assertTrue("prerequisite: a font_scale setting that can be put back exactly ($raw)",
                Regex("""null|[0-9]+(\.[0-9]+)?""").matches(raw))
            val scale = found.fontScale
            val otherScale = if (abs(scale - LARGE_FONT) < 0.01f) 1.0f else LARGE_FONT
            val putBack = {
                if (raw != "null") shell("settings put system font_scale $raw")
                else {
                    shell("settings delete system font_scale")
                    // On Android 11 the setting reads 1.0 again shortly after the delete changes the configuration:
                    // wait briefly for that value, then delete once more, which changes nothing and so stays deleted
                    // (INV-500; baseline 568, where an absent setting was left as 1.0).
                    val end = SystemClock.elapsedRealtime() + WRITE_BACK_MS
                    while (SystemClock.elapsedRealtime() < end) {
                        if (shell("settings get system font_scale") != "null") {
                            shell("settings delete system font_scale")
                            break
                        }
                        SystemClock.sleep(WRITE_BACK_POLL_MS)
                    }
                }
                Unit
            }
            return SystemChangeSwitch(SystemChange.FONT_SIZE,
                apply = { other -> if (other) shell("settings put system font_scale $otherScale") else putBack() },
                shows = { config, other -> abs(config.fontScale - if (other) otherScale else scale) < 0.01f },
                restore = { putBack() },
                readBack = { assertEquals("font size put back", raw, shell("settings get system font_scale")) })
        }

        /** `wm density`, a quarter larger than now (Settings' larger display size); put back to the override or reset. */
        private fun displaySize(found: Configuration): SystemChangeSwitch {
            val shown = shell("wm density")
            val lines = shown.lines()
            val physical = lines.firstOrNull()?.let { Regex("""Physical density: ([1-9][0-9]*)""").matchEntire(it) }
                ?.groupValues?.get(1)?.toInt()
            val override = lines.getOrNull(1)?.let { Regex("""Override density: ([1-9][0-9]*)""").matchEntire(it) }
                ?.groupValues?.get(1)?.toInt()
            assertTrue("prerequisite: wm density reports the density and any override ($shown)",
                physical != null && lines.size in 1..2 && (lines.size == 1 || override != null))
            val density = found.densityDpi
            assertEquals("prerequisite: MainActivity shows the density wm reports", override ?: physical, density)
            val otherDensity = density * 5 / 4
            val putBack = { if (override != null) shell("wm density $override") else shell("wm density reset") }
            return SystemChangeSwitch(SystemChange.DISPLAY_SIZE,
                apply = { other -> if (other) shell("wm density $otherDensity") else putBack() },
                shows = { config, other -> config.densityDpi == if (other) otherDensity else density },
                restore = { putBack() },
                readBack = { assertEquals("display size put back", shown, shell("wm density")) })
        }

        /** The app's own language (what Settings › Apps › Language sets): French, or German when French is shown. */
        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun language(found: Configuration): SystemChangeSwitch {
            val locales = checkNotNull(InstrumentationRegistry.getInstrumentation().targetContext
                .getSystemService(LocaleManager::class.java)) { "prerequisite: LocaleManager" }
            val kept = locales.applicationLocales
            val language = found.locales[0].language
            val otherTag = if (language == "fr") "de-DE" else "fr-FR"
            val otherLanguage = otherTag.substringBefore('-')
            return SystemChangeSwitch(SystemChange.LANGUAGE,
                apply = { other -> locales.applicationLocales = if (other) LocaleList.forLanguageTags(otherTag) else kept },
                shows = { config, other -> config.locales[0].language == if (other) otherLanguage else language },
                restore = { locales.applicationLocales = kept },
                readBack = { assertEquals("language put back", kept.toLanguageTags(), locales.applicationLocales.toLanguageTags()) })
        }

        private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }.trim()

        /** The one MainActivity Android reports resumed, or null while there is none (between instances). */
        fun resumedMainOrNull(): MainActivity? {
            var found: MainActivity? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().singleOrNull()
            }
            return found
        }

        private fun resumedMain(): MainActivity {
            val deadline = SystemClock.elapsedRealtime() + REBUILT_MS
            while (true) {
                resumedMainOrNull()?.let { return it }
                if (SystemClock.elapsedRealtime() >= deadline) throw AssertionError("prerequisite: MainActivity resumed")
                SystemClock.sleep(50)
            }
        }

        private fun configuration(activity: MainActivity): Configuration {
            var config: Configuration? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync { config = Configuration(activity.resources.configuration) }
            return checkNotNull(config)
        }

        /** The new MainActivity, once Android has resumed one other than [before] showing what [wanted] asks. */
        private fun rebuilt(change: SystemChange, before: MainActivity, wanted: (Configuration) -> Boolean): MainActivity {
            val deadline = SystemClock.elapsedRealtime() + REBUILT_MS
            while (true) {
                val now = resumedMainOrNull()
                if (now != null && now !== before && wanted(configuration(now))) return now
                if (SystemClock.elapsedRealtime() >= deadline) {
                    throw AssertionError("prerequisite: the ${change.label} change rebuilt MainActivity under the new " +
                        "configuration within ${REBUILT_MS / 1_000} s")
                }
                SystemClock.sleep(50)
            }
        }
    }
}
