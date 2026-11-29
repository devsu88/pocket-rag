package com.pocketrag.app.di

import android.content.Context
import androidx.room.Room
import com.pocketrag.app.data.local.PocketRagDatabase
import com.pocketrag.app.data.local.dao.IndexedItemDao
import com.pocketrag.app.data.repository.DatabaseSizeProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): PocketRagDatabase =
        Room.databaseBuilder(
            context,
            PocketRagDatabase::class.java,
            PocketRagDatabase.DATABASE_NAME,
        ).build()

    @Provides
    fun provideIndexedItemDao(database: PocketRagDatabase): IndexedItemDao =
        database.indexedItemDao()

    @Provides
    @Singleton
    fun provideDatabaseSizeProvider(@ApplicationContext context: Context): DatabaseSizeProvider =
        DatabaseSizeProvider {
            val dbFile = context.getDatabasePath(PocketRagDatabase.DATABASE_NAME)
            val walFile = context.getDatabasePath("${PocketRagDatabase.DATABASE_NAME}-wal")
            val shmFile = context.getDatabasePath("${PocketRagDatabase.DATABASE_NAME}-shm")
            (if (dbFile.exists()) dbFile.length() else 0L) +
                (if (walFile.exists()) walFile.length() else 0L) +
                (if (shmFile.exists()) shmFile.length() else 0L)
        }
}
