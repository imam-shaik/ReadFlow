package com.example.readflow.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * RP-186: `EmptyState` put `contentDescription = "$title. $description"` on a
 * column that does NOT merge descendants, so TalkBack focused the label node
 * ("title. description") and then the title `Text` and the description `Text`
 * again — the same words announced three times (the "double-read").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EmptyStateSemanticsTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun emptyState_dropsTheDuplicateLabelNodeAndReadsEachTextOnce() {
        compose.setContent {
            EmptyState(
                title = TITLE,
                description = BODY,
                icon = Icons.Default.Info,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        compose.waitForIdle()

        // The CD overlay node ("title. description") is gone — it used to
        // duplicate what the two Texts already announce.
        compose.onAllNodes(hasContentDescription("$TITLE. $BODY")).assertCountEquals(0)
        // …and both texts remain as their own focusable announcements.
        compose.onNodeWithText(TITLE).assertExists()
        compose.onNodeWithText(BODY).assertExists()
    }

    @Test
    fun emptyState_actionStaysASeparatelyFocusableButton() {
        var clicks = 0
        compose.setContent {
            EmptyState(
                title = TITLE,
                description = BODY,
                icon = Icons.Default.Info,
                modifier = Modifier.fillMaxWidth(),
                action = {
                    Button(onClick = { clicks++ }) { Text(ACTION) }
                },
            )
        }
        compose.waitForIdle()

        // The action is its own focusable control: it holds the label's text
        // slot separately and fires on click.
        compose.onNodeWithText(ACTION).assertHasClickAction().performClick()
        assertEquals(1, clicks)
        // …and the title label itself must not carry a click action (the
        // empty state is not "one big button" to TalkBack).
        compose.onNodeWithText(TITLE)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    }

    @Test
    fun emptyState_shipsPreviews() {
        val source = sequenceOf(
            "src/main/java/com/example/readflow/ui/components/Common.kt",
            "core/ui/src/main/java/com/example/readflow/ui/components/Common.kt",
        ).map { File(it) }.firstOrNull { it.exists() }
            .let { requireNotNull(it) { "Common.kt not found under either anchor" }.readText() }
        assertTrue("Common.kt must use @Preview", source.contains("@Preview"))
        listOf("EmptyStatePreview", "EmptyStateWithActionPreview").forEach { name ->
            assertTrue("Common.kt must declare $name", source.contains(name))
        }
    }

    private companion object {
        const val TITLE = "No books yet"
        const val BODY = "Import a PDF, EPUB, DOC or DOCX."
        const val ACTION = "Try again"
    }
}
