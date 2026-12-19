package com.anuj.obsidian.ui.components.mornye

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.drawLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeTypography
import java.text.DateFormatSymbols
import java.text.NumberFormat
import kotlin.math.absoluteValue
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------
// Model
// ---------------------------------------------------------------------------

data class RewindTrack(val title: String, val artist: String, val artwork: Any? = null)

data class RewindTrackTotal(val track: RewindTrack, val plays: Int, val milliseconds: Long)

data class RewindArtistTotal(val name: String, val milliseconds: Long, val plays: Int = 0)

data class RewindAlbumTotal(
    val album: String,
    val artist: String,
    val artwork: Any?,
    val milliseconds: Long,
    val plays: Int = 0
)

data class RewindPlay(val track: RewindTrack, val dayLabel: String)

/** Everything a Mornye listening rewind shows, fed from Auvelis's analytics. */
data class MornyeRewind(
    val year: Int,
    val minutes: Int,
    val plays: Int,
    val tracks: List<RewindTrackTotal> = emptyList(),
    val artists: List<RewindArtistTotal> = emptyList(),
    val albums: List<RewindAlbumTotal> = emptyList(),
    val artistArtwork: Map<String, Any?> = emptyMap(),
    val activeDays: Int = 0,
    val activeDayShare: Int = 0,
    val monthlyMilliseconds: Map<Int, Long> = emptyMap(),
    val biggestMonth: Int? = null,
    val changePercent: Int? = null,
    val peakDayLabel: String? = null,
    val peakDayMilliseconds: Long = 0,
    val peakHourLabel: String? = null,
    val favoriteWeekday: Int? = null,
    val longestStreak: Int = 0,
    val newArtists: List<String> = emptyList(),
    val replay: RewindPlay? = null,
    val topArtistShare: Int = 0,
    val loyalArtist: String? = null,
    val loyalArtistDays: Int = 0,
    val firstPlay: RewindPlay? = null,
    val monthlyTopArtists: Map<Int, String> = emptyMap(),
    val hasYearDetails: Boolean = false
) {
    val hasListeningData: Boolean get() = plays > 0
}

enum class MornyeRewindSlideKind {
    Intro, YearNumbers, Months, MonthlyArtists, Loyal, FirstSong, Minutes,
    TopArtist, Artists, TopTrack, Tracks, Album, Discoveries, Rhythm, Replay, Outro
}

/** The slide order Mornye plays, with optional slides only when their data exists. */
fun MornyeRewind.defaultSlides(): List<MornyeRewindSlideKind> = buildList {
    add(MornyeRewindSlideKind.Intro)
    if (hasYearDetails) {
        add(MornyeRewindSlideKind.YearNumbers)
        if (monthlyMilliseconds.isNotEmpty()) add(MornyeRewindSlideKind.Months)
        if (monthlyTopArtists.isNotEmpty()) add(MornyeRewindSlideKind.MonthlyArtists)
        if (loyalArtist != null) add(MornyeRewindSlideKind.Loyal)
        if (firstPlay != null) add(MornyeRewindSlideKind.FirstSong)
    }
    add(MornyeRewindSlideKind.Minutes)
    if (artists.isNotEmpty()) {
        add(MornyeRewindSlideKind.TopArtist)
        if (artists.size > 1) add(MornyeRewindSlideKind.Artists)
    }
    if (tracks.isNotEmpty()) {
        add(MornyeRewindSlideKind.TopTrack)
        if (tracks.size > 1) add(MornyeRewindSlideKind.Tracks)
    }
    if (albums.isNotEmpty()) add(MornyeRewindSlideKind.Album)
    if (newArtists.isNotEmpty()) add(MornyeRewindSlideKind.Discoveries)
    if (peakDayLabel != null || peakHourLabel != null || favoriteWeekday != null || longestStreak > 1) {
        add(MornyeRewindSlideKind.Rhythm)
    }
    if (replay != null) add(MornyeRewindSlideKind.Replay)
    add(MornyeRewindSlideKind.Outro)
}

// ---------------------------------------------------------------------------
// Story
// ---------------------------------------------------------------------------

/**
 * Mornye listening-rewind story, ported slide for slide from Mornye's
 * listening_rewind_screen/slides/widgets. The data comes from Auvelis.
 */
