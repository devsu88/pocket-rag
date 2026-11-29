package com.pocketrag.app.di

import android.content.Context
import com.pocketrag.app.ai.CacheDirProvider
import com.pocketrag.app.ai.DefaultLiteRtEngineFactory
import com.pocketrag.app.ai.LiteRtEngineFactory
import com.pocketrag.app.ai.ModelDownloadManager
import com.pocketrag.app.ai.ModelPathResolver
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AiBindingsModule {

    @Binds
    @Singleton
    abstract fun bindLiteRtEngineFactory(
        impl: DefaultLiteRtEngineFactory,
    ): LiteRtEngineFactory
}

@Module
@InstallIn(SingletonComponent::class)
object AiProvidesModule {

    @Provides
    @Singleton
    fun provideModelPathResolver(
        downloadManager: ModelDownloadManager,
    ): ModelPathResolver = ModelPathResolver { id ->
        downloadManager.getReadyModelFile(id)?.absolutePath
    }

    @Provides
    @Singleton
    fun provideCacheDirProvider(
        @ApplicationContext context: Context,
    ): CacheDirProvider = CacheDirProvider {
        context.cacheDir.absolutePath
    }
}
