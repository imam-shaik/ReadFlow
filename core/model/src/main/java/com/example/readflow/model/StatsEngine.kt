package com.example.readflow.model

/**
 * Pure stats accumulation (spec F12) — test-first (AGENTS rule 7).
 * Merges session deltas into a day bucket; days are device-local yyyy-MM-dd (D10).
 */
object StatsEngine {

    fun merge(
        previous: DailyStat?,
        localDate: String,
        addActiveMs: Long,
        addPages: Int,
        addWords: Int,
        addSessions: Int,
        /** RP-031: the active goal's `minutesPerDay` feeding the qualify bar (null = no goal). */
        goalMinutes: Int? = null,
    ): DailyStat {
        val base = previous ?: DailyStat(
            localDate = localDate,
            activeMs = 0,
            pages = 0,
            words = 0,
            sessions = 0,
            goalMet = false,
        )
        val activeMs = (base.activeMs + addActiveMs).coerceAtLeast(0)
        val pages = (base.pages + addPages).coerceAtLeast(0)
        val words = (base.words + addWords).coerceAtLeast(0)
        val sessions = (base.sessions + addSessions).coerceAtLeast(0)
        return DailyStat(
            localDate = localDate,
            activeMs = activeMs,
            pages = pages,
            words = words,
            sessions = sessions,
            goalMet = GoalEngine.qualifies(activeMs, pages, goalMinutes),
        )
    }

    fun minutesOf(activeMs: Long): Int = (activeMs / GoalEngine.MS_PER_MINUTE).toInt()
}
