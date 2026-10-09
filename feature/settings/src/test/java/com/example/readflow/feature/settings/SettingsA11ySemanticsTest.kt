package com.example.readflow.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-202 (N7): every switch announces its label on the control itself
 * (`toggleable(role = Role.Switch)` merged with the text), and every settings
 * slider carries its visible label as `contentDescription` - TalkBack must
 * never meet a bare "switch"/"slider" with no idea what it adjusts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsA11ySemanticsTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var analyticsLabel: String

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        analyticsLabel = context.getString(R.string.settings_privacy_analytics)
    }

    @Test
    fun switchRow_mergesLabelOntoTheSwitchControl() {
        compose.setContent { MaterialTheme { PrivacyPane() } }

        compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch) and
                hasText(analyticsLabel),
        ).assertExists()
    }

    @Test
    fun settingsSlider_namesTheTrackWithItsLabel() {
        compose.setContent {
            MaterialTheme {
                SettingsSlider(
                    label = "Default WPM: 250",
                    value = 250f,
                    valueRange = 100f..600f,
                    onValueChange = {},
                )
            }
        }

        compose.onNodeWithContentDescription("Default WPM: 250").assertIsDisplayed()
    }

    @Test
    fun labeledSlider_carriesItsLabel() {
        compose.setContent {
            MaterialTheme {
                LabeledSlider(
                    label = "Font size: 110%",
                    value = 110f,
                    valueRange = 75f..200f,
                    stepDelta = 5f,
                    onCommit = {},
                    onClear = {},
                    clearLabel = "Follow the book",
                )
            }
        }

        compose.onNodeWithContentDescription("Font size: 110%").assertIsDisplayed()
    }

    @Test
    fun doubleStepper_carriesTheFormattedLabel() {
        val labelFormat = "Line height: %.2f"
        compose.setContent {
            MaterialTheme {
                DoubleStepper(
                    labelFormat = labelFormat,
                    value = 1.5,
                    min = 1.0,
                    max = 2.5,
                    step = 0.05,
                    nudge = 0.05,
                    onChange = {},
                    onClear = {},
                    clearLabel = "Follow the book",
                )
            }
        }

        // Expected built through the SAME default-locale format as the
        // component, so the assertion is locale-independent.
        compose.onNodeWithContentDescription(labelFormat.format(1.5))
            .assertIsDisplayed()
    }
}
