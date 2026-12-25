package com.sahruday.dhruv.time

import com.sahruday.dhruv.data.Task
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/**
 * Overlap detection before save: does a new or changed task ring within [WINDOW_MS] of another active task,
 * in the next [HORIZON_DAYS] days? Recurring tasks are expanded occurrence by occurrence, with DST and
 * time-zone policy handled by the same Schedule/TimeEngine code that arms the alarms.
 */
object Overlap {
    const val WINDOW_MS = 15 * 60_000L
    const val HORIZON_DAYS = 35L
    private const val MAX_OCCURRENCES = 200

    data class Hit(val other: Task, val candidateAtUtc: Long, val otherAtUtc: Long)

    /** Upcoming ring times (UTC millis) of [task] from [nowUtc] up to [untilUtc]. */
    fun occurrences(task: Task, userZone: ZoneId, nowUtc: Long, untilUtc: Long): List<Long> {
        if (!task.isActive) return emptyList()
        val out = ArrayList<Long>()
        var current: Task? = task
        var at = TimeEngine.dueInstant(task, userZone).toEpochMilli()
        while (current != null && at <= untilUtc && out.size < MAX_OCCURRENCES) {
            if (at >= nowUtc) out += at
            current = Schedule.advance(current, userZone, at)
            at = current?.nextFireUtc ?: break
        }
        return out
    }

    /** Other active tasks (excluding [candidate] itself, by uid) that ring within the window of [candidate]. */
    fun find(candidate: Task, others: List<Task>, userZone: ZoneId, nowUtc: Long): List<Hit> {
        val until = nowUtc + HORIZON_DAYS * 86_400_000L
        val mine = occurrences(candidate, userZone, nowUtc, until)
        if (mine.isEmpty()) return emptyList()
        return others.asSequence()
            .filter { it.uid != candidate.uid && it.isActive }
            .mapNotNull { other ->
                val theirs = occurrences(other, userZone, nowUtc, until)
                var best: Hit? = null
                for (a in mine) {
                    for (b in theirs) {
                        if (abs(a - b) < WINDOW_MS && (best == null || a < best.candidateAtUtc)) best = Hit(other, a, b)
                    }
                }
                best
            }
            .sortedBy { it.candidateAtUtc }
            .toList()
    }

    /** Active tasks with at least one occurrence on [from]..[to] (inclusive) in the user's zone, by first time. */
    fun inRange(tasks: List<Task>, from: LocalDate, to: LocalDate, userZone: ZoneId, nowUtc: Long): List<Pair<Task, Long>> {
        val start = maxOf(nowUtc, from.atStartOfDay(userZone).toInstant().toEpochMilli())
        val end = to.plusDays(1).atStartOfDay(userZone).toInstant().toEpochMilli() - 1
        return tasks.mapNotNull { t -> occurrences(t, userZone, start, end).firstOrNull()?.let { t to it } }
            .sortedBy { it.second }
    }
}
