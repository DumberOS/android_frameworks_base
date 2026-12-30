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

import android.graphics.drawable.Drawable
import android.os.RemoteException
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.android.internal.statusbar.IStatusBarService
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.res.R
import com.android.systemui.statusbar.LockscreenShadeTransitionController
import com.android.systemui.statusbar.StatusBarState.KEYGUARD
import com.android.systemui.statusbar.StatusBarState.SHADE_LOCKED
import com.android.systemui.statusbar.SysuiStatusBarStateController
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.stack.ExpandableViewState
import com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout
import com.android.systemui.statusbar.phone.CentralSurfaces
import com.android.systemui.statusbar.phone.StatusBarKeyguardViewManager
import com.android.systemui.statusbar.policy.KeyguardStateController
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi

/** Owns selection independently of Android focus, which may be on a button inside a RemoteView. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyguardNotificationDpadController
@Inject
constructor(
    private val state: SysuiStatusBarStateController,
    private val keyguard: KeyguardStateController,
    private val keyguardViewManager: StatusBarKeyguardViewManager,
    private val centralSurfaces: CentralSurfaces,
    private val qs: QuickSettingsController,
    private val transition: LockscreenShadeTransitionController,
    private val statusBar: IStatusBarService,
) {
    private lateinit var window: NotificationShadeWindowView
    private lateinit var stack: NotificationStackScrollLayout
    private lateinit var outline: Drawable
    private var selectedKey: String? = null // null selects Unlock
    // A row that was in the shelf and is moving up into the main stack after a dismissal.
    private var pendingKey: String? = null
    // A D-pad down arrived before the lock screen notification rows were attached after startup.
    private var pendingFirstSelection = false
    private var observingPreDraw = false
    private var highlighted: ExpandableNotificationRow? = null
    private var detail: KeyguardNotificationDetail? = null
    private val back = OnBackInvokedCallback { goBack() }
    private var backDispatcher: OnBackInvokedDispatcher? = null

    private val pendingFirstSelectionTimeout = Runnable {
        pendingFirstSelection = false
        updatePreDrawListener()
    }

    // Only observe layout while a notification is selected. Rows can move, be rebound, disappear
    // into the shelf, or become redacted without any further key events.
    private val preDraw =
        ViewTreeObserver.OnPreDrawListener {
            refreshSelection()
            true
        }

    fun bind(view: NotificationShadeWindowView, notifications: NotificationStackScrollLayout?) {
        if (notifications == null) return
        window = view
        stack = notifications
        outline = checkNotNull(view.context.getDrawable(R.drawable.keyguard_dpad_outline))
        view.viewTreeObserver.addOnWindowFocusChangeListener { focused ->
            if (!focused) reset(returnToKeyguard = true)
        }
        state.addCallback(
            object : StatusBarStateController.StateListener {
                override fun onDozingChanged(isDozing: Boolean) {
                    if (isDozing) reset()
                }

                override fun onStateChanged(newState: Int) {
                    if (newState != KEYGUARD && newState != SHADE_LOCKED) reset()
                }
            }
        )
    }

    private fun unlock() =
        window
            .findViewById<View>(R.id.keyguard_dpad_unlock)
            ?.findViewById<View>(R.id.lock_icon_view)

    private fun canNavigate() =
        centralSurfaces.isDeviceInteractive &&
            !state.isDozing &&
            keyguard.isVisible &&
            !keyguard.isKeyguardGoingAway &&
            !keyguard.isKeyguardFadingAway &&
            !keyguardViewManager.primaryBouncerIsOrWillBeShowing() &&
            !qs.expanded

    // Own both halves of a press even if a notification is removed before key-up. In particular,
    // a canceled Center must never become an unlock or a click on a different notification.
    private val presses = mutableMapOf<Int, Long>()
    private var armedKey = KeyEvent.KEYCODE_UNKNOWN
    private var pressedUnlock: View? = null

    private fun disarm() {
        armedKey = KeyEvent.KEYCODE_UNKNOWN
        pressedUnlock?.isPressed = false
        pressedUnlock = null
    }

    fun interceptKey(event: KeyEvent): Boolean {
        if (!::stack.isInitialized) return false
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) {
            if (presses.remove(code) != event.downTime) return false
            if (code != armedKey) return true
            val button = pressedUnlock
            disarm()
            if (event.isCanceled || !canNavigate()) return true
            when (code) {
                KeyEvent.KEYCODE_BACK -> goBack()
                KeyEvent.KEYCODE_DPAD_CENTER -> {
                    if (button == null) {
                        activate()
                    } else if (
                        state.state == KEYGUARD &&
                            selectedKey == null &&
                            button === unlock() &&
                            button.isShown &&
                            button.isEnabled
                    ) {
                        button.performClick()
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT -> dismissSelected(code == KeyEvent.KEYCODE_DPAD_RIGHT)
            }
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (event.repeatCount != 0) return presses[code] == event.downTime

        if (code != KeyEvent.KEYCODE_DPAD_DOWN) cancelPendingFirstSelection()
        disarm()
        val down = code == KeyEvent.KEYCODE_DPAD_DOWN
        val horizontal = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
        if (
            !down &&
                !horizontal &&
                code != KeyEvent.KEYCODE_DPAD_UP &&
                code != KeyEvent.KEYCODE_DPAD_CENTER &&
                code != KeyEvent.KEYCODE_BACK
        ) {
            // Let the normal keyguard path handle PIN digits and other confirmation keys.
            if (selectedKey != null && (KeyEvent.isConfirmKey(code) || event.isPrintingKey)) {
                reset(returnToKeyguard = true)
            }
            return false
        }
        if (!canNavigate() || (state.state != KEYGUARD && detail == null)) return false
        if (!down && code != KeyEvent.KEYCODE_DPAD_UP && selectedKey == null) {
            if (code != KeyEvent.KEYCODE_DPAD_CENTER) return false
            // With a fingerprint sensor or a different layout, leave Center to keyguard.
            val button = unlock() ?: return false
            if (!button.isShown || !button.isEnabled || !button.hasOnClickListeners()) return false
            button.requestFocus()
            button.isPressed = true
            pressedUnlock = button
        }
        // Only a highlighted notification can be swiped, never a detail or action button.
        if (horizontal && detail != null) return false

        presses[code] = event.downTime
        armedKey = code
        if (down || code == KeyEvent.KEYCODE_DPAD_UP) {
            detail?.move(down) ?: moveSelection(down)
        }
        return true
    }

    fun onTouchDown(): Boolean {
        val wasOpen = detail != null
        reset(returnToKeyguard = true)
        return wasOpen
    }

    private fun visibleRows() = buildList {
        for (i in 0 until stack.childCount) {
            val row = stack.getChildAt(i) as? ExpandableNotificationRow ?: continue
            if (row.isVisibleOnKeyguard()) add(row)
        }
    }

    private fun allRows() = buildList {
        for (i in 0 until stack.childCount) {
            val row = stack.getChildAt(i) as? ExpandableNotificationRow ?: continue
            if (!row.isDismissed && !row.isRemoved) add(row)
        }
    }

    private fun findStackRow(key: String): ExpandableNotificationRow? {
        for (i in 0 until stack.childCount) {
            val row = stack.getChildAt(i) as? ExpandableNotificationRow ?: continue
            if (row.entry.key == key && !row.isDismissed && !row.isRemoved) return row
        }
        return null
    }

    private fun dismissSelected(right: Boolean) {
        if (state.state != KEYGUARD || detail != null) return
        val rows = allRows()
        val index = rows.indexOfFirst { it.entry.key == selectedKey }
        if (index == -1) return reset()
        if (stack.dismissNotificationFromKey(rows[index], right)) {
            // Keep focus on the notification below, even if it first has to move up from the
            // shelf into the main stack.
            val next = rows.getOrNull(index + 1)
            if (next == null || next.isVisibleOnKeyguard()) {
                select(next)
            } else {
                selectPending(next)
            }
        }
    }

    private fun moveSelection(down: Boolean) {
        val rows = visibleRows()
        val index = rows.indexOfFirst { it.entry.key == selectedKey }
        if (rows.isEmpty()) {
            if (down && selectedKey == null) {
                // Notification rows can arrive after the keyguard is already visible on boot.
                pendingFirstSelection = true
                window.removeCallbacks(pendingFirstSelectionTimeout)
                window.postDelayed(
                    pendingFirstSelectionTimeout,
                    PENDING_FIRST_SELECTION_TIMEOUT_MS
                )
                updatePreDrawListener()
            } else {
                reset()
            }
        } else if (index == -1 && selectedKey != null) {
            reset()
        } else if (down && index == rows.lastIndex) {
            try {
                statusBar.showQuickSettingsOverlayFromKeyguard(
                    rows.map { it.entry.key }.toTypedArray()
                )
            } catch (e: RemoteException) {
                Log.w("KeyguardDpad", "Unable to open notification overlay", e)
            }
        } else {
            select(rows.getOrNull(index + if (down) 1 else -1))
        }
    }

    private fun updatePreDrawListener() {
        val observe = selectedKey != null || pendingFirstSelection
        if (observe == observingPreDraw) return
        observingPreDraw = observe
        if (observe) {
            window.viewTreeObserver.addOnPreDrawListener(preDraw)
        } else {
            window.viewTreeObserver.removeOnPreDrawListener(preDraw)
        }
    }

    private fun cancelPendingFirstSelection() {
        if (!pendingFirstSelection) return
        pendingFirstSelection = false
        window.removeCallbacks(pendingFirstSelectionTimeout)
    }

    private fun setSelection(row: ExpandableNotificationRow?) {
        val key = row?.entry?.key
        if (selectedKey == null && key != null) {
            backDispatcher = window.findOnBackInvokedDispatcher()
            backDispatcher?.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                back
            )
        } else if (selectedKey != null && key == null) {
            backDispatcher?.unregisterOnBackInvokedCallback(back)
            backDispatcher = null
        }
        selectedKey = key
        unlock()?.isSelected = key == null
        updatePreDrawListener()
    }

    private fun select(row: ExpandableNotificationRow?) {
        cancelPendingFirstSelection()
        pendingKey = null
        setSelection(row)
        highlight(row)
    }

    private fun selectPendingFirst(row: ExpandableNotificationRow) {
        pendingKey = null
        setSelection(row)
        highlight(row)
    }

    private fun selectPending(row: ExpandableNotificationRow) {
        cancelPendingFirstSelection()
        pendingKey = row.entry.key
        setSelection(row)
        highlight(null)
    }

    private fun highlight(row: ExpandableNotificationRow?) {
        var hostChanged = false
        if (highlighted !== row) {
            highlighted?.let { old ->
                old.overlay?.remove(outline)
                old.invalidate()
            }
            highlighted = row
            if (row != null) {
                row.overlay?.add(outline)
                hostChanged = true
            }
        }
        if (row != null) {
            val top = row.clipTopAmount
            val right = row.width
            val bottom = row.actualHeight - row.clipBottomAmount
            val bounds = outline.bounds
            if (bounds.left != 0 || bounds.top != top || bounds.right != right
                || bounds.bottom != bottom
            ) {
                outline.setBounds(0, top, right, bottom)
                hostChanged = true
            }
            // Adding the first drawable to an overlay doesn't reliably redraw the host row.
            if (hostChanged) row.invalidate()
        }
    }

    private fun refreshSelection() {
        if (pendingFirstSelection) {
            if (!canNavigate() || state.state != KEYGUARD) {
                reset()
            } else {
                val rows = visibleRows()
                if (rows.isNotEmpty()) {
                    val row = rows.first()
                    if (selectedKey != row.entry.key) {
                        selectPendingFirst(row)
                    } else {
                        highlight(row)
                    }
                }
            }
            return
        }
        val key = selectedKey ?: return
        val panel = detail
        if (!canNavigate()) {
            reset()
        } else if (panel != null) {
            if (state.state != SHADE_LOCKED || !panel.isCurrent()) reset(returnToKeyguard = true)
        } else if (state.state == KEYGUARD) {
            val pending = pendingKey
            if (pending != null) {
                val row = findStackRow(pending)
                if (row == null) {
                    select(null)
                } else if (row.isVisibleOnKeyguard()) {
                    select(row)
                }
            } else {
                val row = highlighted
                if (
                    row != null &&
                        row.parent === stack &&
                        row.entry.key == key &&
                        row.isVisibleOnKeyguard()
                ) {
                    highlight(row)
                } else {
                    select(visibleRows().firstOrNull { it.entry.key == key })
                }
            }
        } else {
            reset()
        }
    }

    private fun activate() {
        val key = selectedKey ?: return
        val panel = detail
        if (panel != null) {
            if (state.state != SHADE_LOCKED || !panel.isCurrent()) {
                reset(returnToKeyguard = true)
                return
            }
            panel.activate { target ->
                if (
                    target is ExpandableNotificationRow &&
                        target.isChildInGroup &&
                        target.notificationParent === panel.row
                ) {
                    showDetails(target)
                } else {
                    // Click the original SystemUI view so RemoteInput, work challenges and
                    // authentication-required actions all follow the same path as a tap.
                    reset()
                    target.performClick()
                    // A plain action (e.g. Mark read) can finish in place. Leave the shade
                    // available for the native reply editor and any authentication challenge.
                    if (
                        target !is ExpandableNotificationRow &&
                            target.getTag(com.android.internal.R.id.remote_input_tag) == null &&
                            state.state == SHADE_LOCKED &&
                            canNavigate()
                    ) {
                        state.setState(KEYGUARD)
                    }
                }
            }
            return
        }
        if (state.state != KEYGUARD) return
        val row = visibleRows().firstOrNull { it.entry.key == key } ?: return reset()
        transition.goToLockedShade(row)
        if (state.state == SHADE_LOCKED && canNavigate()) {
            showDetails(row)
        } else {
            // The shade was disabled, or the transition is waiting for authentication.
            reset()
        }
    }

    private fun showDetails(row: ExpandableNotificationRow) {
        highlight(null)
        if (!row.canShowDpadContent()) {
            reset()
            row.requestPublicNotificationExpansion()
            return
        }
        if (row.isChildInGroup) row.makeActionsVisibile()
        detail = KeyguardNotificationDetail(window, row)
    }

    private fun goBack() {
        val panel = detail
        if (panel == null || !canNavigate() || state.state != SHADE_LOCKED) {
            reset()
            return
        }
        val parent = panel.row.notificationParent
        if (parent != null && parent.entry.key == selectedKey) {
            showDetails(parent)
            return
        }
        panel.hide()
        detail = null
        state.setState(KEYGUARD)
    }

    private fun reset(returnToKeyguard: Boolean = false) {
        disarm()
        pendingKey = null
        cancelPendingFirstSelection()
        if (selectedKey == null) {
            updatePreDrawListener()
            return
        }
        val wasOpen = detail != null
        detail?.hide()
        detail = null
        select(null)
        if (
            wasOpen &&
                returnToKeyguard &&
                state.state == SHADE_LOCKED &&
                keyguard.isVisible &&
                !keyguard.isKeyguardGoingAway
        ) {
            state.setState(KEYGUARD)
        }
    }

    private companion object {
        const val PENDING_FIRST_SELECTION_TIMEOUT_MS = 5000L
    }
}

internal fun ExpandableNotificationRow.isVisibleOnKeyguard(): Boolean =
    isShown &&
        alpha > 0f &&
        !isDismissed &&
        !isRemoved &&
        !isInShelf &&
        actualHeight > clipTopAmount + clipBottomAmount &&
        (viewState.location and ExpandableViewState.VISIBLE_LOCATIONS) != 0 &&
        !viewState.hidden &&
        !viewState.inShelf &&
        !areGutsExposed()
