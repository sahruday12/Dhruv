package com.sahruday.dhruv.agent

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.text.format.DateFormat
import com.sahruday.dhruv.alarm.AlarmEngine
import com.sahruday.dhruv.alarm.TaskDraft
import com.sahruday.dhruv.data.DhruvDatabase
import com.sahruday.dhruv.data.TaskStatus
import com.sahruday.dhruv.data.TzPolicy
import com.sahruday.dhruv.time.Rrule
import com.sahruday.dhruv.time.TimeEngine
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.Calendar

private val DAYS = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

private fun parseLocalDateTime(text: String): LocalDateTime = try {
    LocalDateTime.parse(text.trim().removeSuffix("Z").take(19).let { if (it.length == 16) "$it:00" else it })
} catch (e: DateTimeParseException) {
    throw Args.Invalid("\"$text\" isn't a local date-time like 2026-12-20T17:00.")
}

private fun parseDate(text: String?, zone: ZoneId): LocalDate = when (val t = text?.trim()?.lowercase()) {
    null, "", "today" -> LocalDate.now(zone)
    "tomorrow" -> LocalDate.now(zone).plusDays(1)
    else -> try {
        LocalDate.parse(t.take(10))
    } catch (e: DateTimeParseException) {
        throw Args.Invalid("\"$text\" isn't a date like 2026-12-20.")
    }
}

class SetAlarmTool : Tool {
    override val name = "set_alarm"
    override val description = "Set an alarm in the phone's Clock app (for \"wake me at 6\"). Use create_reminder for reminders about tasks."
    override val parameters = Schema.obj(
        "time" to Schema.string("24-hour local time HH:MM"),
        "label" to Schema.string("Short alarm label"),
        "days" to Schema.stringArray("Repeat days; empty for a one-time alarm", DAYS),
        required = listOf("time"),
    )

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val a = Args(args)
        val time = try {
            LocalTime.parse(a.string("time").take(5))
        } catch (e: DateTimeParseException) {
            return failed("Time must be HH:MM (24-hour).")
        }
        val days = a.stringList("days").map { d ->
            val i = DAYS.indexOf(d.lowercase().take(3))
            if (i < 0) return failed("Unknown day \"$d\".")
            // Calendar.MONDAY = 2 ... Calendar.SUNDAY = 1
            if (i == 6) Calendar.SUNDAY else Calendar.MONDAY + i
        }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, time.hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, time.minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        a.optString("label")?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        if (days.isNotEmpty()) intent.putExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
        if (intent.resolveActivity(ctx.context.packageManager) == null) return failed("No clock app on this phone accepts alarms.")
        ctx.startActivity(intent)
        return ok("Alarm set in the Clock app for ${time}${if (days.isEmpty()) "" else " on ${a.stringList("days").joinToString()}"}.")
    }
}

class SetTimerTool : Tool {
    override val name = "set_timer"
    override val description = "Start a countdown timer in the phone's Clock app."
    override val parameters = Schema.obj(
        "seconds" to Schema.integer("Length in seconds", 1, 86_400),
        "label" to Schema.string("Short timer label"),
        required = listOf("seconds"),
    )

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val a = Args(args)
        val seconds = a.int("seconds", 1..86_400)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        a.optString("label")?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        if (intent.resolveActivity(ctx.context.packageManager) == null) return failed("No clock app on this phone accepts timers.")
        ctx.startActivity(intent)
        return ok("Timer started for $seconds seconds.")
    }
}

