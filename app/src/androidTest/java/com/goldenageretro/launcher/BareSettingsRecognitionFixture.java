/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher;

import java.io.FileDescriptor;
import java.io.PrintWriter;

/**418 test-only exact owner phrase; no audio, network or production capture substitution. */
public final class BareSettingsRecognitionFixture extends AppsRecognitionFixture {
    private volatile String words = "Settings";

    @Override
    protected String resultWords() {
        return words;
    }

    @Override
    protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        // Only fixed regression vocabulary, configured after native capture starts and before its release.
        for (String arg : args) {
            if (arg.equals("settings418-phrase=settings")) words = "Settings";
            if (arg.equals("settings418-phrase=android-settings")) words = "Android Settings";
            if (arg.equals("settings418-phrase=go-settings")) words = "Go Settings";
            if (arg.equals("settings418-phrase=go-to-android-settings")) words = "Go to Android Settings";
            if (arg.equals("settings418-phrase=go-to-settings")) words = "Go To Settings";
        }
        super.dump(fd, writer, args);
        writer.println("SETTINGS418_WORDS=" + words);
    }
}
