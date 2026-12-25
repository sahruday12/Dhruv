package com.sahruday.dhruv.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.time.TimeEngine
import com.sahruday.dhruv.ui.components.BrandHeader
import com.sahruday.dhruv.ui.components.InfoChip
import com.sahruday.dhruv.ui.components.OutlinePill
import com.sahruday.dhruv.ui.theme.DhruvColors
import com.sahruday.dhruv.ui.theme.Inter
import com.sahruday.dhruv.ui.theme.SpaceGrotesk
import com.sahruday.dhruv.ui.theme.rememberReducedMotion
import java.time.ZoneId

enum class Tab(val label: String, val icon: ImageVector) {
    ASSISTANT("Dhruv", Icons.Outlined.AutoAwesome),
    TODAY("Today", Icons.Outlined.Today),
    CALENDAR("Calendar", Icons.Outlined.CalendarMonth),
    SETTINGS("Settings", Icons.Outlined.Settings),
}

@Composable
fun AppHeader(modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        BrandHeader()
    }
}

/** Today tab. Missed items stay missed until you tap Done: Dhruv never completes them on its own. */
@Composable
fun HomeScreen(
    state: HomeUiState,
    alarmsHealthy: Boolean,
    onFixAlarms: () -> Unit,
    onMic: () -> Unit,
    onOpenTask: (Task) -> Unit,
    onDone: (Task) -> Unit,
    onDelete: (Task) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 170.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Column(Modifier.padding(top = 8.dp, bottom = 6.dp)) {
                    Text(state.date, fontFamily = Inter, fontSize = 13.sp, color = DhruvColors.TextMuted)
                    Spacer(Modifier.height(4.dp))
                    Text(state.greeting, style = MaterialTheme.typography.headlineMedium, color = DhruvColors.TextPrimary)
                    Spacer(Modifier.height(12.dp))
                    InfoChip(state.zoneChip, icon = Icons.Outlined.Public, color = DhruvColors.TextSoft, textSize = 12)
                }
            }
            if (!alarmsHealthy) {
                item {
                    Banner(
                        title = "Alarms may not ring reliably",
                        body = "Some phone settings still need fixing. Tap to open Settings.",
                        color = DhruvColors.Warning,
                        onClick = onFixAlarms,
                    )
                }
            }
            if (state.missed.isNotEmpty()) {
                item { MissedCard(state.missed, onDone) }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.Bottom) {
                    Text("Today", style = MaterialTheme.typography.headlineSmall, color = DhruvColors.TextPrimary)
                    Spacer(Modifier.weight(1f))
                    Text("${state.today.size} pending", fontFamily = Inter, fontSize = 13.sp, color = DhruvColors.TextMuted)
                }
            }
            if (state.today.isEmpty()) {
                item { Text("Nothing else today.", fontFamily = Inter, fontSize = 14.sp, color = DhruvColors.TextMuted) }
            }
            items(state.today, key = { "t${it.task.id}-${it.atUtc}" }) { row ->
                TaskRow(row, onOpen = { onOpenTask(row.task) }, onDone = { onDone(row.task) }, onDelete = { onDelete(row.task) })
            }
            state.upcoming.forEach { group ->
                item(key = "g${group.label}") {
                    Text(group.label, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = DhruvColors.TextMuted, modifier = Modifier.padding(top = 10.dp))
                }
                items(group.rows, key = { "u${it.task.id}-${it.atUtc}" }) { row ->
                    TaskRow(row, onOpen = { onOpenTask(row.task) }, onDone = { onDone(row.task) }, onDelete = { onDelete(row.task) })
                }
            }
        }
        // Fade the list out behind the mic so rows never sit under it.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(170.dp)
                .background(Brush.verticalGradient(listOf(DhruvColors.Background.copy(alpha = 0f), DhruvColors.Background, DhruvColors.Background))),
        )
        MicButton(onMic, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
    }
}

