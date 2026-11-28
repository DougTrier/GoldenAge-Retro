/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import androidx.annotation.RequiresApi
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** What the other device needs to join this device's hotspot: shown as Android's Wi-Fi QR code and as words. */
internal data class HotspotJoin(val ssid: String, val passphrase: String) {
    val qr: String get() = WifiQr.join(ssid, passphrase)
}

/**
 * The Wi-Fi QR code Android's and iOS's cameras read (ZXing's "WIFI:" syntax): `WIFI:T:WPA;S:<name>;P:<password>;;`,
 * with `\`, `;`, `,`, `"` and `:` escaped by a backslash.
 */
internal object WifiQr {
    fun join(ssid: String, passphrase: String): String = "WIFI:T:WPA;S:${escape(ssid)};P:${escape(passphrase)};;"

    fun escape(text: String): String = buildString(text.length) {
        for (c in text) { if (c == '\\' || c == ';' || c == ',' || c == '"' || c == ':') append('\\'); append(c) }
    }
}

/**
 * Where the nearby page may listen when there is no Wi-Fi network to join (IMP-32.17, baseline 1070): a hotspot this
 * device is making, or Android's own hotspot or tethering. Only a private IPv4 address on a Wi-Fi access point, Ethernet
 * or USB tethering interface; never a mobile data or VPN interface, which can also carry a private address (carrier NAT).
 * A name alone does not say which: on the Android emulator, mobile data is `eth0` (baseline 1070, found by
 * `NearbyHotspot1070Test`). So the interfaces Android itself reports as cellular or VPN are excluded first, and the
 * names below are a second guard.
 */
internal object LocalInterfaces {
    /** Interface name beginnings for Wi-Fi access points, Ethernet and USB tethering on Android devices. */
    private val SERVING = listOf("ap", "swlan", "softap", "wlan", "wifi", "eth", "rndis", "usb")
    /** Mobile data and VPN: never served on, whatever address they hold. */
    private val NEVER = listOf("rmnet", "ccmni", "pdp", "v4-", "clat", "tun", "ppp", "dummy", "ipsec", "seth", "lo")

    /** The first acceptable address among (interface name, its IPv4 addresses), or null; [never]: Android's mobile ones. */
    fun pick(interfaces: List<Pair<String, List<Inet4Address>>>, never: Set<String> = emptySet()): Inet4Address? = interfaces
        .filter { (name, _) -> name !in never && NEVER.none { name.startsWith(it) } && SERVING.any { name.startsWith(it) } }
        .flatMap { it.second }
        .firstOrNull { it.isSiteLocalAddress }

    /** Interfaces of networks Android reports as cellular or VPN: never served on (INV-677). */
    @Suppress("DEPRECATION") // allNetworks: the one public list of every network, current and not.
    fun mobile(context: Context): Set<String> {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return emptySet()
        return manager.allNetworks.mapNotNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
                manager.getLinkProperties(network)?.interfaceName else null
        }.toSet()
    }

    /** Where to serve without a joined Wi-Fi: Android's own hotspot or tethering, never mobile data. */
    fun serving(context: Context): Inet4Address? = pick(current(), mobile(context))

    /** The device's interfaces that are up, with their IPv4 addresses. */
    fun current(): List<Pair<String, List<Inet4Address>>> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .map { nif -> nif.name to nif.inetAddresses.toList().filterIsInstance<Inet4Address>() }
    } catch (_: java.net.SocketException) { emptyList() }

    /** An address that appeared since [before]: the hotspot just made, not a network the device was already on. */
    fun appeared(before: Set<InetAddress>, now: List<Pair<String, List<Inet4Address>>>, never: Set<String> = emptySet()): Inet4Address? =
        pick(now.map { (name, list) -> name to list.filter { it !in before } }, never)
}

/** Android's local-only hotspot (Android 13+, NEARBY_WIFI_DEVICES never for location): fresh name and password each time. */
internal class LocalHotspot(private val context: Context, private val handler: Handler) {
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    /** Starts it; exactly one of [started] or [failed] is called, and [stopped] if Android or the person ends it later. */
    @SuppressLint("MissingPermission") // Asked by the panel before Start; a refusal never reaches here.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun start(started: (HotspotJoin) -> Unit, failed: (Int) -> Unit, stopped: () -> Unit) {
        val wifi = context.getSystemService(WifiManager::class.java) ?: return failed(WifiManager.LocalOnlyHotspotCallback.ERROR_GENERIC)
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(held: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = held
                    val config = held.softApConfiguration
                    val ssid = config.wifiSsid?.toString()?.removeSurrounding("\"")
                    val pass = config.passphrase
                    if (ssid.isNullOrEmpty() || pass.isNullOrEmpty()) { close(); failed(ERROR_NO_CREDENTIALS) }
                    else started(HotspotJoin(ssid, pass))
                }
                override fun onStopped() { reservation = null; stopped() }
                override fun onFailed(reason: Int) { reservation = null; failed(reason) }
            }, handler)
        } catch (_: SecurityException) { failed(ERROR_NOT_ALLOWED) }
        catch (_: IllegalStateException) { failed(WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE) }
    }

    fun close() { runCatching { reservation?.close() }; reservation = null }

    companion object {
        /** Ours, beside Android's ERROR_* codes (0 to 3): Android gave no name or password. */
        const val ERROR_NO_CREDENTIALS = 100
        /** Ours: the permission was taken away between the question and the start. */
        const val ERROR_NOT_ALLOWED = 101
        /** Ours: the hotspot started but no access point address came up within five seconds. */
        const val ERROR_NO_ADDRESS = 102
    }
}
