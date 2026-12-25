package com.sahruday.dhruv.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.sahruday.dhruv.agent.Approval
import com.sahruday.dhruv.agent.ConfirmCard
import com.sahruday.dhruv.security.BiometricGate
import com.sahruday.dhruv.ui.components.GoldPill
import com.sahruday.dhruv.ui.components.OutlinePill
import com.sahruday.dhruv.ui.theme.DhruvColors
import com.sahruday.dhruv.ui.theme.Inter
import com.sahruday.dhruv.ui.theme.rememberReducedMotion
import com.sahruday.dhruv.voice.VoiceMath
import com.sahruday.dhruv.voice.VoiceProfile
import java.util.Locale

private val WaveHeights = listOf(14, 26, 38, 22, 34, 18, 30, 24, 12)
private val Suggestions = listOf(
    "What's on today?",
    "Remind me to drink water at 5 PM",
    "What's the weather tomorrow?",
    "Set a timer for 10 minutes",
)

/** The assistant: speak or type, watch what Dhruv does, confirm calls and messages. */
@Composable
fun ChatScreen(vm: ChatViewModel, activity: FragmentActivity) {
    val context = LocalContext.current
    val lines by vm.lines.collectAsState()
    val streaming by vm.streaming.collectAsState()
    val phase by vm.phase.collectAsState()
    val prompt by vm.prompt.collectAsState()
    val list = rememberLazyListState()
    val voiceEnrolled = remember { VoiceProfile.load(context) != null }
    val approval = prompt as? ChatPrompt.Approve

    val rows = lines.size + (if (streaming.isNotBlank()) 1 else 0) + (if (approval != null || phase != ChatPhase.Idle) 1 else 0)
    // The approval card replaces the status row, so the row count alone doesn't notice it.
    LaunchedEffect(rows, streaming.length / 40, approval) {
        if (rows > 0) list.animateScrollToItem(rows - 1)
    }

    Column(Modifier.fillMaxSize()) {
        if (lines.isEmpty() && phase == ChatPhase.Idle) {
            Welcome(Modifier.weight(1f), voiceEnrolled, onPick = vm::send)
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = list,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(lines, key = { it.id }) { Line(it) }
                if (streaming.isNotBlank()) item(key = "stream") { DhruvText(streaming) }
                if (approval != null) {
                    item(key = "approve") { ApprovalCard(approval.card, onAnswer = { ok -> answer(vm, activity, approval.card, ok) }) }
                } else if (phase != ChatPhase.Idle) {
                    item(key = "phase") { PhaseRow(phase) }
                }
            }
        }
        InputBar(phase, hasChat = lines.isNotEmpty(), onSend = vm::send, onMic = vm::listen, onStop = vm::cancel, onNewChat = vm::newChat)
    }
    Prompts(vm, activity, prompt)
}

/** Deletes need the fingerprint, not just a tap. */
private fun answer(vm: ChatViewModel, activity: FragmentActivity, card: ConfirmCard, ok: Boolean) {
    if (!ok || card.approval == Approval.TAP) {
        vm.answerApproval(ok)
        return
    }
    BiometricGate.confirm(
        activity = activity,
        title = card.title,
        onSuccess = { vm.answerApproval(true) },
        onBlocked = { Toast.makeText(activity, it, Toast.LENGTH_LONG).show() },
    )
}

