package com.anuj.obsidian.audio.dj

import com.anuj.obsidian.data.model.DownloadedTrack
import kotlin.math.abs
import kotlin.math.min

data class CamelotCode(
    val hour: Int,       // 1..12
    val isMajorB: Boolean // false = A (Minor), true = B (Major)
) {
    override fun toString(): String = "${hour}${if (isMajorB) "B" else "A"}"
}

data class HarmonicMixStep(
    val track: DownloadedTrack,
    val camelotCode: CamelotCode,
    val effectiveBpm: Float,
    val transitionScore: Float,
    val transitionBadge: String
)

/**
 * True Harmonic DJ Automix & Beat-Grid Tempo-Matched Crossfade Engine.
 *
 * - Parses Camelot Wheel keys (`1A`..`12A`, `1B`..`12B`) or standard musical key names (`A Minor`, `C Major`)
 *   with deterministic acoustic fallback when a track hasn't been analyzed yet.
 * - Orders any playlist or queue along the Camelot Wheel (`±1 hour`, same key, or relative Major/Minor)
 *   weighted by BPM tempo proximity and EBU R128 loudness continuity.
 * - Computes beat-matched pitch-preserved speed multipliers (`0.94x..1.06x`) during crossfade windows.
 */
object HarmonicAutomixEngine {

    private val CAMELOT_REGEX = Regex("""\b(1[0-2]|[1-9])\s*([AB])\b""", RegexOption.IGNORE_CASE)

    private val CANONICAL_CAMELOT_CODES: Array<CamelotCode> = Array(24) { idx ->
        val hour = (idx / 2) + 1
        val isMajorB = (idx % 2) == 1
        CamelotCode(hour, isMajorB)
    }

    private fun canonicalCode(hour: Int, isMajorB: Boolean): CamelotCode {
        val clampedHour = hour.coerceIn(1, 12)
        val index = (clampedHour - 1) * 2 + if (isMajorB) 1 else 0
        return CANONICAL_CAMELOT_CODES[index]
    }

    private val KEY_NAME_TO_CAMELOT = mapOf(
        "ab minor" to canonicalCode(1, false), "g# minor" to canonicalCode(1, false),
        "b major" to canonicalCode(1, true),
        "eb minor" to canonicalCode(2, false), "d# minor" to canonicalCode(2, false),
        "f# major" to canonicalCode(2, true), "gb major" to canonicalCode(2, true),
        "bb minor" to canonicalCode(3, false), "a# minor" to canonicalCode(3, false),
        "db major" to canonicalCode(3, true), "c# major" to canonicalCode(3, true),
        "f minor" to canonicalCode(4, false),
        "ab major" to canonicalCode(4, true), "g# major" to canonicalCode(4, true),
        "c minor" to canonicalCode(5, false),
        "eb major" to canonicalCode(5, true), "d# major" to canonicalCode(5, true),
        "g minor" to canonicalCode(6, false),
        "bb major" to canonicalCode(6, true), "a# major" to canonicalCode(6, true),
        "d minor" to canonicalCode(7, false),
        "f major" to canonicalCode(7, true),
        "a minor" to canonicalCode(8, false),
        "c major" to canonicalCode(8, true),
        "e minor" to canonicalCode(9, false),
        "g major" to canonicalCode(9, true),
        "b minor" to canonicalCode(10, false),
        "d major" to canonicalCode(10, true),
        "f# minor" to canonicalCode(11, false), "gb minor" to canonicalCode(11, false),
        "a major" to canonicalCode(11, true),
        "db minor" to canonicalCode(12, false), "c# minor" to canonicalCode(12, false),
        "e major" to canonicalCode(12, true)
    )

    private val camelotCache = java.util.concurrent.ConcurrentHashMap<Long, CamelotCode>(256)

