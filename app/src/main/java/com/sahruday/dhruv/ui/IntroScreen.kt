package com.sahruday.dhruv.ui

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.biometric.BiometricManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sahruday.dhruv.security.BiometricGate
import com.sahruday.dhruv.ui.components.BrandHeader
import com.sahruday.dhruv.ui.components.GoldPill
import com.sahruday.dhruv.ui.components.InfoChip
import com.sahruday.dhruv.ui.components.OutlinePill
import com.sahruday.dhruv.ui.components.StarLogo
import com.sahruday.dhruv.ui.theme.DhruvColors
import com.sahruday.dhruv.ui.theme.Inter
import com.sahruday.dhruv.ui.theme.rememberReducedMotion
import com.sahruday.dhruv.ui.theme.wordmark
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

// --- State ---------------------------------------------------------------------------------------

enum class IntroStage { INTRO, FINGERPRINT }
enum class ScanState { IDLE, SCANNING, VERIFIED, FAILED }

data class IntroUiState(
    val stage: IntroStage = IntroStage.INTRO,
    val scan: ScanState = ScanState.IDLE,
    /** Bumped by "Replay intro" so the entrance animations restart. */
    val replay: Int = 0,
    val error: String? = null,
)

class IntroViewModel : ViewModel() {
    private val _state = MutableStateFlow(IntroUiState())
    val state: StateFlow<IntroUiState> = _state.asStateFlow()

    fun start(skipIntro: Boolean) = _state.update {
        IntroUiState(stage = if (skipIntro) IntroStage.FINGERPRINT else IntroStage.INTRO, replay = it.replay + 1)
    }
    fun showFingerprint() = _state.update { it.copy(stage = IntroStage.FINGERPRINT) }
    fun replay() = _state.update { IntroUiState(replay = it.replay + 1) }
    fun scanning() = _state.update { it.copy(scan = ScanState.SCANNING, error = null) }
    fun verified() = _state.update { it.copy(scan = ScanState.VERIFIED, error = null) }
    fun failed(message: String? = null) = _state.update { it.copy(scan = ScanState.FAILED, error = message) }
}

private val EnterEasing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

/** Star dots on a 390×844 frame, with their twinkle period (ms) and stagger (ms). */
private val TwinkleStars = listOf(
    Triple(48f, 96f, 3200 to 0), Triple(312f, 140f, 4100 to 700), Triple(86f, 540f, 3600 to 1400),
    Triple(334f, 612f, 4800 to 400), Triple(210f, 70f, 3900 to 1900), Triple(28f, 360f, 4500 to 1100),
)

// --- Screen --------------------------------------------------------------------------------------

/**
 * Intro → real BiometricPrompt → [onOpen]. [onVerified] runs right after the fingerprint passes (owner key,
 * server registration). [skipIntro]: go straight to the fingerprint (e.g. opened from the "Hey Dhruv" shortcut).
 */
@Composable
fun IntroScreen(
    activity: FragmentActivity,
    skipIntro: Boolean,
    onVerified: () -> Unit,
    onOpen: () -> Unit,
    vm: IntroViewModel = viewModel(),
) {
    val state by vm.state.collectAsState()
    val reduced = rememberReducedMotion()
    // Each time the gate appears, start fresh (a later recheck must not reuse an old "verified").
    var started by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!started) {
            started = true
            vm.start(skipIntro)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        0f to DhruvColors.SkyGlow,
                        0.6f to DhruvColors.Background,
                        1f to DhruvColors.BackgroundDeep,
                        center = Offset(size.width * 0.5f, size.height * 0.3f),
                        radius = size.maxDimension * 0.85f,
                    ),
                )
            },
    ) {
        TwinklingStars(reduced)
        AnimatedContent(
            targetState = state.stage,
            transitionSpec = {
                (fadeIn(tween(if (reduced) 0 else 600)) + slideInVertically(tween(if (reduced) 0 else 600)) { it / 12 })
                    .togetherWith(fadeOut(tween(if (reduced) 0 else 300)))
            },
            label = "introStage",
        ) { stage ->
            when (stage) {
                IntroStage.INTRO -> IntroStageA(reduced, state.replay, onContinue = vm::showFingerprint)
                IntroStage.FINGERPRINT -> FingerprintStage(activity, state, reduced, vm, onVerified, onOpen)
            }
        }
    }
}

