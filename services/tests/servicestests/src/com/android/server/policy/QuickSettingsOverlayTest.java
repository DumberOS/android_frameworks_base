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

package com.android.server.policy;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.List;

public class QuickSettingsOverlayTest {
    @Test
    public void selectsFirstUnseenInOverlayOrder() {
        assertEquals(2, QuickSettingsOverlay.firstUnseenNotification(
                List.of("b", "a", "new", "c"), List.of("a", "b")));
    }

    @Test
    public void filteredSummaryDoesNotSkipItsChildren() {
        assertEquals(1, QuickSettingsOverlay.firstUnseenNotification(
                List.of("a", "child", "b"), List.of("summary", "a")));
    }

    @Test
    public void fallsBackToStartWhenAllRemainingItemsWereVisible() {
        assertEquals(0, QuickSettingsOverlay.firstUnseenNotification(
                List.of("b", "a"), List.of("a", "removed", "b")));
    }
}
