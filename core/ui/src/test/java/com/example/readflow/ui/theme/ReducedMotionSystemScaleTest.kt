package com.example.readflow.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-137 (F8): the system accessibility switch that removes animations
 * (`ANIMATOR_DURATION_SCALE=0`) must count as reduced motion, not just the
 * in-app setting - the function existed but nothing (and no test) consulted
 * the system scale before this row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReducedMotionSystemScaleTest {

    @get:Rule
    val compose = createComposeRule()

    private fun setAnimatorScale(scale: Float) {
        Settings.Global.putFloat(
            ApplicationProvider.getApplicationContext<Context>().contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            scale,
        )
    }

    @Test
    fun systemScaleZero_forcesReducedMotion_evenWithTheUserSettingOff() {
        setAnimatorScale(0f)
        var reduced = true // fail-safe: if the composition never runs, assert fires
        compose.setContent { reduced = rememberReducedMotion() }
        compose.waitForIdle()

        assertTrue("ANIMATOR_DURATION_SCALE=0 must suppress motion", reduced)
    }

    @Test
    fun systemScaleOne_withTheUserSettingOff_leavesMotionOn() {
        setAnimatorScale(1f)
        var reduced = true
        compose.setContent { reduced = rememberReducedMotion() }
        compose.waitForIdle()

        assertFalse("scale 1 + user setting off = motion stays on", reduced)
    }

    @Test
    fun systemScaleOne_withTheUserSettingOn_isStillReduced() {
        setAnimatorScale(1f)
        var reduced = false
        compose.setContent {
            CompositionLocalProvider(LocalUserReducedMotion provides true) {
                reduced = rememberReducedMotion()
            }
        }
        compose.waitForIdle()

        assertTrue("the in-app setting keeps working on its own", reduced)
    }
}
