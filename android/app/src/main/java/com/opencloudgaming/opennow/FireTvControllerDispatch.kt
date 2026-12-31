package com.opencloudgaming.opennow

import android.os.Build
import android.os.Process
import android.view.InputDevice
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi

/** Activity main thread only. Follow Compose/SurfaceView focus without taking it. */
internal class FireTvControllerDispatch {
    companion object {
        const val SOURCES = InputDevice.SOURCE_CLASS_JOYSTICK or InputDevice.SOURCE_CLASS_BUTTON
    }

    private var root: View? = null
    private var target: View? = null
    private val refresh = Runnable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) root?.let { start(it) }
    }
    // Give foreground input delivery a small advantage over the video worker.
    // Keep it below mixer priority and restore the previous nice value on blur.
    private val dispatchPriority = if (Build.MODEL == "AFTKRT") -14
        else Process.THREAD_PRIORITY_DISPLAY
    private var priorityFailures = 0
    private var originalPriority: Int? = null
    private val listener = ViewTreeObserver.OnGlobalFocusChangeListener { _, focused ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            bind(focused)
            // ViewGroup recomputes the root mask as focus propagates.
            // Reassert it once after the hierarchy has settled.
            root?.run {
                removeCallbacks(refresh)
                post(refresh)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun start(decor: View) {
        if (!decor.isAttachedToWindow) return
        if (root == null) {
            root = decor
            decor.viewTreeObserver.addOnGlobalFocusChangeListener(listener)
        }
        // Fire OS may restore display priority after focus or scheduling group changes.
        // Check on the existing immersive UI tick, never on the event dispatch path.
        if (priorityFailures < 2) {
            val current = Process.getThreadPriority(Process.myTid())
            if (current > dispatchPriority) {
                val applied = runCatching {
                    Process.setThreadPriority(dispatchPriority)
                    Process.getThreadPriority(Process.myTid())
                }.getOrNull()
                if (applied == dispatchPriority) {
                    if (originalPriority == null) originalPriority = current
                    priorityFailures = 0
                } else {
                    priorityFailures++
                    android.util.Log.w("OpenNOWInputTiming", "Priority request $dispatchPriority returned $applied")
                }
            }
        }
        bind(decor.findFocus())
        // A focus change or a descendant clearing its request can leave
        // the window buffered even when the focused view hasn't changed.
        decor.requestUnbufferedDispatch(SOURCES)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun bind(focused: View?) {
        val child = focused?.takeIf { it !== root && it.isAttachedToWindow }
        if (target === child) return
        target?.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_NONE)
        target = child
        child?.requestUnbufferedDispatch(SOURCES)
    }

    fun stop() {
        val decor = root ?: return
        decor.removeCallbacks(refresh)
        decor.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalFocusChangeListener(listener)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            bind(null)
            decor.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_NONE)
        }
        root = null
        originalPriority?.let { previous ->
            if (Process.getThreadPriority(Process.myTid()) == dispatchPriority) {
                runCatching { Process.setThreadPriority(previous) }
            }
        }
        priorityFailures = 0
        originalPriority = null
    }
}

// At 100 ms per tick, force the scan after at most ten deferrals.
internal fun deferControllerScan(countdown: Int, inputAgeMs: Long, fastPathWithListener: Boolean): Boolean =
    fastPathWithListener && countdown in -9..0 && inputAgeMs in 0L..99L
