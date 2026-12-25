package com.sahruday.dhruv.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import com.sahruday.dhruv.alarm.AlarmEngine
import com.sahruday.dhruv.data.DhruvDatabase
import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.notify.Notifier
import com.sahruday.dhruv.time.TimeEngine
import com.sahruday.dhruv.time.ZoneLabels
import com.sahruday.dhruv.ui.components.GoldPill
import com.sahruday.dhruv.ui.components.InfoChip
import com.sahruday.dhruv.ui.components.OutlinePill
import com.sahruday.dhruv.ui.theme.DhruvColors
import com.sahruday.dhruv.ui.theme.DhruvTheme
import com.sahruday.dhruv.ui.theme.Inter
import com.sahruday.dhruv.ui.theme.SpaceGrotesk
import com.sahruday.dhruv.ui.theme.rememberReducedMotion
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** What the alarm screen shows. */
data class AlarmUiState(
    val loaded: Boolean = false,
    val active: Boolean = false,
    val ringing: Boolean = false,
    val title: String = "",
    /** "Dhruv reminder · Sunday" */
    val header: String = "",
    /** "9:00" */
    val time: String = "",
    /** "PM · IST · Asia/Kolkata" */
    val zoneLine: String = "",
    /** "Fixed to 9:00 PM IST in Kolkata", for a fixed task in another zone. */
    val anchorLine: String? = null,
    val escalationMinutes: Int = 0,
    val preview: Boolean = false,
) {
    companion object {
        val Sample = AlarmUiState(
            loaded = true, active = true, ringing = true, title = "Call Mom", header = "Dhruv reminder · Sunday",
            time = "9:00", zoneLine = "PM · IST · Asia/Kolkata", escalationMinutes = 10, preview = true,
        )

        fun of(task: Task, zone: ZoneId, is24h: Boolean): AlarmUiState {
            val due = TimeEngine.dueInstant(task, zone)
            val local = due.atZone(zone)
            val anchor = TimeEngine.zoneOrNull(task.anchorTz)
            val elsewhere = task.tzPolicy == com.sahruday.dhruv.data.TzPolicy.FIXED_INSTANT &&
                anchor != null && anchor.rules.getOffset(due) != zone.rules.getOffset(due)
            val label = ZoneLabels.label(zone, due)
            return AlarmUiState(
                loaded = true,
                active = task.isActive,
                ringing = task.isRinging,
                title = task.title,
                header = "Dhruv reminder · " + local.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()),
                time = DateTimeFormatter.ofPattern(if (is24h) "HH:mm" else "h:mm").format(local),
                zoneLine = (if (is24h) "" else DateTimeFormatter.ofPattern("a", Locale.ENGLISH).format(local).uppercase() + " · ") + "$label · ${zone.id}",
                anchorLine = if (elsewhere) "Fixed to ${TimeEngine.timeWithLabel(due, anchor!!, is24h)} in ${anchor.id.substringAfterLast('/').replace('_', ' ')}" else null,
                escalationMinutes = task.escalationMinutes,
            )
        }
    }
}

class AlarmViewModel(app: Application) : AndroidViewModel(app) {
    private val taskId = MutableStateFlow(-1L)
    private val preview = MutableStateFlow(false)

