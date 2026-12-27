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
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.children
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow

/**
 * A read-only message and a vertical list of shortcuts to SystemUI's actual notification controls.
 */
internal class KeyguardNotificationDetail(
    window: NotificationShadeWindowView,
    val row: ExpandableNotificationRow,
) {
    private val scroll =
        window.findViewById<ScrollView>(R.id.keyguard_notification_detail)
            ?: window.requireViewById<ViewStub>(R.id.keyguard_notification_detail_stub).inflate()
                as ScrollView
    private val title = scroll.requireViewById<TextView>(R.id.keyguard_notification_title)
    private val body = scroll.requireViewById<TextView>(R.id.keyguard_notification_body)
    private val choices = scroll.requireViewById<LinearLayout>(R.id.keyguard_notification_choices)
    private val targets = mutableListOf<View>()
    private val sbn = row.entry.sbn
    private val parent = row.notificationParent
    private val children =
        row.attachedChildren.orEmpty().filter {
            !it.isRemoved && !it.isDismissed && it.visibility != View.GONE
        }
    private val childNotifications = children.map { it.entry.sbn }
    private val childRedacted = children.map { !it.canShowDpadContent() }
    private var selected = 0

    init {
        choices.removeAllViews()
        title.text = sbn.notification.messageTitle() ?: sbn.packageName
        body.text = sbn.notification.messageBody()
        if (row.isSummaryWithChildren) {
            children.forEachIndexed { index, child ->
                val label =
                    if (childRedacted[index]) {
                        window.context.getString(
                            com.android.internal.R.string.notification_hidden_text
                        )
                    } else {
                        val notification = childNotifications[index].notification
                        listOfNotNull(notification.messageTitle(), notification.messageBody())
                            .joinToString("\n")
                            .ifBlank { childNotifications[index].packageName }
                    }
                addChoice(label, child)
            }
        } else {
            if (row.hasOnClickListeners()) {
                addChoice(window.context.getString(R.string.keyguard_notification_open), row)
            }
            // Only offer actions bound by SystemUI, including any suppression of individual
            // buttons.
            val layout = row.showingLayout
            val content = layout.expandedChild ?: layout.contractedChild
            val actions =
                content?.findViewById<View>(com.android.internal.R.id.actions) as? ViewGroup
            if (actions != null && actions.visibility == View.VISIBLE) {
                for (button in actions.children) {
                    if (!button.isAvailable()) continue
                    val label = button.contentDescription ?: (button as? TextView)?.text
                    if (!label.isNullOrBlank()) addChoice(label.toString(), button)
                }
            }
        }
        scroll.visibility = View.VISIBLE
        scroll.scrollTo(0, 0)
    }

    private fun addChoice(label: String, target: View) {
        val button =
            LayoutInflater.from(scroll.context)
                .inflate(R.layout.keyguard_notification_choice, choices, false) as TextView
        button.text = label
        if (target in children) {
            button.maxLines = 2
            button.ellipsize = android.text.TextUtils.TruncateAt.END
        }
        button.isSelected = targets.isEmpty()
        choices.addView(button)
        targets.add(target)
    }

    private fun View.isAvailable() =
        isEnabled && visibility == View.VISIBLE && hasOnClickListeners()

    /** Fail closed on replacement, removal, regrouping or a privacy change. */
    fun isCurrent(): Boolean =
        row.isAttachedToWindow &&
            !row.isRemoved &&
            !row.isDismissed &&
            row.visibility != View.GONE &&
            row.entry.sbn === sbn &&
            row.canShowDpadContent() &&
            row.notificationParent === parent &&
            (parent == null || parent.canShowDpadContent()) &&
            children.indices.all { i ->
                val child = children[i]
                child.notificationParent === row &&
                    !child.isRemoved &&
                    !child.isDismissed &&
                    child.visibility != View.GONE &&
                    child.entry.sbn === childNotifications[i] &&
                    child.canShowDpadContent() != childRedacted[i]
            }

    // Both choices.top and the action positions are relative to the padded scroll content.
    private val page: Int
        get() = (scroll.height - scroll.paddingTop - scroll.paddingBottom).coerceAtLeast(1)

    fun move(down: Boolean) {
        val current = choices.getChildAt(selected)
        val next = selected + if (down) 1 else -1
        val candidate = choices.getChildAt(next)
        val step = (page * 3 / 4).coerceAtLeast(1)
        if (current == null || candidate == null && !down) {
            scroll.scrollBy(0, if (down) step else -step)
            return
        }
        // Read a long message a page at a time before advancing past its first action.
        val bottom = scroll.scrollY + page
        if (down && choices.top + current.bottom > bottom) {
            scroll.scrollBy(0, minOf(step, choices.top + current.bottom - bottom))
            return
        }
        if (candidate == null) return
        current.isSelected = false
        selected = next
        candidate.isSelected = true
        val top = choices.top + candidate.top
        if (top < scroll.scrollY) {
            scroll.scrollTo(0, top)
        } else if (choices.top + candidate.bottom > bottom) {
            scroll.scrollBy(0, choices.top + candidate.bottom - bottom)
        }
    }

    fun activate(click: (View) -> Unit) {
        val target = targets.getOrNull(selected) ?: return
        val button = choices.getChildAt(selected)
        if (choices.top + button.top >= scroll.scrollY + page) {
            move(true)
            return
        }
        if (target.isAttachedToWindow && (target in children || target.isAvailable())) {
            click(target)
        }
    }

    fun hide() {
        scroll.visibility = View.GONE
        title.text = null
        body.text = null
        choices.removeAllViews()
    }
}

private fun Notification.messageTitle(): String? =
    (extras.getCharSequence(Notification.EXTRA_TITLE_BIG)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE))
        ?.toString()

private fun Notification.messageBody(): String? {
    val messages =
        Notification.MessagingStyle.Message.getMessagesFromBundleArray(
            extras.getParcelableArray(Notification.EXTRA_MESSAGES, Bundle::class.java)
        )
    if (messages.isNotEmpty()) {
        return messages.joinToString("\n") { message ->
            listOfNotNull(message.senderPerson?.name, message.text).joinToString(" — ")
        }
    }
    return extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        ?: extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n")
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
}
