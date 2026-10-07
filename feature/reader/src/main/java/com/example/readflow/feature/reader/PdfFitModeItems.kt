package com.example.readflow.feature.reader

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.example.readflow.feature.reader.R as ReaderR

/**
 * RP-138 (F3): the PDF fit-mode choices - width, height, actual pixels -
 * as overflow-menu items with a checkmark on the active mode. The reader
 * shows them only for PDF surfaces (there is no fit mode to pick in the
 * engine-owned EPUB view).
 */
@Composable
internal fun PdfFitModeItems(
    fitMode: PdfFitMode,
    onSelect: (PdfFitMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    PdfFitMode.entries.forEach { mode ->
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        when (mode) {
                            PdfFitMode.WIDTH -> ReaderR.string.reader_fit_width
                            PdfFitMode.HEIGHT -> ReaderR.string.reader_fit_height
                            PdfFitMode.ACTUAL -> ReaderR.string.reader_fit_actual
                        },
                    ),
                )
            },
            trailingIcon = {
                if (mode == fitMode) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                    )
                }
            },
            onClick = { onSelect(mode) },
            // The checkmark is decorative; the selected state is the a11y
            // signal (TalkBack announces the current mode on focus) - it is
            // always present so assistive tech can read both states.
            modifier = modifier.semantics { selected = mode == fitMode },
        )
    }
}
