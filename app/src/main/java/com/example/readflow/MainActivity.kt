package com.example.readflow

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.readflow.data.AnnotationJumpBus
import com.example.readflow.data.DeepLinks
import com.example.readflow.data.importer.ImportIntentBus
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.ui.theme.ReadFlowTheme
import com.example.readflow.ui.theme.StatusBarAppearance
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * FragmentActivity so engine-owned reader fragments (Readium navigator, F4/N6)
 * can be hosted inside the Compose hierarchy; still the Compose entry point.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject lateinit var settingsRepository: SettingsRepository

    @Inject lateinit var importIntentBus: ImportIntentBus

    @Inject lateinit var annotationJumpBus: AnnotationJumpBus

    /** RP-205 (BUILD_PLAN 140): `readflow://annotation/{id}` resolves its book. */
    @Inject lateinit var annotationRepository: com.example.readflow.data.repository.AnnotationRepository

    // RP-212: activity-scoped, SavedStateHandle-backed (see DeepLinkBus) -
    // same instance is handed to AppNavHost below, so posts and consumption
    // share one slot that survives process death.
    private val deepLinkBus: DeepLinkBus by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleImportIntent(intent)
        handleDeepLinkIntent(intent)
        // Issue #15: the cached application-scoped StateFlow is read directly, so
        // rotation (activity recreation) starts from the last known settings and
        // the theme can no longer flip black/white while DataStore re-emits.
        val settingsFlow = settingsRepository.settingsState
        setContent {
            val settings by settingsFlow.collectAsStateWithLifecycle()
            ReadFlowTheme(
                darkTheme = when (settings.themeMode) {
                    ThemeModes.LIGHT -> false
                    ThemeModes.DARK -> true
                    else -> isSystemInDarkTheme()
                },
                userReducedMotion = settings.reduceMotion,
                hapticsEnabled = settings.hapticsEnabled,
            ) {
                // Font scale (F13): scales Compose density so all sp type scales with the
                // user preference (75–200 %), on top of the system font scale.
                val density = LocalDensity.current
                val scaledDensity = Density(
                    density = density.density *
                        (settings.fontScalePercent / FONT_SCALE_BASE_PERCENT.toFloat()),
                    fontScale = density.fontScale,
                )
                CompositionLocalProvider(LocalDensity provides scaledDensity) {
                    // Edge-to-edge: every screen's top bar draws behind the status
                    // bar, so its icons follow that bar's colour (the reader passes
                    // its own reading-theme colour instead).
                    StatusBarAppearance(MaterialTheme.colorScheme.surface)
                    AppNavHost(
                    settings = settings,
                    deepLinkBus = deepLinkBus,
                    annotationJumpBus = annotationJumpBus,
                )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // singleTask launchMode: "Open with" while running arrives here.
        handleImportIntent(intent)
        handleDeepLinkIntent(intent)
    }

    /**
     * E.1/F12.4 + RP-205 (BUILD_PLAN 140): `readflow://` VIEW intents route
     * through here, never straight into the nav graph:
     *  - `book/{id}` posts the book (reminder taps);
     *  - `book/{id}/page/{n}` posts the book plus the page target;
     *  - `annotation/{id}` resolves the owning book, posts the jump id to
     *    [annotationJumpBus] (RP-150 pulse) and the book to the reader.
     * Any other scheme/host is ignored — only our own deep links are handled
     * (§7.3). This bus path IS the wiring: the graph's old `navDeepLink`
     * declaration could never fire (this activity consumed the intent first)
     * and was removed in RP-205 rather than left inert.
     *
     * RP-190: [DeepLinks.bookIdFrom] validates the DECODED id (`[\w-]+`), so a
     * hostile `%2F`/`../` segment is dropped here instead of reaching
     * `navigate(ReaderRoute(...))` and crashing the graph. [DeepLinks.bookPageFrom]
     * and [DeepLinks.annotationIdFrom] apply the same rules to their shapes.
     */
    private fun handleDeepLinkIntent(intent: Intent?) {
        val data = intent?.data ?: return
        // Page links first: they are a superset of the plain book shape.
        val pageLink = DeepLinks.bookPageFrom(data)
        if (pageLink != null) {
            deepLinkBus.postBook(pageLink.bookId, page = pageLink.page)
            return
        }
        val bookId = DeepLinks.bookIdFrom(data)
        if (bookId != null) {
            deepLinkBus.postBook(bookId)
            return
        }
        val annotationId = DeepLinks.annotationIdFrom(data) ?: return
        lifecycleScope.launch {
            val ownerBookId = annotationRepository.get(annotationId)?.bookId
                ?: return@launch
            annotationJumpBus.post(annotationId)
            deepLinkBus.postBook(ownerBookId)
        }
    }

    /**
     * F1.1 "Open with" (ACTION_VIEW) and "Share to" (ACTION_SEND / SEND_MULTIPLE):
     * every matching intent imports exactly the referenced file(s), nothing else.
     * Content URIs only — other schemes are rejected (security, §7.3).
     */
    private fun handleImportIntent(intent: Intent?) {
        if (intent == null) return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(streamExtra(intent))
            Intent.ACTION_SEND_MULTIPLE -> streamListExtra(intent)
            else -> emptyList()
        }
        val contentUris = uris.filter { it.scheme == ContentSchemes.CONTENT }
        if (contentUris.isNotEmpty()) importIntentBus.post(contentUris)
    }

    /**
     * EXTRA_STREAM readers. The typed overloads (`getParcelableExtra(name, Class)`)
     * are API 33+; below that the pre-33 untyped variants are the only option and
     * carry a @Deprecated suppression (lint: NewApi).
     */
    private fun streamExtra(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

    private fun streamListExtra(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }

    /** Named theme-mode constants (rule 13) — values match SettingsRepository keys. */
    private object ThemeModes {
        const val LIGHT = "LIGHT"
        const val DARK = "DARK"
        const val SYSTEM = "SYSTEM"
    }

    private object ContentSchemes {
        const val CONTENT = "content"
    }

    private companion object {
        /** Font-scale 100 % = system density (no additional scaling). */
        const val FONT_SCALE_BASE_PERCENT = 100
    }
}
