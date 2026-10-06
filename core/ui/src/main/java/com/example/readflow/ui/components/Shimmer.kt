package com.example.readflow.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

/**
 * F1.5/F2 skeleton placeholder (RP-164): a soft alpha pulse over the
 * skeleton tone for content that exists but is not rendered yet — page
 * counts before the indexer fills them in, covers while they generate.
 *
 * Decorative by design: it carries no semantics, so the surrounding card's
 * merged `contentDescription` keeps announcing the real state instead of a
 * meaningless "loading" fragment. Pulse constants are named (rule 13).
 */
@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.small,
) {
    val transition = rememberInfiniteTransition(label = SHIMMER_LABEL)
    val alpha by transition.animateFloat(
        initialValue = SHIMMER_ALPHA_MIN,
        targetValue = SHIMMER_ALPHA_MAX,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = SHIMMER_PULSE_MS),
            repeatMode = RepeatMode.Reverse,
        ),
        label = SHIMMER_ALPHA_LABEL,
    )
    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha)),
    )
}

/** Pulse period of the skeleton shimmer (F1.5/F2). */
private const val SHIMMER_PULSE_MS = 900

/** Alpha bounds of the pulse — subtle, never fully transparent. */
private const val SHIMMER_ALPHA_MIN = 0.55f
private const val SHIMMER_ALPHA_MAX = 1f

private const val SHIMMER_LABEL = "shimmer"
private const val SHIMMER_ALPHA_LABEL = "shimmer-alpha"

@Preview(name = "Shimmer skeleton box", showBackground = true)
@Composable
private fun ShimmerBoxPreview() {
    androidx.compose.material3.Surface {
        Column(Modifier.padding(16.dp)) {
            ShimmerBox(
                modifier = Modifier
                    .width(112.dp)
                    .height(16.dp),
            )
            androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
            ShimmerBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp),
            )
        }
    }
}
