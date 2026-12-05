package com.anuj.obsidian.ui.dsp

import com.anuj.obsidian.data.model.ParametricBand
import com.anuj.obsidian.data.model.ParametricFilterType

data class AutoEqParseResult(
    val profileName: String,
    val preampDb: Float,
    val bands: List<ParametricBand>,
    val sourceFormat: String
)

/**
 * Pure Kotlin AutoEQ & EqualizerAPO parser supporting:
 * 1) ParametricEQ.txt (`Preamp: -6.2 dB`, `Filter 1: ON PK Fc 105 Hz Gain -3.4 dB Q 0.7`, LSC/HSC/LP/HP)
 * 2) GraphicEQ.txt (`GraphicEQ: 25 -1.2; 40 -0.5; ...`) mapped cleanly to peaking bands.
 */
object AutoEqParser {

    private val PREAMP_REGEX = Regex("""^\s*Preamp:\s*([+-]?\d+(?:\.\d+)?)\s*dB""", RegexOption.IGNORE_CASE)
    private val FILTER_REGEX = Regex(
        """^\s*Filter(?:\s+\d+)?:\s*(ON|OFF)\s+(PK|PEQ|LSC|LS|HSC|HS|LP|LPQ|HP|HPQ)\s+Fc\s+(\d+(?:\.\d+)?)\s*Hz\s*(?:Gain\s*([+-]?\d+(?:\.\d+)?)\s*dB)?\s*(?:Q\s*(\d+(?:\.\d+)?))?""",
        RegexOption.IGNORE_CASE
    )
    private val GRAPHIC_REGEX = Regex("""^\s*GraphicEQ:\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val WHITESPACE_REGEX = Regex("""\s+""")

    fun parse(rawText: String, profileName: String = "Imported AutoEQ"): AutoEqParseResult {
        if (rawText.isBlank()) {
            return AutoEqParseResult(profileName, 0f, emptyList(), "EMPTY")
        }

        var preampDb = 0f
        val bands = mutableListOf<ParametricBand>()
        var isGraphic = false

        rawText.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach

            PREAMP_REGEX.find(line)?.let { m ->
                preampDb = m.groupValues[1].toFloatOrNull()?.coerceIn(-18f, 12f) ?: preampDb
                return@forEach
            }

            FILTER_REGEX.find(line)?.let { m ->
                val enabled = m.groupValues[1].equals("ON", ignoreCase = true)
                val typeCode = m.groupValues[2].uppercase()
                val freq = m.groupValues[3].toFloatOrNull()?.coerceIn(15f, 22000f) ?: return@forEach
                val gain = m.groupValues[4].toFloatOrNull()?.coerceIn(-24f, 24f) ?: 0f
                val q = m.groupValues[5].toFloatOrNull()?.coerceIn(0.1f, 20f) ?: when (typeCode) {
                    "LSC", "LS", "HSC", "HS" -> 0.707f
                    else -> 1.41f
                }
                val type = when (typeCode) {
                    "LSC", "LS" -> ParametricFilterType.LOW_SHELF
                    "HSC", "HS" -> ParametricFilterType.HIGH_SHELF
                    "LP", "LPQ" -> ParametricFilterType.LOW_PASS
                    "HP", "HPQ" -> ParametricFilterType.HIGH_PASS
                    else -> ParametricFilterType.PEAKING
                }
                bands.add(ParametricBand(freqHz = freq, gainDb = gain, q = q, type = type, enabled = enabled))
                return@forEach
            }

            GRAPHIC_REGEX.find(line)?.let { m ->
                isGraphic = true
                val pairs = m.groupValues[1].split(";")
                pairs.forEach { pairStr ->
                    val tokens = pairStr.trim().split(WHITESPACE_REGEX)
                    if (tokens.size >= 2) {
                        val f = tokens[0].toFloatOrNull()?.coerceIn(15f, 22000f)
                        val g = tokens[1].toFloatOrNull()?.coerceIn(-24f, 24f)
                        if (f != null && g != null && kotlin.math.abs(g) > 0.01f && bands.size < 24) {
                            bands.add(
                                ParametricBand(
                                    freqHz = f,
                                    gainDb = g,
                                    q = 2.0f,
                                    type = ParametricFilterType.PEAKING,
                                    enabled = true
                                )
                            )
                        }
                    }
                }
            }
        }

        // Normalize headroom if user imported GraphicEQ without explicit Preamp
        if (isGraphic && preampDb == 0f && bands.isNotEmpty()) {
            val maxPeak = bands.maxOfOrNull { it.gainDb } ?: 0f
            if (maxPeak > 0f) {
                preampDb = (-maxPeak).coerceIn(-12f, 0f)
            }
        }

        val format = when {
            isGraphic -> "AUTOEQ_GRAPHIC"
            bands.isNotEmpty() -> "AUTOEQ_PARAMETRIC"
            else -> "UNRECOGNIZED"
        }

        return AutoEqParseResult(
            profileName = profileName.substringBeforeLast('.').ifBlank { "AutoEQ Profile" },
            preampDb = preampDb,
            bands = bands.take(24),
            sourceFormat = format
        )
    }

    fun exportToEqualizerApo(state: com.anuj.obsidian.data.model.ObsidianDspState): String {
        return buildString {
            appendLine("# Exported by Auvelis Audio")
            appendLine("Preamp: ${String.format(java.util.Locale.US, "%.2f", state.preampGainDb)} dB")
            state.parametricBands.forEachIndexed { idx, band ->
                val stateFlag = if (band.enabled) "ON" else "OFF"
                val code = when (band.type) {
                    ParametricFilterType.PEAKING -> "PK"
                    ParametricFilterType.LOW_SHELF -> "LSC"
                    ParametricFilterType.HIGH_SHELF -> "HSC"
                    ParametricFilterType.LOW_PASS -> "LP"
                    ParametricFilterType.HIGH_PASS -> "HP"
                }
                appendLine(
                    "Filter ${idx + 1}: $stateFlag $code Fc ${band.freqHz.toInt()} Hz Gain ${
                        String.format(java.util.Locale.US, "%.2f", band.gainDb)
                    } dB Q ${String.format(java.util.Locale.US, "%.2f", band.q)}"
                )
            }
        }
    }
}
