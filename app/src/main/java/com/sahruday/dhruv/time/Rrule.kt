package com.sahruday.dhruv.time

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * The RFC 5545 RRULE subset Dhruv supports:
 *   FREQ=DAILY|WEEKLY|MONTHLY, INTERVAL=n, BYDAY=MO,TU,... (WEEKLY only), UNTIL=YYYYMMDD[THHMMSS[Z]]
 * The start of the series (DTSTART) is the task's series_start date; weeks start on Monday (WKST=MO).
 * COUNT, BYMONTHDAY, BYSETPOS etc. are rejected rather than silently ignored.
 */
data class Rrule(
    val freq: Freq,
    val interval: Int = 1,
    val byDay: Set<DayOfWeek> = emptySet(),
    val until: LocalDate? = null,
) {
    enum class Freq { DAILY, WEEKLY, MONTHLY }

    init {
        require(interval in 1..366) { "INTERVAL must be between 1 and 366" }
        require(byDay.isEmpty() || freq == Freq.WEEKLY) { "BYDAY is only supported with FREQ=WEEKLY" }
    }

    /** Canonical string, so equal rules always compare (and dedup) equal. */
    override fun toString(): String = buildString {
        append("FREQ=").append(freq.name)
        if (interval != 1) append(";INTERVAL=").append(interval)
        if (byDay.isNotEmpty()) {
            append(";BYDAY=").append(byDay.sortedBy { it.value }.joinToString(",") { CODES.getValue(it) })
        }
        until?.let { append(";UNTIL=").append(it.format(DateTimeFormatter.BASIC_ISO_DATE)) }
    }

    /** First occurrence date strictly after [after], or null when the series has ended. */
    fun nextDate(after: LocalDate, seriesStart: LocalDate): LocalDate? {
        val next = when (freq) {
            Freq.DAILY -> {
                val candidate = maxOf(after.plusDays(1), seriesStart)
                val offset = ChronoUnit.DAYS.between(seriesStart, candidate)
                val steps = (offset + interval - 1) / interval
                seriesStart.plusDays(steps * interval)
            }
            Freq.WEEKLY -> nextWeekly(after, seriesStart)
            Freq.MONTHLY -> nextMonthly(after, seriesStart)
        }
        return next?.takeIf { until == null || !it.isAfter(until) }
    }

    /** True if [date] is itself an occurrence of this rule. */
    fun matches(date: LocalDate, seriesStart: LocalDate): Boolean =
        !date.isBefore(seriesStart) && nextDate(date.minusDays(1), seriesStart) == date

    private fun nextWeekly(after: LocalDate, seriesStart: LocalDate): LocalDate? {
        val days = byDay.ifEmpty { setOf(seriesStart.dayOfWeek) }
        val startWeek = seriesStart.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        var d = maxOf(after.plusDays(1), seriesStart)
        repeat(7 * interval + 7) {
            val week = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val weekIndex = ChronoUnit.WEEKS.between(startWeek, week)
            if (weekIndex % interval == 0L && d.dayOfWeek in days) return d
            d = d.plusDays(1)
        }
        return null
    }

    private fun nextMonthly(after: LocalDate, seriesStart: LocalDate): LocalDate? {
        val day = seriesStart.dayOfMonth
        var k = maxOf(0L, ChronoUnit.MONTHS.between(seriesStart.withDayOfMonth(1), after.withDayOfMonth(1)))
        k -= k % interval
        repeat(1_000) {
            val month = seriesStart.withDayOfMonth(1).plusMonths(k)
            // RFC 5545: months without that day (e.g. the 31st) are skipped, not clamped.
            if (day <= month.lengthOfMonth()) {
                val candidate = month.withDayOfMonth(day)
                if (candidate.isAfter(after)) return candidate
            }
            k += interval
        }
        return null
    }

    companion object {
        private val CODES = mapOf(
            DayOfWeek.MONDAY to "MO", DayOfWeek.TUESDAY to "TU", DayOfWeek.WEDNESDAY to "WE",
            DayOfWeek.THURSDAY to "TH", DayOfWeek.FRIDAY to "FR", DayOfWeek.SATURDAY to "SA", DayOfWeek.SUNDAY to "SU",
        )
        private val BY_CODE = CODES.entries.associate { (k, v) -> v to k }

        val DAILY = Rrule(Freq.DAILY)
        val WEEKDAYS = Rrule(Freq.WEEKLY, byDay = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY))

        fun weeklyOn(day: DayOfWeek) = Rrule(Freq.WEEKLY, byDay = setOf(day))
        fun monthly() = Rrule(Freq.MONTHLY)

        /** Parses an RRULE (with or without the "RRULE:" prefix). Blank means one-off (null). Throws IllegalArgumentException. */
        fun parse(text: String?): Rrule? {
            val body = text?.trim()?.removePrefix("RRULE:")?.trim().orEmpty()
            if (body.isEmpty()) return null
            var freq: Freq? = null
            var interval = 1
            var byDay = emptySet<DayOfWeek>()
            var until: LocalDate? = null
            for (part in body.split(';').filter { it.isNotBlank() }) {
                val (key, value) = part.split('=', limit = 2).let {
                    require(it.size == 2) { "Bad RRULE part \"$part\"" }
                    it[0].trim().uppercase() to it[1].trim().uppercase()
                }
                when (key) {
                    "FREQ" -> freq = runCatching { Freq.valueOf(value) }.getOrElse {
                        throw IllegalArgumentException("FREQ=$value isn't supported (use DAILY, WEEKLY or MONTHLY)")
                    }
                    "INTERVAL" -> interval = value.toIntOrNull() ?: throw IllegalArgumentException("Bad INTERVAL \"$value\"")
                    "BYDAY" -> byDay = value.split(',').map {
                        BY_CODE[it.trim()] ?: throw IllegalArgumentException("Bad BYDAY \"$it\" (use MO,TU,WE,TH,FR,SA,SU)")
                    }.toSet()
                    "UNTIL" -> until = runCatching { LocalDate.parse(value.take(8), DateTimeFormatter.BASIC_ISO_DATE) }.getOrElse {
                        throw IllegalArgumentException("Bad UNTIL \"$value\"")
                    }
                    "WKST" -> require(value == "MO") { "Only WKST=MO is supported" }
                    else -> throw IllegalArgumentException("$key isn't supported in Dhruv's RRULE subset")
                }
            }
            return Rrule(freq ?: throw IllegalArgumentException("RRULE needs FREQ"), interval, byDay, until)
        }
    }
}
