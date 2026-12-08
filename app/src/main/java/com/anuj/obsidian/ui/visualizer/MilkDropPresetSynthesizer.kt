package com.anuj.obsidian.ui.visualizer

import androidx.compose.ui.graphics.Color
import java.util.Locale

private val SAFE_PRESET_FILENAME_REGEX = Regex("[^a-zA-Z0-9_-]")

enum class MilkDropArchetype(val displayName: String, val subtitle: String) {
    NEBULA_VORTEX("Nebula Vortex", "Spiral gravity well with bass zoom & orbital shapes"),
    GEOMETRIC_KALEIDOSCOPE("Kaleidoscope", "Symmetric polygon mirrors with treble shimmer"),
    ACID_TUNNEL("Acid Tunnel", "High-velocity radial hyperspace warp vectors"),
    FRACTAL_MANDALA("Fractal Mandala", "Sacred harmonic interference rings & lotus petals"),
    SOLAR_PLASMA("Solar Plasma", "Liquid thermal turbulence with corona flares"),
    CYBER_LATTICE("Cyber Lattice", "Neon vector grid with scanline bass shockwaves")
}

enum class MilkDropShaderTemplate(val displayName: String) {
    NONE("Classic Fixed Pipeline"),
    CHROMATIC_PRISM("Chromatic Prism"),
    KALEIDO_MIRROR("Kaleido Mirror"),
    LIQUID_PLASMA("Liquid Plasma"),
    CYBER_SCAN("Cyber Scanline")
}

data class MilkDropSynthesisParams(
    val presetName: String = "Obsidian Nebula",
    val author: String = "Obsidian Procedural Studio",
    val archetype: MilkDropArchetype = MilkDropArchetype.NEBULA_VORTEX,
    val shaderTemplate: MilkDropShaderTemplate = MilkDropShaderTemplate.CHROMATIC_PRISM,
    val primaryColor: Color = Color(0xFF00E5FF),
    val secondaryColor: Color = Color(0xFFFF2A85),
    val accentColor: Color = Color(0xFFFFD700),
    val decay: Float = 0.965f,
    val gammaAdj: Float = 1.92f,
    val echoZoom: Float = 1.007f,
    val echoAlpha: Float = 0.42f,
    val echoOrientation: Int = 3,
    val zoomBase: Float = 1.022f,
    val bassZoomGain: Float = 0.055f,
    val rotSpeed: Float = 0.018f,
    val midRotGain: Float = 0.025f,
    val warpAmount: Float = 0.42f,
    val waveScale: Float = 1.35f,
    val waveMode: Int = 1,
    val beatSensitivity: Float = 1.15f,
    val meshCols: Int = 32,
    val meshRows: Int = 24,
    val softCutSeconds: Float = 2.5f,
    val shapeSides: Int = 6,
    val syncAlbumPalette: Boolean = true
)

/**
 * Procedural MilkDrop v2 (`.milk`) Preset Synthesizer & GLES3 Shader Generator.
 * Outputs `projectm-eval` compliant `[preset00]` INI blocks using `Locale.US` formatting
 * so decimal points remain invariant across all device locales.
 */
object MilkDropPresetSynthesizer {

