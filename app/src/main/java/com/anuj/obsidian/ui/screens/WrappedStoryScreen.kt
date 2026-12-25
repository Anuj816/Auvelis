package com.anuj.obsidian.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.*
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import coil.compose.AsyncImage
import com.anuj.obsidian.ObsidianCrashLogger
import com.anuj.obsidian.data.model.AnalyticsSummary
import com.anuj.obsidian.data.model.DownloadedTrack
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.components.TrackArtworkPlaceholder
import com.anuj.obsidian.ui.components.hasRealArtwork
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.ui.visualizer.DevicePerformanceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

// ---------------------------------------------------------------------------
// Pure slide model + builder (JVM-testable, no Compose involved)
// ---------------------------------------------------------------------------

internal enum class WrappedSlideKind {
    INTRO,
    MINUTES,
    NUMBERS,
    TOP_ARTIST,
    ARTISTS,
    TOP_TRACK,
    TRACKS,
    ALBUM,
    GENRE,
    RHYTHM,
    PURITY,
    PERSONA,
    OUTRO
}

internal data class WrappedStoryRow(
    val rank: Int,
    val title: String,
    val subtitle: String,
    val artwork: DownloadedTrack? = null
)

internal data class WrappedStorySlide(
    val kind: WrappedSlideKind,
    val eyebrow: String,
    val title: String,
    val value: String? = null,
    val unit: String? = null,
    val detail: String? = null,
    val pill: String? = null,
    val artwork: DownloadedTrack? = null,
    val rows: List<WrappedStoryRow> = emptyList(),
    val facts: List<Pair<String, String>> = emptyList(),
    val bars: List<Int> = emptyList()
)

/**
 * Builds the Wrapped story from the [summary] alone, in narrative order.
 *
 * Every slide is optional except the intro and outro: a slide is only added
 * when its source data exists, so the story never shows an invented number.
 */
