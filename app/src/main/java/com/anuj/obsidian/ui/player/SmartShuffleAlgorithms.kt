package com.anuj.obsidian.ui.player

import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toQueueEntry
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ln
import kotlin.random.Random

/**
 * Pure, stateless shuffle distribution engine shared by [ShuffleManager].
 *
 * Key invariants:
 * - Standard shuffle modes ([AdvancedShuffleMode.SHUFFLE_ALL], [ShuffleMode.ALL],
 *   [AdvancedShuffleMode.SHUFFLE_TRACKS], [AdvancedShuffleMode.SHUFFLE_CATEGORIES],
 *   [AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES]) use a 100% unbiased, uniform
 *   Fisher-Yates shuffle backed by [SecureRandom] — zero artist-count, popularity,
 *   language, alphabetical, genre, or play-history weighting.
 * - Specialized smart modes (e.g. [ShuffleMode.SMART_SHUFFLE] artist spacing) use
 *   unbiased per-track uniform exponential-race sampling so large-catalog artists never
 *   dominate single-track artists while respecting the artist cooldown window.
 * - Zero heap corruption: [ArtistBucket.cachedScore] is strictly immutable while inside [PriorityQueue].
 */
internal object SmartShuffleAlgorithms {

    const val DEFAULT_ARTIST_COOLDOWN_WINDOW = 3
    private val secureRandom = SecureRandom()

    fun nextSecureSeed(): Long = secureRandom.nextLong()