@Composable
fun Banner(title: String, body: String, color: Color, onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(color.copy(alpha = 0.08f))
            .border(1.dp, color.copy(alpha = 0.30f), RoundedCornerShape(16.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Outlined.Warning, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
        Column {
            Text(title, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = color)
            Text(body, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, color = DhruvColors.TextSecondary)
        }
    }
}

@Composable
private fun MissedCard(missed: List<Task>, onDone: (Task) -> Unit) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val is24h = android.text.format.DateFormat.is24HourFormat(context)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(DhruvColors.Red.copy(alpha = 0.08f))
            .border(1.dp, DhruvColors.Red.copy(alpha = 0.30f), RoundedCornerShape(18.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("MISSED", fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, letterSpacing = 1.sp, color = DhruvColors.Red)
        missed.forEach { task ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(task.title, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = DhruvColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        "Was due " + TimeEngine.whenLabel(task, TimeEngine.dueInstant(task, zone), zone, is24h) + " · not done",
                        fontFamily = Inter,
                        fontSize = 12.sp,
                        color = DhruvColors.Red,
                    )
                }
                OutlinePill(
                    "Done",
                    onClick = { onDone(task) },
                    height = 44.dp,
                    color = DhruvColors.Red,
                    borderColor = DhruvColors.Red.copy(alpha = 0.5f),
                    textSize = 14,
                    horizontalPadding = 18.dp,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TaskRow(row: TaskRowUi, onOpen: () -> Unit, onDone: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(if (row.ringing) DhruvColors.SurfaceRaised else DhruvColors.Surface)
                .border(1.dp, if (row.ringing) DhruvColors.Gold.copy(alpha = 0.5f) else DhruvColors.Divider, shape)
                .combinedClickable(onClick = onOpen, onLongClick = { menu = true })
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.width(66.dp)) {
                Text(row.time, fontFamily = SpaceGrotesk, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = DhruvColors.TextPrimary)
                if (row.meridiem.isNotEmpty()) Text(row.meridiem, fontFamily = Inter, fontSize = 11.sp, color = DhruvColors.TextMuted)
            }
            Box(Modifier.width(1.dp).height(36.dp).background(DhruvColors.Divider))
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(row.title, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = DhruvColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(3.dp))
                Text(
                    if (row.follows) "Moves with you · wall clock" else "Fixed instant · stays put on travel",
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    color = if (row.follows) DhruvColors.Blue else DhruvColors.Gold,
                )
                row.detail?.let { Text(it, fontFamily = Inter, fontSize = 12.sp, color = DhruvColors.TextMuted) }
            }
            Icon(
                when {
                    row.snoozed -> Icons.Outlined.Snooze
                    row.ringing -> Icons.Outlined.NotificationsActive
                    else -> Icons.Outlined.NotificationsNone
                },
                contentDescription = when {
                    row.snoozed -> "Snoozed"
                    row.ringing -> "Ringing"
                    else -> "Alarm set"
                },
                tint = if (row.ringing || row.snoozed) DhruvColors.Gold else DhruvColors.TextMuted,
                modifier = Modifier.size(20.dp),
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onOpen() })
            DropdownMenuItem(text = { Text("Mark done") }, onClick = { menu = false; onDone() })
            DropdownMenuItem(text = { Text("Delete (fingerprint)", color = DhruvColors.Red) }, onClick = { menu = false; onDelete() })
        }
    }
}

@Composable
private fun MicButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val reduced = rememberReducedMotion()
    val t = rememberInfiniteTransition(label = "mic")
    val pulse = if (reduced) 0.5f else t.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "micGlow").value
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(84.dp)
                    .scale(1f + 0.12f * pulse)
                    .alpha(0.55f + 0.45f * pulse)
                    .background(Brush.radialGradient(listOf(DhruvColors.Gold.copy(alpha = 0.45f), DhruvColors.Gold.copy(alpha = 0f))), CircleShape),
            )
            Box(
                Modifier.size(68.dp).clip(CircleShape).background(DhruvColors.Gold).clickable(onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Mic, contentDescription = "Speak to Dhruv", tint = DhruvColors.OnGold, modifier = Modifier.size(30.dp))
            }
        }
        Text("Say \"Hey Dhruv\" or tap to speak", fontFamily = Inter, fontSize = 12.sp, color = DhruvColors.TextMuted)
    }
}

@Composable
fun BottomNav(selected: Tab, onSelect: (Tab) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(DhruvColors.NavBar)
            .border(width = 1.dp, color = DhruvColors.Divider, shape = RoundedCornerShape(0.dp))
            .padding(top = 8.dp, bottom = 8.dp),
    ) {
        Tab.entries.forEach { tab ->
            val active = tab == selected
            Column(
                Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(14.dp)).clickable { onSelect(tab) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(tab.icon, contentDescription = null, tint = if (active) DhruvColors.Gold else DhruvColors.TextMuted, modifier = Modifier.size(22.dp))
                Spacer(Modifier.height(4.dp))
                Text(tab.label, fontFamily = Inter, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium, fontSize = 11.sp, color = if (active) DhruvColors.Gold else DhruvColors.TextMuted)
            }
        }
    }
}

/** Calendar tab: the next two weeks, from the same real tasks. */
@Composable
fun CalendarScreen(state: HomeUiState, onOpenTask: (Task) -> Unit, onDone: (Task) -> Unit, onDelete: (Task) -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { Text("Next two weeks", style = MaterialTheme.typography.headlineMedium, color = DhruvColors.TextPrimary, modifier = Modifier.padding(top = 8.dp)) }
        if (state.calendar.isEmpty()) item { Text("Nothing scheduled.", fontFamily = Inter, fontSize = 14.sp, color = DhruvColors.TextMuted) }
        state.calendar.forEach { group ->
            item(key = "c${group.label}") {
                Text(group.label, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = DhruvColors.TextMuted, modifier = Modifier.padding(top = 10.dp))
            }
            items(group.rows, key = { "c${it.task.id}-${it.atUtc}" }) { row ->
                TaskRow(row, onOpen = { onOpenTask(row.task) }, onDone = { onDone(row.task) }, onDelete = { onDelete(row.task) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TabScaffold(tab: Tab, onSelect: (Tab) -> Unit, content: @Composable () -> Unit) {
    val typing = WindowInsets.isImeVisible
    Column(Modifier.fillMaxSize().background(DhruvColors.Background).imePadding()) {
        AppHeader(Modifier.statusBarsPadding())
        Box(Modifier.weight(1f)) { content() }
        // The keyboard needs the room; the tabs come back when it closes.
        if (!typing) Box(Modifier.background(DhruvColors.NavBar).navigationBarsPadding()) { BottomNav(tab, onSelect) }
    }
}
