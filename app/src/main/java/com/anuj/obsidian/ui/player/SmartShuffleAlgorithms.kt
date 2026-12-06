package com.anuj.obsidian.ui.player

import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toQueueEntry
import java.util.ArrayDeque
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.random.Random

/**
 * Pure, stateless smart-shuffle distribution and scoring engine shared by [ShuffleManager].
 *
 * Key invariants:
 * - Zero heap corruption: [ArtistBucket.cachedScore] is strictly immutable while inside [PriorityQueue].
 * - O(1) artist cooldown window checks via paired [ArrayDeque] + [HashSet].
 * - Monotonic entropy counter guarantees distinct permutations even on sub-millisecond reshuffles.
 * - O(N log A) scaling for artist-balanced shuffles and O(N) swap-remove sampling for [ShuffleMode.ENERGY_FLOW],
 *   supporting unlimited multi-thousand-track libraries without UI hitching.
 */
internal object SmartShuffleAlgorithms {

    const val DEFAULT_ARTIST_COOLDOWN_WINDOW = 3
    private val entropyCounter = AtomicLong(1L)

    fun nextRandom(seedHint: Long = 0L): Random {
        val salt = entropyCounter.getAndIncrement() * -7046029254386353131L // golden ratio 64-bit mix
        val seed = System.nanoTime() xor salt xor (seedHint * 31L)
        return Random(seed)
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
     * Heap node for artist-cooldown priority-queue distribution.
     * [cachedScore] is ONLY recomputed via [refreshScore] while the bucket is NOT inside the heap.
     */
    private class ArtistBucket(
        val artistKey: String,
        val tracks: ArrayDeque<QueueEntry>,
        val initialTotal: Int,
        var lastPlayedStep: Int = -1_000,
        var cachedScore: Double = 0.0
    ) : Comparable<ArtistBucket> {

        fun refreshScore(rng: Random) {
            val remaining = tracks.size.toDouble()
            cachedScore = remaining +
                (remaining / initialTotal.coerceAtLeast(1)) * 0.35 +
                rng.nextDouble(0.0, 0.45)
        }

        override fun compareTo(other: ArtistBucket): Int {
            val scoreCmp = other.cachedScore.compareTo(this.cachedScore)
            if (scoreCmp != 0) return scoreCmp
            val stepCmp = this.lastPlayedStep.compareTo(other.lastPlayedStep)
            if (stepCmp != 0) return stepCmp
            return this.artistKey.compareTo(other.artistKey)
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
        val grouped = LinkedHashMap<String, MutableList<QueueEntry>>()
        for (entry in entries) {
            val key = normalizeArtistKey(entry.track.artist, entry.entryId)
            grouped.getOrPut(key) { ArrayList() }.add(entry)
        }

        val anchorKey = anchorArtist?.trim()?.lowercase()?.takeIf {
            it.isNotBlank() && it != "unknown artist" && it != "<unknown>"
        }

        val priorityQueue = PriorityQueue<ArtistBucket>(grouped.size.coerceAtLeast(1))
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
                initialTotal = artistEntries.size,
                lastPlayedStep = initialLastStep
            )
            bucket.refreshScore(rng)
            priorityQueue.add(bucket)
        }

        val recentArtistQueue = ArrayDeque<String>(effectiveWindow + 1)
        val recentArtistSet = HashSet<String>((effectiveWindow + 2) * 2)
        if (anchorKey != null && effectiveWindow > 0) {
            recentArtistQueue.addLast(anchorKey)
            recentArtistSet.add(anchorKey)
        }

        val result = ArrayList<QueueEntry>(entries.size)
        val deferredBuckets = ArrayList<ArtistBucket>((effectiveWindow + 2).coerceAtLeast(4))

        for (step in entries.indices) {
            val remainingSteps = entries.size - step
            val lastArtistKey = recentArtistQueue.peekLast()
            var chosen: ArtistBucket? = null

            while (priorityQueue.isNotEmpty()) {
                val candidate = priorityQueue.poll() ?: break
                val needsAlternatingNow = candidate.tracks.size * 2 >= remainingSteps &&
                    candidate.artistKey != lastArtistKey
                if (effectiveWindow == 0 || candidate.artistKey !in recentArtistSet || needsAlternatingNow) {
                    chosen = candidate
                    break
                } else {
                    deferredBuckets.add(candidate)
                }
            }

            if (chosen == null && deferredBuckets.isNotEmpty()) {
                var bestFallbackIdx = 0
                for (i in 1 until deferredBuckets.size) {
                    val candidate = deferredBuckets[i]
                    val currentBest = deferredBuckets[bestFallbackIdx]
                    if (
                        candidate.lastPlayedStep < currentBest.lastPlayedStep ||
                        (candidate.lastPlayedStep == currentBest.lastPlayedStep &&
                            candidate.cachedScore > currentBest.cachedScore)
                    ) {
                        bestFallbackIdx = i
                    }
                }
                chosen = deferredBuckets.removeAt(bestFallbackIdx)
            }

            val selectedBucket = chosen ?: break
            val nextEntry = selectedBucket.tracks.removeFirst()
            result.add(nextEntry)

            selectedBucket.lastPlayedStep = step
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
                priorityQueue.add(selectedBucket)
            }

            if (deferredBuckets.isNotEmpty()) {
                priorityQueue.addAll(deferredBuckets)
                deferredBuckets.clear()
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
        val balanced = balanceEntriesWithArtistPriorityQueue(
            entries = entries,
            anchorArtist = anchorArtist,
            artistWindow = artistWindow,
            recentTrackIds = recentTrackIds,
            rng = nextRandom(entries.size.toLong())
        )
        entries.clear()
        entries.addAll(balanced)
    }

    /**
     * Smoothly interleaves newly hydrated library [newEntries] throughout [existingUpcoming]
     * so late-loaded unlimited library songs mix naturally into an active shuffle instead of
     * piling up exclusively at the end of the queue.
     */
    fun interleaveNewEntriesIntoUpcoming(
        existingUpcoming: List<QueueEntry>,
        newEntries: List<QueueEntry>,
        anchorArtist: String?,
        recentTrackIds: Set<Long>
    ): List<QueueEntry> {
        if (newEntries.isEmpty()) return existingUpcoming
        val rng = nextRandom((existingUpcoming.size + newEntries.size).toLong())
        val balancedNew = balanceEntriesWithArtistPriorityQueue(
            entries = newEntries,
            anchorArtist = anchorArtist,
            artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
            recentTrackIds = recentTrackIds,
            rng = rng
        )
        if (existingUpcoming.isEmpty()) return balancedNew

        val total = existingUpcoming.size + balancedNew.size
        val merged = ArrayList<QueueEntry>(total)
        var oldIdx = 0
        var newIdx = 0
        // Preserve the immediate next track (index 0) so the user's visible "Up Next" / pre-cued
        // gapless track doesn't jump unexpectedly when background library hydration completes.
        merged.add(existingUpcoming[oldIdx++])
        while (oldIdx < existingUpcoming.size && newIdx < balancedNew.size) {
            val remOld = existingUpcoming.size - oldIdx
            val remNew = balancedNew.size - newIdx
            val pickNew = rng.nextInt(remOld + remNew) < remNew
            if (pickNew) {
                merged.add(balancedNew[newIdx++])
            } else {
                merged.add(existingUpcoming[oldIdx++])
            }
        }
        while (oldIdx < existingUpcoming.size) merged.add(existingUpcoming[oldIdx++])
        while (newIdx < balancedNew.size) merged.add(balancedNew[newIdx++])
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
        val remaining = entries.filter { !isMatchingEntry(it, targetStart) }
        if (remaining.isEmpty()) return listOf(targetStart)
        val rng = nextRandom(entries.size.toLong() + mode.ordinal.toLong())

        return when (mode) {
            ShuffleMode.SMART_SHUFFLE,
            ShuffleMode.ALL -> {
                val balanced = balanceEntriesWithArtistPriorityQueue(
                    entries = remaining,
                    anchorArtist = targetStart.track.artist,
                    artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                    recentTrackIds = recentTrackIds,
                    rng = rng
                )
                ArrayList<QueueEntry>(balanced.size + 1).apply {
                    add(targetStart)
                    addAll(balanced)
                }
            }

            ShuffleMode.RECENT_BIAS -> {
                val recentEntries = remaining.filter { it.track.id in recentTrackIds }
                val otherEntries = remaining.filter { it.track.id !in recentTrackIds }
                val balancedRecent = balanceEntriesWithArtistPriorityQueue(
                    entries = recentEntries,
                    anchorArtist = targetStart.track.artist,
                    artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                    recentTrackIds = emptySet(),
                    rng = rng
                )
                val balancedOther = balanceEntriesWithArtistPriorityQueue(
                    entries = otherEntries,
                    anchorArtist = balancedRecent.lastOrNull()?.track?.artist ?: targetStart.track.artist,
                    artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                    recentTrackIds = emptySet(),
                    rng = rng
                )
                ArrayList<QueueEntry>(remaining.size + 1).apply {
                    add(targetStart)
                    addAll(balancedRecent)
                    addAll(balancedOther)
                }
            }

            ShuffleMode.ENERGY_FLOW -> {
                val pool = remaining.toMutableList()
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
                clusterKeys.fisherYatesShuffle(rng)
                val orderedEntries = ArrayList<QueueEntry>(remaining.size + 1)
                orderedEntries.add(targetStart)
                var prevArtist = targetStart.track.artist
                for (key in clusterKeys) {
                    val cluster = byCluster[key] ?: continue
                    val balanced = balanceEntriesWithArtistPriorityQueue(
                        entries = cluster,
                        anchorArtist = prevArtist,
                        artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                        recentTrackIds = recentTrackIds,
                        rng = rng
                    )
                    orderedEntries.addAll(balanced)
                    balanced.lastOrNull()?.track?.artist?.let { prevArtist = it }
                }
                orderedEntries
            }

            ShuffleMode.DISCOVERY -> {
                val unplayed = remaining.filter { it.track.id !in recentTrackIds }
                val played = remaining.filter { it.track.id in recentTrackIds }
                val balancedUnplayed = balanceEntriesWithArtistPriorityQueue(
                    entries = unplayed,
                    anchorArtist = targetStart.track.artist,
                    artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                    recentTrackIds = emptySet(),
                    rng = rng
                )
                val balancedPlayed = balanceEntriesWithArtistPriorityQueue(
                    entries = played,
                    anchorArtist = balancedUnplayed.lastOrNull()?.track?.artist ?: targetStart.track.artist,
                    artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                    recentTrackIds = emptySet(),
                    rng = rng
                )
                ArrayList<QueueEntry>(remaining.size + 1).apply {
                    add(targetStart)
                    addAll(balancedUnplayed)
                    addAll(balancedPlayed)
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
        val anchorArtist = start.track.artist
        val rng = nextRandom(entries.size.toLong() + mode.ordinal.toLong())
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
                val balancedCurrent = balanceEntriesWithArtistPriorityQueue(
                    entries = currentCatRemaining,
                    anchorArtist = anchorArtist,
                    artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                    recentTrackIds = recentTrackIds,
                    rng = rng
                )
                val balancedOther = balanceEntriesWithArtistPriorityQueue(
                    entries = otherCatEntries,
                    anchorArtist = balancedCurrent.lastOrNull()?.track?.artist ?: anchorArtist,
                    artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                    recentTrackIds = recentTrackIds,
                    rng = rng
                )
                newList.add(start)
                newList.addAll(balancedCurrent)
                newList.addAll(balancedOther)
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
                otherCategoryGroups.fisherYatesShuffle(rng)

                newList.add(start)
                newList.addAll(startCatRemaining)
                for (catEntries in otherCategoryGroups) {
                    newList.addAll(catEntries)
                }
            }

            AdvancedShuffleMode.SHUFFLE_SONGS_AND_CATEGORIES -> {
                // Shuffles BOTH category order AND songs within each category (with artist cooldown
                // chained across category boundaries) while keeping start track pinned at index 0.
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
                var prevArtist = anchorArtist
                if (startCatRemaining.isNotEmpty()) {
                    val balancedStartCat = balanceEntriesWithArtistPriorityQueue(
                        entries = startCatRemaining,
                        anchorArtist = prevArtist,
                        artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                        recentTrackIds = recentTrackIds,
                        rng = rng
                    )
                    newList.addAll(balancedStartCat)
                    balancedStartCat.lastOrNull()?.track?.artist?.let { prevArtist = it }
                }
                val otherCategoryGroups = otherCategoryMap.values.toMutableList()
                otherCategoryGroups.fisherYatesShuffle(rng)
                for (catEntries in otherCategoryGroups) {
                    val balancedCat = balanceEntriesWithArtistPriorityQueue(
                        entries = catEntries,
                        anchorArtist = prevArtist,
                        artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                        recentTrackIds = recentTrackIds,
                        rng = rng
                    )
                    newList.addAll(balancedCat)
                    balancedCat.lastOrNull()?.track?.artist?.let { prevArtist = it }
                }
            }

            AdvancedShuffleMode.SHUFFLE_ALL,
            AdvancedShuffleMode.SHUFFLE_OFF -> {
                val remaining = entries.filter { !isMatchingEntry(it, start) }
                val balanced = balanceEntriesWithArtistPriorityQueue(
                    entries = remaining,
                    anchorArtist = anchorArtist,
                    artistWindow = DEFAULT_ARTIST_COOLDOWN_WINDOW,
                    recentTrackIds = recentTrackIds,
                    rng = rng
                )
                newList.add(start)
                newList.addAll(balanced)
            }
        }
        return newList
    }
}
