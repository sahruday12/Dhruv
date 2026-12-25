package com.sahruday.dhruv.ui

import android.app.Application
import android.text.format.DateFormat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sahruday.dhruv.data.DhruvDatabase
import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.data.TaskStatus
import com.sahruday.dhruv.data.TzPolicy
import com.sahruday.dhruv.time.Overlap
import com.sahruday.dhruv.time.TimeEngine
import com.sahruday.dhruv.time.ZoneLabels
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One row of the Today / Calendar lists. */
data class TaskRowUi(
    val task: Task,
    val atUtc: Long,
    /** "11:30" */
    val time: String,
    /** "AM", or "" on a 24-hour clock. */
    val meridiem: String,
    val title: String,
    val follows: Boolean,
    /** Extra detail, e.g. "5:30 PM IST at home" for a fixed task in another zone, or the repeat rule. */
    val detail: String?,
    val ringing: Boolean,
    val snoozed: Boolean,
)

data class DayGroupUi(val label: String, val rows: List<TaskRowUi>)

data class HomeUiState(
    val greeting: String = "",
    val date: String = "",
    /** "Asia/Kolkata · IST · 10:42 AM" */
    val zoneChip: String = "",
    val today: List<TaskRowUi> = emptyList(),
    val missed: List<Task> = emptyList(),
    /** Next items after today, shown when today is empty or short. */
    val upcoming: List<DayGroupUi> = emptyList(),
    /** Next 14 days, for the Calendar tab. */
    val calendar: List<DayGroupUi> = emptyList(),
    /** The next thing that will ring. */
    val next: Task? = null,
)

/** Today and Calendar tabs: real tasks from Room, re-labelled every 20 s and whenever the zone changes. */
class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val clock = MutableStateFlow(System.currentTimeMillis())

    init {
        viewModelScope.launch {
            while (isActive) {
                delay(20_000 - System.currentTimeMillis() % 20_000)
                clock.value = System.currentTimeMillis()
            }
        }
    }

    /** Call on resume: the zone or 12/24-hour setting may have changed while away. */
    fun tick() {
        clock.value = System.currentTimeMillis()
    }

    val state: StateFlow<HomeUiState> = combine(DhruvDatabase.get(app).taskDao().observeAll(), clock) { tasks, now ->
        build(tasks, now, ZoneId.systemDefault(), DateFormat.is24HourFormat(getApplication()))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    companion object {
        private val dateFmt = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault())
        private val dayFmt = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.getDefault())

        fun greeting(hour: Int): String = when (hour) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..21 -> "Good evening"
            else -> "Good night"
        }

        fun build(tasks: List<Task>, now: Long, zone: ZoneId, is24h: Boolean): HomeUiState {
            val here = Instant.ofEpochMilli(now).atZone(zone)
            val today = here.toLocalDate()
            val active = tasks.filter { it.isActive }
            fun row(task: Task, at: Long) = rowOf(task, at, zone, is24h)

            val todayRows = Overlap.inRange(active, today, today, zone, now).map { (t, at) -> row(t, at) }
            val days = groups(active, today.plusDays(1), today.plusDays(13), zone, now, is24h)
            val calendar = buildList {
                if (todayRows.isNotEmpty()) add(DayGroupUi("Today · ${dayFmt.format(here)}", todayRows))
                addAll(days)
            }
            return HomeUiState(
                greeting = "${greeting(here.hour)}, Sahruday",
                date = dateFmt.format(here),
                zoneChip = "${zone.id} · ${ZoneLabels.label(zone, here.toInstant())} · ${TimeEngine.timeFormatter(is24h).format(here)}",
                today = todayRows,
                missed = tasks.filter { it.status == TaskStatus.MISSED },
                upcoming = days.take(3),
                calendar = calendar,
                next = active.minByOrNull { TimeEngine.fireInstant(it, zone) },
            )
        }

        private fun groups(tasks: List<Task>, from: LocalDate, to: LocalDate, zone: ZoneId, now: Long, is24h: Boolean): List<DayGroupUi> {
            val tomorrow = from
            return generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.mapNotNull { day ->
                val rows = Overlap.inRange(tasks, day, day, zone, now).map { (t, at) -> rowOf(t, at, zone, is24h) }
                if (rows.isEmpty()) null else {
                    val label = if (day == tomorrow) "Tomorrow · ${dayFmt.format(day)}" else dayFmt.format(day)
                    DayGroupUi(label, rows)
                }
            }.toList()
        }

        fun rowOf(task: Task, atUtc: Long, zone: ZoneId, is24h: Boolean): TaskRowUi {
            val at = Instant.ofEpochMilli(atUtc)
            val local: ZonedDateTime = at.atZone(zone)
            val time = if (is24h) DateTimeFormatter.ofPattern("HH:mm").format(local) else DateTimeFormatter.ofPattern("h:mm").format(local)
            val meridiem = if (is24h) "" else DateTimeFormatter.ofPattern("a", Locale.ENGLISH).format(local).uppercase()
            val anchor = TimeEngine.zoneOrNull(task.anchorTz)
            val elsewhere = task.tzPolicy == TzPolicy.FIXED_INSTANT && anchor != null && anchor.rules.getOffset(at) != zone.rules.getOffset(at)
            val repeat = TimeEngine.describeRrule(task.rrule).takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() }
            val detail = listOfNotNull(
                if (elsewhere) "${TimeEngine.timeWithLabel(at, anchor!!, is24h)} in ${anchor.id.substringAfterLast('/').replace('_', ' ')}" else null,
                repeat,
            ).joinToString(" · ").ifEmpty { null }
            return TaskRowUi(
                task = task,
                atUtc = atUtc,
                time = time,
                meridiem = meridiem,
                title = task.title,
                follows = task.tzPolicy == TzPolicy.FOLLOW_USER,
                detail = detail,
                ringing = task.isRinging,
                snoozed = task.status == TaskStatus.SNOOZED,
            )
        }
    }
}