internal fun buildWrappedStorySlides(summary: AnalyticsSummary): List<WrappedStorySlide> {
    if (!summary.hasEnoughData) return emptyList()

    val slides = ArrayList<WrappedStorySlide>(12)
    val periodLabel = summary.period.label
    val tracks = summary.topTracks

    fun artworkForArtist(artist: String): DownloadedTrack? =
        tracks.firstOrNull { it.first.artist.equals(artist, ignoreCase = true) }?.first

    fun artworkForAlbum(album: String): DownloadedTrack? =
        tracks.firstOrNull { it.first.album.equals(album, ignoreCase = true) }?.first

    slides += WrappedStorySlide(
        kind = WrappedSlideKind.INTRO,
        eyebrow = "${periodLabel.uppercase(Locale.ROOT)} · ON-DEVICE",
        title = "Your Auvelis Wrapped",
        detail = "The music you lived in, measured on this device - never in the cloud."
    )

    if (summary.totalListeningDurationMinutes > 0L) {
        slides += WrappedStorySlide(
            kind = WrappedSlideKind.MINUTES,
            eyebrow = "TIME WELL SPENT",
            title = "Minutes listened",
            value = formatStoryCount(summary.totalListeningDurationMinutes),
            unit = if (summary.totalListeningDurationMinutes == 1L) "minute" else "minutes",
            detail = if (summary.totalListeningDurationMinutes >= 60L) {
                "${formatStoryDuration(summary.totalListeningDurationMinutes)} of music"
            } else {
                null
            },
            pill = if (summary.totalPlays > 0) "${formatStoryCount(summary.totalPlays)} plays" else null
        )
    }

    val numberFacts = buildList {
        if (summary.totalPlays > 0) add("Plays" to formatStoryCount(summary.totalPlays))
        if (summary.uniqueTracksPlayed > 0) add("Songs" to formatStoryCount(summary.uniqueTracksPlayed))
        if (summary.uniqueArtistsPlayed > 0) add("Artists" to formatStoryCount(summary.uniqueArtistsPlayed))
        if (summary.listeningDaysLast30 > 0) add("Days · last 30" to formatStoryCount(summary.listeningDaysLast30))
        summary.topGenre?.takeIf { it.isNotBlank() }?.let { add("Genre" to it) }
    }
    if (numberFacts.size >= 2) {
        slides += WrappedStorySlide(
            kind = WrappedSlideKind.NUMBERS,
            eyebrow = "THE BIG PICTURE",
            title = "By the numbers",
            facts = numberFacts
        )
    }

    summary.topArtist?.takeIf { it.isNotBlank() && summary.topArtistPlays > 0 }?.let { artist ->
        slides += WrappedStorySlide(
            kind = WrappedSlideKind.TOP_ARTIST,
            eyebrow = "#1 ARTIST",
            title = artist,
            pill = "${formatStoryCount(summary.topArtistPlays)} plays",
            artwork = artworkForArtist(artist)
        )
    }

    if (summary.topArtists.size >= 3) {
        slides += WrappedStorySlide(
            kind = WrappedSlideKind.ARTISTS,
            eyebrow = "YOUR ROTATION",
            title = "Top artists",
            rows = summary.topArtists.take(5).mapIndexed { index, stat ->
                WrappedStoryRow(
                    rank = index + 1,
                    title = stat.artist,
                    subtitle = "${formatStoryCount(stat.totalPlays)} plays · ${formatStoryCount(stat.trackCount)} tracks",
                    artwork = artworkForArtist(stat.artist)
                )
            }
        )
    }

    summary.topTrack?.let { (track, plays) ->
        slides += WrappedStorySlide(
            kind = WrappedSlideKind.TOP_TRACK,
            eyebrow = "#1 SONG",
            title = track.title,
            detail = track.artist,
            pill = "${formatStoryCount(plays)} plays",
            artwork = track
        )
    }

    if (tracks.size >= 3) {
        slides += WrappedStorySlide(
            kind = WrappedSlideKind.TRACKS,
            eyebrow = "ON REPEAT",
            title = "Top songs",
            rows = tracks.take(5).mapIndexed { index, (track, plays) ->
                WrappedStoryRow(
                    rank = index + 1,
                    title = track.title,
                    subtitle = "${track.artist} · ${formatStoryCount(plays)} plays",
                    artwork = track
                )
            }
        )
    }

    summary.topAlbums.firstOrNull()?.let { album ->
        slides += WrappedStorySlide(
            kind = WrappedSlideKind.ALBUM,
            eyebrow = "#1 ALBUM",
            title = album.album,
            detail = album.artist.takeIf { it.isNotBlank() },
            pill = "${formatStoryCount(album.totalPlays)} plays",
            artwork = artworkForAlbum(album.album)
        )
    }

    summary.topGenre?.takeIf { it.isNotBlank() }?.let { genre ->
        slides += WrappedStorySlide(
            kind = WrappedSlideKind.GENRE,
            eyebrow = "#1 GENRE",
            title = genre,
            pill = if (summary.topGenrePlays > 0) "${formatStoryCount(summary.topGenrePlays)} plays" else null
        )
    }

    if (summary.hourlyDistribution.size == 24 && summary.hourlyDistribution.any { it > 0 }) {
        val rhythmFacts = buildList {
            summary.peakListeningHourLabel
                .takeIf { it.isNotBlank() && it != "—" }
                ?.let { add("Peak hour" to it) }
            if (summary.currentStreakDays > 0) {
                val days = summary.currentStreakDays
                add("Current streak" to "$days ${if (days == 1) "day" else "days"}")
            }
            if (summary.listeningDaysLast30 > 0) {
                add("Days · last 30" to formatStoryCount(summary.listeningDaysLast30))
            }
        }
        slides += WrappedStorySlide(
            kind = WrappedSlideKind.RHYTHM,
            eyebrow = "YOUR RHYTHM",
            title = "When you listen",
            facts = rhythmFacts,
            bars = summary.hourlyDistribution
        )
    }

    if (summary.losslessPurityPercent > 0) {
        slides += WrappedStorySlide(
            kind = WrappedSlideKind.PURITY,
            eyebrow = "LOSSLESS PURITY",
            title = "Lossless purity",
            value = "${summary.losslessPurityPercent}%",
            detail = "of your plays were lossless-grade files."
        )
    }

    if (summary.personaTitle.isNotBlank()) {
        slides += WrappedStorySlide(
            kind = WrappedSlideKind.PERSONA,
            eyebrow = "YOUR LISTENING PERSONA",
            title = summary.personaTitle,
            detail = summary.personaSubtitle.takeIf { it.isNotBlank() }
        )
    }

    val outroFacts = buildList {
        if (summary.totalListeningDurationMinutes > 0L) {
            add("Minutes" to formatStoryDuration(summary.totalListeningDurationMinutes))
        }
        if (summary.totalPlays > 0) add("Plays" to formatStoryCount(summary.totalPlays))
        summary.topArtist?.takeIf { it.isNotBlank() }?.let { add("Top artist" to it) }
        summary.topTrack?.first?.title?.takeIf { it.isNotBlank() }?.let { add("Top song" to it) }
    }
    slides += WrappedStorySlide(
        kind = WrappedSlideKind.OUTRO,
        eyebrow = "${periodLabel.uppercase(Locale.ROOT)} RECAP",
        title = "That's your Wrapped",
        detail = "Keep listening - Auvelis keeps counting.",
        facts = outroFacts
    )
    return slides
}

private fun formatStoryCount(value: Long): String {
    if (value < 1000L) return value.toString()
    val digits = value.toString()
    val grouped = StringBuilder(digits.length + digits.length / 3)
    digits.forEachIndexed { index, char ->
        if (index > 0 && (digits.length - index) % 3 == 0) grouped.append(',')
        grouped.append(char)
    }
    return grouped.toString()
}

private fun formatStoryCount(value: Int): String = formatStoryCount(value.toLong())

private fun formatStoryDuration(totalMinutes: Long): String {
    if (totalMinutes <= 0L) return "0m"
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours <= 0L -> "${minutes}m"
        minutes == 0L -> "${hours}h"
        else -> "${hours}h ${minutes}m"
    }
}

