package com.sahruday.dhruv.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [Task::class, OccurrenceLog::class, Tombstone::class, Fact::class], version = 5, exportSchema = false)
@TypeConverters(Converters::class)
abstract class DhruvDatabase : RoomDatabase() {
    abstract fun taskDao(): TaskDao
    abstract fun occurrenceDao(): OccurrenceDao
    abstract fun tombstoneDao(): TombstoneDao
    abstract fun factDao(): FactDao

    companion object {
        @Volatile
        private var instance: DhruvDatabase? = null

        /** v3: a counter that is no longer used (the column stays). */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN watch_buzz_count INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v4: deletion tombstones for sync. */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `tombstones` (`uid` TEXT NOT NULL, `deleted_utc` INTEGER NOT NULL, PRIMARY KEY(`uid`))")
            }
        }

        /** v5: the assistant's remembered facts. */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `facts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `text` TEXT NOT NULL, `created_utc` INTEGER NOT NULL)")
            }
        }

        fun get(context: Context): DhruvDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DhruvDatabase::class.java,
                    "dhruv.db",
                )
                    .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    // v1 was the pre-spec development build; its rows are dropped. Real migrations start from v2.
                    .fallbackToDestructiveMigrationFrom(true, 1)
                    .build()
                    .also { instance = it }
            }
    }
}
