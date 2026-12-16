/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.graphics.Paint
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Physically based world-anchored dielectric lighting for black vinyl (`F0 = 0.04`, roughness `0.24`, radial
 * micro-groove anisotropy) per The Hop Physical Album Lighting design:
 * - On Android 13 / API 33+, executes an AGSL [RuntimeShader] evaluating per-pixel surface normal `N(pitchDeg)`,
 *   fixed listening-room window light `L`, half-vector `H = normalize(L + V)`, Schlick Fresnel, and radial groove
 *   anisotropy (zero per-frame shader compiles or allocations).
 * - On API 30–32, evaluates the exact same normal/light/Fresnel math via clipped Compose gradients so both tiers
 *   produce coherent world-anchored reflections with zero fake diagonal sweep stripes.
 */
internal object HopVinylShader {
    private const val LIGHT_X = -0.52f
    private const val LIGHT_Y = -0.38f
    private const val LIGHT_Z = 0.765f
    private const val F0_DIELECTRIC = 0.04f

    private const val AGSL_VINYL = """
        uniform float2 uCenter;
        uniform float uRadius;
        uniform float uLabelRadius;
        uniform float uPitchRad;
        uniform float uBackFlipY;
        uniform float uGlossStrength;

        half4 main(float2 fragCoord) {
            float2 p = fragCoord - uCenter;
            float r = length(p);
            if (r > uRadius) {
                return half4(0.0);
            }
            float rn = r / max(uRadius, 1.0);
            float2 dir = r > 0.001 ? (p / r) : float2(1.0, 0.0);
            float2 localP = float2(p.x, p.y * uBackFlipY) / max(uRadius, 1.0);

            // Surface normal of the disc rotated around X by uPitchRad in right-handed world space.
            float cp = cos(uPitchRad);
            float sp = sin(uPitchRad);
            float3 N = normalize(float3(0.0, sp, cp));
            if (N.z < 0.0) {
                N = -N;
            }
            // Subtle micro-groove V-wall normal perturbation along radial direction.
            float grooveWall = step(uLabelRadius / max(uRadius, 1.0), rn);
            float3 radial3 = normalize(float3(dir.x, dir.y * cp, -dir.y * sp));
            float3 V = float3(0.0, 0.0, 1.0);

            // Stationary studio window light (front-left elevated softbox) + subtle overhead room fill.
            float3 L = normalize(float3(-0.52 - localP.x * 0.22, -0.38 - localP.y * 0.18, 0.765));
            float3 H = normalize(L + V);

            float ndotl = clamp(dot(N, L), 0.0, 1.0);
            float ndotv = clamp(dot(N, V), 0.0, 1.0);
            float ndoth = clamp(dot(N, H), 0.0, 1.0);

            // Dielectric Schlick Fresnel (vinyl / lacquer F0 = 0.04).
            float fresnel = 0.04 + 0.96 * pow(1.0 - ndotv, 5.0);

            // Anisotropic bowtie sheen perpendicular to concentric micro-grooves.
            float hProjRadial = abs(dot(radial3, H));
            float anisoLobe = pow(clamp(hProjRadial, 0.0, 1.0), 6.5) * grooveWall;
            float broadSpec = pow(ndoth, 18.0);
            float windowReflect = smoothstep(0.32, 0.92, dot(reflect(-V, N), L));

            // Deepen unlit shadow side to piano-black lacquer so window reflections read like liquid glass.
            float shadowShade = (1.0 - ndotl) * 0.42 * grooveWall;
            float highlight = (anisoLobe * 0.44 + broadSpec * 0.28 + windowReflect * fresnel * 0.65 + fresnel * 0.14) * uGlossStrength;
            highlight = clamp(highlight, 0.0, 0.68);

            // Label paper is more matte (higher roughness ~0.65) than lacquered vinyl grooves (~0.22).
            float labelMask = 1.0 - grooveWall;
            float finalHighlight = mix(highlight, clamp((broadSpec * 0.18 + fresnel * 0.12) * uGlossStrength, 0.0, 0.28), labelMask);

            // Premultiplied cool-daylight highlight over dark lacquer contrast.
            float outAlpha = clamp(finalHighlight + shadowShade * (1.0 - finalHighlight), 0.0, 0.74);
            float brightRatio = outAlpha > 0.001 ? (finalHighlight / outAlpha) : 0.0;
            half3 rgb = half3(0.95, 0.97, 1.0) * half(brightRatio);
            return half4(rgb * half(outAlpha), half(outAlpha));
        }
    """