// ---------------------------------------------------------------------------
// Story UI
// ---------------------------------------------------------------------------

private const val StorySlideDurationMs = 6000
private val StoryPillShape = CircleShape
private val StoryArtworkShape = RoundedCornerShape(DesignTokens.Radius.card)
private val StoryThumbShape = RoundedCornerShape(DesignTokens.Radius.chip)
private val StoryHeroNumberSize = 56.sp
private val StoryTitleSize = 28.sp
private val StoryListTitleSize = 24.sp
/** Tabular figures keep counters from jittering between slides. */
private val StoryTabularFigures = TextStyle(fontFeatureSettings = "tnum")

/**
 * Full-screen Mornye-style Wrapped story: segmented progress on top, auto-advance,
 * tap for next/previous, press-hold to pause, reduced-motion and lifecycle aware.
 *
 * Host it in its own Dialog layer (see AnalyticsScreen) so it draws above the app.
 */
@Composable
fun WrappedStoryScreen(
    summary: AnalyticsSummary,
    onClose: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier
) {
    val slides = remember(summary) { buildWrappedStorySlides(summary) }
    if (slides.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }

    val shareStats = remember(summary) { buildWrappedShareCardStats(summary) }
    var shareCardRequested by remember { mutableStateOf(false) }
    val appColors = ObsidianTheme.colors
    val accent = appColors.primary
    val reducedMotion = isObsidianReducedMotion()
    val budgetBlurAllowed by remember {
        DevicePerformanceManager.budgetFlow
            .map { it.enableBlurPasses }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = DevicePerformanceManager.currentBudget.enableBlurPasses)
    val blurAllowed = budgetBlurAllowed && !reducedMotion

    val lifecycleOwner = LocalLifecycleOwner.current
    var lifecycleStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            lifecycleStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var index by rememberSaveable { mutableIntStateOf(0) }
    val lastIndex = slides.lastIndex
    val safeIndex = index.coerceIn(0, lastIndex)
    LaunchedEffect(slides.size) { if (index > lastIndex) index = lastIndex }

    var paused by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    var timerSlide by remember { mutableIntStateOf(-1) }
    val autoAdvance = !reducedMotion && lifecycleStarted && !paused && safeIndex < lastIndex

    fun goTo(target: Int) {
        index = target.coerceIn(0, lastIndex)
    }

    LaunchedEffect(safeIndex, autoAdvance) {
        // Reset exactly once per slide so a resume continues from where the hold stopped.
        if (timerSlide != safeIndex) {
            timerSlide = safeIndex
            progress.snapTo(if (safeIndex == lastIndex) 1f else 0f)
        }
        if (!autoAdvance) return@LaunchedEffect
        val remainingMs = ((1f - progress.value).coerceIn(0f, 1f) * StorySlideDurationMs)
            .toInt()
            .coerceAtLeast(16)
        progress.animateTo(1f, animationSpec = tween(remainingMs, easing = LinearEasing))
        if (safeIndex < lastIndex) index = safeIndex + 1
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("wrapped_story_overlay")
            .pointerInput(safeIndex, slides.size) {
                detectTapGestures(
                    onPress = {
                        paused = true
                        tryAwaitRelease()
                        paused = false
                    },
                    // A long press only pauses: swallowing it keeps the release from
                    // also counting as a tap that would advance the story.
                    onLongPress = { },
                    onTap = { offset ->
                        if (offset.x < size.width / 3f) goTo(safeIndex - 1) else goTo(safeIndex + 1)
                    }
                )
            }
    ) {
        // Purely visual capture host: it never touches the player, so the
        // current song keeps playing while the recap and its share card are used.
        if (shareCardRequested) {
            WrappedShareCardLauncher(
                stats = shareStats,
                accent = accent,
                onFallbackToTextShare = onShare,
                onFinished = { shareCardRequested = false }
            )
        }

        WrappedStoryBackdrop(
            artwork = slides[safeIndex].artwork,
            accent = accent,
            reducedMotion = reducedMotion,
            blurAllowed = blurAllowed,
            driftEnabled = lifecycleStarted && !paused,
            modifier = Modifier.fillMaxSize()
        )

        AnimatedContent(
            targetState = safeIndex,
            transitionSpec = {
                if (reducedMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    (
                        fadeIn(tween(260)) +
                            slideInVertically(tween(320)) { height -> height / 12 }
                        ) togetherWith (
                        fadeOut(tween(140)) +
                            slideOutVertically(tween(240)) { height -> -height / 16 }
                        )
                }
            },
            label = "wrapped_story_slide",
            modifier = Modifier.fillMaxSize()
        ) { slideIndex ->
            WrappedStorySlideBody(
                slide = slides[slideIndex.coerceIn(0, lastIndex)],
                accent = accent,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        start = DesignTokens.Spacing.xxl,
                        end = DesignTokens.Spacing.xxl,
                        top = 84.dp,
                        bottom = 112.dp
                    )
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    start = DesignTokens.Spacing.lg,
                    end = DesignTokens.Spacing.xs,
                    top = DesignTokens.Spacing.sm
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WrappedStoryProgress(
                count = slides.size,
                index = safeIndex,
                progress = progress,
                accent = accent,
                reducedMotion = reducedMotion,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("wrapped_story_close_btn")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close recap",
                    tint = Color.White
                )
            }
        }

        if (safeIndex == lastIndex) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = DesignTokens.Spacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Button(
                    onClick = { shareCardRequested = true },
                    shape = RoundedCornerShape(DesignTokens.Radius.control),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = computeContrastOnColor(accent)
                    ),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("wrapped_story_share_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(DesignTokens.Spacing.sm))
                    Text(
                        text = "Share as image",
                        fontFamily = ObsidianTheme.displayFont,
                        fontSize = DesignTokens.Type.headline,
                        fontWeight = FontWeight.Bold
                    )
                }
                TextButton(
                    onClick = onShare,
                    modifier = Modifier.testTag("wrapped_story_share_text_btn")
                ) {
                    Text(
                        text = "Share as text",
                        color = Color.White.copy(alpha = DesignTokens.Alpha.textSecondary),
                        fontSize = DesignTokens.Type.body
                    )
                }
            }
        }
    }
}

