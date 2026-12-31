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

import android.os.SystemClock
import android.testing.AndroidTestingRunner
import android.testing.TestableLooper.RunWithLooper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.provider.Settings
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.filters.SmallTest
import com.android.keyguard.KeyguardUpdateMonitor
import com.android.keyguard.KeyguardUpdateMonitorCallback
import com.android.systemui.SysuiTestCase
import com.android.systemui.res.R
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.util.mockito.any
import com.android.systemui.util.mockito.mock
import com.android.systemui.util.mockito.whenever
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

@SmallTest
@RunWith(AndroidTestingRunner::class)
@RunWithLooper(setAsMainLooper = true)
class KeyguardTouchBlockControllerTest : SysuiTestCase() {
    private val windowManager = mock<WindowManager>()
    private val keyguardUpdateMonitor = mock<KeyguardUpdateMonitor>()
    private val keyguardStateController = mock<KeyguardStateController>()

    private lateinit var controller: KeyguardTouchBlockController

    @Before
    fun setUp() {
        Settings.Secure.putString(
            context.contentResolver,
            KeyguardTouchBlockController.SETTING_KEY,
            null,
        )
        whenever(keyguardUpdateMonitor.isDeviceInteractive).thenReturn(true)
        whenever(keyguardUpdateMonitor.isKeyguardVisible).thenReturn(true)
        whenever(keyguardUpdateMonitor.isGoingToSleep).thenReturn(false)
        whenever(keyguardUpdateMonitor.isDreaming).thenReturn(false)
        controller =
            KeyguardTouchBlockController(
                context,
                windowManager,
                keyguardUpdateMonitor,
                keyguardStateController,
            )
    }

    @Test
    fun start_onVisibleLockScreen_addsFullScreenTouchBlockingOverlay() {
        controller.start()

        val viewCaptor = ArgumentCaptor.forClass(View::class.java)
        val paramsCaptor = ArgumentCaptor.forClass(WindowManager.LayoutParams::class.java)
        verify(windowManager).addView(viewCaptor.capture(), paramsCaptor.capture())

        val params = paramsCaptor.value
        assertThat(params.type).isEqualTo(WindowManager.LayoutParams.TYPE_NAVIGATION_BAR_PANEL)
        assertThat(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE).isNotEqualTo(0)
        assertThat(params.flags and WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
            .isNotEqualTo(0)
        assertThat(params.width).isEqualTo(WindowManager.LayoutParams.MATCH_PARENT)
        assertThat(params.height).isEqualTo(WindowManager.LayoutParams.MATCH_PARENT)
        assertThat(viewCaptor.value).isInstanceOf(FrameLayout::class.java)
    }

    @Test
    fun touch_isConsumedAndShowsMessage() {
        controller.start()
        val viewCaptor = ArgumentCaptor.forClass(View::class.java)
        verify(windowManager).addView(viewCaptor.capture(), any())
        val root = viewCaptor.value as FrameLayout
        val message = root.getChildAt(0) as TextView
        assertThat(message.text.toString())
            .isEqualTo(context.getString(R.string.keyguard_touch_disabled_message))
        assertThat(message.visibility).isEqualTo(View.GONE)

        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 50f, 50f, 0)
        assertThat(root.dispatchTouchEvent(down)).isTrue()
        assertThat(message.visibility).isEqualTo(View.VISIBLE)
        val move = MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_MOVE, 60f, 60f, 0)
        assertThat(root.dispatchTouchEvent(move)).isTrue()
        val up = MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, 60f, 60f, 0)
        assertThat(root.dispatchTouchEvent(up)).isTrue()
        down.recycle()
        move.recycle()
        up.recycle()
    }

    @Test
    fun keyguardGoingAway_removesOverlay() {
        controller.start()
        val viewCaptor = ArgumentCaptor.forClass(View::class.java)
        verify(windowManager).addView(viewCaptor.capture(), any())
        val callbackCaptor = ArgumentCaptor.forClass(KeyguardStateController.Callback::class.java)
        verify(keyguardStateController).addCallback(callbackCaptor.capture())
        whenever(keyguardStateController.isKeyguardGoingAway).thenReturn(true)

        callbackCaptor.value.onKeyguardGoingAwayChanged()

        verify(windowManager).removeViewImmediate(viewCaptor.value)
    }

    @Test
    fun keyguardHidden_doesNotAddOverlay() {
        whenever(keyguardUpdateMonitor.isKeyguardVisible).thenReturn(false)

        controller.start()

        verify(windowManager, never()).addView(any(), any())
    }

    @Test
    fun settingDisabled_doesNotAddOverlay() {
        Settings.Secure.putInt(
            context.contentResolver,
            KeyguardTouchBlockController.SETTING_KEY,
            0,
        )

        controller.start()

        verify(windowManager, never()).addView(any(), any())
    }

    @Test
    fun goingToSleep_removesOverlayAndWakingUpRestoresIt() {
        controller.start()
        val viewCaptor = ArgumentCaptor.forClass(View::class.java)
        verify(windowManager).addView(viewCaptor.capture(), any())
        val callbackCaptor = ArgumentCaptor.forClass(KeyguardUpdateMonitorCallback::class.java)
        verify(keyguardUpdateMonitor).registerCallback(callbackCaptor.capture())

        callbackCaptor.value.onStartedGoingToSleep(0)
        verify(windowManager).removeViewImmediate(viewCaptor.value)

        callbackCaptor.value.onStartedWakingUp()
        verify(windowManager, org.mockito.Mockito.times(2)).addView(any(), any())
    }
}
