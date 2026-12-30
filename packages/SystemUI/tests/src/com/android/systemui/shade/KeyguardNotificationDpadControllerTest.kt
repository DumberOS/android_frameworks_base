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

package com.android.systemui.shade

import android.app.Notification
import android.testing.AndroidTestingRunner
import android.testing.TestableLooper.RunWithLooper
import android.view.KeyEvent
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import android.view.View
import android.view.ViewStub
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.filters.SmallTest
import com.android.internal.statusbar.IStatusBarService
import com.android.systemui.SysuiTestCase
import com.android.systemui.res.R
import com.android.systemui.statusbar.LockscreenShadeTransitionController
import com.android.systemui.statusbar.StatusBarState.KEYGUARD
import com.android.systemui.statusbar.StatusBarState.SHADE_LOCKED
import com.android.systemui.statusbar.SysuiStatusBarStateController
import com.android.systemui.statusbar.notification.collection.NotificationEntryBuilder
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.NotificationContentView
import com.android.systemui.statusbar.notification.stack.ExpandableViewState
import com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout
import com.android.systemui.statusbar.phone.CentralSurfaces
import com.android.systemui.statusbar.phone.StatusBarKeyguardViewManager
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.util.mockito.mock
import com.android.systemui.util.mockito.whenever
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyZeroInteractions

@SmallTest
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidTestingRunner::class)
@RunWithLooper(setAsMainLooper = true)
class KeyguardNotificationDpadControllerTest : SysuiTestCase() {
    private val state = mock<SysuiStatusBarStateController>()
    private val keyguard = mock<KeyguardStateController>()
    private val manager = mock<StatusBarKeyguardViewManager>()
    private val surfaces = mock<CentralSurfaces>()
    private val transition = mock<LockscreenShadeTransitionController>()
    private val statusBar = mock<IStatusBarService>()
    private val stack = mock<NotificationStackScrollLayout>()
    private val controller =
        KeyguardNotificationDpadController(
            state,
            keyguard,
            manager,
            surfaces,
            mock(),
            transition,
            statusBar
        )
    private lateinit var window: NotificationShadeWindowView
    private lateinit var unlock: View
    private var unlockClicks = 0
    private lateinit var first: ExpandableNotificationRow
    private lateinit var last: ExpandableNotificationRow

    @Before
    fun setup() {
        window = NotificationShadeWindowView(context, null)
        unlock =
            object : View(context) {
                    override fun isShown() = visibility == View.VISIBLE
                }
                .apply {
                    id = R.id.lock_icon_view
                    isFocusableInTouchMode = true
                    isSelected = true
                    setOnClickListener { unlockClicks++ }
                }
        window.addView(
            FrameLayout(context).apply {
                id = R.id.keyguard_dpad_unlock
                addView(unlock)
            }
        )
        window.addView(
            ViewStub(context, R.layout.keyguard_notification_detail).apply {
                id = R.id.keyguard_notification_detail_stub
            }
        )
        whenever(state.state).thenReturn(KEYGUARD)
        whenever(keyguard.isVisible).thenReturn(true)
        whenever(surfaces.isDeviceInteractive).thenReturn(true)
        first = row(1)
        last = row(2)
        val shelf = row(3)
        whenever(shelf.isInShelf).thenReturn(true)
        whenever(stack.childCount).thenReturn(3)
        whenever(stack.getChildAt(0)).thenReturn(first)
        whenever(stack.getChildAt(1)).thenReturn(last)
        whenever(stack.getChildAt(2)).thenReturn(shelf)
        controller.bind(window, stack)
    }

    private fun row(id: Int): ExpandableNotificationRow {
        val row = mock<ExpandableNotificationRow>()
        val entry =
            NotificationEntryBuilder()
                .setId(id)
                .setNotification(
                    Notification().apply {
                        extras.putString(Notification.EXTRA_TEXT, "short")
                        extras.putString(Notification.EXTRA_BIG_TEXT, "full message")
                    }
                )
                .build()
        val viewState =
            ExpandableViewState().apply { location = ExpandableViewState.LOCATION_MAIN_AREA }
        val overlay = FrameLayout(context).overlay
        val content = mock<NotificationContentView>()
        whenever(row.entry).thenReturn(entry)
        whenever(row.isShown).thenReturn(true)
        whenever(row.isAttachedToWindow).thenReturn(true)
        whenever(row.alpha).thenReturn(1f)
        whenever(row.actualHeight).thenReturn(80)
        whenever(row.width).thenReturn(240)
        whenever(row.viewState).thenReturn(viewState)
        whenever(row.overlay).thenReturn(overlay)
        whenever(row.showingLayout).thenReturn(content)
        whenever(row.canShowDpadContent()).thenReturn(true)
        return row
    }