/** Black glass stage tinted by the current slide's artwork, with a slow Ken Burns drift. */
@Composable
private fun WrappedStoryBackdrop(
    artwork: DownloadedTrack?,
    accent: Color,
    reducedMotion: Boolean,
    blurAllowed: Boolean,
    driftEnabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val drift = remember { Animatable(0f) }
    LaunchedEffect(reducedMotion, driftEnabled) {
        if (reducedMotion) {
            drift.snapTo(0f)
            return@LaunchedEffect
        }
        if (!driftEnabled) return@LaunchedEffect
        while (true) {
            drift.animateTo(1f, tween(24_000, easing = LinearEasing))
            drift.animateTo(0f, tween(24_000, easing = LinearEasing))
        }
    }

    Box(modifier = modifier.background(Color.Black)) {
        Crossfade(
            targetState = artwork,
            animationSpec = tween(if (reducedMotion) 0 else 420),
            label = "wrapped_story_backdrop_art"
        ) { track ->
            if (track != null) {
                StoryArtwork(
                    track = track,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            // Draw-phase reads: the drift never recomposes.
                            val scale = 1.05f + drift.value * 0.10f
                            scaleX = scale
                            scaleY = scale
                            alpha = 0.34f
                        }
                        .then(
                            if (blurAllowed) {
                                Modifier.blur(48.dp, BlurredEdgeTreatment.Unbounded)
                            } else {
                                Modifier
                            }
                        )
                )
            }
        }
        var glowBrush by remember { mutableStateOf<Brush?>(null) }
        var glowAccent by remember { mutableStateOf(Color.Transparent) }
        var glowRadius by remember { mutableFloatStateOf(0f) }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    // Cache keyed by accent+radius: story progress animates draw
                    // every frame, so rebuilding this gradient per draw churns.
                    val brush = if (glowBrush != null && glowAccent == accent && glowRadius == size.maxDimension) {
                        glowBrush!!
                    } else {
                        Brush.radialGradient(
                            colors = listOf(accent.copy(alpha = 0.26f), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 0.06f),
                            radius = size.maxDimension * 0.72f
                        ).also {
                            glowBrush = it
                            glowAccent = accent
                            glowRadius = size.maxDimension
                        }
                    }
                    drawRect(brush = brush)
                }
        )
        val storyScrimBrush = remember {
            Brush.verticalGradient(
                0f to Color.Black.copy(alpha = 0.32f),
                0.5f to Color.Black.copy(alpha = 0.70f),
                1f to Color.Black.copy(alpha = 0.94f)
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(storyScrimBrush)
        )
    }
}

/** One segment per slide; the current segment fills over time, read in the draw phase. */
@Composable
private fun WrappedStoryProgress(
    count: Int,
    index: Int,
    progress: Animatable<Float, AnimationVector1D>,
    accent: Color,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xs)
    ) {
        repeat(count) { segment ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(3.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.24f))
            ) {
                if (segment <= index) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawBehind {
                                val fraction = when {
                                    segment < index -> 1f
                                    reducedMotion -> 1f
                                    else -> progress.value
                                }.coerceIn(0f, 1f)
                                if (fraction > 0f) {
                                    drawRect(
                                        color = accent,
                                        size = Size(size.width * fraction, size.height)
                                    )
                                }
                            }
                    )
                }
            }
        }
    }
}

