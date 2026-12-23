package com.anuj.obsidian.ui.screens

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import com.anuj.obsidian.ui.theme.ObsidianShapes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.screens.settings.SettingsGroupLabel
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.ui.theme.computeContrastOnColor
import com.anuj.obsidian.util.CreatorDonationHelper

internal data class SettingsSearchEntry(
    val title: String,
    val subtitle: String,
    val category: SettingsCategoryTab,
    val keywords: String
)

internal val SETTINGS_SEARCH_INDEX = listOf(
    SettingsSearchEntry("Strict Offline Mode, Gapless, Skip Silence & Crossfade", "Offline-only playback, 0ms gapless, silence skipping, crossfade & ReplayGain", SettingsCategoryTab.PLAYBACK_QUEUE, "offline mode gapless skip silence crossfade replaygain local playback continuity"),
    SettingsSearchEntry("Smart Shuffle, Smart Mix & Category Shuffle", "Smart Shuffle artist cooldown, Smart Mix, Energy Flow, Discovery & Category Shuffle scope", SettingsCategoryTab.PLAYBACK_QUEUE, "shuffle smart shuffle smart mix energy flow genre discovery categories tracks random reshuffle artist cooldown"),
    SettingsSearchEntry("Queue Engine, Deduplicate, Return Policy & Autoplay", "Explicit FIFO queue, remove duplicates, return to list/category, autoplay & inactivity timer", SettingsCategoryTab.PLAYBACK_QUEUE, "queue return previous category stop autoplay repeat inactivity timeout launch duplicate"),
    SettingsSearchEntry("Headset, Bluetooth & Sleep Timer", "Auto-resume on connect, unplug fade-out & exponential sleep timer", SettingsCategoryTab.PLAYBACK_QUEUE, "headset bluetooth connect disconnect fade sleep timer"),
    SettingsSearchEntry("Discovery & Reset Personalisation", "Reset local recommendation taste weights and Not interested filters without deleting library or history", SettingsCategoryTab.PLAYBACK_QUEUE, "discovery personalisation personalization recommendations daily mix radio reset taste"),
    SettingsSearchEntry("Dual-Deck AutoMix & Bit-Perfect USB DAC", "Beat-aligned crossfade, USB-C DAC bypass, resampling & tube warmth", SettingsCategoryTab.AUDIO_ENGINE, "dac usb bit perfect automix dual deck resampling float32 aaudio low latency"),
    SettingsSearchEntry("Per-Device DSP Auto-Switch & EBU R128", "Auto-switch EQ by Speaker/Wired/BT/USB + LUFS/BPM/Key scanner", SettingsCategoryTab.AUDIO_ENGINE, "per device dsp auto switch ebu r128 lufs bpm camelot key analyzer scanner"),
    SettingsSearchEntry("Last.fm & ListenBrainz Scrobbling", "Now Playing & offline-queued scrobble sync", SettingsCategoryTab.AUDIO_ENGINE, "lastfm listenbrainz scrobble"),
    SettingsSearchEntry("10-Band & Parametric EQ + AutoEQ + Convolver IR", "RBJ biquad parametric filters, AutoEQ import & WAV/IRS impulse loader", SettingsCategoryTab.EQUALIZER, "eq equalizer 10 band parametric autoeq convolver ir wav irs bass treble soundstage presets"),
    SettingsSearchEntry("Material 3 Surfaces, Dynamic Color & Notification Lyrics", "Tonal dark surfaces, dynamic wallpaper palette & notification lyrics", SettingsCategoryTab.APPEARANCE, "material 3 material you tonal surfaces wallpaper dynamic color notification lyrics appearance"),
    SettingsSearchEntry("Themes, AMOLED Pitch Black & Color Wheel", "Surface tinting mode, presets & custom RGB accent wheel", SettingsCategoryTab.APPEARANCE, "theme color dark black amoled oled custom preset palette wheel"),
    SettingsSearchEntry("Visualizer Engine & Control Auto-Fade", "OpenGL MilkDrop presets, GPU FPS cap, Motion Canvas & auto-dim", SettingsCategoryTab.APPEARANCE, "visualizer fade controls dim off opengl milkdrop gpu fps canvas"),
    SettingsSearchEntry("Offline Folders, SAF Links & Auto-Backup", "Folder explorer, SAF music folders, weekly JSON backup & cache cleanup", SettingsCategoryTab.STORAGE, "folder saf storage cleanup cache backup scheduled weekly auto export import permission recovery"),
    SettingsSearchEntry("Library Health & Integrity Review", "Scan progress, unavailable files, missing artwork or tags & duplicate candidates", SettingsCategoryTab.STORAGE, "library health scan progress unavailable files missing artwork tags duplicates doctor"),
    SettingsSearchEntry("Downloads, Format & Embedded Metadata", "FLAC/WAV/MP3 format, filename pattern, embedded lyrics & cover art", SettingsCategoryTab.STORAGE, "download flac wav mp3 quality lyrics lrc cover art"),
    SettingsSearchEntry("Subsonic, WebDAV & DLNA/UPnP Servers", "Self-hosted Navidrome / WebDAV / HTTP catalog sync & LAN cast", SettingsCategoryTab.NETWORK, "nas subsonic navidrome webdav http server dlna upnp cast lan"),
    SettingsSearchEntry("App Updates & Changelogs", "Check for new Auvelis Audio releases, early access builds & updates", SettingsCategoryTab.UPDATES_GITHUB, "update updates release releases apk version changelog check upgrade beta"),
    SettingsSearchEntry("Audio Troubleshooting & Standard Playback Reset", "Active output route, sample rate, enabled DSP effects & one-tap reset to standard playback", SettingsCategoryTab.DIAGNOSTICS, "audio troubleshooting output route sample rate effects dsp reset standard playback crackling silent"),
    SettingsSearchEntry("Diagnostics & Crash Logs", "Device runtime environment & stack trace inspector", SettingsCategoryTab.DIAGNOSTICS, "crash log stack trace diagnostics telemetry hardware"),
    SettingsSearchEntry("Audio Output Latency & Hi-Res Buffer Diagnostic", "Measure AudioTrack HAL latency & test 48/96/192 kHz buffers", SettingsCategoryTab.DIAGNOSTICS, "latency diagnostic buffer size audio output bottleneck audiotrack aaudio 96khz 192khz underrun"),
    SettingsSearchEntry("Donate to Creator (9466142854@fam)", "Support Anuj directly via UPI redirect to 9466142854@fam", SettingsCategoryTab.DONATE_CREATOR, "donate creator support upi fampay anuj 9466142854@fam tip sponsor")
)