    private fun press(code: Int): Boolean {
        val down = KeyEvent(KeyEvent.ACTION_DOWN, code)
        val handled = controller.interceptKey(down)
        assertThat(controller.interceptKey(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
            .isEqualTo(handled)
        return handled
    }

    @Test
    fun emptyStackCenterPressesAndClicksLockIcon() {
        whenever(stack.childCount).thenReturn(0)
        press(KEYCODE_DPAD_DOWN)
        assertThat(unlock.isSelected).isTrue()
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KEYCODE_DPAD_CENTER)
        assertThat(controller.interceptKey(down)).isTrue()
        assertThat(unlock.isPressed).isTrue()
        assertThat(unlockClicks).isEqualTo(0)
        assertThat(controller.interceptKey(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
            .isTrue()
        assertThat(unlock.isPressed).isFalse()
        assertThat(unlockClicks).isEqualTo(1)
        verifyZeroInteractions(statusBar)
    }

    @Test
    fun changingSelectionCancelsLockIconPress() {
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KEYCODE_DPAD_CENTER)
        assertThat(controller.interceptKey(down)).isTrue()
        press(KEYCODE_DPAD_DOWN)
        assertThat(unlock.isPressed).isFalse()
        assertThat(controller.interceptKey(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
            .isTrue()
        assertThat(unlockClicks).isEqualTo(0)
        verifyZeroInteractions(transition)
    }

    @Test
    fun hiddenLockIconLeavesCenterToKeyguard() {
        unlock.visibility = View.INVISIBLE
        assertThat(press(KEYCODE_DPAD_CENTER)).isFalse()
        assertThat(unlockClicks).isEqualTo(0)
    }

    @Test
    fun upAndBackReturnToUnlock() {
        press(KEYCODE_DPAD_DOWN)
        assertThat(unlock.isSelected).isFalse()
        press(KEYCODE_DPAD_UP)
        assertThat(unlock.isSelected).isTrue()
        press(KEYCODE_DPAD_DOWN)
        press(KEYCODE_BACK)
        assertThat(unlock.isSelected).isTrue()
    }

    @Test
    fun firstDownBeforeRowsAppearSelectsFirstOnceVisible() {
        whenever(stack.childCount).thenReturn(0)
        press(KEYCODE_DPAD_DOWN)
        assertThat(unlock.isSelected).isTrue()

        whenever(stack.childCount).thenReturn(1)
        whenever(stack.getChildAt(0)).thenReturn(first)
        window.viewTreeObserver.dispatchOnPreDraw()
        assertThat(unlock.isSelected).isFalse()
        assertThat(press(KEYCODE_DPAD_LEFT)).isTrue()
        verify(stack).dismissNotificationFromKey(first, false)
    }

    @Test
    fun firstSelectionInvalidatesRowToShowHighlight() {
        press(KEYCODE_DPAD_DOWN)
        verify(first).invalidate()
    }

    @Test
    fun pendingFirstSelectionFollowsChangingFirstRow() {
        whenever(stack.childCount).thenReturn(0)
        press(KEYCODE_DPAD_DOWN)

        whenever(stack.childCount).thenReturn(2)
        whenever(stack.getChildAt(0)).thenReturn(last)
        whenever(stack.getChildAt(1)).thenReturn(first)
        window.viewTreeObserver.dispatchOnPreDraw()
        assertThat(unlock.isSelected).isFalse()

        // The transient first row was replaced while notifications were still being laid out.
        whenever(stack.getChildAt(0)).thenReturn(first)
        whenever(stack.getChildAt(1)).thenReturn(last)
        window.viewTreeObserver.dispatchOnPreDraw()

        whenever(stack.dismissNotificationFromKey(first, true)).thenReturn(true)
        press(KEYCODE_DPAD_RIGHT)
        verify(stack).dismissNotificationFromKey(first, true)
    }

    @Test
    fun leftDismissFirstRowKeepsSelectionOnNextRow() {
        whenever(stack.dismissNotificationFromKey(first, false)).thenReturn(true)
        whenever(stack.dismissNotificationFromKey(last, true)).thenReturn(true)
        press(KEYCODE_DPAD_DOWN)
        assertThat(press(KEYCODE_DPAD_LEFT)).isTrue()
        verify(stack).dismissNotificationFromKey(first, false)
        assertThat(unlock.isSelected).isFalse()
        assertThat(press(KEYCODE_DPAD_RIGHT)).isTrue()
        verify(stack).dismissNotificationFromKey(last, true)
    }

    @Test
    fun dismissingLastRowReturnsSelectionToUnlock() {
        whenever(stack.childCount).thenReturn(2)
        whenever(stack.dismissNotificationFromKey(last, true)).thenReturn(true)
        press(KEYCODE_DPAD_DOWN)
        press(KEYCODE_DPAD_DOWN)
        assertThat(press(KEYCODE_DPAD_RIGHT)).isTrue()
        verify(stack).dismissNotificationFromKey(last, true)
        assertThat(unlock.isSelected).isTrue()
    }

    @Test
    fun dismissingRowKeepsFocusOnNotificationMovingUpFromShelf() {
        whenever(last.isInShelf).thenReturn(true)
        whenever(stack.dismissNotificationFromKey(first, false)).thenReturn(true)
        whenever(stack.dismissNotificationFromKey(last, true)).thenReturn(true)
        press(KEYCODE_DPAD_DOWN)
        assertThat(press(KEYCODE_DPAD_LEFT)).isTrue()
        verify(stack).dismissNotificationFromKey(first, false)
        assertThat(unlock.isSelected).isFalse()

        whenever(last.isInShelf).thenReturn(false)
        window.viewTreeObserver.dispatchOnPreDraw()
        assertThat(press(KEYCODE_DPAD_RIGHT)).isTrue()
        verify(stack).dismissNotificationFromKey(last, true)
    }

    @Test
    fun rightTargetsSelectedRowAndKeepsSelectionIfDismissalBlocked() {
        press(KEYCODE_DPAD_DOWN)
        press(KEYCODE_DPAD_DOWN)
        assertThat(press(KEYCODE_DPAD_RIGHT)).isTrue()
        verify(stack).dismissNotificationFromKey(last, true)
        assertThat(unlock.isSelected).isFalse()
    }

    @Test
    fun horizontalKeysIgnoreUnlockAndDetailActions() {
        assertThat(press(KEYCODE_DPAD_RIGHT)).isFalse()
        expand()
        assertThat(press(KEYCODE_DPAD_LEFT)).isFalse()
        verify(stack, never()).dismissNotificationFromKey(first, false)
    }

    @Test
    fun interruptedPressDoesNotDismissNewSelection() {
        press(KEYCODE_DPAD_DOWN)
        val left = KeyEvent(KeyEvent.ACTION_DOWN, KEYCODE_DPAD_LEFT)
        assertThat(controller.interceptKey(left)).isTrue()
        press(KEYCODE_DPAD_DOWN)
        assertThat(controller.interceptKey(KeyEvent.changeAction(left, KeyEvent.ACTION_UP)))
            .isTrue()
        verify(stack, never()).dismissNotificationFromKey(first, false)
        verify(stack, never()).dismissNotificationFromKey(last, false)
    }

    @Test
    fun downPastLastPassesVisibleKeysOnly() {
        press(KEYCODE_DPAD_DOWN)
        press(KEYCODE_DPAD_DOWN)
        verifyZeroInteractions(statusBar)
        press(KEYCODE_DPAD_DOWN)
        verify(statusBar)
            .showQuickSettingsOverlayFromKeyguard(arrayOf(first.entry.key, last.entry.key))
    }

    @Test
    fun reorderingPreservesSelectionAndRemovalCancelsCenter() {
        press(KEYCODE_DPAD_DOWN)
        whenever(stack.getChildAt(0)).thenReturn(last)
        whenever(stack.getChildAt(1)).thenReturn(first)
        press(KEYCODE_DPAD_UP)
        whenever(last.isRemoved).thenReturn(true)
        assertThat(press(KEYCODE_DPAD_CENTER)).isTrue()
        verifyZeroInteractions(transition)
        assertThat(unlock.isSelected).isTrue()
    }

    @Test
    fun canceledCenterDoesNotExpandOrUnlock() {
        press(KEYCODE_DPAD_DOWN)
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KEYCODE_DPAD_CENTER)
        assertThat(controller.interceptKey(down)).isTrue()
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        assertThat(controller.interceptKey(KeyEvent.changeFlags(up, KeyEvent.FLAG_CANCELED)))
            .isTrue()
        verifyZeroInteractions(transition)
        verify(manager, never()).showPrimaryBouncer(true)
    }

    @Test
    fun bouncerAndDozeDoNotConsumeNavigation() {
        whenever(manager.primaryBouncerIsOrWillBeShowing()).thenReturn(true)
        assertThat(press(KEYCODE_DPAD_DOWN)).isFalse()
        assertThat(press(KEYCODE_DPAD_CENTER)).isFalse()
        whenever(manager.primaryBouncerIsOrWillBeShowing()).thenReturn(false)
        whenever(state.isDozing).thenReturn(true)
        assertThat(press(KEYCODE_DPAD_DOWN)).isFalse()
    }

    private fun expand() {
        doAnswer {
                whenever(state.state).thenReturn(SHADE_LOCKED)
                null
            }
            .`when`(transition)
            .goToLockedShade(first, true)
        press(KEYCODE_DPAD_DOWN)
        press(KEYCODE_DPAD_CENTER)
    }

    @Test
    fun centerExpandsAndBackReturnsToSelectedRow() {
        expand()
        val text = window.requireViewById<TextView>(R.id.keyguard_notification_body)
        assertThat(text.text.toString()).isEqualTo("full message")
        verify(first, never()).performClick()
        press(KEYCODE_BACK)
        verify(state).setState(KEYGUARD)
        assertThat(unlock.isSelected).isFalse()
        assertThat(text.text.toString()).isEmpty()
    }

    @Test
    fun redactedUsesPresenterWithoutRenderingPrivateMessage() {
        whenever(first.canShowDpadContent()).thenReturn(false)
        expand()
        verify(first).requestPublicNotificationExpansion()
        assertThat(window.findViewById<View>(R.id.keyguard_notification_detail)).isNull()
    }

    @Test
    fun redactionAfterExpansionInvalidatesOpenAction() {
        whenever(first.hasOnClickListeners()).thenReturn(true)
        expand()
        whenever(first.canShowDpadContent()).thenReturn(false)
        press(KEYCODE_DPAD_CENTER)
        verify(first, never()).performClick()
        assertThat(unlock.isSelected).isTrue()
    }

    @Test
    fun downAndCenterInvokeOriginalActionInsteadOfOpen() {
        val actions = LinearLayout(context).apply { id = com.android.internal.R.id.actions }
        val action =
            object : TextView(context) {
                override fun isAttachedToWindow() = true
            }
        var clicked = false
        action.text = "Reply"
        action.setOnClickListener { clicked = true }
        actions.addView(action)
        whenever(first.showingLayout.expandedChild).thenReturn(actions)
        whenever(first.hasOnClickListeners()).thenReturn(true)
        expand()
        val viewport = (480 * context.resources.displayMetrics.density).toInt()
        val size = View.MeasureSpec.makeMeasureSpec(viewport, View.MeasureSpec.EXACTLY)
        window.measure(size, size)
        window.layout(0, 0, viewport, viewport)
        press(KEYCODE_DPAD_DOWN)
        press(KEYCODE_DPAD_CENTER)
        assertThat(clicked).isTrue()
        verify(first, never()).performClick()
    }

    @Test
    fun groupDoesNotIncludePrivateChildText() {
        val child = row(4)
        whenever(first.isSummaryWithChildren).thenReturn(true)
        whenever(first.attachedChildren).thenReturn(listOf(child))
        whenever(child.notificationParent).thenReturn(first)
        whenever(child.canShowDpadContent()).thenReturn(false)
        expand()
        val list = window.requireViewById<LinearLayout>(R.id.keyguard_notification_choices)
        assertThat((list.getChildAt(0) as TextView).text.toString())
            .isEqualTo(context.getString(com.android.internal.R.string.notification_hidden_text))
    }

    @Test
    fun touchResetsNavigation() {
        press(KEYCODE_DPAD_DOWN)
        assertThat(controller.onTouchDown()).isFalse()
        assertThat(unlock.isSelected).isTrue()
        assertThat(press(KEYCODE_DPAD_CENTER)).isTrue()
        assertThat(unlockClicks).isEqualTo(1)
    }
}
