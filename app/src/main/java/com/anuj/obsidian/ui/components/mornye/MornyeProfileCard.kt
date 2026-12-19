package com.anuj.obsidian.ui.components.mornye

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.theme.LocalMornyeTokens
import com.anuj.obsidian.ui.theme.MornyeTypography
import java.text.NumberFormat
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.runtime.Immutable

/** One listening trait on the profile card, with what bears it out. */
@Immutable
data class MornyeProfileTrait(
    val title: String,
    val body: String,
    val icon: ImageVector? = null
)

/** Sound quality shown on the profile card. */
enum class MornyeProfileQuality { HiRes, Lossless, Lossy }

/** Which sections a profile card shows; ported from Mornye's ProfileCardPart. */
enum class MornyeProfileCardPart {
    Identity, Highlights, Traits, Taste, Artists, Tracks, Sound;

    companion object {
        val Default = setOf(Identity, Highlights, Traits, Taste, Artists, Tracks)
    }
}

/** Everything a Mornye profile card shows. */
@Immutable
data class MornyeProfile(
    val name: String,
    val avatarModel: Any? = null,
    val traitLine: String? = null,
    val minutes: Int = 0,
    val plays: Int = 0,
    val songs: Int = 0,
    val artists: Int = 0,
    val traits: List<MornyeProfileTrait> = emptyList(),
    val topGenre: String? = null,
    val topArtists: List<MornyeStatsEntry> = emptyList(),
    val topTracks: List<MornyeStatsEntry> = emptyList(),
    val quality: MornyeProfileQuality = MornyeProfileQuality.Lossless,
    val qualityLabel: String = "Lossless"
)

/**
 * Mornye profile card: a shareable "your listening self" card with identity,
 * highlights, traits, taste, top artists and songs, and sound quality.
 * Ported from Mornye's ProfileShareScreen / RewindShareCard composition.
 * [onShareImage] receives the rendered card as a bitmap.
 */
@Composable
fun MornyeProfileCard(
    profile: MornyeProfile,
    modifier: Modifier = Modifier,
    parts: Set<MornyeProfileCardPart> = MornyeProfileCardPart.Default,
    onShareImage: ((android.graphics.Bitmap) -> Unit)? = null
) {
    val tokens = LocalMornyeTokens.current
    val graphicsLayer = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    val number = remember { NumberFormat.getIntegerInstance() }
    val qualityColor = when (profile.quality) {
        MornyeProfileQuality.HiRes -> Color(0xFFFFC857)
        MornyeProfileQuality.Lossless -> tokens.accent
        MornyeProfileQuality.Lossy -> tokens.textSecondary
    }

    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .drawWithContent {
                    graphicsLayer.record { this@drawWithContent.drawContent() }
                    drawLayer(graphicsLayer)
                }
                .clip(MornyeSquircleShape(20.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(
                            lerp(tokens.panelTint, tokens.accent, 0.08f),
                            tokens.canvasBase
                        )
                    )
                )
                .padding(24.dp)
        ) {
            if (MornyeProfileCardPart.Identity in parts) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MornyeSquircleArtwork(
                        model = profile.avatarModel,
                        radius = 32.dp,
                        modifier = Modifier.size(64.dp)
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = profile.name,
                            style = MornyeTypography.largeScreenTitle.copy(fontSize = 26.sp),
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!profile.traitLine.isNullOrBlank()) {
                            Text(
                                text = profile.traitLine,
                                style = MornyeTypography.rowSubtitle,
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
            }

            if (MornyeProfileCardPart.Highlights in parts) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    ProfileHighlight(number.format(profile.minutes), "minutes")
                    ProfileHighlight(number.format(profile.plays), "plays")
                    ProfileHighlight(number.format(profile.songs), "songs")
                    ProfileHighlight(number.format(profile.artists), "artists")
                }
                Spacer(Modifier.height(18.dp))
            }

            if (MornyeProfileCardPart.Traits in parts && profile.traits.isNotEmpty()) {
                ProfileHeading("Traits", tokens.textSecondary)
                profile.traits.forEach { trait ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (trait.icon != null) {
                            Icon(
                                imageVector = trait.icon,
                                contentDescription = null,
                                tint = tokens.accent,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = trait.title,
                                style = MornyeTypography.rowTitle,
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = trait.body,
                                style = MornyeTypography.rowSubtitle,
                                color = tokens.textSecondary
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            if (MornyeProfileCardPart.Taste in parts && profile.topGenre != null) {
                ProfileHeading("Taste", tokens.textSecondary)
                Text(
                    text = profile.topGenre,
                    style = MornyeTypography.sectionHeader,
                    color = tokens.textPrimary
                )
                Spacer(Modifier.height(12.dp))
            }

            if (MornyeProfileCardPart.Artists in parts && profile.topArtists.isNotEmpty()) {
                ProfileHeading("Top artists", tokens.textSecondary)
                profile.topArtists.take(5).forEachIndexed { index, entry ->
                    ProfileRankedRow(index + 1, entry)
                }
                Spacer(Modifier.height(12.dp))
            }

            if (MornyeProfileCardPart.Tracks in parts && profile.topTracks.isNotEmpty()) {
                ProfileHeading("Top songs", tokens.textSecondary)
                profile.topTracks.take(5).forEachIndexed { index, entry ->
                    ProfileRankedRow(index + 1, entry)
                }
                Spacer(Modifier.height(12.dp))
            }

            if (MornyeProfileCardPart.Sound in parts) {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(qualityColor.copy(alpha = 0.16f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = profile.qualityLabel,
                        style = MornyeTypography.tabularBadge,
                        color = qualityColor
                    )
                }
                Spacer(Modifier.height(12.dp))
            }

            Text(
                text = "Auvelis",
                style = MornyeTypography.tabularBadge,
                color = tokens.textTertiary
            )
        }
        if (onShareImage != null) {
            Spacer(Modifier.height(12.dp))
            MornyeActionPillButton(
                text = "Share profile",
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
private fun ProfileHeading(text: String, color: Color) {
    Text(
        text = text.uppercase(),
        style = MornyeTypography.tabularBadge,
        color = color,
        modifier = Modifier.padding(bottom = 4.dp)
    )
}

@Composable
private fun ProfileHighlight(value: String, label: String) {
    val tokens = LocalMornyeTokens.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MornyeTypography.sectionHeader.copy(fontSize = 22.sp),
            fontWeight = FontWeight.ExtraBold,
            color = tokens.textPrimary
        )
        Text(
            text = label,
            style = MornyeTypography.tabularBadge,
            color = tokens.textSecondary
        )
    }
}

@Composable
private fun ProfileRankedRow(rank: Int, entry: MornyeStatsEntry) {
    val tokens = LocalMornyeTokens.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$rank",
            style = MornyeTypography.rowSubtitle,
            fontWeight = FontWeight.Bold,
            color = tokens.textTertiary,
            modifier = Modifier.width(20.dp)
        )
        MornyeSquircleArtwork(
            model = entry.artwork,
            radius = 6.dp,
            modifier = Modifier.size(32.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.title,
                style = MornyeTypography.rowSubtitle,
                fontWeight = FontWeight.SemiBold,
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!entry.subtitle.isNullOrBlank()) {
                Text(
                    text = entry.subtitle,
                    style = MornyeTypography.tabularBadge,
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (!entry.value.isNullOrBlank()) {
            Text(
                text = entry.value,
                style = MornyeTypography.tabularDuration,
                color = tokens.textTertiary
            )
        }
    }
}