@Composable
fun MornyeRewindStory(
    rewind: MornyeRewind,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    slides: List<MornyeRewindSlideKind>? = null,
    onShare: (() -> Unit)? = null
) {
    val pages = slides ?: remember(rewind) { rewind.defaultSlides() }
    if (pages.isEmpty()) return
    val tokens = LocalMornyeTokens.current
    val palette = remember(tokens) {
        RewindPalette(background = tokens.canvasBase, foreground = tokens.textPrimary, accent = tokens.accent)
    }
    var index by remember { mutableIntStateOf(0) }
    val current = pages[index.coerceIn(0, pages.lastIndex)]
    val artwork = remember(current, rewind) { artworkForSlide(current, rewind) }

    Box(modifier.fillMaxSize().background(palette.background)) {
        MornyeRewindBackdrop(artwork)
        // Tap zones sit behind the content so the buttons still win.
        Row(Modifier.fillMaxSize()) {
            Box(
                Modifier.weight(1f).fillMaxHeight().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { if (index > 0) index-- else onClose() }
            )
            Box(
                Modifier.weight(1.25f).fillMaxHeight().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { if (index < pages.lastIndex) index++ else onClose() }
            )
        }
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                pages.indices.forEach { i ->
                    Box(
                        Modifier
                            .weight(1f)
                            .height(2.dp)
                            .clip(CircleShape)
                            .background(
                                if (i <= index) palette.foreground
                                else palette.foreground.copy(alpha = 0.25f)
                            )
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.End
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onClose
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Close Rewind",
                        tint = palette.foreground,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            AnimatedContent(
                targetState = index,
                transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(140)) },
                modifier = Modifier.weight(1f),
                label = "rewindSlide"
            ) { i ->
                RewindSlideContent(
                    kind = pages[i.coerceIn(0, pages.lastIndex)],
                    rewind = rewind,
                    palette = palette
                )
            }
            if (onShare != null) {
                MornyeGlass(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    level = MornyeGlassLevel.Navigation,
                    shape = CircleShape
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onShare
                            )
                            .padding(vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Share,
                            contentDescription = null,
                            tint = palette.foreground,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("Share your Rewind", style = MornyeTypography.rowTitle, color = palette.foreground)
                    }
                }
            }
        }
    }
}

/** One background behind every slide: blurred artwork cross-fading over black. */
@Composable
private fun MornyeRewindBackdrop(artwork: Any?) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Crossfade(targetState = artwork, animationSpec = tween(420), label = "rewindArtwork") { art ->
            if (art != null) {
                AsyncImage(
                    model = art,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { scaleX = 1.15f; scaleY = 1.15f }
                        .blur(32.dp)
                )
            }
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.45f), Color.Black.copy(alpha = 0.80f))
                )
            )
        )
    }
}

private fun artworkForSlide(kind: MornyeRewindSlideKind, rewind: MornyeRewind): Any? = when (kind) {
    MornyeRewindSlideKind.TopArtist,
    MornyeRewindSlideKind.Artists,
    MornyeRewindSlideKind.MonthlyArtists,
    MornyeRewindSlideKind.Discoveries ->
        rewind.artists.firstOrNull()?.let { rewind.artistArtwork[it.name] }
    MornyeRewindSlideKind.Loyal -> rewind.loyalArtist?.let { rewind.artistArtwork[it] }
    MornyeRewindSlideKind.FirstSong -> rewind.firstPlay?.track?.artwork
    MornyeRewindSlideKind.Album -> rewind.albums.firstOrNull()?.artwork
    MornyeRewindSlideKind.Replay -> rewind.replay?.track?.artwork
    else -> rewind.tracks.firstOrNull()?.track?.artwork
}

private class RewindPalette(
    val background: Color,
    val foreground: Color,
    val accent: Color
)

// ---------------------------------------------------------------------------
// Slide content
// ---------------------------------------------------------------------------

private enum class RewindHeadlineSize { Regular, Large, Huge }

