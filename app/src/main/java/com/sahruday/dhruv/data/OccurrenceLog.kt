package com.sahruday.dhruv.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class Outcome { DONE, MISSED }

/** One row per finished occurrence. Missed rows with briefed = false go into the next morning briefing. */
@Entity(tableName = "occurrence_log", indices = [Index("taskId"), Index("briefed")])
data class OccurrenceLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val title: String,
    val dueUtc: Long,
    /** IANA zone the occurrence was due in (user's zone for FOLLOW_USER, anchor zone for FIXED_INSTANT). */
    val zoneId: String,
    val outcome: Outcome,
    val recordedUtc: Long,
    val briefed: Boolean = false,
)
