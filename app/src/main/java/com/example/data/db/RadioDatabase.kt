package com.example.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [StationEntity::class], version = 2, exportSchema = false)
abstract class RadioDatabase : RoomDatabase() {

    abstract fun radioDao(): RadioDao

    /**
     * Releases SQLite page/query caches back to the OS immediately after search
     * results are rendered or when UI enters the background.
     */
    fun clearQueryCache() {
        try {
            if (isOpen) {
                openHelper.writableDatabase.query("PRAGMA shrink_memory").use { it.moveToFirst() }
            }
        } catch (_: Exception) {
        }
        try {
            SQLiteDatabase.releaseMemory()
        } catch (_: Exception) {
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: RadioDatabase? = null

        fun getInstance(context: Context): RadioDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    RadioDatabase::class.java,
                    "nightband_database"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