    fun nextSecureInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive: $bound" }
        return secureRandom.nextInt(bound)
    }

    fun nextRandom(seedHint: Long = 0L): Random {
        // Fresh 64-bit OS CSPRNG seed per call — independent of wall clock or library size.
        return Random(secureRandom.nextLong())
    }

    fun <T> shuffleUniformInPlace(list: MutableList<T>, rng: java.util.Random = secureRandom) {
        for (i in list.size - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            if (i != j) {
                val tmp = list[i]
                list[i] = list[j]
                list[j] = tmp
            }
        }
    }

    fun <T> shuffledUniform(items: List<T>, rng: java.util.Random = secureRandom): List<T> {
        if (items.size <= 1) return items.toList()
        val copy = ArrayList(items)
        shuffleUniformInPlace(copy, rng)
        return copy
    }

    fun <T> pickRandomUniform(items: List<T>, rng: java.util.Random = secureRandom): T? {
        if (items.isEmpty()) return null
        if (items.size == 1) return items[0]
        return items[rng.nextInt(items.size)]
    }

    private fun <T> MutableList<T>.fisherYatesShuffle(rng: Random) {
        for (i in size - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            if (i != j) {
                val tmp = this[i]
                this[i] = this[j]
                this[j] = tmp
            }
        }
    }

    /**
     * Heap node for artist-cooldown distribution ([ShuffleMode.SMART_SHUFFLE]).
     * Uses unbiased exponential-race sampling (`score = ln(U) / remaining`, max-heap) so every
     * eligible individual track across all non-cooldown artists has an exact equal `1 / eligibleTracks`
     * probability of being picked next — never favoring large-catalog or alphabetically earlier artists.
     * [cachedScore] is ONLY recomputed via [refreshScore] while the bucket is NOT inside the heap.
     */
    private class ArtistBucket(
        val artistKey: String,
        val tracks: ArrayDeque<QueueEntry>,
        var lastPlayedStep: Int = -1_000,
        var cachedScore: Double = 0.0,
        var tieBreaker: Long = 0L,
        var version: Int = 0
    ) {

        fun refreshScore(rng: Random) {
            val remaining = tracks.size.coerceAtLeast(1).toDouble()
            // Avoid ln(0.0) by clamping U to (1e-12, 1.0]; larger (less negative) score wins max-heap.
            // Equivalent to selecting min(-ln(U) / remaining), whose probability is strictly proportional
            // to `remaining` -> mathematically uniform across all individual eligible tracks.
            val u = rng.nextDouble().coerceAtLeast(1e-12)
            cachedScore = ln(u) / remaining
            tieBreaker = rng.nextLong()
        }
    }

    /** Immutable score-heap entry enabling O(log K) lazy invalidation without O(K) PriorityQueue.remove(). */
    private class ScoreHeapNode(
        val bucket: ArtistBucket,
        val score: Double,
        val tieBreaker: Long,
        val version: Int
    ) : Comparable<ScoreHeapNode> {
        override fun compareTo(other: ScoreHeapNode): Int {
            val scoreCmp = other.score.compareTo(this.score)
            if (scoreCmp != 0) return scoreCmp
            return other.tieBreaker.compareTo(this.tieBreaker)
        }
    }

    /** Immutable max-remaining-heap entry enabling O(log K) lazy invalidation without O(K) PriorityQueue.remove(). */
    private class MaxRemainingHeapNode(
        val bucket: ArtistBucket,
        val remainingCount: Int,
        val lastPlayedStep: Int,
        val version: Int
    ) : Comparable<MaxRemainingHeapNode> {
        override fun compareTo(other: MaxRemainingHeapNode): Int {
            val cmp = other.remainingCount.compareTo(this.remainingCount)
            if (cmp != 0) return cmp
            return this.lastPlayedStep.compareTo(other.lastPlayedStep)
        }
    }

    fun normalizeArtistKey(artist: String, fallbackId: String): String {
        val cleaned = artist.trim().lowercase()
        return if (cleaned.isBlank() || cleaned == "unknown artist" || cleaned == "<unknown>") {
            "unknown_artist_$fallbackId"
        } else {
            cleaned
        }
    }

    fun balanceEntriesWithArtistPriorityQueue(
        entries: List<QueueEntry>,
        anchorArtist: String? = null,
        artistWindow: Int = DEFAULT_ARTIST_COOLDOWN_WINDOW,
        recentTrackIds: Set<Long> = emptySet(),
        rng: Random = nextRandom(entries.size.toLong())
    ): List<QueueEntry> {
        if (entries.size <= 1) return entries.toList()

        val effectiveWindow = artistWindow.coerceAtLeast(0)
        if (effectiveWindow == 0 && recentTrackIds.isEmpty()) {
            val copy = ArrayList(entries)
            copy.fisherYatesShuffle(rng)
            return copy
        }

        val grouped = LinkedHashMap<String, MutableList<QueueEntry>>()
        for (entry in entries) {
            val key = normalizeArtistKey(entry.track.artist, entry.entryId)
            grouped.getOrPut(key) { ArrayList() }.add(entry)
        }

        val anchorKey = anchorArtist?.trim()?.lowercase()?.takeIf {
            it.isNotBlank() && it != "unknown artist" && it != "<unknown>"
        }

        val bucketCount = grouped.size.coerceAtLeast(1)
        val priorityQueue = PriorityQueue<ScoreHeapNode>(bucketCount)
        // Secondary max-by-remaining heap solely to detect when a dominant artist MUST alternate
        // now (remaining * 2 >= remainingSteps) to prevent unavoidable clumping at the tail.
        val maxRemainingQueue = PriorityQueue<MaxRemainingHeapNode>(bucketCount)
        for ((artistKey, artistEntries) in grouped) {
            val deque = ArrayDeque<QueueEntry>(artistEntries.size)
            if (recentTrackIds.isEmpty()) {
                artistEntries.fisherYatesShuffle(rng)
                deque.addAll(artistEntries)
            } else {
                val unplayed = ArrayList<QueueEntry>(artistEntries.size)
                val played = ArrayList<QueueEntry>((artistEntries.size / 4) + 1)
                for (e in artistEntries) {
                    if (e.track.id in recentTrackIds) played.add(e) else unplayed.add(e)
                }
                unplayed.fisherYatesShuffle(rng)
                played.fisherYatesShuffle(rng)
                deque.addAll(unplayed)
                deque.addAll(played)
            }

            val initialLastStep = if (anchorKey != null && artistKey == anchorKey) -1 else -1_000
            val bucket = ArtistBucket(
                artistKey = artistKey,
                tracks = deque,
                lastPlayedStep = initialLastStep
            )
            bucket.refreshScore(rng)
            priorityQueue.add(ScoreHeapNode(bucket, bucket.cachedScore, bucket.tieBreaker, bucket.version))
            maxRemainingQueue.add(MaxRemainingHeapNode(bucket, deque.size, initialLastStep, bucket.version))
        }

        val recentArtistQueue = ArrayDeque<String>(effectiveWindow + 1)
        val recentArtistSet = HashSet<String>((effectiveWindow + 2) * 2)
        if (anchorKey != null && effectiveWindow > 0) {
            recentArtistQueue.addLast(anchorKey)
            recentArtistSet.add(anchorKey)
        }

        val result = ArrayList<QueueEntry>(entries.size)
        val deferredNodes = ArrayList<ScoreHeapNode>((effectiveWindow + 2).coerceAtLeast(4))
        val deferredMaxNodes = ArrayList<MaxRemainingHeapNode>(2)

        for (step in entries.indices) {
            val remainingSteps = entries.size - step
            var chosen: ArtistBucket? = null

            // Check if any artist must alternate immediately to avoid forced tail clumping.
            while (maxRemainingQueue.isNotEmpty()) {
                val top = maxRemainingQueue.peek() ?: break
                val topBucket = top.bucket
                if (top.version != topBucket.version || topBucket.tracks.isEmpty()) {
                    maxRemainingQueue.poll()
                    continue
                }
                if (top.remainingCount * 2 >= remainingSteps) {
                    val artistOnCooldown = effectiveWindow > 0 && topBucket.artistKey in recentArtistSet
                    if (!artistOnCooldown) {
                        maxRemainingQueue.poll()
                        chosen = topBucket
                        break
                    } else {
                        maxRemainingQueue.poll()?.let { deferredMaxNodes.add(it) }
                        continue
                    }
                }
                break
            }
            if (deferredMaxNodes.isNotEmpty()) {
                for (i in deferredMaxNodes.indices) {
                    maxRemainingQueue.add(deferredMaxNodes[i])
                }
                deferredMaxNodes.clear()
            }

            if (chosen == null) {
                while (priorityQueue.isNotEmpty()) {
                    val node = priorityQueue.poll() ?: break
                    val candidate = node.bucket
                    if (node.version != candidate.version || candidate.tracks.isEmpty()) continue
                    if (effectiveWindow == 0 || candidate.artistKey !in recentArtistSet) {
                        chosen = candidate
                        break
                    } else {
                        deferredNodes.add(node)
                    }
                }
            }

            if (chosen == null && deferredNodes.isNotEmpty()) {
                var bestFallbackIdx = 0
                for (i in 1 until deferredNodes.size) {
                    val candidateNode = deferredNodes[i]
                    val currentBestNode = deferredNodes[bestFallbackIdx]
                    if (
                        candidateNode.bucket.lastPlayedStep < currentBestNode.bucket.lastPlayedStep ||
                        (candidateNode.bucket.lastPlayedStep == currentBestNode.bucket.lastPlayedStep &&
                            candidateNode.score > currentBestNode.score)
                    ) {
                        bestFallbackIdx = i
                    }
                }
                chosen = deferredNodes.removeAt(bestFallbackIdx).bucket
            }

            val selectedBucket = chosen ?: break
            val nextEntry = selectedBucket.tracks.removeFirst()
            result.add(nextEntry)

            selectedBucket.lastPlayedStep = step
            selectedBucket.version++
            if (effectiveWindow > 0) {
                if (recentArtistSet.contains(selectedBucket.artistKey)) {
                    recentArtistQueue.remove(selectedBucket.artistKey)
                } else {
                    recentArtistSet.add(selectedBucket.artistKey)
                }
                recentArtistQueue.addLast(selectedBucket.artistKey)
                while (recentArtistQueue.size > effectiveWindow) {
                    val evicted = recentArtistQueue.removeFirst()
                    recentArtistSet.remove(evicted)
                }
            }

            if (selectedBucket.tracks.isNotEmpty()) {
                selectedBucket.refreshScore(rng)
                priorityQueue.add(
                    ScoreHeapNode(
                        bucket = selectedBucket,
                        score = selectedBucket.cachedScore,
                        tieBreaker = selectedBucket.tieBreaker,
                        version = selectedBucket.version
                    )
                )
                maxRemainingQueue.add(
                    MaxRemainingHeapNode(
                        bucket = selectedBucket,
                        remainingCount = selectedBucket.tracks.size,
                        lastPlayedStep = selectedBucket.lastPlayedStep,
                        version = selectedBucket.version
                    )
                )
            }

            if (deferredNodes.isNotEmpty()) {
                for (i in deferredNodes.indices) {
                    priorityQueue.add(deferredNodes[i])
                }
                deferredNodes.clear()
            }
        }

        return result
    }

    fun balanceTracksWithArtistPriorityQueue(
        tracks: List<DownloadedTrack>,
        anchorArtist: String? = null,
        artistWindow: Int = DEFAULT_ARTIST_COOLDOWN_WINDOW,
        recentTrackIds: Set<Long> = emptySet(),
        rng: Random = nextRandom(tracks.size.toLong())
    ): List<DownloadedTrack> {
        if (tracks.size <= 1) return tracks.toList()
        val entries = tracks.map { it.toQueueEntry() }
        return balanceEntriesWithArtistPriorityQueue(
            entries = entries,
            anchorArtist = anchorArtist,
            artistWindow = artistWindow,
            recentTrackIds = recentTrackIds,
            rng = rng
        ).map { it.track }
    }

    fun shuffleEntriesInPlaceWithHistory(
        entries: MutableList<QueueEntry>,
        recentTrackIds: Set<Long>,
        anchorArtist: String? = null,
        artistWindow: Int = DEFAULT_ARTIST_COOLDOWN_WINDOW
    ) {
        if (entries.size <= 1) return
        shuffleUniformInPlace(entries, secureRandom)
    }

    /**
     * Uniformly interleaves newly hydrated library [newEntries] throughout [existingUpcoming]
     * using [SecureRandom] so late-loaded unlimited library songs mix with 100% uniform randomness
     * instead of piling up at the end or biasing by artist/history.
     */
    fun interleaveNewEntriesIntoUpcoming(
        existingUpcoming: List<QueueEntry>,
        newEntries: List<QueueEntry>,
        anchorArtist: String?,
        recentTrackIds: Set<Long>
    ): List<QueueEntry> {
        if (newEntries.isEmpty()) return existingUpcoming
        val shuffledNew = shuffledUniform(newEntries, secureRandom)
        if (existingUpcoming.isEmpty()) return shuffledNew

        val total = existingUpcoming.size + shuffledNew.size
        val merged = ArrayList<QueueEntry>(total)
        var oldIdx = 0
        var newIdx = 0
        // Preserve the immediate next track (index 0) so the user's visible "Up Next" / pre-cued
        // gapless track doesn't jump unexpectedly when background library hydration completes.
        merged.add(existingUpcoming[oldIdx++])
        while (oldIdx < existingUpcoming.size && newIdx < shuffledNew.size) {
            val remOld = existingUpcoming.size - oldIdx
            val remNew = shuffledNew.size - newIdx
            val pickNew = secureRandom.nextInt(remOld + remNew) < remNew
            if (pickNew) {
                merged.add(shuffledNew[newIdx++])
            } else {
                merged.add(existingUpcoming[oldIdx++])
            }
        }
        while (oldIdx < existingUpcoming.size) merged.add(existingUpcoming[oldIdx++])
        while (newIdx < shuffledNew.size) merged.add(shuffledNew[newIdx++])
        return merged
    }

    private fun computeEnergyTransitionCost(anchor: DownloadedTrack, candidate: DownloadedTrack): Float {
        val anchorDur = anchor.durationSeconds.coerceAtLeast(60)
        val candDur = candidate.durationSeconds.coerceAtLeast(60)
        var cost = abs(candDur - anchorDur) * 0.45f

        val anchorBpm = anchor.bpm?.takeIf { it.isFinite() && it > 20f }
        val candBpm = candidate.bpm?.takeIf { it.isFinite() && it > 20f }
        if (anchorBpm != null && candBpm != null) {
            // Account for direct BPM proximity as well as half/double-time harmonic compatibility
            val directDiff = abs(candBpm - anchorBpm)
            val halfDiff = abs(candBpm - anchorBpm * 0.5f)
            val doubleDiff = abs(candBpm - anchorBpm * 2.0f)
            cost += minOf(directDiff, halfDiff + 6f, doubleDiff + 6f) * 1.6f
        }

        if (anchor.genre.isNotBlank() && candidate.genre.equals(anchor.genre, ignoreCase = true)) {
            cost -= 38f
        }
        if (candidate.artist.isNotBlank() && candidate.artist.equals(anchor.artist, ignoreCase = true)) {
            // Mild penalty discourages clumping identical artists back-to-back during energy flow
            cost += 22f
        }
        return cost
    }

    fun buildSmartModeOrder(
        mode: ShuffleMode,
        entries: List<QueueEntry>,
        startEntry: QueueEntry,
        recentTrackIds: Set<Long>,
        isMatchingEntry: (QueueEntry, QueueEntry?) -> Boolean,
        categoryKeyProvider: (DownloadedTrack) -> String
    ): List<QueueEntry> {
        if (entries.isEmpty()) return emptyList()
        val targetStart = entries.firstOrNull { isMatchingEntry(it, startEntry) } ?: startEntry
        val remaining = entries.filterTo(ArrayList(entries.size)) { !isMatchingEntry(it, targetStart) }
        if (remaining.isEmpty()) return listOf(targetStart)
        val rng = nextRandom(entries.size.toLong() + mode.ordinal.toLong())

        return when (mode) {
            ShuffleMode.ALL -> {
                shuffleUniformInPlace(remaining, secureRandom)
                ArrayList<QueueEntry>(remaining.size + 1).apply {
                    add(targetStart)
                    addAll(remaining)
                }
            }

            ShuffleMode.SMART_SHUFFLE -> {
                val balanced = balanceEntriesWithArtistPriorityQueue(
                    entries = remaining,
                    anchorArtist = targetStart.track.artist,
                    artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                    recentTrackIds = emptySet(),
                    rng = rng
                )
                ArrayList<QueueEntry>(balanced.size + 1).apply {
                    add(targetStart)
                    addAll(balanced)
                }
            }

            ShuffleMode.RECENT_BIAS -> {
                val recentEntries = ArrayList<QueueEntry>()
                val otherEntries = ArrayList<QueueEntry>(remaining.size)
                for (entry in remaining) {
                    if (entry.track.id in recentTrackIds) recentEntries.add(entry) else otherEntries.add(entry)
                }
                shuffleUniformInPlace(recentEntries, secureRandom)
                shuffleUniformInPlace(otherEntries, secureRandom)
                ArrayList<QueueEntry>(remaining.size + 1).apply {
                    add(targetStart)
                    addAll(recentEntries)
                    addAll(otherEntries)
                }
            }

            ShuffleMode.ENERGY_FLOW -> {
                val pool = remaining
                val orderedEntries = ArrayList<QueueEntry>(remaining.size + 1)
                orderedEntries.add(targetStart)
                var anchor = targetStart
                while (pool.isNotEmpty()) {
                    // O(1) bounded random sample (up to 16) + O(1) swap-remove -> linear O(N) total
                    val sampleCount = minOf(16, pool.size)
                    var bestIdx = 0
                    var bestCost = Float.POSITIVE_INFINITY
                    for (s in 0 until sampleCount) {
                        val candIdx = if (pool.size <= 16) s else rng.nextInt(pool.size)
                        val cost = computeEnergyTransitionCost(anchor.track, pool[candIdx].track) +
                            rng.nextFloat() * 4f
                        if (cost < bestCost) {
                            bestCost = cost
                            bestIdx = candIdx
                        }
                    }
                    val best = pool[bestIdx]
                    val lastIdx = pool.lastIndex
                    if (bestIdx != lastIdx) {
                        pool[bestIdx] = pool[lastIdx]
                    }
                    pool.removeAt(lastIdx)
                    orderedEntries.add(best)
                    anchor = best
                }
                orderedEntries
            }

            ShuffleMode.GENRE_TRANSITIONS -> {
                val byCluster = LinkedHashMap<String, MutableList<QueueEntry>>()
                for (entry in remaining) {
                    val key = entry.track.genre.trim().ifBlank { categoryKeyProvider(entry.track) }
                    byCluster.getOrPut(key) { ArrayList() }.add(entry)
                }
                val clusterKeys = byCluster.keys.toMutableList()
                shuffleUniformInPlace(clusterKeys, secureRandom)
                val orderedEntries = ArrayList<QueueEntry>(remaining.size + 1)
                orderedEntries.add(targetStart)
                for (key in clusterKeys) {
                    val cluster = byCluster[key] ?: continue
                    shuffleUniformInPlace(cluster, secureRandom)
                    orderedEntries.addAll(cluster)
                }
                orderedEntries
            }

            ShuffleMode.DISCOVERY -> {
                val unplayed = ArrayList<QueueEntry>(remaining.size)
                val played = ArrayList<QueueEntry>()
                for (entry in remaining) {
                    if (entry.track.id !in recentTrackIds) unplayed.add(entry) else played.add(entry)
                }
                shuffleUniformInPlace(unplayed, secureRandom)
                shuffleUniformInPlace(played, secureRandom)
                ArrayList<QueueEntry>(remaining.size + 1).apply {
                    add(targetStart)
                    addAll(unplayed)
                    addAll(played)
                }
            }

            ShuffleMode.SMART_MIX -> {
                generateTraversalOrder(
                    entries = entries,
                    startEntry = targetStart,
                    mode = AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES,
                    recentTrackIds = recentTrackIds,
                    isMatchingEntry = isMatchingEntry,
                    categoryKeyProvider = categoryKeyProvider
                )
            }

            ShuffleMode.OFF -> entries
        }
    }

    fun generateTraversalOrder(
        entries: List<QueueEntry>,
        startEntry: QueueEntry?,
        mode: AdvancedShuffleMode,
        recentTrackIds: Set<Long>,
        isMatchingEntry: (QueueEntry, QueueEntry?) -> Boolean,
        categoryKeyProvider: (DownloadedTrack) -> String
    ): List<QueueEntry> {
        if (entries.isEmpty()) return emptyList()
        val rawStart = startEntry ?: entries.firstOrNull() ?: return emptyList()
        val start = entries.firstOrNull { isMatchingEntry(it, rawStart) } ?: rawStart
        val startCategory = categoryKeyProvider(start.track)
        val newList = ArrayList<QueueEntry>(entries.size)

        when (mode) {
            AdvancedShuffleMode.SHUFFLE_TRACKS -> {
                val currentCatRemaining = ArrayList<QueueEntry>()
                val otherCatEntries = ArrayList<QueueEntry>()
                for (entry in entries) {
                    if (isMatchingEntry(entry, start)) continue
                    if (categoryKeyProvider(entry.track) == startCategory) {
                        currentCatRemaining.add(entry)
                    } else {
                        otherCatEntries.add(entry)
                    }
                }
                shuffleUniformInPlace(currentCatRemaining, secureRandom)
                shuffleUniformInPlace(otherCatEntries, secureRandom)
                newList.add(start)
                newList.addAll(currentCatRemaining)
                newList.addAll(otherCatEntries)
            }

            AdvancedShuffleMode.SHUFFLE_CATEGORIES -> {
                val startCatRemaining = ArrayList<QueueEntry>()
                val otherCategoryMap = LinkedHashMap<String, MutableList<QueueEntry>>()
                for (entry in entries) {
                    if (isMatchingEntry(entry, start)) continue
                    val cat = categoryKeyProvider(entry.track)
                    if (cat == startCategory) {
                        startCatRemaining.add(entry)
                    } else {
                        otherCategoryMap.getOrPut(cat) { ArrayList() }.add(entry)
                    }
                }
                val otherCategoryGroups = otherCategoryMap.values.toMutableList()
                shuffleUniformInPlace(otherCategoryGroups, secureRandom)

                newList.add(start)
                newList.addAll(startCatRemaining)
                for (catEntries in otherCategoryGroups) {
                    newList.addAll(catEntries)
                }
            }

            AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES -> {
                // Uniformly shuffles BOTH category order AND songs within each category
                // while keeping the active start track pinned at index 0.
                val startCatRemaining = ArrayList<QueueEntry>()
                val otherCategoryMap = LinkedHashMap<String, MutableList<QueueEntry>>()
                for (entry in entries) {
                    if (isMatchingEntry(entry, start)) continue
                    val cat = categoryKeyProvider(entry.track)
                    if (cat == startCategory) {
                        startCatRemaining.add(entry)
                    } else {
                        otherCategoryMap.getOrPut(cat) { ArrayList() }.add(entry)
                    }
                }
                newList.add(start)
                if (startCatRemaining.isNotEmpty()) {
                    shuffleUniformInPlace(startCatRemaining, secureRandom)
                    newList.addAll(startCatRemaining)
                }
                val otherCategoryGroups = otherCategoryMap.values.toMutableList()
                shuffleUniformInPlace(otherCategoryGroups, secureRandom)
                for (catEntries in otherCategoryGroups) {
                    shuffleUniformInPlace(catEntries, secureRandom)
                    newList.addAll(catEntries)
                }
            }

            AdvancedShuffleMode.SHUFFLE_ALL,
            AdvancedShuffleMode.SHUFFLE_OFF -> {
                val remaining = entries.filterTo(ArrayList(entries.size)) { !isMatchingEntry(it, start) }
                shuffleUniformInPlace(remaining, secureRandom)
                newList.add(start)
                newList.addAll(remaining)
            }
        }
        return newList
    }
}
