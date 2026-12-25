package com.sahruday.dhruv.alarm

import android.content.Context
import android.text.format.DateFormat
import com.sahruday.dhruv.data.DhruvDatabase
import com.sahruday.dhruv.data.OccurrenceLog
import com.sahruday.dhruv.data.Outcome
import com.sahruday.dhruv.data.Prefs
import com.sahruday.dhruv.data.Task
import com.sahruday.dhruv.data.TaskStatus
import com.sahruday.dhruv.data.TzPolicy
import com.sahruday.dhruv.notify.BriefingSpeaker
import com.sahruday.dhruv.notify.Notifier
import com.sahruday.dhruv.time.Briefing
import com.sahruday.dhruv.time.Rrule
import com.sahruday.dhruv.time.Schedule
import com.sahruday.dhruv.time.TimeEngine
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the editor hands to the engine. */
data class TaskDraft(
    val id: Long?,
    val title: String,
    val localTime: LocalDateTime,
    val tzPolicy: TzPolicy,
    /** Anchor zone for FIXED_INSTANT; ignored for FOLLOW_USER (the current zone is stored). */
    val anchorTz: String,
    /** RRULE text or null/blank for one-off. */
    val rrule: String?,
    val escalationMinutes: Int,
)

/**
 * The single place that changes task state. Every change ends with reconcile, which:
 *  1. fires due PENDING/SNOOZED tasks (or marks them MISSED when far too late, e.g. phone was off),
 *  2. re-fires ringing tasks every escalation_minutes until acknowledged (max [MAX_REFIRES] times),
 *     then marks them MISSED,
 *  3. posts the morning briefing,
 *  4. re-arms the two system alarms.
 * Acknowledged = Done or Snooze. Missed items are never marked done: they become MISSED and are logged
 * for the next briefing.
 */
object AlarmEngine {
    const val LATE_GRACE_MS = Schedule.LATE_GRACE_MS
    const val MAX_REFIRES = 3
    /** With escalation_minutes = 0 (ring once), how long to wait for an acknowledgement before MISSED. */
    const val NO_ESCALATION_MISS_MS = 30 * 60_000L
    const val BRIEFING_WINDOW_MS = Briefing.WINDOW_MS
    private const val SPEAK_AFTER_MS = 1_700L
    const val DEFAULT_ESCALATION_MINUTES = 5
    private const val MAX_ADVANCE_STEPS = 5_000

    private val lock = Mutex()

    suspend fun reconcile(context: Context, repostRinging: Boolean = false) = lock.withLock {
        reconcileLocked(context.applicationContext, System.currentTimeMillis(), repostRinging)
    }

    /**
     * TIMEZONE_CHANGED handler, debounced against the persisted ZoneId: the system can send it
     * repeatedly (network time updates, boot) without the zone actually changing.
     * Returns true if the zone had changed and everything was recomputed.
     */
    suspend fun onTimeZoneBroadcast(context: Context): Boolean = lock.withLock {
        val app = context.applicationContext
        val current = ZoneId.systemDefault().id
        if (!Schedule.zoneChanged(Prefs(app).lastZoneId, current)) return@withLock false
        reconcileLocked(app, System.currentTimeMillis(), false)
        true
    }

    suspend fun markDone(context: Context, taskId: Long) = lock.withLock {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val dao = DhruvDatabase.get(app).taskDao()
        val task = dao.get(taskId)
        Notifier.cancelTask(app, taskId)
        if (task != null && task.status != TaskStatus.DONE) {
            log(app, task, zone, Outcome.DONE, now)
            dao.update(nextOccurrenceOrEnd(task, zone, now, TaskStatus.DONE))
        }
        reconcileLocked(app, now, false)
    }

    suspend fun snooze(context: Context, taskId: Long, minutes: Long) = lock.withLock {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val dao = DhruvDatabase.get(app).taskDao()
        val task = dao.get(taskId)
        Notifier.cancelTask(app, taskId)
        if (task != null && task.isActive) {
            val until = now + minutes * 60_000L
            dao.update(
                task.copy(
                    status = TaskStatus.SNOOZED,
                    snoozeUntilUtc = until,
                    ringingSinceUtc = null,
                    fireCount = 0,
                    watchBuzzCount = 0,
                    nextFireUtc = until,
                    updatedUtc = now,
                ),
            )
        }
        reconcileLocked(app, now, false)
    }

