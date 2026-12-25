package com.sahruday.dhruv.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Something the owner asked Dhruv to remember ("Mom = contact 'Amma'"). Sent as context with every request. */
@Entity(tableName = "facts")
data class Fact(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    @ColumnInfo(name = "created_utc") val createdUtc: Long,
)

@Dao
interface FactDao {
    @Query("SELECT * FROM facts ORDER BY created_utc")
    suspend fun all(): List<Fact>

    @Query("SELECT * FROM facts ORDER BY created_utc")
    fun observeAll(): Flow<List<Fact>>

    @Insert
    suspend fun insert(fact: Fact): Long

    @Query("DELETE FROM facts WHERE id = :id")
    suspend fun delete(id: Long)
}