/** Permission dialogs, the fingerprint and the "personal AI" popup. */
@Composable
private fun Prompts(vm: ChatViewModel, activity: FragmentActivity, prompt: ChatPrompt?) {
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        vm.answerPermissions(result.isNotEmpty() && result.values.all { it })
    }
    fun fingerprint(title: String) = BiometricGate.confirm(
        activity = activity,
        title = title,
        onSuccess = { vm.fingerprintPassed() },
        onBlocked = { vm.fingerprintFailed(it) },
        onCancel = { vm.fingerprintFailed("Cancelled: Dhruv needs your fingerprint for that.") },
    )
    LaunchedEffect(prompt) {
        when (prompt) {
            is ChatPrompt.Permissions -> permissions.launch(prompt.permissions.toTypedArray())
            is ChatPrompt.Fingerprint -> fingerprint(prompt.reason)
            else -> Unit
        }
    }
    if (prompt == ChatPrompt.Intruder) {
        AlertDialog(
            onDismissRequest = vm::dismissIntruder,
            containerColor = DhruvColors.Surface,
            icon = { Icon(Icons.Outlined.Warning, contentDescription = null, tint = DhruvColors.Red) },
            title = { Text("Personal AI") },
            text = { Text("It's a personal AI. Please don't try to interfere.", style = MaterialTheme.typography.bodyLarge) },
            confirmButton = { TextButton(onClick = vm::dismissIntruder) { Text("OK") } },
            dismissButton = { TextButton(onClick = { fingerprint("It's me: use fingerprint") }) { Text("It's me") } },
        )
    }
}

@Composable
private fun Welcome(modifier: Modifier, voiceEnrolled: Boolean, onPick: (String) -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.Center) {
        Text("How can I help?", style = MaterialTheme.typography.headlineMedium, color = DhruvColors.TextPrimary)
        Spacer(Modifier.height(6.dp))
        Text(
            if (voiceEnrolled) "Speak or type. Your voice is checked on this phone before anything is sent."
            else "Speak or type. Enroll your voice in Settings so Dhruv recognises you without a fingerprint.",
            fontFamily = Inter,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = DhruvColors.TextSecondary,
        )
        Spacer(Modifier.height(20.dp))
        Suggestions.forEach { s ->
            Text(
                s,
                fontFamily = Inter,
                fontSize = 15.sp,
                color = DhruvColors.TextSoft,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(DhruvColors.Surface)
                    .border(1.dp, DhruvColors.Divider, RoundedCornerShape(16.dp))
                    .clickable { onPick(s) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            )
        }
    }
}

@Composable
private fun Line(line: ChatLine) {
    when (line.kind) {
        ChatLine.Kind.OWNER -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Text(
                line.text,
                fontFamily = Inter,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                color = DhruvColors.TextPrimary,
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp))
                    .background(DhruvColors.SurfaceRaised)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        ChatLine.Kind.DHRUV -> DhruvText(line.text)
        ChatLine.Kind.ACTION -> Note(line.text, Icons.Outlined.CheckCircle, DhruvColors.Green)
        ChatLine.Kind.ERROR -> Note(line.text, Icons.Outlined.Warning, DhruvColors.Red)
    }
}

@Composable
private fun DhruvText(text: String) {
    SelectionContainer {
        Text(
            text,
            fontFamily = Inter,
            fontSize = 16.sp,
            lineHeight = 24.sp,
            color = DhruvColors.TextPrimary,
            modifier = Modifier.fillMaxWidth().padding(end = 24.dp),
        )
    }
}

@Composable
private fun Note(text: String, icon: ImageVector, color: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Text(text, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, color = DhruvColors.TextSecondary)
    }
}

@Composable
private fun PhaseRow(phase: ChatPhase) {
    when (phase) {
        is ChatPhase.Listening -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Waveform(phase.level)
            Text("Listening… stops when you pause", fontFamily = Inter, fontSize = 13.sp, color = DhruvColors.TextMuted)
        }
        is ChatPhase.Working -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), color = DhruvColors.Gold, strokeWidth = 2.dp)
            Text(phase.status, fontFamily = Inter, fontSize = 14.sp, color = DhruvColors.TextSecondary)
        }
        ChatPhase.Idle -> Unit
    }
}

