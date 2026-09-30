package com.example.readflow.feature.settings.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.readflow.feature.settings.R
import kotlinx.coroutines.launch

/** Named pager constants (rule 13). */
private object OnboardingPager {
    /** The four skippable screens (D.4: welcome, read, habit, control). */
    const val PAGE_COUNT = 4
}

/** Named layout constants (rule 13). */
private object OnboardingLayout {
    val SCREEN_PADDING = 24.dp
    val CONTENT_SPACING = 24.dp
}

/**
 * D.4 onboarding (F13): four skippable pages shown once before the library.
 * Skipped and completed both set the same persisted flag — the flow never
 * blocks the user and never repeats.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(
    onDone: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val pagerState = rememberPagerState(pageCount = { OnboardingPager.PAGE_COUNT })
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                actions = {
                    TextButton(
                        onClick = {
                            viewModel.complete()
                            onDone()
                        },
                    ) {
                        Text(stringResource(R.string.onboarding_skip))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(OnboardingLayout.SCREEN_PADDING),
        ) {
            LinearProgressIndicator(
                progress = {
                    (pagerState.currentPage + 1f) / OnboardingPager.PAGE_COUNT
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {},
            )
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) { page ->
                OnboardingPage(pageIndex = page)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = OnboardingLayout.CONTENT_SPACING),
                horizontalArrangement = Arrangement.spacedBy(OnboardingLayout.CONTENT_SPACING),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (pagerState.currentPage > 0) {
                    OutlinedButton(onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) } }) {
                        Text(stringResource(R.string.onboarding_back))
                    }
                }
                if (pagerState.currentPage < OnboardingPager.PAGE_COUNT - 1) {
                    Button(onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) } }) {
                        Text(stringResource(R.string.onboarding_next))
                    }
                } else {
                    Button(
                        onClick = {
                            viewModel.complete()
                            onDone()
                        },
                    ) {
                        Text(stringResource(R.string.onboarding_get_started))
                    }
                }
            }
        }
    }
}

/** One onboarding page: title + body only — honest content, no screenshots. */
@Composable
private fun OnboardingPage(pageIndex: Int) {
    val title = when (pageIndex) {
        0 -> stringResource(R.string.onboarding_1_title)
        1 -> stringResource(R.string.onboarding_2_title)
        2 -> stringResource(R.string.onboarding_3_title)
        else -> stringResource(R.string.onboarding_4_title)
    }
    val body = when (pageIndex) {
        0 -> stringResource(R.string.onboarding_1_body)
        1 -> stringResource(R.string.onboarding_2_body)
        2 -> stringResource(R.string.onboarding_3_body)
        else -> stringResource(R.string.onboarding_4_body)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(vertical = OnboardingLayout.CONTENT_SPACING),
        verticalArrangement = Arrangement.spacedBy(OnboardingLayout.CONTENT_SPACING),
    ) {
        Text(text = title, style = MaterialTheme.typography.headlineMedium)
        Text(
            text = body,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Preview(name = "Onboarding page 1")
@Composable
private fun OnboardingPagePreview() {
    MaterialTheme { OnboardingPage(pageIndex = 0) }
}
