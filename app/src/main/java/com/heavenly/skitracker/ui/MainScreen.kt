package com.heavenly.skitracker.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heavenly.skitracker.data.*
import java.util.Locale

@Composable
fun MainScreen(
    viewModel: SkiViewModel,
    onRequestLocationPermission: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val showDemoControls = (state.containingResort == null) && state.allowDemoWhenAway

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SkiColors.NavyDeep)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val dataset = state.dataset
        if (state.isLoading || dataset == null) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(color = SkiColors.StatusGroomed)
                Spacer(modifier = Modifier.height(12.dp))
                Text("Loading ${state.activeResort.shortName} Map...", color = SkiColors.SnowWhite)
            }
            return@Box
        }

        // 1. Active Map Canvas (Official Trail Map OR OpenStreetMap Ski Map)
        when (state.mapMode) {
            MapMode.OFFICIAL_MAP -> OfficialTrailMapView(
                dataset = dataset,
                overlayMode = state.overlayMode,
                currentPoint = state.currentPoint,
                isOutsideResort = state.isOutsideActiveResort,
                visibleTracks = state.visibleTracks,
                selectedFeature = state.selectedFeature,
                focusTarget = state.focusTarget,
                isDemoMode = state.isDemoMode,
                onSelectFeature = { viewModel.selectFeature(it, focusOnMap = false) },
                onLongPressUv = { u, v -> viewModel.teleportDemoToUv(u, v) },
                modifier = Modifier.fillMaxSize()
            )
            MapMode.OSM_MAP -> OsmSkiMapView(
                dataset = dataset,
                overlayMode = state.overlayMode,
                tileStyle = state.osmTileStyle,
                currentPoint = state.currentPoint,
                visibleTracks = state.visibleTracks,
                selectedFeature = state.selectedFeature,
                focusTarget = state.focusTarget,
                isDemoMode = state.isDemoMode,
                onSelectFeature = { viewModel.selectFeature(it, focusOnMap = false) },
                onLongPressLatLon = { lat, lon -> viewModel.teleportDemoToLatLon(lat, lon) },
                modifier = Modifier.fillMaxSize()
            )
        }

        // 2. Top Controls Overlay
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TopMapHeaderBar(
                dataset = dataset,
                mapMode = state.mapMode,
                isRefreshing = state.isRefreshingStatus,
                isDemoMode = state.isDemoMode,
                showDemoButton = showDemoControls,
                onSelectMapMode = viewModel::setMapMode,
                onOpenMenu = { viewModel.setShowMenuSheet(true) },
                onRefresh = viewModel::refreshLiveStatus,
                onToggleDemo = viewModel::toggleDemoMode
            )

            // Secondary quick-filter pills row (horizontally scrollable for compact phones)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Quick Resort pill (opens Resort/Tracks/Settings menu!)
                SmallOverlayChip(
                    icon = Icons.Default.Landscape,
                    label = "${state.activeResort.shortName} ▾",
                    tint = SkiColors.HeavenlyRed,
                    onClick = { viewModel.setShowMenuSheet(true) }
                )
                SmallOverlayChip(
                    icon = Icons.Default.Layers,
                    label = state.overlayMode.label,
                    onClick = viewModel::cycleOverlayMode
                )
                if (state.mapMode == MapMode.OSM_MAP) {
                    SmallOverlayChip(
                        icon = Icons.Default.Terrain,
                        label = state.osmTileStyle.label,
                        onClick = viewModel::cycleOsmTileStyle
                    )
                }
                SmallOverlayChip(
                    icon = if (state.voiceAnnouncementsEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                    label = if (state.voiceAnnouncementsEnabled) "Voice" else "Muted",
                    tint = if (state.voiceAnnouncementsEnabled) SkiColors.StatusOpen else SkiColors.SlateMuted,
                    onClick = viewModel::toggleVoiceAnnouncements
                )
                SmallOverlayChip(
                    icon = Icons.Default.Info,
                    label = "Legend",
                    onClick = { viewModel.setShowLegendDialog(true) }
                )
                if (state.isDemoMode) {
                    Surface(
                        color = SkiColors.TrackGold.copy(alpha = 0.92f),
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.clickable { viewModel.toggleDemoPlayPause() }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Icon(
                                if (state.isDemoPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = "Demo playback",
                                tint = SkiColors.NavyDeep,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = if (state.isDemoPlaying) "Demo Skiing" else "Paused · Long-press map",
                                color = SkiColors.NavyDeep,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Spoken run announcement banner
            AnimatedVisibility(visible = state.lastAnnouncementBanner != null) {
                state.lastAnnouncementBanner?.let { spoken ->
                    Surface(
                        color = SkiColors.NavySurface.copy(alpha = 0.96f),
                        shape = RoundedCornerShape(14.dp),
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.5.dp, SkiColors.StatusGroomed, RoundedCornerShape(14.dp))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = null,
                                tint = SkiColors.StatusGroomed,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = spoken,
                                color = SkiColors.SnowWhite,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Helpful banner when permission missing OR away from resort (respecting Demo preference!)
            if (!state.isDemoMode && (!state.hasLocationPermission || (state.isOutsideActiveResort && showDemoControls))) {
                Surface(
                    color = SkiColors.NavySurface.copy(alpha = 0.92f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, SkiColors.StatusGroomed.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.MyLocation,
                            contentDescription = null,
                            tint = SkiColors.StatusGroomed,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (!state.hasLocationPermission) {
                                "Enable GPS to track your runs and auto-detect Heavenly or Northstar."
                            } else {
                                "Away from ${state.activeResort.shortName} — try Demo or disable Demo in Menu."
                            },
                            color = SkiColors.SnowWhite,
                            fontSize = 11.5.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                if (!state.hasLocationPermission) onRequestLocationPermission()
                                else viewModel.toggleDemoMode()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text(
                                if (!state.hasLocationPermission) "Enable" else "Try Demo",
                                color = SkiColors.StatusGroomed,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            if (state.statusError != null) {
                Surface(
                    color = SkiColors.StatusClosed.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = state.statusError ?: "",
                        color = Color.White,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // 3. Right-side Floating Action Stack (Status List, Tracks/Menu, Center on Me, Record)
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.End
        ) {
            SmallFloatingActionButton(
                onClick = { viewModel.setShowStatusSheet(true) },
                containerColor = SkiColors.NavySurface.copy(alpha = 0.95f),
                contentColor = SkiColors.SnowWhite
            ) {
                Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Lifts & Trails Status")
            }

            SmallFloatingActionButton(
                onClick = { viewModel.setShowMenuSheet(true) },
                containerColor = if (state.showTracksOnMap && state.visibleTracks.isNotEmpty()) {
                    SkiColors.NavyCard
                } else {
                    SkiColors.NavySurface.copy(alpha = 0.95f)
                },
                contentColor = SkiColors.StatusGroomed
            ) {
                Icon(Icons.Default.Tune, contentDescription = "Resorts, Tracks & Settings")
            }

            SmallFloatingActionButton(
                onClick = {
                    if (!state.hasLocationPermission && !state.isDemoMode) {
                        onRequestLocationPermission()
                    } else {
                        viewModel.centerOnUser()
                    }
                },
                containerColor = if (state.followUser) SkiColors.GpsBlue else SkiColors.NavySurface.copy(alpha = 0.95f),
                contentColor = Color.White
            ) {
                Icon(Icons.Default.MyLocation, contentDescription = "Center on me")
            }

            SmallFloatingActionButton(
                onClick = { viewModel.toggleRecording() },
                containerColor = if (state.stats.isRecording) SkiColors.HeavenlyRed else SkiColors.NavySurface.copy(alpha = 0.95f),
                contentColor = Color.White
            ) {
                Icon(
                    if (state.stats.isRecording) Icons.Default.Pause else Icons.Default.FiberManualRecord,
                    contentDescription = if (state.stats.isRecording) "Pause track recording" else "Start track recording"
                )
            }
        }

        // 4. Bottom Stack: Selected Run/Lift Card + Live Ski Telemetry Bar
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnimatedVisibility(visible = state.selectedFeature != null) {
                state.selectedFeature?.let { feature ->
                    SelectedFeatureCard(
                        feature = feature,
                        onZoom = { viewModel.selectFeature(feature, focusOnMap = true) },
                        onDismiss = { viewModel.selectFeature(null) }
                    )
                }
            }

            LiveTelemetryBar(
                dataset = dataset,
                nearest = state.nearestContext,
                stats = state.stats,
                hasFix = state.currentPoint != null && !state.isOutsideActiveResort,
                onOpenDirectory = { viewModel.setShowStatusSheet(true) }
            )
        }
    }

    // Terrain & Lift Directory Sheet
    if (state.showStatusSheet && state.dataset != null) {
        StatusDirectorySheet(
            dataset = state.dataset!!,
            isRefreshing = state.isRefreshingStatus,
            onRefresh = viewModel::refreshLiveStatus,
            onSelectAndFocus = { viewModel.selectFeature(it, focusOnMap = true) },
            onDismiss = { viewModel.setShowStatusSheet(false) }
        )
    }

    // Resorts, Per-Day Tracks & Settings Menu Sheet
    if (state.showMenuSheet) {
        TracksAndSettingsSheet(
            activeResort = state.activeResort,
            detectedNearbyResort = state.detectedNearbyResort,
            savedDays = state.savedDays,
            showTracksOnMap = state.showTracksOnMap,
            hiddenTrackKeys = state.hiddenTrackKeys,
            allowDemoWhenAway = state.allowDemoWhenAway,
            voiceEnabled = state.voiceAnnouncementsEnabled,
            isRecording = state.stats.isRecording,
            onSelectResort = viewModel::selectResort,
            onToggleShowTracks = viewModel::setShowTracksOnMap,
            onToggleTrackDay = viewModel::setTrackDayVisible,
            onShowAllTracks = viewModel::showAllTrackDays,
            onShowTodayOnly = viewModel::showOnlyTodayTracks,
            onDeleteTrackDay = viewModel::deleteTrackDay,
            onToggleAllowDemo = viewModel::setAllowDemoWhenAway,
            onToggleVoice = viewModel::toggleVoiceAnnouncements,
            onToggleRecording = viewModel::toggleRecording,
            onDismiss = { viewModel.setShowMenuSheet(false) }
        )
    }

    // Legend Dialog
    if (state.showLegendDialog) {
        LegendDialog(
            resortName = state.activeResort.shortName,
            onDismiss = { viewModel.setShowLegendDialog(false) }
        )
    }
}

@Composable
private fun TopMapHeaderBar(
    dataset: ResortDataset,
    mapMode: MapMode,
    isRefreshing: Boolean,
    isDemoMode: Boolean,
    showDemoButton: Boolean,
    onSelectMapMode: (MapMode) -> Unit,
    onOpenMenu: () -> Unit,
    onRefresh: () -> Unit,
    onToggleDemo: () -> Unit
) {
    Surface(
        color = SkiColors.NavySurface.copy(alpha = 0.95f),
        shape = RoundedCornerShape(16.dp),
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Menu / Tracks / Resort Switcher button
                IconButton(
                    onClick = onOpenMenu,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        Icons.Default.Menu,
                        contentDescription = "Menu: Resorts, Tracks & Settings",
                        tint = SkiColors.SnowWhite,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // Map Mode Segmented Switcher
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SkiColors.NavyDeep)
                        .padding(3.dp)
                ) {
                    MapMode.entries.forEach { mode ->
                        val active = mapMode == mode
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) SkiColors.HeavenlyRed else Color.Transparent)
                                .clickable { onSelectMapMode(mode) }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = mode.label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (active) Color.White else SkiColors.SlateMuted,
                                maxLines = 1
                            )
                        }
                    }
                }

                // Demo Ski Simulator toggle (hidden when on mountain OR disabled in Menu)
                if (showDemoButton) {
                    Surface(
                        color = if (isDemoMode) SkiColors.TrackGold else SkiColors.NavyCard,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.clickable(onClick = onToggleDemo)
                    ) {
                        Text(
                            text = if (isDemoMode) "Exit Demo" else "Demo",
                            color = if (isDemoMode) SkiColors.NavyDeep else SkiColors.SnowWhite,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }

                // Refresh live resort status
                IconButton(
                    onClick = onRefresh,
                    enabled = !isRefreshing,
                    modifier = Modifier.size(34.dp)
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = SkiColors.StatusGroomed
                        )
                    } else {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Refresh live status",
                            tint = SkiColors.StatusGroomed,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(5.dp))

            // Compact live status counts bar
            val openLifts = dataset.lifts.count { it.status == LiftStatus.OPEN }
            val schedLifts = dataset.lifts.count { it.status == LiftStatus.SCHEDULED }
            val uniqueTrails = dataset.trails.distinctBy { it.officialName ?: it.displayName }
            val openTrails = uniqueTrails.count { it.isOpen }
            val groomedTrails = uniqueTrails.count { it.isOpen && it.isGroomed }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusDotText(SkiColors.StatusOpen, "$openTrails/${uniqueTrails.size} Runs")
                    StatusDotText(SkiColors.StatusGroomed, "★ $groomedTrails Groomed")
                    val liftLabel = if (openLifts > 0) "$openLifts/${dataset.lifts.size} Lifts" else "$schedLifts Sched"
                    StatusDotText(if (openLifts > 0) SkiColors.StatusOpen else SkiColors.StatusScheduled, liftLabel)
                }
                Text(
                    text = dataset.lastUpdatedLabel,
                    color = SkiColors.SlateMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun StatusDotText(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(text, color = SkiColors.SnowWhite, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SmallOverlayChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color = SkiColors.StatusGroomed,
    onClick: () -> Unit
) {
    Surface(
        color = SkiColors.NavySurface.copy(alpha = 0.92f),
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 3.dp,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(5.dp))
            Text(label, color = SkiColors.SnowWhite, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun SelectedFeatureCard(
    feature: SelectedFeature,
    onZoom: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        color = SkiColors.NavySurface.copy(alpha = 0.97f),
        shape = RoundedCornerShape(16.dp),
        shadowElevation = 8.dp,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, SkiColors.HighlightGold.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when (feature) {
                is SelectedFeature.Lift -> {
                    val lift = feature.lift
                    val sc = SkiColors.forLiftStatus(lift.status)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${lift.displayName} (Lift)",
                            color = SkiColors.SnowWhite,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${lift.mountain} · ${lift.type.replaceFirstChar { it.uppercase() }}" +
                                (lift.capacity?.let { " · $it-person" } ?: ""),
                            color = SkiColors.SlateMuted,
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BadgePill(lift.status.label, sc)
                            lift.waitMinutes?.let { w ->
                                if (w > 0) BadgePill("${w} min wait", SkiColors.StatusScheduled)
                            }
                            if (!lift.openTime.isNullOrBlank() && !lift.closeTime.isNullOrBlank()) {
                                BadgePill("${lift.openTime}–${lift.closeTime}", SkiColors.SlateMuted)
                            }
                        }
                    }
                }
                is SelectedFeature.Trail -> {
                    val trail = feature.trail
                    val dc = SkiColors.forDifficulty(trail.difficulty)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = trail.officialName ?: trail.displayName,
                            color = SkiColors.SnowWhite,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${trail.area} · ${trail.difficulty.symbol} ${trail.difficulty.label}",
                            color = SkiColors.SlateMuted,
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BadgePill(
                                if (trail.isOpen) "OPEN" else "CLOSED",
                                if (trail.isOpen) SkiColors.StatusOpen else SkiColors.StatusClosed
                            )
                            if (trail.isOpen && trail.isGroomed) {
                                BadgePill("★ GROOMED", SkiColors.StatusGroomed)
                            } else if (trail.isOpen) {
                                BadgePill("Ungroomed", SkiColors.SlateMuted)
                            }
                            BadgePill(trail.difficulty.label, if (trail.difficulty == TrailDifficulty.BLACK) Color.White else dc)
                        }
                    }
                }
            }
            IconButton(onClick = onZoom) {
                Icon(Icons.Default.ZoomIn, contentDescription = "Zoom to feature", tint = SkiColors.StatusGroomed)
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = SkiColors.SlateMuted)
            }
        }
    }
}

@Composable
private fun BadgePill(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.22f),
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun LiveTelemetryBar(
    dataset: ResortDataset,
    nearest: NearestContext?,
    stats: SessionStats,
    hasFix: Boolean,
    onOpenDirectory: () -> Unit
) {
    Surface(
        color = SkiColors.NavySurface.copy(alpha = 0.96f),
        shape = RoundedCornerShape(16.dp),
        shadowElevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDirectory)
    ) {
        if (hasFix) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = nearest?.let {
                                val prefix = when {
                                    it.isLift && it.statusText.startsWith("Riding") -> "Riding: "
                                    it.isLift -> "Near Lift: "
                                    else -> "On Run: "
                                }
                                prefix + it.label
                            } ?: "On ${dataset.resortId.displayName}",
                            color = SkiColors.SnowWhite,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (nearest != null) {
                            Text(
                                text = nearest.statusText,
                                color = when {
                                    nearest.isGroomed -> SkiColors.StatusGroomed
                                    nearest.isOpen -> SkiColors.StatusOpen
                                    else -> SkiColors.StatusClosed
                                },
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatMini("ELEV", "${stats.currentElevFt}'")
                        StatMini("SPEED", "${stats.currentSpeedMph.toInt()} mph")
                        if (stats.isRecording || stats.verticalDropFt > 0) {
                            StatMini(if (stats.isRecording) "● VERT" else "VERT", "${stats.verticalDropFt}'")
                            if (stats.distanceMiles >= 0.1) {
                                StatMini("DIST", String.format(Locale.US, "%.1f mi", stats.distanceMiles))
                            }
                        }
                    }
                }
            }
        } else {
            val uniqueRuns = dataset.trails.distinctBy { it.officialName ?: it.displayName }.size
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${dataset.resortId.displayName} · Tap any lift or run",
                        color = SkiColors.SnowWhite,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Tap here to search all ${dataset.lifts.size} lifts & $uniqueRuns runs",
                        color = SkiColors.SlateMuted,
                        fontSize = 11.sp
                    )
                }
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Open directory", tint = SkiColors.StatusGroomed)
            }
        }
    }
}