    /** Create or edit a task. Returns an error message, or null on success. */
    suspend fun upsert(context: Context, draft: TaskDraft): String? = lock.withLock {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val userZone = ZoneId.systemDefault()

        val dao = DhruvDatabase.get(app).taskDao()
        val existing = draft.id?.let { dao.get(it) }
        val task = when (val built = TaskBuilder.build(draft, existing, userZone, now)) {
            is TaskBuilder.Result.Error -> return@withLock built.message
            is TaskBuilder.Result.Ok -> built.task
        }
        dao.findActiveDuplicate(task.dedupKey, draft.id ?: -1L)?.let {
            return@withLock "You already have \"${it.title}\" at that time."
        }

        if (existing == null) {
            dao.insert(task)
        } else {
            Notifier.cancelTask(app, existing.id)
            dao.update(task)
        }
        reconcileLocked(app, now, false)
        null
    }

    suspend fun delete(context: Context, taskId: Long) = lock.withLock {
        val app = context.applicationContext
        val db = DhruvDatabase.get(app)
        val now = System.currentTimeMillis()
        Notifier.cancelTask(app, taskId)
        db.taskDao().delete(taskId)
        reconcileLocked(app, now, false)
    }

    /** Posts the briefing immediately (from the app), without changing today's scheduled briefing. */
    suspend fun briefingNow(context: Context) = lock.withLock {
        val app = context.applicationContext
        postBriefing(app, Prefs(app), ZoneId.systemDefault(), System.currentTimeMillis(), manual = true)
    }

    // ---------------------------------------------------------------------------------------------

    private suspend fun reconcileLocked(app: Context, now: Long, repostRinging: Boolean) {
        val dao = DhruvDatabase.get(app).taskDao()
        val userZone = ZoneId.systemDefault()
        val prefs = Prefs(app)
        prefs.lastZoneId = userZone.id

        var nextAlarm: Long? = null
        var nextHousekeeping: Long? = null
        fun alarmAt(t: Long) {
            nextAlarm = nextAlarm?.let { minOf(it, t) } ?: t
        }
        fun housekeepingAt(t: Long) {
            nextHousekeeping = nextHousekeeping?.let { minOf(it, t) } ?: t
        }
        fun scheduleIfActive(t: Task) {
            if (t.isActive) t.nextFireUtc?.let { alarmAt(it) }
        }

        for (task in dao.active()) {
            if (task.ringingSinceUtc != null) {
                handleRinging(app, task, userZone, now, repostRinging, ::housekeepingAt, ::scheduleIfActive)
                continue
            }
            val fire = TimeEngine.fireInstant(task, userZone).toEpochMilli()
            val current = if (task.nextFireUtc != fire) task.copy(nextFireUtc = fire).also { dao.update(it) } else task
            when (val decision = Schedule.decide(current, userZone, now)) {
                is Schedule.Decision.Arm -> alarmAt(decision.atUtc)
                Schedule.Decision.Ring -> {
                    val ringing = firstFire(app, current, userZone, now)
                    housekeepingAt(nextEscalationCheck(ringing))
                }
                Schedule.Decision.Miss -> scheduleIfActive(miss(app, current, userZone, now))
            }
        }

        housekeepingAt(briefingStep(app, prefs, userZone, now))
        AlarmScheduler.apply(app, nextAlarm, nextHousekeeping)
    }

    private suspend fun handleRinging(
        app: Context,
        task: Task,
        userZone: ZoneId,
        now: Long,
        repost: Boolean,
        housekeepingAt: (Long) -> Unit,
        scheduleIfActive: (Task) -> Unit,
    ) {
        val since = requireNotNull(task.ringingSinceUtc)
        if (task.escalationMinutes <= 0) {
            val missAt = since + NO_ESCALATION_MISS_MS
            if (now >= missAt) {
                scheduleIfActive(miss(app, task, userZone, now))
                return
            }
            if (repost) Notifier.showRinging(app, task, userZone)
            housekeepingAt(missAt)
        } else {
            val step = task.escalationMinutes * 60_000L
            val slot = ((now - since) / step).toInt() // 0 = first ring window, 1..MAX_REFIRES = escalations
            if (slot > MAX_REFIRES) {
                scheduleIfActive(miss(app, task, userZone, now))
                return
            }
            if (slot + 1 > task.fireCount) {
                val current = task.copy(fireCount = slot + 1, updatedUtc = now)
                DhruvDatabase.get(app).taskDao().update(current)
                Notifier.showRinging(app, current, userZone)
            } else if (repost) {
                Notifier.showRinging(app, task, userZone)
            }
            housekeepingAt(since + step * (slot + 1))
        }
    }

