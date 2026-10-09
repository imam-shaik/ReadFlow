package com.example.readflow.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-201 (N5 / no fake features): the privacy pane's switches are permanently
 * off - they must be DISABLED (not interactive-looking controls that do
 * nothing) and carry the rationale for why they can never turn on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrivacyPaneTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var analyticsLabel: String
    private lateinit var crashLabel: String
    private lateinit var analyticsRationale: String
    private lateinit var crashRationale: String

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        analyticsLabel = context.getString(R.string.settings_privacy_analytics)
        crashLabel = context.getString(R.string.settings_privacy_crash)
        analyticsRationale = context.getString(R.string.settings_privacy_analytics_rationale)
        crashRationale = context.getString(R.string.settings_privacy_crash_rationale)
    }

    @Test
    fun bothPrivacySwitches_areDisabled() {
        compose.setContent { MaterialTheme { PrivacyPane() } }

        val switches = compose.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch),
        )
        assertEquals(2, switches.fetchSemanticsNodes().size)
        switches[0].assertIsNotEnabled()
        switches[1].assertIsNotEnabled()
    }

    @Test
    fun everySwitch_showsItsRationale() {
        compose.setContent { MaterialTheme { PrivacyPane() } }

        compose.onNodeWithText(analyticsLabel).assertIsDisplayed()
        compose.onNodeWithText(crashLabel).assertIsDisplayed()
        compose.onNodeWithText(analyticsRationale).assertIsDisplayed()
        compose.onNodeWithText(crashRationale).assertIsDisplayed()
    }
}
