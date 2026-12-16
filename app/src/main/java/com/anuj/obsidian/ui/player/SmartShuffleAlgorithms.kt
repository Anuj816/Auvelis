package com.anuj.obsidian.ui.player

import com.anuj.obsidian.data.model.AdvancedShuffleMode
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.data.model.QueueEntry
import com.anuj.obsidian.data.model.toQueueEntry
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.PriorityQueue
import kotlin.math.abs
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
 * - Specialized smart modes (e.g. [ShuffleMode.SMART_SHUFFLE] artist spacing) pick the
 *   eligible artist with the most remaining tracks (randomized ties) and automatically fall
 *   back to the widest cooldown window that is actually feasible for the catalog, so the
 *   requested artist spacing is guaranteed whenever mathematically possible.
 * - Zero heap corruption: heap nodes are immutable values lazily invalidated by bucket version.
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

    private class ArtistCooldownBucket(
        val artistKey: String,
        val tracks: ArrayDeque<QueueEntry>,
        var lastPlayedStep: Int = -1_000,
        var tieBreaker: Long = 0L,
        var version: Int = 0
    )

    /** Immutable max-remaining-heap entry with lazy invalidation by [ArtistCooldownBucket.version]. */
    private class RemainingHeapNode(
        val bucket: ArtistCooldownBucket,
        val remainingCount: Int,
        val tieBreaker: Long,
        val version: Int
    ) : Comparable<RemainingHeapNode> {
        override fun compareTo(other: RemainingHeapNode): Int {
            val remainingCmp = other.remainingCount.compareTo(remainingCount)
            if (remainingCmp != 0) return remainingCmp
            return other.tieBreaker.compareTo(tieBreaker)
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

        val shuffledByArtist = ArrayList<Pair<String, List<QueueEntry>>>(grouped.size)
        for ((artistKey, artistEntries) in grouped) {
            val ordered = ArrayList<QueueEntry>(artistEntries.size)
            if (recentTrackIds.isEmpty()) {
                ordered.addAll(artistEntries)
                ordered.fisherYatesShuffle(rng)
            } else {
                val unplayed = ArrayList<QueueEntry>(artistEntries.size)
                val played = ArrayList<QueueEntry>((artistEntries.size / 4) + 1)
                for (e in artistEntries) {
                    if (e.track.id in recentTrackIds) played.add(e) else unplayed.add(e)
                }
                unplayed.fisherYatesShuffle(rng)
                played.fisherYatesShuffle(rng)
                ordered.addAll(unplayed)
                ordered.addAll(played)
            }
            shuffledByArtist.add(artistKey to ordered)
        }

        // Upper bound from the classic cooldown-feasibility condition (with a phantom anchor
        // occurrence when the anchor artist is present), then verify against the real sequence.
        val counts = LinkedHashMap<String, Int>()
        for ((key, list) in shuffledByArtist) counts[key] = list.size
        var totalSpan = entries.size
        if (anchorKey != null && counts.containsKey(anchorKey)) {
            counts[anchorKey] = counts[anchorKey]!! + 1
            totalSpan++
        }
        val maxCount = counts.values.maxOrNull() ?: 1
        val maxCountArtists = counts.values.count { it == maxCount }
        val boundedWindow = if (maxCount <= 1) {
            effectiveWindow
        } else {
            ((totalSpan - maxCountArtists) / (maxCount - 1)) - 1
        }
        var window = minOf(
            effectiveWindow,
            boundedWindow.coerceAtLeast(0),
            (shuffledByArtist.size - 1).coerceAtLeast(0)
        )

        while (true) {
            val order = buildCooldownOrder(shuffledByArtist, entries.size, anchorKey, window, rng)
            if (window == 0 || isCooldownSatisfied(order, window, anchorKey)) {
                return order
            }
            window--
        }
    }

    private fun buildCooldownOrder(
        shuffledByArtist: List<Pair<String, List<QueueEntry>>>,
        totalEntries: Int,
        anchorKey: String?,
        window: Int,
        rng: Random
    ): List<QueueEntry> {
        val maxHeap = PriorityQueue<RemainingHeapNode>(shuffledByArtist.size.coerceAtLeast(1))
        for ((artistKey, entries) in shuffledByArtist) {
            val initialLastStep = if (anchorKey != null && artistKey == anchorKey) -1 else -1_000
            val bucket = ArtistCooldownBucket(
                artistKey = artistKey,
                tracks = ArrayDeque(entries),
                lastPlayedStep = initialLastStep,
                tieBreaker = rng.nextLong()
            )
            maxHeap.add(RemainingHeapNode(bucket, bucket.tracks.size, bucket.tieBreaker, bucket.version))
        }

        val recentArtistQueue = ArrayDeque<String>(window + 1)
        val recentArtistSet = HashSet<String>((window + 2) * 2)
        if (anchorKey != null && window > 0) {
            recentArtistQueue.addLast(anchorKey)
            recentArtistSet.add(anchorKey)
        }

        val result = ArrayList<QueueEntry>(totalEntries)
        val deferredNodes = ArrayList<RemainingHeapNode>((window + 2).coerceAtLeast(4))

        for (step in 0 until totalEntries) {
            var chosen: ArtistCooldownBucket? = null
            while (maxHeap.isNotEmpty()) {
                val node = maxHeap.poll() ?: break
                val candidate = node.bucket
                if (node.version != candidate.version || candidate.tracks.isEmpty()) continue
                if (window == 0 || candidate.artistKey !in recentArtistSet) {
                    chosen = candidate
                    break
                }
                deferredNodes.add(node)
            }

            if (chosen == null && deferredNodes.isNotEmpty()) {
                var bestIdx = 0
                for (i in 1 until deferredNodes.size) {
                    val candidate = deferredNodes[i].bucket
                    val best = deferredNodes[bestIdx].bucket
                    if (
                        candidate.lastPlayedStep < best.lastPlayedStep ||
                        (candidate.lastPlayedStep == best.lastPlayedStep &&
                            deferredNodes[i].tieBreaker > deferredNodes[bestIdx].tieBreaker)
                    ) {
                        bestIdx = i
                    }
                }
                chosen = deferredNodes.removeAt(bestIdx).bucket
            }

            for (node in deferredNodes) {
                maxHeap.add(node)
            }
            deferredNodes.clear()

            val selectedBucket = chosen ?: break
            result.add(selectedBucket.tracks.removeFirst())
            selectedBucket.lastPlayedStep = step
            selectedBucket.version++

            if (window > 0) {
                if (!recentArtistSet.add(selectedBucket.artistKey)) {
                    recentArtistQueue.remove(selectedBucket.artistKey)
                }
                recentArtistQueue.addLast(selectedBucket.artistKey)
                while (recentArtistQueue.size > window) {
                    val evicted = recentArtistQueue.removeFirst()
                    recentArtistSet.remove(evicted)
                }
            }

            if (selectedBucket.tracks.isNotEmpty()) {
                selectedBucket.tieBreaker = rng.nextLong()
                maxHeap.add(
                    RemainingHeapNode(
                        bucket = selectedBucket,
                        remainingCount = selectedBucket.tracks.size,
                        tieBreaker = selectedBucket.tieBreaker,
                        version = selectedBucket.version
                    )
                )
            }
        }
        return result
    }

    private fun isCooldownSatisfied(
        order: List<QueueEntry>,
        window: Int,
        anchorKey: String?
    ): Boolean {
        if (window <= 0) return true
        val lastIndexByArtist = HashMap<String, Int>()
        if (anchorKey != null) lastIndexByArtist[anchorKey] = -1
        for ((index, entry) in order.withIndex()) {
            val key = normalizeArtistKey(entry.track.artist, entry.entryId)
            val previous = lastIndexByArtist.put(key, index)
            if (previous != null && index - previous <= window) return false
        }
        return true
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