@Composable
private fun RewindSlideContent(
    kind: MornyeRewindSlideKind,
    rewind: MornyeRewind,
    palette: RewindPalette
) {
    val number = remember { NumberFormat.getIntegerInstance() }
    val months = remember { DateFormatSymbols.getInstance().months }
    val weekdays = remember { DateFormatSymbols.getInstance().weekdays }
    fun minutesOf(ms: Long): String = "${(ms / 60000.0).roundToInt()} min"
    fun monthName(month: Int): String = months[(month - 1).coerceIn(0, 11)]
    val center = when (kind) {
        MornyeRewindSlideKind.Intro,
        MornyeRewindSlideKind.Loyal,
        MornyeRewindSlideKind.FirstSong,
        MornyeRewindSlideKind.Minutes,
        MornyeRewindSlideKind.TopArtist,
        MornyeRewindSlideKind.TopTrack,
        MornyeRewindSlideKind.Album,
        MornyeRewindSlideKind.Discoveries,
        MornyeRewindSlideKind.Replay -> true
        else -> false
    }
    val items = mutableListOf<@Composable () -> Unit>()
    when (kind) {
        MornyeRewindSlideKind.Intro -> {
            items += {
                RewindEyebrow(if (rewind.hasYearDetails) "Your year" else "Your listening", palette)
            }
            items += {
                RewindHeadline(
                    if (rewind.hasYearDetails) "Rewind ${rewind.year}" else "Auvelis Rewind",
                    RewindHeadlineSize.Huge,
                    palette
                )
            }
            items += {
                RewindBody(
                    "A look back at the songs, artists and minutes that made your year.",
                    palette
                )
            }
        }
        MornyeRewindSlideKind.YearNumbers -> {
            items += { RewindHeadline("Your numbers", RewindHeadlineSize.Regular, palette) }
            items += {
                RewindStatGrid(
                    stats = listOf(
                        rewind.tracks.size to "songs",
                        rewind.artists.size to "artists",
                        rewind.albums.size to "albums",
                        rewind.activeDays to "days"
                    ),
                    palette = palette
                )
            }
            if (rewind.activeDayShare >= 1) {
                items += {
                    RewindPill("${rewind.activeDayShare}% of your days", palette.foreground)
                }
            }
        }
        MornyeRewindSlideKind.Months -> {
            val biggest = rewind.biggestMonth
            items += { RewindHeadline("Your months", RewindHeadlineSize.Regular, palette) }
            items += {
                RewindMonthChart(
                    monthly = rewind.monthlyMilliseconds,
                    highlight = biggest,
                    accent = palette.foreground
                )
            }
            if (biggest != null) {
                items += { RewindBody("Your biggest month was ${monthName(biggest)}.", palette) }
            }
        }
        MornyeRewindSlideKind.MonthlyArtists -> {
            items += { RewindHeadline("Month by month", RewindHeadlineSize.Regular, palette) }
            items += {
                RewindMonthArtists(
                    months = rewind.monthlyTopArtists.entries.sortedBy { it.key }
                        .map { monthName(it.key) to it.value },
                    artwork = rewind.artistArtwork,
                    palette = palette
                )
            }
        }
        MornyeRewindSlideKind.Loyal -> {
            val name = rewind.loyalArtist
            items += { RewindEyebrow("Your most loyal listen", palette) }
            if (name != null) {
                items += { RewindArtwork(uri = rewind.artistArtwork[name], size = 200.dp, artist = true, palette = palette) }
                items += { RewindHeadline(name, RewindHeadlineSize.Large, palette) }
            }
            items += { RewindPill("${rewind.loyalArtistDays} days with this artist", palette.foreground) }
        }
        MornyeRewindSlideKind.FirstSong -> {
            val first = rewind.firstPlay
            items += { RewindEyebrow("Your first song", palette) }
            if (first != null) {
                items += { RewindArtwork(first.track.artwork, 220.dp, palette = palette) }
                items += { RewindHeadline(first.track.title, RewindHeadlineSize.Large, palette) }
                items += { RewindBody(first.track.artist, palette) }
                items += { RewindPill(first.dayLabel, palette.foreground) }
            }
        }
        MornyeRewindSlideKind.Minutes -> {
            items += { RewindEyebrow("Minutes listened", palette) }
            items += { RewindCountUp(rewind.minutes, palette) }
            items += { RewindHeadline("minutes", RewindHeadlineSize.Regular, palette) }
            if (rewind.minutes >= 60) {
                items += { RewindBody("That's about ${(rewind.minutes / 60f).roundToInt()} hours.", palette) }
            }
            val change = rewind.changePercent
            if (change != null) {
                items += {
                    RewindPill(
                        when {
                            change.absoluteValue < 5 -> "About the same as last time"
                            change > 0 -> "$change% more than last time"
                            else -> "${change.absoluteValue}% less than last time"
                        },
                        palette.foreground
                    )
                }
            }
            items += { RewindBody("${rewind.plays} plays across ${rewind.tracks.size} songs.", palette) }
        }
        MornyeRewindSlideKind.TopArtist -> {
            val top = rewind.artists.first()
            items += { RewindEyebrow("Your top artist", palette) }
            items += { RewindArtwork(rewind.artistArtwork[top.name], 220.dp, artist = true, palette = palette) }
            items += { RewindHeadline(top.name, RewindHeadlineSize.Large, palette) }
            items += {
                val line = if (top.milliseconds > 0) minutesOf(top.milliseconds) else "${top.plays} plays"
                RewindBody("$line · ${rewind.topArtistShare}% of your listening", palette)
            }
        }
        MornyeRewindSlideKind.Artists -> {
            items += { RewindHeadline("Your top artists", RewindHeadlineSize.Regular, palette) }
            rewind.artists.take(5).forEachIndexed { i, artist ->
                items += {
                    RewindRankedRow(
                        rank = i + 1,
                        artwork = { RewindArtwork(rewind.artistArtwork[artist.name], 56.dp, artist = true, palette = palette) },
                        title = artist.name,
                        subtitle = if (artist.milliseconds > 0) minutesOf(artist.milliseconds) else "${artist.plays} plays",
                        palette = palette
                    )
                }
            }
        }
        MornyeRewindSlideKind.TopTrack -> {
            val top = rewind.tracks.first()
            items += { RewindEyebrow("Your top song", palette) }
            items += { RewindArtwork(top.track.artwork, 240.dp, palette = palette) }
            items += { RewindHeadline(top.track.title, RewindHeadlineSize.Large, palette) }
            items += { RewindBody(top.track.artist, palette) }
            items += { RewindPill("${top.plays} plays · ${minutesOf(top.milliseconds)}", palette.foreground) }
        }
        MornyeRewindSlideKind.Tracks -> {
            items += { RewindHeadline("Your top songs", RewindHeadlineSize.Regular, palette) }
            rewind.tracks.take(5).forEachIndexed { i, total ->
                items += {
                    RewindRankedRow(
                        rank = i + 1,
                        artwork = { RewindArtwork(total.track.artwork, 56.dp, palette = palette) },
                        title = total.track.title,
                        subtitle = total.track.artist,
                        palette = palette
                    )
                }
            }
        }
        MornyeRewindSlideKind.Album -> {
            val album = rewind.albums.first()
            items += { RewindEyebrow("Your top album", palette) }
            items += { RewindArtwork(album.artwork, 240.dp, palette = palette) }
            items += { RewindHeadline(album.album, RewindHeadlineSize.Large, palette) }
            items += { RewindBody("${album.artist} · ${minutesOf(album.milliseconds)}", palette) }
        }
        MornyeRewindSlideKind.Discoveries -> {
            val count = rewind.newArtists.size
            items += { RewindEyebrow("New artists", palette) }
            items += { RewindCountUp(count, palette) }
            items += { RewindBody("$count artists you found this year.", palette) }
            rewind.newArtists.take(3).forEach { name ->
                items += {
                    RewindRankedRow(
                        artwork = { RewindArtwork(rewind.artistArtwork[name], 48.dp, artist = true, palette = palette) },
                        title = name,
                        subtitle = "",
                        palette = palette
                    )
                }
            }
        }
        MornyeRewindSlideKind.Rhythm -> {
            items += { RewindHeadline("Your rhythm", RewindHeadlineSize.Regular, palette) }
            rewind.peakDayLabel?.let { day ->
                items += { RewindFact("Peak day", day, minutesOf(rewind.peakDayMilliseconds), palette) }
            }
            rewind.peakHourLabel?.let { hour ->
                items += { RewindFact("Peak hour", hour, null, palette) }
            }
            rewind.favoriteWeekday?.let { weekday ->
                items += {
                    RewindFact(
                        "Favorite day",
                        weekdays[weekday % 7].orEmpty(),
                        null,
                        palette
                    )
                }
            }
            if (rewind.longestStreak > 0) {
                items += { RewindFact("Longest streak", "${rewind.longestStreak} days", null, palette) }
            }
        }
        MornyeRewindSlideKind.Replay -> {
            val replay = rewind.replay
            items += { RewindEyebrow("On repeat", palette) }
            if (replay != null) {
                items += { RewindArtwork(replay.track.artwork, 220.dp, palette = palette) }
                items += { RewindHeadline(replay.track.title, RewindHeadlineSize.Large, palette) }
                items += { RewindBody(replay.track.artist, palette) }
                items += { RewindPill(replay.dayLabel, palette.foreground) }
            }
        }
        MornyeRewindSlideKind.Outro -> {
            items += { RewindHeadline("That's your year", RewindHeadlineSize.Large, palette) }
            items += { RewindBody("Thanks for listening with Auvelis.", palette) }
            items += { RewindFact("Minutes", number.format(rewind.minutes), null, palette) }
            rewind.artists.firstOrNull()?.let { artist ->
                items += { RewindFact("Top artist", artist.name, null, palette) }
            }
            rewind.tracks.firstOrNull()?.let { track ->
                items += { RewindFact("Top song", track.track.title, null, palette) }
            }
            if (rewind.longestStreak > 1) {
                items += { RewindFact("Longest streak", "${rewind.longestStreak} days", null, palette) }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 24.dp),
        horizontalAlignment = if (center) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.Center
    ) {
        items.forEachIndexed { i, item ->
            if (i > 0) Spacer(Modifier.height(16.dp))
            RewindReveal(order = i) { item() }
        }
    }
}

// ---------------------------------------------------------------------------
// Building blocks (ported from listening_rewind_widgets.dart)
// ---------------------------------------------------------------------------

/** Staggered spring entrance: each part rises after its own delay. */
@Composable
private fun RewindReveal(order: Int, content: @Composable () -> Unit) {
    val reduced = isObsidianReducedMotion()
    var shown by remember { mutableStateOf(reduced) }
    LaunchedEffect(Unit) {
        if (!reduced) {
            delay(90L * order)
            shown = true
        }
    }
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(420),
        label = "rewindReveal"
    )
    Box(
        Modifier.graphicsLayer {
            alpha = progress
            translationY = (1f - progress) * 28.dp.toPx()
        }
    ) {
        content()
    }
}