    fun defaultParamsForArchetype(
        archetype: MilkDropArchetype,
        primaryColor: Color = Color(0xFF00E5FF),
        secondaryColor: Color = Color(0xFFFF2A85),
        accentColor: Color = Color(0xFFFFD700)
    ): MilkDropSynthesisParams {
        return when (archetype) {
            MilkDropArchetype.NEBULA_VORTEX -> MilkDropSynthesisParams(
                presetName = "Obsidian Nebula Vortex",
                archetype = archetype,
                shaderTemplate = MilkDropShaderTemplate.CHROMATIC_PRISM,
                primaryColor = primaryColor,
                secondaryColor = secondaryColor,
                accentColor = accentColor,
                decay = 0.972f,
                zoomBase = 1.028f,
                bassZoomGain = 0.055f,
                rotSpeed = 0.022f,
                warpAmount = 0.48f,
                waveMode = 1,
                shapeSides = 8
            )
            MilkDropArchetype.GEOMETRIC_KALEIDOSCOPE -> MilkDropSynthesisParams(
                presetName = "Obsidian Kaleidoscope",
                archetype = archetype,
                shaderTemplate = MilkDropShaderTemplate.KALEIDO_MIRROR,
                primaryColor = primaryColor,
                secondaryColor = secondaryColor,
                accentColor = accentColor,
                decay = 0.958f,
                zoomBase = 1.012f,
                bassZoomGain = 0.045f,
                rotSpeed = -0.024f,
                warpAmount = 0.25f,
                waveMode = 0,
                shapeSides = 6
            )
            MilkDropArchetype.ACID_TUNNEL -> MilkDropSynthesisParams(
                presetName = "Obsidian Hyperspace Tunnel",
                archetype = archetype,
                shaderTemplate = MilkDropShaderTemplate.CHROMATIC_PRISM,
                primaryColor = primaryColor,
                secondaryColor = secondaryColor,
                accentColor = accentColor,
                decay = 0.962f,
                zoomBase = 1.055f,
                bassZoomGain = 0.085f,
                rotSpeed = 0.032f,
                warpAmount = 0.65f,
                waveMode = 2,
                shapeSides = 12
            )
            MilkDropArchetype.FRACTAL_MANDALA -> MilkDropSynthesisParams(
                presetName = "Obsidian Fractal Mandala",
                archetype = archetype,
                shaderTemplate = MilkDropShaderTemplate.KALEIDO_MIRROR,
                primaryColor = primaryColor,
                secondaryColor = secondaryColor,
                accentColor = accentColor,
                decay = 0.975f,
                zoomBase = 0.996f,
                bassZoomGain = 0.035f,
                rotSpeed = 0.014f,
                warpAmount = 0.36f,
                waveMode = 6,
                shapeSides = 16
            )
            MilkDropArchetype.SOLAR_PLASMA -> MilkDropSynthesisParams(
                presetName = "Obsidian Solar Plasma",
                archetype = archetype,
                shaderTemplate = MilkDropShaderTemplate.LIQUID_PLASMA,
                primaryColor = primaryColor,
                secondaryColor = secondaryColor,
                accentColor = accentColor,
                decay = 0.968f,
                zoomBase = 1.018f,
                bassZoomGain = 0.06f,
                rotSpeed = 0.011f,
                warpAmount = 0.78f,
                waveMode = 3,
                shapeSides = 24
            )
            MilkDropArchetype.CYBER_LATTICE -> MilkDropSynthesisParams(
                presetName = "Obsidian Cyber Lattice",
                archetype = archetype,
                shaderTemplate = MilkDropShaderTemplate.CYBER_SCAN,
                primaryColor = primaryColor,
                secondaryColor = secondaryColor,
                accentColor = accentColor,
                decay = 0.952f,
                zoomBase = 1.032f,
                bassZoomGain = 0.065f,
                rotSpeed = 0.004f,
                warpAmount = 0.18f,
                waveMode = 4,
                shapeSides = 4
            )
        }
    }

    fun injectAlbumPalette(
        params: MilkDropSynthesisParams,
        albumPrimary: Color,
        albumSecondary: Color,
        albumAccent: Color
    ): MilkDropSynthesisParams {
        if (!params.syncAlbumPalette) return params
        return params.copy(
            primaryColor = albumPrimary,
            secondaryColor = albumSecondary,
            accentColor = albumAccent
        )
    }

