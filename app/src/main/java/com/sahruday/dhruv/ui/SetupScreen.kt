package com.sahruday.dhruv.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.fragment.app.FragmentActivity
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import com.sahruday.dhruv.agent.AssistantSettings
import com.sahruday.dhruv.notify.Notifier
import com.sahruday.dhruv.time.TimeEngine
import com.sahruday.dhruv.ui.theme.DhruvColors
import java.time.LocalTime
import com.sahruday.dhruv.security.BiometricGate

@Composable
fun SetupScreen(vm: DhruvViewModel, chat: ChatViewModel, activity: FragmentActivity, onNewReminder: () -> Unit) {
    val context = LocalContext.current
    var health by remember { mutableStateOf(SetupHealth.check(context)) }

    LifecycleResumeEffect(Unit) {
        health = SetupHealth.check(context)
        vm.refresh()
        onPauseOrDispose { }
    }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        health = SetupHealth.check(context)
    }

    run {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Settings", style = MaterialTheme.typography.headlineMedium, color = DhruvColors.TextPrimary)
            AssistantCard(chat, activity)
            RemindersCard(vm, onNewReminder)
            BriefingCard(vm)
            SectionTitle("Alarm health")
            CheckRow(
                ok = health.notificationsOn,
                title = "Notifications allowed",
                detail = "Dhruv's alarms are notifications.",
                fix = "Allow",
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !Notifier.canPost(context)) {
                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    SettingsIntents.open(context, SettingsIntents.notifications(context))
                }
            }
            CheckRow(
                ok = health.alarmChannelOn,
                title = "\"Alarms and tasks\" channel set to high importance",
                detail = "Needs sound and pop-up on screen so it can ring and wake the screen.",
                fix = "Open",
            ) { SettingsIntents.open(context, SettingsIntents.alarmChannel(context)) }
            CheckRow(
                ok = health.exactAlarms,
                title = "Exact alarms",
                detail = "Lets Dhruv ring on the minute even in Doze.",
                fix = "Allow",
            ) { SettingsIntents.open(context, SettingsIntents.exactAlarms(context)) }
            CheckRow(
                ok = health.fullScreenAllowed,
                title = "Full-screen alarms",
                detail = "Lets the ring screen open over the lock screen.",
                fix = "Allow",
            ) { SettingsIntents.open(context, SettingsIntents.fullScreen(context)) }
            CheckRow(
                ok = health.batteryUnrestricted,
                title = "Battery optimisation off",
                detail = "Stops the system from delaying or dropping Dhruv in the background.",
                fix = "Allow",
            ) { SettingsIntents.open(context, SettingsIntents.ignoreBatteryOptimizations(context)) }
            CheckRow(
                ok = health.strongBiometric,
                title = "Strong fingerprint enrolled",
                detail = "Deleting a task always needs a fingerprint (Class 3). No PIN fallback.",
                fix = "Enrol",
            ) { SettingsIntents.open(context, SettingsIntents.enrolBiometric()) }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (SettingsIntents.isOplusFamily) "${android.os.Build.MANUFACTURER} (ColorOS / OxygenOS)" else "OnePlus / Oppo / Realme (ColorOS / OxygenOS)",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "These phones stop background apps on their own, and the switches below can't be checked from inside Dhruv. " +
                            "Menu names differ between versions:",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("1. App info → Battery usage → turn on \"Allow background activity\" (and \"Allow auto launch\" / \"Allow foreground activity\" if shown).", style = MaterialTheme.typography.bodySmall)
                    Text("2. Open Recents, long-press or pull down on Dhruv's card → Lock, so clearing recents doesn't stop it.", style = MaterialTheme.typography.bodySmall)
                    Text("3. Never force-stop Dhruv: that deletes its alarms until you open it again.", style = MaterialTheme.typography.bodySmall)
                    Text("4. Then use \"Test alarm in 1 minute\" above, lock the phone, and check that it rings.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = {
                        val opened = SettingsIntents.openAutostart(context)
                        if (!opened) {
                            Toast.makeText(
                                context,
                                "No auto-launch screen on this version. In App info: Battery usage → Allow background activity / auto launch.",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }) {
                        Text("Open auto-launch settings")
                    }
                    OutlinedButton(onClick = { SettingsIntents.open(context, SettingsIntents.appInfo(context)) }) {
                        Text("Open Dhruv's App info")
                    }
                }
            }

            SectionTitle("Server and owner")
            ServerCard(vm, activity)
            OwnerVoiceCard(vm, activity)
        }
    }
}