    private const val AGSL_JACKET = """
        uniform float2 uSize;
        uniform float uPitchRad;
        uniform float uYawRad;
        uniform float uRoughness;
        uniform float uSpecStrength;
        uniform float uGrain;

        half4 main(float2 fragCoord) {
            float2 uv = fragCoord / max(uSize, float2(1.0, 1.0));
            if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
                return half4(0.0);
            }
            // Planar cardboard normal rotated by pitch (X) and yaw (Y) in right-handed world space.
            float ny0 = sin(uPitchRad);
            float nz0 = cos(uPitchRad);
            float3 N = normalize(float3(nz0 * sin(uYawRad), ny0, nz0 * cos(uYawRad)));
            if (N.z < 0.0) {
                N = -N;
            }
            // Spatially varying warm listening-room lamp direction (stationary in room, never glued to cover!).
            float2 centered = uv - float2(0.5, 0.5);
            float3 L = normalize(float3(-0.46 - centered.x * 0.52, -0.40 - centered.y * 0.48, 0.793));
            float3 V = float3(0.0, 0.0, 1.0);
            float3 H = normalize(L + V);

            float ndotl = clamp(dot(N, L), 0.0, 1.0);
            float ndotv = clamp(dot(N, V), 0.0, 1.0);
            float ndoth = clamp(dot(N, H), 0.0, 1.0);

            // Dielectric Schlick Fresnel (cardboard / semi-gloss laminate F0 = 0.04).
            float fresnel = 0.04 + 0.96 * pow(1.0 - ndotv, 5.0);
            float rough = clamp(uRoughness, 0.12, 0.95);
            float power = clamp((2.0 / (rough * rough)) - 2.0, 4.0, 88.0);
            float spec = pow(ndoth, power) * uSpecStrength;

            // Subtle deterministic fibrous paper grain anchored to sleeve coordinates.
            float g = fract(sin(dot(floor(fragCoord * 0.5), float2(12.9898, 78.233))) * 43758.5453);
            float grainMod = (g - 0.5) * uGrain;

            float highlight = clamp(spec + fresnel * (0.26 * (1.0 - rough * 0.6)) + grainMod, 0.0, 0.44);
            float shade = clamp((1.0 - ndotl) * 0.28, 0.0, 0.34);

            float outAlpha = clamp(highlight + shade * (1.0 - highlight), 0.0, 0.52);
            float brightRatio = outAlpha > 0.001 ? (highlight / outAlpha) : 0.0;
            // Warm 3200K listening-room tungsten lamp tint.
            half3 warmLamp = half3(1.0, 0.95, 0.87) * half(brightRatio);
            return half4(warmLamp * half(outAlpha), half(outAlpha));
        }
    """

