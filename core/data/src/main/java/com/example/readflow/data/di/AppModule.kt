package com.example.readflow.data.di

import android.content.Context
import android.util.Log
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Clock
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineExceptionHandler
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

/**
 * App-wide scope for work that must outlive ViewModels (session flush on reader close).
 * RP-026: `SupervisorJob` isolates child failures and the [CoroutineExceptionHandler]
 * catches them — a background failure is logged, never delivered to the default
 * uncaught handler (process crash).
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    private const val BACKGROUND_TAG = "ReadFlowBackground"

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope =
        CoroutineScope(
            SupervisorJob() + Dispatchers.IO +
                CoroutineExceptionHandler { _, throwable ->
                    Log.e(BACKGROUND_TAG, "background coroutine failed", throwable)
                },
        )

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
