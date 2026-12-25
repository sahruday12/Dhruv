package com.sahruday.dhruv.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** A deleted task's uid, kept until the deletion has been pushed to the server. */
@Entity(tableName = "tombstones")
data class Tombstone(
    @PrimaryKey val uid: String,
    @ColumnInfo(name = "deleted_utc") val deletedUtc: Long,
)