    fun synthesizePreset(params: MilkDropSynthesisParams): String {
        val sb = StringBuilder(2048)
        val safeDecay = params.decay.coerceIn(0.88f, 0.995f)
        val safeGamma = params.gammaAdj.coerceIn(1.0f, 3.0f)
        val safeZoom = params.zoomBase.coerceIn(0.90f, 1.15f)
        val safeBassZoom = params.bassZoomGain.coerceIn(0.0f, 0.25f)
        val safeRot = params.rotSpeed.coerceIn(-0.15f, 0.15f)
        val safeMidRot = params.midRotGain.coerceIn(0.0f, 0.15f)
        val safeWarp = params.warpAmount.coerceIn(0.0f, 1.5f)
        val safeWaveScale = params.waveScale.coerceIn(0.25f, 3.0f)
        val safeWaveMode = params.waveMode.coerceIn(0, 7)
        val safeSides = params.shapeSides.coerceIn(3, 32)

        fun fmt(key: String, value: Float) {
            sb.append(key).append('=').append(String.format(Locale.US, "%.6f", value)).append('\n')
        }

        sb.append("[preset00]\n")
        sb.append("fRating=5.000000\n")
        fmt("fGammaAdj", safeGamma)
        fmt("fDecay", safeDecay)
        fmt("fVideoEchoZoom", params.echoZoom.coerceIn(0.95f, 1.10f))
        fmt("fVideoEchoAlpha", params.echoAlpha.coerceIn(0.0f, 0.85f))
        sb.append("nVideoEchoOrientation=").append(params.echoOrientation.coerceIn(0, 3)).append('\n')
        sb.append("nWaveMode=").append(safeWaveMode).append('\n')
        sb.append("bAdditiveWaves=1\n")
        sb.append("bWaveDots=0\n")
        sb.append("bWaveThick=1\n")
        sb.append("bModWaveAlphaByVolume=1\n")
        sb.append("bMaximizeWaveColor=0\n")
        sb.append("bTexWrap=1\n")
        sb.append("bDarkenCenter=0\n")
        sb.append("bRedBlueStereo=0\n")
        sb.append("bBrighten=0\n")
        sb.append("bDarken=0\n")
        sb.append("bSolarize=0\n")
        sb.append("bInvert=0\n")
        sb.append("fWaveAlpha=1.000000\n")
        fmt("fWaveScale", safeWaveScale)
        sb.append("fWaveSmoothing=0.680000\n")
        sb.append("fWaveParam=0.000000\n")
        sb.append("fModWaveAlphaStart=0.720000\n")
        sb.append("fModWaveAlphaEnd=1.350000\n")
        sb.append("fWarpAnimSpeed=1.000000\n")
        sb.append("fWarpScale=1.331000\n")
        sb.append("fZoomExponent=1.000000\n")
        sb.append("fShader=").append(if (params.shaderTemplate == MilkDropShaderTemplate.NONE) "0.000000" else "1.000000").append('\n')
        fmt("zoom", safeZoom)
        fmt("rot", safeRot)
        sb.append("cx=0.500000\n")
        sb.append("cy=0.500000\n")
        sb.append("dx=0.000000\n")
        sb.append("dy=0.000000\n")
        fmt("warp", safeWarp)
        sb.append("sx=1.000000\n")
        sb.append("sy=1.000000\n")
        fmt("wave_r", params.primaryColor.red)
        fmt("wave_g", params.primaryColor.green)
        fmt("wave_b", params.primaryColor.blue)
        sb.append("wave_x=0.500000\n")
        sb.append("wave_y=0.500000\n")
        sb.append("ob_size=0.008000\n")
        fmt("ob_r", params.secondaryColor.red)
        fmt("ob_g", params.secondaryColor.green)
        fmt("ob_b", params.secondaryColor.blue)
        sb.append("ob_a=0.450000\n")
        sb.append("ib_size=0.004000\n")
        fmt("ib_r", params.accentColor.red)
        fmt("ib_g", params.accentColor.green)
        fmt("ib_b", params.accentColor.blue)
        sb.append("ib_a=0.350000\n")
        sb.append("nMotionVectorsX=24.000000\n")
        sb.append("nMotionVectorsY=18.000000\n")
        sb.append("mv_dx=0.000000\n")
        sb.append("mv_dy=0.000000\n")
        sb.append("mv_l=0.900000\n")
        fmt("mv_r", params.accentColor.red)
        fmt("mv_g", params.accentColor.green)
        fmt("mv_b", params.accentColor.blue)
        sb.append("mv_a=0.380000\n")

        // Custom harmonic shape 0
        sb.append("shapecode_0_enabled=1\n")
        sb.append("shapecode_0_sides=").append(safeSides).append('\n')
        sb.append("shapecode_0_additive=1\n")
        sb.append("shapecode_0_thickOutline=1\n")
        sb.append("shapecode_0_textured=0\n")
        sb.append("shapecode_0_num_inst=4\n")
        sb.append("shapecode_0_x=0.500000\n")
        sb.append("shapecode_0_y=0.500000\n")
        sb.append("shapecode_0_rad=0.200000\n")
        sb.append("shapecode_0_ang=0.000000\n")
        fmt("shapecode_0_r", params.primaryColor.red)
        fmt("shapecode_0_g", params.primaryColor.green)
        fmt("shapecode_0_b", params.primaryColor.blue)
        sb.append("shapecode_0_a=0.720000\n")
        fmt("shapecode_0_r2", params.secondaryColor.red)
        fmt("shapecode_0_g2", params.secondaryColor.green)
        fmt("shapecode_0_b2", params.secondaryColor.blue)
        sb.append("shapecode_0_a2=0.120000\n")
        fmt("shapecode_0_border_r", params.accentColor.red)
        fmt("shapecode_0_border_g", params.accentColor.green)
        fmt("shapecode_0_border_b", params.accentColor.blue)
        sb.append("shapecode_0_border_a=0.880000\n")

        sb.append("shape_0_per_frame1=ang = time*0.65 + instance*1.5708;\n")
        sb.append("shape_0_per_frame2=rad = 0.14 + 0.085*bass_att + 0.03*sin(time*1.4 + instance);\n")
        sb.append("shape_0_per_frame3=x = 0.5 + 0.16*cos(time*0.75 + instance*1.5708);\n")
        sb.append("shape_0_per_frame4=y = 0.5 + 0.16*sin(time*0.75 + instance*1.5708);\n")

        // Archetype-specific per_frame & per_pixel equations
        appendArchetypeEquations(sb, params, safeZoom, safeBassZoom, safeRot, safeMidRot, safeWarp)

        // GLES3-safe shader templates (verified against projectM 4.1.7 HLSL->GLES transpiler)
        appendShaderBlocks(sb, params.shaderTemplate)

        sb.append("author=").append(params.author.replace('\n', ' ')).append('\n')
        sb.append("name=").append(params.presetName.replace('\n', ' ')).append('\n')
        return sb.toString()
    }