@Composable
private fun TwinklingStars(reduced: Boolean) {
    val transition = rememberInfiniteTransition(label = "twinkle")
    val alphas = TwinkleStars.map { (_, _, timing) ->
        if (reduced) {
            remember { mutableStateOf(1f) }
        } else {
            transition.animateFloat(
                initialValue = 1f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    keyframes {
                        durationMillis = timing.first
                        1f at 0
                        0.2f at timing.first / 2
                        1f at timing.first
                    },
                    initialStartOffset = StartOffset(timing.second),
                ),
                label = "star",
            )
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val sx = size.width / 390f
        val sy = size.height / 844f
        TwinkleStars.forEachIndexed { i, (x, y, _) ->
            drawCircle(DhruvColors.TextSoft.copy(alpha = alphas[i].value), radius = (if (i % 2 == 0) 1.5f else 1.1f) * density, center = Offset(x * sx, y * sy))
        }
    }
}

// --- Stage A: intro ------------------------------------------------------------------------------

@Composable
private fun IntroStageA(reduced: Boolean, replayKey: Int, onContinue: () -> Unit) {
    val star = remember(replayKey) { Animatable(if (reduced) 1f else 0f) }
    val title = remember(replayKey) { Animatable(if (reduced) 1f else 0f) }
    val tagline = remember(replayKey) { Animatable(if (reduced) 1f else 0f) }
    val button = remember(replayKey) { Animatable(if (reduced) 1f else 0f) }

    LaunchedEffect(replayKey) {
        if (reduced) return@LaunchedEffect // final state, and wait for Continue
        coroutineScope {
            launch { star.animateTo(1f, tween(1400, easing = EnterEasing)) }
            launch { delay(1000); title.animateTo(1f, tween(900, easing = EnterEasing)) }
            launch { delay(1500); tagline.animateTo(1f, tween(900, easing = EnterEasing)) }
            launch { delay(2200); button.animateTo(1f, tween(600)) }
        }
        delay(3800 - 2800L)
        onContinue()
    }

    val density = LocalDensity.current
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(top = 200.dp - 40.dp, bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StarRings(reduced, star.value)
        Spacer(Modifier.height(40.dp))
        Text(
            "DHRUV",
            style = wordmark(52, 6),
            color = DhruvColors.TextPrimary,
            modifier = Modifier.graphicsLayer {
                alpha = title.value
                translationY = with(density) { 14.dp.toPx() } * (1f - title.value)
            },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Your fixed point in time",
            fontFamily = Inter,
            fontSize = 16.sp,
            color = DhruvColors.TextSecondary,
            modifier = Modifier.graphicsLayer {
                alpha = tagline.value
                translationY = with(density) { 14.dp.toPx() } * (1f - tagline.value)
            },
        )
        Spacer(Modifier.weight(1f))
        Column(Modifier.alpha(button.value), horizontalAlignment = Alignment.CenterHorizontally) {
            OutlinePill(
                text = "Continue",
                onClick = onContinue,
                height = 48.dp,
                color = DhruvColors.Gold,
                borderColor = DhruvColors.Gold.copy(alpha = 0.5f),
                horizontalPadding = 28.dp,
            )
            Spacer(Modifier.height(18.dp))
            Text("Personal assistant · Sahruday", fontFamily = Inter, fontSize = 12.sp, color = DhruvColors.TextMuted)
        }
    }
}

