package com.sahruday.dhruv.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.sahruday.dhruv.alarm.AlarmEngine
import com.sahruday.dhruv.alarm.TaskDraft
import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.data.TzPolicy
import com.sahruday.dhruv.time.Rrule
import com.sahruday.dhruv.time.TimeEngine
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val QUICK_ZONES = listOf("Asia/Kolkata", "Europe/London", "America/New_York", "America/Los_Angeles", "Asia/Dubai", "Asia/Singapore")
private val ESCALATION_CHOICES = listOf(0, 2, 5, 10, 15)

private enum class RepeatChoice(val label: String) {
    ONCE("Once"), DAILY("Daily"), WEEKDAYS("Weekdays"), WEEKLY("Weekly"), MONTHLY("Monthly"), CUSTOM("Custom RRULE")
}

private fun choiceFor(rrule: String?): RepeatChoice {
    val rule = runCatching { Rrule.parse(rrule) }.getOrNull() ?: return if (rrule.isNullOrBlank()) RepeatChoice.ONCE else RepeatChoice.CUSTOM
    return when {
        rule == Rrule.DAILY -> RepeatChoice.DAILY
        rule == Rrule.WEEKDAYS -> RepeatChoice.WEEKDAYS
        rule.freq == Rrule.Freq.WEEKLY && rule.byDay.size == 1 && rule.interval == 1 && rule.until == null -> RepeatChoice.WEEKLY
        rule == Rrule.monthly() -> RepeatChoice.MONTHLY
        else -> RepeatChoice.CUSTOM
    }
}

