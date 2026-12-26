package com.heavenly.skitracker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heavenly.skitracker.data.ResortId
import com.heavenly.skitracker.data.SkiDayTrack
import com.heavenly.skitracker.service.SkiSessionManager
import java.util.Locale

object TrackPalette {
    val TODAY_GOLD = 0xFFFFA726L
    private val OLD_DAY_COLORS = listOf(
        0xFFFB7185L, // Coral Rose
        0xFF34D399L, // Alpine Mint
        0xFFA78BFAL, // Soft Violet
        0xFF38BDF8L, // Glacier Sky
        0xFFF472B6L  // Sunset Pink
    )

    fun colorForDay(dateIso: String, index: Int): Long {
        if (dateIso == SkiSessionManager.todayDateIso()) return TODAY_GOLD
        return OLD_DAY_COLORS[index % OLD_DAY_COLORS.size]
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TracksAndSettingsSheet(
    activeResort: ResortId,
    detectedNearbyResort: ResortId?,
    savedDays: List<SkiDayTrack>,
    showTracksOnMap: Boolean,
    hiddenTrackKeys: Set<String>,
    allowDemoWhenAway: Boolean,
    voiceEnabled: Boolean,
    isRecording: Boolean,
    onSelectResort: (ResortId) -> Unit,
    onToggleShowTracks: (Boolean) -> Unit,
    onToggleTrackDay: (String, Boolean) -> Unit,
    onShowAllTracks: () -> Unit,
    onShowTodayOnly: () -> Unit,
    onDeleteTrackDay: (String) -> Unit,
    onToggleAllowDemo: (Boolean) -> Unit,
    onToggleVoice: () -> Unit,
    onToggleRecording: () -> Unit,
    onDismiss: () -> Unit
) {
    var pendingDeleteDay by remember { mutableStateOf<SkiDayTrack?>(null) }
    val resortDays = remember(savedDays, activeResort) {
        savedDays.filter { it.resortId == activeResort }
    }
    val otherResortDaysCount = savedDays.size - resortDays.size

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SkiColors.NavySurface,
        contentColor = SkiColors.SnowWhite,
        dragHandle = { BottomSheetDefaults.DragHandle(color = SkiColors.SlateMuted) }
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.84f)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 28.dp)
        ) {
            // Sheet Title
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Resorts, Tracks & Settings",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = SkiColors.SnowWhite
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = SkiColors.SlateMuted)
                    }
                }
            }

            // 1. Resort Switcher (Heavenly / Northstar + Auto-detected badge)
            item {
                SectionHeader("SKI RESORT")
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(SkiColors.NavyDeep)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ResortId.entries.forEach { resort ->
                        val selected = resort == activeResort
                        val isNearby = resort == detectedNearbyResort
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) SkiColors.HeavenlyRed else Color.Transparent)
                                .clickable { onSelectResort(resort) }
                                .padding(vertical = 10.dp, horizontal = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = resort.shortName,
                                    color = if (selected) Color.White else SkiColors.SlateMuted,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                                if (isNearby) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.LocationOn,
                                            contentDescription = null,
                                            tint = if (selected) Color.White else SkiColors.StatusOpen,
                                            modifier = Modifier.size(11.dp)
                                        )
                                        Spacer(modifier = Modifier.width(2.dp))
                                        Text(
                                            text = "Nearby",
                                            color = if (selected) Color.White.copy(alpha = 0.9f) else SkiColors.StatusOpen,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Text(
                    text = "Automatically switches to Heavenly or Northstar when your GPS is near either mountain.",
                    color = SkiColors.SlateMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 5.dp)
                )
            }

            // 2. Options & Demo Mode Toggle
            item {
                SectionHeader("CONTROLS & MODE")
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    color = SkiColors.NavyCard,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                        SettingSwitchRow(
                            title = "Allow Demo Mode (when away)",
                            subtitle = "Turn off to hide Demo controls & banner when not at a resort",
                            checked = allowDemoWhenAway,
                            onCheckedChange = onToggleAllowDemo
                        )
                        HorizontalDivider(color = SkiColors.NavySurface)
                        SettingSwitchRow(
                            title = "Spoken Run Announcements",
                            subtitle = "Speaks run names when transitioning off lifts",
                            checked = voiceEnabled,
                            onCheckedChange = { onToggleVoice() }
                        )
                        HorizontalDivider(color = SkiColors.NavySurface)
                        SettingSwitchRow(
                            title = "Record GPS Tracks",
                            subtitle = "Auto-saves your runs by day & resort in background",
                            checked = isRecording,
                            onCheckedChange = { onToggleRecording() }
                        )
                    }
                }
            }

            // 3. Recorded Tracks (All ON/OFF + Per-Day Visibility)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SectionHeader("MY SKI TRACKS (${activeResort.shortName.uppercase()})")
                    if (resortDays.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmallActionText("All", onShowAllTracks)
                            SmallActionText("Today", onShowTodayOnly)
                            SmallActionText("Hide", { onToggleShowTracks(false) })
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    color = SkiColors.NavyCard,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SettingSwitchRow(
                        title = "Show Tracks on Map",
                        subtitle = if (showTracksOnMap) "Displaying enabled ski days below" else "All recorded tracks hidden",
                        checked = showTracksOnMap,
                        onCheckedChange = onToggleShowTracks,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }

            if (resortDays.isEmpty()) {
                item {
                    Surface(
                        color = SkiColors.NavyDeep,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, SkiColors.NavyCard, RoundedCornerShape(12.dp))
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = "No saved tracks for ${activeResort.shortName} yet",
                                color = SkiColors.SnowWhite,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = "When you ski at ${activeResort.shortName}, each day's GPS track is automatically saved here so you can show or hide individual days.",
                                color = SkiColors.SlateMuted,
                                fontSize = 11.5.sp
                            )
                            if (otherResortDaysCount > 0) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "($otherResortDaysCount saved day${if (otherResortDaysCount == 1) "" else "s"} on the other resort)",
                                    color = SkiColors.StatusGroomed,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            } else {
                itemsIndexed(resortDays, key = { _, d -> d.key }) { idx, day ->
                    val colorLong = TrackPalette.colorForDay(day.dateIso, idx)
                    val isVisible = showTracksOnMap && (day.key !in hiddenTrackKeys)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(SkiColors.NavyCard)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(Color(colorLong))
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = SkiSessionManager.formatDayLabel(day.dateIso),
                                color = if (isVisible) SkiColors.SnowWhite else SkiColors.SlateMuted,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            val dist = String.format(Locale.US, "%.1f mi", day.distanceMiles)
                            Text(
                                text = "${day.verticalDropFt}' vert · $dist · ${day.points.size} pts",
                                color = SkiColors.SlateMuted,
                                fontSize = 11.sp
                            )
                        }
                        Switch(
                            checked = isVisible,
                            onCheckedChange = { checked ->
                                if (checked && !showTracksOnMap) {
                                    onToggleShowTracks(true)
                                }
                                onToggleTrackDay(day.key, checked)
                            }
                        )
                        IconButton(
                            onClick = { pendingDeleteDay = day },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Delete day",
                                tint = SkiColors.SlateMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDeleteDay?.let { day ->
        AlertDialog(
            onDismissRequest = { pendingDeleteDay = null },
            containerColor = SkiColors.NavySurface,
            titleContentColor = SkiColors.SnowWhite,
            textContentColor = SkiColors.SnowWhite,
            title = { Text("Delete ${SkiSessionManager.formatDayLabel(day.dateIso)}?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove this saved ${day.resortId.shortName} track (${day.verticalDropFt}' vert, ${day.points.size} pts)?",
                    color = SkiColors.SlateMuted
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteTrackDay(day.key)
                        pendingDeleteDay = null
                    }
                ) {
                    Text("Delete", color = SkiColors.HeavenlyRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteDay = null }) {
                    Text("Cancel", color = SkiColors.StatusGroomed)
                }
            }
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        color = SkiColors.StatusGroomed,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp
    )
}

@Composable
private fun SmallActionText(label: String, onClick: () -> Unit) {
    Surface(
        color = SkiColors.NavyCard,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            color = SkiColors.StatusGroomed,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = SkiColors.SnowWhite, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = SkiColors.SlateMuted, fontSize = 11.sp)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
