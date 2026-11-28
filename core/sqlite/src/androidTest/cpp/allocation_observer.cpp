/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
#include <jni.h>
#include "sqlite3.h"

// Test-only observer links to the module's existing engine; it contains no SQLite copy.
extern "C" JNIEXPORT jint JNICALL
Java_com_goldenageretro_sqlite_NativeAllocation_enable(JNIEnv *, jobject) {
    return sqlite3_config(SQLITE_CONFIG_MEMSTATUS, 1);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_goldenageretro_sqlite_NativeAllocation_used(JNIEnv *, jobject) {
    return sqlite3_memory_used();
}