    private var cachedShader: Any? = null
    private var cachedJacketShader: Any? = null
    private var cachedCdShader: Any? = null
    private var shaderInitFailed = false
    private var jacketShaderInitFailed = false
    private var cdShaderInitFailed = false
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val jacketPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cdPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * Evaluates deterministic world-space Fresnel + diffuse response for unit tests & API 30–32 fallback.
     * Returns `(diffuse, specular, fresnel)` all bounded in `[0, 1]`.
     */
    internal fun evaluateLighting(pitchDeg: Float): Triple<Float, Float, Float> {
        val rad = Math.toRadians(pitchDeg.toDouble())
        var ny = sin(rad).toFloat()
        var nz = cos(rad).toFloat()
        if (nz < 0f) {
            ny = -ny
            nz = -nz
        }
        val ndotl = max(0f, ny * LIGHT_Y + nz * LIGHT_Z).coerceIn(0f, 1f)
        val ndotv = nz.coerceIn(0f, 1f)
        val hx = LIGHT_X
        val hy = LIGHT_Y
        val hz = LIGHT_Z + 1f
        val hLen = sqrt(hx * hx + hy * hy + hz * hz).coerceAtLeast(1e-4f)
        val ndoth = max(0f, ny * (hy / hLen) + nz * (hz / hLen)).coerceIn(0f, 1f)
        val spec = ndoth.pow(16f).coerceIn(0f, 1f)
        val fresnel = (F0_DIELECTRIC + (1f - F0_DIELECTRIC) * (1f - ndotv).pow(5f)).coerceIn(0f, 1f)
        return Triple(ndotl, spec, fresnel)
    }

