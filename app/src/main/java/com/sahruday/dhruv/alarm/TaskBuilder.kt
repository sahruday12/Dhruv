package com.sahruday.dhruv.alarm

import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.data.TaskStatus
import com.sahruday.dhruv.data.TzPolicy
import com.sahruday.dhruv.time.Rrule
import com.sahruday.dhruv.time.Schedule
import com.sahruday.dhruv.time.TimeEngine
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Pure draft -> Task conversion (validation, first occurrence, DST resolution, dedup key).
 * Used by AlarmEngine.upsert and by the assistant's confirmation card, so the preview is exactly what gets saved.
 */
object TaskBuilder {
    sealed interface Result {
        data class Ok(val task: Task) : Result
        data class Error(val message: String) : Result
    }

    fun build(draft: TaskDraft, existing: Task?, userZone: ZoneId, now: Long): Result {
        val title = draft.title.trim()
        if (title.isEmpty()) return Result.Error("Give the task a name.")
        if (draft.escalationMinutes !in 0..60) return Result.Error("Re-ring interval must be 0 to 60 minutes.")
        val anchorZone = when (draft.tzPolicy) {
            TzPolicy.FIXED_INSTANT -> TimeEngine.zoneOrNull(draft.anchorTz)
                ?: return Result.Error("Unknown time zone \"${draft.anchorTz}\". Use an IANA ID like Asia/Kolkata.")
            TzPolicy.FOLLOW_USER -> userZone
        }
        val rule = try {
            Rrule.parse(draft.rrule)
        } catch (e: IllegalArgumentException) {
            return Result.Error("Repeat rule: ${e.message}")
        }

        val seriesStart = draft.localTime.toLocalDate()
        val timeOfDay = draft.localTime.toLocalTime().truncatedTo(ChronoUnit.SECONDS)
        // The start date itself may not match the rule (e.g. weekdays starting on a Saturday).
        val firstDate = if (rule == null) seriesStart else {
            rule.nextDate(seriesStart.minusDays(1), seriesStart) ?: return Result.Error("That repeat rule never occurs.")
        }
        val local = firstDate.atTime(timeOfDay)
        val dueUtc = TimeEngine.resolve(local, anchorZone).toEpochMilli()
        if (rule == null && dueUtc <= now) return Result.Error("That time has already passed.")

        val ruleText = rule?.toString()
        val utcEpoch = if (draft.tzPolicy == TzPolicy.FIXED_INSTANT) dueUtc else null
        val task = Task(
            id = existing?.id ?: 0,
            uid = existing?.uid ?: UUID.randomUUID().toString(),
            title = title,
            tzPolicy = draft.tzPolicy,
            anchorTz = anchorZone.id,
            localTime = local,
            utcEpoch = utcEpoch,
            rrule = ruleText,
            seriesStart = seriesStart,
            status = TaskStatus.PENDING,
            escalationMinutes = draft.escalationMinutes,
            dedupKey = TimeEngine.dedupKey(title, draft.tzPolicy, local, utcEpoch, anchorZone.id, ruleText),
            nextFireUtc = dueUtc,
            createdUtc = existing?.createdUtc ?: now,
            updatedUtc = now,
        )
        if (dueUtc > now) return Result.Ok(task)
        return Schedule.advance(task, userZone, now)?.let { Result.Ok(it) }
            ?: Result.Error("That repeat rule has no future occurrences.")
    }
}
