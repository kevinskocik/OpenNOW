package com.opencloudgaming.opennow

import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.InputDevice
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class FireTvControllerDispatchInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun reassertsWindowMaskAfterResetAndClearsOnStop() {
        assumeTrue(Build.MODEL == "AFTKRT" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        lateinit var decor: View
        compose.setContent { decor = LocalView.current.rootView }
        val controller = FireTvControllerDispatch()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun checkMask(mask: Int) {
            val descriptor = instrumentation.uiAutomation.executeShellCommand("dumpsys activity top")
            val dump = ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
            val activity = dump.substringAfterLast("pid=${android.os.Process.myPid()}\n", "")
            assertTrue("Expected window mask ${mask.toString(16)}",
                activity.contains("mUnbufferedInputSource=${mask.toString(16)}\n"))
        }
        try {
            compose.runOnIdle { controller.start(decor) }
            checkMask(FireTvControllerDispatch.SOURCES)
            compose.runOnIdle {
                decor.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_NONE)
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
            }
            checkMask(0)
            compose.runOnIdle {
                controller.start(decor)
                org.junit.Assert.assertEquals(-12, android.os.Process.getThreadPriority(android.os.Process.myTid()))
            }
            checkMask(FireTvControllerDispatch.SOURCES)
        } finally {
            compose.runOnIdle { controller.stop() }
        }
        checkMask(0)
    }
}