class CreateReminderTool : Tool {
    override val name = "create_reminder"
    override val description = "Create a Dhruv reminder that rings at a time (exact alarm, works offline). " +
        "Without a timezone it follows the owner (rings at that wall-clock time wherever they are). " +
        "With a timezone it is a fixed instant in that zone (e.g. calling family at 9 PM IST)."
    override val parameters = Schema.obj(
        "title" to Schema.string("What to remind about"),
        "datetime" to Schema.string("Local date-time of the first ring, YYYY-MM-DDTHH:MM"),
        "timezone" to Schema.string("IANA zone ID only if the owner named a zone, e.g. Asia/Kolkata"),
        "repeat" to Schema.string("How it repeats", listOf("none", "daily", "weekdays", "weekly", "monthly")),
        "re_ring_minutes" to Schema.integer("Ring again every N minutes until answered; 0 = ring once", 0, 60),
        required = listOf("title", "datetime"),
    )

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val a = Args(args)
        val local = parseLocalDateTime(a.string("datetime"))
        val zone = a.optString("timezone")?.let {
            TimeEngine.zoneOrNull(it) ?: return failed("Unknown time zone \"$it\". Use an IANA ID like Asia/Kolkata.")
        }
        val rrule = when (a.optString("repeat")?.lowercase() ?: "none") {
            "none" -> null
            "daily" -> Rrule.DAILY.toString()
            "weekdays" -> Rrule.WEEKDAYS.toString()
            "weekly" -> Rrule.weeklyOn(local.dayOfWeek).toString()
            "monthly" -> Rrule.monthly().toString()
            else -> return failed("repeat must be none, daily, weekdays, weekly or monthly.")
        }
        val draft = TaskDraft(
            id = null,
            title = a.string("title"),
            localTime = local,
            tzPolicy = if (zone == null) TzPolicy.FOLLOW_USER else TzPolicy.FIXED_INSTANT,
            anchorTz = (zone ?: ZoneId.systemDefault()).id,
            rrule = rrule,
            escalationMinutes = a.optInt("re_ring_minutes", 0..60) ?: AlarmEngine.DEFAULT_ESCALATION_MINUTES,
        )
        AlarmEngine.upsert(ctx.context, draft)?.let { return failed(it) }
        val task = DhruvDatabase.get(ctx.context).taskDao().active()
            .filter { it.title == draft.title.trim() }.maxByOrNull { it.createdUtc }
        val desc = task?.let { TimeEngine.describe(it, ZoneId.systemDefault(), DateFormat.is24HourFormat(ctx.context)) }
        return ok("Reminder saved.", "id" to task?.id, "when" to desc)
    }
}

class ListRemindersTool : Tool {
    override val name = "list_reminders"
    override val description = "List Dhruv reminders due in a date range (and recently missed ones). Use for \"what's on my schedule\"."
    override val parameters = Schema.obj(
        "from_date" to Schema.string("First day, YYYY-MM-DD (default today)"),
        "to_date" to Schema.string("Last day, YYYY-MM-DD (default same as from_date)"),
        required = emptyList(),
    )

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val a = Args(args)
        val zone = ZoneId.systemDefault()
        val from = parseDate(a.optString("from_date"), zone)
        val to = a.optString("to_date")?.let { parseDate(it, zone) } ?: from
        if (to < from) return failed("to_date is before from_date.")
        val start = from.atStartOfDay(zone).toInstant()
        val end = to.plusDays(1).atStartOfDay(zone).toInstant()
        val is24h = DateFormat.is24HourFormat(ctx.context)
        val db = DhruvDatabase.get(ctx.context)
        val items = JSONArray()
        db.taskDao().active()
            .map { it to TimeEngine.dueInstant(it, zone) }
            .filter { (_, due) -> due >= start && due < end }
            .sortedBy { it.second }
            .forEach { (t, _) ->
                items.put(
                    JSONObject().put("id", t.id).put("title", t.title)
                        .put("when", TimeEngine.describe(t, zone, is24h))
                        .put("status", if (t.isRinging) "ringing" else t.status.name.lowercase()),
                )
            }
        val missed = JSONArray()
        db.occurrenceDao().unbriefedMissed().take(10).forEach {
            missed.put(
                JSONObject().put("title", it.title)
                    .put("was_due", TimeEngine.timeWithLabel(Instant.ofEpochMilli(it.dueUtc), zone, is24h)),
            )
        }
        return ToolOutcome.Done(
            result("ok", null, "from" to from.toString(), "to" to to.toString(), "reminders" to items, "recently_missed" to missed),
        )
    }
}

