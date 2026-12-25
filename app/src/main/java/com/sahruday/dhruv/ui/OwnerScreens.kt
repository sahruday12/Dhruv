package com.sahruday.dhruv.ui

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.sahruday.dhruv.security.BiometricGate
import com.sahruday.dhruv.security.GatePolicy
import com.sahruday.dhruv.voice.Challenge
import com.sahruday.dhruv.voice.VoiceMath
import com.sahruday.dhruv.voice.VoiceRecorder

/** Setup → owner key status, voice enrollment, threshold tuning, voice test and the gate table. */
@Composable
fun OwnerVoiceCard(vm: DhruvViewModel, activity: FragmentActivity) {
    val context = LocalContext.current
    val profile by vm.voice.collectAsState()
    val enroll by vm.enroll.collectAsState()
    val test by vm.voiceTest.collectAsState()
    val ownerStatus by vm.ownerStatus.collectAsState()
    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
    fun fingerprint(title: String, onSuccess: () -> Unit) =
        BiometricGate.confirm(activity = activity, title = title, onSuccess = onSuccess, onBlocked = ::toast)
    var afterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) afterPermission?.invoke() else toast("Dhruv needs the microphone for voice enrollment.")
        afterPermission = null
    }
    fun withMic(block: () -> Unit) {
        if (VoiceRecorder.hasPermission(context)) block() else {
            afterPermission = block
            mic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Owner & voice", style = MaterialTheme.typography.titleMedium)
            Text(ownerStatus, style = MaterialTheme.typography.bodySmall)

            when (val e = enroll) {
                is DhruvViewModel.EnrollState.Step -> EnrollStep(e, onRecord = { withMic(vm::recordEnrollSample) }, onCancel = vm::cancelEnroll)
                is DhruvViewModel.EnrollState.Finishing -> {
                    Text(e.message)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                else -> {
                    val p = profile
                    if (e is DhruvViewModel.EnrollState.Done) {
                        Text("Voice enrolled.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                    if (p == null) {
                        Text(
                            "Not enrolled. You'll read ${Challenge.ENROLL_SENTENCES.size} short sentences. " +
                                "Your voiceprint stays on this phone, encrypted.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = { fingerprint("Enroll your voice") { withMic(vm::startEnroll) } }) { Text("Enroll my voice (fingerprint)") }
                    } else {
                        Text(
                            "Enrolled with ${p.embeddings.size} samples. Your own match scores: " +
                                p.ownerScores.joinToString { "%.2f".format(it) } + ".",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "Transcription: " + if (p.onDeviceStt) "on this phone (server as backup)" else "your Dhruv server (this phone's recognizer can't read Dhruv's recordings)",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        ThresholdSlider(p.thresholds) { accept ->
                            fingerprint("Change voice threshold") { vm.setAcceptThreshold(accept) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { withMic(vm::testVoice) }) { Text("Test a voice") }
                            OutlinedButton(onClick = { fingerprint("Re-enroll your voice") { withMic(vm::startEnroll) } }) { Text("Re-enroll (fingerprint)") }
                        }
                        OutlinedButton(onClick = { fingerprint("Delete your voiceprint") { vm.deleteVoice() } }) { Text("Delete voiceprint (fingerprint)") }
                        when (val t = test) {
                            is DhruvViewModel.VoiceTest.Recording -> {
                                Text("Speak a sentence…")
                                LinearProgressIndicator(progress = { t.level }, modifier = Modifier.fillMaxWidth())
                            }
                            is DhruvViewModel.VoiceTest.Result -> VoiceBadge(t.check)
                            is DhruvViewModel.VoiceTest.Error -> Text(t.message, color = MaterialTheme.colorScheme.error)
                            DhruvViewModel.VoiceTest.Idle -> Unit
                        }
                    }
                }
            }

            HorizontalDivider()
            Text("Who can do what", style = MaterialTheme.typography.titleSmall)
            GatePolicy.table.forEach { row ->
                Column {
                    Text(row.action, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("By voice: ${row.byVoice}  ·  Typed / in app: ${row.typedOrInApp}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun EnrollStep(s: DhruvViewModel.EnrollState.Step, onRecord: () -> Unit, onCancel: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sentence ${s.index + 1} of ${Challenge.ENROLL_SENTENCES.size}. Read it aloud in your normal voice:", style = MaterialTheme.typography.bodySmall)
            Text("“${Challenge.ENROLL_SENTENCES[s.index]}”", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (s.recording) {
                LinearProgressIndicator(progress = { s.level }, modifier = Modifier.fillMaxWidth())
                Text("Listening… stops when you pause.", style = MaterialTheme.typography.bodySmall)
            }
            s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRecord, enabled = !s.recording) { Text(if (s.error != null) "Try again" else "Record") }
                OutlinedButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun ThresholdSlider(current: VoiceMath.Thresholds, onApply: (Float) -> Unit) {
    var accept by remember(current) { mutableFloatStateOf(current.accept) }
    val preview = VoiceMath.Thresholds.forAccept(accept)
    Text(
        "Accept at ≥ %.2f · fingerprint between %.2f and %.2f · reject below %.2f".format(preview.accept, preview.reject, preview.accept, preview.reject),
        style = MaterialTheme.typography.bodySmall,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Looser", style = MaterialTheme.typography.labelSmall)
        Slider(
            value = accept,
            onValueChange = { accept = it },
            valueRange = VoiceMath.Thresholds.MIN_ACCEPT..VoiceMath.Thresholds.MAX_ACCEPT,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        Text("Stricter", style = MaterialTheme.typography.labelSmall)
    }
    if (kotlin.math.abs(accept - current.accept) > 0.005f) {
        OutlinedButton(onClick = { onApply(accept) }) { Text("Apply (fingerprint)") }
    }
}
