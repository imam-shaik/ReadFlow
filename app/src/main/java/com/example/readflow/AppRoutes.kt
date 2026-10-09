package com.example.readflow

import kotlinx.serialization.Serializable

/**
 * RP-205 (BUILD_PLAN 140): type-safe navigation routes. Navigation 2.10
 * derives each destination pattern from these serializable shapes, so an
 * argument rename is a compile error instead of a silent route mismatch.
 * The optional `page` on [ReaderRoute] carries the
 * `readflow://book/{bookId}/page/{page}` deep link's target.
 */
@Serializable
data object LibraryRoute

@Serializable
data object GoalsRoute

@Serializable
data object StatsRoute

@Serializable
data object OnboardingRoute

/** The settings hub, or one pane (`pane = "appearance"`). */
@Serializable
data class SettingsRoute(val pane: String? = null)

@Serializable
data class ReaderRoute(val bookId: String, val page: Int? = null)

@Serializable
data class AnnotationsRoute(val bookId: String)

@Serializable
data class SpeedRoute(val bookId: String)

@Serializable
data class GoalDetailRoute(val goalId: String)

@Serializable
data class BookDetailRoute(val bookId: String)