@Composable
private fun StarRings(reduced: Boolean, enter: Float) {
    val t = rememberInfiniteTransition(label = "rings")
    val outer = if (reduced) 0f else t.animateFloat(0f, 360f, infiniteRepeatable(tween(18_000, easing = LinearEasing)), label = "outer").value
    val inner = if (reduced) 0f else t.animateFloat(0f, -360f, infiniteRepeatable(tween(12_000, easing = LinearEasing)), label = "inner").value
    val pulse = if (reduced) 0f else t.animateFloat(0f, 1f, infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "glow").value

    Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().rotate(outer)) {
            drawCircle(
                DhruvColors.Gold.copy(alpha = 0.35f),
                radius = size.minDimension / 2 - density,
                style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))),
            )
        }
        Canvas(Modifier.size(160.dp).rotate(inner)) {
            val r = size.minDimension / 2
            drawCircle(DhruvColors.TextSoft.copy(alpha = 0.18f), radius = r - density, style = Stroke(1.dp.toPx()))
            drawCircle(DhruvColors.Gold, radius = 4.dp.toPx(), center = Offset(size.width / 2, center.y - r + density))
        }
        Box(
            Modifier
                .size(120.dp)
                .scale(1f + 0.18f * pulse)
                .alpha(0.75f + 0.25f * pulse)
                .background(Brush.radialGradient(listOf(DhruvColors.Gold.copy(alpha = 0.45f), DhruvColors.Gold.copy(alpha = 0f))), CircleShape),
        )
        StarLogo(
            96.dp,
            Modifier.graphicsLayer {
                val e = enter
                scaleX = 0.15f + 0.85f * e
                scaleY = 0.15f + 0.85f * e
                rotationZ = -90f * (1f - e)
                alpha = e
            },
        )
    }
}

// --- Stage B: fingerprint ------------------------------------------------------------------------

@Composable
private fun FingerprintStage(
    activity: FragmentActivity,
    state: IntroUiState,
    reduced: Boolean,
    vm: IntroViewModel,
    onVerified: () -> Unit,
    onOpen: () -> Unit,
) {
    val context = LocalContext.current
    var enrollDialog by remember { mutableStateOf(false) }
    val verified = state.scan == ScanState.VERIFIED

    fun scan() {
        if (state.scan == ScanState.SCANNING || verified) return
        when (BiometricGate.status(context)) {
            BiometricManager.BIOMETRIC_SUCCESS -> Unit
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                enrollDialog = true
                return
            }
            else -> {
                vm.failed("Strong biometrics aren't available on this phone right now.")
                return
            }
        }
        vm.scanning()
        BiometricGate.confirm(
            activity = activity,
            title = "Unlock Dhruv",
            subtitle = "Dhruv only answers to its owner",
            onSuccess = {
                vm.verified()
                onVerified()
            },
            onBlocked = { vm.failed(it) },
            onCancel = { vm.failed() },
        )
    }

    if (enrollDialog) {
        AlertDialog(
            onDismissRequest = { enrollDialog = false },
            title = { Text("Add a fingerprint") },
            text = { Text("Dhruv unlocks with your fingerprint. Add one in your phone's settings, then come back.") },
            confirmButton = {
                TextButton(onClick = {
                    enrollDialog = false
                    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Intent(Settings.ACTION_BIOMETRIC_ENROLL)
                            .putExtra(Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED, BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    } else {
                        Intent(Settings.ACTION_SECURITY_SETTINGS)
                    }
                    runCatching { context.startActivity(intent) }
                        .onFailure { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                }) { Text("Open settings") }
            },
            dismissButton = { TextButton(onClick = { enrollDialog = false }) { Text("Not now") } },
        )
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(top = 72.dp - 24.dp, start = 24.dp, end = 24.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BrandHeader(starSize = 22.dp, textSize = 18)
        Spacer(Modifier.height(72.dp))
        Text(
            if (verified) "Welcome, Sahruday" else "Verify it's you",
            style = androidx.compose.material3.MaterialTheme.typography.headlineLarge,
            color = DhruvColors.TextPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            if (verified) "Owner verified. Your schedule is ready." else "Dhruv only answers to its owner. Touch the fingerprint sensor to continue.",
            fontFamily = Inter,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            color = DhruvColors.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 290.dp),
        )
        Spacer(Modifier.height(64.dp))
        FingerprintButton(state.scan, reduced, onTap = ::scan)
        Spacer(Modifier.height(18.dp))
        val (statusText, statusColor) = when (state.scan) {
            ScanState.IDLE -> "Touch to scan" to DhruvColors.TextSoft
            ScanState.SCANNING -> "Scanning…" to DhruvColors.Gold
            ScanState.VERIFIED -> "Fingerprint verified" to DhruvColors.Green
            ScanState.FAILED -> "Try again" to DhruvColors.Red
        }
        Text(statusText, fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 14.sp, color = statusColor)
        state.error?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, fontFamily = Inter, fontSize = 12.sp, color = DhruvColors.Red, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.weight(1f))
        if (verified) {
            GoldPill("Open Dhruv", onClick = onOpen, modifier = Modifier.fillMaxWidth())
        } else {
            InfoChip(
                "Key stored in Android Keystore · never leaves this phone",
                icon = Icons.Outlined.Lock,
                color = DhruvColors.TextSecondary,
                background = Color.White.copy(alpha = 0.05f),
                border = null,
                textSize = 12,
                radius = 12.dp,
            )
        }
        TextButton(onClick = vm::replay, modifier = Modifier.padding(top = 6.dp)) {
            Text("Replay intro", fontFamily = Inter, fontSize = 13.sp, color = DhruvColors.TextMuted)
        }
    }
}

