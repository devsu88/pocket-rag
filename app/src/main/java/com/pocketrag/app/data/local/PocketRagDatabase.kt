package com.pocketrag.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.pocketrag.app.data.local.converter.VectorConverters
import com.pocketrag.app.data.local.dao.IndexedItemDao
import com.pocketrag.app.data.local.entity.IndexedItemEntity

@Database(
    entities = [IndexedItemEntity::class],
    version = 1,
    exportSchema = true,
)
@TypeConverters(VectorConverters::class)
abstract class PocketRagDatabase : RoomDatabase() {
    abstract fun indexedItemDao(): IndexedItemDao

    companion object {
        const val DATABASE_NAME = "pocketrag.db"
    }
}
