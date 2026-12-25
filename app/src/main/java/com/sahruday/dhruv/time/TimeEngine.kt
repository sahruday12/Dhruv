package com.sahruday.dhruv.time

import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.data.TzPolicy
import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

object TimeEngine {

    /**
     * Wall-clock -> instant with Dhruv's explicit DST policy:
     *  - gap (the time doesn't exist; clocks jump forward): shift forward by the gap length
     *    (02:30 in a 1-hour gap rings at 03:30 new time);
     *  - fold (the time happens twice; clocks go back): the first occurrence (the earlier instant).
     */
    fun resolve(local: LocalDateTime, zone: ZoneId): Instant {
        val rules = zone.rules
        val offsets = rules.getValidOffsets(local)
        return when (offsets.size) {
            1 -> local.toInstant(offsets[0])
            0 -> {
                val transition = requireNotNull(rules.getTransition(local)) { "No transition for gap at $local in $zone" }
                local.plus(transition.duration).toInstant(transition.offsetAfter)
            }
            else -> offsets.minOf { local.toInstant(it) }
        }
    }

    /** When this occurrence is due (ignores snooze). */
    fun dueInstant(task: Task, userZone: ZoneId): Instant = when (task.tzPolicy) {
        TzPolicy.FIXED_INSTANT -> Instant.ofEpochMilli(requireNotNull(task.utcEpoch) { "Fixed task ${task.id} has no utc_epoch" })
        TzPolicy.FOLLOW_USER -> resolve(task.localTime, userZone)
    }

    /** When the phone should ring next (snooze wins). */
    fun fireInstant(task: Task, userZone: ZoneId): Instant =
        task.snoozeUntilUtc?.let(Instant::ofEpochMilli) ?: dueInstant(task, userZone)

    /** Zone an occurrence belongs to, and the zone its RRULE is stepped in. */
    fun occurrenceZone(task: Task, userZone: ZoneId): ZoneId = when (task.tzPolicy) {
        TzPolicy.FIXED_INSTANT -> zoneOrNull(task.anchorTz) ?: userZone
        TzPolicy.FOLLOW_USER -> userZone
    }

    fun zoneOrNull(id: String): ZoneId? = runCatching { ZoneId.of(id.trim()) }.getOrNull()

    /**
     * Same title (case/space-insensitive) + same time + same policy + same repeat = same task.
     * One-off: FOLLOW_USER compares wall-clock date-time, FIXED_INSTANT the UTC instant.
     * Repeating: compares time of day (+ anchor zone for fixed) and the canonical RRULE, so the key
     * stays the same as the series advances.
     */
    fun dedupKey(
        title: String,
        policy: TzPolicy,
        local: LocalDateTime,
        utcEpoch: Long?,
        anchorTz: String,
        rrule: String?,
    ): String {
        val normTitle = title.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        val time = when {
            rrule != null && policy == TzPolicy.FOLLOW_USER -> "tod:${local.toLocalTime()}"
            rrule != null -> "tod:${local.toLocalTime()}@$anchorTz"
            policy == TzPolicy.FOLLOW_USER -> "local:$local"
            else -> "utc:$utcEpoch"
        }
        val raw = "$normTitle|${policy.name}|$time|${rrule.orEmpty()}"
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    /** English AM/PM ("9:00 PM") regardless of locale: en-IN would otherwise give "9:00 pm". */
    fun timeFormatter(is24h: Boolean): DateTimeFormatter =
        DateTimeFormatter.ofPattern(if (is24h) "HH:mm" else "h:mm a", Locale.ENGLISH)

    private val dateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())

    /**
     * An alarm's notification line: "Dhruv · <task> — <time> <zone label>".
     * When a FIXED_INSTANT task's anchor_tz is at a different offset from where you are, both are shown,
     * anchor first: "Dhruv · Call Mom — 9:00 PM IST / 10:30 AM EST".
     * FOLLOW_USER tasks ring at the same clock time wherever you are, so they show only local time.
     */
    fun alertLine(task: Task, userZone: ZoneId, is24h: Boolean): String =
        "Dhruv · ${task.title} — ${whenLabel(task, dueInstant(task, userZone), userZone, is24h)}"

    fun whenLabel(task: Task, at: Instant, userZone: ZoneId, is24h: Boolean): String {
        val local = timeWithLabel(at, userZone, is24h)
        if (task.tzPolicy != TzPolicy.FIXED_INSTANT) return local
        val anchor = zoneOrNull(task.anchorTz) ?: return local
        if (anchor.rules.getOffset(at) == userZone.rules.getOffset(at)) return local
        return "${timeWithLabel(at, anchor, is24h)} / $local"
    }

    fun timeWithLabel(at: Instant, zone: ZoneId, is24h: Boolean): String =
        "${timeFormatter(is24h).format(at.atZone(zone))} ${ZoneLabels.label(zone, at)}"

    fun describeRrule(rrule: String?): String {
        val rule = runCatching { Rrule.parse(rrule) }.getOrNull() ?: return if (rrule.isNullOrBlank()) "" else "repeats"
        val every = if (rule.interval == 1) "" else "every ${rule.interval} "
        val base = when (rule.freq) {
            Rrule.Freq.DAILY -> if (rule.interval == 1) "daily" else "${every}days"
            Rrule.Freq.MONTHLY -> if (rule.interval == 1) "monthly" else "${every}months"
            Rrule.Freq.WEEKLY -> when {
                rule.byDay == Rrule.WEEKDAYS.byDay && rule.interval == 1 -> "weekdays"
                rule.byDay.isEmpty() -> if (rule.interval == 1) "weekly" else "${every}weeks"
                else -> (if (rule.interval == 1) "weekly on " else "${every}weeks on ") +
                    rule.byDay.sortedBy(DayOfWeek::getValue).joinToString(", ") { it.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
            }
        }
        return base + (rule.until?.let { " until $it" } ?: "")
    }

    /** One-line description for the task list. */
    fun describe(task: Task, userZone: ZoneId, is24h: Boolean): String {
        val due = dueInstant(task, userZone)
        val base = when (task.tzPolicy) {
            TzPolicy.FOLLOW_USER ->
                "${dateFormatter.format(due.atZone(userZone))} · ${timeWithLabel(due, userZone, is24h)} · follows you"
            TzPolicy.FIXED_INSTANT -> {
                val anchor = zoneOrNull(task.anchorTz) ?: userZone
                val there = "${dateFormatter.format(due.atZone(anchor))} · ${timeWithLabel(due, anchor, is24h)}"
                if (anchor.rules.getOffset(due) == userZone.rules.getOffset(due)) {
                    "$there · fixed"
                } else {
                    "$there (${timeWithLabel(due, userZone, is24h)} here) · fixed"
                }
            }
        }
        val repeat = describeRrule(task.rrule).let { if (it.isEmpty()) "" else " · $it" }
        val snooze = task.snoozeUntilUtc?.let {
            " · snoozed to ${timeFormatter(is24h).format(Instant.ofEpochMilli(it).atZone(userZone))}"
        } ?: ""
        return base + repeat + snooze
    }
}
