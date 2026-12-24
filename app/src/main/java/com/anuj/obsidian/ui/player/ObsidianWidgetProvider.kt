package com.anuj.obsidian.ui.player

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.TransactionTooLargeException
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import com.anuj.obsidian.ObsidianApplication
import com.anuj.obsidian.R
import com.anuj.obsidian.data.local.FastAlbumArtHelper
import com.anuj.obsidian.data.model.DownloadedTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt

class ObsidianWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (!isAllowedWidgetAction(action)) {
            Log.w(TAG, "Ignoring unexpected broadcast action on compact widget provider: $action")
            return
        }
        if (isForgedWidgetUpdate(context, intent, ObsidianWidgetProvider::class.java)) {
            Log.w(TAG, "Ignoring forged APPWIDGET_UPDATE on compact widget provider")
            return
        }
        super.onReceive(context, intent)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        invalidateWidgetPresenceCache(hasWidgets = true)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        invalidateWidgetPresenceCache(hasWidgets = null)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        invalidateWidgetPresenceCache(hasWidgets = null)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        invalidateWidgetPresenceCache(hasWidgets = true)
        val appCtx = context.applicationContext
        val pendingResult = runCatching { goAsync() }.getOrNull()
        widgetIoScope.launch {
            try {
                updateAllProviderInstances(appCtx, immediate = true, forceFullRebuild = true)
            } finally {
                runCatching { pendingResult?.finish() }
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        if (appWidgetIds.isNotEmpty()) {
            invalidateWidgetPresenceCache(hasWidgets = true)
        }
        val appCtx = context.applicationContext
        val queuedVersion = widgetStateVersion.get()
        val pendingResult = runCatching { goAsync() }.getOrNull()
        widgetIoScope.launch {
            try {
                if (widgetStateVersion.get() != queuedVersion && lastPublishedSnapshot != null) {
                    return@launch
                }
                updateAllProviderInstances(appCtx, immediate = true, forceFullRebuild = true)
            } finally {
                runCatching { pendingResult?.finish() }
            }
        }
    }

    companion object {
        private const val TAG = "ObsidianWidgetProvider"
        private const val WIDGET_COALESCE_DEBOUNCE_MS = 60L
        private const val WIDGET_PRESENCE_RECHECK_MS = 60_000L
        internal const val WIDGET_PROGRESS_THROTTLE_MS = 4_000L
        private const val WIDGET_PROGRESS_MIN_DELTA_MS = 500L
        private const val WIDGET_PROGRESS_REANCHOR_TOLERANCE_MS = 1_500L
        private const val COMPACT_NARROW_WIDTH_THRESHOLD_DP = 220
        private const val EXPANDED_NARROW_WIDTH_THRESHOLD_DP = 210
        private const val EXPANDED_SHORT_HEIGHT_THRESHOLD_DP = 135

        internal val EXPANDED_SEEK_SEGMENT_IDS = intArrayOf(
            R.id.widget_expanded_seek_0,
            R.id.widget_expanded_seek_1,
            R.id.widget_expanded_seek_2,
            R.id.widget_expanded_seek_3,
            R.id.widget_expanded_seek_4,
            R.id.widget_expanded_seek_5,
            R.id.widget_expanded_seek_6,
            R.id.widget_expanded_seek_7,
            R.id.widget_expanded_seek_8,
            R.id.widget_expanded_seek_9,
            R.id.widget_expanded_seek_10,
            R.id.widget_expanded_seek_11
        )
        internal val EXPANDED_SEEK_PERCENTS = floatArrayOf(
            0.00f, 0.09f, 0.18f, 0.27f, 0.36f, 0.45f,
            0.55f, 0.64f, 0.73f, 0.82f, 0.91f, 0.98f
        )

        internal val COMPACT_SEEK_SEGMENT_IDS = intArrayOf(
            R.id.widget_compact_seek_0,
            R.id.widget_compact_seek_1,
            R.id.widget_compact_seek_2,
            R.id.widget_compact_seek_3,
            R.id.widget_compact_seek_4,
            R.id.widget_compact_seek_5,
            R.id.widget_compact_seek_6,
            R.id.widget_compact_seek_7,
            R.id.widget_compact_seek_8,
            R.id.widget_compact_seek_9
        )
        internal val COMPACT_SEEK_PERCENTS = floatArrayOf(
            0.00f, 0.11f, 0.22f, 0.33f, 0.44f,
            0.56f, 0.67f, 0.78f, 0.89f, 0.98f
        )

        internal data class WidgetStateSnapshot(
            val version: Long,
            val trackIdentityKey: String,
            val trackId: Long,
            val title: String,
            val artist: String,
            val subtitle: String,
            val isPlaying: Boolean,
            val positionMs: Long,
            val durationMs: Long,
            val isShuffle: Boolean,
            val isFavorite: Boolean,
            val formatBadge: String
        )

        internal fun isAllowedWidgetAction(action: String): Boolean {
            return action == AppWidgetManager.ACTION_APPWIDGET_UPDATE ||
                action == AppWidgetManager.ACTION_APPWIDGET_ENABLED ||
                action == AppWidgetManager.ACTION_APPWIDGET_DISABLED ||
                action == AppWidgetManager.ACTION_APPWIDGET_DELETED ||
                action == AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED ||
                action == AppWidgetManager.ACTION_APPWIDGET_RESTORED
        }

        /** True when an APPWIDGET_UPDATE carries no id this provider actually owns (forged broadcast). */
        internal fun isForgedWidgetUpdate(
            context: Context,
            intent: Intent,
            providerClass: Class<*>
        ): Boolean {
            if (intent.action != AppWidgetManager.ACTION_APPWIDGET_UPDATE) return false
            val claimed = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS) ?: return true
            if (claimed.isEmpty()) return true
            val owned = AppWidgetManager.getInstance(context)
                .getAppWidgetIds(android.content.ComponentName(context, providerClass))
                .toHashSet()
            return claimed.none { it in owned }
        }

        internal fun trackIdentityKey(track: DownloadedTrack?): String {
            if (track == null) return "none"
            if (track.id > 0L) return "id:${track.id}"
            val cleanPath = track.localFilePath.trim().lowercase()
            return "meta:$cleanPath|${track.title.trim().lowercase()}|${track.artist.trim().lowercase()}"
        }

        internal val widgetIoScope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + com.anuj.obsidian.ObsidianCrashLogger.coroutineExceptionHandler("ObsidianWidgetProvider")
        )
        internal val widgetStateVersion = AtomicLong(0L)
        private val widgetFullGeneration = AtomicLong(0L)
        private val widgetPartialGeneration = AtomicLong(0L)
        private val widgetToggleGeneration = AtomicLong(0L)
        private val activeArtworkRequestGeneration = AtomicLong(0L)
        private val widgetPushMutex = Mutex()

        @Volatile
        private var cachedHasActiveWidgets: Boolean? = null
        @Volatile
        private var lastWidgetPresenceCheckMs: Long = 0L
        @Volatile
        internal var lastWidgetTrackId = -1L
            private set
        @Volatile
        internal var lastWidgetTrackIdentityKey: String = ""
            private set
        @Volatile
        internal var lastWidgetSubtitle: String? = null
            private set
        @Volatile
        internal var lastWidgetPlaying: Boolean? = null
            private set
        @Volatile
        internal var lastWidgetDurationMs: Long = -1L
            private set
        @Volatile
        internal var lastWidgetPositionMs: Long = -1L
            private set
        @Volatile
        internal var lastProgressPushElapsedMs: Long = 0L
            private set
        @Volatile
        internal var lastPublishedSnapshot: WidgetStateSnapshot? = null
            private set

        // Tracks what was ACTUALLY pushed to AppWidgetManager so superseded/cancelled coroutines
        // can never silently swallow a lyric line or progress update.
        @Volatile
        private var lastAppliedTrackIdentityKey: String = ""
        @Volatile
        private var lastAppliedSubtitle: String? = null
        @Volatile
        internal var lastAppliedPlaying: Boolean? = null
            private set
        @Volatile
        private var lastAppliedMaxSec: Int = -1
        @Volatile
        private var lastAppliedPosSec: Int = -1
        @Volatile
        private var lastAppliedChronometerBaseMs: Long = Long.MIN_VALUE
        @Volatile
        private var lastAppliedShuffle: Boolean? = null
        @Volatile
        private var lastAppliedFavorite: Boolean? = null
        @Volatile
        private var lastAppliedFullStructuralKey: String = ""
        @Volatile
        private var hasAppliedFullWidgetLayout: Boolean = false

        private val pendingIntentCache = java.util.concurrent.ConcurrentHashMap<String, PendingIntent>()
        private val artCacheLock = Any()
        private var cachedArtSourceGenId: Int = Int.MIN_VALUE
        private var cachedBoundedArt: Bitmap? = null

        @Volatile
        internal var partialUpdateDispatcher: (AppWidgetManager, Int, RemoteViews) -> Unit = { mgr, id, rv ->
            mgr.partiallyUpdateAppWidget(id, rv)
        }

        fun hasActiveWidgetsCachedOrUnknown(): Boolean {
            return cachedHasActiveWidgets != false
        }

        fun invalidateWidgetPresenceCache(hasWidgets: Boolean? = null) {
            cachedHasActiveWidgets = hasWidgets
            lastWidgetPresenceCheckMs = if (hasWidgets != null) SystemClock.elapsedRealtime() else 0L
            if (hasWidgets == true) {
                lastAppliedChronometerBaseMs = Long.MIN_VALUE
                hasAppliedFullWidgetLayout = false
            }
        }

        internal fun resetWidgetTrackingStateForTest() {
            widgetStateVersion.set(0L)
            widgetFullGeneration.set(0L)
            widgetPartialGeneration.set(0L)
            widgetToggleGeneration.set(0L)
            activeArtworkRequestGeneration.set(0L)
            cachedHasActiveWidgets = null
            lastWidgetPresenceCheckMs = 0L
            lastWidgetTrackId = -1L
            lastWidgetTrackIdentityKey = ""
            lastWidgetSubtitle = null
            lastWidgetPlaying = null
            lastWidgetDurationMs = -1L
            lastWidgetPositionMs = -1L
            lastProgressPushElapsedMs = 0L
            lastPublishedSnapshot = null
            lastAppliedTrackIdentityKey = ""
            lastAppliedSubtitle = null
            lastAppliedPlaying = null
            lastAppliedMaxSec = -1
            lastAppliedPosSec = -1
            lastAppliedChronometerBaseMs = Long.MIN_VALUE
            lastAppliedShuffle = null
            lastAppliedFavorite = null
            lastAppliedFullStructuralKey = ""
            hasAppliedFullWidgetLayout = false
            pendingIntentCache.clear()
            synchronized(artCacheLock) {
                cachedArtSourceGenId = Int.MIN_VALUE
                cachedBoundedArt = null
            }
            synchronized(lyricsCacheLock) {
                cachedLyricsTrackId = -1L
                cachedLyricsHash = 0
                cachedParsedLines = emptyList()
            }
            lastSubResult = null
            lastSubTrackKey = ""
            lastSubLyricsHash = 0
            lastSubHasSynced = false
            lastSubWindowStartMs = -1L
            lastSubWindowEndMs = -1L
        }

        private fun canSkipWidgetWorkNow(): Boolean {
            val cached = cachedHasActiveWidgets ?: return false
            if (cached) return false
            val nowElapsed = SystemClock.elapsedRealtime()
            return (nowElapsed - lastWidgetPresenceCheckMs) < WIDGET_PRESENCE_RECHECK_MS
        }

        private val lyricsCacheLock = Any()
        private var cachedLyricsTrackId: Long = -1L
        private var cachedLyricsHash: Int = 0
        private var cachedParsedLines: List<com.anuj.obsidian.audio.lyrics.SyncedLyricLine> = emptyList()

        @Volatile private var lastSubTrackKey: String = ""
        @Volatile private var lastSubLyricsHash: Int = 0
        @Volatile private var lastSubLiveLyrics: Boolean = true
        @Volatile private var lastSubOffsetMs: Long = 0L
        @Volatile private var lastSubWindowStartMs: Long = -1L
        @Volatile private var lastSubWindowEndMs: Long = -1L
        @Volatile private var lastSubHasSynced: Boolean = false
        @Volatile private var lastSubResult: String? = null

        private fun getCachedParsedLines(track: DownloadedTrack): List<com.anuj.obsidian.audio.lyrics.SyncedLyricLine>? {
            if (track.lyrics.isBlank()) return null
            val hash = track.lyrics.hashCode()
            synchronized(lyricsCacheLock) {
                if (cachedLyricsTrackId == track.id && cachedLyricsHash == hash) {
                    return cachedParsedLines
                }
            }
            // Only time-synced lyrics belong on the widget; plain lyrics are dead weight.
            val parsed = com.anuj.obsidian.audio.lyrics.SyncedLyricsParser.parse(track.lyrics)
                .takeIf { lines -> lines.any { it.startMs >= 0L } }
                ?: emptyList()
            synchronized(lyricsCacheLock) {
                cachedLyricsTrackId = track.id
                cachedLyricsHash = hash
                cachedParsedLines = parsed
            }
            return parsed
        }

        private fun resolveWidgetSubtitle(context: Context, track: DownloadedTrack, positionMs: Long): String {
            val liveLyrics = runCatching {
                ObsidianApplication.getRepositoryOrNull()?.settings?.value?.liveLyricsInNotificationEnabled ?: true
            }.getOrDefault(true)
            val trackKey = trackIdentityKey(track)
            val lyricsHash = track.lyrics.hashCode()
            if (!liveLyrics || track.lyrics.isBlank()) {
                val cached = lastSubResult
                if (cached != null && lastSubTrackKey == trackKey && lastSubLyricsHash == lyricsHash && !lastSubHasSynced && lastSubLiveLyrics == liveLyrics) {
                    return cached
                }
                return MediaNotificationManager.formatTagSubtitle(track).also {
                    lastSubTrackKey = trackKey
                    lastSubLyricsHash = lyricsHash
                    lastSubLiveLyrics = liveLyrics
                    lastSubOffsetMs = 0L
                    lastSubHasSynced = false
                    lastSubWindowStartMs = -1L
                    lastSubWindowEndMs = -1L
                    lastSubResult = it
                }
            }
            val hasLrcTags = track.lyrics.indexOf('[') >= 0
            val offsetMs = if (hasLrcTags) {
                runCatching {
                    com.anuj.obsidian.audio.lyrics.KaraokeEnhancerAndCardExporter.getTrackOffsetMs(context, track.id)
                }.getOrDefault(0L)
            } else {
                0L
            }
            val shiftedPosMs = (positionMs + offsetMs).coerceAtLeast(0L)
            val existingCached = lastSubResult
            if (existingCached != null &&
                lastSubTrackKey == trackKey &&
                lastSubLyricsHash == lyricsHash &&
                lastSubLiveLyrics == liveLyrics &&
                lastSubOffsetMs == offsetMs
            ) {
                if (!lastSubHasSynced || (shiftedPosMs in lastSubWindowStartMs until lastSubWindowEndMs)) {
                    return existingCached
                }
            }

            val lines = getCachedParsedLines(track)
            val resolved = MediaNotificationManager.resolveNotificationSubtitle(
                track = track,
                positionMs = shiftedPosMs,
                liveLyricsEnabled = true,
                preParsedLines = lines
            )

            var hasSynced = false
            var winStart = 0L
            var winEnd = Long.MAX_VALUE
            if (lines != null && lines.isNotEmpty() && lines[0].startMs >= 0L) {
                hasSynced = true
                if (shiftedPosMs < lines[0].startMs) {
                    winStart = 0L
                    winEnd = lines[0].startMs
                } else {
                    val snap = com.anuj.obsidian.audio.lyrics.SyncedLyricsParser.evaluatePlaybackSnapshot(lines, shiftedPosMs)
                    val activeLine = lines.getOrNull(snap.currentLineIndex)
                    val nextLine = lines.getOrNull(snap.currentLineIndex + 1)
                    if (activeLine != null) {
                        val gapFallbackAtMs = if (activeLine.endMs > activeLine.startMs) {
                            activeLine.endMs + MediaNotificationManager.INSTRUMENTAL_GAP_GRACE_MS
                        } else {
                            Long.MAX_VALUE
                        }
                        val nextStartMs = nextLine?.startMs ?: Long.MAX_VALUE
                        if (shiftedPosMs >= gapFallbackAtMs && gapFallbackAtMs < nextStartMs) {
                            winStart = gapFallbackAtMs
                            winEnd = nextStartMs
                        } else {
                            winStart = activeLine.startMs
                            winEnd = minOf(gapFallbackAtMs, nextStartMs)
                        }
                    }
                }
            }
            lastSubTrackKey = trackKey
            lastSubLyricsHash = lyricsHash
            lastSubLiveLyrics = liveLyrics
            lastSubOffsetMs = offsetMs
            lastSubHasSynced = hasSynced
            lastSubWindowStartMs = winStart
            lastSubWindowEndMs = winEnd
            lastSubResult = resolved
            return resolved
        }

        fun onTrackLyricsUpdated(context: Context, track: DownloadedTrack) {
            synchronized(lyricsCacheLock) {
                if (cachedLyricsTrackId == track.id) {
                    cachedLyricsTrackId = -1L
                    cachedLyricsHash = 0
                    cachedParsedLines = emptyList()
                }
            }
            lastSubResult = null
            lastSubTrackKey = ""
            lastWidgetSubtitle = null
            lastAppliedSubtitle = null
            val appCtx = context.applicationContext
            val pm = ObsidianApplication.getPlayerManagerOrNull() ?: return
            val posMs = runCatching { pm.getCurrentPositionMs().coerceAtLeast(0L) }.getOrDefault(0L)
            val durMs = runCatching {
                val sec = pm.getDurationSeconds()
                if (sec > 0) sec * 1000L else track.durationSeconds.coerceAtLeast(1) * 1000L
            }.getOrDefault(track.durationSeconds.coerceAtLeast(1) * 1000L)
            val isPlaying = pm.isPlaying() || pm.playWhenReady()
            updateProgressTickIfNeeded(
                context = appCtx,
                track = track,
                positionMs = posMs,
                durationMs = durMs,
                isPlaying = isPlaying,
                force = true
            )
        }

        private fun captureLiveTrackSnapshot(
            context: Context,
            track: DownloadedTrack,
            fallbackIsPlaying: Boolean? = null
        ): WidgetStateSnapshot {
            val pm = ObsidianApplication.getPlayerManagerOrNull()
            val liveTrack = pm?.getCurrentTrack()?.takeIf { trackIdentityKey(it) == trackIdentityKey(track) } ?: track
            val isPlaying = fallbackIsPlaying
                ?: ((pm?.isPlaying() == true || pm?.playWhenReady() == true) && pm.getCurrentTrack() != null)
            val posMs = runCatching { pm?.getCurrentPositionMs()?.coerceAtLeast(0L) ?: 0L }.getOrDefault(0L)
            val durMs = runCatching {
                val sec = pm?.getDurationSeconds() ?: 0
                if (sec > 0) sec * 1000L else liveTrack.durationSeconds.coerceAtLeast(0) * 1000L
            }.getOrDefault(liveTrack.durationSeconds.coerceAtLeast(0) * 1000L)
            val isShuffle = runCatching { pm?.isShuffleEnabled() == true }.getOrDefault(false)
            val subtitle = resolveWidgetSubtitle(context, liveTrack, posMs)
            val version = widgetStateVersion.incrementAndGet()
            val identityKey = trackIdentityKey(liveTrack)
            lastWidgetTrackId = liveTrack.id
            lastWidgetTrackIdentityKey = identityKey
            lastWidgetSubtitle = subtitle
            lastWidgetPlaying = isPlaying
            lastWidgetDurationMs = durMs
            lastWidgetPositionMs = posMs
            lastProgressPushElapsedMs = SystemClock.elapsedRealtime()
            return WidgetStateSnapshot(
                version = version,
                trackIdentityKey = identityKey,
                trackId = liveTrack.id,
                title = liveTrack.title,
                artist = liveTrack.artist,
                subtitle = subtitle,
                isPlaying = isPlaying,
                positionMs = posMs,
                durationMs = durMs,
                isShuffle = isShuffle,
                isFavorite = liveTrack.isFavorite,
                formatBadge = buildFormatBadge(liveTrack)
            ).also { lastPublishedSnapshot = it }
        }

        internal fun isArtworkCallbackStillCurrent(
            requestedTrack: DownloadedTrack,
            requestedVersion: Long,
            latestLiveTrack: DownloadedTrack? = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
        ): Boolean {
            val reqKey = trackIdentityKey(requestedTrack)
            if (latestLiveTrack != null && trackIdentityKey(latestLiveTrack) != reqKey) {
                return false
            }
            if (lastWidgetTrackIdentityKey.isNotEmpty() && lastWidgetTrackIdentityKey != reqKey) {
                return false
            }
            val currentVer = widgetStateVersion.get()
            if (currentVer != requestedVersion && lastWidgetTrackIdentityKey != reqKey) {
                return false
            }
            return true
        }

        fun updateAllProviderInstances(
            context: Context,
            immediate: Boolean = false,
            forceFullRebuild: Boolean = false
        ) {
            val appCtx = context.applicationContext
            val pm = ObsidianApplication.getPlayerManagerOrNull()
            val currentTrack = pm?.getCurrentTrack()

            if (currentTrack != null) {
                val snap = captureLiveTrackSnapshot(appCtx, currentTrack)
                val cachedArt = FastAlbumArtHelper.getMemoryCachedBitmap(
                    FastAlbumArtHelper.buildTrackCacheKey(currentTrack, "384")
                )?.takeIf { !it.isRecycled }

                if (cachedArt != null) {
                    updateAllWidgets(
                        context = appCtx,
                        title = snap.title,
                        artist = snap.artist,
                        isPlaying = snap.isPlaying,
                        art = cachedArt,
                        subtitleOverride = snap.subtitle,
                        positionMs = snap.positionMs,
                        durationMs = snap.durationMs,
                        isShuffle = snap.isShuffle,
                        isFavorite = snap.isFavorite,
                        formatBadge = snap.formatBadge,
                        immediate = immediate,
                        trackIdentityOverride = snap.trackIdentityKey,
                        trackIdOverride = snap.trackId,
                        expectedVersion = snap.version,
                        forceFullRebuild = forceFullRebuild
                    )
                } else {
                    updateAllWidgets(
                        context = appCtx,
                        title = snap.title,
                        artist = snap.artist,
                        isPlaying = snap.isPlaying,
                        art = null,
                        subtitleOverride = snap.subtitle,
                        positionMs = snap.positionMs,
                        durationMs = snap.durationMs,
                        isShuffle = snap.isShuffle,
                        isFavorite = snap.isFavorite,
                        formatBadge = snap.formatBadge,
                        immediate = immediate,
                        trackIdentityOverride = snap.trackIdentityKey,
                        trackIdOverride = snap.trackId,
                        expectedVersion = snap.version,
                        forceFullRebuild = forceFullRebuild
                    )
                    val requestVersion = snap.version
                    loadTrackArtworkBitmap(appCtx, currentTrack, requestVersion = requestVersion) { art ->
                        if (art == null || art.isRecycled) return@loadTrackArtworkBitmap
                        if (!isArtworkCallbackStillCurrent(currentTrack, requestVersion)) return@loadTrackArtworkBitmap
                        val freshSnap = captureLiveTrackSnapshot(appCtx, currentTrack)
                        updateAllWidgets(
                            context = appCtx,
                            title = freshSnap.title,
                            artist = freshSnap.artist,
                            isPlaying = freshSnap.isPlaying,
                            art = art,
                            subtitleOverride = freshSnap.subtitle,
                            positionMs = freshSnap.positionMs,
                            durationMs = freshSnap.durationMs,
                            isShuffle = freshSnap.isShuffle,
                            isFavorite = freshSnap.isFavorite,
                            formatBadge = freshSnap.formatBadge,
                            immediate = immediate,
                            trackIdentityOverride = freshSnap.trackIdentityKey,
                            trackIdOverride = freshSnap.trackId,
                            expectedVersion = freshSnap.version,
                            forceFullRebuild = true
                        )
                    }
                }
            } else {
                val coldStartVersion = widgetStateVersion.incrementAndGet()
                widgetIoScope.launch {
                    val snap = runCatching {
                        ObsidianApplication.getRepositoryOrNull()?.restorePlaybackSessionSnapshot()
                    }.onFailure {
                        Log.w(TAG, "Cold-start widget snapshot restore failed: ${it.message}")
                    }.getOrNull()

                    val liveNow = ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack()
                    if (liveNow != null || widgetStateVersion.get() != coldStartVersion) {
                        return@launch
                    }

                    val lastTrack = snap?.currentTrack
                    if (lastTrack != null) {
                        val posMs = (snap.positionSec * 1000f).toLong().coerceAtLeast(0L)
                        val durMs = lastTrack.durationSeconds.coerceAtLeast(0) * 1000L
                        val art = FastAlbumArtHelper.getArtworkBitmap(appCtx, lastTrack, targetSize = 256)?.takeIf { !it.isRecycled }
                        if (ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack() != null ||
                            widgetStateVersion.get() != coldStartVersion
                        ) {
                            return@launch
                        }
                        val restoredIdentity = trackIdentityKey(lastTrack)
                        lastWidgetTrackId = lastTrack.id
                        lastWidgetTrackIdentityKey = restoredIdentity
                        lastWidgetPlaying = false
                        lastWidgetDurationMs = durMs
                        lastWidgetPositionMs = posMs
                        updateAllWidgets(
                            context = appCtx,
                            title = lastTrack.title,
                            artist = lastTrack.artist,
                            isPlaying = false,
                            art = art,
                            subtitleOverride = MediaNotificationManager.formatTagSubtitle(lastTrack),
                            positionMs = posMs,
                            durationMs = durMs,
                            isShuffle = snap.isShuffle,
                            isFavorite = lastTrack.isFavorite,
                            formatBadge = buildFormatBadge(lastTrack),
                            immediate = immediate,
                            trackIdentityOverride = restoredIdentity,
                            trackIdOverride = lastTrack.id,
                            expectedVersion = coldStartVersion,
                            forceFullRebuild = forceFullRebuild
                        )
                    } else {
                        if (ObsidianApplication.getPlayerManagerOrNull()?.getCurrentTrack() != null ||
                            widgetStateVersion.get() != coldStartVersion
                        ) {
                            return@launch
                        }
                        lastWidgetTrackId = -1L
                        lastWidgetTrackIdentityKey = "none"
                        lastWidgetPlaying = false
                        lastWidgetDurationMs = 0L
                        lastWidgetPositionMs = 0L
                        updateAllWidgets(
                            context = appCtx,
                            title = appCtx.getString(R.string.widget_default_title),
                            artist = appCtx.getString(R.string.widget_not_playing),
                            isPlaying = false,
                            art = null,
                            subtitleOverride = appCtx.getString(R.string.widget_not_playing),
                            positionMs = 0L,
                            durationMs = 0L,
                            isShuffle = false,
                            isFavorite = false,
                            formatBadge = appCtx.getString(R.string.widget_default_badge),
                            immediate = immediate,
                            trackIdentityOverride = "none",
                            trackIdOverride = -1L,
                            expectedVersion = coldStartVersion,
                            forceFullRebuild = forceFullRebuild
                        )
                    }
                }
            }
        }

        /**
         * Zero-latency partial update for interactive Shuffle & Favorite toggles on expanded widgets.
         * Never re-inflates the widget layout or re-serializes artwork over Binder.
         */
        fun updateToggleControlsImmediate(
            context: Context,
            isShuffle: Boolean,
            isFavorite: Boolean
        ) {
            if (canSkipWidgetWorkNow()) return
            val appCtx = context.applicationContext
            val toggleGen = widgetToggleGeneration.incrementAndGet()
            lastAppliedShuffle = isShuffle
            lastAppliedFavorite = isFavorite
            lastPublishedSnapshot = lastPublishedSnapshot?.copy(
                isShuffle = isShuffle,
                isFavorite = isFavorite
            )
            widgetIoScope.launch {
                try {
                    widgetPushMutex.withLock {
                        if (widgetToggleGeneration.get() != toggleGen) return@withLock
                        val mgr = AppWidgetManager.getInstance(appCtx)
                        val expandedIds = mgr.getAppWidgetIds(ComponentName(appCtx, ObsidianExpandedWidgetProvider::class.java))
                        if (expandedIds.isEmpty()) return@withLock
                        val partialExpanded = RemoteViews(appCtx.packageName, R.layout.widget_obsidian_expanded).apply {
                            applyExpandedToggleViews(appCtx, this, isShuffle, isFavorite)
                        }
                        for (id in expandedIds) {
                            if (widgetToggleGeneration.get() != toggleGen) return@withLock
                            runCatching { partialUpdateDispatcher(mgr, id, partialExpanded) }
                                .onFailure { Log.w(TAG, "Expanded toggle partial update failed (id=$id): ${it.message}") }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "updateToggleControlsImmediate failed: ${t.message}")
                }
            }
        }

        internal fun currentStateVersion(): Long = widgetStateVersion.get()

        /**
         * Immediate idle reset for "remove queue completely".
         * Bumps state version so stale in-flight widget updates cannot overwrite idle visuals.
         */
        fun resetWidgetsToIdle(context: Context) {
            val appCtx = context.applicationContext
            val version = widgetStateVersion.incrementAndGet()
            lastWidgetTrackId = -1L
            lastWidgetTrackIdentityKey = "none"
            lastWidgetPlaying = false
            lastWidgetDurationMs = 0L
            lastWidgetPositionMs = 0L
            updateAllWidgets(
                context = appCtx,
                title = appCtx.getString(R.string.widget_default_title),
                artist = appCtx.getString(R.string.widget_not_playing),
                isPlaying = false,
                art = null,
                subtitleOverride = appCtx.getString(R.string.widget_not_playing),
                positionMs = 0L,
                durationMs = 0L,
                isShuffle = false,
                isFavorite = false,
                formatBadge = appCtx.getString(R.string.widget_default_badge),
                immediate = true,
                forceFullRebuild = true,
                trackIdentityOverride = "none",
                trackIdOverride = -1L,
                expectedVersion = version
            )
        }

        fun updateWidgetsFromSnapshot(context: Context, track: DownloadedTrack?, isPlaying: Boolean) {
            if (track == null) return
            val appCtx = context.applicationContext
            val snap = captureLiveTrackSnapshot(appCtx, track, fallbackIsPlaying = isPlaying)

            val cachedArt = FastAlbumArtHelper.getMemoryCachedBitmap(
                FastAlbumArtHelper.buildTrackCacheKey(track, "384")
            )?.takeIf { !it.isRecycled }

            if (cachedArt != null) {
                updateAllWidgets(
                    context = appCtx,
                    title = snap.title,
                    artist = snap.artist,
                    isPlaying = snap.isPlaying,
                    art = cachedArt,
                    subtitleOverride = snap.subtitle,
                    positionMs = snap.positionMs,
                    durationMs = snap.durationMs,
                    isShuffle = snap.isShuffle,
                    isFavorite = snap.isFavorite,
                    formatBadge = snap.formatBadge,
                    trackIdentityOverride = snap.trackIdentityKey,
                    trackIdOverride = snap.trackId,
                    expectedVersion = snap.version
                )
            } else {
                updateAllWidgets(
                    context = appCtx,
                    title = snap.title,
                    artist = snap.artist,
                    isPlaying = snap.isPlaying,
                    art = null,
                    subtitleOverride = snap.subtitle,
                    positionMs = snap.positionMs,
                    durationMs = snap.durationMs,
                    isShuffle = snap.isShuffle,
                    isFavorite = snap.isFavorite,
                    formatBadge = snap.formatBadge,
                    trackIdentityOverride = snap.trackIdentityKey,
                    trackIdOverride = snap.trackId,
                    expectedVersion = snap.version
                )
                val requestVersion = snap.version
                loadTrackArtworkBitmap(appCtx, track, requestVersion = requestVersion) { art ->
                    if (art != null && !art.isRecycled) {
                        if (!isArtworkCallbackStillCurrent(track, requestVersion)) return@loadTrackArtworkBitmap
                        val livePm = ObsidianApplication.getPlayerManagerOrNull()
                        val liveTrack = livePm?.getCurrentTrack()
                        val effectivePlaying = if (liveTrack != null && trackIdentityKey(liveTrack) == snap.trackIdentityKey) {
                            livePm.isPlaying() || livePm.playWhenReady()
                        } else {
                            lastWidgetPlaying ?: isPlaying
                        }
                        val freshSnap = captureLiveTrackSnapshot(
                            context = appCtx,
                            track = liveTrack ?: track,
                            fallbackIsPlaying = effectivePlaying
                        )
                        updateAllWidgets(
                            context = appCtx,
                            title = freshSnap.title,
                            artist = freshSnap.artist,
                            isPlaying = freshSnap.isPlaying,
                            art = art,
                            subtitleOverride = freshSnap.subtitle,
                            positionMs = freshSnap.positionMs,
                            durationMs = freshSnap.durationMs,
                            isShuffle = freshSnap.isShuffle,
                            isFavorite = freshSnap.isFavorite,
                            formatBadge = freshSnap.formatBadge,
                            trackIdentityOverride = freshSnap.trackIdentityKey,
                            trackIdOverride = freshSnap.trackId,
                            expectedVersion = freshSnap.version
                        )
                    }
                }
            }
        }

        fun updateProgressTickIfNeeded(
            context: Context,
            track: DownloadedTrack,
            positionMs: Long,
            durationMs: Long,
            isPlaying: Boolean,
            force: Boolean = false
        ) {
            if (!force && canSkipWidgetWorkNow()) return

            val appCtx = context.applicationContext
            val nowElapsed = SystemClock.elapsedRealtime()
            val incomingIdentityKey = trackIdentityKey(track)
            val safeDurationMs = when {
                durationMs > 0L -> durationMs
                track.durationSeconds > 0 -> track.durationSeconds * 1000L
                else -> 0L
            }
            val hasKnownDuration = safeDurationMs > 0L
            val maxSec = if (hasKnownDuration) (safeDurationMs / 1000L).toInt().coerceAtLeast(1) else 0
            val rawPositionMs = if (hasKnownDuration) {
                positionMs.coerceIn(0L, safeDurationMs)
            } else {
                positionMs.coerceAtLeast(0L)
            }

            val trackChanged = incomingIdentityKey != lastWidgetTrackIdentityKey ||
                track.id != lastWidgetTrackId ||
                (lastAppliedTrackIdentityKey.isNotEmpty() && incomingIdentityKey != lastAppliedTrackIdentityKey)
            val playingChanged = isPlaying != lastWidgetPlaying ||
                (lastAppliedPlaying != null && isPlaying != lastAppliedPlaying)
            val durationChanged = when {
                hasKnownDuration -> lastWidgetDurationMs <= 0L ||
                    abs(safeDurationMs - lastWidgetDurationMs) >= 1_000L ||
                    (lastAppliedMaxSec > 0 && maxSec != lastAppliedMaxSec)
                else -> lastWidgetDurationMs > 0L
            }
            // The bar is projected from the last applied anchor instead of the raw tick, so it
            // advances smoothly even when ExoPlayer callbacks arrive late or at a coarse cadence.
            val interpolatedPositionMs = projectWidgetProgressMs(
                nowElapsedMs = nowElapsed,
                isPlaying = isPlaying,
                fallbackPositionMs = rawPositionMs,
                durationMs = safeDurationMs
            )
            val positionDiscontinuity = lastWidgetPositionMs >= 0L &&
                abs(rawPositionMs - interpolatedPositionMs) > WIDGET_PROGRESS_REANCHOR_TOLERANCE_MS
            // Seeks and forced syncs re-anchor to the authoritative position immediately, so the
            // bar can never interpolate backwards from a stale anchor.
            val reanchor = force || trackChanged || playingChanged || positionDiscontinuity
            val displayPositionMs = if (reanchor) rawPositionMs else interpolatedPositionMs
            val posSec = if (hasKnownDuration) {
                (displayPositionMs / 1000f).roundToInt().coerceIn(0, maxSec)
            } else {
                0
            }
            val throttleElapsed = isPlaying &&
                (nowElapsed - lastProgressPushElapsedMs >= WIDGET_PROGRESS_THROTTLE_MS)
            // Progress-only partials are skipped below half a second of visible movement.
            val progressMoved = isPlaying &&
                posSec != lastAppliedPosSec &&
                abs(displayPositionMs - lastWidgetPositionMs) >= WIDGET_PROGRESS_MIN_DELTA_MS

            val subtitle = resolveWidgetSubtitle(appCtx, track, rawPositionMs)
            val subtitleChanged = subtitle != lastWidgetSubtitle ||
                (lastAppliedSubtitle != null && subtitle != lastAppliedSubtitle)

            // Progress-only movement must wait for the 4s throttle; track/play/duration/
            // discontinuity/subtitle changes push immediately. (progressMoved alone no longer
            // bypasses the throttle every second.)
            val shouldPush = force ||
                trackChanged ||
                playingChanged ||
                durationChanged ||
                positionDiscontinuity ||
                subtitleChanged ||
                throttleElapsed

            if (!shouldPush) {
                return
            }

            if (trackChanged) {
                widgetStateVersion.incrementAndGet()
            }
            lastWidgetTrackId = track.id
            lastWidgetTrackIdentityKey = incomingIdentityKey
            lastWidgetSubtitle = subtitle
            lastWidgetPlaying = isPlaying
            lastWidgetDurationMs = safeDurationMs
            lastWidgetPositionMs = displayPositionMs
            lastProgressPushElapsedMs = nowElapsed

            val fullGenSnap = widgetFullGeneration.get()
            val partialGen = widgetPartialGeneration.incrementAndGet()
            val chronometerBaseMs = nowElapsed - displayPositionMs
            // Lyric line changes, play/pause, seeks, track changes, and forced updates push immediately
            // with 0ms debounce so live lyrics and seeks stay frame-accurate and never get coalesced away.
            val immediatePush = force || trackChanged || playingChanged || positionDiscontinuity || subtitleChanged || durationChanged

            widgetIoScope.launch {
                try {
                    if (!immediatePush) {
                        delay(WIDGET_COALESCE_DEBOUNCE_MS)
                    }
                    // Only bail out if a newer partial superseded us, OR a newer full update ALREADY applied
                    // the same (or fresher) subtitle for this track. Never drop a newer lyric line!
                    if (widgetPartialGeneration.get() != partialGen) {
                        return@launch
                    }
                    if (widgetFullGeneration.get() != fullGenSnap &&
                        lastAppliedTrackIdentityKey == incomingIdentityKey &&
                        lastAppliedSubtitle == subtitle &&
                        lastAppliedPlaying == isPlaying
                    ) {
                        return@launch
                    }

                    val mgr = AppWidgetManager.getInstance(appCtx)
                    val compactIds = mgr.getAppWidgetIds(ComponentName(appCtx, ObsidianWidgetProvider::class.java))
                    val expandedIds = mgr.getAppWidgetIds(ComponentName(appCtx, ObsidianExpandedWidgetProvider::class.java))
                    val hasAny = compactIds.isNotEmpty() || expandedIds.isNotEmpty()
                    cachedHasActiveWidgets = hasAny
                    lastWidgetPresenceCheckMs = SystemClock.elapsedRealtime()
                    if (!hasAny) return@launch

                    val appliedTrackChanged = trackChanged || lastAppliedTrackIdentityKey != incomingIdentityKey
                    val appliedSubtitleChanged = force || appliedTrackChanged || lastAppliedSubtitle != subtitle
                    val appliedPlayingChanged = force || appliedTrackChanged || lastAppliedPlaying != isPlaying
                    val appliedDurationChanged = force || appliedTrackChanged || lastAppliedMaxSec != maxSec
                    val appliedProgressChanged = force || appliedTrackChanged || appliedDurationChanged || lastAppliedPosSec != posSec
                    val chronometerDriftMs = if (lastAppliedChronometerBaseMs == Long.MIN_VALUE) {
                        Long.MAX_VALUE
                    } else {
                        abs(chronometerBaseMs - lastAppliedChronometerBaseMs)
                    }
                    val needChronometerSync = force ||
                        appliedTrackChanged ||
                        appliedPlayingChanged ||
                        positionDiscontinuity ||
                        !isPlaying ||
                        chronometerDriftMs >= 2_500L

                    val playPauseDesc = if (appliedPlayingChanged) {
                        appCtx.getString(if (isPlaying) R.string.notif_action_pause else R.string.notif_action_play)
                    } else null
                    val playPauseIcon = if (isPlaying) R.drawable.ic_notif_pause else R.drawable.ic_notif_play
                    val badgeText = if (appliedTrackChanged) buildFormatBadge(track) else null
                    val durText = if (appliedDurationChanged) formatTimeSec(maxSec) else null

                    widgetPushMutex.withLock {
                        if (widgetPartialGeneration.get() != partialGen) return@withLock
                        if (compactIds.isNotEmpty()) {
                            val compactHasChanges = appliedTrackChanged || appliedSubtitleChanged || appliedProgressChanged || appliedPlayingChanged
                            if (compactHasChanges) {
                                val partialCompact = RemoteViews(appCtx.packageName, R.layout.widget_obsidian).apply {
                                    if (appliedTrackChanged) {
                                        setTextViewText(R.id.widget_title, track.title)
                                    }
                                    if (appliedSubtitleChanged) {
                                        setTextViewText(R.id.widget_artist, subtitle)
                                    }
                                    if (appliedProgressChanged) {
                                        setProgressBar(R.id.widget_progress, maxSec, posSec, !hasKnownDuration)
                                    }
                                    if (appliedPlayingChanged && playPauseDesc != null) {
                                        setImageViewResource(R.id.widget_btn_play, playPauseIcon)
                                        setContentDescription(R.id.widget_btn_play, playPauseDesc)
                                    }
                                }
                                for (id in compactIds) {
                                    if (widgetPartialGeneration.get() != partialGen) return@withLock
                                    runCatching { partialUpdateDispatcher(mgr, id, partialCompact) }
                                        .onFailure { Log.w(TAG, "Compact widget partial update failed (id=$id): ${it.message}") }
                                }
                            }
                        }

                        if (expandedIds.isNotEmpty()) {
                            val expandedHasChanges = appliedTrackChanged ||
                                appliedSubtitleChanged ||
                                appliedProgressChanged ||
                                appliedPlayingChanged ||
                                appliedDurationChanged ||
                                needChronometerSync
                            if (expandedHasChanges) {
                                val partialExpanded = RemoteViews(appCtx.packageName, R.layout.widget_obsidian_expanded).apply {
                                    if (appliedTrackChanged) {
                                        setTextViewText(R.id.widget_expanded_title, track.title)
                                        if (badgeText != null) {
                                            setTextViewText(R.id.widget_expanded_badge, badgeText)
                                        }
                                    }
                                    if (appliedSubtitleChanged) {
                                        setTextViewText(R.id.widget_expanded_subtitle, subtitle)
                                    }
                                    if (needChronometerSync) {
                                        setChronometer(R.id.widget_expanded_pos, chronometerBaseMs, null, isPlaying)
                                        // Never overwrite a running Chronometer with setTextViewText — it snaps M:SS over MM:SS
                                        // and causes visual jitter on every lyric change. Only set exact text when paused.
                                        if (!isPlaying) {
                                            setTextViewText(
                                                R.id.widget_expanded_pos,
                                                formatChronometerTimeSec((displayPositionMs / 1000L).toInt().coerceAtLeast(0))
                                            )
                                        }
                                    }
                                    if (appliedDurationChanged && durText != null) {
                                        setTextViewText(R.id.widget_expanded_dur, durText)
                                    }
                                    if (appliedProgressChanged) {
                                        setProgressBar(R.id.widget_expanded_progress, maxSec, posSec, !hasKnownDuration)
                                    }
                                    if (appliedPlayingChanged && playPauseDesc != null) {
                                        setImageViewResource(R.id.widget_expanded_btn_play, playPauseIcon)
                                        setContentDescription(R.id.widget_expanded_btn_play, playPauseDesc)
                                    }
                                }
                                for (id in expandedIds) {
                                    if (widgetPartialGeneration.get() != partialGen) return@withLock
                                    runCatching { partialUpdateDispatcher(mgr, id, partialExpanded) }
                                        .onFailure { Log.w(TAG, "Expanded widget partial update failed (id=$id): ${it.message}") }
                                }
                            }
                        }

                        // Commit applied state ONLY after pushing to AppWidgetManager succeeds.
                        lastAppliedTrackIdentityKey = incomingIdentityKey
                        lastAppliedSubtitle = subtitle
                        lastAppliedPlaying = isPlaying
                        lastAppliedMaxSec = maxSec
                        lastAppliedPosSec = posSec
                        if (needChronometerSync) {
                            lastAppliedChronometerBaseMs = chronometerBaseMs
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "Widget state sync failed: ${t.message}")
                }
            }
        }

        /**
         * Projects the on-screen progress from the last applied anchor
         * (position + elapsed real time * playback speed) instead of the raw player tick.
         */
        private fun projectWidgetProgressMs(
            nowElapsedMs: Long,
            isPlaying: Boolean,
            fallbackPositionMs: Long,
            durationMs: Long
        ): Long {
            val anchorPositionMs = lastWidgetPositionMs
            val anchorElapsedMs = lastProgressPushElapsedMs
            if (!isPlaying || anchorPositionMs < 0L || anchorElapsedMs <= 0L) return fallbackPositionMs
            val speed = runCatching {
                ObsidianApplication.getPlayerManagerOrNull()?.getPlaybackSpeed() ?: 1f
            }.getOrDefault(1f).let { if (it.isFinite() && it > 0f) it else 1f }
            val elapsedMs = (nowElapsedMs - anchorElapsedMs).coerceAtLeast(0L)
            val projectedMs = anchorPositionMs + (elapsedMs * speed.toDouble()).toLong()
            return if (durationMs > 0L) {
                projectedMs.coerceIn(0L, durationMs)
            } else {
                projectedMs.coerceAtLeast(0L)
            }
        }

        fun loadTrackArtworkBitmap(
            context: Context,
            track: DownloadedTrack,
            requestVersion: Long = widgetStateVersion.get(),
            onLoaded: (Bitmap?) -> Unit
        ) {
            val appCtx = context.applicationContext
            val artworkGen = activeArtworkRequestGeneration.incrementAndGet()
            val requestedKey = trackIdentityKey(track)
            widgetIoScope.launch {
                val fast = runCatching {
                    FastAlbumArtHelper.getArtworkBitmap(appCtx, track, targetSize = 256)?.takeIf { !it.isRecycled }
                }.getOrNull()
                if (fast != null) {
                    if (activeArtworkRequestGeneration.get() == artworkGen &&
                        isArtworkCallbackStillCurrent(track, requestVersion)
                    ) {
                        onLoaded(fast)
                    }
                    return@launch
                }

                if (activeArtworkRequestGeneration.get() != artworkGen ||
                    !isArtworkCallbackStillCurrent(track, requestVersion)
                ) {
                    return@launch
                }

                val resolvedArtPath = FastAlbumArtHelper.resolveArtworkPathSync(appCtx, track)
                val safeResolvedArt = if (resolvedArtPath.startsWith("http://", ignoreCase = true)) {
                    "https://" + resolvedArtPath.substring(7)
                } else resolvedArtPath
                val safeAlbumArtUrl = if (track.albumArtUrl.startsWith("http://", ignoreCase = true)) {
                    "https://" + track.albumArtUrl.substring(7)
                } else track.albumArtUrl
                val dataModel: Any = when {
                    safeResolvedArt.isNotBlank() && java.io.File(safeResolvedArt).exists() -> java.io.File(safeResolvedArt)
                    safeResolvedArt.startsWith("https://", ignoreCase = true) -> safeResolvedArt
                    safeResolvedArt.startsWith("content://") -> android.net.Uri.parse(safeResolvedArt)
                    safeAlbumArtUrl.startsWith("https://", ignoreCase = true) -> safeAlbumArtUrl
                    safeAlbumArtUrl.startsWith("content://") -> android.net.Uri.parse(safeAlbumArtUrl)
                    safeAlbumArtUrl.startsWith("/") && java.io.File(safeAlbumArtUrl).exists() -> java.io.File(safeAlbumArtUrl)
                    track.localFilePath.isNotBlank() && java.io.File(track.localFilePath).exists() -> java.io.File(track.localFilePath)
                    else -> safeAlbumArtUrl.ifBlank { track.localFilePath }
                }

                val request = coil.request.ImageRequest.Builder(appCtx)
                    .data(dataModel)
                    .bitmapConfig(Bitmap.Config.ARGB_8888)
                    .allowRgb565(false)
                    .precision(coil.size.Precision.EXACT)
                    .allowHardware(false)
                    .size(256, 256)
                    .target(
                        onSuccess = { drawable ->
                            if (activeArtworkRequestGeneration.get() != artworkGen) return@target
                            if (lastWidgetTrackIdentityKey.isNotEmpty() && lastWidgetTrackIdentityKey != requestedKey) return@target
                            if (!isArtworkCallbackStillCurrent(track, requestVersion)) return@target
                            val bmp = (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                            onLoaded(bmp)
                        },
                        onError = { _ ->
                            if (activeArtworkRequestGeneration.get() == artworkGen &&
                                isArtworkCallbackStillCurrent(track, requestVersion)
                            ) {
                                onLoaded(null)
                            }
                        }
                    )
                    .build()
                coil.Coil.imageLoader(appCtx).enqueue(request)
            }
        }

        private fun safeWidgetBitmap(art: Bitmap?): Bitmap? {
            if (art == null || art.isRecycled) return null
            val genId = art.generationId
            synchronized(artCacheLock) {
                val cached = cachedBoundedArt
                if (cached != null && !cached.isRecycled && cachedArtSourceGenId == genId) {
                    return cached
                }
            }
            val bounded = SafeArtworkBitmapHelper.ensureBoundedArgb8888(
                source = art,
                maxDimPx = SafeArtworkBitmapHelper.MAX_WIDGET_ART_PX
            )
            if (bounded != null && !bounded.isRecycled) {
                synchronized(artCacheLock) {
                    cachedArtSourceGenId = genId
                    cachedBoundedArt = bounded
                }
            }
            return bounded
        }

        fun updateAllWidgets(
            context: Context,
            title: String,
            artist: String,
            isPlaying: Boolean,
            art: Bitmap?,
            subtitleOverride: String? = null,
            positionMs: Long = 0L,
            durationMs: Long = 0L,
            isShuffle: Boolean = false,
            isFavorite: Boolean = false,
            formatBadge: String = "",
            immediate: Boolean = false,
            trackIdentityOverride: String? = null,
            trackIdOverride: Long? = null,
            expectedVersion: Long? = null,
            forceFullRebuild: Boolean = false
        ) {
            val appCtx = context.applicationContext
            if (expectedVersion != null && expectedVersion < widgetStateVersion.get()) {
                return
            }

            val subtitle = subtitleOverride?.takeIf { it.isNotBlank() } ?: artist
            val resolvedVersion = expectedVersion ?: widgetStateVersion.incrementAndGet()
            val livePm = ObsidianApplication.getPlayerManagerOrNull()
            val liveTrack = livePm?.getCurrentTrack()
            val resolvedIdentity = trackIdentityOverride
                ?: liveTrack?.takeIf { it.title == title && it.artist == artist }?.let { trackIdentityKey(it) }
                ?: "meta:|${title.trim().lowercase()}|${artist.trim().lowercase()}"
            val resolvedTrackId = trackIdOverride
                ?: liveTrack?.takeIf { it.title == title && it.artist == artist }?.id
                ?: lastWidgetTrackId

            // Prevent delayed structural syncs from snapping position backward after an instant seek tap
            val effectivePositionMs = if (expectedVersion == null &&
                liveTrack != null &&
                trackIdentityKey(liveTrack) == resolvedIdentity
            ) {
                runCatching { livePm.getCurrentPositionMs().coerceAtLeast(0L) }.getOrDefault(positionMs)
            } else {
                positionMs
            }

            val playStateChanged = lastAppliedPlaying != null && lastAppliedPlaying != isPlaying
            val toggleChanged = (lastAppliedShuffle != null && lastAppliedShuffle != isShuffle) ||
                (lastAppliedFavorite != null && lastAppliedFavorite != isFavorite)

            lastWidgetTrackId = resolvedTrackId
            lastWidgetTrackIdentityKey = resolvedIdentity
            lastWidgetSubtitle = subtitle
            lastWidgetPlaying = isPlaying
            lastWidgetDurationMs = durationMs
            lastWidgetPositionMs = effectivePositionMs
            lastProgressPushElapsedMs = SystemClock.elapsedRealtime()
            lastPublishedSnapshot = WidgetStateSnapshot(
                version = resolvedVersion,
                trackIdentityKey = resolvedIdentity,
                trackId = resolvedTrackId,
                title = title,
                artist = artist,
                subtitle = subtitle,
                isPlaying = isPlaying,
                positionMs = effectivePositionMs,
                durationMs = durationMs,
                isShuffle = isShuffle,
                isFavorite = isFavorite,
                formatBadge = formatBadge
            )

            val fullGen = widgetFullGeneration.incrementAndGet()
            val capturedToggleGen = widgetToggleGeneration.get()

            if (!immediate && !forceFullRebuild && !playStateChanged && !toggleChanged && canSkipWidgetWorkNow()) return
            widgetIoScope.launch {
                try {
                    if (!immediate && !forceFullRebuild && !playStateChanged && !toggleChanged) {
                        delay(WIDGET_COALESCE_DEBOUNCE_MS)
                    }
                    if (widgetFullGeneration.get() != fullGen) return@launch
                    val appWidgetManager = AppWidgetManager.getInstance(appCtx)
                    val compactIds = appWidgetManager.getAppWidgetIds(ComponentName(appCtx, ObsidianWidgetProvider::class.java))
                    val expandedIds = appWidgetManager.getAppWidgetIds(ComponentName(appCtx, ObsidianExpandedWidgetProvider::class.java))
                    val hasAny = compactIds.isNotEmpty() || expandedIds.isNotEmpty()
                    cachedHasActiveWidgets = hasAny
                    lastWidgetPresenceCheckMs = SystemClock.elapsedRealtime()
                    if (!hasAny) return@launch

                    val scaledArt = safeWidgetBitmap(art)
                    val safeDurationMs = durationMs.coerceAtLeast(0L)
                    val hasKnownDuration = safeDurationMs > 0L
                    val maxSec = if (hasKnownDuration) (safeDurationMs / 1000L).toInt().coerceAtLeast(1) else 0
                    val safePositionMs = if (hasKnownDuration) {
                        effectivePositionMs.coerceIn(0L, maxSec * 1000L)
                    } else {
                        effectivePositionMs.coerceAtLeast(0L)
                    }
                    val posSec = if (hasKnownDuration) {
                        (safePositionMs / 1000L).toInt().coerceIn(0, maxSec)
                    } else {
                        0
                    }
                    val badge = formatBadge.ifBlank { appCtx.getString(R.string.widget_default_badge) }
                    val structuralKey = "$resolvedIdentity|$title|$badge|${scaledArt?.generationId ?: 0}"

                    widgetPushMutex.withLock {
                        if (widgetFullGeneration.get() != fullGen) return@withLock

                        // If an instant Shuffle/Favorite tap occurred while this rebuild was queued,
                        // preserve the newer toggle state so the rebuild cannot revert user taps.
                        val toggleAdvanced = widgetToggleGeneration.get() != capturedToggleGen
                        val effectiveShuffle = if (toggleAdvanced) (lastAppliedShuffle ?: isShuffle) else isShuffle
                        val effectiveFavorite = if (toggleAdvanced) (lastAppliedFavorite ?: isFavorite) else isFavorite

                        // Fast partial path: if track, title, badge, and artwork haven't changed and full layout is already bound,
                        // update only dynamic controls (play/pause, shuffle, favorite, progress, chronometer, lyrics)
                        // without re-inflating the widget hierarchy or re-sending a 262KB bitmap over Binder.
                        val canUseFastPartial = !forceFullRebuild &&
                            hasAppliedFullWidgetLayout &&
                            lastAppliedFullStructuralKey == structuralKey

                        if (canUseFastPartial) {
                            val playPauseIcon = if (isPlaying) R.drawable.ic_notif_pause else R.drawable.ic_notif_play
                            val playPauseDesc = appCtx.getString(if (isPlaying) R.string.notif_action_pause else R.string.notif_action_play)
                            val nowElapsed = SystemClock.elapsedRealtime()
                            val chronometerBaseMs = nowElapsed - safePositionMs
                            val durText = formatTimeSec(maxSec)

                            if (compactIds.isNotEmpty()) {
                                val partialCompact = RemoteViews(appCtx.packageName, R.layout.widget_obsidian).apply {
                                    setTextViewText(R.id.widget_artist, subtitle)
                                    setProgressBar(R.id.widget_progress, maxSec, posSec, !hasKnownDuration)
                                    setImageViewResource(R.id.widget_btn_play, playPauseIcon)
                                    setContentDescription(R.id.widget_btn_play, playPauseDesc)
                                }
                                for (id in compactIds) {
                                    if (widgetFullGeneration.get() != fullGen) return@withLock
                                    runCatching { partialUpdateDispatcher(appWidgetManager, id, partialCompact) }
                                        .onFailure { Log.w(TAG, "Compact fast partial update failed (id=$id): ${it.message}") }
                                }
                            }

                            if (expandedIds.isNotEmpty()) {
                                val partialExpanded = RemoteViews(appCtx.packageName, R.layout.widget_obsidian_expanded).apply {
                                    setTextViewText(R.id.widget_expanded_subtitle, subtitle)
                                    setChronometer(R.id.widget_expanded_pos, chronometerBaseMs, null, isPlaying)
                                    if (!isPlaying) {
                                        setTextViewText(R.id.widget_expanded_pos, formatChronometerTimeSec(posSec))
                                    }
                                    setTextViewText(R.id.widget_expanded_dur, durText)
                                    setProgressBar(R.id.widget_expanded_progress, maxSec, posSec, !hasKnownDuration)
                                    setImageViewResource(R.id.widget_expanded_btn_play, playPauseIcon)
                                    setContentDescription(R.id.widget_expanded_btn_play, playPauseDesc)
                                    applyExpandedToggleViews(appCtx, this, effectiveShuffle, effectiveFavorite)
                                }
                                for (id in expandedIds) {
                                    if (widgetFullGeneration.get() != fullGen) return@withLock
                                    runCatching { partialUpdateDispatcher(appWidgetManager, id, partialExpanded) }
                                        .onFailure { Log.w(TAG, "Expanded fast partial update failed (id=$id): ${it.message}") }
                                }
                            }

                            lastAppliedTrackIdentityKey = resolvedIdentity
                            lastAppliedSubtitle = subtitle
                            lastAppliedPlaying = isPlaying
                            lastAppliedMaxSec = maxSec
                            lastAppliedPosSec = posSec
                            lastAppliedShuffle = effectiveShuffle
                            lastAppliedFavorite = effectiveFavorite
                            lastAppliedChronometerBaseMs = chronometerBaseMs
                            return@withLock
                        }

                        for (id in compactIds) {
                            if (widgetFullGeneration.get() != fullGen) return@withLock
                            updateCompactWidget(
                                context = appCtx,
                                appWidgetManager = appWidgetManager,
                                appWidgetId = id,
                                art = scaledArt,
                                subtitle = subtitle,
                                title = title,
                                isPlaying = isPlaying,
                                posSec = posSec,
                                maxSec = maxSec,
                                alreadyBoundedArt = true
                            )
                        }

                        for (id in expandedIds) {
                            if (widgetFullGeneration.get() != fullGen) return@withLock
                            updateExpandedWidget(
                                context = appCtx,
                                appWidgetManager = appWidgetManager,
                                appWidgetId = id,
                                art = scaledArt,
                                title = title,
                                subtitle = subtitle,
                                badge = badge,
                                isPlaying = isPlaying,
                                isShuffle = effectiveShuffle,
                                isFavorite = effectiveFavorite,
                                posSec = posSec,
                                maxSec = maxSec,
                                alreadyBoundedArt = true
                            )
                        }
                        lastAppliedTrackIdentityKey = resolvedIdentity
                        lastAppliedSubtitle = subtitle
                        lastAppliedPlaying = isPlaying
                        lastAppliedMaxSec = maxSec
                        lastAppliedPosSec = posSec
                        lastAppliedShuffle = effectiveShuffle
                        lastAppliedFavorite = effectiveFavorite
                        lastAppliedFullStructuralKey = structuralKey
                        hasAppliedFullWidgetLayout = true
                        lastAppliedChronometerBaseMs = SystemClock.elapsedRealtime() - safePositionMs
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "updateAllWidgets failed: ${t.message}")
                }
            }
        }

        internal fun pushRemoteViewsSafely(
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            views: RemoteViews,
            artViewId: Int,
            hasBitmapArt: Boolean,
            updateWidgetAction: (Int, RemoteViews) -> Unit = { id, rv -> appWidgetManager.updateAppWidget(id, rv) }
        ) {
            try {
                updateWidgetAction(appWidgetId, views)
            } catch (t: Throwable) {
                val isBinderOverflow = t is TransactionTooLargeException ||
                    t.cause is TransactionTooLargeException ||
                    t is IllegalArgumentException ||
                    t is RuntimeException
                Log.w(TAG, "Widget update failed for id=$appWidgetId (hasBitmapArt=$hasBitmapArt): ${t.message}")
                if (hasBitmapArt && isBinderOverflow) {
                    try {
                        views.setImageViewResource(artViewId, R.drawable.ic_notification_obsidian)
                        updateWidgetAction(appWidgetId, views)
                    } catch (retryErr: Throwable) {
                        Log.w(TAG, "Widget fallback retry failed for id=$appWidgetId: ${retryErr.message}")
                    }
                }
            }
        }

        internal fun updateCompactWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            art: Bitmap?,
            subtitle: String,
            title: String,
            isPlaying: Boolean,
            posSec: Int,
            maxSec: Int,
            alreadyBoundedArt: Boolean = false
        ) {
            try {
                val views = RemoteViews(context.packageName, R.layout.widget_obsidian)
                views.setTextViewText(R.id.widget_title, title)
                views.setTextViewText(R.id.widget_artist, subtitle)

                val options = runCatching { appWidgetManager.getAppWidgetOptions(appWidgetId) }.getOrNull()
                val minWidthDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) ?: 250
                val isNarrowCompact = minWidthDp in 1 until COMPACT_NARROW_WIDTH_THRESHOLD_DP
                views.setViewVisibility(R.id.widget_art, if (isNarrowCompact) View.GONE else View.VISIBLE)

                val safeArt = if (alreadyBoundedArt) art else safeWidgetBitmap(art)
                val hasBitmapArt = !isNarrowCompact && safeArt != null && !safeArt.isRecycled
                if (hasBitmapArt) {
                    views.setImageViewBitmap(R.id.widget_art, safeArt)
                } else {
                    views.setImageViewResource(R.id.widget_art, R.drawable.ic_notification_obsidian)
                }

                views.setImageViewResource(
                    R.id.widget_btn_play,
                    if (isPlaying) R.drawable.ic_notif_pause else R.drawable.ic_notif_play
                )
                views.setContentDescription(
                    R.id.widget_btn_play,
                    context.getString(if (isPlaying) R.string.notif_action_pause else R.string.notif_action_play)
                )
                views.setProgressBar(R.id.widget_progress, maxSec, posSec, maxSec <= 0)

                val pendingMain = com.anuj.obsidian.util.ObsidianPermissionHelper.createLaunchMainActivityPendingIntent(
                    context = context,
                    requestCode = 0,
                    resumeFromTile = false
                )
                // Scope app-open click to header so tapping seek bar or near buttons never accidentally opens the app
                views.setOnClickPendingIntent(R.id.widget_header, pendingMain)
                views.setOnClickPendingIntent(
                    R.id.widget_btn_play,
                    getWidgetActionPendingIntent(context, ObsidianPlaybackService.ACTION_PLAY_PAUSE, 201)
                )
                views.setOnClickPendingIntent(
                    R.id.widget_btn_prev,
                    getWidgetActionPendingIntent(context, ObsidianPlaybackService.ACTION_PREVIOUS, 202)
                )
                views.setOnClickPendingIntent(
                    R.id.widget_btn_next,
                    getWidgetActionPendingIntent(context, ObsidianPlaybackService.ACTION_NEXT, 203)
                )
                bindSeekSegments(
                    context = context,
                    views = views,
                    segmentIds = COMPACT_SEEK_SEGMENT_IDS,
                    percents = COMPACT_SEEK_PERCENTS,
                    baseRequestCode = 420
                )

                pushRemoteViewsSafely(appWidgetManager, appWidgetId, views, R.id.widget_art, hasBitmapArt)
            } catch (t: Throwable) {
                Log.w(TAG, "updateCompactWidget build failed for id=$appWidgetId: ${t.message}")
            }
        }

        private fun applyExpandedToggleViews(
            context: Context,
            views: RemoteViews,
            isShuffle: Boolean,
            isFavorite: Boolean
        ) {
            views.setImageViewResource(
                R.id.widget_expanded_btn_shuffle,
                if (isShuffle) R.drawable.ic_notif_shuffle_on else R.drawable.ic_widget_shuffle_off
            )
            views.setContentDescription(
                R.id.widget_expanded_btn_shuffle,
                if (isShuffle) "${context.getString(R.string.notif_action_shuffle)} On"
                else "${context.getString(R.string.notif_action_shuffle)} Off"
            )
            views.setImageViewResource(
                R.id.widget_expanded_btn_favorite,
                if (isFavorite) R.drawable.ic_widget_heart_filled else R.drawable.ic_widget_heart_outline
            )
            views.setContentDescription(
                R.id.widget_expanded_btn_favorite,
                context.getString(R.string.notif_action_favorite)
            )
        }

        private fun bindSeekSegments(
            context: Context,
            views: RemoteViews,
            segmentIds: IntArray,
            percents: FloatArray,
            baseRequestCode: Int
        ) {
            val count = minOf(segmentIds.size, percents.size)
            for (i in 0 until count) {
                val pct = percents[i]
                val pctInt = (pct * 100f).toInt().coerceIn(0, 100)
                views.setOnClickPendingIntent(
                    segmentIds[i],
                    getWidgetActionPendingIntent(
                        context = context,
                        action = ObsidianPlaybackService.ACTION_SEEK_TO,
                        reqCode = baseRequestCode + i,
                        seekPercent = pct
                    )
                )
                views.setContentDescription(
                    segmentIds[i],
                    context.getString(R.string.widget_action_seek_percent, pctInt)
                )
            }
        }

        internal fun updateExpandedWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            art: Bitmap?,
            title: String,
            subtitle: String,
            badge: String,
            isPlaying: Boolean,
            isShuffle: Boolean,
            isFavorite: Boolean,
            posSec: Int,
            maxSec: Int,
            alreadyBoundedArt: Boolean = false
        ) {
            try {
                val views = RemoteViews(context.packageName, R.layout.widget_obsidian_expanded)
                views.setTextViewText(R.id.widget_expanded_title, title)
                views.setTextViewText(R.id.widget_expanded_subtitle, subtitle)
                views.setTextViewText(R.id.widget_expanded_badge, badge)

                val chronometerBaseMs = SystemClock.elapsedRealtime() - (posSec.coerceAtLeast(0) * 1000L)
                views.setChronometer(R.id.widget_expanded_pos, chronometerBaseMs, null, isPlaying)
                if (!isPlaying) {
                    views.setTextViewText(R.id.widget_expanded_pos, formatChronometerTimeSec(posSec))
                }
                views.setTextViewText(R.id.widget_expanded_dur, formatTimeSec(maxSec))
                views.setProgressBar(R.id.widget_expanded_progress, maxSec, posSec, maxSec <= 0)

                val options = runCatching { appWidgetManager.getAppWidgetOptions(appWidgetId) }.getOrNull()
                val minWidthDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) ?: 250
                val minHeightDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 140) ?: 140
                val isNarrowExpanded = minWidthDp in 1 until EXPANDED_NARROW_WIDTH_THRESHOLD_DP
                val isShortExpanded = minHeightDp in 1 until EXPANDED_SHORT_HEIGHT_THRESHOLD_DP
                views.setViewVisibility(R.id.widget_expanded_art, if (isNarrowExpanded) View.GONE else View.VISIBLE)
                views.setViewVisibility(R.id.widget_expanded_badge, if (isShortExpanded) View.GONE else View.VISIBLE)

                val safeArt = if (alreadyBoundedArt) art else safeWidgetBitmap(art)
                val hasBitmapArt = !isNarrowExpanded && safeArt != null && !safeArt.isRecycled
                if (hasBitmapArt) {
                    views.setImageViewBitmap(R.id.widget_expanded_art, safeArt)
                } else {
                    views.setImageViewResource(R.id.widget_expanded_art, R.drawable.ic_notification_obsidian)
                }

                views.setImageViewResource(
                    R.id.widget_expanded_btn_play,
                    if (isPlaying) R.drawable.ic_notif_pause else R.drawable.ic_notif_play
                )
                views.setContentDescription(
                    R.id.widget_expanded_btn_play,
                    context.getString(if (isPlaying) R.string.notif_action_pause else R.string.notif_action_play)
                )
                applyExpandedToggleViews(context, views, isShuffle, isFavorite)

                val pendingMain = com.anuj.obsidian.util.ObsidianPermissionHelper.createLaunchMainActivityPendingIntent(
                    context = context,
                    requestCode = 1,
                    resumeFromTile = false
                )
                // Scope app-open click to header so tapping seek bar, time labels, or transport gaps never opens app
                views.setOnClickPendingIntent(R.id.widget_expanded_header, pendingMain)
                views.setOnClickPendingIntent(
                    R.id.widget_expanded_pos,
                    getWidgetActionPendingIntent(context, ObsidianPlaybackService.ACTION_REWIND, 306)
                )
                views.setOnClickPendingIntent(
                    R.id.widget_expanded_dur,
                    getWidgetActionPendingIntent(context, ObsidianPlaybackService.ACTION_FAST_FORWARD, 307)
                )
                bindSeekSegments(
                    context = context,
                    views = views,
                    segmentIds = EXPANDED_SEEK_SEGMENT_IDS,
                    percents = EXPANDED_SEEK_PERCENTS,
                    baseRequestCode = 400
                )
                views.setOnClickPendingIntent(
                    R.id.widget_expanded_btn_shuffle,
                    getWidgetActionPendingIntent(context, ObsidianPlaybackService.ACTION_SHUFFLE, 301)
                )
                views.setOnClickPendingIntent(
                    R.id.widget_expanded_btn_prev,
                    getWidgetActionPendingIntent(context, ObsidianPlaybackService.ACTION_PREVIOUS, 302)
                )
                views.setOnClickPendingIntent(
                    R.id.widget_expanded_btn_play,
                    getWidgetActionPendingIntent(context, ObsidianPlaybackService.ACTION_PLAY_PAUSE, 303)
                )
                views.setOnClickPendingIntent(
                    R.id.widget_expanded_btn_next,
                    getWidgetActionPendingIntent(context, ObsidianPlaybackService.ACTION_NEXT, 304)
                )
                views.setOnClickPendingIntent(
                    R.id.widget_expanded_btn_favorite,
                    getWidgetActionPendingIntent(context, ObsidianPlaybackService.ACTION_TOGGLE_FAVORITE, 305)
                )

                pushRemoteViewsSafely(appWidgetManager, appWidgetId, views, R.id.widget_expanded_art, hasBitmapArt)
            } catch (t: Throwable) {
                Log.w(TAG, "updateExpandedWidget build failed for id=$appWidgetId: ${t.message}")
            }
        }

        internal fun buildFormatBadge(track: DownloadedTrack): String {
            val fmt = track.format.uppercase().ifBlank { "AUDIO" }
            val sr = track.sampleRate.uppercase().takeIf { it.isNotBlank() }
            return if (sr != null) "$fmt • $sr" else fmt
        }

        internal fun formatTimeSec(sec: Int): String {
            val s = sec.coerceAtLeast(0)
            val m = s / 60
            val r = s % 60
            return buildString(6) {
                append(m)
                append(':')
                if (r < 10) append('0')
                append(r)
            }
        }

        internal fun formatChronometerTimeSec(sec: Int): String {
            val s = sec.coerceAtLeast(0)
            val h = s / 3600
            val m = (s % 3600) / 60
            val r = s % 60
            return buildString(8) {
                if (h > 0) {
                    append(h)
                    append(':')
                }
                if (m < 10) append('0')
                append(m)
                append(':')
                if (r < 10) append('0')
                append(r)
            }
        }

        internal fun getWidgetActionPendingIntent(
            context: Context,
            action: String,
            reqCode: Int,
            seekPercent: Float = -1f
        ): PendingIntent {
            val cacheKey = "bcast:$action:$reqCode:$seekPercent"
            pendingIntentCache[cacheKey]?.let { return it }
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, ObsidianWidgetActionReceiver::class.java).apply {
                this.action = action
                if (seekPercent >= 0f) {
                    putExtra(ObsidianPlaybackService.EXTRA_SEEK_PERCENT, seekPercent)
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getBroadcast(appCtx, reqCode, intent, flags)
            pendingIntentCache.putIfAbsent(cacheKey, pi)
            return pi
        }

        internal fun getServicePendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
            val cacheKey = "$action:$reqCode"
            pendingIntentCache[cacheKey]?.let { return it }
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, ObsidianPlaybackService::class.java).apply {
                this.action = action
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(appCtx, reqCode, intent, flags)
            } else {
                PendingIntent.getService(appCtx, reqCode, intent, flags)
            }
            pendingIntentCache.putIfAbsent(cacheKey, pi)
            return pi
        }
    }
}
