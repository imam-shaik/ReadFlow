package com.example.readflow

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.navArgument
import androidx.navigation.navDeepLink
import com.example.readflow.data.AnnotationJumpBus
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.feature.annotations.AnnotationsScreen
import com.example.readflow.feature.goals.GoalDetailScreen
import com.example.readflow.feature.goals.GoalsScreen
import com.example.readflow.feature.goals.StatsScreen
import com.example.readflow.feature.library.BookDetailScreen
import com.example.readflow.feature.library.LibraryScreen
import com.example.readflow.feature.reader.ReaderScreen
import com.example.readflow.feature.settings.onboarding.OnboardingScreen
import com.example.readflow.feature.settings.SettingsScreen
import com.example.readflow.feature.speedread.SpeedReadingScreen

private data class TopLevelRoute(
    val route: String,
    val labelRes: Int,
    val icon: ImageVector,
)

private val topLevelRoutes = listOf(
    TopLevelRoute(Routes.LIBRARY, R.string.nav_library, Icons.Default.LibraryBooks),
    TopLevelRoute(Routes.GOALS, R.string.nav_goals, Icons.Default.Flag),
    TopLevelRoute(Routes.STATS, R.string.nav_stats, Icons.Default.BarChart),
    TopLevelRoute(Routes.SETTINGS, R.string.nav_settings, Icons.Default.Settings),
)

private object Routes {
    const val LIBRARY = "library"
    const val GOALS = "goals"
    const val STATS = "stats"
    const val SETTINGS = "settings"
    // RP-140 (F7): the settings destination with its optional pane query arg -
    // navigate("settings") still matches it (pane defaults to null = hub).
    const val SETTINGS_DEST = "settings?pane={pane}"
    const val SETTINGS_APPEARANCE = "settings?pane=appearance"
    const val ONBOARDING = "onboarding"
    const val READER = "reader/{bookId}"
    const val ANNOTATIONS = "annotations/{bookId}"
    const val SPEED = "speed/{bookId}"
    const val GOAL_DETAIL = "goal/{goalId}"
    const val BOOK_DETAIL = "book/{bookId}"
    fun reader(bookId: String) = "reader/$bookId"
    fun annotations(bookId: String) = "annotations/$bookId"
    fun speed(bookId: String) = "speed/$bookId"
    fun goalDetail(goalId: String) = "goal/$goalId"
    fun bookDetail(bookId: String) = "book/$bookId"
}

/**
 * @param settings the cached app settings — D.4: decides once whether the
 * (skippable) onboarding flow precedes the library.
 */