    fun show(id: Long, isPreview: Boolean) {
        preview.value = isPreview
        taskId.value = id
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val state: StateFlow<AlarmUiState> = preview.flatMapLatest { isPreview ->
        if (isPreview) flowOf(AlarmUiState.Sample) else taskId.flatMapLatest { id ->
            if (id < 0) flowOf(AlarmUiState(loaded = true))
            else DhruvDatabase.get(app).taskDao().observe(id).map { t ->
                if (t == null) AlarmUiState(loaded = true) else AlarmUiState.of(t, ZoneId.systemDefault(), DateFormat.is24HourFormat(getApplication()))
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AlarmUiState())

    suspend fun done() {
        if (!preview.value) AlarmEngine.markDone(getApplication(), taskId.value)
    }

    suspend fun snooze(minutes: Long) {
        if (!preview.value) AlarmEngine.snooze(getApplication(), taskId.value, minutes)
    }
}

/** Full-screen alarm over the lock screen. Done/Snooze need no unlock (they aren't destructive). */
class AlarmActivity : ComponentActivity() {
    private val vm: AlarmViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dhruv is always dark: light status/navigation bar icons.
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        wakeScreen()
        load(intent)
        setContent {
            DhruvTheme {
                val state by vm.state.collectAsState()
                var sawRinging by remember { mutableStateOf(false) }
                // Close once the alarm is acknowledged anywhere else (notification, the app).
                LaunchedEffect(state) {
                    if (state.preview || !state.loaded) return@LaunchedEffect
                    if (state.ringing) sawRinging = true else if (sawRinging) finish()
                }
                AlarmScreen(
                    state = state,
                    onDone = { act { vm.done() } },
                    onSnooze = { m -> act { vm.snooze(m) } },
                    onClose = ::finish,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        load(intent)
    }

    private fun load(intent: Intent?) {
        vm.show(intent?.getLongExtra(EXTRA_TASK_ID, -1L) ?: -1L, intent?.getBooleanExtra(EXTRA_PREVIEW, false) == true)
    }

    private fun wakeScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun act(block: suspend () -> Unit) {
        lifecycleScope.launch {
            block()
            finish()
        }
    }

    companion object {
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_PREVIEW = "preview"

        fun intent(context: Context, taskId: Long): Intent =
            Intent(context, AlarmActivity::class.java)
                .putExtra(EXTRA_TASK_ID, taskId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

        /** Settings → "Preview alarm screen": sample data, buttons only close it. */
        fun preview(context: Context): Intent =
            Intent(context, AlarmActivity::class.java).putExtra(EXTRA_PREVIEW, true)
    }
}

@Composable
fun AlarmScreen(state: AlarmUiState, onDone: () -> Unit, onSnooze: (Long) -> Unit, onClose: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(DhruvColors.BackgroundDeep)
                drawRect(
                    Brush.radialGradient(
                        0f to DhruvColors.AlarmGlow,
                        0.7f to DhruvColors.Background,
                        1f to DhruvColors.BackgroundDeep,
                        center = Offset(size.width / 2, size.height * 0.42f),
                        radius = size.maxDimension * 0.7f,
                    ),
                )
            },
    ) {
        if (!state.loaded) return@Box
        if (!state.active) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically)) {
                Text("Nothing is ringing.", style = MaterialTheme.typography.headlineSmall, color = DhruvColors.TextPrimary)
                OutlinePill("Close", onClick = onClose)
            }
            return@Box
        }
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(24.dp))
            Text(
                if (state.preview) "${state.header} · preview" else state.header,
                fontFamily = Inter,
                fontSize = 14.sp,
                letterSpacing = 0.5.sp,
                color = DhruvColors.TextSecondary,
            )
            Spacer(Modifier.height(6.dp))
            Text(state.time, fontFamily = SpaceGrotesk, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = 84.sp, lineHeight = 88.sp, color = DhruvColors.TextPrimary)
            Text(state.zoneLine, fontFamily = Inter, fontSize = 15.sp, color = DhruvColors.TextSoft)
            state.anchorLine?.let { Text(it, fontFamily = Inter, fontSize = 13.sp, color = DhruvColors.Gold, modifier = Modifier.padding(top = 4.dp)) }
            Spacer(Modifier.weight(1f))
            PingRings(call = Regex("\\bcall\\b", RegexOption.IGNORE_CASE).containsMatchIn(state.title))
            Spacer(Modifier.height(28.dp))
            Text(state.title, style = MaterialTheme.typography.headlineLarge, color = DhruvColors.TextPrimary, textAlign = TextAlign.Center)
            Spacer(Modifier.weight(1f))
            GoldPill("Done", onClick = if (state.preview) onClose else onDone, modifier = Modifier.fillMaxWidth(), height = 60.dp, textSize = 18, bold = true)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinePill("Snooze 10 min", onClick = { if (state.preview) onClose() else onSnooze(10) }, modifier = Modifier.weight(1f))
                OutlinePill("Snooze 1 hr", onClick = { if (state.preview) onClose() else onSnooze(60) }, modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(16.dp))
            Text(
                if (state.preview) {
                    "Preview: this is how a ringing task looks."
                } else if (state.escalationMinutes > 0) {
                    "Not answered in ${state.escalationMinutes} min? Dhruv rings again."
                } else {
                    "Not answered? It's marked missed, never done."
                },
                fontFamily = Inter,
                fontSize = 12.sp,
                color = DhruvColors.TextMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PingRings(call: Boolean) {
    val reduced = rememberReducedMotion()
    val t = rememberInfiniteTransition(label = "alarmPing")
    Box(Modifier.size(200.dp), contentAlignment = Alignment.Center) {
        repeat(2) { i ->
            val p = if (reduced) 0.35f + 0.3f * i else t.animateFloat(
                0f, 1f, infiniteRepeatable(tween(2000, easing = LinearEasing), initialStartOffset = StartOffset(i * 1000)), label = "ring$i",
            ).value
            Box(
                Modifier
                    .size(110.dp)
                    .scale(1f + 0.8f * p)
                    .alpha(if (reduced) 0.5f - 0.2f * i else 1f - p)
                    .border(2.dp, DhruvColors.Gold.copy(alpha = 0.7f), CircleShape),
            )
        }
        Box(
            Modifier.size(110.dp).background(DhruvColors.Gold.copy(alpha = 0.14f), CircleShape).border(2.dp, DhruvColors.Gold, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (call) Icons.Outlined.Phone else Icons.Outlined.NotificationsActive,
                contentDescription = null,
                tint = DhruvColors.Gold,
                modifier = Modifier.size(44.dp),
            )
        }
    }
}

@Preview(widthDp = 390, heightDp = 844, showBackground = true, backgroundColor = 0xFF070A16)
@Composable
private fun AlarmScreenPreview() {
    DhruvTheme { AlarmScreen(AlarmUiState.Sample.copy(preview = false), {}, {}, {}) }
}
