package com.example.readflow.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-186 (N7): the colour swatches were tappable, labelled and carried
 * `selected` state but no `role`, so TalkBack read the colour name as plain
 * text — never as a control. Same contract the reader's ink chips got in
 * RP-141: announced as a button, selected state on top of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ColourPickerRoleTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun swatch_announcesAsButtonWithSelectedState() {
        compose.setContent {
            ColourPicker(
                colors = listOf(Color.Yellow, Color.Blue),
                colorNames = listOf("Yellow", "Blue"),
                selectedIndex = 0,
                onSelect = {},
            )
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Yellow")
            .assertIsSelected()
            .assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
            )
        compose.onNodeWithContentDescription("Blue")
            .assertIsNotSelected()
            .assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
            )
    }
}