private fun rruleFor(choice: RepeatChoice, date: LocalDate, custom: String): String? = when (choice) {
    RepeatChoice.ONCE -> null
    RepeatChoice.DAILY -> Rrule.DAILY.toString()
    RepeatChoice.WEEKDAYS -> Rrule.WEEKDAYS.toString()
    RepeatChoice.WEEKLY -> Rrule.weeklyOn(date.dayOfWeek).toString()
    RepeatChoice.MONTHLY -> Rrule.monthly().toString()
    RepeatChoice.CUSTOM -> custom.trim().ifEmpty { null }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditTaskScreen(vm: DhruvViewModel, existing: Task?, onClose: () -> Unit) {
    /** Starting values: the task being edited, or what Dhruv understood from a spoken request. */
    val seed = existing
    val context = LocalContext.current
    val is24h = DateFormat.is24HourFormat(context)
    val userZone = remember { ZoneId.systemDefault() }
    val defaultStart = remember { ZonedDateTime.now(userZone).plusHours(1).truncatedTo(ChronoUnit.HOURS) }

    var title by remember { mutableStateOf(seed?.title ?: "") }
    var date by remember { mutableStateOf(seed?.localTime?.toLocalDate() ?: defaultStart.toLocalDate()) }
    var time by remember { mutableStateOf(seed?.localTime?.toLocalTime() ?: defaultStart.toLocalTime()) }
    var policy by remember { mutableStateOf(seed?.tzPolicy ?: TzPolicy.FOLLOW_USER) }
    var zoneText by remember { mutableStateOf(seed?.takeIf { it.tzPolicy == TzPolicy.FIXED_INSTANT }?.anchorTz ?: userZone.id) }
    var repeat by remember { mutableStateOf(choiceFor(seed?.rrule)) }
    var customRule by remember { mutableStateOf(seed?.rrule ?: "") }
    var escalation by remember { mutableIntStateOf(seed?.escalationMinutes ?: AlarmEngine.DEFAULT_ESCALATION_MINUTES) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    val dateFmt = remember { DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.getDefault()) }
    val customError = if (repeat == RepeatChoice.CUSTOM) runCatching { Rrule.parse(customRule) }.exceptionOrNull()?.message else null

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (existing == null) "New task" else "Edit task") },
                navigationIcon = { TextButton(onClick = onClose) { Text("Cancel") } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Task") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    DatePickerDialog(context, { _, y, m, d -> date = LocalDate.of(y, m + 1, d) }, date.year, date.monthValue - 1, date.dayOfMonth).show()
                }) { Text(dateFmt.format(date)) }
                OutlinedButton(onClick = {
                    TimePickerDialog(context, { _, h, m -> time = LocalTime.of(h, m) }, time.hour, time.minute, is24h).show()
                }) { Text(TimeEngine.timeFormatter(is24h).format(time)) }
            }

            Text("Time zone behaviour", style = MaterialTheme.typography.titleSmall)
            PolicyOption(
                selected = policy == TzPolicy.FOLLOW_USER,
                title = "Follow me",
                detail = "Rings at this clock time wherever I am (wake up, gym, medicine).",
                onSelect = { policy = TzPolicy.FOLLOW_USER },
            )
            PolicyOption(
                selected = policy == TzPolicy.FIXED_INSTANT,
                title = "Fixed moment",
                detail = "A real moment in one zone (a call at 9:00 IST). Rings at the matching local time wherever I am.",
                onSelect = { policy = TzPolicy.FIXED_INSTANT },
            )

            if (policy == TzPolicy.FIXED_INSTANT) {
                OutlinedTextField(
                    value = zoneText,
                    onValueChange = { zoneText = it },
                    label = { Text("Zone (IANA ID)") },
                    singleLine = true,
                    isError = TimeEngine.zoneOrNull(zoneText) == null,
                    supportingText = { Text("e.g. Asia/Kolkata, Europe/London") },
                    modifier = Modifier.fillMaxWidth(),
                )
                ChipRow {
                    (listOf(userZone.id) + QUICK_ZONES).distinct().forEach { id ->
                        FilterChip(
                            selected = zoneText == id,
                            onClick = { zoneText = id },
                            label = { Text(id.substringAfterLast('/').replace('_', ' ')) },
                        )
                    }
                }
            }

            Text("Repeat", style = MaterialTheme.typography.titleSmall)
            ChipRow {
                RepeatChoice.entries.forEach { c ->
                    FilterChip(selected = repeat == c, onClick = { repeat = c }, label = { Text(c.label) })
                }
            }
            if (repeat == RepeatChoice.CUSTOM) {
                OutlinedTextField(
                    value = customRule,
                    onValueChange = { customRule = it },
                    label = { Text("RRULE") },
                    singleLine = true,
                    isError = customError != null,
                    supportingText = {
                        Text(customError ?: "FREQ=DAILY|WEEKLY|MONTHLY; INTERVAL; BYDAY (weekly); UNTIL. e.g. FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,TH")
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Text("Re-ring if not acknowledged", style = MaterialTheme.typography.titleSmall)
            ChipRow {
                ESCALATION_CHOICES.forEach { m ->
                    FilterChip(
                        selected = escalation == m,
                        onClick = { escalation = m },
                        label = { Text(if (m == 0) "Off" else "Every $m min") },
                    )
                }
            }
            Text(
                if (escalation == 0) {
                    "Rings once. Marked missed after ${AlarmEngine.NO_ESCALATION_MISS_MS / 60_000} minutes without Done or Snooze."
                } else {
                    "Rings again every $escalation min, up to ${AlarmEngine.MAX_REFIRES} more times, then it's marked missed."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            PreviewLine(date, time, policy, zoneText, userZone, is24h)

            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            Button(
                enabled = !saving && customError == null,
                onClick = {
                    saving = true
                    error = null
                    vm.save(
                        TaskDraft(
                            id = existing?.id,
                            title = title,
                            localTime = date.atTime(time),
                            tzPolicy = policy,
                            anchorTz = if (policy == TzPolicy.FIXED_INSTANT) zoneText.trim() else userZone.id,
                            rrule = rruleFor(repeat, date, customRule),
                            escalationMinutes = escalation,
                        ),
                    ) { err ->
                        saving = false
                        if (err == null) onClose() else error = err
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save") }
        }
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun PolicyOption(selected: Boolean, title: String, detail: String, onSelect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().selectable(selected = selected, onClick = onSelect),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Column(Modifier.padding(top = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Shows exactly when it will ring, after Dhruv's DST policy, in the zone the phone is in now. */
@Composable
private fun PreviewLine(
    date: LocalDate,
    time: LocalTime,
    policy: TzPolicy,
    zoneText: String,
    userZone: ZoneId,
    is24h: Boolean,
) {
    val zone = if (policy == TzPolicy.FIXED_INSTANT) TimeEngine.zoneOrNull(zoneText) else userZone
    val text = if (zone == null) {
        "Pick a valid zone to see when this rings."
    } else {
        val at = TimeEngine.resolve(date.atTime(time), zone)
        val asked = time.truncatedTo(ChronoUnit.MINUTES)
        val actual = at.atZone(zone).toLocalTime().truncatedTo(ChronoUnit.MINUTES)
        val dstNote = if (actual != asked) " (that clock time doesn't exist that day because of a DST change, so it moves forward)" else ""
        "Rings at ${TimeEngine.timeWithLabel(at, userZone, is24h)} on ${at.atZone(userZone).toLocalDate()} where you are now$dstNote."
    }
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
