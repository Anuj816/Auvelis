package com.anuj.obsidian.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OfflineBolt
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Intent
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.DisposableEffect
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anuj.obsidian.data.repository.LibraryExtractionStatus
import com.anuj.obsidian.ui.animation.MotionSpec
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.isObsidianReducedMotion
import com.anuj.obsidian.ui.animation.pressScale
import com.anuj.obsidian.ui.animation.staggeredListItemEnter
import com.anuj.obsidian.ui.theme.DesignTokens
import com.anuj.obsidian.ui.theme.ObsidianShapes
import com.anuj.obsidian.ui.theme.ObsidianTheme
import com.anuj.obsidian.util.CreatorDonationHelper

private val OnboardingCardShape = ObsidianShapes.Dp28
private val OnboardingTabPillShape = ObsidianShapes.Dp10
private val OnboardingInnerCardShape = ObsidianShapes.Dp16
private val OnboardingChipShape = ObsidianShapes.Dp12
private val OnboardingCtaShape = ObsidianShapes.Dp14

private data class OnboardingTabItem(
    val index: Int,
    val label: String,
    val icon: ImageVector,
    val testTag: String
)

private data class BrowseOption(
    val modeKey: String,
    val label: String,
    val subtitle: String,
    val icon: ImageVector
)

private data class HighlightItem(
    val title: String,
    val subtitle: String,
    val icon: ImageVector
)

