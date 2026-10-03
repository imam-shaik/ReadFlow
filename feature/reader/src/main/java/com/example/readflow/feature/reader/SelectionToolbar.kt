package com.example.readflow.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FormatStrikethrough
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.readflow.feature.reader.R as ReaderR

/**
 * RP-109 (F9.2): the selection toolbar.
 *
 * Two surfaces share one action layout: [SelectionToolbar] floats over the
 * rendered PDF page with a word selection, and [SelectionActionBar] is the
 * dialog behind the reader's highlight button (the EPUB entry point — Readium
 * owns the WebView's own selection UI). What each surface offers is decided by
 * the format, not by wishful thinking: `strikeAvailable` is false on EPUB
 * because Readium 3.3.0 cannot draw a strike, and `showTextActions` is false
 * when the engine reports no selected text (ADR-006).
 */

/** F9.2 highlight colours (spec: yellow, blue, green, purple, red) + TalkBack names. */
private val HIGHLIGHT_COLOR_RESOURCES = listOf(
    0xFFFFEB3B.toInt() to ReaderR.string.reader_colour_yellow,
    0xFF64B5F6.toInt() to ReaderR.string.reader_colour_blue,
    0xFF81C784.toInt() to ReaderR.string.reader_colour_green,
    0xFFBA68C8.toInt() to ReaderR.string.reader_colour_purple,
    0xFFE57373.toInt() to ReaderR.string.reader_colour_red,
)

/** Longest selection preview the toolbar renders before ellipsising (chars). */
const val SELECTION_PREVIEW_MAX_CHARS = 60

/** Chip size for the colour swatches (dp) — inside a 48 dp touch target. */
private val COLOUR_CHIP_SIZE = 36.dp

/** Toolbar corner radius (dp). */
private val TOOLBAR_CORNER_RADIUS = 12.dp

/** F9.2: the five colours with labels for TalkBack (N7). */
@Composable
internal fun highlightColours(): List<Pair<Int, String>> =
    HIGHLIGHT_COLOR_RESOURCES.map { (colour, nameRes) -> colour to stringResource(nameRes) }

/** Shared action layout for both toolbar surfaces. */
@Composable
private fun SelectionActions(
    content: Color,
    previewText: String?,
    selectedColor: Int,
    strikeAvailable: Boolean,
    showTextActions: Boolean,
    onColor: (Int) -> Unit,
    onUnderline: () -> Unit,
    onStrike: () -> Unit,
    onNote: () -> Unit,
    onCopy: () -> Unit,
    onSearch: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        previewText?.takeIf { it.isNotBlank() }?.let { text ->
            Text(
                text = text.take(SELECTION_PREVIEW_MAX_CHARS),
                style = MaterialTheme.typography.bodyMedium,
                color = content,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(bottom = 8.dp)
                    .semantics {
                        contentDescription = text.take(SELECTION_PREVIEW_MAX_CHARS)
                    },
            )
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            highlightColours().forEach { (colour, name) ->
                ColourChip(
                    colour = colour,
                    name = name,
                    selected = colour == selectedColor,
                    onClick = { onColor(colour) },
                )
            }
            ToolbarActionButton(
                icon = Icons.Default.FormatUnderlined,
                label = stringResource(ReaderR.string.reader_underline),
                tint = content,
                onClick = onUnderline,
            )
            if (strikeAvailable) {
                ToolbarActionButton(
                    icon = Icons.Default.FormatStrikethrough,
                    label = stringResource(ReaderR.string.reader_strikethrough),
                    tint = content,
                    onClick = onStrike,
                )
            }
            ToolbarActionButton(
                icon = Icons.Default.EditNote,
                label = stringResource(ReaderR.string.reader_add_note),
                tint = content,
                onClick = onNote,
            )
            if (showTextActions) {
                ToolbarActionButton(
                    icon = Icons.Default.ContentCopy,
                    label = stringResource(ReaderR.string.reader_copy),
                    tint = content,
                    onClick = onCopy,
                )
                ToolbarActionButton(
                    icon = Icons.Default.Search,
                    label = stringResource(ReaderR.string.reader_search),
                    tint = content,
                    onClick = onSearch,
                )
                ToolbarActionButton(
                    icon = Icons.Default.IosShare,
                    label = stringResource(ReaderR.string.reader_share),
                    tint = content,
                    onClick = onShare,
                )
            }
            ToolbarActionButton(
                icon = Icons.Default.Close,
                label = stringResource(ReaderR.string.reader_dismiss_selection),
                tint = content,
                onClick = onDismiss,
            )
        }
    }
}

/** F9.2: one swatch — the colour inside a 48 dp target, labelled for TalkBack. */
@Composable
private fun ColourChip(
    colour: Int,
    name: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .padding(horizontal = 2.dp)
            .semantics { contentDescription = name },
    ) {
        Box(
            modifier = Modifier
                .size(COLOUR_CHIP_SIZE)
                .background(color = Color(colour), shape = CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = Color.White,
                )
            }
        }
    }
}

/** F9.2: a 48 dp icon button with a spoken label (N7 target size). */
@Composable
private fun ToolbarActionButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = label },
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint)
    }
}

/**
 * RP-109 (F9.2): floating selection toolbar over the rendered page. Used by the
 * PDF word-selection path; `onDismiss` clears the selection.
 */
