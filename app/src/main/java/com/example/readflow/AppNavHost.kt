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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.readflow.data.AnnotationJumpBus
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.feature.annotations.AnnotationCenterHost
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

private data class TopLevelTab(
    val destination: Any,
    val labelRes: Int,
    val icon: ImageVector,
    /** Reified `hasRoute<T>` per tab - the public API is type-based (RP-205). */
    val matches: (NavDestination) -> Boolean,
)

private val topLevelTabs = listOf(
    TopLevelTab(
        LibraryRoute,
        R.string.nav_library,
        Icons.Default.LibraryBooks,
        matches = { it.hasRoute<LibraryRoute>() },
    ),
    TopLevelTab(
        GoalsRoute,
        R.string.nav_goals,
        Icons.Default.Flag,
        matches = { it.hasRoute<GoalsRoute>() },
    ),
    TopLevelTab(
        StatsRoute,
        R.string.nav_stats,
        Icons.Default.BarChart,
        matches = { it.hasRoute<StatsRoute>() },
    ),
    TopLevelTab(
        SettingsRoute(),
        R.string.nav_settings,
        Icons.Default.Settings,
        matches = { it.hasRoute<SettingsRoute>() },
    ),
)

/** RP-205: pane names ride as the typed [SettingsRoute] argument. */
private const val SETTINGS_PANE_APPEARANCE = "appearance"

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
    val startOnboarding by rememberSaveable {
        mutableStateOf(!settings.onboardingDone)
    }
    val currentEntry by navController.currentBackStackEntryAsState()
    val currentDestination = currentEntry?.destination
    // RP-205: typed routes replace the old "settings?pane={pane}" pattern
    // string, so tab matching is a type check - no substring hacks.
    val onTopLevel = currentDestination?.let { destination ->
        topLevelTabs.any { tab -> tab.matches(destination) }
    } == true

    // E.1/F12.4 + RP-205: a pending `readflow://` link (notification tap)
    // opens the reader once the graph exists; the bus slot is consumed
    // exactly once. A page target (deep link #2) wins over the saved
    // position inside the reader. onboardingDone guarantees the target is
    // reachable (not blocked by the gate).
    val pendingBook by deepLinkBus.pendingBook.collectAsStateWithLifecycle()
    LaunchedEffect(pendingBook, settings.onboardingDone) {
        val link = pendingBook ?: return@LaunchedEffect
        if (settings.onboardingDone) {
            deepLinkBus.consumeBook()
            // RP-212: a re-delivered intent (onNewIntent) must not stack a
            // second Reader on top of the first.
            navController.navigate(ReaderRoute(link.bookId, link.page)) {
                launchSingleTop = true
            }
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
                    topLevelTabs.forEach { tab ->
                        NavigationBarItem(
                            selected = currentDestination?.let { tab.matches(it) } == true,
                            onClick = {
                                navController.navigate(tab.destination) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(stringResource(tab.labelRes)) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = if (startOnboarding) OnboardingRoute else LibraryRoute,
            // Scaffold's contract: apply the shell padding and consume it, so the
            // screens below count only the insets that are still unhandled.
            modifier = Modifier
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            composable<LibraryRoute> {
                LibraryScreen(
                    onOpenBook = { bookId -> navController.navigate(ReaderRoute(bookId)) },
                    onOpenBookDetail = { bookId -> navController.navigate(BookDetailRoute(bookId)) },
                )
            }
            composable<BookDetailRoute> {
                BookDetailScreen(
                    onBack = { navController.popBackStack() },
                    onOpenBook = { bookId -> navController.navigate(ReaderRoute(bookId)) },
                )
            }
            composable<ReaderRoute> {
                // RP-152 (F9.1): the Annotation Center is not a destination
                // any more — it presents itself over/beside this reader,
                // chosen by window width inside AnnotationCenterHost.
                // rememberSaveable so a rotation mid-sheet comes back open.
                var annotationsOpen by rememberSaveable { mutableStateOf(false) }
                AnnotationCenterHost(
                    visible = annotationsOpen,
                    onClose = { annotationsOpen = false },
                    // RP-150: the row's tap lands the annotation id in the bus;
                    // the live reader underneath jumps to the anchor and pulses.
                    onJumpToAnnotation = { annotationJumpBus.post(it) },
                    center = { close, jump ->
                        AnnotationsScreen(onBack = close, onJumpToAnnotation = jump)
                    },
                ) {
                    ReaderScreen(
                        onBack = { navController.popBackStack() },
                        onOpenAnnotations = { annotationsOpen = true },
                        onSpeedRead = { bookId -> navController.navigate(SpeedRoute(bookId)) },
                        // RP-140 (F7): the reader's Appearance menu item lands on
                        // the settings appearance pane, not the hub.
                        onOpenAppearance = {
                            navController.navigate(SettingsRoute(pane = SETTINGS_PANE_APPEARANCE))
                        },
                    )
                }
            }
            composable<SpeedRoute> {
                SpeedReadingScreen(onBack = { navController.popBackStack() })
            }
            composable<GoalsRoute> {
                GoalsScreen(
                    onOpenGoal = { goalId -> navController.navigate(GoalDetailRoute(goalId)) },
                )
            }
            composable<GoalDetailRoute> {
                GoalDetailScreen(onBack = { navController.popBackStack() })
            }
            composable<StatsRoute> { StatsScreen() }
            composable<SettingsRoute> { entry ->
                SettingsScreen(initialPane = entry.toRoute<SettingsRoute>().pane)
            }
            composable<OnboardingRoute> {
                OnboardingScreen(
                    onDone = {
                        navController.navigate(LibraryRoute) {
                            popUpTo(OnboardingRoute) { inclusive = true }
                        }
                    },
                )
            }
        }
    }
}
