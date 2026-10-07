package com.example.readflow.feature.reader

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier

/**
 * RP-141 (N7): a tap zone carried a label but no role and no activation
 * action, so TalkBack could read "Previous page" yet a double-tap did
 * nothing - the raw gesture lived only in `pointerInput`. This wires the
 * same turn into the semantics tree: announced as a button, activated
 * through the accessibility action (which does not collide with the
 * pointer path - services dispatch the action directly).
 */
internal fun Modifier.pageTurnZoneSemantics(
    label: String,
    onTurn: () -> Unit,
): Modifier = semantics {
    contentDescription = label
    role = Role.Button
    onClick {
        onTurn()
        true
    }
}

/**
 * RP-141 (N7): the ink toolbar chips are clickable with a label but had no
 * role, so TalkBack heard untyped text. Same contract as the zones, without
 * a page turn.
 */
internal fun Modifier.inkChipSemantics(label: String): Modifier = semantics {
    contentDescription = label
    role = Role.Button
}