@Composable
private fun RewindCountUp(value: Int, palette: RewindPalette, fontSize: TextUnit = 96.sp) {
    val reduced = isObsidianReducedMotion()
    val animated by animateIntAsState(
        targetValue = value,
        animationSpec = if (reduced) snap() else tween(1400),
        label = "rewindCountUp"
    )
    Text(
        text = NumberFormat.getIntegerInstance().format(animated),
        style = MornyeTypography.largeScreenTitle.copy(
            fontSize = fontSize,
            lineHeight = fontSize,
            fontWeight = FontWeight.ExtraBold
        ),
        color = palette.foreground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun RewindHeadline(
    text: String,
    size: RewindHeadlineSize,
    palette: RewindPalette
) {
    val style = when (size) {
        RewindHeadlineSize.Regular -> MornyeTypography.sectionHeader.copy(fontSize = 26.sp)
        RewindHeadlineSize.Large -> MornyeTypography.largeScreenTitle
        RewindHeadlineSize.Huge -> MornyeTypography.largeScreenTitle.copy(fontSize = 52.sp, lineHeight = 56.sp)
    }
    Text(
        text = text,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        style = style.copy(fontWeight = FontWeight.ExtraBold),
        color = palette.foreground
    )
}

@Composable
private fun RewindEyebrow(text: String, palette: RewindPalette) {
    Text(
        text = text.uppercase(),
        style = MornyeTypography.tabularBadge,
        color = palette.foreground.copy(alpha = 0.8f)
    )
}

@Composable
private fun RewindBody(text: String, palette: RewindPalette) {
    Text(
        text = text,
        style = MornyeTypography.rowSubtitle.copy(fontSize = 16.sp, lineHeight = 22.sp),
        color = palette.foreground.copy(alpha = 0.85f),
        textAlign = TextAlign.Center
    )
}

@Composable
private fun RewindPill(text: String, color: Color) {
    Box(
        Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(
            text = text,
            textAlign = TextAlign.Center,
            style = MornyeTypography.rowSubtitle.copy(fontWeight = FontWeight.SemiBold),
            color = color
        )
    }
}

@Composable
private fun RewindArtwork(
    uri: Any?,
    size: Dp,
    palette: RewindPalette,
    artist: Boolean = false
) {
    val shape = if (artist) CircleShape else RoundedCornerShape(size * 0.06f)
    Box(
        modifier = Modifier.size(size).clip(shape).background(palette.foreground.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center
    ) {
        if (uri != null) {
            AsyncImage(
                model = uri,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = if (artist) Icons.Default.Person else Icons.Default.MusicNote,
                contentDescription = null,
                tint = palette.foreground.copy(alpha = 0.5f),
                modifier = Modifier.size(size * 0.4f)
            )
        }
    }
}

@Composable
private fun RewindRankedRow(
    artwork: @Composable () -> Unit,
    title: String,
    subtitle: String,
    palette: RewindPalette,
    rank: Int? = null
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (rank != null) {
            Box(Modifier.width(40.dp)) {
                Text(
                    text = "$rank",
                    style = MornyeTypography.sectionHeader.copy(fontSize = 26.sp),
                    fontWeight = FontWeight.ExtraBold,
                    color = palette.foreground.copy(alpha = 0.55f)
                )
            }
        }
        artwork()
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MornyeTypography.rowTitle,
                fontWeight = FontWeight.Bold,
                color = palette.foreground
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MornyeTypography.rowSubtitle,
                    color = palette.foreground.copy(alpha = 0.8f)
                )
            }
        }
    }
}

