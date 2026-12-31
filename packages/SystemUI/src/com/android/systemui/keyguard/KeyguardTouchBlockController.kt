/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.keyguard

import android.content.Context
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.android.keyguard.KeyguardUpdateMonitor
import com.android.keyguard.KeyguardUpdateMonitorCallback
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.res.R
import com.android.systemui.statusbar.policy.KeyguardStateController
import java.io.PrintWriter
import javax.inject.Inject

/**
 * Covers the lock screen with a transparent input-consuming window so all touch input is
 * ignored until the phone is unlocked. Touching the screen shows a short message instead.
 */
@SysUISingleton
class KeyguardTouchBlockController
@Inject
constructor(
    private val context: Context,
    private val windowManager: WindowManager,
    private val keyguardUpdateMonitor: KeyguardUpdateMonitor,
    private val keyguardStateController: KeyguardStateController,
) : CoreStartable {

    private var started = false
    private var screenInteractive = false
    private var overlayView: FrameLayout? = null
    private var messageView: TextView? = null
    private val handler = Handler(Looper.getMainLooper())

    private val hideMessage =
        Runnable {
            messageView?.visibility = View.GONE
        }

    private val settingObserver =
        object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                updateOverlay()
            }
        }

    private val keyguardUpdateMonitorCallback =
        object : KeyguardUpdateMonitorCallback() {
            override fun onStartedWakingUp() {
                screenInteractive = true
                updateOverlay()
            }

            override fun onStartedGoingToSleep(why: Int) {
                screenInteractive = false
                updateOverlay()
            }

            override fun onFinishedGoingToSleep(why: Int) {
                screenInteractive = false
                updateOverlay()
            }

            override fun onKeyguardVisibilityChanged(visible: Boolean) {
                updateOverlay()
            }

            override fun onDreamingStateChanged(dreaming: Boolean) {
                updateOverlay()
            }
        }

    private val keyguardStateCallback =
        object : KeyguardStateController.Callback {
            override fun onKeyguardShowingChanged() {
                updateOverlay()
            }

            override fun onKeyguardGoingAwayChanged() {
                updateOverlay()
            }

            override fun onKeyguardFadingAwayChanged() {
                updateOverlay()
            }
        }

    override fun start() {
        if (started) return
        started = true
        screenInteractive = keyguardUpdateMonitor.isDeviceInteractive
        keyguardUpdateMonitor.registerCallback(keyguardUpdateMonitorCallback)
        keyguardStateController.addCallback(keyguardStateCallback)
        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(SETTING_KEY),
            false,
            settingObserver,
        )
        updateOverlay()
    }

    private fun isTouchBlockEnabled(): Boolean =
        Settings.Secure.getInt(context.contentResolver, SETTING_KEY, 1) != 0

    private fun shouldShowOverlay(): Boolean =
        started &&
            isTouchBlockEnabled() &&
            screenInteractive &&
            keyguardUpdateMonitor.isKeyguardVisible &&
            !keyguardUpdateMonitor.isGoingToSleep &&
            !keyguardUpdateMonitor.isDreaming &&
            !keyguardStateController.isKeyguardGoingAway &&
            !keyguardStateController.isKeyguardFadingAway

    private fun updateOverlay() {
        if (shouldShowOverlay()) {
            showOverlay()
        } else {
            hideOverlay()
        }
    }

    private fun showOverlay() {
        if (overlayView != null) return
        val message = buildMessageView()
        val root = buildOverlayView(message)
        try {
            windowManager.addView(root, buildLayoutParams())
            overlayView = root
            messageView = message
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to show lock screen touch blocking overlay", e)
        }
    }

    private fun hideOverlay() {
        handler.removeCallbacks(hideMessage)
        val view = overlayView ?: return
        overlayView = null
        messageView = null
        try {
            windowManager.removeViewImmediate(view)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to hide lock screen touch blocking overlay", e)
        }
    }

    private fun buildOverlayView(message: TextView): FrameLayout {
        val root =
            object : FrameLayout(context) {
                override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                    val action = ev.actionMasked
                    if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_OUTSIDE) {
                        showTouchBlockedMessage()
                    }
                    return true
                }
            }
        root.setBackgroundColor(Color.TRANSPARENT)
        root.isClickable = true
        val params =
            FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER,
                )
                .apply {
                    leftMargin = dp(24)
                    rightMargin = dp(24)
                }
        root.addView(message, params)
        return root
    }

    private fun buildMessageView(): TextView =
        TextView(context).apply {
            setText(R.string.keyguard_touch_disabled_message)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background =
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(0xCC101418.toInt())
                    cornerRadius = dp(18).toFloat()
                }
            elevation = dp(4).toFloat()
            visibility = View.GONE
        }

    private fun showTouchBlockedMessage() {
        val message = messageView ?: return
        handler.removeCallbacks(hideMessage)
        message.visibility = View.VISIBLE
        handler.postDelayed(hideMessage, MESSAGE_TIMEOUT_MS)
    }

    private fun buildLayoutParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            )
            .apply {
                title = TAG
                packageName = context.opPackageName
                fitInsetsTypes = 0
                gravity = Gravity.TOP or Gravity.START
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                privateFlags =
                    WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY or
                        WindowManager.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION
            }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        pw.println("KeyguardTouchBlockController:")
        pw.println("  started=$started")
        pw.println("  screenInteractive=$screenInteractive")
        pw.println("  shouldShowOverlay=${shouldShowOverlay()}")
        pw.println("  overlayShown=${overlayView != null}")
    }

    companion object {
        private const val TAG = "KeyguardTouchBlock"
        private const val MESSAGE_TIMEOUT_MS = 2000L
        const val SETTING_KEY = "dumber_lockscreen_disable_touch"
    }
}
