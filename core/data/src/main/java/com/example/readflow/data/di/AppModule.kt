package com.example.readflow.data.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Clock
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

/** The applicationId, DI-provided so no component hardcodes it (rule 13). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationId

/** App-wide scope for work that must outlive ViewModels (session flush on reader close). */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Injected clock (rule 13: no hidden `now()`) — tests override with a fixed clock. */
    @Provides
    @Singleton
    fun provideClock(): Clock = Clock.systemDefaultZone()

    /** applicationId from the package manager — consumers never hardcode it. */
    @Provides
    @Singleton
    @ApplicationId
    fun provideApplicationId(@ApplicationContext context: Context): String = context.packageName
}