    private fun appendArchetypeEquations(
        sb: StringBuilder,
        params: MilkDropSynthesisParams,
        safeZoom: Float,
        safeBassZoom: Float,
        safeRot: Float,
        safeMidRot: Float,
        safeWarp: Float
    ) {
        val us = Locale.US
        sb.append("per_frame_1=").append(
            String.format(us, "zoom = %.5f + %.5f*min(bass_att, 2.5) + 0.008*sin(time*0.8);", safeZoom, safeBassZoom)
        ).append('\n')
        sb.append("per_frame_2=").append(
            String.format(us, "rot = %.5f*sin(time*0.55) + %.5f*(mid_att - treb_att);", safeRot, safeMidRot)
        ).append('\n')
        sb.append("per_frame_3=").append(
            String.format(us, "warp = %.5f + 0.25*min(bass_att, 2.2);", safeWarp)
        ).append('\n')
        sb.append("per_frame_4=wave_r = min(1.0, max(0.0, wave_r + 0.18*sin(time*1.1 + bass)));\n")
        sb.append("per_frame_5=wave_g = min(1.0, max(0.0, wave_g + 0.18*sin(time*1.4 + mid)));\n")
        sb.append("per_frame_6=wave_b = min(1.0, max(0.0, wave_b + 0.18*sin(time*1.7 + treb)));\n")

        when (params.archetype) {
            MilkDropArchetype.NEBULA_VORTEX -> {
                sb.append("per_pixel_1=zoom = zoom + 0.035*cos(rad*5.5 - time*1.6)*min(bass_att, 2.0);\n")
                sb.append("per_pixel_2=rot = rot + 0.025*sin(ang*3.0 + time*0.9);\n")
            }
            MilkDropArchetype.GEOMETRIC_KALEIDOSCOPE -> {
                sb.append("per_pixel_1=rot = rot + 0.045*sin(ang*6.0 + time*1.2);\n")
                sb.append("per_pixel_2=zoom = zoom + 0.025*sin(rad*8.0)*min(treb_att, 2.0);\n")
            }
            MilkDropArchetype.ACID_TUNNEL -> {
                sb.append("per_pixel_1=zoom = zoom + 0.060*(1.0 - rad)*min(bass_att, 2.0);\n")
                sb.append("per_pixel_2=rot = rot + 0.030*(rad - 0.35);\n")
            }
            MilkDropArchetype.FRACTAL_MANDALA -> {
                sb.append("per_pixel_1=dx = 0.008*sin(ang*8.0 + rad*4.0 + time);\n")
                sb.append("per_pixel_2=dy = 0.008*cos(ang*8.0 - rad*4.0 + time);\n")
            }
            MilkDropArchetype.SOLAR_PLASMA -> {
                sb.append("per_pixel_1=dx = 0.012*sin(y*9.0 + time*1.7)*min(mid_att, 2.0);\n")
                sb.append("per_pixel_2=dy = 0.012*cos(x*9.0 - time*1.5)*min(bass_att, 2.0);\n")
            }
            MilkDropArchetype.CYBER_LATTICE -> {
                sb.append("per_pixel_1=dx = 0.010*sin(y*16.0)*min(bass_att, 2.0);\n")
                sb.append("per_pixel_2=dy = 0.006*cos(x*12.0 + time*2.0);\n")
            }
        }
    }