@Composable
private fun ApprovalCard(card: ConfirmCard, onAnswer: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(DhruvColors.Surface)
            .border(1.dp, DhruvColors.Gold.copy(alpha = 0.5f), shape)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(card.title, style = MaterialTheme.typography.titleLarge, color = DhruvColors.TextPrimary)
        if (card.detail.isNotBlank()) {
            Text(card.detail, fontFamily = Inter, fontSize = 15.sp, lineHeight = 21.sp, color = DhruvColors.TextSecondary)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinePill("Cancel", onClick = { onAnswer(false) }, modifier = Modifier.weight(1f))
            GoldPill(
                card.confirmLabel,
                icon = if (card.approval == Approval.FINGERPRINT) Icons.Outlined.Fingerprint else null,
                onClick = { onAnswer(true) },
                modifier = Modifier.weight(1.4f),
            )
        }
    }
}

@Composable
private fun InputBar(
    phase: ChatPhase,
    hasChat: Boolean,
    onSend: (String) -> Unit,
    onMic: () -> Unit,
    onStop: () -> Unit,
    onNewChat: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val idle = phase == ChatPhase.Idle
    val focus = LocalFocusManager.current
    fun submit() {
        if (idle && text.isNotBlank()) {
            focus.clearFocus() // closes the keyboard, so answers and confirmation cards have room
            onSend(text)
            text = ""
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (hasChat && idle) {
            TextButton(onClick = onNewChat, modifier = Modifier.align(Alignment.End)) { Text("New chat", color = DhruvColors.TextMuted) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Ask Dhruv") },
                shape = RoundedCornerShape(26.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = DhruvColors.Gold.copy(alpha = 0.5f),
                    unfocusedBorderColor = DhruvColors.Border,
                    focusedContainerColor = DhruvColors.Surface,
                    unfocusedContainerColor = DhruvColors.Surface,
                ),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
            )
            val icon = when {
                !idle -> Icons.Outlined.Stop
                text.isNotBlank() -> Icons.AutoMirrored.Outlined.Send
                else -> Icons.Outlined.Mic
            }
            val label = when {
                !idle -> "Stop"
                text.isNotBlank() -> "Send"
                else -> "Speak to Dhruv"
            }
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(DhruvColors.Gold).clickable {
                    when {
                        !idle -> onStop()
                        text.isNotBlank() -> submit()
                        else -> onMic()
                    }
                },
                contentAlignment = Alignment.Center,
            ) { Icon(icon, contentDescription = label, tint = DhruvColors.OnGold, modifier = Modifier.size(26.dp)) }
        }
    }
}

@Composable
private fun Waveform(level: Float) {
    val reduced = rememberReducedMotion()
    val t = rememberInfiniteTransition(label = "wave")
    Row(Modifier.height(56.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        WaveHeights.forEachIndexed { i, h ->
            val k = if (reduced) 1f else t.animateFloat(
                0.35f, 1f,
                infiniteRepeatable(tween(550, easing = FastOutSlowInEasing), RepeatMode.Reverse, StartOffset(i * 110)),
                label = "bar$i",
            ).value
            val boost = 0.6f + 0.6f * level.coerceIn(0f, 1f)
            Box(Modifier.width(5.dp).height((h * k * boost).coerceIn(6f, 48f).dp).clip(CircleShape).background(DhruvColors.Gold))
        }
    }
}

/** "VOICE MATCHED · SAHRUDAY · 0.91" (Settings, "Test a voice"). */
@Composable
fun VoiceBadge(v: VoiceCheck) {
    val (label, color) = when (v.verdict) {
        VoiceMath.Verdict.ACCEPT -> "VOICE MATCHED · SAHRUDAY" to DhruvColors.Green
        VoiceMath.Verdict.BORDERLINE -> "VOICE BORDERLINE" to DhruvColors.Warning
        VoiceMath.Verdict.REJECT -> "VOICE NOT RECOGNISED" to DhruvColors.Red
    }
    Text(
        "$label · %.2f".format(Locale.US, v.score),
        fontFamily = Inter,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        letterSpacing = 1.2.sp,
        color = color,
    )
}
