package com.sahruday.dhruv.time

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

/**
 * Short zone labels for notifications. Android's own short names are often "GMT+05:30",
 * so common zones get a curated abbreviation (standard, daylight); everything else falls back to a GMT offset.
 */
object ZoneLabels {
    private val known: Map<String, Pair<String, String>> = mapOf(
        "Asia/Kolkata" to ("IST" to "IST"),
        "Asia/Calcutta" to ("IST" to "IST"),
        "UTC" to ("UTC" to "UTC"),
        "Etc/UTC" to ("UTC" to "UTC"),
        "Europe/London" to ("GMT" to "BST"),
        "Europe/Paris" to ("CET" to "CEST"),
        "Europe/Berlin" to ("CET" to "CEST"),
        "Europe/Amsterdam" to ("CET" to "CEST"),
        "Europe/Madrid" to ("CET" to "CEST"),
        "Europe/Rome" to ("CET" to "CEST"),
        "Europe/Zurich" to ("CET" to "CEST"),
        "America/New_York" to ("EST" to "EDT"),
        "America/Toronto" to ("EST" to "EDT"),
        "America/Chicago" to ("CST" to "CDT"),
        "America/Denver" to ("MST" to "MDT"),
        "America/Phoenix" to ("MST" to "MST"),
        "America/Los_Angeles" to ("PST" to "PDT"),
        "America/Vancouver" to ("PST" to "PDT"),
        "Asia/Dubai" to ("GST" to "GST"),
        "Asia/Singapore" to ("SGT" to "SGT"),
        "Asia/Tokyo" to ("JST" to "JST"),
        "Asia/Hong_Kong" to ("HKT" to "HKT"),
        "Australia/Sydney" to ("AEST" to "AEDT"),
        "Australia/Melbourne" to ("AEST" to "AEDT"),
        "Pacific/Auckland" to ("NZST" to "NZDT"),
    )

    fun label(zone: ZoneId, at: Instant): String {
        known[zone.id]?.let { (std, dst) ->
            return if (zone.rules.isDaylightSavings(at)) dst else std
        }
        return gmtOffset(zone.rules.getOffset(at))
    }

    fun gmtOffset(offset: ZoneOffset): String {
        val total = offset.totalSeconds
        if (total == 0) return "GMT"
        val sign = if (total < 0) "-" else "+"
        val hours = abs(total) / 3600
        val minutes = (abs(total) % 3600) / 60
        return if (minutes == 0) "GMT$sign$hours" else "GMT$sign$hours:%02d".format(minutes)
    }
}