class CompleteReminderTool : Tool {
    override val name = "complete_reminder"
    override val description = "Mark a reminder's current occurrence as done (only when the owner says they did it). Get the id from list_reminders."
    override val parameters = Schema.obj("id" to Schema.integer("Reminder id", 1))

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val id = Args(args).int("id", 1..Int.MAX_VALUE).toLong()
        val task = DhruvDatabase.get(ctx.context).taskDao().get(id)
        if (task == null || task.status == TaskStatus.DONE) return failed("No open reminder with id $id.")
        return ToolOutcome.NeedsApproval(ConfirmCard("Mark \u201C${task.title}\u201D done?", "Only this occurrence.", "Mark done", Approval.TAP)) {
            AlarmEngine.markDone(ctx.context, id)
            result("ok", "Marked \u201C${task.title}\u201D done.")
        }
    }
}

class DeleteReminderTool : Tool {
    override val name = "delete_reminder"
    override val description = "Delete a reminder for good (all future occurrences). Needs the owner's fingerprint. Get the id from list_reminders."
    override val parameters = Schema.obj("id" to Schema.integer("Reminder id", 1))

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val id = Args(args).int("id", 1..Int.MAX_VALUE).toLong()
        val task = DhruvDatabase.get(ctx.context).taskDao().get(id) ?: return failed("No reminder with id $id.")
        return ToolOutcome.NeedsApproval(
            ConfirmCard("Delete \u201C${task.title}\u201D?", "Removes it and every repeat. This can't be undone.", "Delete", Approval.FINGERPRINT),
        ) {
            AlarmEngine.delete(ctx.context, id)
            result("ok", "Deleted \u201C${task.title}\u201D.")
        }
    }
}

class AddCalendarEventTool : Tool {
    override val name = "add_calendar_event"
    override val description = "Open the calendar app with a new event filled in; the owner saves it there."
    override val parameters = Schema.obj(
        "title" to Schema.string("Event title"),
        "start" to Schema.string("Local start YYYY-MM-DDTHH:MM"),
        "end" to Schema.string("Local end YYYY-MM-DDTHH:MM (default one hour after start)"),
        "location" to Schema.string("Place, if any"),
        required = listOf("title", "start"),
    )

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val a = Args(args)
        val zone = ZoneId.systemDefault()
        val start = parseLocalDateTime(a.string("start"))
        val end = a.optString("end")?.let(::parseLocalDateTime) ?: start.plusHours(1)
        if (!end.isAfter(start)) return failed("The end must be after the start.")
        val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, a.string("title"))
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.atZone(zone).toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end.atZone(zone).toInstant().toEpochMilli())
        a.optString("location")?.let { intent.putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
        if (intent.resolveActivity(ctx.context.packageManager) == null) return failed("No calendar app on this phone.")
        ctx.startActivity(intent)
        return ok("The calendar app is open with the event filled in. Tap Save there.")
    }
}

class ReadCalendarTool : Tool {
    override val name = "read_calendar"
    override val description = "Read calendar events (Google Calendar etc.) for one day."
    override val parameters = Schema.obj("date" to Schema.string("YYYY-MM-DD, or today / tomorrow"), required = emptyList())

    override suspend fun run(args: JSONObject, ctx: ToolContext): ToolOutcome {
        val zone = ZoneId.systemDefault()
        val day = parseDate(Args(args).optString("date"), zone)
        if (!ctx.requestPermissions(listOf(Manifest.permission.READ_CALENDAR))) {
            return failed("Calendar permission was denied.")
        }
        val begin = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, begin)
            ContentUris.appendId(it, end)
        }.build()
        val is24h = DateFormat.is24HourFormat(ctx.context)
        val events = JSONArray()
        ctx.context.contentResolver.query(
            uri,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION),
            null, null, CalendarContract.Instances.BEGIN + " ASC",
        )?.use { c ->
            while (c.moveToNext() && events.length() < 30) {
                val allDay = c.getInt(3) == 1
                val o = JSONObject().put("title", c.getString(0) ?: "(no title)")
                if (allDay) {
                    o.put("time", "all day")
                } else {
                    o.put("time", TimeEngine.timeWithLabel(Instant.ofEpochMilli(c.getLong(1)), zone, is24h) +
                        " – " + TimeEngine.timeWithLabel(Instant.ofEpochMilli(c.getLong(2)), zone, is24h))
                }
                c.getString(4)?.takeIf { it.isNotBlank() }?.let { o.put("location", it) }
                events.put(o)
            }
        }
        return ToolOutcome.Done(result("ok", null, "date" to day.toString(), "events" to events))
    }
}