@Composable
private fun RewindStatGrid(stats: List<Pair<Int, String>>, palette: RewindPalette) {
    Column(Modifier.fillMaxWidth()) {
        var i = 0
        while (i < stats.size) {
            if (i > 0) Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                StatCell(stats[i], palette, Modifier.weight(1f))
                if (i + 1 < stats.size) {
                    StatCell(stats[i + 1], palette, Modifier.weight(1f))
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
            i += 2
        }
    }
}

@Composable
private fun StatCell(stat: Pair<Int, String>, palette: RewindPalette, modifier: Modifier = Modifier) {
    Column(modifier) {
        RewindCountUp(stat.first, palette, fontSize = 56.sp)
        Text(
            text = stat.second,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MornyeTypography.rowTitle,
            fontWeight = FontWeight.SemiBold,
            color = palette.foreground.copy(alpha = 0.8f)
        )
    }
}

/** Twelve bars of monthly listening; the biggest month stands out. */
@Composable
private fun RewindMonthChart(
    monthly: Map<Int, Long>,
    highlight: Int?,
    accent: Color
) {
    val peak = monthly.values.fold(0L, ::max)
    val reduced = isObsidianReducedMotion()
    val narrow = remember { DateFormatSymbols.getInstance().months }
    Row(
        modifier = Modifier.fillMaxWidth().height(180.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        for (month in 1..12) {
            if (month > 1) Spacer(Modifier.width(6.dp))
            var grown by remember(month) { mutableStateOf(reduced) }
            LaunchedEffect(month) {
                if (!reduced) {
                    delay(60L * month)
                    grown = true
                }
            }
            val progress by animateFloatAsState(
                targetValue = if (grown) 1f else 0f,
                animationSpec = tween(500),
                label = "rewindMonth$month"
            )
            val fraction = if (peak <= 0L || (monthly[month] ?: 0L) <= 0L) 0f
            else max(0.04f, (monthly[month] ?: 0L).toFloat() / peak) * progress
            Column(
                Modifier.weight(1f).fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(fraction.coerceIn(0f, 1f))
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (month == highlight) accent else accent.copy(alpha = 0.3f))
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = narrow[(month - 1).coerceIn(0, 11)].take(1),
                    style = MornyeTypography.tabularBadge,
                    color = accent.copy(alpha = 0.8f)
                )
            }
        }
    }
}