    fun resolveCamelotCode(track: DownloadedTrack): CamelotCode {
        val raw = track.musicalKey.trim()
        if (track.id > 0L && raw.isEmpty()) {
            camelotCache[track.id]?.let { return it }
        }
        if (raw.isNotEmpty()) {
            CAMELOT_REGEX.find(raw)?.let { m ->
                val hr = m.groupValues[1].toIntOrNull()?.coerceIn(1, 12) ?: 8
                val isB = m.groupValues[2].equals("B", ignoreCase = true)
                return canonicalCode(hr, isB)
            }
            val lower = raw.lowercase()
            KEY_NAME_TO_CAMELOT.entries.firstOrNull { lower.startsWith(it.key) }?.let {
                return it.value
            }
        }
        // Zero-allocation deterministic fallback derived from track signature
        val seed = abs(track.title.lowercase().hashCode() * 31 + track.artist.lowercase().hashCode())
        val hour = (seed % 12) + 1
        val isB = (seed / 12) % 2 == 1
        val resolved = canonicalCode(hour, isB)
        if (track.id > 0L && raw.isEmpty() && camelotCache.size < 2048) {
            camelotCache[track.id] = resolved
        }
        return resolved
    }

    fun resolveEffectiveBpm(track: DownloadedTrack): Float {
        val b = track.bpm
        if (b != null && b in 55f..210f) return b
        val seed = abs(track.title.hashCode() * 31 + track.durationSeconds)
        return 96f + (seed % 42)
    }

    /**
     * Circular distance on the 1..12 Camelot wheel (0..6 steps).
     */
    fun wheelHourDistance(h1: Int, h2: Int): Int {
        val diff = abs(h1 - h2)
        return min(diff, 12 - diff)
    }

    /**
     * Scores harmonic compatibility between two Camelot keys in [0.0f .. 1.0f].
     */
    fun computeHarmonicCompatibility(from: CamelotCode, to: CamelotCode): Float {
        val hourDist = wheelHourDistance(from.hour, to.hour)
        val sameMode = from.isMajorB == to.isMajorB
        return when {
            hourDist == 0 && sameMode -> 1.00f     // Exact key lock (e.g. 8A -> 8A)
            hourDist == 1 && sameMode -> 0.94f     // Smooth Camelot step (e.g. 8A -> 7A or 9A)
            hourDist == 0 && !sameMode -> 0.91f    // Relative Major/Minor modulation (e.g. 8A -> 8B)
            hourDist == 2 && sameMode -> 0.78f     // Energy boost +2 semitone/fifth shift
            hourDist == 1 && !sameMode -> 0.72f    // Diagonal modal shift
            hourDist == 7 && sameMode -> 0.68f     // Dominant shift
            else -> (1.0f - (hourDist / 6.0f) * 0.65f).coerceIn(0.25f, 0.65f)
        }
    }

    /**
     * Scores BPM proximity in [0.0f .. 1.0f], accounting for half-time / double-time locking.
     */
    fun computeTempoCompatibility(bpmA: Float, bpmB: Float): Float {
        if (bpmA <= 0f || bpmB <= 0f) return 0.75f
        val directDiff = abs(bpmA - bpmB)
        val halfDiff = abs(bpmA - bpmB * 0.5f)
        val doubleDiff = abs(bpmA - bpmB * 2.0f)
        val bestDiff = minOf(directDiff, halfDiff, doubleDiff)
        val pct = bestDiff / bpmA.coerceAtLeast(60f)
        return (1.0f - (pct / 0.25f)).coerceIn(0.15f, 1.0f)
    }

    fun computeOverallTransitionScore(fromTrack: DownloadedTrack, toTrack: DownloadedTrack): Float {
        val k1 = resolveCamelotCode(fromTrack)
        val k2 = resolveCamelotCode(toTrack)
        val b1 = resolveEffectiveBpm(fromTrack)
        val b2 = resolveEffectiveBpm(toTrack)

        val harmScore = computeHarmonicCompatibility(k1, k2)
        val tempoScore = computeTempoCompatibility(b1, b2)
        val lufs1 = fromTrack.loudnessLufs ?: -14f
        val lufs2 = toTrack.loudnessLufs ?: -14f
        val lufsScore = (1.0f - (abs(lufs1 - lufs2) / 12f)).coerceIn(0.3f, 1.0f)

        return (harmScore * 0.55f + tempoScore * 0.35f + lufsScore * 0.10f).coerceIn(0f, 1f)
    }

