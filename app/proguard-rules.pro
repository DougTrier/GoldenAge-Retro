# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

# No broad keep rules. Add a narrowly justified rule only when shrinker evidence requires it.

# Preserve the public constructor used by the separately compiled runtime-identity caller.
# Baseline143 records the original optimized caller failure and candidate-specific qualification.
-keep,allowobfuscation class androidx.sqlite.driver.bundled.BundledSQLiteDriver {
    public <init>();
}
