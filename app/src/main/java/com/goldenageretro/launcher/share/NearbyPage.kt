/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

/**
 * The nearby page's HTML, as the other device's browser shows it (IMP-32.17, baseline 1063). No script, no outside
 * resource and nothing from the request is ever echoed: every shown value comes from this app and is escaped.
 */
internal object NearbyPage {
    fun codeForm(wrongTried: Boolean): String = shell("""
        <h1>Get Goldenage</h1>
        <p>Type the six-digit code shown on the Goldenage device.</p>
        ${if (wrongTried) "<p class=\"warn\">That code did not match. Check the number on the other device and try again.</p>" else ""}
        <form method="get" action="/c">
          <input name="code" inputmode="numeric" pattern="[0-9]{6}" maxlength="6" autocomplete="one-time-code" required autofocus aria-label="Six-digit code">
          <button type="submit">Continue</button>
        </form>
    """)

    fun closed(): String = shell("""
        <h1>Get Goldenage</h1>
        <p class="warn">Too many wrong codes. On the Goldenage device, start sharing again for a new code.</p>
    """)

    /** [report]: the link that opens the new copy to tell the sharing device it is installed (ShareReport). */
    fun download(userAgent: String?, facts: AppPackageFacts, fileSha256: String, name: String, report: String? = null): String {
        if (!android(userAgent)) return shell("""
            <h1>Goldenage is for Android</h1>
            <p>Goldenage is an app for Android phones and handhelds. Open this page on the Android device that should get it.</p>
        """)
        val size = "%.1f MB".format(java.util.Locale.ROOT, facts.bytes / 1_000_000.0)
        return shell("""
            <h1>Get Goldenage ${escape(facts.versionName)}</h1>
            <p><a class="button" href="${escape(name)}" download="${escape(name)}">Download Goldenage ($size)</a></p>
            <ol>
              <li>Download the file. If the browser says it can't be downloaded securely, choose Keep: this page is on
              your Wi-Fi, not the internet, and the fingerprints below check the file.</li>
              <li>Open it. If Android asks, allow this browser to install apps.</li>
              <li>Press Install. Nothing installs without it.</li>
              ${report?.let { "<li>Come back to this page and tell the other device it worked.</li>" } ?: ""}
            </ol>
            ${report?.let { """<p><a class="button" href="${escape(it)}">Tell the other device it's installed</a></p>
            <p>This opens the new Goldenage, which asks you first, then sends the other device the fingerprint of the copy it installed, and nothing else.</p>""" } ?: ""}
            <h2>Check the file</h2>
            <p>These match the Share Goldenage page on the other device.</p>
            <p class="mono">File: ${escape(AppPackage.grouped(fileSha256))}</p>
            ${facts.signers.firstOrNull()?.let { "<p class=\"mono\">Signed by: ${escape(AppPackage.grouped(it))}</p>" } ?: ""}
        """)
    }

    /** Android browsers say "Android" in their user agent; an iPhone or a PC is told the page is not for it. */
    fun android(userAgent: String?): Boolean = userAgent?.contains("Android", ignoreCase = false) == true

    fun escape(text: String): String = buildString(text.length) {
        for (c in text) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
            '"' -> append("&quot;"); '\'' -> append("&#39;"); else -> append(c)
        }
    }

    private fun shell(body: String) = """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="referrer" content="no-referrer"><title>Get Goldenage</title>
<style>
body{margin:0;padding:24px 16px;background:#0b1530;color:#f2ead8;font:17px/1.5 system-ui,sans-serif}
main{max-width:560px;margin:0 auto}
h1{color:#f0c060;font-size:26px;margin:0 0 12px}h2{color:#f0c060;font-size:19px;margin:28px 0 8px}
.button,button{display:inline-block;background:#f0c060;color:#0b1530;border:0;border-radius:12px;padding:14px 22px;
font:600 18px system-ui,sans-serif;text-decoration:none;margin-top:8px}
input{font:600 26px ui-monospace,monospace;letter-spacing:6px;width:9ch;padding:10px 12px;border-radius:10px;
border:2px solid #f0c060;background:#13214a;color:#f2ead8;margin-right:8px}
.warn{color:#ffb4a8}.mono{font:14px ui-monospace,monospace;word-break:break-all;color:#c9c2b0}
li{margin:6px 0}
</style></head><body><main>$body</main></body></html>"""
}