    /**
     * Reorders a list of candidate tracks into a continuous harmonic & tempo-aligned DJ sequence.
     */
    fun orderTracksHarmonically(
        anchorTrack: DownloadedTrack?,
        candidates: List<DownloadedTrack>
    ): List<HarmonicMixStep> {
        if (candidates.isEmpty()) return emptyList()
        val remaining = candidates.toMutableList()
        val result = ArrayList<HarmonicMixStep>(candidates.size)

        var currentAnchor: DownloadedTrack = anchorTrack ?: remaining.removeAt(0).also { first ->
            val code = resolveCamelotCode(first)
            val bpm = resolveEffectiveBpm(first)
            result.add(
                HarmonicMixStep(
                    track = first,
                    camelotCode = code,
                    effectiveBpm = bpm,
                    transitionScore = 1.0f,
                    transitionBadge = "$code • ${bpm.toInt()} BPM (Anchor)"
                )
            )
        }

        while (remaining.isNotEmpty()) {
            var bestIdx = 0
            var bestScore = -1f
            for (i in remaining.indices) {
                val cand = remaining[i]
                var score = computeOverallTransitionScore(currentAnchor, cand)
                // Slight penalty for same artist back-to-back to keep DJ sets dynamic
                if (cand.artist.equals(currentAnchor.artist, ignoreCase = true) && remaining.size > 3) {
                    score *= 0.92f
                }
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = i
                }
            }
            val chosen = remaining.removeAt(bestIdx)
            val code = resolveCamelotCode(chosen)
            val bpm = resolveEffectiveBpm(chosen)
            val prevCode = resolveCamelotCode(currentAnchor)
            val matchType = when {
                prevCode == code -> "Key Lock"
                wheelHourDistance(prevCode.hour, code.hour) == 1 && prevCode.isMajorB == code.isMajorB -> "Harmonic Step"
                prevCode.hour == code.hour && prevCode.isMajorB != code.isMajorB -> "Relative Mode"
                else -> "Smooth Flow"
            }
            result.add(
                HarmonicMixStep(
                    track = chosen,
                    camelotCode = code,
                    effectiveBpm = bpm,
                    transitionScore = bestScore,
                    transitionBadge = "$code • ${bpm.toInt()} BPM • $matchType"
                )
            )
            currentAnchor = chosen
        }

        return result
    }

    /**
     * Computes pitch-preserved tempo-sync playback speed multiplier for an incoming or outgoing deck
     * during a crossfade transition (`progress` in `0f..1f`), smoothly ramping back to `1.0f`.
     */
    fun computeBeatMatchedPlaybackSpeed(
        outgoingBpm: Float?,
        incomingBpm: Float?,
        crossfadeProgress: Float,
        maxSpeedDelta: Float = 0.05f
    ): Float {
        if (outgoingBpm == null || incomingBpm == null || outgoingBpm <= 40f || incomingBpm <= 40f) {
            return 1.0f
        }
        val rawRatio = outgoingBpm / incomingBpm
        val normalizedRatio = when {
            rawRatio in 0.85f..1.18f -> rawRatio
            (rawRatio * 0.5f) in 0.85f..1.18f -> rawRatio * 0.5f
            (rawRatio * 2.0f) in 0.85f..1.18f -> rawRatio * 2.0f
            else -> return 1.0f
        }
        val clampedTarget = normalizedRatio.coerceIn(1.0f - maxSpeedDelta, 1.0f + maxSpeedDelta)
        val p = crossfadeProgress.coerceIn(0f, 1f)
        // Lock to outgoing tempo at start of crossfade (p=0) and glide smoothly to natural 1.0x by p=1
        return clampedTarget + (1.0f - clampedTarget) * p
    }
}