@Composable
private fun WrappedStorySlideBody(
    slide: WrappedStorySlide,
    accent: Color,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier) {
        val artworkSize = minOf(maxWidth * 0.62f, maxHeight * 0.32f).coerceIn(96.dp, 240.dp)
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            StoryEyebrow(text = slide.eyebrow, accent = accent)
            Spacer(modifier = Modifier.height(DesignTokens.Spacing.lg))
            when (slide.kind) {
                WrappedSlideKind.INTRO,
                WrappedSlideKind.PERSONA -> {
                    StoryTitle(text = slide.title)
                    slide.detail?.let {
                        Spacer(modifier = Modifier.height(DesignTokens.Spacing.md))
                        StoryDetail(text = it)
                    }
                }

                WrappedSlideKind.MINUTES,
                WrappedSlideKind.PURITY -> {
                    slide.value?.let { StoryHeroNumber(text = it) }
                    slide.unit?.let {
                        Spacer(modifier = Modifier.height(DesignTokens.Spacing.xs))
                        StoryDetail(text = it)
                    }
                    slide.detail?.let {
                        Spacer(modifier = Modifier.height(DesignTokens.Spacing.md))
                        StoryDetail(text = it)
                    }
                    slide.pill?.let {
                        Spacer(modifier = Modifier.height(DesignTokens.Spacing.lg))
                        StoryPill(text = it, accent = accent)
                    }
                }

                WrappedSlideKind.NUMBERS -> {
                    StoryTitle(text = slide.title)
                    Spacer(modifier = Modifier.height(DesignTokens.Spacing.xl))
                    StoryFactGrid(facts = slide.facts)
                }

                WrappedSlideKind.TOP_ARTIST,
                WrappedSlideKind.TOP_TRACK,
                WrappedSlideKind.ALBUM -> {
                    slide.artwork?.let {
                        StoryArtworkSpotlight(
                            track = it,
                            size = artworkSize,
                            accent = accent,
                            contentDescription = slide.title
                        )
                        Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxl))
                    }
                    StoryTitle(text = slide.title)
                    slide.detail?.let {
                        Spacer(modifier = Modifier.height(DesignTokens.Spacing.sm))
                        StoryDetail(text = it)
                    }
                    slide.pill?.let {
                        Spacer(modifier = Modifier.height(DesignTokens.Spacing.lg))
                        StoryPill(text = it, accent = accent)
                    }
                }

                WrappedSlideKind.GENRE -> {
                    StoryTitle(text = slide.title, fontSize = StoryHeroNumberSize)
                    slide.pill?.let {
                        Spacer(modifier = Modifier.height(DesignTokens.Spacing.lg))
                        StoryPill(text = it, accent = accent)
                    }
                }

                WrappedSlideKind.ARTISTS,
                WrappedSlideKind.TRACKS -> {
                    StoryTitle(text = slide.title, fontSize = StoryListTitleSize)
                    Spacer(modifier = Modifier.height(DesignTokens.Spacing.lg))
                    slide.rows.forEach { row -> StoryRankedRow(row = row, accent = accent) }
                }

                WrappedSlideKind.RHYTHM -> {
                    StoryTitle(text = slide.title, fontSize = StoryListTitleSize)
                    Spacer(modifier = Modifier.height(DesignTokens.Spacing.lg))
                    StoryHourBars(bars = slide.bars, accent = accent)
                    Spacer(modifier = Modifier.height(DesignTokens.Spacing.md))
                    slide.facts.forEach { (label, value) -> StoryFactRow(label = label, value = value) }
                }

                WrappedSlideKind.OUTRO -> {
                    StoryTitle(text = slide.title)
                    slide.detail?.let {
                        Spacer(modifier = Modifier.height(DesignTokens.Spacing.md))
                        StoryDetail(text = it)
                    }
                    if (slide.facts.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(DesignTokens.Spacing.xl))
                        slide.facts.forEach { (label, value) ->
                            StoryFactRow(label = label, value = value)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryEyebrow(text: String, accent: Color) {
    Text(
        text = text,
        color = accent,
        fontFamily = ObsidianTheme.monoFont,
        fontSize = DesignTokens.Type.caption,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.4.sp,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun StoryTitle(text: String, fontSize: androidx.compose.ui.unit.TextUnit = StoryTitleSize) {
    Text(
        text = text,
        color = Color.White,
        fontFamily = ObsidianTheme.displayFont,
        fontSize = fontSize,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.4).sp,
        textAlign = TextAlign.Center,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun StoryHeroNumber(text: String) {
    Text(
        text = text,
        color = Color.White,
        fontFamily = ObsidianTheme.displayFont,
        fontSize = StoryHeroNumberSize,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-1.2).sp,
        style = StoryTabularFigures,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun StoryDetail(text: String) {
    Text(
        text = text,
        color = Color.White.copy(alpha = DesignTokens.Alpha.textSecondary),
        fontSize = DesignTokens.Type.body,
        lineHeight = 18.sp,
        textAlign = TextAlign.Center,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun StoryPill(text: String, accent: Color) {
    Surface(color = accent.copy(alpha = 0.16f), shape = StoryPillShape) {
        Text(
            text = text,
            color = accent,
            fontFamily = ObsidianTheme.monoFont,
            fontSize = DesignTokens.Type.caption,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.md,
                vertical = DesignTokens.Spacing.xs
            )
        )
    }
}

@Composable
private fun StoryArtworkSpotlight(
    track: DownloadedTrack,
    size: Dp,
    accent: Color,
    contentDescription: String?
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(StoryArtworkShape)
            .background(Color.White.copy(alpha = 0.06f))
            .border(1.dp, accent.copy(alpha = 0.35f), StoryArtworkShape)
    ) {
        StoryArtwork(
            track = track,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun StoryRankedRow(row: WrappedStoryRow, accent: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = DesignTokens.Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "${row.rank}",
            color = accent,
            fontFamily = ObsidianTheme.monoFont,
            fontSize = DesignTokens.Type.caption,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(20.dp)
        )
        StoryArtwork(
            track = row.artwork,
            contentDescription = null,
            modifier = Modifier
                .size(44.dp)
                .clip(StoryThumbShape)
        )
        Spacer(modifier = Modifier.width(DesignTokens.Spacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.title,
                color = Color.White,
                fontFamily = ObsidianTheme.displayFont,
                fontSize = DesignTokens.Type.headline,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = row.subtitle,
                color = Color.White.copy(alpha = DesignTokens.Alpha.textMuted),
                fontSize = DesignTokens.Type.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StoryFactGrid(facts: List<Pair<String, String>>) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
    ) {
        facts.chunked(2).forEach { rowFacts ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.md)
            ) {
                rowFacts.forEach { (label, value) ->
                    StoryFactCell(
                        label = label,
                        value = value,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (rowFacts.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun StoryFactCell(label: String, value: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(DesignTokens.Radius.control)
    Column(
        modifier = modifier
            .clip(shape)
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.5.dp, Color.White.copy(alpha = DesignTokens.Alpha.hairline), shape)
            .padding(DesignTokens.Spacing.md)
    ) {
        Text(
            text = label.uppercase(Locale.ROOT),
            color = Color.White.copy(alpha = DesignTokens.Alpha.textMuted),
            fontFamily = ObsidianTheme.monoFont,
            fontSize = DesignTokens.Type.micro,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxs))
        Text(
            text = value,
            color = Color.White,
            fontFamily = ObsidianTheme.displayFont,
            fontSize = 18.sp,
            fontWeight = FontWeight.ExtraBold,
            style = StoryTabularFigures,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StoryFactRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = DesignTokens.Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label.uppercase(Locale.ROOT),
            color = Color.White.copy(alpha = DesignTokens.Alpha.textMuted),
            fontFamily = ObsidianTheme.monoFont,
            fontSize = DesignTokens.Type.micro,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            color = Color.White,
            fontFamily = ObsidianTheme.displayFont,
            fontSize = DesignTokens.Type.headline,
            fontWeight = FontWeight.Bold,
            style = StoryTabularFigures,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 24-hour listening shape: the slide owns the accent, the track stays glass. */
@Composable
private fun StoryHourBars(bars: List<Int>, accent: Color) {
    if (bars.isEmpty()) return
    val maxValue = (bars.maxOrNull() ?: 0).coerceAtLeast(1)
    val fractions = remember(bars) {
        FloatArray(bars.size) { hour ->
            val value = bars[hour]
            if (value <= 0) 0f else (value.toFloat() / maxValue).coerceIn(0.05f, 1f)
        }
    }
    Canvas(modifier = Modifier
        .fillMaxWidth()
        .height(56.dp)) {
        val slotWidth = size.width / fractions.size
        val barWidth = (slotWidth * 0.62f).coerceAtLeast(2f)
        val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
        for (hour in fractions.indices) {
            val left = hour * slotWidth + (slotWidth - barWidth) / 2f
            drawRoundRect(
                color = Color.White.copy(alpha = 0.10f),
                topLeft = Offset(left, 0f),
                size = Size(barWidth, size.height),
                cornerRadius = radius
            )
            val grown = fractions[hour] * size.height
            if (grown > 0f) {
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(left, size.height - grown),
                    size = Size(barWidth, grown),
                    cornerRadius = radius
                )
            }
        }
    }
}

/** Artwork using the same Coil memory key as the Analytics cards, so bitmaps are shared. */
@Composable
private fun StoryArtwork(
    track: DownloadedTrack?,
    modifier: Modifier = Modifier,
    contentDescription: String? = null
) {
    val context = LocalContext.current
    if (track != null && hasRealArtwork(track)) {
        AsyncImage(
            model = remember(track.id, track.albumArtUrl, track.localFilePath) {
                coil.request.ImageRequest.Builder(context)
                    .data(track)
                    .memoryCacheKey("analytics_${track.id}_${track.albumArtUrl.hashCode()}")
                    .size(640)
                    .allowRgb565(true)
                    .crossfade(false)
                    .build()
            },
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Crop
        )
    } else {
        TrackArtworkPlaceholder(
            modifier = modifier,
            cornerRadius = DesignTokens.Radius.chip,
            iconSize = 22.dp
        )
    }
}

// ---------------------------------------------------------------------------
// Share card: a static recap image built only from real summary values
// ---------------------------------------------------------------------------

internal const val WrappedShareDirName = "shared_recap"
private const val WrappedShareMimeType = "image/png"
private val WrappedShareCardWidth = 360.dp
private val WrappedShareCardHeight = 450.dp

/**
 * Plain card text, built once per summary. A field stays null when the summary
 * has no value for it, so the card never shows an invented number.
 */
internal data class WrappedShareCardStats(
    val periodLabel: String,
    val minutes: String?,
    val plays: String?,
    val songs: String?,
    val artists: String?,
    val topArtist: String?,
    val topArtistPlays: String?,
    val topTrack: String?,
    val topTrackArtist: String?,
    val topTrackPlays: String?,
    val purityPercent: Int
)

internal fun buildWrappedShareCardStats(summary: AnalyticsSummary): WrappedShareCardStats =
    WrappedShareCardStats(
        periodLabel = summary.period.label,
        minutes = summary.totalListeningDurationMinutes.takeIf { it > 0L }?.let { formatStoryDuration(it) },
        plays = summary.totalPlays.takeIf { it > 0 }?.let { formatStoryCount(it) },
        songs = summary.uniqueTracksPlayed.takeIf { it > 0 }?.let { formatStoryCount(it) },
        artists = summary.uniqueArtistsPlayed.takeIf { it > 0 }?.let { formatStoryCount(it) },
        topArtist = summary.topArtist?.takeIf { it.isNotBlank() },
        topArtistPlays = summary.topArtistPlays.takeIf { it > 0 }?.let { formatStoryCount(it) },
        topTrack = summary.topTrack?.first?.title?.takeIf { it.isNotBlank() },
        topTrackArtist = summary.topTrack?.first?.artist?.takeIf { it.isNotBlank() },
        topTrackPlays = summary.topTrack?.second?.takeIf { it > 0 }?.let { formatStoryCount(it) },
        purityPercent = summary.losslessPurityPercent.coerceIn(0, 100)
    )

internal fun wrappedShareFileName(timestampMs: Long): String = "auvelis_wrapped_$timestampMs.png"

internal fun buildWrappedImageShareIntent(uri: Uri, subject: String): Intent =
    Intent(Intent.ACTION_SEND).apply {
        type = WrappedShareMimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, subject)
        clipData = ClipData.newRawUri(subject, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

/** One card is shared at a time: anything already in the directory is stale. */
internal fun clearSharedRecapFiles(dir: File) {
    dir.listFiles()?.forEach { stale -> runCatching { stale.delete() } }
}

/**
 * Captures [WrappedShareCard] once through a graphics layer and launches the
 * image share chooser, falling back to the text share when capture or the PNG
 * write fails. Purely visual - it never pauses, seeks or stops playback.
 */
@Composable
private fun WrappedShareCardLauncher(
    stats: WrappedShareCardStats,
    accent: Color,
    onFallbackToTextShare: () -> Unit,
    onFinished: () -> Unit
) {
    val context = LocalContext.current
    val graphicsLayer = rememberGraphicsLayer()
    LaunchedEffect(graphicsLayer) {
        // One frame so the card is laid out and recorded before the layer is read.
        withFrameNanos { }
        val shared = runCatching {
            val image = graphicsLayer.toImageBitmap()
            val file = withContext(Dispatchers.IO) { writeWrappedSharePng(context, image) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val chooser = Intent.createChooser(
                buildWrappedImageShareIntent(uri, "My Auvelis Wrapped"),
                "Share Auvelis Wrapped"
            ).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        }.onFailure { error ->
            ObsidianCrashLogger.logException(error, "WrappedShareCardLauncher")
        }.isSuccess
        if (!shared) onFallbackToTextShare()
        onFinished()
    }
    WrappedShareCard(
        stats = stats,
        accent = accent,
        modifier = Modifier
            .size(WrappedShareCardWidth, WrappedShareCardHeight)
            .clearAndSetSemantics { }
            .drawWithContent {
                graphicsLayer.record {
                    this@drawWithContent.drawContent()
                }
            }
    )
}

private fun writeWrappedSharePng(context: Context, image: ImageBitmap): File {
    val shareDir = File(context.cacheDir, WrappedShareDirName).apply { mkdirs() }
    clearSharedRecapFiles(shareDir)
    val file = File(shareDir, wrappedShareFileName(System.currentTimeMillis()))
    FileOutputStream(file).use { out ->
        check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, out)) {
            "Unable to encode the Wrapped share card"
        }
        out.flush()
    }
    return file
}

/**
 * The shareable card itself: fixed layout, no animation and no artwork loading,
 * so the captured frame is exactly what is shown and cheap to record.
 */
@Composable
internal fun WrappedShareCard(
    stats: WrappedShareCardStats,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    // The card is a fixed-size image: user font scaling must not reflow it.
    val fixedTextDensity = remember(density) { Density(density.density, fontScale = 1f) }
    val cardAccent = remember(accent) {
        if (accent.luminance() < 0.3f) lerp(accent, Color.White, 0.45f) else accent
    }
    val counters = remember(stats) { listOfNotNull(stats.plays, stats.songs, stats.artists) }
    CompositionLocalProvider(LocalDensity provides fixedTextDensity) {
        val cardBrush = remember(cardAccent) {
            Brush.verticalGradient(
                0f to lerp(Color.Black, cardAccent, 0.30f),
                0.55f to lerp(Color.Black, cardAccent, 0.08f),
                1f to Color.Black
            )
        }
        Column(
            modifier = modifier
                .background(cardBrush)
                .padding(DesignTokens.Spacing.xxl)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "AUVELIS",
                    color = Color.White,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 2.sp
                )
                Spacer(modifier = Modifier.weight(1f))
                WrappedShareBadge(
                    text = stats.periodLabel.uppercase(Locale.ROOT),
                    accent = cardAccent
                )
            }
            Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxs))
            Text(
                text = "WRAPPED · ON-DEVICE",
                color = Color.White.copy(alpha = DesignTokens.Alpha.textMuted),
                fontFamily = ObsidianTheme.monoFont,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
                maxLines = 1
            )
            Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxl))
            stats.minutes?.let { minutes ->
                Text(
                    text = minutes,
                    color = Color.White,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 44.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "LISTENED",
                    color = cardAccent,
                    fontFamily = ObsidianTheme.monoFont,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(DesignTokens.Spacing.md))
            }
            if (counters.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.Spacing.xs)) {
                    counters.forEach { counter -> WrappedShareChip(text = counter) }
                }
            }
            Spacer(modifier = Modifier.height(DesignTokens.Spacing.lg))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color.White.copy(alpha = DesignTokens.Alpha.hairline))
            )
            stats.topArtist?.let { artist ->
                Spacer(modifier = Modifier.height(DesignTokens.Spacing.lg))
                WrappedShareStatRow(
                    label = "#1 ARTIST",
                    title = artist,
                    trailing = stats.topArtistPlays,
                    accent = cardAccent
                )
            }
            stats.topTrack?.let { track ->
                Spacer(modifier = Modifier.height(DesignTokens.Spacing.md))
                WrappedShareStatRow(
                    label = "#1 SONG",
                    title = track,
                    subtitle = stats.topTrackArtist,
                    trailing = stats.topTrackPlays,
                    accent = cardAccent
                )
            }
            if (stats.purityPercent > 0) {
                Spacer(modifier = Modifier.height(DesignTokens.Spacing.lg))
                WrappedSharePurity(percent = stats.purityPercent, accent = cardAccent)
            }
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "auvelis · private, on-device recap",
                color = Color.White.copy(alpha = DesignTokens.Alpha.textMuted),
                fontFamily = ObsidianTheme.monoFont,
                fontSize = 9.sp,
                letterSpacing = 0.6.sp,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun WrappedShareBadge(text: String, accent: Color) {
    Surface(color = accent.copy(alpha = 0.18f), shape = CircleShape) {
        Text(
            text = text,
            color = accent,
            fontFamily = ObsidianTheme.monoFont,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            maxLines = 1,
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.sm,
                vertical = DesignTokens.Spacing.xxs
            )
        )
    }
}

@Composable
private fun WrappedShareChip(text: String) {
    Surface(color = Color.White.copy(alpha = 0.08f), shape = CircleShape) {
        Text(
            text = text,
            color = Color.White.copy(alpha = 0.82f),
            fontFamily = ObsidianTheme.monoFont,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(
                horizontal = DesignTokens.Spacing.sm,
                vertical = DesignTokens.Spacing.xxs
            )
        )
    }
}

@Composable
private fun WrappedShareStatRow(
    label: String,
    title: String,
    accent: Color,
    subtitle: String? = null,
    trailing: String? = null
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = accent,
                fontFamily = ObsidianTheme.monoFont,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                maxLines = 1
            )
            Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxs))
            Text(
                text = title,
                color = Color.White,
                fontFamily = ObsidianTheme.displayFont,
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            subtitle?.let {
                Text(
                    text = it,
                    color = Color.White.copy(alpha = DesignTokens.Alpha.textSecondary),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        trailing?.let {
            Text(
                text = it,
                color = Color.White.copy(alpha = 0.78f),
                fontFamily = ObsidianTheme.monoFont,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}

/** Static purity ring: no animation, so the captured frame is deterministic. */
@Composable
private fun WrappedSharePurity(percent: Int, accent: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(modifier = Modifier.size(40.dp)) {
            val stroke = 4.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = Color.White.copy(alpha = 0.14f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
            drawArc(
                color = accent,
                startAngle = -90f,
                sweepAngle = 360f * percent / 100f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
        }
        Spacer(modifier = Modifier.width(DesignTokens.Spacing.md))
        Column {
            Text(
                text = "$percent%",
                color = Color.White,
                fontFamily = ObsidianTheme.displayFont,
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "LOSSLESS PURITY",
                color = Color.White.copy(alpha = DesignTokens.Alpha.textMuted),
                fontFamily = ObsidianTheme.monoFont,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                maxLines = 1
            )
        }
    }
}
