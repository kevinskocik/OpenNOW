package com.opencloudgaming.opennow

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamSystemUiTest {
    @Test fun controllerScanYieldsOnlyDuringActiveInputWithBoundedDeferral() {
        assertTrue(deferControllerScan(0, 0, true))
        assertTrue(deferControllerScan(-9, 99, true))
        assertFalse(deferControllerScan(-10, 0, true))
        assertFalse(deferControllerScan(0, 100, true))
        assertFalse(deferControllerScan(0, 0, false))
    }

    @Test
    fun leavesTransientThreeButtonNavigationVisibleLongEnoughToUse() {
        assertFalse(
            shouldPeriodicallyEnforceStreamSystemUi(
                streamActive = true,
                navigationBarsVisible = true,
                pointerLockEnabled = false,
            ),
        )
    }

    @Test
    fun mouseLockForcesImmersiveModeWhenSystemNavigationAppears() {
        assertTrue(
            shouldPeriodicallyEnforceStreamSystemUi(
                streamActive = true,
                navigationBarsVisible = true,
                pointerLockEnabled = true,
            ),
        )
    }

    @Test
    fun keepsFullscreenEnforcementForHiddenNavigationBars() {
        assertTrue(
            shouldPeriodicallyEnforceStreamSystemUi(
                streamActive = true,
                navigationBarsVisible = false,
                pointerLockEnabled = false,
            ),
        )
        assertFalse(
            shouldPeriodicallyEnforceStreamSystemUi(
                streamActive = false,
                navigationBarsVisible = false,
                pointerLockEnabled = true,
            ),
        )
    }

    @Test
    fun expandedControlsKeepAndroidBarsVisibleEvenWithMouseLock() {
        assertFalse(
            shouldPeriodicallyEnforceStreamSystemUi(
                streamActive = true,
                panelExpanded = true,
                navigationBarsVisible = true,
                pointerLockEnabled = true,
            ),
        )
    }
}
