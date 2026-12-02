package com.pocketrag.app.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.pocketrag.app.data.preferences.AndroidKeystoreSecretCipher
import com.pocketrag.app.data.preferences.SecretCipher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

private val Context.pocketRagDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pocketrag_preferences",
)

@Module
@InstallIn(SingletonComponent::class)
object DataStoreModule {

    @Provides
    @Singleton
    fun providePreferencesDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        context.pocketRagDataStore

    @Provides
    @Singleton
    fun provideSecretCipher(impl: AndroidKeystoreSecretCipher): SecretCipher = impl
}