@Composable
fun AppNavHost(
    settings: SettingsRepository.AppSettings,
    deepLinkBus: DeepLinkBus,
    annotationJumpBus: AnnotationJumpBus,
) {
    val navController = rememberNavController()
    // D.4: the gate is decided ONCE per composition (remember) — finishing or
    // skipping writes the flag, and the explicit navigate below drives the
    // transition, so a mid-flow flag write can never rebuild the graph.
    val startDestination by rememberSaveable {
        mutableStateOf(if (settings.onboardingDone) Routes.LIBRARY else Routes.ONBOARDING)
    }
    val backStackEntry by navController.currentBackStackEntryAsState()
    // The settings destination carries an optional pane query arg, so the back
    // stack reports its PATTERN ("settings?pane={pane}"); the tab bar matches
    // bare routes, so the query suffix is stripped before comparing.
    val currentRoute = backStackEntry?.destination?.route?.substringBefore('?')
    val onTopLevel = topLevelRoutes.any { it.route == currentRoute }

    // E.1/F12.4: a pending `readflow://book/{id}` (notification tap) opens the
    // reader once the graph exists; the bus slot is consumed exactly once.
    // onboardingDone guarantees the target is reachable (not blocked by the gate).
    val pendingBookId by deepLinkBus.bookId.collectAsStateWithLifecycle()
    LaunchedEffect(pendingBookId, settings.onboardingDone) {
        val bookId = pendingBookId ?: return@LaunchedEffect
        if (settings.onboardingDone) {
            deepLinkBus.consumeBook()
            navController.navigate(Routes.reader(bookId))
        }
    }

    Scaffold(
        // Each screen owns its system-bar insets (every one has a TopAppBar that
        // pads itself), so the shell must not pre-pad the content by the status
        // bar — otherwise the inset is applied twice and the top bar starts one
        // status-bar height too low, leaving a gap above the title.
        contentWindowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
        bottomBar = {
            if (onTopLevel) {
                NavigationBar {
                    topLevelRoutes.forEach { item ->
                        NavigationBarItem(
                            selected = currentRoute == item.route,
                            onClick = {
                                navController.navigate(item.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(item.icon, contentDescription = null) },
                            label = { Text(stringResource(item.labelRes)) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
            // Scaffold's contract: apply the shell padding and consume it, so the
            // screens below count only the insets that are still unhandled.
            modifier = Modifier
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            composable(Routes.LIBRARY) {
                LibraryScreen(
                    onOpenBook = { bookId -> navController.navigate(Routes.reader(bookId)) },
                    onOpenBookDetail = { bookId -> navController.navigate(Routes.bookDetail(bookId)) },
                )
            }
            composable(
                route = Routes.BOOK_DETAIL,
                arguments = listOf(navArgument("bookId") { type = NavType.StringType }),
            ) {
                BookDetailScreen(
                    onBack = { navController.popBackStack() },
                    onOpenBook = { bookId -> navController.navigate(Routes.reader(bookId)) },
                )
            }
            composable(
                route = Routes.READER,
                arguments = listOf(navArgument("bookId") { type = NavType.StringType }),
                deepLinks = listOf(navDeepLink { uriPattern = com.example.readflow.data.DeepLinks.BOOK_PATTERN }),
            ) {
                ReaderScreen(
                    onBack = { navController.popBackStack() },
                    onOpenAnnotations = { bookId -> navController.navigate(Routes.annotations(bookId)) },
                    onSpeedRead = { bookId -> navController.navigate(Routes.speed(bookId)) },
                    // RP-140 (F7): the reader's Appearance menu item lands on
                    // the settings appearance pane, not the hub.
                    onOpenAppearance = { navController.navigate(Routes.SETTINGS_APPEARANCE) },
                )
            }
            composable(
                route = Routes.ANNOTATIONS,
                arguments = listOf(navArgument("bookId") { type = NavType.StringType }),
            ) {
                AnnotationsScreen(
                    onBack = { navController.popBackStack() },
                    // RP-150 (F9.1): the row's tap lands the annotation id in
                    // the bus, then pops back to the live reader underneath —
                    // which jumps to the anchor and pulses it.
                    onJumpToAnnotation = { annotationId ->
                        annotationJumpBus.post(annotationId)
                        navController.popBackStack()
                    },
                )
            }
            composable(
                route = Routes.SPEED,
                arguments = listOf(navArgument("bookId") { type = NavType.StringType }),
            ) {
                SpeedReadingScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.GOALS) {
                GoalsScreen(
                    onOpenGoal = { goalId -> navController.navigate(Routes.goalDetail(goalId)) },
                )
            }
            composable(
                route = Routes.GOAL_DETAIL,
                arguments = listOf(navArgument("goalId") { type = NavType.StringType }),
            ) {
                GoalDetailScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.STATS) { StatsScreen() }
            composable(
                route = Routes.SETTINGS_DEST,
                arguments = listOf(
                    navArgument("pane") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                ),
            ) { entry ->
                SettingsScreen(initialPane = entry.arguments?.getString("pane"))
            }
            composable(Routes.ONBOARDING) {
                OnboardingScreen(
                    onDone = {
                        navController.navigate(Routes.LIBRARY) {
                            popUpTo(Routes.ONBOARDING) { inclusive = true }
                        }
                    },
                )
            }
        }
    }
}
