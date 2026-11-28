/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.util.AtomicFile
import android.system.Os
import android.system.OsConstants
import android.util.LruCache
import android.util.Xml
import java.io.File
import java.io.IOException
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.goldenageretro.persistence.KeptAtomicFile

/** An installed icon pack: its package and the name it shows in Android. */
internal data class IconPack(val packageName: String, val label: String)

/**
 * The entries of an icon pack's `appfilter` (the de-facto format launchers read, THEMING.md "Installed Android icon
 * packs", a qualified subset): `<item component="ComponentInfo{package/class}" drawable="name"/>`. Each value is checked
 * strictly; anything else is skipped, never guessed. A class written relative (`.Main`) is completed with its package.
 */
internal object AppFilter {
    const val MAX_ITEMS = 20_000
    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val CLASS = Regex("\\.?[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")
    private val DRAWABLE = Regex("[a-z0-9_]{1,100}")

    /** `package/class` for a `ComponentInfo{...}` value, or null when it is not one exactly. */
    fun component(value: String?): String? {
        val inner = value?.trim()?.removePrefix("ComponentInfo{")?.removeSuffix("}")
            ?.takeIf { value.trim().startsWith("ComponentInfo{") && value.trim().endsWith("}") } ?: return null
        val pkg = inner.substringBefore('/', "")
        val cls = inner.substringAfter('/', "")
        if (!PACKAGE.matches(pkg) || !CLASS.matches(cls) || cls.length > 512 || pkg.length > 256) return null
        return "$pkg/${if (cls.startsWith(".")) pkg + cls else cls}"
    }

    fun drawable(value: String?): String? = value?.takeIf { DRAWABLE.matches(it) }

    /** Every valid entry of [parser], the first naming a component winning, at most [MAX_ITEMS]. */
    fun read(parser: XmlPullParser): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT && out.size < MAX_ITEMS) {
            if (event == XmlPullParser.START_TAG && parser.name == "item") {
                val component = component(parser.getAttributeValue(null, "component"))
                val drawable = drawable(parser.getAttributeValue(null, "drawable"))
                if (component != null && drawable != null) out.putIfAbsent(component, drawable)
            }
            event = parser.next()
        }
        return out
    }
}

/**
 * Installed icon packs for app icons (T87, INV-87; baseline 651). An icon is decoration only: the app it stands for, its
 * profile and how it opens never change. The person picks one pack for every app and may keep any app's own icon; an
 * app the pack does not draw keeps its own; a pack that is uninstalled leaves every app with its own icon, and
 * Appearance names the missing pack. A pack's map is read from its own compiled resources (or its `appfilter.xml`
 * asset, bounded), and its pictures from its resources; nothing of the pack runs.
 */
internal object IconPacks {
    /** The intent actions icon packs declare to launchers. */
    val ACTIONS = listOf("org.adw.launcher.THEMES", "com.gau.go.launcherex.theme", "com.novalauncher.THEME",
        "com.teslacoilsw.launcher.THEME", "com.anddoes.launcher.THEME")
    private const val MAX_ASSET = 2 * 1024 * 1024
    private val maps = LruCache<String, Map<String, String>>(4)
    internal val ownMonitor1001 = Any()
    private val choices = ownMonitor1001
    private val changes984 = MutableStateFlow(0L)
    val changes = changes984.asStateFlow()

