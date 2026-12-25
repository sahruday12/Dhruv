package com.sahruday.dhruv.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY CASE WHEN next_fire_utc IS NULL THEN 1 ELSE 0 END, next_fire_utc, id")
    fun observeAll(): Flow<List<Task>>

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun get(id: Long): Task?

    @Query("SELECT * FROM tasks WHERE id = :id")
    fun observe(id: Long): Flow<Task?>

    @Query("SELECT * FROM tasks WHERE status IN ('PENDING', 'SNOOZED')")
    suspend fun active(): List<Task>

    @Query("SELECT * FROM tasks WHERE dedup_key = :key AND status IN ('PENDING', 'SNOOZED') AND id != :exceptId LIMIT 1")
    suspend fun findActiveDuplicate(key: String, exceptId: Long): Task?

    @Insert
    suspend fun insert(task: Task): Long

    @Update
    suspend fun update(task: Task)

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM tasks WHERE uid = :uid LIMIT 1")
    suspend fun getByUid(uid: String): Task?

    /** Local changes not yet pushed to the server. */
    @Query("SELECT * FROM tasks WHERE updated_utc > :sinceUtc")
    suspend fun changedSince(sinceUtc: Long): List<Task>
}

@Dao
interface TombstoneDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(tombstone: Tombstone)

    @Query("SELECT * FROM tombstones")
    suspend fun all(): List<Tombstone>

    @Query("DELETE FROM tombstones WHERE uid IN (:uids)")
    suspend fun remove(uids: List<String>)
}

@Dao
interface OccurrenceDao {
    @Insert
    suspend fun insert(entry: OccurrenceLog): Long

    @Query("SELECT * FROM occurrence_log WHERE outcome = 'MISSED' AND briefed = 0 ORDER BY dueUtc")
    suspend fun unbriefedMissed(): List<OccurrenceLog>

    @Query("UPDATE occurrence_log SET briefed = 1 WHERE id IN (:ids)")
    suspend fun markBriefed(ids: List<Long>)

    @Query("SELECT * FROM occurrence_log ORDER BY recordedUtc DESC LIMIT 50")
    fun observeRecent(): Flow<List<OccurrenceLog>>
}
