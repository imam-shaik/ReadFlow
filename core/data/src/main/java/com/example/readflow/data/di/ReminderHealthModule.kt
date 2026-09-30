package com.example.readflow.data.di

import com.example.readflow.data.notifications.TestReminderNotifier
import com.example.readflow.data.notifications.TestReminderSender
import com.example.readflow.data.repository.ReminderHealthSource
import com.example.readflow.data.repository.WorkManagerReminderHealthSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Binds the real WorkManager-backed reminder-health source (E.3). */
@Module
@InstallIn(SingletonComponent::class)
abstract class ReminderHealthModule {

    @Binds
    @Singleton
    abstract fun bindReminderHealthSource(
        impl: WorkManagerReminderHealthSource,
    ): ReminderHealthSource

    @Binds
    @Singleton
    abstract fun bindTestReminderSender(impl: TestReminderNotifier): TestReminderSender
}
