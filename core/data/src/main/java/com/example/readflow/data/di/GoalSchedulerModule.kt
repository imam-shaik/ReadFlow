package com.example.readflow.data.di

import com.example.readflow.data.repository.GoalReminderScheduler
import com.example.readflow.data.repository.WorkManagerGoalReminderScheduler
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Binds the F12.2 goal↔reminder scheduling seam to its WorkManager impl. */
@Module
@InstallIn(SingletonComponent::class)
abstract class GoalSchedulerModule {

    @Binds
    @Singleton
    abstract fun bindGoalReminderScheduler(impl: WorkManagerGoalReminderScheduler): GoalReminderScheduler
}