@Composable
private fun StatMini(label: String, value: String) {
    Column(horizontalAlignment = Alignment.End) {
        Text(label, color = SkiColors.SlateMuted, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
        Text(value, color = SkiColors.SnowWhite, fontSize = 13.5.sp, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
private fun LegendDialog(resortName: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SkiColors.NavySurface,
        titleContentColor = SkiColors.SnowWhite,
        textContentColor = SkiColors.SnowWhite,
        title = { Text("$resortName Legend", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LegendItem(SkiColors.StatusGroomed, "★ Open & Groomed", "Bright cyan corduroy glow + ★ badge")
                LegendItem(SkiColors.DiffGreen, "● Open — Easier (Green)", "Solid green line with white outline")
                LegendItem(SkiColors.DiffBlue, "■ Open — More Difficult (Blue)", "Solid blue line with white outline")
                LegendItem(Color.White, "◆ Open — Most Difficult / Expert", "Solid dark/purple line with outline")
                LegendItem(SkiColors.StatusClosed, "✕ Closed Run", "Dashed translucent red line")
                HorizontalDivider(color = SkiColors.NavyCard)
                LegendItem(SkiColors.StatusOpen, "Lift Open", "Solid emerald lift line + wait time")
                LegendItem(SkiColors.StatusScheduled, "Lift Scheduled / Hold", "Amber / orange lift line")
                LegendItem(SkiColors.StatusClosed, "Lift Closed", "Dashed red lift line")
                HorizontalDivider(color = SkiColors.NavyCard)
                LegendItem(SkiColors.GpsBlue, "Your Live GPS Location", "Warped onto the official trail map via Thin-Plate Spline")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Got it", color = SkiColors.StatusGroomed, fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
private fun LegendItem(color: Color, title: String, subtitle: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = SkiColors.SnowWhite)
            Text(subtitle, fontSize = 11.sp, color = SkiColors.SlateMuted)
        }
    }
}
