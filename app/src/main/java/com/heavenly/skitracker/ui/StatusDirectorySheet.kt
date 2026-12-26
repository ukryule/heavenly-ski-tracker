package com.heavenly.skitracker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heavenly.skitracker.data.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusDirectorySheet(
    dataset: ResortDataset,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onSelectAndFocus: (SelectedFeature) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Lifts, 1 = Trails
    var query by remember { mutableStateOf("") }
    var areaFilter by remember { mutableStateOf("All") }
    var statusFilter by remember { mutableStateOf("All") } // All, Open, Groomed, Closed

    // Deduplicate trails by officialName (fallback displayName) for clean directory list
    val uniqueTrails = remember(dataset.trails) {
        dataset.trails
            .groupBy { it.officialName ?: it.displayName }
            .values
            .map { group -> group.firstOrNull { it.officialId != null } ?: group.first() }
            .sortedWith(
                compareByDescending<SkiTrail> { it.isOpen && it.isGroomed }
                    .thenByDescending { it.isOpen }
                    .thenBy { it.difficulty.code }
                    .thenBy { it.officialName ?: it.displayName }
            )
    }

    val openLiftsCount = remember(dataset.lifts) {
        dataset.lifts.count { it.status == LiftStatus.OPEN || it.status == LiftStatus.SCHEDULED }
    }
    val openTrailsCount = remember(uniqueTrails) { uniqueTrails.count { it.isOpen } }
    val groomedTrailsCount = remember(uniqueTrails) { uniqueTrails.count { it.isOpen && it.isGroomed } }

    val filteredLifts = remember(dataset.lifts, query, areaFilter, statusFilter) {
        dataset.lifts.filter { lift ->
            val matchQuery = query.isBlank() ||
                lift.displayName.contains(query, ignoreCase = true) ||
                lift.officialName.contains(query, ignoreCase = true)
            val matchArea = areaFilter == "All" || lift.mountain.equals(areaFilter, ignoreCase = true)
            val matchStatus = when (statusFilter) {
                "Open" -> lift.status == LiftStatus.OPEN || lift.status == LiftStatus.SCHEDULED
                "Closed" -> lift.status == LiftStatus.CLOSED || lift.status == LiftStatus.ON_HOLD
                else -> true
            }
            matchQuery && matchArea && matchStatus
        }.sortedWith(
            compareBy<SkiLift> {
                when (it.status) {
                    LiftStatus.OPEN -> 0
                    LiftStatus.SCHEDULED -> 1
                    LiftStatus.ON_HOLD -> 2
                    LiftStatus.CLOSED -> 3
                    LiftStatus.UNKNOWN -> 4
                }
            }.thenBy { it.officialName }
        )
    }

    val filteredTrails = remember(uniqueTrails, query, areaFilter, statusFilter) {
        uniqueTrails.filter { trail ->
            val name = trail.officialName ?: trail.displayName
            val matchQuery = query.isBlank() || name.contains(query, ignoreCase = true)
            val matchArea = areaFilter == "All" || trail.area.equals(areaFilter, ignoreCase = true)
            val matchStatus = when (statusFilter) {
                "Open" -> trail.isOpen
                "Groomed" -> trail.isOpen && trail.isGroomed
                "Closed" -> !trail.isOpen
                else -> true
            }
            matchQuery && matchArea && matchStatus
        }
    }

    // Dynamically collect mountain areas for the active resort (Heavenly OR Northstar)
    val availableAreas = remember(dataset) {
        val fromTrails = dataset.trails.map { it.area }.filter { it.isNotBlank() }
        val fromLifts = dataset.lifts.map { it.mountain }.filter { it.isNotBlank() }
        listOf("All") + (fromTrails + fromLifts).distinct().sorted()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SkiColors.NavySurface,
        contentColor = SkiColors.SnowWhite,
        dragHandle = { BottomSheetDefaults.DragHandle(color = SkiColors.SlateMuted) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .padding(horizontal = 16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${dataset.resortId.shortName} Terrain & Lift Status",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = SkiColors.SnowWhite
                    )
                    Text(
                        text = "${dataset.lastUpdatedLabel} · $openTrailsCount/${uniqueTrails.size} runs open ($groomedTrailsCount groomed)",
                        fontSize = 12.sp,
                        color = SkiColors.SlateMuted
                    )
                }
                IconButton(onClick = onRefresh, enabled = !isRefreshing) {
                    if (isRefreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh status", tint = SkiColors.StatusGroomed)
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = SkiColors.SlateMuted)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Search bar
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search lifts or runs (e.g. Dipper, Skyline)...", fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Tabs: Lifts vs Trails
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = SkiColors.NavyCard,
                contentColor = SkiColors.SnowWhite,
                modifier = Modifier.clip(RoundedCornerShape(10.dp))
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = {
                        selectedTab = 0
                        if (statusFilter == "Groomed") statusFilter = "All"
                    },
                    text = { Text("Lifts ($openLiftsCount/${dataset.lifts.size})", fontWeight = FontWeight.SemiBold) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Trails ($openTrailsCount/${uniqueTrails.size})", fontWeight = FontWeight.SemiBold) }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Status filter chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val statuses = if (selectedTab == 1) listOf("All", "Open", "Groomed", "Closed") else listOf("All", "Open", "Closed")
                statuses.forEach { st ->
                    FilterChip(
                        selected = statusFilter == st,
                        onClick = { statusFilter = st },
                        label = { Text(if (st == "Groomed") "★ Groomed" else st, fontSize = 12.sp) }
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                availableAreas.forEach { area ->
                    FilterChip(
                        selected = areaFilter == area,
                        onClick = { areaFilter = area },
                        label = { Text(if (area == "All") "All Areas" else area, fontSize = 12.sp) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Results list
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                if (selectedTab == 0) {
                    items(filteredLifts, key = { it.id }) { lift ->
                        LiftRowItem(
                            lift = lift,
                            onClick = {
                                onSelectAndFocus(SelectedFeature.Lift(lift))
                                onDismiss()
                            }
                        )
                    }
                } else {
                    items(filteredTrails, key = { it.id }) { trail ->
                        TrailRowItem(
                            trail = trail,
                            onClick = {
                                onSelectAndFocus(SelectedFeature.Trail(trail))
                                onDismiss()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiftRowItem(lift: SkiLift, onClick: () -> Unit) {
    val statusColor = SkiColors.forLiftStatus(lift.status)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SkiColors.NavyCard)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(12.dp)
                .clip(CircleShape)
                .background(statusColor)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = lift.displayName,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = SkiColors.SnowWhite,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${lift.mountain} · ${lift.type.replaceFirstChar { it.uppercase() }}" +
                    (lift.capacity?.let { " ($it-person)" } ?: ""),
                fontSize = 11.sp,
                color = SkiColors.SlateMuted
            )
        }
        Surface(
            color = statusColor.copy(alpha = 0.2f),
            shape = RoundedCornerShape(8.dp)
        ) {
            val waitText = lift.waitMinutes?.takeIf { it > 0 }?.let { " · ${it}m" } ?: ""
            Text(
                text = "${lift.status.label}$waitText",
                color = statusColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Icon(
            Icons.Default.LocationOn,
            contentDescription = "Locate on map",
            tint = SkiColors.SlateMuted,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun TrailRowItem(trail: SkiTrail, onClick: () -> Unit) {
    val diffColor = SkiColors.forDifficulty(trail.difficulty)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SkiColors.NavyCard)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(diffColor.copy(alpha = 0.25f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = trail.difficulty.symbol,
                color = if (trail.difficulty == TrailDifficulty.BLACK) Color.White else diffColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Black
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = trail.officialName ?: trail.displayName,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (trail.isOpen) SkiColors.SnowWhite else SkiColors.SlateMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${trail.area} · ${trail.difficulty.label}",
                fontSize = 11.sp,
                color = SkiColors.SlateMuted
            )
        }
        if (trail.isOpen && trail.isGroomed) {
            Surface(
                color = SkiColors.StatusGroomed.copy(alpha = 0.22f),
                shape = RoundedCornerShape(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                ) {
                    Icon(
                        Icons.Default.Star,
                        contentDescription = "Groomed",
                        tint = SkiColors.StatusGroomed,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text("Groomed", color = SkiColors.StatusGroomed, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(modifier = Modifier.width(4.dp))
        }
        val statusColor = if (trail.isOpen) SkiColors.StatusOpen else SkiColors.StatusClosed
        Surface(
            color = statusColor.copy(alpha = 0.2f),
            shape = RoundedCornerShape(8.dp)
        ) {
            Text(
                text = if (trail.isOpen) "Open" else "Closed",
                color = statusColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}