@Composable
private fun FingerprintButton(scan: ScanState, reduced: Boolean, onTap: () -> Unit) {
    val t = rememberInfiniteTransition(label = "fingerprint")
    val scanning = scan == ScanState.SCANNING
    val verified = scan == ScanState.VERIFIED
    val ping = if (reduced || verified) 0f else t.animateFloat(
        0f, 1f, infiniteRepeatable(tween(if (scanning) 1200 else 2400, easing = LinearEasing)), label = "ping",
    ).value
    val sweep = if (reduced || !scanning) 0.47f else t.animateFloat(
        0.22f, 0.72f, infiniteRepeatable(tween(600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "sweep",
    ).value
    val check = remember { Animatable(0f) }
    LaunchedEffect(verified) {
        if (verified) check.animateTo(1f, if (reduced) tween(0) else tween(500, easing = EnterEasing)) else check.snapTo(0f)
    }
    val accent = if (verified) DhruvColors.Green else DhruvColors.Gold

    Box(Modifier.size(176.dp), contentAlignment = Alignment.Center) {
        if (!verified && !reduced) {
            Box(
                Modifier
                    .size(136.dp)
                    .scale(1f + 0.7f * ping)
                    .alpha(0.7f * (1f - ping))
                    .border(if (scanning) 2.dp else 1.dp, DhruvColors.Gold.copy(alpha = if (scanning) 0.8f else 0.3f), CircleShape),
            )
        }
        Box(
            Modifier
                .size(136.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.08f))
                .border(2.dp, accent, CircleShape)
                .clickable(enabled = !verified && !scanning, onClick = onTap),
            contentAlignment = Alignment.Center,
        ) {
            if (verified) {
                Icon(Icons.Outlined.Check, contentDescription = "Verified", tint = DhruvColors.Green, modifier = Modifier.size(68.dp).scale(check.value))
            } else {
                Icon(Icons.Outlined.Fingerprint, contentDescription = "Scan fingerprint", tint = DhruvColors.Gold, modifier = Modifier.size(68.dp))
                if (scanning) {
                    Canvas(Modifier.size(136.dp)) {
                        val y = size.height * sweep
                        drawLine(DhruvColors.Gold.copy(alpha = 0.35f), Offset(size.width * 0.12f, y), Offset(size.width * 0.88f, y), strokeWidth = 8.dp.toPx())
                        drawLine(DhruvColors.GoldPale, Offset(size.width * 0.12f, y), Offset(size.width * 0.88f, y), strokeWidth = 2.dp.toPx())
                    }
                }
            }
        }
    }
}