private val SettingsGroupCardShape = ObsidianShapes.Dp24

@Composable
internal fun SettingsTelemetryChip(
    label: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = ObsidianShapes.Dp10,
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(0.75.dp, accent.copy(alpha = 0.30f)),
        modifier = modifier
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
        ) {
            Text(
                text = label,
                color = accent,
                fontFamily = ObsidianTheme.monoFont,
                fontSize = DesignTokens.Type.micro,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun SettingsCategoryGroupCard(
    groupTitle: String,
    groupAccent: Color,
    tabs: List<SettingsCategoryTab>,
    badgeFor: (SettingsCategoryTab) -> String,
    onOpenTab: (SettingsCategoryTab) -> Unit
) {
    val appColors = ObsidianTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsGroupLabel(text = groupTitle, accentColor = groupAccent)
        Surface(
            shape = SettingsGroupCardShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            border = BorderStroke(
                0.75.dp,
                Color.White.copy(alpha = DesignTokens.Alpha.hairline)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                tabs.forEachIndexed { index, tab ->
                    val rowAccent = when (tab) {
                        SettingsCategoryTab.DONATE_CREATOR -> appColors.goldAccent
                        SettingsCategoryTab.APPEARANCE -> appColors.secondary
                        else -> groupAccent
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 64.dp)
                            .clickable(
                                role = androidx.compose.ui.semantics.Role.Button,
                                onClickLabel = "Open ${tab.title}",
                                onClick = { onOpenTab(tab) }
                            )
                            .testTag(tab.testTag)
                            .padding(horizontal = 15.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(13.dp)
                    ) {
                        Surface(
                            shape = ObsidianShapes.Dp12,
                            color = rowAccent.copy(alpha = 0.12f),
                            border = BorderStroke(0.75.dp, rowAccent.copy(alpha = 0.24f)),
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = null,
                                    tint = rowAccent,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = tab.title,
                                color = appColors.textPrimary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = DesignTokens.Type.headline,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = tab.shortSubtitle,
                                color = appColors.textSecondary,
                                fontSize = DesignTokens.Type.caption,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Surface(
                            shape = ObsidianShapes.Dp9,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.30f),
                            border = BorderStroke(
                                0.75.dp,
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            )
                        ) {
                            Text(
                                text = badgeFor(tab),
                                color = rowAccent,
                                fontSize = DesignTokens.Type.micro,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }

                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = appColors.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    if (index < tabs.lastIndex) {
                        HorizontalDivider(
                            thickness = 0.75.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(start = 68.dp, end = 15.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DonateToCreatorSectionCard(
    context: Context,
    clipboardManager: ClipboardManager
) {
    val appColors = ObsidianTheme.colors
    var selectedAmount by remember { mutableStateOf<String?>(null) }
    val presetAmounts = CreatorDonationHelper.PRESET_AMOUNTS
    val creatorUpiId = CreatorDonationHelper.CREATOR_UPI_ID

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_donate_creator_section"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            border = BorderStroke(0.75.dp, appColors.goldAccent.copy(alpha = 0.30f)),
            shape = SettingsGroupCardShape,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = ObsidianShapes.Dp14,
                        color = appColors.goldAccent.copy(alpha = 0.14f),
                        border = BorderStroke(0.75.dp, appColors.goldAccent.copy(alpha = 0.30f)),
                        modifier = Modifier.size(48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Favorite,
                                contentDescription = "Donate to Creator",
                                tint = appColors.goldAccent,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Support Anuj (Auvelis Creator)",
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Direct UPI contribution · Zero ads · Independent audiophile engineering",
                            color = appColors.textSecondary,
                            fontFamily = ObsidianTheme.bodyFont,
                            fontSize = DesignTokens.Type.caption
                        )
                    }
                }

                Surface(
                    shape = ObsidianShapes.Dp14,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ObsidianShapes.Dp14)
                        .clickable {
                            CreatorDonationHelper.copyCreatorUpiId(
                                context = context,
                                clipboardManager = clipboardManager
                            )
                        }
                        .testTag("donate_copy_upi_id_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "CREATOR UPI ID (FAMPAY / UPI)",
                                color = appColors.textMuted,
                                fontSize = DesignTokens.Type.micro,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.8.sp
                            )
                            Spacer(modifier = Modifier.height(DesignTokens.Spacing.xxs))
                            Text(
                                text = creatorUpiId,
                                color = appColors.primary,
                                fontFamily = ObsidianTheme.displayFont,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Surface(
                            shape = ObsidianShapes.Dp10,
                            color = appColors.primary.copy(alpha = 0.16f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy UPI ID",
                                    tint = appColors.primary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Copy ID",
                                    color = appColors.primary,
                                    fontSize = DesignTokens.Type.caption,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "OPTIONAL QUICK AMOUNT (INR)",
                        color = appColors.textMuted,
                        fontSize = DesignTokens.Type.micro,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        presetAmounts.forEach { amt ->
                            val isSelected = selectedAmount == amt
                            Surface(
                                shape = ObsidianShapes.Dp12,
                                color = if (isSelected) appColors.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                                border = BorderStroke(
                                    0.75.dp,
                                    if (isSelected) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(ObsidianShapes.Dp12)
                                    .clickable {
                                        selectedAmount = if (isSelected) null else amt
                                    }
                                    .testTag("donate_preset_amount_$amt")
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                                    Text(
                                        text = "₹$amt",
                                        color = if (isSelected) appColors.primary else appColors.textPrimary,
                                        fontSize = DesignTokens.Type.body,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                Surface(
                    shape = ObsidianShapes.Dp15,
                    color = appColors.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .clip(ObsidianShapes.Dp15)
                        .clickable {
                            CreatorDonationHelper.launchCreatorUpiDonation(
                                context = context,
                                clipboardManager = clipboardManager,
                                amountInr = selectedAmount
                            )
                        }
                        .testTag("donate_redirect_upi_button")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = "Redirect to UPI app",
                            tint = computeContrastOnColor(appColors.primary),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (selectedAmount != null) {
                                "Donate ₹$selectedAmount to $creatorUpiId"
                            } else {
                                "Donate via UPI ($creatorUpiId)"
                            },
                            color = computeContrastOnColor(appColors.primary),
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = DesignTokens.Type.headline,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }
        }
    }
}