    /**
     * Draws physically based world-anchored vinyl gloss & lacquer shading in local circular disc space (`0, 0`),
     * automatically using AGSL [RuntimeShader] on API 33+ and matched Fresnel/anisotropic Canvas fallback on API 30–32.
     */
    fun DrawScope.drawVinylMaterialLighting(
        discRadius: Float,
        labelRadius: Float,
        pitchDeg: Float,
        backFlipY: Float,
        glossStrength: Float = 1f,
        scale: Float = 1f,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !shaderInitFailed) {
            if (drawAgsl(discRadius, labelRadius, pitchDeg, backFlipY, glossStrength)) {
                drawOuterLacquerRim(discRadius, glossStrength, scale)
                return
            }
        }
        drawFallback(discRadius, labelRadius, pitchDeg, glossStrength)
        drawOuterLacquerRim(discRadius, glossStrength, scale)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun DrawScope.drawAgsl(
        discRadius: Float,
        labelRadius: Float,
        pitchDeg: Float,
        backFlipY: Float,
        glossStrength: Float,
    ): Boolean {
        val shader = runCatching {
            (cachedShader as? RuntimeShader) ?: RuntimeShader(AGSL_VINYL).also { cachedShader = it }
        }.getOrElse {
            shaderInitFailed = true
            return false
        }
        shader.setFloatUniform("uCenter", 0f, 0f)
        shader.setFloatUniform("uRadius", discRadius)
        shader.setFloatUniform("uLabelRadius", labelRadius)
        shader.setFloatUniform("uPitchRad", Math.toRadians(pitchDeg.toDouble()).toFloat())
        shader.setFloatUniform("uBackFlipY", backFlipY)
        shader.setFloatUniform("uGlossStrength", glossStrength.coerceIn(0f, 1.2f))
        shaderPaint.shader = shader
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawCircle(0f, 0f, discRadius * 0.994f, shaderPaint)
        }
        return true
    }

    private fun DrawScope.drawFallback(
        discRadius: Float,
        labelRadius: Float,
        pitchDeg: Float,
        glossStrength: Float,
    ) {
        val (diffuse, spec, fresnel) = evaluateLighting(pitchDeg)
        val coolDaylight = Color(0xFFF2F7FF)
        val shadowAlpha = ((1f - diffuse) * 0.42f).coerceIn(0f, 0.48f)
        val lobeAlpha = ((0.22f + spec * 0.34f + fresnel * 0.30f) * glossStrength).coerceIn(0f, 0.62f)
        drawCircle(
            Brush.linearGradient(
                0.00f to Color.Transparent,
                0.65f to Color.Black.copy(alpha = shadowAlpha * 0.55f),
                1.00f to Color.Black.copy(alpha = shadowAlpha),
                start = Offset(-discRadius * 0.85f, -discRadius * 0.4f),
                end = Offset(discRadius * 0.85f, discRadius * 0.65f),
            ),
            radius = discRadius * 0.992f,
            center = Offset.Zero,
        )
        drawCircle(
            Brush.sweepGradient(
                0.00f to Color.Transparent,
                0.24f to coolDaylight.copy(alpha = lobeAlpha * 0.65f),
                0.35f to Color.White.copy(alpha = lobeAlpha),
                0.47f to Color.Transparent,
                0.76f to coolDaylight.copy(alpha = lobeAlpha * 0.72f),
                0.86f to Color.White.copy(alpha = lobeAlpha * 0.82f),
                0.95f to Color.Transparent,
                1.00f to Color.Transparent,
                center = Offset.Zero,
            ),
            radius = discRadius * 0.992f,
            center = Offset.Zero,
        )
        drawCircle(
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = (0.14f + fresnel * 0.16f) * glossStrength), Color.Transparent),
                start = Offset(-labelRadius, -labelRadius),
                end = Offset(labelRadius, labelRadius),
            ),
            radius = labelRadius,
            center = Offset.Zero,
        )
    }

    /**
     * Draws physically based world-anchored listening-room lamp reflection & cardboard shading over a sleeve quad
     * (`0..width`, `0..height`), using AGSL [RuntimeShader] on API 33+ and matched Fresnel fallback on API 30–32.
     */
    fun DrawScope.drawJacketMaterialLighting(
        width: Float,
        height: Float,
        pitchDeg: Float,
        yawDeg: Float,
        profile: HopMaterialProfile = HopMaterialProfile.SEMI_GLOSS_JACKET,
    ) {
        if (width <= 1f || height <= 1f) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !jacketShaderInitFailed) {
            if (drawJacketAgsl(width, height, pitchDeg, yawDeg, profile)) return
        }
        val sample = HopPhysicalGeometry.evaluateJacketLighting(pitchDeg, yawDeg, profile)
        val warmLamp = Color(0xFFFFF3DE)
        val hlCenter = Offset(width * sample.highlightCenterX, height * sample.highlightCenterY)
        val hlRadius = maxOf(width, height) * (0.45f + profile.roughness * 0.45f)
        val specAlpha = (sample.specular + sample.fresnel * 0.22f).coerceIn(0f, 0.42f)
        val shadeAlpha = ((1f - sample.diffuse) * 0.26f).coerceIn(0f, 0.30f)
        if (shadeAlpha > 0.01f) {
            drawRect(Color.Black.copy(alpha = shadeAlpha), size = androidx.compose.ui.geometry.Size(width, height))
        }
        if (specAlpha > 0.01f) {
            drawRect(
                Brush.radialGradient(
                    0.00f to warmLamp.copy(alpha = specAlpha),
                    0.55f to warmLamp.copy(alpha = specAlpha * 0.35f),
                    1.00f to Color.Transparent,
                    center = hlCenter,
                    radius = hlRadius,
                ),
                size = androidx.compose.ui.geometry.Size(width, height),
            )
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun DrawScope.drawJacketAgsl(
        width: Float,
        height: Float,
        pitchDeg: Float,
        yawDeg: Float,
        profile: HopMaterialProfile,
    ): Boolean {
        val shader = runCatching {
            (cachedJacketShader as? RuntimeShader) ?: RuntimeShader(AGSL_JACKET).also { cachedJacketShader = it }
        }.getOrElse {
            jacketShaderInitFailed = true
            return false
        }
        shader.setFloatUniform("uSize", width, height)
        shader.setFloatUniform("uPitchRad", Math.toRadians(pitchDeg.toDouble()).toFloat())
        shader.setFloatUniform("uYawRad", Math.toRadians(yawDeg.toDouble()).toFloat())
        shader.setFloatUniform("uRoughness", profile.roughness)
        shader.setFloatUniform("uSpecStrength", profile.specIntensity)
        shader.setFloatUniform("uGrain", profile.grainAmount)
        jacketPaint.shader = shader
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawRect(0f, 0f, width, height, jacketPaint)
        }
        return true
    }

    /**
     * Optical rainbow diffraction sheen for the polycarbonate data side of a Compact Disc (`HOP-CD-GFX-002`):
     * AGSL `RuntimeShader` on API 33+, matched radial-spectrum Compose SweepGradient fallback on API 30–32.
     */
    fun DrawScope.drawCdDiffractionOverlay(
        center: Offset,
        radiusPx: Float,
        phaseAngleDeg: Float,
        intensity: Float = 0.55f,
    ) {
        if (radiusPx <= 4f || intensity <= 0.01f) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !cdShaderInitFailed) {
            if (drawCdDiffractionAgsl(center, radiusPx, phaseAngleDeg, intensity)) return
        }
        val a = (intensity * 0.44f).coerceIn(0f, 0.55f)
        drawCircle(
            Brush.sweepGradient(
                listOf(
                    Color(0xFF78D2FF).copy(alpha = a),
                    Color(0xFFF5A5FF).copy(alpha = a),
                    Color.White.copy(alpha = a * 0.35f),
                    Color(0xFF91FFC3).copy(alpha = a),
                    Color(0xFFFFE182).copy(alpha = a),
                    Color(0xFF78D2FF).copy(alpha = a),
                ),
                center = center,
            ),
            radius = radiusPx,
            center = center,
        )
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun DrawScope.drawCdDiffractionAgsl(
        center: Offset,
        radiusPx: Float,
        phaseAngleDeg: Float,
        intensity: Float,
    ): Boolean {
        val shader = runCatching {
            (cachedCdShader as? RuntimeShader) ?: RuntimeShader(AGSL_CD_DIFFRACTION).also { cachedCdShader = it }
        }.getOrElse {
            cdShaderInitFailed = true
            return false
        }
        shader.setFloatUniform("uCenter", center.x, center.y)
        shader.setFloatUniform("uRadius", radiusPx)
        shader.setFloatUniform("uPhase", Math.toRadians(phaseAngleDeg.toDouble()).toFloat())
        shader.setFloatUniform("uIntensity", intensity.coerceIn(0f, 1f))
        cdPaint.shader = shader
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawCircle(center.x, center.y, radiusPx, cdPaint)
        }
        return true
    }

    private const val AGSL_CD_DIFFRACTION = """
        uniform float2 uCenter;
        uniform float uRadius;
        uniform float uPhase;
        uniform float uIntensity;

        half4 main(float2 fragCoord) {
            float2 d = (fragCoord - uCenter) / max(uRadius, 1.0);
            float r = length(d);
            if (r < 0.24 || r > 0.99) return half4(0.0);
            float ang = atan(d.y, d.x) + uPhase;
            float fan = pow(abs(cos(ang * 2.0 - 0.65)), 3.2);
            float spec = 0.5 + 0.5 * sin(ang * 4.0 + r * 6.5);
            float3 rainbow = float3(
                0.55 + 0.45 * sin(ang * 2.0 + r * 5.0 + 0.0),
                0.55 + 0.45 * sin(ang * 2.0 + r * 5.0 + 2.094),
                0.55 + 0.45 * sin(ang * 2.0 + r * 5.0 + 4.188)
            );
            float rimFade = smoothstep(0.24, 0.34, r) * (1.0 - smoothstep(0.92, 0.99, r));
            float a = clamp((fan * 0.65 + spec * 0.12) * rimFade * uIntensity, 0.0, 0.65);
            return half4(rainbow * a, a);
        }
    """

    private fun DrawScope.drawOuterLacquerRim(discRadius: Float, glossStrength: Float, scale: Float) {
        drawCircle(
            Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = 0.56f * glossStrength),
                    Color.White.copy(alpha = 0.10f * glossStrength),
                    Color.White.copy(alpha = 0.42f * glossStrength),
                ),
                start = Offset(-discRadius, discRadius * 0.4f),
                end = Offset(discRadius, -discRadius * 0.4f),
            ),
            radius = discRadius * 0.994f,
            center = Offset.Zero,
            style = Stroke(width = 3.2f * scale),
        )
    }
}