/** Phase 3 assistant server: address, Dhruv token (not the Gemini key) and home zone. */
@Composable
private fun ServerCard(vm: DhruvViewModel, activity: FragmentActivity) {
    val context = LocalContext.current
    var url by rememberSaveable { mutableStateOf(vm.serverUrl) }
    var token by rememberSaveable { mutableStateOf(vm.serverToken) }
    var home by rememberSaveable { mutableStateOf(vm.homeZone) }
    var status by remember { mutableStateOf<String?>(null) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Assistant server", style = MaterialTheme.typography.titleMedium)
            Text(
                "\"Hey Dhruv\" sends what you say to your own Dhruv server, which asks Gemini. The Gemini key stays on the server. " +
                    "Over USB: run `adb reverse tcp:8787 tcp:8787` and use http://127.0.0.1:8787.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Server address") }, singleLine = true)
            OutlinedTextField(
                token, { token = it }, Modifier.fillMaxWidth(),
                label = { Text("Dhruv token (DHRUV_TOKEN)") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
            OutlinedTextField(home, { home = it }, Modifier.fillMaxWidth(), label = { Text("Home time zone") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    // Phase 4: server settings always need the owner's fingerprint.
                    BiometricGate.confirm(
                        activity = activity,
                        title = "Change Dhruv server settings",
                        onSuccess = {
                            val err = vm.saveServerSettings(url, token, home)
                            if (err != null) {
                                status = err
                            } else {
                                status = "Saved. Checking…"
                                vm.testServer { status = it }
                            }
                        },
                        onBlocked = { status = it },
                    )
                }) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(" Save & test")
                }
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun CheckRow(ok: Boolean, title: String, detail: String, fix: String, onFix: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                        contentDescription = if (ok) "OK" else "Needs fixing",
                        tint = if (ok) DhruvColors.Green else DhruvColors.Red,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(title, style = MaterialTheme.typography.titleSmall, color = if (ok) DhruvColors.TextPrimary else DhruvColors.Red)
                }
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!ok) OutlinedButton(onClick = onFix) { Text(fix) }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, color = DhruvColors.TextPrimary, modifier = Modifier.padding(top = 12.dp))
}

@Composable
private fun RemindersCard(vm: DhruvViewModel, onNewReminder: () -> Unit) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Reminders", style = MaterialTheme.typography.titleMedium)
            Text(
                "Add one by hand, or check that alarms really ring: the test rings in a minute, so lock the phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onNewReminder) { Text("New reminder") }
                OutlinedButton(onClick = {
                    vm.testAlarm { err ->
                        Toast.makeText(context, err ?: "Test alarm set for 1 minute from now. Lock the phone.", Toast.LENGTH_LONG).show()
                    }
                }) { Text("Test alarm in 1 minute") }
            }
            OutlinedButton(onClick = { context.startActivity(AlarmActivity.preview(context)) }) { Text("Preview alarm screen") }
        }
    }
}

/** Model, spoken replies, weather city, what Dhruv remembers, and making it the phone's assistant. */
@Composable
private fun AssistantCard(chat: ChatViewModel, activity: FragmentActivity) {
    val context = LocalContext.current
    val s by chat.assistantSettings.collectAsState()
    val facts by chat.facts.collectAsState()
    var city by rememberSaveable(s.homeCity) { mutableStateOf(s.homeCity) }
    val gold = SwitchDefaults.colors(checkedTrackColor = DhruvColors.Gold, checkedThumbColor = DhruvColors.OnGold)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Assistant", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Read answers aloud", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(checked = s.speak, onCheckedChange = { chat.setSpeak(it) }, colors = gold)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Smarter model", style = MaterialTheme.typography.bodyMedium)
                    Text("For harder questions. Usually slower.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = s.mode == AssistantSettings.MODE_SMART, onCheckedChange = { chat.setMode(it) }, colors = gold)
            }
            OutlinedTextField(city, { city = it }, Modifier.fillMaxWidth(), label = { Text("Weather city") }, singleLine = true)
            if (city.isNotBlank() && city.trim() != s.homeCity) OutlinedButton(onClick = { chat.setHomeCity(city) }) { Text("Save city") }
            Text("What Dhruv remembers", style = MaterialTheme.typography.titleSmall)
            if (facts.isEmpty()) Text("Nothing yet. Say \"remember that…\".", style = MaterialTheme.typography.bodySmall)
            facts.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = {
                        BiometricGate.confirm(
                            activity = activity,
                            title = "Forget this?",
                            onSuccess = { chat.forget(f.id) },
                            onBlocked = { Toast.makeText(context, it, Toast.LENGTH_LONG).show() },
                        )
                    }) { Text("Forget") }
                }
            }
            Text("WhatsApp live location", style = MaterialTheme.typography.titleSmall)
            Text(
                "Lets Dhruv press Attach, Location, Share live location for you when you ask. It works only in WhatsApp and only then; " +
                    "you still pick how long and press send. In the list, open \"Dhruv live location\" and turn it on.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = { SettingsIntents.open(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Open Accessibility settings") }
            OutlinedButton(onClick = { SettingsIntents.open(context, Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }) { Text("Choose the phone's assistant app") }
            Text(
                "Gemini's free tier has limits, and Google may use what you send on it to improve its products.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BriefingCard(vm: DhruvViewModel) {
    val context = LocalContext.current
    val is24h = DateFormat.is24HourFormat(context)
    val briefingTime by vm.briefingTime.collectAsState()
    val speak by vm.briefingSpeak.collectAsState()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Morning briefing", style = MaterialTheme.typography.titleMedium)
            Text(
                "Every day at ${TimeEngine.timeFormatter(is24h).format(briefingTime)} in whatever time zone you're in: missed items and " +
                    "today's tasks, as a short summary.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Read it aloud", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Quiet when the phone is on silent or Do Not Disturb. Send now always reads.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = speak,
                    onCheckedChange = vm::setBriefingSpeak,
                    colors = SwitchDefaults.colors(checkedTrackColor = DhruvColors.Gold, checkedThumbColor = DhruvColors.OnGold),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    TimePickerDialog(context, { _, h, m -> vm.setBriefingTime(LocalTime.of(h, m)) }, briefingTime.hour, briefingTime.minute, is24h).show()
                }) { Text("Change time") }
                OutlinedButton(onClick = { vm.sendBriefingNow() }) { Text("Send now") }
            }
        }
    }
}