/** Each month beside the artist heard longest that month, in two columns. */
@Composable
private fun RewindMonthArtists(
    months: List<Pair<String, String>>,
    artwork: Map<String, Any?>,
    palette: RewindPalette
) {
    val half = (months.size + 1) / 2
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        listOf(months.take(half), months.drop(half)).forEach { column ->
            Column(Modifier.weight(1f)) {
                column.forEach { (month, artist) ->
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RewindArtwork(artwork[artist], 36.dp, palette, artist = true)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = month,
                                style = MornyeTypography.tabularBadge,
                                fontWeight = FontWeight.Bold,
                                color = palette.foreground.copy(alpha = 0.7f)
                            )
                            Text(
                                text = artist,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MornyeTypography.rowTitle,
                                fontWeight = FontWeight.Bold,
                                color = palette.foreground
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RewindFact(label: String, value: String, detail: String?, palette: RewindPalette) {
    Column {
        Text(
            text = label,
            style = MornyeTypography.rowSubtitle,
            color = palette.foreground.copy(alpha = 0.75f)
        )
        Text(
            text = if (detail == null) value else "$value · $detail",
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MornyeTypography.playerTrackTitle,
            fontWeight = FontWeight.Bold,
            color = palette.foreground
        )
    }
}

// ---------------------------------------------------------------------------
// Share card
// ---------------------------------------------------------------------------

/**
 * Mornye Rewind share card: gradient from the cover color into black, the
 * minutes figure, top artists and top songs, and the app signature.
 * [onShareImage] receives the rendered card when the share button is tapped.
 */
@Composable
fun MornyeRewindShareCard(
    rewind: MornyeRewind,
    periodLabel: String,
    modifier: Modifier = Modifier,
    coverColor: Color? = null,
    onShareImage: ((android.graphics.Bitmap) -> Unit)? = null
) {
    val tokens = LocalMornyeTokens.current
    val graphicsLayer = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    val tint = coverColor ?: tokens.accent
    val number = remember { NumberFormat.getIntegerInstance() }
    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .drawWithContent {
                    graphicsLayer.record { this@drawWithContent.drawContent() }
                    drawLayer(graphicsLayer)
                }
                .background(
                    Brush.verticalGradient(
                        listOf(
                            androidx.compose.ui.graphics.lerp(tint, Color.Black, 0.5f),
                            androidx.compose.ui.graphics.lerp(tint, Color.Black, 0.85f)
                        )
                    )
                )
                .padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 20.dp)
        ) {
            Text(
                text = "Auvelis Rewind · $periodLabel",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MornyeTypography.tabularBadge,
                color = Color.White.copy(alpha = 0.8f)
            )
            Text(
                text = "${number.format(rewind.minutes)} min",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MornyeTypography.largeScreenTitle.copy(fontSize = 36.sp),
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
            if (rewind.artists.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                ShareCardHeading("Top artists")
                rewind.artists.take(5).forEachIndexed { i, artist ->
                    ShareCardRow(
                        rank = i + 1,
                        artwork = { RewindArtwork(rewind.artistArtwork[artist.name], 32.dp, sharePalette(), artist = true) },
                        title = artist.name,
                        subtitle = if (artist.milliseconds > 0) "${(artist.milliseconds / 60000.0).roundToInt()} min" else "${artist.plays} plays"
                    )
                }
            }
            if (rewind.tracks.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                ShareCardHeading("Top songs")
                rewind.tracks.take(5).forEachIndexed { i, total ->
                    ShareCardRow(
                        rank = i + 1,
                        artwork = { RewindArtwork(total.track.artwork, 32.dp, sharePalette()) },
                        title = total.track.title,
                        subtitle = total.track.artist
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "Auvelis",
                style = MornyeTypography.rowTitle,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }
        if (onShareImage != null) {
            Spacer(Modifier.height(12.dp))
            MornyeActionPillButton(
                text = "Share card",
                icon = Icons.Default.Share,
                onClick = {
                    scope.launch {
                        onShareImage(graphicsLayer.toImageBitmap().asAndroidBitmap())
                    }
                }
            )
        }
    }
}

@Composable
private fun sharePalette() = RewindPalette(Color.Black, Color.White, Color.White)

@Composable
private fun ShareCardHeading(text: String) {
    Text(
        text = text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MornyeTypography.rowSubtitle,
        fontWeight = FontWeight.Bold,
        color = Color.White.copy(alpha = 0.9f),
        modifier = Modifier.padding(bottom = 4.dp)
    )
}

@Composable
private fun ShareCardRow(
    rank: Int,
    artwork: @Composable () -> Unit,
    title: String,
    subtitle: String
) {
    Row(
        Modifier.fillMaxWidth().height(40.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(22.dp)) {
            Text(
                text = "$rank",
                style = MornyeTypography.rowSubtitle,
                fontWeight = FontWeight.Bold,
                color = Color.White.copy(alpha = 0.6f)
            )
        }
        artwork()
        Spacer(Modifier.width(10.dp))
        Text(
            text = title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MornyeTypography.rowTitle,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = subtitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MornyeTypography.rowSubtitle,
            color = Color.White.copy(alpha = 0.7f)
        )
    }
}