@Composable
fun SelectionToolbar(
    background: Color,
    content: Color,
    previewText: String?,
    selectedColor: Int,
    strikeAvailable: Boolean,
    showTextActions: Boolean,
    onColor: (Int) -> Unit,
    onUnderline: () -> Unit,
    onStrike: () -> Unit,
    onNote: () -> Unit,
    onCopy: () -> Unit,
    onSearch: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        color = background,
        shape = RoundedCornerShape(TOOLBAR_CORNER_RADIUS),
        tonalElevation = 4.dp,
    ) {
        SelectionActions(
            content = content,
            previewText = previewText,
            selectedColor = selectedColor,
            strikeAvailable = strikeAvailable,
            showTextActions = showTextActions,
            onColor = onColor,
            onUnderline = onUnderline,
            onStrike = onStrike,
            onNote = onNote,
            onCopy = onCopy,
            onSearch = onSearch,
            onShare = onShare,
            onDismiss = onDismiss,
            modifier = Modifier.padding(8.dp),
        )
    }
}

/**
 * RP-109 (F9.2): the selection toolbar as a dialog — the reader's highlight
 * button entry point (and the only EPUB surface, where Readium owns text
 * selection). `onDismiss` closes the toolbar without marking anything.
 */
@Composable
fun SelectionActionBar(
    background: Color,
    content: Color,
    previewText: String?,
    selectedColor: Int,
    strikeAvailable: Boolean,
    showTextActions: Boolean,
    onColor: (Int) -> Unit,
    onUnderline: () -> Unit,
    onStrike: () -> Unit,
    onNote: () -> Unit,
    onCopy: () -> Unit,
    onSearch: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = background,
        titleContentColor = content,
        textContentColor = content,
        title = { Text(stringResource(ReaderR.string.reader_selection_actions)) },
        text = {
            SelectionActions(
                content = content,
                previewText = previewText,
                selectedColor = selectedColor,
                strikeAvailable = strikeAvailable,
                showTextActions = showTextActions,
                onColor = onColor,
                onUnderline = onUnderline,
                onStrike = onStrike,
                onNote = onNote,
                onCopy = onCopy,
                onSearch = onSearch,
                onShare = onShare,
                onDismiss = onDismiss,
            )
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                colors = ButtonDefaults.textButtonColors(contentColor = content),
                onClick = onDismiss,
            ) { Text(stringResource(ReaderR.string.reader_cancel)) }
        },
    )
}

/**
 * RP-109 (F9.2): the mini-menu that opens when an existing mark is tapped —
 * change its colour, attach or edit its note, or delete it. One tap on a swatch
 * recolours (the current colour carries a check mark so state is never
 * colour-only, N7); Note and Delete are labelled text actions because they
 * change stored data.
 */
@Composable
fun HighlightMiniMenu(
    background: Color,
    content: Color,
    selectedColor: Int,
    notePreview: String?,
    onColor: (Int) -> Unit,
    onNote: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = background,
        titleContentColor = content,
        textContentColor = content,
        title = { Text(stringResource(ReaderR.string.reader_mark_menu_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    highlightColours().forEach { (colour, name) ->
                        ColourChip(
                            colour = colour,
                            name = name,
                            selected = colour == selectedColor,
                            onClick = { onColor(colour) },
                        )
                    }
                }
                notePreview?.takeIf { it.isNotBlank() }?.let { note ->
                    Text(
                        text = note.take(SELECTION_PREVIEW_MAX_CHARS),
                        style = MaterialTheme.typography.bodySmall,
                        color = content,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { contentDescription = note },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        colors = ButtonDefaults.textButtonColors(contentColor = content),
                        onClick = onNote,
                    ) {
                        Text(
                            stringResource(
                                if (notePreview.isNullOrBlank()) {
                                    ReaderR.string.reader_add_note
                                } else {
                                    ReaderR.string.reader_edit_note
                                },
                            ),
                        )
                    }
                    TextButton(
                        colors = ButtonDefaults.textButtonColors(contentColor = content),
                        onClick = onDelete,
                    ) { Text(stringResource(ReaderR.string.reader_delete)) }
                    TextButton(
                        colors = ButtonDefaults.textButtonColors(contentColor = content),
                        onClick = onDismiss,
                    ) { Text(stringResource(ReaderR.string.reader_cancel)) }
                }
            }
        },
        confirmButton = {},
    )
}

/** PDF word selected — every action available (the app draws the marks). */
@Preview(showBackground = true, widthDp = 420)
@Composable
private fun SelectionToolbarPreview() {
    SelectionToolbar(
        background = Color(0xFF202124),
        content = Color(0xFFE8EAED),
        previewText = "It was the best of times",
        selectedColor = 0xFFFFEB3B.toInt(),
        strikeAvailable = true,
        showTextActions = true,
        onColor = {},
        onUnderline = {},
        onStrike = {},
        onNote = {},
        onCopy = {},
        onSearch = {},
        onShare = {},
        onDismiss = {},
    )
}

/** EPUB selection — no strike, no text actions until the engine reports text. */
@Preview(showBackground = true, widthDp = 420)
@Composable
private fun SelectionActionBarPreview() {
    SelectionActionBar(
        background = Color(0xFFFAF9F7),
        content = Color(0xFF1F1F1F),
        previewText = null,
        selectedColor = 0xFF64B5F6.toInt(),
        strikeAvailable = false,
        showTextActions = false,
        onColor = {},
        onUnderline = {},
        onStrike = {},
        onNote = {},
        onCopy = {},
        onSearch = {},
        onShare = {},
        onDismiss = {},
    )
}

/** Mark tapped — recolour, edit its note, or delete (RP-109). */
@Preview(showBackground = true, widthDp = 420)
@Composable
private fun HighlightMiniMenuPreview() {
    HighlightMiniMenu(
        background = Color(0xFF202124),
        content = Color(0xFFE8EAED),
        selectedColor = 0xFF81C784.toInt(),
        notePreview = "Compare with the author's earlier argument.",
        onColor = {},
        onNote = {},
        onDelete = {},
        onDismiss = {},
    )
}
