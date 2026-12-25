package com.sahruday.dhruv.time

import com.sahruday.dhruv.data.OccurrenceLog
import com.sahruday.dhruv.data.Task
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Morning briefing (Phase 5), pure so it can be unit-tested across zones:
 *  - [decide]: when it's due, at the briefing time in the user's *current* zone;
 *  - [content]: pending (today) + missed items as phone lines, a short summary, and the text read aloud.
 */
object Briefing {
    /** A briefing posts only within this long after its time (phone off all morning → skip to tomorrow). */
    const val WINDOW_MS = 3 * 60 * 60_000L
    /** No second briefing within this long of the last one (e.g. a short hop west the same morning). */
    const val MIN_GAP_MS = 8 * 60 * 60_000L
    /** Keep the notification summary within this. */
    const val SUMMARY_MAX = 90

    data class Decision(val post: Boolean, val nextAtUtc: Long)

    /**
     * @param lastUtc when the previous briefing was posted (null = never).
     * Uses instants, not dates, so travel works both ways: 7:30 AM in New York is 10.5 h after 7:30 AM in
     * India on the same date and gets its own briefing; a same-morning hop to London (5.5 h) doesn't.
     */
    fun decide(nowUtc: Long, zone: ZoneId, time: LocalTime, lastUtc: Long?): Decision {
        val today = Instant.ofEpochMilli(nowUtc).atZone(zone).toLocalDate()
        val todayAt = at(today, time, zone)
        val tomorrowAt = at(today.plusDays(1), time, zone)
        if (nowUtc < todayAt) return Decision(false, todayAt)
        val fresh = lastUtc == null || todayAt - lastUtc >= MIN_GAP_MS
        val inWindow = nowUtc - todayAt <= WINDOW_MS
        return Decision(fresh && inWindow, tomorrowAt)
    }

    fun at(date: LocalDate, time: LocalTime, zone: ZoneId): Long = TimeEngine.resolve(date.atTime(time), zone).toEpochMilli()

    data class Item(val task: Task, val at: Instant)

    data class Content(
        /** Short summary: the notification text. */
        val summary: String,
        /** One line per item, for the expanded phone notification. */
        val lines: List<String>,
        /** Read aloud with text-to-speech. */
        val speech: String,
    )

    /** Active tasks whose next ring falls on [today] in [zone], earliest first. */
    fun todays(active: List<Task>, zone: ZoneId, today: LocalDate): List<Item> =
        active.map { Item(it, TimeEngine.fireInstant(it, zone)) }
            .filter { it.at.atZone(zone).toLocalDate() == today }
            .sortedBy { it.at }

    fun content(missed: List<OccurrenceLog>, today: List<Item>, zone: ZoneId, now: Instant, is24h: Boolean): Content {
        val day = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
        val lines = buildList {
            missed.forEach { m ->
                val z = TimeEngine.zoneOrNull(m.zoneId) ?: zone
                val at = Instant.ofEpochMilli(m.dueUtc)
                add("Missed: ${m.title} — ${day.format(at.atZone(z))} ${TimeEngine.timeWithLabel(at, z, is24h)}")
            }
            today.forEach { add("Today: ${it.task.title} — ${TimeEngine.whenLabel(it.task, it.at, zone, is24h)}") }
        }
        return Content(summary(missed, today, zone, is24h), lines, speech(missed, today, zone, now))
    }

    fun summary(missed: List<OccurrenceLog>, today: List<Item>, zone: ZoneId, is24h: Boolean): String {
        if (missed.isEmpty() && today.isEmpty()) return "Dhruv · Briefing: nothing missed, nothing today"
        val counts = listOfNotNull(
            "${today.size} today".takeIf { today.isNotEmpty() || missed.isNotEmpty() },
            "${missed.size} missed".takeIf { missed.isNotEmpty() },
        ).joinToString(", ")
        val base = "Dhruv · Briefing: $counts"
        val next = today.firstOrNull() ?: return base
        val time = TimeEngine.timeFormatter(is24h).format(next.at.atZone(zone))
        val room = SUMMARY_MAX - base.length - " · next $time ".length
        if (room < 4) return base
        val title = if (next.task.title.length > room) next.task.title.take(room - 1).trimEnd() + "…" else next.task.title
        return "$base · next $time $title"
    }

    private val spokenTime = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    /** "9:00 PM" reads as "nine PM"; drop ":00" so TTS doesn't say "nine oh-oh". */
    fun speakTime(at: Instant, zone: ZoneId): String = spokenTime.format(at.atZone(zone)).replace(":00", "")

    fun speech(missed: List<OccurrenceLog>, today: List<Item>, zone: ZoneId, now: Instant): String {
        val hour = now.atZone(zone).hour
        val greeting = when {
            hour < 12 -> "Good morning."
            hour < 17 -> "Good afternoon."
            else -> "Good evening."
        }
        val parts = mutableListOf("$greeting Here's your Dhruv briefing.")
        if (missed.isNotEmpty()) {
            val items = missed.joinToString("; ") { m ->
                val z = TimeEngine.zoneOrNull(m.zoneId) ?: zone
                val at = Instant.ofEpochMilli(m.dueUtc)
                "${m.title}, ${relativeDay(at.atZone(z).toLocalDate(), now.atZone(zone).toLocalDate())} at ${speakTime(at, z)}"
            }
            parts += "You missed ${count(missed.size, "item")}: $items."
        }
        parts += if (today.isEmpty()) {
            "Nothing is scheduled for today."
        } else {
            "Today you have ${count(today.size, "item")}: " +
                today.joinToString("; ") { "${it.task.title} at ${speakTime(it.at, zone)}" } + "."
        }
        return parts.joinToString(" ")
    }

    private fun relativeDay(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "today"
        today.minusDays(1) -> "yesterday"
        else -> "on " + DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH).format(date)
    }

    private fun count(n: Int, noun: String) = "$n $noun${if (n == 1) "" else "s"}"
}