    private fun nextEscalationCheck(task: Task): Long {
        val since = requireNotNull(task.ringingSinceUtc)
        return if (task.escalationMinutes <= 0) since + NO_ESCALATION_MISS_MS else since + task.escalationMinutes * 60_000L
    }

    private suspend fun firstFire(app: Context, task: Task, userZone: ZoneId, now: Long): Task {
        val ringing = task.copy(
            status = TaskStatus.PENDING,
            ringingSinceUtc = now,
            fireCount = 1,
            watchBuzzCount = 0,
            snoozeUntilUtc = null,
            updatedUtc = now,
        )
        DhruvDatabase.get(app).taskDao().update(ringing)
        Notifier.showRinging(app, ringing, userZone)
        return ringing
    }

    private suspend fun miss(app: Context, task: Task, userZone: ZoneId, now: Long): Task {
        log(app, task, userZone, Outcome.MISSED, now)
        Notifier.cancelTask(app, task.id)
        val after = nextOccurrenceOrEnd(task, userZone, now, TaskStatus.MISSED)
        DhruvDatabase.get(app).taskDao().update(after)
        return after
    }

    /** Recurring: move to the next occurrence. One-off or series ended: terminal [endStatus]. */
    private fun nextOccurrenceOrEnd(task: Task, userZone: ZoneId, now: Long, endStatus: TaskStatus): Task =
        advance(task, userZone, now) ?: task.copy(
            status = endStatus,
            snoozeUntilUtc = null,
            ringingSinceUtc = null,
            fireCount = 0,
            watchBuzzCount = 0,
            nextFireUtc = null,
            updatedUtc = now,
        )

    private fun advance(task: Task, userZone: ZoneId, now: Long): Task? = Schedule.advance(task, userZone, now)

    private suspend fun log(app: Context, task: Task, userZone: ZoneId, outcome: Outcome, now: Long) {
        DhruvDatabase.get(app).occurrenceDao().insert(
            OccurrenceLog(
                taskId = task.id,
                title = task.title,
                dueUtc = TimeEngine.dueInstant(task, userZone).toEpochMilli(),
                zoneId = TimeEngine.occurrenceZone(task, userZone).id,
                outcome = outcome,
                recordedUtc = now,
            ),
        )
    }

    /** Posts the briefing if due (at the briefing time in the user's current zone); returns when the next one is due. */
    private suspend fun briefingStep(app: Context, prefs: Prefs, zone: ZoneId, now: Long): Long {
        val time = prefs.briefingTime
        val last = prefs.lastBriefingUtc
            ?: prefs.lastBriefingDate?.let { Briefing.at(it, time, zone) }?.also { prefs.lastBriefingUtc = it }
        val decision = Briefing.decide(now, zone, time, last)
        if (decision.post) {
            prefs.lastBriefingUtc = now
            postBriefing(app, prefs, zone, now, manual = false)
        }
        return decision.nextAtUtc
    }

    private suspend fun postBriefing(app: Context, prefs: Prefs, zone: ZoneId, now: Long, manual: Boolean) {
        val db = DhruvDatabase.get(app)
        val missed = db.occurrenceDao().unbriefedMissed()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val items = Briefing.todays(db.taskDao().active(), zone, today)
        val content = Briefing.content(missed, items, zone, Instant.ofEpochMilli(now), DateFormat.is24HourFormat(app))
        Notifier.showBriefing(app, content)
        // Scheduled briefings stay quiet when the phone is on silent / Do Not Disturb; "Send now" always speaks.
        if (prefs.briefingSpeak && (manual || !BriefingSpeaker.phoneIsQuiet(app))) {
            // A few seconds after the briefing notification's own sound (see Notifier.postSpaced).
            Notifier.postSpaced(extraGapMs = SPEAK_AFTER_MS) { BriefingSpeaker.speak(app, content.speech) }
        }
        if (missed.isNotEmpty()) db.occurrenceDao().markBriefed(missed.map { it.id })
    }
}