    private fun appendShaderBlocks(sb: StringBuilder, template: MilkDropShaderTemplate) {
        when (template) {
            MilkDropShaderTemplate.NONE -> Unit
            MilkDropShaderTemplate.CHROMATIC_PRISM -> {
                sb.append("warp_1=`shader_body\n")
                sb.append("warp_2=`{\n")
                sb.append("warp_3=`    float2 uv_off = (uv - 0.5) * 0.006 * (1.0 + 0.5*bass_att);\n")
                sb.append("warp_4=`    float r = GetPixel(uv + uv_off).x;\n")
                sb.append("warp_5=`    float g = GetPixel(uv).y;\n")
                sb.append("warp_6=`    float b = GetPixel(uv - uv_off).z;\n")
                sb.append("warp_7=`    ret = float3(r, g, b) * 0.985;\n")
                sb.append("warp_8=`}\n")

                sb.append("comp_1=`shader_body\n")
                sb.append("comp_2=`{\n")
                sb.append("comp_3=`    float3 col = GetPixel(uv);\n")
                sb.append("comp_4=`    ret = col * (1.05 + 0.12*treb_att);\n")
                sb.append("comp_5=`}\n")
            }
            MilkDropShaderTemplate.KALEIDO_MIRROR -> {
                sb.append("warp_1=`shader_body\n")
                sb.append("warp_2=`{\n")
                sb.append("warp_3=`    float2 sym = abs(uv - 0.5) + 0.5;\n")
                sb.append("warp_4=`    ret = lerp(GetPixel(uv), GetPixel(sym), 0.35) * 0.98;\n")
                sb.append("warp_5=`}\n")

                sb.append("comp_1=`shader_body\n")
                sb.append("comp_2=`{\n")
                sb.append("comp_3=`    float2 m = 1.0 - abs(uv * 2.0 - 1.0);\n")
                sb.append("comp_4=`    ret = max(GetPixel(uv), GetPixel(m * 0.5 + 0.25) * 0.85);\n")
                sb.append("comp_5=`}\n")
            }
            MilkDropShaderTemplate.LIQUID_PLASMA -> {
                sb.append("warp_1=`shader_body\n")
                sb.append("warp_2=`{\n")
                sb.append("warp_3=`    float2 flow = float2(sin(uv.y*10.0 + time), cos(uv.x*10.0 - time)) * 0.0045;\n")
                sb.append("warp_4=`    ret = GetPixel(uv + flow) * 0.985;\n")
                sb.append("warp_5=`}\n")

                sb.append("comp_1=`shader_body\n")
                sb.append("comp_2=`{\n")
                sb.append("comp_3=`    float3 base = GetPixel(uv);\n")
                sb.append("comp_4=`    ret = base + pow(base, 2.0) * (0.25 + 0.2*bass_att);\n")
                sb.append("comp_5=`}\n")
            }
            MilkDropShaderTemplate.CYBER_SCAN -> {
                sb.append("warp_1=`shader_body\n")
                sb.append("warp_2=`{\n")
                sb.append("warp_3=`    ret = GetPixel(uv) * 0.98;\n")
                sb.append("warp_4=`}\n")

                sb.append("comp_1=`shader_body\n")
                sb.append("comp_2=`{\n")
                sb.append("comp_3=`    float scan = 0.88 + 0.12 * sin(uv.y * 180.0 + time * 6.0);\n")
                sb.append("comp_4=`    ret = GetPixel(uv) * scan * (1.05 + 0.1*mid_att);\n")
                sb.append("comp_5=`}\n")
            }
        }
    }

    fun toCustomPresetData(params: MilkDropSynthesisParams, assignedId: Int): MilkdropCustomPresetData {
        val rawMilk = synthesizePreset(params)
        val primHex = colorToHex(params.primaryColor)
        val secHex = colorToHex(params.secondaryColor)
        val accHex = colorToHex(params.accentColor)
        val safeFile = "${params.presetName.replace(SAFE_PRESET_FILENAME_REGEX, "_")}.milk"

        return MilkdropCustomPresetData(
            id = assignedId,
            name = params.presetName,
            author = params.author,
            description = "${params.archetype.displayName} • ${params.shaderTemplate.displayName}",
            primaryColorHex = primHex,
            secondaryColorHex = secHex,
            accentColorHex = accHex,
            decay = params.decay,
            waveMode = params.waveMode,
            waveScale = params.waveScale,
            waveThick = true,
            zoomBase = params.zoomBase,
            zoomBassMultiplier = params.bassZoomGain,
            rotSpeed = params.rotSpeed,
            rotMidMultiplier = params.midRotGain,
            warpAmount = params.warpAmount,
            warpBassMultiplier = 0.25f,
            shapeSides = params.shapeSides,
            isUserCreated = true,
            sourceFileName = safeFile,
            rawMilkContent = rawMilk
        )
    }

    private fun colorToHex(c: Color): String {
        val r = (c.red * 255f).toInt().coerceIn(0, 255)
        val g = (c.green * 255f).toInt().coerceIn(0, 255)
        val b = (c.blue * 255f).toInt().coerceIn(0, 255)
        return String.format(Locale.US, "#%02X%02X%02X", r, g, b)
    }
}