@Composable
fun OnboardingDialog(
    onComplete: (defaultTab: String) -> Unit,
    modifier: Modifier = Modifier,
    extractionStatus: LibraryExtractionStatus = LibraryExtractionStatus(),
    indexedTrackCount: Int = 0,
    onScanDeviceLibrary: ((Int) -> Unit) -> Unit = {},
    onLinkAndScanFolder: (String, String, (Int) -> Unit) -> Unit = { _, _, _ -> }
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val appColors = ObsidianTheme.colors
    val lifecycleOwner = LocalLifecycleOwner.current

    val tabs = remember {
        listOf(
            OnboardingTabItem(0, "Intro", Icons.Default.GraphicEq, "onboarding_tab_intro"),
            OnboardingTabItem(1, "Library", Icons.Default.Folder, "onboarding_tab_library"),
            OnboardingTabItem(2, "Layout", Icons.Default.Tune, "onboarding_tab_layout"),
            OnboardingTabItem(3, "Donate", Icons.Default.Favorite, "onboarding_tab_donate")
        )
    }
    val lastStep = tabs.lastIndex

    var currentStep by remember { mutableIntStateOf(0) }
    var selectedBrowseMode by remember { mutableStateOf("SONGS") }
    var selectedDonationAmount by remember { mutableStateOf<String?>(null) }

    var hasPermission by remember {
        mutableStateOf(
            com.anuj.obsidian.util.ObsidianPermissionHelper.hasMediaPermission(context)
        )
    }
    var hasNotificationPermission by remember {
        mutableStateOf(
            com.anuj.obsidian.util.ObsidianPermissionHelper.hasNotificationPermission(context)
        )
    }
    var permissionDeniedOnce by remember { mutableStateOf(false) }
    var setupScanStatusMessage by remember { mutableStateOf<String?>(null) }
    var linkedFolderDisplayName by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasPermission = com.anuj.obsidian.util.ObsidianPermissionHelper.hasMediaPermission(context)
                hasNotificationPermission = com.anuj.obsidian.util.ObsidianPermissionHelper.hasNotificationPermission(context)
                if (hasPermission) {
                    permissionDeniedOnce = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val mediaPerm = com.anuj.obsidian.util.ObsidianPermissionHelper.mediaReadPermission()
        val mediaGranted = results[mediaPerm]
            ?: com.anuj.obsidian.util.ObsidianPermissionHelper.hasMediaPermission(context)
        hasPermission = mediaGranted
        if (mediaGranted) {
            com.anuj.obsidian.util.ObsidianPermissionHelper.markMediaPermissionGranted(context)
            permissionDeniedOnce = false
            onScanDeviceLibrary { found ->
                setupScanStatusMessage = "Found $found track${if (found == 1) "" else "s"} on this device."
            }
        } else {
            permissionDeniedOnce = true
        }
        hasNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            results[Manifest.permission.POST_NOTIFICATIONS]
                ?: com.anuj.obsidian.util.ObsidianPermissionHelper.hasNotificationPermission(context)
        } else {
            true
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val displayName = runCatching {
                DocumentFile.fromTreeUri(context, treeUri)?.name
            }.getOrNull().orEmpty().ifBlank { "Music Folder" }
            linkedFolderDisplayName = displayName
            onLinkAndScanFolder(treeUri.toString(), displayName) { found ->
                setupScanStatusMessage = "Scanned \"$displayName\" ($found track${if (found == 1) "" else "s"})."
            }
        }
    }

    val isReducedMotion = isObsidianReducedMotion()
    // Smooth one-shot spring entrance for the popup card + backdrop scrim
    val entranceProgress = remember { Animatable(if (isReducedMotion) 1f else 0f) }
    LaunchedEffect(isReducedMotion) {
        if (isReducedMotion) {
            entranceProgress.snapTo(1f)
        } else {
            entranceProgress.animateTo(
                targetValue = 1f,
                animationSpec = ObsidianMotion.Sheets.OnboardingCardSpring
            )
        }
    }

    BackHandler(enabled = currentStep > 0) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        currentStep = (currentStep - 1).coerceAtLeast(0)
    }

    val blockerInteraction = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val scrimAlpha = (entranceProgress.value * 0.88f).coerceIn(0f, 0.88f)
                drawRect(Color.Black.copy(alpha = scrimAlpha))
            }
            .clickable(
                interactionSource = blockerInteraction,
                indication = null,
                onClick = {}
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag("onboarding_dialog_root"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = OnboardingCardShape,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .graphicsLayer {
                    val p = entranceProgress.value.coerceIn(0f, 1f)
                    val s = 0.94f + (0.06f * p)
                    scaleX = s
                    scaleY = s
                    translationY = (1f - p) * 20.dp.toPx()
                    alpha = p
                }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Header: Animated Progress Dots + Skip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        tabs.forEach { tab ->
                            val isActive = tab.index == currentStep
                            val isCompleted = tab.index < currentStep
                            val dotWidthTarget = if (isActive) 24.dp else 8.dp
                            val dotWidth by if (isReducedMotion) {
                                remember(dotWidthTarget) { mutableStateOf(dotWidthTarget) }
                            } else {
                                animateDpAsState(
                                    targetValue = dotWidthTarget,
                                    animationSpec = ObsidianMotion.Component.SmoothDp,
                                    label = "onboarding_dot_width"
                                )
                            }
                            val dotColorTarget = when {
                                isActive -> appColors.primary
                                isCompleted -> appColors.primary.copy(alpha = 0.50f)
                                else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            }
                            val dotColor by if (isReducedMotion) {
                                remember(dotColorTarget) { mutableStateOf(dotColorTarget) }
                            } else {
                                animateColorAsState(
                                    targetValue = dotColorTarget,
                                    animationSpec = ObsidianMotion.Micro.ColorShift,
                                    label = "onboarding_dot_color"
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .height(5.dp)
                                    .width(dotWidth)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                        }
                    }

                    TextButton(
                        onClick = { onComplete(selectedBrowseMode) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("onboarding_skip_btn")
                    ) {
                        Text(
                            text = "Skip",
                            color = appColors.textMuted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Interactive Top Tab Strip (makes Donate to Creator immediately visible & tappable)
                Surface(
                    shape = ObsidianShapes.Dp16,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding_tab_strip")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        tabs.forEach { tab ->
                            val isSelected = currentStep == tab.index
                            val bgTarget = if (isSelected) {
                                appColors.primary.copy(alpha = 0.16f)
                            } else {
                                Color.Transparent
                            }
                            val bgColor by if (isReducedMotion) {
                                remember(bgTarget) { mutableStateOf(bgTarget) }
                            } else {
                                animateColorAsState(
                                    targetValue = bgTarget,
                                    animationSpec = ObsidianMotion.Micro.ColorShift,
                                    label = "onboarding_tab_bg"
                                )
                            }
                            val contentTarget = if (isSelected) appColors.primary else appColors.textMuted
                            val contentColor by if (isReducedMotion) {
                                remember(contentTarget) { mutableStateOf(contentTarget) }
                            } else {
                                animateColorAsState(
                                    targetValue = contentTarget,
                                    animationSpec = ObsidianMotion.Micro.ColorShift,
                                    label = "onboarding_tab_fg"
                                )
                            }
                            Surface(
                                shape = OnboardingTabPillShape,
                                color = bgColor,
                                border = if (isSelected) {
                                    BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f))
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(OnboardingTabPillShape)
                                    .clickable {
                                        if (currentStep != tab.index) {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            currentStep = tab.index
                                        }
                                    }
                                    .testTag(tab.testTag)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp, vertical = 9.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = tab.label,
                                        tint = contentColor,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = tab.label,
                                        color = contentColor,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Crisp clipped horizontal slide + fade content transition (prevents ghosting/overlapping buttons)
                AnimatedContent(
                    targetState = currentStep,
                    transitionSpec = {
                        if (isReducedMotion) {
                            (ObsidianMotion.Sheets.ReducedFadeIn togetherWith ObsidianMotion.Sheets.ReducedFadeOut)
                                .using(SizeTransform(clip = true))
                        } else {
                            val movingForward = targetState >= initialState
                            val slideOffset: (Int) -> Int = { fullWidth ->
                                if (movingForward) fullWidth / 5 else -fullWidth / 5
                            }
                            val exitOffset: (Int) -> Int = { fullWidth ->
                                if (movingForward) -fullWidth / 6 else fullWidth / 6
                            }
                            (slideInHorizontally(
                                animationSpec = MotionSpec.SpringSmoothIntOffset,
                                initialOffsetX = slideOffset
                            ) + fadeIn(ObsidianMotion.Player.FadeEnterSpring)) togetherWith (slideOutHorizontally(
                                animationSpec = MotionSpec.SpringSmoothIntOffset,
                                targetOffsetX = exitOffset
                            ) + fadeOut(ObsidianMotion.Player.FadeExitSpring)) using SizeTransform(clip = true)
                        }
                    },
                    label = "onboarding_step_transition"
                ) { step ->
                    when (step) {
                        0 -> WelcomeStepContent()
                        1 -> PermissionStepContent(
                            hasPermission = hasPermission,
                            hasNotificationPermission = hasNotificationPermission,
                            permissionDeniedOnce = permissionDeniedOnce,
                            extractionStatus = extractionStatus,
                            indexedTrackCount = indexedTrackCount,
                            linkedFolderName = linkedFolderDisplayName,
                            scanStatusMessage = setupScanStatusMessage,
                            onRequestPermission = {
                                val perms = buildList {
                                    add(com.anuj.obsidian.util.ObsidianPermissionHelper.mediaReadPermission())
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }.toTypedArray()
                                permissionLauncher.launch(perms)
                            },
                            onOpenAppSettings = {
                                runCatching {
                                    context.startActivity(
                                        com.anuj.obsidian.util.ObsidianPermissionHelper.createAppSettingsIntent(context)
                                    )
                                }
                            },
                            onScanDeviceLibrary = {
                                onScanDeviceLibrary { found ->
                                    setupScanStatusMessage = "Found $found track${if (found == 1) "" else "s"} on this device."
                                }
                            },
                            onPickFolder = { folderPickerLauncher.launch(null) }
                        )
                        2 -> BrowseLayoutStepContent(
                            selectedBrowseMode = selectedBrowseMode,
                            onSelectBrowseMode = { mode ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                selectedBrowseMode = mode
                            }
                        )
                        else -> DonateCreatorStepContent(
                            selectedAmount = selectedDonationAmount,
                            onSelectAmount = { amount ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                selectedDonationAmount = amount
                            },
                            onCopyUpi = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                CreatorDonationHelper.copyCreatorUpiId(context, clipboardManager)
                            },
                            onDonateViaUpi = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                CreatorDonationHelper.launchCreatorUpiDonation(
                                    context = context,
                                    clipboardManager = clipboardManager,
                                    amountInr = selectedDonationAmount
                                )
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))

                // Bottom Action Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (currentStep > 0) {
                        TextButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentStep -= 1
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("onboarding_back_btn")
                        ) {
                            Text(
                                text = "Back",
                                color = appColors.textSecondary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    } else {
                        TextButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentStep = lastStep
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("onboarding_jump_donate_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Favorite,
                                contentDescription = "Donate to Creator",
                                tint = appColors.primary,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Donate",
                                color = appColors.primary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (currentStep < lastStep) {
                                currentStep += 1
                            } else {
                                onComplete(selectedBrowseMode)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = appColors.primary,
                            contentColor = appColors.onPrimary
                        ),
                        shape = OnboardingCtaShape,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .pressScale(scaleDown = 0.96f, shape = OnboardingCtaShape)
                            .testTag("onboarding_next_btn")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 6.dp)
                        ) {
                            Text(
                                text = if (currentStep == lastStep) "Start Listening" else "Continue",
                                fontWeight = FontWeight.ExtraBold
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingHeroIcon(
    icon: ImageVector,
    contentDescription: String?,
    scaleBoost: Float = 1f
) {
    val appColors = ObsidianTheme.colors
    Surface(
        shape = CircleShape,
        color = appColors.primary.copy(alpha = 0.16f),
        border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
        modifier = Modifier
            .size(68.dp)
            .graphicsLayer {
                scaleX = scaleBoost
                scaleY = scaleBoost
            }
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = appColors.primary,
                modifier = Modifier.size(32.dp)
            )
        }
    }
}

@Composable
private fun WelcomeStepContent() {
    val appColors = ObsidianTheme.colors
    val highlights = remember {
        listOf(
            HighlightItem(
                title = "Lossless FLAC & Parametric DSP",
                subtitle = "32-bit audio pipeline with 10-band EQ & spatial tuning",
                icon = Icons.Default.HighQuality
            ),
            HighlightItem(
                title = "Smart Anti-Clump Shuffle",
                subtitle = "Gapless playback with unplayed-first queue memory",
                icon = Icons.Default.Shuffle
            ),
            HighlightItem(
                title = "100% Offline Ready • Zero Ads",
                subtitle = "Fast local scanning, embedded art & live lyrics",
                icon = Icons.Default.OfflineBolt
            )
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = CircleShape,
            color = Color(0xFF080B10),
            border = BorderStroke(1.5.dp, appColors.primary.copy(alpha = 0.55f)),
            modifier = Modifier.size(76.dp)
        ) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(id = com.anuj.obsidian.R.drawable.ic_auvelis_aperture),
                contentDescription = "Auvelis Audio emblem",
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp)
                    .clip(CircleShape)
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = "Auvelis Audio",
            fontFamily = ObsidianTheme.displayFont,
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold,
            color = appColors.textPrimary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(8.dp))

        MadeByAnujPill(
            compact = true,
            accentColor = appColors.primary
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "Sound Without Compromise. Bit-perfect offline & lossless playback crafted for audiophiles.",
            fontSize = 13.sp,
            color = appColors.textSecondary,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp
        )

        Spacer(modifier = Modifier.height(14.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            highlights.forEachIndexed { idx, item ->
                Surface(
                    shape = OnboardingInnerCardShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .staggeredListItemEnter(
                            index = idx,
                            maxAnimatedIndex = 4,
                            refreshKey = "onboarding_welcome"
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = ObsidianShapes.Dp10,
                            color = appColors.primary.copy(alpha = 0.16f),
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = null,
                                    tint = appColors.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                color = appColors.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = item.subtitle,
                                color = appColors.textSecondary,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionStepContent(
    hasPermission: Boolean,
    hasNotificationPermission: Boolean = true,
    permissionDeniedOnce: Boolean = false,
    extractionStatus: LibraryExtractionStatus = LibraryExtractionStatus(),
    indexedTrackCount: Int = 0,
    linkedFolderName: String? = null,
    scanStatusMessage: String? = null,
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit = {},
    onScanDeviceLibrary: () -> Unit = {},
    onPickFolder: () -> Unit = {}
) {
    val appColors = ObsidianTheme.colors
    val isReducedMotion = isObsidianReducedMotion()
    val allGranted = hasPermission && hasNotificationPermission
    val badgeScaleTarget = if (allGranted || linkedFolderName != null) 1.06f else 1f
    val badgeScale by if (isReducedMotion) {
        remember(badgeScaleTarget) { mutableStateOf(badgeScaleTarget) }
    } else {
        animateFloatAsState(
            targetValue = badgeScaleTarget,
            animationSpec = ObsidianMotion.Component.Bouncy,
            label = "permission_badge_scale"
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        OnboardingHeroIcon(
            icon = if (hasPermission || linkedFolderName != null) Icons.Default.CheckCircle else Icons.Default.Folder,
            contentDescription = if (hasPermission) "Audio access granted" else "Local audio access",
            scaleBoost = badgeScale
        )

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = "Connect Your Music",
            fontFamily = ObsidianTheme.displayFont,
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold,
            color = appColors.textPrimary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "Step 1: Allow music & notification access. Step 2: Scan your device or pick a music folder.",
            fontSize = 13.sp,
            color = appColors.textSecondary,
            textAlign = TextAlign.Center,
            lineHeight = 18.5.sp
        )

        Spacer(modifier = Modifier.height(14.dp))

        OutlinedButton(
            onClick = onRequestPermission,
            shape = OnboardingCtaShape,
            border = BorderStroke(
                width = 0.75.dp,
                color = if (hasPermission) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = if (hasPermission) appColors.primary.copy(alpha = 0.14f) else Color.Transparent,
                contentColor = if (hasPermission) appColors.primary else appColors.textPrimary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 50.dp)
                .testTag("onboarding_grant_permission_btn")
        ) {
            Icon(
                imageVector = if (hasPermission) Icons.Default.CheckCircle else Icons.Default.Folder,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = when {
                    allGranted -> "Music & Notifications Granted"
                    hasPermission -> "Music Granted • Enable Notifications"
                    else -> "1. Grant Music & Playback Access"
                },
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        }

        if (permissionDeniedOnce && !hasPermission) {
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenAppSettings,
                shape = OnboardingCtaShape,
                border = BorderStroke(0.75.dp, appColors.secondary.copy(alpha = 0.30f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = appColors.secondary.copy(alpha = 0.16f),
                    contentColor = appColors.secondary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("onboarding_open_settings_btn")
            ) {
                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Fix Permission in Android Settings", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onScanDeviceLibrary,
                enabled = hasPermission && !extractionStatus.isExtracting,
                shape = OnboardingCtaShape,
                border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = appColors.textPrimary),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("onboarding_scan_device_btn")
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(5.dp))
                Text("Scan Device", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = onPickFolder,
                enabled = !extractionStatus.isExtracting,
                shape = OnboardingCtaShape,
                border = BorderStroke(
                    0.75.dp,
                    if (linkedFolderName != null) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = if (linkedFolderName != null) appColors.primary else appColors.textPrimary
                ),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("onboarding_pick_folder_btn")
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = linkedFolderName ?: "Pick Folder",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (extractionStatus.isExtracting) {
            Spacer(modifier = Modifier.height(10.dp))
            if (extractionStatus.totalCount > 0) {
                LinearProgressIndicator(
                    progress = {
                        (extractionStatus.processedCount.toFloat() / extractionStatus.totalCount.toFloat())
                            .coerceIn(0f, 1f)
                    },
                    color = appColors.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(ObsidianShapes.Dp4)
                )
            } else {
                LinearProgressIndicator(
                    color = appColors.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(ObsidianShapes.Dp4)
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = extractionStatus.currentLabel.ifBlank { extractionStatus.phase },
                color = appColors.textSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else if (scanStatusMessage != null || indexedTrackCount > 0) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = scanStatusMessage ?: "$indexedTrackCount track${if (indexedTrackCount == 1) "" else "s"} ready in your library.",
                color = appColors.primary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun BrowseLayoutStepContent(
    selectedBrowseMode: String,
    onSelectBrowseMode: (String) -> Unit
) {
    val appColors = ObsidianTheme.colors
    val options = remember {
        listOf(
            BrowseOption(
                modeKey = "SONGS",
                label = "By Songs",
                subtitle = "Instant access to your complete track library",
                icon = Icons.Default.MusicNote
            ),
            BrowseOption(
                modeKey = "FOLDERS",
                label = "By Folders",
                subtitle = "Browse directly by on-device storage directories",
                icon = Icons.Default.Folder
            ),
            BrowseOption(
                modeKey = "ALBUMS",
                label = "By Albums",
                subtitle = "Artwork-first album and artist showcase",
                icon = Icons.Default.Album
            )
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        OnboardingHeroIcon(
            icon = Icons.Default.Tune,
            contentDescription = "Browse preference"
        )

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = "Browse Preference",
            fontFamily = ObsidianTheme.displayFont,
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold,
            color = appColors.textPrimary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "Pick your starting view — you can switch anytime from the navigation bar.",
            fontSize = 13.sp,
            color = appColors.textSecondary,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp
        )

        Spacer(modifier = Modifier.height(14.dp))

        val isReducedMotion = isObsidianReducedMotion()
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEachIndexed { idx, option ->
                val isSelected = selectedBrowseMode == option.modeKey
                val cardBgTarget = if (isSelected) {
                    appColors.primary.copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                }
                val cardBg by if (isReducedMotion) {
                    remember(cardBgTarget) { mutableStateOf(cardBgTarget) }
                } else {
                    animateColorAsState(
                        targetValue = cardBgTarget,
                        animationSpec = ObsidianMotion.Micro.ColorShift,
                        label = "browse_option_bg"
                    )
                }
                val borderTarget = if (isSelected) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                val borderColor by if (isReducedMotion) {
                    remember(borderTarget) { mutableStateOf(borderTarget) }
                } else {
                    animateColorAsState(
                        targetValue = borderTarget,
                        animationSpec = ObsidianMotion.Micro.ColorShift,
                        label = "browse_option_border"
                    )
                }

                Surface(
                    shape = OnboardingInnerCardShape,
                    color = cardBg,
                    border = BorderStroke(0.75.dp, borderColor),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .staggeredListItemEnter(
                            index = idx,
                            maxAnimatedIndex = 4,
                            refreshKey = "onboarding_browse"
                        )
                        .clip(OnboardingInnerCardShape)
                        .clickable { onSelectBrowseMode(option.modeKey) }
                        .testTag("onboarding_browse_${option.modeKey.lowercase()}")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = option.icon,
                            contentDescription = option.label,
                            tint = if (isSelected) appColors.primary else appColors.textSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = option.label,
                                color = if (isSelected) appColors.primary else appColors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = option.subtitle,
                                color = appColors.textSecondary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Selected",
                                tint = appColors.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DonateCreatorStepContent(
    selectedAmount: String?,
    onSelectAmount: (String?) -> Unit,
    onCopyUpi: () -> Unit,
    onDonateViaUpi: () -> Unit
) {
    val appColors = ObsidianTheme.colors
    val creatorUpiId = CreatorDonationHelper.CREATOR_UPI_ID
    val presetAmounts = CreatorDonationHelper.PRESET_AMOUNTS

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("onboarding_donate_creator_panel"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        OnboardingHeroIcon(
            icon = Icons.Default.Favorite,
            contentDescription = "Donate to Creator"
        )

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = "Donate to Creator",
            fontFamily = ObsidianTheme.displayFont,
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold,
            color = appColors.textPrimary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "Auvelis is crafted independently by Anuj with zero ads and zero paywalls. Completely optional — every contribution helps keep updates fast and free.",
            fontSize = 13.sp,
            color = appColors.textSecondary,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp
        )

        Spacer(modifier = Modifier.height(14.dp))

        // Copyable UPI Pill
        Surface(
            shape = OnboardingInnerCardShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong),
            border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
            modifier = Modifier
                .fillMaxWidth()
                .clip(OnboardingInnerCardShape)
                .clickable(onClick = onCopyUpi)
                .testTag("onboarding_donate_copy_upi")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "CREATOR UPI ID (FAMPAY / UPI)",
                        color = appColors.textMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.7.sp
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = creatorUpiId,
                        color = appColors.primary,
                        fontFamily = ObsidianTheme.displayFont,
                        fontSize = 16.sp,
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
                            text = "Copy",
                            color = appColors.primary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Quick INR Preset Chips
        val isReducedMotion = isObsidianReducedMotion()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            presetAmounts.forEach { amt ->
                val isSelected = selectedAmount == amt
                val chipBgTarget = if (isSelected) {
                    appColors.primary.copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = DesignTokens.Alpha.glassStrong)
                }
                val chipBg by if (isReducedMotion) {
                    remember(chipBgTarget) { mutableStateOf(chipBgTarget) }
                } else {
                    animateColorAsState(
                        targetValue = chipBgTarget,
                        animationSpec = ObsidianMotion.Micro.ColorShift,
                        label = "donate_chip_bg"
                    )
                }
                Surface(
                    shape = OnboardingChipShape,
                    color = chipBg,
                    border = BorderStroke(
                        0.75.dp,
                        if (isSelected) appColors.primary.copy(alpha = 0.30f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(OnboardingChipShape)
                        .clickable { onSelectAmount(if (isSelected) null else amt) }
                        .testTag("onboarding_donate_amount_$amt")
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(vertical = 10.dp)
                    ) {
                        Text(
                            text = "₹$amt",
                            color = if (isSelected) appColors.primary else appColors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Direct UPI Donate Button
        Surface(
            shape = OnboardingCtaShape,
            color = appColors.primary.copy(alpha = 0.16f),
            border = BorderStroke(0.75.dp, appColors.primary.copy(alpha = 0.30f)),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .clip(OnboardingCtaShape)
                .clickable(onClick = onDonateViaUpi)
                .testTag("onboarding_donate_upi_btn")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "Open UPI App",
                    tint = appColors.primary,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (selectedAmount != null) {
                        "Donate ₹$selectedAmount via UPI"
                    } else {
                        "Donate via UPI ($creatorUpiId)"
                    },
                    color = appColors.primary,
                    fontFamily = ObsidianTheme.displayFont,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }
    }
}