    fun installed(context: Context): List<IconPack> {
        val pm = context.packageManager
        val seen = LinkedHashMap<String, IconPack>()
        for (action in ACTIONS) {
            val found = try { pm.queryIntentActivities(Intent(action), 0) } catch (_: RuntimeException) { emptyList() }
            for (info in found) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == context.packageName) continue
                seen.getOrPut(pkg) { IconPack(pkg, info.loadLabel(pm).toString().take(60)) }
            }
        }
        return seen.values.sortedBy { it.label.lowercase() }
    }

    private fun file(context: Context, name: String): AtomicFile {
        require(name == "icon-pack" || name == "icon-pack-own")
        val root = context.applicationContext.filesDir
        if (!Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) throw IOException("Unavailable icon choice folder")
        val base = File(root, name)
        for (field in listOf(base, File(base.path + ".new"), File(base.path + ".bak"))) {
            val path = field.toPath()
            val plain = try {
                Files.notExists(path, NOFOLLOW_LINKS) ||
                    (Files.isRegularFile(path, NOFOLLOW_LINKS) && Os.lstat(field.absolutePath).st_nlink == 1L)
            } catch (error: android.system.ErrnoException) { throw IOException("Unavailable icon choice", error) }
            if (!plain) throw IOException("Unavailable icon choice path")
        }
        return KeptAtomicFile(base)
    }

    /** Bounded legacy read before the appearance lock; never repairs or rewrites the old preference. */
    fun legacyDependency984(context: Context): IconDependencyRead984 = synchronized(choices) {
        try {
            val target = file(context, "icon-pack")
            val bytes = LegacyIconSource997.read(target.baseFile)
            val raw = String(bytes, Charsets.UTF_8)
            if (!bytes.contentEquals(raw.toByteArray(Charsets.UTF_8))) throw IOException("Invalid icon choice")
            IconDependencyRead984.Known(IconDependency984(raw.trim().ifEmpty { null }))
        } catch (_: IOException) { IconDependencyRead984.Unavailable }
          catch (_: SecurityException) { IconDependencyRead984.Unavailable }
          catch (_: IllegalArgumentException) { IconDependencyRead984.Unavailable }
    }

    /** Explicit desired appearance choice first; an unavailable pack still falls back to app-own artwork. */
    fun chosen(context: Context): String? = synchronized(choices) {
        val desired = Appearance.iconDependency984(context)
        if (desired != null) return@synchronized desired.packageName
        (legacyDependency984(context) as? IconDependencyRead984.Known)?.choice?.packageName
    }

    fun choose(context: Context, packageName: String?): Boolean = synchronized(choices) {
        val choice = try { IconDependency984(packageName) } catch (_: IllegalArgumentException) { return@synchronized false }
        val accepted = Appearance.chooseIcon984(context, choice) ?: write(context, "icon-pack", packageName.orEmpty())
        if (accepted) changes984.value++
        accepted
    }

    /** The apps the person keeps on their own icon, as `package/class`. */
    fun ownIcons(context: Context): Set<String> = synchronized(choices) {
        try { readOwn(context) } catch (_: IOException) { emptySet() }
            catch (_: SecurityException) { emptySet() }
    }

    internal fun readOwn(context: Context): Set<String> {
        val target = file(context, "icon-pack-own")
        val bytes = try { target.readFully() } catch (error: FileNotFoundException) {
            if (Files.notExists(target.baseFile.toPath(), NOFOLLOW_LINKS) &&
                Files.notExists(File(target.baseFile.path + ".bak").toPath(), NOFOLLOW_LINKS)) return emptySet()
            throw error
        }
        val text = String(bytes, Charsets.UTF_8)
        if (!bytes.contentEquals(text.toByteArray(Charsets.UTF_8)) ||
            text.lines().any { it.isNotBlank() && !it.contains('/') }) throw IOException("Invalid icon exceptions")
        return text.lines().filter { it.contains('/') }.toSet()
    }

    fun keepOwn(context: Context, component: ComponentName, own: Boolean): Boolean = synchronized(choices) {
        try {
            IconOwnEpochs1001.cell1001(context, component).advance1001()
            val key = component.flattenToString()
            val next = readOwn(context).let { if (own) it + key else it - key }
            write(context, "icon-pack-own", next.joinToString("\n")).also { if (it) changes984.value++ }
        } catch (_: IOException) { false }
          catch (_: SecurityException) { false }
    }


    /** Whether the chosen pack is installed; false when none is chosen. */
    fun chosenMissing(context: Context): Boolean {
        val pkg = chosen(context) ?: return false
        return installed(context).none { it.packageName == pkg }
    }

    /** Cache discrimination only, read off-main; never serialized or used as a launch target. */
    fun decoration984(context: Context, component: ComponentName): String = synchronized(choices) {
        val pkg = chosen(context).orEmpty()
        val version = try { context.packageManager.getPackageInfo(pkg, 0).longVersionCode }
            catch (_: PackageManager.NameNotFoundException) { -1L }
        val own = try { component.flattenToString() in readOwn(context) }
            catch (_: IOException) { true } catch (_: SecurityException) { true }
        "$pkg/$version/$own"
    }

    /**
     * The chosen pack's icon for [component] at [densityDpi], or null: no pack chosen, the pack is gone, the app keeps its
     * own icon, or the pack does not draw it. The caller then draws the app's own icon.
     */
    fun icon(context: Context, component: ComponentName, densityDpi: Int): Drawable? {
        val pkg = synchronized(choices) {
            val selected = chosen(context) ?: return null
            val own = try { readOwn(context) } catch (_: IOException) { return null }
                catch (_: SecurityException) { return null }
            if (component.flattenToString() in own) return null
            selected
        }
        val resources = try { context.packageManager.getResourcesForApplication(pkg) }
            catch (_: PackageManager.NameNotFoundException) { return null }
        val name = map(context, pkg, resources)["${component.packageName}/${component.className}"] ?: return null
        @Suppress("DiscouragedApi") // Icon packs name their pictures; a looked-up name is the format itself.
        val id = resources.getIdentifier(name, "drawable", pkg).takeIf { it != 0 } ?: return null
        return try { resources.getDrawableForDensity(id, densityDpi, null) } catch (_: Resources.NotFoundException) { null }
    }

    private fun map(context: Context, pkg: String, resources: Resources): Map<String, String> {
        val version = try { context.packageManager.getPackageInfo(pkg, 0).longVersionCode } catch (_: PackageManager.NameNotFoundException) { 0L }
        val key = "$pkg:$version"
        maps.get(key)?.let { return it }
        val read = readMap(pkg, resources)
        maps.put(key, read)
        return read
    }

    private fun readMap(pkg: String, resources: Resources): Map<String, String> {
        // An icon pack's appfilter lives in another app's resources, so it can only be found by name.
        @Suppress("DiscouragedApi")
        val xml = resources.getIdentifier("appfilter", "xml", pkg)
        if (xml != 0) {
            return try { resources.getXml(xml).use { AppFilter.read(it) } }
                catch (_: XmlPullParserException) { emptyMap() } catch (_: IOException) { emptyMap() }
                catch (_: Resources.NotFoundException) { emptyMap() }
        }
        return try {
            resources.assets.open("appfilter.xml").use { input ->
                val bytes = input.readNBytesBounded(MAX_ASSET) ?: return emptyMap()
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                parser.setInput(bytes.inputStream(), null)
                AppFilter.read(parser)
            }
        } catch (_: IOException) { emptyMap() } catch (_: XmlPullParserException) { emptyMap() }
    }

    private fun java.io.InputStream.readNBytesBounded(limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > limit) return null
            out.write(buffer, 0, n)
        }
    }

    private fun write(context: Context, name: String, text: String): Boolean = try {
        val target = file(context, name)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val stream = target.startWrite()
        try {
            stream.write(bytes); stream.fd.sync(); target.finishWrite(stream)
        } catch (error: IOException) { target.failWrite(stream); throw error }
        val directory = Os.open(checkNotNull(target.baseFile.parentFile).absolutePath,
            OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try {
            if (!OsConstants.S_ISDIR(Os.fstat(directory).st_mode)) throw IOException("Unavailable icon folder")
            Os.fsync(directory)
        } finally { Os.close(directory) }
        target.readFully().contentEquals(bytes)
    } catch (_: IOException) { false }
      catch (_: SecurityException) { false }
      catch (_: android.system.ErrnoException) { false }

}
