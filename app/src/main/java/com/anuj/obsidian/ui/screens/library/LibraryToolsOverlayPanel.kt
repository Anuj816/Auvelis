package com.anuj.obsidian.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.anuj.obsidian.ui.ObsidianViewModel
import com.anuj.obsidian.ui.animation.ObsidianMotion
import com.anuj.obsidian.ui.animation.safePerform
import com.anuj.obsidian.ui.theme.AppThemePalette
import com.anuj.obsidian.ui.theme.obsidianMaterialSurface

private val LibraryActionButtonShape = RoundedCornerShape(14.dp)
private val LibrarySubFilterChipShape = RoundedCornerShape(20.dp)
private val ToolsOverlayPanelShape = RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp)

@Composable
internal fun BoxScope.LibraryToolsOverlayPanel(
    viewModel: ObsidianViewModel,
    appColors: AppThemePalette,
    overlayState: LibraryControlsOverlayState,
    isReducedMotion: Boolean,
    isExtracting: Boolean,
    activeFilterCount: Int,
    selectedCategory: LibraryCategory,
    selectedFolderFilter: String?,
    quickFilter: String,
    quickFilterOptions: List<Pair<String, String>>,
    totalTracksCount: Int,
    detectedFolders: List<Pair<String, Int>>,
    onManageFolders: () -> Unit,
    onOpenFolderExplorer: () -> Unit,
    onOpenDjStudio: () -> Unit,
    onOpenFolderTreeSheet: () -> Unit,
    onOpenRewindSheet: () -> Unit,
    onOpenLibraryDoctorSheet: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val folderDetails by viewModel.detectedLibraryFolderDetails.collectAsStateWithLifecycle()
    val hiddenFoldersCount = remember(folderDetails) { folderDetails.count { it.isHidden } }

    AnimatedVisibility(
        visible = overlayState.isExpanded,
        enter = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeIn else fadeIn(tween(180)),
        exit = if (isReducedMotion) ObsidianMotion.Sheets.ReducedFadeOut else fadeOut(tween(140)),
        modifier = Modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.46f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    overlayState.collapse()
                }
                .testTag("library_controls_overlay_scrim")
        )
    }

    AnimatedVisibility(
        visible = overlayState.isExpanded,
        enter = if (isReducedMotion) {
            ObsidianMotion.Sheets.ReducedFadeIn
        } else {
            fadeIn(ObsidianMotion.Player.FadeEnterSpring) + expandVertically(
                expandFrom = Alignment.Top,
                animationSpec = ObsidianMotion.Component.ExpandVerticalSpring
            )
        },
        exit = if (isReducedMotion) {
            ObsidianMotion.Sheets.ReducedFadeOut
        } else {
            fadeOut(ObsidianMotion.Player.FadeExitSpring) + shrinkVertically(
                shrinkTowards = Alignment.Top,
                animationSpec = ObsidianMotion.Component.ShrinkVerticalSpring
            )
        },
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .widthIn(max = 680.dp)
    ) {
        val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
        val canSpinRescan = isExtracting &&
            !isReducedMotion &&
            lifecycleState.isAtLeast(Lifecycle.State.STARTED)
        val rescanSpinAngleState = if (canSpinRescan) {
            rememberInfiniteTransition(label = "lib_rescan_spin").animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = ObsidianMotion.Continuous.SlowSpinSpec,
                label = "lib_rescan_deg"
            )
        } else {
            null
        }

        Surface(
            shape = ToolsOverlayPanelShape,
            color = appColors.surfaceElevated,
            tonalElevation = 6.dp,
            shadowElevation = 0.dp,
            border = BorderStroke(1.dp, appColors.primary.copy(alpha = 0.24f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .swipeUpToCollapseOverlay(onCollapse = { overlayState.collapse() })
                .testTag("library_collapsible_header")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "LIBRARY TOOLS & FILTERS",
                        color = appColors.textMuted,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 1.sp
                    )
                    if (activeFilterCount > 0 || hiddenFoldersCount > 0) {
                        TextButton(
                            onClick = {
                                haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                viewModel.setLibraryFolderFilter(null)
                                viewModel.setLibraryQuickFilter("ALL")
                                if (hiddenFoldersCount > 0) {
                                    viewModel.showAllHiddenFolders()
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 32.dp)
                                .testTag("library_reset_filters_btn")
                        ) {
                            Text(
                                text = if (hiddenFoldersCount > 0 && activeFilterCount == 0) "Show All Folders" else "Reset Filters",
                                color = appColors.primary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = {
                            overlayState.collapse()
                            onManageFolders()
                        },
                        shape = LibraryActionButtonShape,
                        color = Color.Transparent,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 96.dp, minHeight = 48.dp)
                            .height(48.dp)
                            .obsidianMaterialSurface(
                                shape = LibraryActionButtonShape,
                                containerColor = appColors.surfaceCard,
                                elevated = true
                            )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = "Choose Folders",
                                tint = appColors.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Folders",
                                color = appColors.textPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            overlayState.collapse()
                            onOpenFolderExplorer()
                        },
                        shape = LibraryActionButtonShape,
                        color = Color.Transparent,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 104.dp, minHeight = 48.dp)
                            .height(48.dp)
                            .obsidianMaterialSurface(
                                shape = LibraryActionButtonShape,
                                containerColor = appColors.surfaceCard
                            )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = null,
                                tint = appColors.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Explorer",
                                color = appColors.textPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            haptic.safePerform(HapticFeedbackType.TextHandleMove)
                            overlayState.collapse()
                            Toast.makeText(context, "Rescanning local library...", Toast.LENGTH_SHORT).show()
                            viewModel.rescanLibrary(context) { count ->
                                Toast.makeText(context, "Scan complete: $count tracks found", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = LibraryActionButtonShape,
                        color = Color.Transparent,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .size(48.dp)
                            .obsidianMaterialSurface(
                                shape = LibraryActionButtonShape,
                                containerColor = appColors.surfaceCard
                            )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Rescan Library",
                                tint = appColors.primary,
                                modifier = Modifier
                                    .size(19.dp)
                                    .graphicsLayer { rotationZ = rescanSpinAngleState?.value ?: 0f }
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            overlayState.collapse()
                            onOpenDjStudio()
                        },
                        shape = LibraryActionButtonShape,
                        color = Color.Transparent,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 68.dp, minHeight = 48.dp)
                            .height(48.dp)
                            .obsidianMaterialSurface(
                                shape = LibraryActionButtonShape,
                                containerColor = appColors.surfaceCard,
                                elevated = true,
                                accentTint = appColors.secondary,
                                accentBlend = 0.06f
                            )
                            .testTag("library_open_dj_studio_btn")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = "Open Pro DJ Studio",
                                tint = appColors.secondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "DJ",
                                color = appColors.textPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Black,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isAllSelected = selectedFolderFilter == null
                    Surface(
                        onClick = { viewModel.setLibraryFolderFilter(null) },
                        shape = LibrarySubFilterChipShape,
                        color = Color.Transparent,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .obsidianMaterialSurface(
                                shape = LibrarySubFilterChipShape,
                                containerColor = if (isAllSelected) appColors.primary else appColors.surfaceCard,
                                elevated = isAllSelected,
                                borderColor = if (isAllSelected) appColors.primary else null
                            )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "All ($totalTracksCount)",
                                color = if (isAllSelected) appColors.onPrimary else appColors.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = if (isAllSelected) FontWeight.Bold else FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            overlayState.collapse()
                            onOpenFolderTreeSheet()
                        },
                        shape = LibrarySubFilterChipShape,
                        color = Color.Transparent,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .obsidianMaterialSurface(
                                shape = LibrarySubFilterChipShape,
                                containerColor = appColors.surfaceCard
                            )
                            .testTag("library_folder_tree_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = "Folder Tree Browser",
                                tint = appColors.primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "Folder Tree (${detectedFolders.size})",
                                color = appColors.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            overlayState.collapse()
                            onOpenRewindSheet()
                        },
                        shape = LibrarySubFilterChipShape,
                        color = Color.Transparent,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .obsidianMaterialSurface(
                                shape = LibrarySubFilterChipShape,
                                containerColor = appColors.surfaceCard
                            )
                            .testTag("library_rewind_analytics_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = "Auvelis Wrapped Analytics",
                                tint = appColors.primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "Auvelis Wrapped",
                                color = appColors.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            overlayState.collapse()
                            onOpenLibraryDoctorSheet()
                        },
                        shape = LibrarySubFilterChipShape,
                        color = Color.Transparent,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .obsidianMaterialSurface(
                                shape = LibrarySubFilterChipShape,
                                containerColor = appColors.surfaceCard
                            )
                            .testTag("library_integrity_doctor_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.MusicNote,
                                contentDescription = "Library Integrity Doctor & Duplicate Finder",
                                tint = appColors.secondary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "Library Doctor",
                                color = appColors.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    detectedFolders.forEach { (folderName, trackCount) ->
                        val isSelected = selectedFolderFilter == folderName
                        Surface(
                            onClick = {
                                viewModel.setLibraryFolderFilter(if (isSelected) null else folderName)
                            },
                            shape = LibrarySubFilterChipShape,
                            color = Color.Transparent,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .obsidianMaterialSurface(
                                    shape = LibrarySubFilterChipShape,
                                    containerColor = if (isSelected) appColors.primary else appColors.surfaceCard,
                                    elevated = isSelected,
                                    borderColor = if (isSelected) appColors.primary else null
                                )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Folder,
                                    contentDescription = null,
                                    tint = if (isSelected) appColors.onPrimary else Color(0xFFFFB300),
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "$folderName ($trackCount)",
                                    color = if (isSelected) appColors.onPrimary else appColors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                if (folderDetails.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (hiddenFoldersCount > 0) "SHOW/HIDE (${hiddenFoldersCount} hidden)" else "SHOW/HIDE:",
                            color = appColors.textMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.8.sp
                        )
                        folderDetails.forEach { folder ->
                            val isVisible = !folder.isHidden
                            FilterChip(
                                selected = isVisible,
                                onClick = {
                                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                    viewModel.toggleFolderVisibility(folder.identifier)
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (isVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                        contentDescription = if (isVisible) "Hide ${folder.displayName}" else "Show ${folder.displayName}",
                                        modifier = Modifier.size(14.dp)
                                    )
                                },
                                label = {
                                    Text(
                                        text = "${folder.displayName} (${folder.trackCount})",
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isVisible) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = appColors.primary.copy(alpha = 0.16f),
                                    selectedLabelColor = appColors.textPrimary,
                                    selectedLeadingIconColor = appColors.primary,
                                    containerColor = appColors.surfaceCard,
                                    labelColor = appColors.textMuted,
                                    iconColor = appColors.textMuted
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = isVisible,
                                    borderColor = appColors.surfaceBorder.copy(alpha = 0.55f),
                                    selectedBorderColor = appColors.primary.copy(alpha = 0.45f)
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("library_toggle_folder_visibility_${folder.displayName}")
                            )
                        }
                    }
                }

                if (selectedCategory == LibraryCategory.SONGS) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        quickFilterOptions.forEach { (key, label) ->
                            val selected = quickFilter == key
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    haptic.safePerform(HapticFeedbackType.TextHandleMove)
                                    viewModel.setLibraryQuickFilter(if (selected && key != "ALL") "ALL" else key)
                                },
                                label = {
                                    Text(
                                        text = label,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = appColors.primary,
                                    selectedLabelColor = appColors.onPrimary,
                                    containerColor = appColors.surfaceCard,
                                    labelColor = appColors.textPrimary
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = appColors.surfaceBorder.copy(alpha = 0.7f),
                                    selectedBorderColor = appColors.primary
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("library_quick_filter_${key.lowercase()}")
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 2.dp)
                        .size(width = 38.dp, height = 4.dp)
                        .graphicsLayer {
                            shape = CircleShape
                            clip = true
                        }
                        .background(appColors.textMuted.copy(alpha = 0.4f), CircleShape)
                )
            }
        }
    }
}
