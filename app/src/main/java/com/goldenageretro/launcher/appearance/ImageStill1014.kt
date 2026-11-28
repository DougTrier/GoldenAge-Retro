/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Read only the verified frozen output. The decoder is bounded; animated originals show a labelled still. */
@Composable
internal fun ImageStill1014(theme: Theme, ready: ImagePrepared1006) {
    val bitmap by produceState<Bitmap?>(null, ready) {
        value = withContext(Dispatchers.IO) { imageGuard1014<Bitmap?>(null) { imageStill1014(ready) } }
    }
    val shown = bitmap
    Copy(stringResource(R.string.image1014_preview), theme, MetricRole.CAPTION)
    if (shown == null) Copy(stringResource(R.string.image1014_preview_unavailable), theme, MetricRole.CAPTION)
    else Image(shown.asImageBitmap(), stringResource(R.string.image1014_preview),
        Modifier.fillMaxWidth().height((theme.metric(MetricRole.ACTION) * PREVIEW_ACTIONS1014).dp),
        contentScale = ContentScale.Fit)
}

private fun imageStill1014(ready: ImagePrepared1006): Bitmap? {
    val output = ready.output
    val bytes = ByteArrayOutputStream(output.blob.size.toInt()).also { output.blob.copyVerifiedTo(it) }.toByteArray()
    var sample = 1
    while (maxOf(output.description.width, output.description.height) / sample > PREVIEW_SIDE1014) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}

private const val PREVIEW_SIDE1014 = 512
private const val PREVIEW_ACTIONS1014 = 3
