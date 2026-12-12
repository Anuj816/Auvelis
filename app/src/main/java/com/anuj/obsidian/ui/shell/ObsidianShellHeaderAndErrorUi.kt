package com.anuj.obsidian

import android.util.Log
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anuj.obsidian.ui.AppTab
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressSpring
import com.anuj.obsidian.ui.components.MadeByAnujPill
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import kotlinx.coroutines.CancellationException

@Composable
fun ObsidianHeader(
    currentTab: AppTab,
    isPlaying: Boolean = false,
    isOfflineMode: Boolean = false,
    isDualDeckActive: Boolean = false,
    isAutoMixActive: Boolean = false,
    onOpenDjStudio: () -> Unit = {},
    onOpenRecognition: () -> Unit = {},
    onOpenSettings: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    val colorScheme = MaterialTheme.colorScheme
    val actionBtnBorder = remember(colorScheme.outlineVariant) {
        BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.55f))
    }

    val activeSettingsBorder = remember(appColors.primary) {
        BorderStroke(1.dp, appColors.primary.copy(alpha = 0.48f))
    }
    val statusPillBorder = remember(appColors.primary) {
        BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.36f))
    }

    val sectionTitle = remember(currentTab) {
        when (currentTab) {
            AppTab.HOME -> "Home"
            AppTab.LIBRARY -> "Library"
            AppTab.QUEUE -> "Up Next"
            AppTab.FOLDER_SELECTION, AppTab.FOLDER_EXPLORER -> "Folders"
            AppTab.LIBRARY_HEALTH -> "Library Health"
            else -> "Auvelis"
        }
    }

    val statusPillText = when {
        isAutoMixActive -> "AUTOMIX"
        isOfflineMode -> "OFFLINE"
        isDualDeckActive && isPlaying -> "DUAL-DECK"
        isPlaying -> "LOSSLESS"
        else -> null
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Transparent)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 12.dp, top = 8.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val headerReducedMotion = isObsidianReducedMotion()
                    AnimatedContent(
                        targetState = sectionTitle,
                        transitionSpec = {
                            if (headerReducedMotion) {
                                ObsidianMotion.Sheets.ReducedFadeIn
                                    .togetherWith(ObsidianMotion.Sheets.ReducedFadeOut)
                            } else {
                                ObsidianMotion.Navigation.HeaderTitleEnter
                                    .togetherWith(ObsidianMotion.Navigation.HeaderTitleExit)
                            }
                        },
                        label = "EditorialHeaderTitle"
                    ) { title ->
                        Text(
                            text = title,
                            color = appColors.textPrimary,
                            fontFamily = ObsidianTheme.displayFont,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.8).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    AnimatedVisibility(
                        visible = statusPillText != null,
                        enter = ObsidianMotion.Component.BadgeEnter,
                        exit = ObsidianMotion.Component.BadgeExit
                    ) {
                        if (statusPillText != null) {
                            Surface(
                                shape = CircleShape,
                                color = appColors.primary.copy(alpha = 0.14f),
                                border = statusPillBorder
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.5.dp)
                                            .graphicsLayer {
                                                shape = CircleShape
                                                clip = true
                                            }
                                            .background(appColors.primary)
                                    )
                                    Text(
                                        text = statusPillText,
                                        color = appColors.primary,
                                        fontFamily = ObsidianTheme.monoFont,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.55.sp,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = currentTab == AppTab.HOME,
                    enter = ObsidianMotion.Component.BadgeEnter,
                    exit = ObsidianMotion.Component.BadgeExit
                ) {
                    MadeByAnujPill(
                        compact = true,
                        accentColor = appColors.primary
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("header_dj_studio_btn"),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        onClick = onOpenDjStudio,
                        shape = CircleShape,
                        color = colorScheme.surfaceContainerHigh,
                        border = actionBtnBorder,
                        modifier = Modifier
                            .size(40.dp)
                            .pressSpring(scaleDown = 0.90f, shape = CircleShape)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Tune,
                                contentDescription = "Pro DJ Studio",
                                tint = if (isDualDeckActive) appColors.primary else colorScheme.onSurface,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("header_song_recognition_btn"),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        onClick = onOpenRecognition,
                        shape = CircleShape,
                        color = colorScheme.surfaceContainerHigh,
                        border = actionBtnBorder,
                        modifier = Modifier
                            .size(40.dp)
                            .pressSpring(scaleDown = 0.90f, shape = CircleShape)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.GraphicEq,
                                contentDescription = "Identify Song",
                                tint = appColors.primary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("header_dsp_settings_btn"),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        onClick = onOpenSettings,
                        shape = CircleShape,
                        color = if (currentTab == AppTab.SETTINGS) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                        border = if (currentTab == AppTab.SETTINGS) activeSettingsBorder else actionBtnBorder,
                        modifier = Modifier
                            .size(40.dp)
                            .pressSpring(scaleDown = 0.90f, shape = CircleShape)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Settings,
                                contentDescription = "Settings & Audio Studio",
                                tint = if (currentTab == AppTab.SETTINGS) appColors.primary else colorScheme.onSurface,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

val LocalErrorBoundaryHandler = staticCompositionLocalOf<(Throwable) -> Unit> { {} }

@Composable
fun ErrorBoundary(
    screenName: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    var error by remember(screenName) { mutableStateOf<Throwable?>(null) }
    val errorHandler: (Throwable) -> Unit = remember(screenName) {
        { t ->
            val isCancellation = t is CancellationException ||
                t.cause is CancellationException ||
                t.message?.contains("coroutine scope left the composition", ignoreCase = true) == true ||
                t.message?.contains("was cancelled", ignoreCase = true) == true
            if (isCancellation) {
                Log.d("ErrorBoundary", "Ignored normal coroutine cancellation in $screenName")
            } else {
                Log.e("ErrorBoundary", "Error caught in $screenName: ${t.message}", t)
                ObsidianCrashLogger.logException(t, "ErrorBoundary.$screenName")
                error = t
            }
        }
    }

    if (error != null) {
        var isVisible by remember { mutableStateOf(false) }
        LaunchedEffect(error) {
            isVisible = true
        }
        val errorAlpha by animateFloatAsState(
            targetValue = if (isVisible) 1f else 0f,
            animationSpec = MotionSpec.TweenStandard,
            label = "error_alpha"
        )
        val iconScale by animateFloatAsState(
            targetValue = if (isVisible) 1f else 0.6f,
            animationSpec = MotionSpec.SpringSmooth,
            label = "error_icon_scale"
        )

        val errColors = ObsidianTheme.colors
        val errScheme = MaterialTheme.colorScheme
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(errColors.background)
                .padding(24.dp)
                .graphicsLayer { alpha = errorAlpha },
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.widthIn(max = 420.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Surface(
                    shape = CircleShape,
                    color = errScheme.errorContainer,
                    modifier = Modifier
                        .size(72.dp)
                        .graphicsLayer {
                            scaleX = iconScale
                            scaleY = iconScale
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = "Screen error indicator",
                            tint = errScheme.error,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(18.dp))
                Text(
                    text = "$screenName screen hit an error",
                    color = errColors.textPrimary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 19.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = error?.localizedMessage ?: "An unexpected layout error occurred.",
                    color = errColors.textSecondary,
                    textAlign = TextAlign.Center,
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
                Spacer(modifier = Modifier.height(24.dp))
                Button(
                    onClick = { error = null },
                    shape = ObsidianShapes.Dp14,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = errColors.primary,
                        contentColor = errColors.onPrimary
                    ),
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("Tap to Retry", fontWeight = FontWeight.Bold)
                }
            }
        }
    } else {
        CompositionLocalProvider(LocalErrorBoundaryHandler provides errorHandler) {
            content()
        }
    }
}

@Composable
fun CrashLoopScreen(
    errorText: String,
    onReset: () -> Unit,
    onRestartWithoutWiping: (() -> Unit)? = null,
    isResetInProgress: Boolean = false,
    resetFeedbackMessage: String? = null,
    isResetError: Boolean = false
) {
    val errColors = ObsidianTheme.colors
    val errScheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(errColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 520.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                shape = CircleShape,
                color = errScheme.errorContainer,
                modifier = Modifier.size(76.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = "System Warning",
                        tint = errScheme.error,
                        modifier = Modifier.size(38.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "Persistent Crash Loop Detected",
                color = errColors.textPrimary,
                fontFamily = ObsidianTheme.displayFont,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Auvelis detected repeated startup crashes and paused auto-launch. You can try restarting safely or resetting caches (a verified backup will be saved first).",
                color = errColors.textSecondary,
                textAlign = TextAlign.Center,
                fontSize = 14.sp,
                lineHeight = 20.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        shape = ObsidianShapes.Dp14
                        clip = true
                    }
                    .background(errColors.surfaceCard)
                    .padding(16.dp)
            ) {
                Text(
                    text = "Exception: $errorText",
                    color = errScheme.error,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            if (!resetFeedbackMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            shape = ObsidianShapes.Dp14
                            clip = true
                        }
                        .background(if (isResetError) errScheme.errorContainer else errColors.surfaceCard)
                        .padding(14.dp)
                        .testTag("crash_loop_reset_feedback")
                ) {
                    Text(
                        text = resetFeedbackMessage,
                        color = if (isResetError) errScheme.onErrorContainer else errColors.primary,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
            if (onRestartWithoutWiping != null) {
                Button(
                    onClick = onRestartWithoutWiping,
                    enabled = !isResetInProgress,
                    shape = ObsidianShapes.Dp14,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = errColors.primary,
                        contentColor = errColors.onPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("crash_loop_restart_btn")
                ) {
                    Text("Restart Safely (Keep Data)", fontWeight = FontWeight.Bold)
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
            OutlinedButton(
                onClick = onReset,
                enabled = !isResetInProgress,
                shape = ObsidianShapes.Dp14,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("crash_loop_reset_btn")
            ) {
                Text(
                    text = if (isResetInProgress) "Backing Up & Resetting..." else "Back Up & Reset App Cache",
                    color = errColors.primary,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
