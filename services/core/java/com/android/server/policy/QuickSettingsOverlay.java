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

import static android.app.Notification.VISIBILITY_PUBLIC;
import static android.app.Notification.VISIBILITY_SECRET;
import static android.view.WindowManager.LayoutParams.TYPE_KEYGUARD_DIALOG;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.INotificationManager;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.TetheringManager;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.UserHandle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.NotificationStats;
import android.service.notification.StatusBarNotification;
import android.telephony.TelephonyManager;
import android.text.InputType;
import android.text.TextUtils;
import android.util.MathUtils;
import android.util.Slog;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.animation.LinearInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.android.internal.display.BrightnessUtils;
import com.android.internal.statusbar.IStatusBarService;
import com.android.internal.statusbar.NotificationVisibility;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

final class QuickSettingsOverlay {
    private static final String TAG = "QuickSettingsOverlay";
    private static final String SETTING_VISIBLE_QUICK_SETTINGS_BUTTONS =
            "dumber_quick_settings_visible_buttons";
    private static final String SETTING_VISIBLE_QUICK_SETTINGS_BUTTONS_VERSION =
            "dumber_quick_settings_visible_buttons_version";
    private static final String SETTING_VISIBLE_QUICK_SETTINGS_SLIDERS =
            "dumber_quick_settings_visible_sliders";

    private static final int MODE_NOTIFICATIONS = 0;
    private static final int MODE_QUICK_SETTINGS = 1;

    private static final int ROW_FIRST_BUTTONS = 0;
    private static final int ROW_SECOND_BUTTONS = 1;
    private static final int BUTTON_ROW_COUNT = 3;
    private static final int VOLUME_COUNT = 4;
    private static final int BRIGHTNESS_STEPS = 10;
    private static final int HEADER_HEIGHT_DP = 64;
    private static final int VOLUME_ROW_HEIGHT_DP = 56;
    private static final int LEGACY_BUTTON_COUNT = 8;

    private static final int BUTTON_AIRPLANE = 0;
    private static final int BUTTON_RINGER = 1;
    private static final int BUTTON_DND = 2;
    private static final int BUTTON_HOTSPOT = 3;
    private static final int BUTTON_BATTERY_SAVER = 4;
    private static final int BUTTON_TOUCHSCREEN = 5;
    private static final int BUTTON_MOBILE_DATA = 6;
    private static final int BUTTON_FLASHLIGHT = 7;
    private static final int BUTTON_WIFI = 8;
    private static final int BUTTON_BLUETOOTH = 9;
    private static final int BUTTON_USB_TETHER = 10;
    private static final int BUTTON_USB_DEBUGGING = 11;
    private static final int BUTTONS_PER_ROW = 4;
    private static final int BUTTON_COUNT = BUTTON_ROW_COUNT * BUTTONS_PER_ROW;
    private static final int DEFAULT_VISIBLE_BUTTON_MASK = (1 << BUTTON_COUNT) - 1;
    private static final int SLIDER_BRIGHTNESS = 0;
    private static final int SLIDER_CALL_VOLUME = 1;
    private static final int SLIDER_MEDIA_VOLUME = 2;
    private static final int SLIDER_NOTIFICATION_VOLUME = 3;
    private static final int SLIDER_ALARM_VOLUME = 4;
    private static final int SLIDER_COUNT = VOLUME_COUNT + 1;
    private static final int DEFAULT_VISIBLE_SLIDER_MASK = (1 << SLIDER_COUNT) - 1;
    private static final int NOTIFICATION_DISMISS_ANIMATION_MS = 320;
    private static final int NOTIFICATION_REFRESH_DELAY_MS = 100;
    // Expansion time when turning on; total fade-in and contraction time when turning off.
    private static final int TOGGLE_ANIMATION_DURATION_MS = 300;
    private static final int TOGGLE_FADE_OUT_DURATION_MS = 1000;
    // Keep shorter than TOGGLE_ANIMATION_DURATION_MS to leave time for contraction.
    private static final int TOGGLE_FADE_IN_DURATION_MS = 150;
    private static final int NOTIFICATION_DISMISS_DISTANCE_DP = 120;
    private static final int NOTIFICATION_SWIPE_THRESHOLD_DP = 48;
    private static final int NOTIFICATION_TAP_MAX_VERTICAL_MOVEMENT_DP = 64;
    private static final String NOTIFICATIONS_LOCKED_MESSAGE =
            "Unlock phone to show notifications";
    private static final long STATE_REFRESH_INTERVAL_MS = 500;
    private final Runnable mRefreshStateRunnable = this::refreshVisibleState;
    private CameraManager.TorchCallback mTorchCallback;
    private final Handler mHandler = new Handler(Looper.myLooper());
    private final Runnable mRefreshNotificationsRunnable = this::refreshVisibleNotifications;
    private NotificationRefreshListener mNotificationListener;
    private ViewTreeObserver.OnPreDrawListener mNotificationScrollRestore;
    private boolean mNotificationsDirty;
    private boolean mNotificationTouchInProgress;

    private final Context mContext;
    private final WindowManager mWindowManager;
    private final AudioManager mAudioManager;
    private final ConnectivityManager mConnectivityManager;
    private final TetheringManager mTetheringManager;
    private final WifiManager mWifiManager;
    private final DisplayManager mDisplayManager;
    private final KeyguardManager mKeyguardManager;
    private final NotificationManager mNotificationManager;
    private final INotificationManager mNotificationService;
    private final IStatusBarService mStatusBarService;
    private final PowerManager mPowerManager;
    private final TelephonyManager mTelephonyManager;
    private final CameraManager mCameraManager;
    private final InputManager mInputManager;
    private final boolean mAutomaticBrightnessAvailable;
    private final LinearLayout mRoot;
    private final FrameLayout mHeader;
    private final TextView mCaption;
    private final TextView mRunningApps;
    private final String mSystemUiPackage;
    private final FrameLayout mSettingsButton;
    private final ScrollView mScrollView;
    private final LinearLayout mScrollableContent;
    private final LinearLayout mQuickSettingsContainer;
    private final LinearLayout mQuickSettingsConfigContainer;
    private final LinearLayout mNotificationsContainer;
    private final LinearLayout[] mButtonRows = new LinearLayout[BUTTON_ROW_COUNT];
    private final LinearLayout[] mButtons = new LinearLayout[BUTTON_COUNT];
    private final TextView[] mButtonStates = new TextView[BUTTON_COUNT];
    private final boolean[] mButtonActive = new boolean[BUTTON_COUNT];
    private final ValueAnimator[] mToggleAnimators = new ValueAnimator[BUTTON_COUNT];
    private final ToggleFeedbackDrawable[] mToggleFeedback =
            new ToggleFeedbackDrawable[BUTTON_COUNT];
    private final String[] mButtonLabels;
    private final String mNotificationsEmptyLabel;
    private final String mNotificationsCaption;
    private final String mConfigureQuickSettingsLabel;
    private final String mConfigItemShownLabel;
    private final String mConfigItemHiddenLabel;
    private final String mBrightnessLabel;
    private final String mAdaptiveBrightnessLabel;
    private final String mCallVolumeLabel;
    private final String mMediaVolumeLabel;
    private final String mNotificationVolumeLabel;
    private final String mAlarmVolumeLabel;
    private final boolean[] mButtonVisibility = new boolean[BUTTON_COUNT];
    private final boolean[] mSliderVisibility = new boolean[SLIDER_COUNT];
    private final BrightnessControl mBrightnessControl;
    private final VolumeControl[] mVolumeControls = new VolumeControl[VOLUME_COUNT];
    private final List<NotificationItem> mNotificationItems = new ArrayList<>();
    private final List<ActionMenuItem> mActionMenuItems = new ArrayList<>();
    private final List<ConfigItem> mConfigItems = new ArrayList<>();
    private final List<Integer> mVisibleButtonIndices = new ArrayList<>();
    private final List<Integer> mTouchscreenDeviceIds = new ArrayList<>();

    private int mMode = MODE_NOTIFICATIONS;
    private int mFocusedRow = ROW_FIRST_BUTTONS;
    private int mFocusedButton;
    private int mFocusedNotification;
    private int mFocusedConfigItem;
    private boolean mNotificationDismissInProgress;
    private boolean mShowingNotificationActionMenu;
    private boolean mShowingRemoteInputEditor;
    private boolean mShowingQuickSettingsConfig;
    private boolean mQuickSettingsHeaderFocused;
    private boolean mRunningAppsRequestPending;
    private int mRunningAppsRequestGeneration;
    private int mRunningAppsCount = -1;
    private long mPolicyHandledBackDownTime = -1;
    private boolean mTouchscreenEnabled = true;
    private boolean mFlashlightEnabled;
    private int mFocusedActionMenuItem;
    private NotificationItem mActionMenuSourceItem;
    private NotificationItem mRemoteInputSourceItem;
    private ActionMenuItem mRemoteInputActionItem;
    private RemoteInput mRemoteInput;
    private LinearLayout mRemoteInputEditor;
    private EditText mRemoteInputEditText;
    private String mRearFlashCameraId;
    private volatile boolean mShowing;

    QuickSettingsOverlay(Context context) {
        mContext = context;
        mSystemUiPackage = ComponentName.unflattenFromString(context.getString(
                com.android.internal.R.string.config_systemUIServiceComponent)).getPackageName();
        mWindowManager = context.getSystemService(WindowManager.class);
        mAudioManager = context.getSystemService(AudioManager.class);
        mConnectivityManager = context.getSystemService(ConnectivityManager.class);
        mTetheringManager = context.getSystemService(TetheringManager.class);
        mWifiManager = context.getSystemService(WifiManager.class);
        mDisplayManager = context.getSystemService(DisplayManager.class);
        mKeyguardManager = context.getSystemService(KeyguardManager.class);
        mNotificationManager = context.getSystemService(NotificationManager.class);
        mNotificationService = NotificationManager.getService();
        mStatusBarService = IStatusBarService.Stub.asInterface(
                ServiceManager.getService(Context.STATUS_BAR_SERVICE));
        mPowerManager = context.getSystemService(PowerManager.class);
        mTelephonyManager = context.getSystemService(TelephonyManager.class);
        mCameraManager = context.getSystemService(CameraManager.class);
        mInputManager = context.getSystemService(InputManager.class);
        mAutomaticBrightnessAvailable = context.getResources().getBoolean(
                com.android.internal.R.bool.config_automatic_brightness_available);
        mButtonLabels = context.getResources().getStringArray(
                com.android.internal.R.array.quick_settings_overlay_button_labels);
        mNotificationsEmptyLabel = context.getResources().getString(
                com.android.internal.R.string.quick_settings_overlay_no_notifications);
        mNotificationsCaption = context.getResources().getString(
                com.android.internal.R.string.quick_settings_overlay_notifications);
        mConfigureQuickSettingsLabel = context.getResources().getString(
                com.android.internal.R.string.quick_settings_overlay_configure);
        mConfigItemShownLabel = context.getResources().getString(
                com.android.internal.R.string.quick_settings_overlay_shown);
        mConfigItemHiddenLabel = context.getResources().getString(
                com.android.internal.R.string.quick_settings_overlay_hidden);
        mBrightnessLabel = context.getResources().getString(
                com.android.internal.R.string.quick_settings_overlay_brightness);
        mAdaptiveBrightnessLabel = context.getResources().getString(
                com.android.internal.R.string.quick_settings_overlay_adaptive_brightness);
        mCallVolumeLabel = context.getResources().getString(
                com.android.internal.R.string.quick_settings_overlay_call_volume);
        mMediaVolumeLabel = context.getResources().getString(
                com.android.internal.R.string.quick_settings_overlay_media_volume);
        mNotificationVolumeLabel = context.getResources().getString(
                com.android.internal.R.string.quick_settings_overlay_notification_volume);
        mAlarmVolumeLabel = context.getResources().getString(
                com.android.internal.R.string.quick_settings_overlay_alarm_volume);
        loadButtonVisibility();
        loadSliderVisibility();

        mRoot = new LinearLayout(context) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    mNotificationTouchInProgress = true;
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP
                        || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    mNotificationTouchInProgress = false;
                    if (mNotificationsDirty) {
                        scheduleNotificationOverlayRefresh();
                    }
                }
                return super.dispatchTouchEvent(event);
            }

            @Override
            public boolean dispatchKeyEvent(KeyEvent event) {
                if (handleRootKeyEvent(event)) {
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
        };
        mRoot.setOrientation(LinearLayout.VERTICAL);
        mRoot.setGravity(Gravity.CENTER_HORIZONTAL);
        mRoot.setFocusable(true);
        mRoot.setFocusableInTouchMode(true);
        mRoot.setPadding(dp(16), dp(16), dp(16), dp(16));
        mRoot.setBackground(makeBackground(0xcc101418, 0, dp(18)));
        mHeader = new FrameLayout(context);
        mRoot.addView(mHeader, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(HEADER_HEIGHT_DP)));

        mCaption = new TextView(context);
        mCaption.setTextColor(Color.WHITE);
        mCaption.setTextSize(16);
        mCaption.setGravity(Gravity.CENTER);
        mCaption.setMaxLines(2);
        mCaption.setEllipsize(TextUtils.TruncateAt.END);
        mCaption.setPadding(dp(40), 0, dp(40), 0);
        mHeader.addView(mCaption, new FrameLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                Gravity.CENTER));

        mSettingsButton = new FrameLayout(context);
        mSettingsButton.setClickable(true);
        mSettingsButton.setFocusable(false);
        mSettingsButton.setPadding(dp(4), dp(4), dp(4), dp(4));
        mSettingsButton.setOnClickListener(view -> {
            if (mMode != MODE_QUICK_SETTINGS || mShowingQuickSettingsConfig) {
                return;
            }
            mQuickSettingsHeaderFocused = true;
            showQuickSettingsConfig();
        });
        ImageView settingsIcon = new ImageView(context);
        settingsIcon.setImageResource(com.android.internal.R.drawable.ic_settings);
        settingsIcon.setColorFilter(Color.WHITE);
        mSettingsButton.addView(settingsIcon, new FrameLayout.LayoutParams(
                dp(20), dp(20), Gravity.CENTER));
        FrameLayout.LayoutParams settingsParams = new FrameLayout.LayoutParams(
                dp(28), dp(28), Gravity.END | Gravity.CENTER_VERTICAL);
        mHeader.addView(mSettingsButton, settingsParams);

        mScrollView = new ScrollView(context) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int maxHeight = getMaxBodyHeight();
                int cappedHeightSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST);
                super.onMeasure(widthMeasureSpec, cappedHeightSpec);
            }
        };
        mScrollView.setFillViewport(true);
        mRoot.addView(mScrollView, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT));

        mScrollableContent = new LinearLayout(context);
        mScrollableContent.setOrientation(LinearLayout.VERTICAL);
        mScrollView.addView(mScrollableContent, new FrameLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT));

        mQuickSettingsContainer = new LinearLayout(context);
        mQuickSettingsContainer.setOrientation(LinearLayout.VERTICAL);
        mScrollableContent.addView(mQuickSettingsContainer, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT));

        mQuickSettingsConfigContainer = new LinearLayout(context);
        mQuickSettingsConfigContainer.setOrientation(LinearLayout.VERTICAL);
        mScrollableContent.addView(mQuickSettingsConfigContainer, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT));

        mNotificationsContainer = new LinearLayout(context);
        mNotificationsContainer.setOrientation(LinearLayout.VERTICAL);
        mScrollableContent.addView(mNotificationsContainer, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT));

        LinearLayout firstButtonRow = addButtonRow(mQuickSettingsContainer);
        mButtonRows[ROW_FIRST_BUTTONS] = firstButtonRow;
        addButton(firstButtonRow, BUTTON_AIRPLANE,
                com.android.internal.R.drawable.ic_lock_airplane_mode);
        addQuickSettingsConfigItem(BUTTON_AIRPLANE,
                com.android.internal.R.drawable.ic_lock_airplane_mode);
        addButton(firstButtonRow, BUTTON_RINGER,
                com.android.internal.R.drawable.ic_volume);
        addQuickSettingsConfigItem(BUTTON_RINGER,
                com.android.internal.R.drawable.ic_volume);
        addButton(firstButtonRow, BUTTON_DND,
                com.android.internal.R.drawable.ic_qs_dnd);
        addQuickSettingsConfigItem(BUTTON_DND,
                com.android.internal.R.drawable.ic_qs_dnd);
        addButton(firstButtonRow, BUTTON_HOTSPOT,
                com.android.internal.R.drawable.ic_hotspot_transient_animation);
        addQuickSettingsConfigItem(BUTTON_HOTSPOT,
                com.android.internal.R.drawable.ic_hotspot_transient_animation);

        LinearLayout secondButtonRow = addButtonRow(mQuickSettingsContainer);
        mButtonRows[ROW_SECOND_BUTTONS] = secondButtonRow;
        addButton(secondButtonRow, BUTTON_BATTERY_SAVER,
                com.android.internal.R.drawable.ic_qs_battery_saver);
        addQuickSettingsConfigItem(BUTTON_BATTERY_SAVER,
                com.android.internal.R.drawable.ic_qs_battery_saver);
        addButton(secondButtonRow, BUTTON_TOUCHSCREEN,
                com.android.internal.R.drawable.ic_qs_one_handed_mode);
        addQuickSettingsConfigItem(BUTTON_TOUCHSCREEN,
                com.android.internal.R.drawable.ic_qs_one_handed_mode);
        addButton(secondButtonRow, BUTTON_MOBILE_DATA,
                com.android.internal.R.drawable.ic_menu);
        addQuickSettingsConfigItem(BUTTON_MOBILE_DATA,
                com.android.internal.R.drawable.ic_menu);
        addButton(secondButtonRow, BUTTON_FLASHLIGHT,
                com.android.internal.R.drawable.ic_qs_flashlight);
        addQuickSettingsConfigItem(BUTTON_FLASHLIGHT,
                com.android.internal.R.drawable.ic_qs_flashlight);
        LinearLayout thirdButtonRow = addButtonRow(mQuickSettingsContainer);
        mButtonRows[2] = thirdButtonRow;
        addButton(thirdButtonRow, BUTTON_WIFI,
                com.android.internal.R.drawable.ic_wifi_signal_4);
        addQuickSettingsConfigItem(BUTTON_WIFI,
                com.android.internal.R.drawable.ic_wifi_signal_4);
        addButton(thirdButtonRow, BUTTON_BLUETOOTH,
                com.android.internal.R.drawable.ic_qs_bluetooth);
        addQuickSettingsConfigItem(BUTTON_BLUETOOTH,
                com.android.internal.R.drawable.ic_qs_bluetooth);
        addButton(thirdButtonRow, BUTTON_USB_TETHER,
                com.android.internal.R.drawable.ic_usb_48dp);
        addQuickSettingsConfigItem(BUTTON_USB_TETHER,
                com.android.internal.R.drawable.ic_usb_48dp);
        addButton(thirdButtonRow, BUTTON_USB_DEBUGGING,
                com.android.internal.R.drawable.ic_lock_bugreport);
        addQuickSettingsConfigItem(BUTTON_USB_DEBUGGING,
                com.android.internal.R.drawable.ic_lock_bugreport);

        mRunningApps = new TextView(context);
        mRunningApps.setVisibility(View.GONE);
        mRunningApps.setText(com.android.internal.R.string.quick_settings_overlay_running_apps);
        mRunningApps.setTextColor(Color.WHITE);
        mRunningApps.setTextSize(13);
        mRunningApps.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        mRunningApps.setPadding(dp(12), dp(8), dp(12), dp(8));
        mRunningApps.setMinHeight(dp(48));
        mRunningApps.setClickable(true);
        mRunningApps.setOnClickListener(view -> showRunningApps());
        LinearLayout.LayoutParams runningAppsParams = new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        runningAppsParams.topMargin = dp(8);
        mQuickSettingsContainer.addView(mRunningApps, runningAppsParams);

        mBrightnessControl = addBrightnessControl();
        addQuickSettingsConfigSliderItem(SLIDER_BRIGHTNESS, mBrightnessLabel);
        addVolumeControl(0, mCallVolumeLabel, AudioManager.STREAM_VOICE_CALL, 0xff35a7ff);
        addQuickSettingsConfigSliderItem(SLIDER_CALL_VOLUME, mCallVolumeLabel);
        addVolumeControl(1, mMediaVolumeLabel, AudioManager.STREAM_MUSIC, 0xff30d158);
        addQuickSettingsConfigSliderItem(SLIDER_MEDIA_VOLUME, mMediaVolumeLabel);
        addVolumeControl(2, mNotificationVolumeLabel, AudioManager.STREAM_NOTIFICATION,
                0xffffb020);
        addQuickSettingsConfigSliderItem(SLIDER_NOTIFICATION_VOLUME, mNotificationVolumeLabel);
        addVolumeControl(3, mAlarmVolumeLabel, AudioManager.STREAM_ALARM, 0xffff5f57);
        addQuickSettingsConfigSliderItem(SLIDER_ALARM_VOLUME, mAlarmVolumeLabel);

        applyButtonVisibility();
        updateState();
    }

    void handleMenuPressed() {
        if (mShowing) {
            if (mMode == MODE_QUICK_SETTINGS && mShowingQuickSettingsConfig) {
                closeQuickSettingsConfig();
            } else {
                toggleMode();
            }
        } else {
            show(MODE_NOTIFICATIONS);
        }
    }

    void toggle() {
        handleMenuPressed();
    }

    boolean isShowing() {
        return mShowing;
    }

    void showFromKeyguard(String[] visibleKeys) {
        show(MODE_NOTIFICATIONS);
        if (!mShowing || mNotificationItems.isEmpty()) return;

        // The overlay filters summaries and has its own ordering and privacy rules.
        List<String> keys = new ArrayList<>(mNotificationItems.size());
        for (NotificationItem item : mNotificationItems) {
            keys.add(item.sbn.getKey());
        }
        mFocusedNotification = firstUnseenNotification(keys, Arrays.asList(visibleKeys));
        updateFocus(false);
        // The newly inflated rows have no height until the first layout pass.
        mNotificationScrollRestore = () -> {
            clearNotificationScrollRestore();
            scrollFocusedItemIntoView();
            return true;
        };
        mRoot.getViewTreeObserver().addOnPreDrawListener(mNotificationScrollRestore);
    }

    static int firstUnseenNotification(List<String> overlayKeys, List<String> visibleKeys) {
        for (int i = 0; i < overlayKeys.size(); i++) {
            if (!visibleKeys.contains(overlayKeys.get(i))) return i;
        }
        return 0;
    }

    void show(int mode) {
        if (mShowing || mWindowManager == null) {
            setMode(mode);
            return;
        }

        setMode(mode);
        updateState();
        WindowManager.LayoutParams attrs = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                TYPE_KEYGUARD_DIALOG,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        | WindowManager.LayoutParams.FLAG_DIM_BEHIND,
                PixelFormat.TRANSLUCENT);
        attrs.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        attrs.y = getOverlayTopOffset();
        attrs.dimAmount = 0.35f;
        attrs.setTitle("DumbDroidQuickSettingsOverlay");

        try {
            mWindowManager.addView(mRoot, attrs);
            mShowing = true;
            mRoot.requestFocus();
            startStateMonitoring();
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to show quick settings overlay", e);
        }
    }

    void hide() {
        if (!mShowing || mWindowManager == null) {
            return;
        }
        stopStateMonitoring();
        cancelToggleAnimations();
        try {
            mWindowManager.removeView(mRoot);
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to hide quick settings overlay", e);
        } finally {
            mShowing = false;
        }
    }

    boolean handleBackPressed() {
        if (mMode == MODE_QUICK_SETTINGS && mShowingQuickSettingsConfig) {
            closeQuickSettingsConfig();
            return true;
        }
        if (mShowingRemoteInputEditor) {
            closeRemoteInputEditor(true);
            return true;
        }
        if (mShowingNotificationActionMenu) {
            closeNotificationActionMenu();
            return true;
        }
        hide();
        return true;
    }

    boolean handleBackPressed(long downTime) {
        mPolicyHandledBackDownTime = downTime;
        return handleBackPressed();
    }

    private boolean handleRootKeyEvent(KeyEvent event) {
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    handleUpDown(false);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    handleUpDown(true);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    handleLeftRight(false);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    handleLeftRight(true);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    activateFocusedItem();
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    if (mMode == MODE_QUICK_SETTINGS && mShowingQuickSettingsConfig) {
                        closeQuickSettingsConfig();
                    } else {
                        toggleMode();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (shouldConsumePolicyHandledBack(event)) {
                    return true;
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    handleBackPressed();
                }
                return true;
            default:
                return false;
        }
    }

    private boolean shouldConsumePolicyHandledBack(KeyEvent event) {
        if (event.getDownTime() != mPolicyHandledBackDownTime) {
            return false;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            mPolicyHandledBackDownTime = -1;
        }
        return true;
    }

    private void toggleMode() {
        if (mMode == MODE_QUICK_SETTINGS && mShowingQuickSettingsConfig) {
            closeQuickSettingsConfig();
            return;
        }
        resetNotificationOverlayState();
        setMode(mMode == MODE_NOTIFICATIONS ? MODE_QUICK_SETTINGS : MODE_NOTIFICATIONS);
    }

    private void setMode(int mode) {
        cancelToggleAnimations();
        mMode = mode;
        resetNotificationOverlayState();
        mShowingQuickSettingsConfig = false;
        mQuickSettingsHeaderFocused = false;
        if (mMode == MODE_NOTIFICATIONS) {
            refreshNotifications();
        } else {
            ensureQuickSettingsFocus();
            updateState();
        }
        updatePageVisibility();
        mRoot.removeCallbacks(mRefreshStateRunnable);
        if (mShowing) {
            refreshVisibleState();
        }
        mScrollView.scrollTo(0, 0);
        updateFocus();
    }

    private LinearLayout addButtonRow(LinearLayout container) {
        LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(70));
        params.topMargin = dp(8);
        container.addView(row, params);
        return row;
    }

    private void addButton(LinearLayout parent, int index, int iconRes) {
        LinearLayout button = new LinearLayout(mContext);
        button.setOrientation(LinearLayout.VERTICAL);
        button.setGravity(Gravity.CENTER);
        button.setPadding(dp(6), dp(8), dp(6), dp(8));
        button.setClickable(true);
        button.setOnClickListener(view -> {
            focusButton(index);
            activateButton(index);
        });

        ImageView icon = new ImageView(mContext);
        icon.setImageResource(iconRes);
        icon.setColorFilter(Color.WHITE);
        button.addView(icon, new LinearLayout.LayoutParams(dp(28), dp(28)));

        TextView state = new TextView(mContext);
        state.setTextColor(Color.WHITE);
        state.setTextSize(11);
        state.setGravity(Gravity.CENTER);
        state.setVisibility(index == BUTTON_RINGER ? View.VISIBLE : View.GONE);
        button.addView(state, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(20)));

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                WindowManager.LayoutParams.MATCH_PARENT, 1f);
        if (index % BUTTONS_PER_ROW > 0) {
            params.leftMargin = dp(8);
        }
        parent.addView(button, params);

        mButtons[index] = button;
        mButtonStates[index] = state;
    }

    private void addQuickSettingsConfigItem(int buttonIndex, int iconRes) {
        LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setMinimumHeight(dp(56));
        row.setClickable(true);

        ImageView icon = new ImageView(mContext);
        icon.setImageResource(iconRes);
        icon.setColorFilter(Color.WHITE);
        row.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));

        TextView label = new TextView(mContext);
        label.setText(mButtonLabels[buttonIndex]);
        label.setTextColor(Color.WHITE);
        label.setTextSize(15);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                0, WindowManager.LayoutParams.WRAP_CONTENT, 1f);
        labelParams.leftMargin = dp(12);
        row.addView(label, labelParams);

        TextView state = new TextView(mContext);
        state.setTextColor(0xff8fd0ff);
        state.setTextSize(12);
        row.addView(state, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT));

        ConfigItem item = new ConfigItem(ConfigItem.TYPE_BUTTON, buttonIndex, row, state);
        row.setOnClickListener(view -> {
            int index = mConfigItems.indexOf(item);
            if (index >= 0) {
                mFocusedConfigItem = index;
                toggleConfigItem(item);
            }
        });
        mConfigItems.add(item);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(8);
        mQuickSettingsConfigContainer.addView(row, rowParams);
    }

    private void addQuickSettingsConfigSliderItem(int sliderIndex, String labelText) {
        LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setMinimumHeight(dp(56));
        row.setClickable(true);

        View indicator = new View(mContext);
        indicator.setBackground(makeBackground(0xff8fd0ff, 0, dp(4)));
        row.addView(indicator, new LinearLayout.LayoutParams(dp(24), dp(10)));

        TextView label = new TextView(mContext);
        label.setText(labelText);
        label.setTextColor(Color.WHITE);
        label.setTextSize(15);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                0, WindowManager.LayoutParams.WRAP_CONTENT, 1f);
        labelParams.leftMargin = dp(12);
        row.addView(label, labelParams);

        TextView state = new TextView(mContext);
        state.setTextColor(0xff8fd0ff);
        state.setTextSize(12);
        row.addView(state, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT));

        ConfigItem item = new ConfigItem(ConfigItem.TYPE_SLIDER, sliderIndex, row, state);
        row.setOnClickListener(view -> {
            int index = mConfigItems.indexOf(item);
            if (index >= 0) {
                mFocusedConfigItem = index;
                toggleConfigItem(item);
            }
        });
        mConfigItems.add(item);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = dp(8);
        mQuickSettingsConfigContainer.addView(row, rowParams);
    }

    private BrightnessControl addBrightnessControl() {
        LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(8), dp(16), dp(8));
        row.setClickable(true);
        row.setOnTouchListener((view, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP) {
                int width = view.getWidth() - view.getPaddingLeft() - view.getPaddingRight();
                setBrightnessFromTouch(event.getX() - view.getPaddingLeft(), width);
            }
            return true;
        });

        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(VOLUME_ROW_HEIGHT_DP));
        rowParams.topMargin = dp(8);
        mQuickSettingsContainer.addView(row, rowParams);

        FrameLayout track = new FrameLayout(mContext);
        track.setBackground(makeBackground(0xff151d24, 0, dp(8)));
        track.setClickable(true);
        track.setOnTouchListener((view, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP) {
                setBrightnessFromTouch(event.getX(), view.getWidth());
            }
            return true;
        });
        row.addView(track, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(16)));

        LinearLayout fillContainer = new LinearLayout(mContext);
        fillContainer.setOrientation(LinearLayout.HORIZONTAL);
        track.addView(fillContainer, new FrameLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT));

        View fill = new View(mContext);
        fill.setBackground(makeBackground(0xfff4d35e, 0, dp(8)));
        fillContainer.addView(fill, new LinearLayout.LayoutParams(0,
                WindowManager.LayoutParams.MATCH_PARENT, 0f));

        View empty = new View(mContext);
        fillContainer.addView(empty, new LinearLayout.LayoutParams(0,
                WindowManager.LayoutParams.MATCH_PARENT, 1f));

        TextView autoLabel = new TextView(mContext);
        autoLabel.setText("Auto");
        autoLabel.setTextColor(Color.WHITE);
        autoLabel.setTextSize(11);
        autoLabel.setGravity(Gravity.CENTER);
        autoLabel.setVisibility(View.GONE);
        track.addView(autoLabel, new FrameLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                Gravity.CENTER));

        return new BrightnessControl(row, fillContainer, fill, empty, autoLabel);
    }

    private void addVolumeControl(int index, String label, int stream, int color) {
        LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(8), dp(16), dp(8));
        row.setClickable(true);
        row.setOnTouchListener((view, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP) {
                int width = view.getWidth() - view.getPaddingLeft() - view.getPaddingRight();
                setVolumeFromTouch(index, event.getX() - view.getPaddingLeft(), width);
            }
            return true;
        });

        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(VOLUME_ROW_HEIGHT_DP));
        rowParams.topMargin = dp(8);
        mQuickSettingsContainer.addView(row, rowParams);

        LinearLayout track = new LinearLayout(mContext);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(makeBackground(0xff151d24, 0, dp(8)));
        track.setClickable(true);
        track.setOnTouchListener((view, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP) {
                setVolumeFromTouch(index, event.getX(), view.getWidth());
            }
            return true;
        });
        row.addView(track, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(16)));

        View fill = new View(mContext);
        fill.setBackground(makeBackground(color, 0, dp(8)));
        track.addView(fill, new LinearLayout.LayoutParams(0,
                WindowManager.LayoutParams.MATCH_PARENT, 0f));

        View empty = new View(mContext);
        track.addView(empty, new LinearLayout.LayoutParams(0,
                WindowManager.LayoutParams.MATCH_PARENT, 1f));

        mVolumeControls[index] = new VolumeControl(label, stream, row, fill, empty);
    }

    private void handleUpDown(boolean down) {
        if (mMode == MODE_NOTIFICATIONS) {
            if (mShowingRemoteInputEditor) {
                return;
            }
            if (mShowingNotificationActionMenu) {
                if (mActionMenuItems.isEmpty()) {
                    return;
                }
                mFocusedActionMenuItem = MathUtils.constrain(
                        mFocusedActionMenuItem + (down ? 1 : -1),
                        0, mActionMenuItems.size() - 1);
                updateFocus();
                return;
            }
            if (mNotificationItems.isEmpty() || mNotificationDismissInProgress) {
                return;
            }
            mFocusedNotification = MathUtils.constrain(mFocusedNotification + (down ? 1 : -1),
                    0, mNotificationItems.size() - 1);
            updateFocus();
            return;
        }
        if (mShowingQuickSettingsConfig) {
            if (mConfigItems.isEmpty()) {
                return;
            }
            mFocusedConfigItem = MathUtils.constrain(mFocusedConfigItem + (down ? 1 : -1), 0,
                    mConfigItems.size() - 1);
            updateFocus();
            return;
        }
        if (mQuickSettingsHeaderFocused) {
            if (down) {
                focusFirstQuickSettingsControl();
            }
            return;
        }
        if (!down && mFocusedRow == getFirstQuickSettingsFocusableRow()) {
            mQuickSettingsHeaderFocused = true;
            updateFocus();
            return;
        }
        int focusedCenterX = getQuickSettingsFocusedCenterX();
        int targetRow = findFocusableQuickSettingsRow(mFocusedRow + (down ? 1 : -1), down);
        if (targetRow == mFocusedRow) {
            return;
        }
        mQuickSettingsHeaderFocused = false;
        mFocusedRow = targetRow;
        if (isButtonRowFocused()) {
            mFocusedButton = findNearestButtonColumnForRow(mFocusedRow, focusedCenterX);
        }
        updateFocus();
    }

    private void handleLeftRight(boolean right) {
        if (mMode == MODE_NOTIFICATIONS) {
            if (mShowingNotificationActionMenu || mShowingRemoteInputEditor) {
                return;
            }
            dismissFocusedNotification(right, true);
            return;
        }
        handleQuickSettingsLeftRight(right);
    }

    private void handleQuickSettingsLeftRight(boolean right) {
        if (mShowingQuickSettingsConfig || mQuickSettingsHeaderFocused) {
            return;
        }
        if (isBrightnessRowFocused()) {
            changeBrightness(right);
            return;
        }
        if (isVolumeRowFocused()) {
            changeFocusedVolume(right);
            return;
        }

        int nextButton = findNextVisibleButtonInRow(mFocusedRow, mFocusedButton, right);
        if (nextButton >= 0) {
            mFocusedButton = nextButton;
            updateFocus();
        }
    }

    private void activateFocusedItem() {
        if (mMode == MODE_NOTIFICATIONS) {
            if (mShowingRemoteInputEditor) {
                submitRemoteInput();
                return;
            }
            if (mShowingNotificationActionMenu) {
                activateFocusedActionMenuItem();
                return;
            }
            activateFocusedNotification();
        } else if (mShowingQuickSettingsConfig) {
            if (!mConfigItems.isEmpty()) {
                toggleConfigItem(mConfigItems.get(mFocusedConfigItem));
            }
        } else if (mQuickSettingsHeaderFocused) {
            showQuickSettingsConfig();
        } else if (isRunningAppsRowFocused()) {
            showRunningApps();
        } else if (isBrightnessRowFocused()) {
            toggleAutoBrightness();
        } else {
            activateFocusedButton();
        }
    }

    private void refreshNotifications() {
        clearNotificationScrollRestore();
        mNotificationsDirty = false;
        String focusedKey = mFocusedNotification >= 0
                && mFocusedNotification < mNotificationItems.size()
                ? mNotificationItems.get(mFocusedNotification).sbn.getKey() : null;
        mNotificationItems.clear();
        mNotificationsContainer.removeAllViews();

        if (shouldHideNotificationsOnLockscreen()) {
            showNotificationsMessage(NOTIFICATIONS_LOCKED_MESSAGE);
            mFocusedNotification = 0;
            return;
        }

        StatusBarNotification[] notifications = getActiveNotifications();
        for (StatusBarNotification sbn : notifications) {
            if (!shouldShowNotification(sbn)) {
                continue;
            }
            int visibility = getNotificationVisibilityForOverlay(sbn);
            if (visibility == NotificationPresentation.HIDDEN) {
                continue;
            }
            NotificationItem item = createNotificationItem(sbn, visibility);
            mNotificationItems.add(item);
            mNotificationsContainer.addView(item.row, new LinearLayout.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT));
        }

        if (mNotificationItems.isEmpty()) {
            showNotificationsMessage(mNotificationsEmptyLabel);
            mFocusedNotification = 0;
            return;
        }

        for (int i = 0; i < mNotificationItems.size(); i++) {
            if (mNotificationItems.get(i).sbn.getKey().equals(focusedKey)) {
                mFocusedNotification = i;
                return;
            }
        }
        mFocusedNotification = MathUtils.constrain(mFocusedNotification, 0,
                mNotificationItems.size() - 1);
    }

    private boolean shouldShowNotification(StatusBarNotification sbn) {
        return !sbn.isAppOrSystemGroupSummary();
    }

    private void showNotificationsMessage(String message) {
        TextView text = new TextView(mContext);
        text.setText(message);
        text.setTextColor(Color.WHITE);
        text.setTextSize(16);
        text.setGravity(Gravity.CENTER);
        mNotificationsContainer.addView(text, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(72)));
    }

    private boolean shouldHideNotificationsOnLockscreen() {
        int userId = getCurrentUserId();
        return isDeviceLockedForNotifications(userId) && !userAllowsNotificationsInPublic(userId);
    }

    private int getNotificationVisibilityForOverlay(StatusBarNotification sbn) {
        if (!isDeviceLockedForNotifications(getCurrentUserId())) {
            return NotificationPresentation.FULL;
        }

        if (getNotificationLockscreenVisibility(sbn) == VISIBILITY_SECRET) {
            return NotificationPresentation.HIDDEN;
        }
        if (!userAllowsPrivateNotificationsInPublic(getCurrentUserId())
                && getNotificationLockscreenVisibility(sbn) != VISIBILITY_PUBLIC) {
            return NotificationPresentation.REDACTED;
        }
        return NotificationPresentation.FULL;
    }

    private int getNotificationLockscreenVisibility(StatusBarNotification sbn) {
        Notification notification = sbn.getNotification();
        if (notification == null) {
            return Notification.VISIBILITY_PRIVATE;
        }
        return notification.visibility;
    }

    private boolean userAllowsNotificationsInPublic(int userId) {
        return Settings.Secure.getIntForUser(
                mContext.getContentResolver(),
                Settings.Secure.LOCK_SCREEN_SHOW_NOTIFICATIONS,
                1,
                userId) != 0;
    }

    private boolean userAllowsPrivateNotificationsInPublic(int userId) {
        return Settings.Secure.getIntForUser(
                mContext.getContentResolver(),
                Settings.Secure.LOCK_SCREEN_ALLOW_PRIVATE_NOTIFICATIONS,
                0,
                userId) != 0;
    }

    private boolean isDeviceLockedForNotifications(int userId) {
        return mKeyguardManager != null && userId >= 0 && mKeyguardManager.isDeviceLocked(userId);
    }

    private int getCurrentUserId() {
        return ActivityManager.getCurrentUser();
    }

    private Notification.Action[] getVisibleNotificationActions(StatusBarNotification sbn) {
        Notification.Action[] actions = sbn.getNotification().actions;
        if (actions == null || actions.length == 0) {
            return new Notification.Action[0];
        }

        List<Notification.Action> visibleActions = new ArrayList<>();
        for (Notification.Action action : actions) {
            if (action == null || action.actionIntent == null || TextUtils.isEmpty(action.title)) {
                continue;
            }
            visibleActions.add(action);
        }
        return visibleActions.toArray(new Notification.Action[0]);
    }

    private String getNotificationActionSummary(StatusBarNotification sbn) {
        Notification.Action[] actions = getVisibleNotificationActions(sbn);
        if (actions.length == 0) {
            return "";
        }

        StringBuilder builder = new StringBuilder();
        int displayed = Math.min(actions.length, 3);
        for (int i = 0; i < displayed; i++) {
            if (i > 0) {
                builder.append(" | ");
            }
            builder.append(actions[i].title);
        }
        if (actions.length > displayed) {
            builder.append(" +").append(actions.length - displayed);
        }
        return builder.toString();
    }

    private void showNotificationActionMenu(NotificationItem item) {
        showNotificationActionMenu(item, 0);
    }

    private void showNotificationActionMenu(NotificationItem item, int focusedIndex) {
        clearRemoteInputEditorState();
        mShowingNotificationActionMenu = true;
        mActionMenuSourceItem = item;
        mFocusedActionMenuItem = focusedIndex;
        mActionMenuItems.clear();
        mNotificationsContainer.removeAllViews();

        addActionMenuItem("Open", null, -1);
        Notification.Action[] actions = getVisibleNotificationActions(item.sbn);
        for (int i = 0; i < actions.length; i++) {
            addActionMenuItem(actions[i].title.toString(), actions[i], i);
        }
        mFocusedActionMenuItem = MathUtils.constrain(mFocusedActionMenuItem, 0,
                Math.max(0, mActionMenuItems.size() - 1));
        mRoot.requestFocus();
        updateFocus();
    }

    private void closeNotificationActionMenu() {
        clearRemoteInputEditorState();
        mShowingNotificationActionMenu = false;
        mActionMenuSourceItem = null;
        mActionMenuItems.clear();
        refreshNotifications();
        mRoot.requestFocus();
        updateFocus();
    }

    private void addActionMenuItem(String label, Notification.Action action, int actionIndex) {
        LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setMinimumHeight(dp(56));
        row.setClickable(true);

        TextView title = new TextView(mContext);
        title.setText(label);
        title.setTextColor(Color.WHITE);
        title.setTextSize(15);
        row.addView(title, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT));

        if (action != null && getTextRemoteInput(action) != null) {
            TextView detail = new TextView(mContext);
            detail.setText("Requires input");
            detail.setTextColor(0xffc7d0d9);
            detail.setTextSize(11);
            row.addView(detail, new LinearLayout.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT));
        }

        ActionMenuItem item = new ActionMenuItem(label, action, actionIndex, row);
        row.setOnClickListener(view -> {
            int index = mActionMenuItems.indexOf(item);
            if (index >= 0) {
                mFocusedActionMenuItem = index;
                activateFocusedActionMenuItem();
            }
        });
        mActionMenuItems.add(item);
        mNotificationsContainer.addView(row, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT));
    }

    private boolean hasActionRemoteInput(Notification.Action action) {
        return action != null && action.getRemoteInputs() != null
                && action.getRemoteInputs().length > 0;
    }

    private RemoteInput getTextRemoteInput(Notification.Action action) {
        if (!hasActionRemoteInput(action)) {
            return null;
        }
        RemoteInput fallback = null;
        for (RemoteInput remoteInput : action.getRemoteInputs()) {
            if (remoteInput == null) {
                continue;
            }
            if (remoteInput.getAllowFreeFormInput()) {
                return remoteInput;
            }
            if (fallback == null) {
                fallback = remoteInput;
            }
        }
        return fallback;
    }

    private void dismissStatusBarNotification(StatusBarNotification sbn, int rank, int count)
            throws RemoteException {
        NotificationVisibility visibility = NotificationVisibility.obtain(
                sbn.getKey(),
                MathUtils.constrain(rank, 0, Math.max(0, count - 1)),
                count,
                true,
                NotificationVisibility.NotificationLocation.LOCATION_MAIN_AREA);
        mStatusBarService.onNotificationClear(
                sbn.getPackageName(),
                sbn.getUserId(),
                sbn.getKey(),
                NotificationStats.DISMISSAL_SHADE,
                NotificationStats.DISMISS_SENTIMENT_NEUTRAL,
                visibility);
    }

    private StatusBarNotification getDismissableSummaryFor(NotificationItem item,
            StatusBarNotification[] activeNotifications) {
        StatusBarNotification sbn = item.sbn;
        if (!sbn.isGroup() || sbn.getNotification().isGroupSummary()) {
            return null;
        }

        StatusBarNotification summary = null;
        int childCount = 0;
        for (StatusBarNotification candidate : activeNotifications) {
            if (!sbn.getGroupKey().equals(candidate.getGroupKey())
                    || candidate.getUserId() != sbn.getUserId()) {
                continue;
            }
            if (candidate.isAppOrSystemGroupSummary()) {
                summary = candidate;
            } else {
                childCount++;
            }
        }
        return childCount == 1 && summary != null && summary.isClearable() ? summary : null;
    }

    private void scheduleNotificationOverlayRefresh() {
        if (!mShowing || mMode != MODE_NOTIFICATIONS) {
            return;
        }
        mNotificationsDirty = true;
        // Coalesce bursts without postponing the refresh indefinitely for busy apps.
        if (!mHandler.hasCallbacks(mRefreshNotificationsRunnable)) {
            mHandler.postDelayed(mRefreshNotificationsRunnable, NOTIFICATION_REFRESH_DELAY_MS);
        }
    }

    private void refreshVisibleNotifications() {
        if (!mShowing || mMode != MODE_NOTIFICATIONS || !mNotificationsDirty
                || !isShowingNotificationList() || mNotificationDismissInProgress
                || mNotificationTouchInProgress) {
            // Closing an action/reply view reloads the list; touch/dismiss completion
            // schedules any pending update without destroying an interaction in progress.
            return;
        }
        final int scrollY = mScrollView.getScrollY();
        String anchorKey = null;
        int anchorOffset = 0;
        for (NotificationItem item : mNotificationItems) {
            int top = getRelativeTop(item.row, mScrollableContent);
            if (top + item.row.getHeight() > scrollY) {
                anchorKey = item.sbn.getKey();
                anchorOffset = top - scrollY;
                break;
            }
        }
        refreshNotifications();
        updateFocus(false);
        final String key = anchorKey;
        final int offset = anchorOffset;
        mNotificationScrollRestore = () -> {
            clearNotificationScrollRestore();
            if (mShowing && mMode == MODE_NOTIFICATIONS && isShowingNotificationList()) {
                int target = scrollY;
                for (NotificationItem item : mNotificationItems) {
                    if (item.sbn.getKey().equals(key)) {
                        target = getRelativeTop(item.row, mScrollableContent) - offset;
                        break;
                    }
                }
                mScrollView.scrollTo(0, Math.max(0, target));
            }
            return true;
        };
        // Row heights/positions are only valid after layout, immediately before drawing.
        mRoot.getViewTreeObserver().addOnPreDrawListener(mNotificationScrollRestore);
    }

    private void clearNotificationScrollRestore() {
        if (mNotificationScrollRestore != null) {
            mRoot.getViewTreeObserver().removeOnPreDrawListener(mNotificationScrollRestore);
            mNotificationScrollRestore = null;
        }
    }

    private final class NotificationRefreshListener extends NotificationListenerService {
        private void onNotificationsChanged() {
            // NotificationListenerService dispatches on the main looper; this overlay
            // belongs to the policy looper. Ignore callbacks from an earlier showing.
            mHandler.post(() -> {
                if (mNotificationListener == this) {
                    scheduleNotificationOverlayRefresh();
                }
            });
        }

        @Override
        public void onListenerConnected() {
            onNotificationsChanged();
        }

        @Override
        public void onNotificationPosted(StatusBarNotification sbn) {
            onNotificationsChanged();
        }

        @Override
        public void onNotificationRemoved(StatusBarNotification sbn) {
            onNotificationsChanged();
        }

        @Override
        public void onNotificationRankingUpdate(RankingMap rankingMap) {
            onNotificationsChanged();
        }
    }

    private StatusBarNotification[] getActiveNotifications() {
        if (mNotificationService == null) {
            return new StatusBarNotification[0];
        }
        try {
            return mNotificationService.getActiveNotificationsWithAttribution(
                    mContext.getPackageName(), mContext.getAttributionTag());
        } catch (RemoteException e) {
            Slog.w(TAG, "Unable to fetch active notifications", e);
        } catch (SecurityException e) {
            Slog.w(TAG, "Missing permission to fetch active notifications", e);
        }
        return new StatusBarNotification[0];
    }

    private NotificationItem createNotificationItem(StatusBarNotification sbn, int visibility) {
        LinearLayout row = new LinearLayout(mContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));

        ImageView icon = new ImageView(mContext);
        Notification notification = sbn.getNotification();
        if (notification.getSmallIcon() != null) {
            icon.setImageIcon(notification.getSmallIcon());
        } else {
            icon.setImageResource(com.android.internal.R.drawable.ic_menu);
        }
        icon.setColorFilter(Color.WHITE);
        row.addView(icon, new LinearLayout.LayoutParams(dp(32), dp(32)));

        LinearLayout textColumn = new LinearLayout(mContext);
        textColumn.setOrientation(LinearLayout.VERTICAL);
        textColumn.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0,
                WindowManager.LayoutParams.MATCH_PARENT, 1f);
        textParams.leftMargin = dp(12);
        row.addView(textColumn, textParams);

        TextView title = new TextView(mContext);
        title.setText(getNotificationTitle(sbn, visibility));
        title.setTextColor(Color.WHITE);
        title.setTextSize(15);
        title.setSingleLine(true);
        textColumn.addView(title, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(28)));

        TextView description = new TextView(mContext);
        description.setText(getNotificationDescription(sbn, visibility));
        description.setTextColor(0xffc7d0d9);
        description.setTextSize(12);
        description.setSingleLine(true);
        description.setEllipsize(TextUtils.TruncateAt.END);
        textColumn.addView(description, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(24)));

        boolean hasProgress = visibility == NotificationPresentation.FULL
                && hasNotificationProgress(notification);
        if (hasProgress) {
            addNotificationProgressBar(textColumn, notification);
        }

        String actionSummary = visibility == NotificationPresentation.FULL
                ? getNotificationActionSummary(sbn) : "";
        int minimumHeightDp = 76;
        if (hasProgress) {
            minimumHeightDp += 16;
        }
        if (!actionSummary.isEmpty()) {
            minimumHeightDp += 16;
        }
        row.setMinimumHeight(dp(minimumHeightDp));
        if (!actionSummary.isEmpty()) {
            TextView actions = new TextView(mContext);
            actions.setText(actionSummary);
            actions.setTextColor(0xff8fd0ff);
            actions.setTextSize(11);
            actions.setSingleLine(true);
            actions.setEllipsize(TextUtils.TruncateAt.END);
            textColumn.addView(actions, new LinearLayout.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, dp(22)));
        }

        NotificationItem item = new NotificationItem(sbn, row,
                visibility == NotificationPresentation.REDACTED);
        addNotificationTouchHandler(item);
        return item;
    }

    private void addNotificationTouchHandler(NotificationItem item) {
        final float[] downX = new float[1];
        final float[] downY = new float[1];

        item.row.setClickable(true);
        item.row.setOnTouchListener((view, event) -> {
            if (mNotificationDismissInProgress) {
                return true;
            }

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX[0] = event.getX();
                    downY[0] = event.getY();
                    return true;
                case MotionEvent.ACTION_UP:
                    float deltaX = event.getX() - downX[0];
                    float deltaY = event.getY() - downY[0];
                    if (Math.abs(deltaX) >= dp(NOTIFICATION_SWIPE_THRESHOLD_DP)
                            && Math.abs(deltaX) > Math.abs(deltaY)) {
                        if (!focusNotificationItem(item)) {
                            return true;
                        }
                        dismissFocusedNotification(deltaX > 0, true);
                    } else if (Math.abs(deltaY) < dp(NOTIFICATION_TAP_MAX_VERTICAL_MOVEMENT_DP)) {
                        if (!focusNotificationItem(item)) {
                            return true;
                        }
                        activateFocusedNotification();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    return true;
            }
            return true;
        });
    }

    private boolean focusNotificationItem(NotificationItem item) {
        int index = mNotificationItems.indexOf(item);
        if (index < 0) {
            return false;
        }
        mFocusedNotification = index;
        updateFocus();
        return true;
    }

    private String getNotificationTitle(StatusBarNotification sbn, int visibility) {
        if (visibility == NotificationPresentation.REDACTED) {
            Notification publicVersion = sbn.getNotification().publicVersion;
            if (publicVersion != null) {
                CharSequence publicTitle = getNotificationTitleFromNotification(publicVersion);
                if (!TextUtils.isEmpty(publicTitle)) {
                    return publicTitle.toString();
                }
            }
            return getNotificationAppLabel(sbn);
        }
        CharSequence title = getNotificationTitleFromNotification(sbn.getNotification());
        if (title != null && title.length() > 0) {
            return title.toString();
        }
        return getNotificationAppLabel(sbn);
    }

    private CharSequence getNotificationTitleFromNotification(Notification notification) {
        if (notification == null || notification.extras == null) {
            return null;
        }
        return notification.extras.getCharSequence(Notification.EXTRA_TITLE);
    }

    private String getNotificationAppLabel(StatusBarNotification sbn) {
        try {
            PackageManager packageManager = mContext.getPackageManager();
            return packageManager.getApplicationLabel(
                    packageManager.getApplicationInfo(sbn.getPackageName(), 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return sbn.getPackageName();
        }
    }

    private String getNotificationDescription(StatusBarNotification sbn, int visibility) {
        if (visibility == NotificationPresentation.REDACTED) {
            Notification publicVersion = sbn.getNotification().publicVersion;
            if (publicVersion != null) {
                String publicDescription = getNotificationDescription(publicVersion);
                if (!TextUtils.isEmpty(publicDescription)) {
                    return publicDescription;
                }
            }
            return mContext.getString(com.android.internal.R.string.notification_hidden_text);
        }
        return getNotificationDescription(sbn.getNotification());
    }

    private String getNotificationDescription(Notification notification) {
        if (notification == null || notification.extras == null) {
            return "";
        }
        CharSequence text = notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (text == null || text.length() == 0) {
            text = notification.extras.getCharSequence(Notification.EXTRA_TEXT);
        }
        return text != null ? text.toString() : "";
    }

    private boolean hasNotificationProgress(Notification notification) {
        Bundle extras = notification.extras;
        if (extras == null) {
            return false;
        }
        if (extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)) {
            return true;
        }
        return extras.containsKey(Notification.EXTRA_PROGRESS_MAX)
                && extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0;
    }

    private void addNotificationProgressBar(LinearLayout parent, Notification notification) {
        Bundle extras = notification.extras;
        boolean indeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false);
        int max = Math.max(0, extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0));
        int progress = MathUtils.constrain(extras.getInt(Notification.EXTRA_PROGRESS, 0), 0, max);
        float fraction = indeterminate
                ? 0.45f
                : MathUtils.constrain(progress / (float) Math.max(1, max), 0f, 1f);

        LinearLayout track = new LinearLayout(mContext);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setGravity(Gravity.CENTER_VERTICAL);
        track.setBackground(makeBackground(0xff151d24, 0, dp(6)));
        track.setAlpha(indeterminate ? 0.8f : 1f);
        LinearLayout.LayoutParams trackParams = new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, dp(8));
        trackParams.topMargin = dp(6);
        parent.addView(track, trackParams);

        View fill = new View(mContext);
        fill.setBackground(makeBackground(indeterminate ? 0xff7aa7c7 : 0xff35a7ff, 0, dp(6)));
        track.addView(fill, new LinearLayout.LayoutParams(0,
                WindowManager.LayoutParams.MATCH_PARENT, fraction));

        View empty = new View(mContext);
        track.addView(empty, new LinearLayout.LayoutParams(0,
                WindowManager.LayoutParams.MATCH_PARENT, 1f - fraction));
    }

    private void dismissFocusedNotification(boolean right, boolean animate) {
        if (mNotificationItems.isEmpty() || mNotificationDismissInProgress) {
            return;
        }
        dismissNotification(mNotificationItems.get(mFocusedNotification), right, animate);
    }

    private void dismissNotification(NotificationItem item, boolean right, boolean animate) {
        if (item == null || mNotificationDismissInProgress) {
            return;
        }
        if (mStatusBarService == null) {
            return;
        }
        int notificationIndex = mNotificationItems.indexOf(item);
        if (notificationIndex < 0) {
            return;
        }
        StatusBarNotification[] activeNotifications = getActiveNotifications();
        StatusBarNotification summaryToDismiss = getDismissableSummaryFor(item, activeNotifications);
        try {
            dismissStatusBarNotification(item.sbn, notificationIndex, mNotificationItems.size());
            if (summaryToDismiss != null) {
                dismissStatusBarNotification(summaryToDismiss, notificationIndex,
                        mNotificationItems.size());
            }
        } catch (RemoteException | RuntimeException e) {
            Slog.w(TAG, "Unable to dismiss notification", e);
            return;
        }
        if (animate) {
            animateNotificationDismiss(item, right);
        } else {
            removeNotificationFromOverlay(item);
            scheduleNotificationOverlayRefresh();
            updateFocus();
        }
    }

    private void animateNotificationDismiss(NotificationItem item, boolean right) {
        mNotificationDismissInProgress = true;
        item.row.animate()
                .translationX((right ? 1 : -1) * dp(NOTIFICATION_DISMISS_DISTANCE_DP))
                .alpha(0f)
                .setDuration(NOTIFICATION_DISMISS_ANIMATION_MS)
                .withEndAction(() -> {
                    removeNotificationFromOverlay(item);
                    mNotificationDismissInProgress = false;
                    scheduleNotificationOverlayRefresh();
                    updateFocus();
                })
                .start();
    }

    private void removeNotificationFromOverlay(NotificationItem item) {
        int removedIndex = mNotificationItems.indexOf(item);
        if (removedIndex < 0) {
            return;
        }
        mNotificationItems.remove(removedIndex);

        if (isShowingNotificationList()
                && item.row.getParent() == mNotificationsContainer) {
            mNotificationsContainer.removeView(item.row);
        }

        if (!mNotificationItems.isEmpty()) {
            mFocusedNotification = MathUtils.constrain(removedIndex, 0,
                    mNotificationItems.size() - 1);
        } else {
            if (isShowingNotificationList()) {
                showNotificationsMessage(mNotificationsEmptyLabel);
            }
            mFocusedNotification = 0;
        }
    }

    private void activateFocusedNotification() {
        if (mNotificationItems.isEmpty()) {
            return;
        }
        NotificationItem item = mNotificationItems.get(mFocusedNotification);
        if (!item.redacted && getVisibleNotificationActions(item.sbn).length > 0) {
            showNotificationActionMenu(item);
            return;
        }
        openNotificationItem(item);
    }

    private void activateFocusedActionMenuItem() {
        if (mActionMenuItems.isEmpty() || mActionMenuSourceItem == null) {
            return;
        }
        ActionMenuItem item = mActionMenuItems.get(mFocusedActionMenuItem);
        if (item.action == null) {
            openNotificationItem(mActionMenuSourceItem);
            return;
        }
        performNotificationAction(mActionMenuSourceItem, item);
    }

    private void openNotificationItem(NotificationItem item) {
        StatusBarNotification sbn = item.sbn;
        PendingIntent intent = sbn.getNotification().contentIntent;
        if (intent == null) {
            return;
        }
        try {
            ActivityOptions options = ActivityOptions.makeBasic();
            options.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            intent.send(mContext, 0, null, null, null, null, options.toBundle());
            if ((sbn.getNotification().flags & Notification.FLAG_AUTO_CANCEL) != 0) {
                dismissNotification(item, true, false);
            }
            hide();
        } catch (PendingIntent.CanceledException e) {
            Slog.w(TAG, "Unable to open notification", e);
        }
    }

    private void performNotificationAction(NotificationItem sourceItem, ActionMenuItem menuItem) {
        RemoteInput remoteInput = getTextRemoteInput(menuItem.action);
        if (remoteInput != null) {
            showRemoteInputEditor(sourceItem, menuItem, remoteInput);
            return;
        }
        try {
            sendNotificationAction(sourceItem, menuItem, null);
            closeNotificationActionMenu();
            scheduleNotificationOverlayRefresh();
        } catch (PendingIntent.CanceledException | RemoteException e) {
            Slog.w(TAG, "Unable to execute notification action", e);
        }
    }

    private void showRemoteInputEditor(NotificationItem sourceItem, ActionMenuItem menuItem,
            RemoteInput remoteInput) {
        mShowingNotificationActionMenu = false;
        mActionMenuItems.clear();
        mActionMenuSourceItem = sourceItem;
        mShowingRemoteInputEditor = true;
        mRemoteInputSourceItem = sourceItem;
        mRemoteInputActionItem = menuItem;
        mRemoteInput = remoteInput;
        mNotificationsContainer.removeAllViews();

        LinearLayout card = new LinearLayout(mContext);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        card.setMinimumHeight(dp(132));
        card.setClickable(true);

        TextView title = new TextView(mContext);
        title.setText(menuItem.label);
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(title, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT));

        TextView hint = new TextView(mContext);
        hint.setText(TextUtils.isEmpty(remoteInput.getLabel())
                ? "Type your message"
                : remoteInput.getLabel());
        hint.setTextColor(0xffc7d0d9);
        hint.setTextSize(12);
        LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        hintParams.topMargin = dp(6);
        card.addView(hint, hintParams);

        EditText input = new EditText(mContext);
        input.setTextColor(Color.WHITE);
        input.setHint(TextUtils.isEmpty(remoteInput.getLabel()) ? menuItem.label : remoteInput.getLabel());
        input.setHintTextColor(0xff7f8b95);
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setMinLines(2);
        input.setMaxLines(4);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setBackground(makeBackground(0xff151d24, 0xff4c5963, dp(10)));
        input.setPadding(dp(10), dp(10), dp(10), dp(10));
        input.setOnKeyListener((view, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() != 0) {
                return false;
            }
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    submitRemoteInput();
                    return true;
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_MENU:
                    closeRemoteInputEditor(true);
                    return true;
                default:
                    return false;
            }
        });
        input.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitRemoteInput();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        inputParams.topMargin = dp(10);
        card.addView(input, inputParams);

        TextView footer = new TextView(mContext);
        footer.setText("Press center to send. Back to cancel.");
        footer.setTextColor(0xff8fd0ff);
        footer.setTextSize(11);
        LinearLayout.LayoutParams footerParams = new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        footerParams.topMargin = dp(8);
        card.addView(footer, footerParams);

        mRemoteInputEditor = card;
        mRemoteInputEditText = input;
        mNotificationsContainer.addView(card, new LinearLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT));
        mRemoteInputEditText.requestFocus();
        updateFocus();
        mRoot.post(() -> {
            if (mRemoteInputEditText != null) {
                mRemoteInputEditText.requestFocus();
                mRemoteInputEditText.setSelection(mRemoteInputEditText.getText().length());
            }
        });
    }

    private void closeRemoteInputEditor(boolean restoreActionMenu) {
        NotificationItem sourceItem = mRemoteInputSourceItem;
        ActionMenuItem actionItem = mRemoteInputActionItem;
        clearRemoteInputEditorState();
        if (restoreActionMenu && sourceItem != null) {
            showNotificationActionMenu(sourceItem, actionItem != null ? actionItem.actionIndex + 1 : 0);
            return;
        }
        refreshNotifications();
        mRoot.requestFocus();
        updateFocus();
    }

    private void submitRemoteInput() {
        if (mRemoteInputSourceItem == null || mRemoteInputActionItem == null || mRemoteInput == null
                || mRemoteInputEditText == null) {
            return;
        }
        CharSequence text = mRemoteInputEditText.getText();
        if (TextUtils.isEmpty(text)) {
            mRemoteInputEditText.setError("Type text");
            return;
        }

        Intent fillInIntent = new Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        Bundle results = new Bundle();
        results.putCharSequence(mRemoteInput.getResultKey(), text);
        RemoteInput.addResultsToIntent(new RemoteInput[] {mRemoteInput}, fillInIntent, results);
        RemoteInput.setResultsSource(fillInIntent, RemoteInput.SOURCE_FREE_FORM_INPUT);

        try {
            sendNotificationAction(mRemoteInputSourceItem, mRemoteInputActionItem, fillInIntent);
            closeNotificationActionMenu();
            scheduleNotificationOverlayRefresh();
        } catch (PendingIntent.CanceledException | RemoteException e) {
            Slog.w(TAG, "Unable to send remote input action", e);
        }
    }

    private void sendNotificationAction(NotificationItem sourceItem, ActionMenuItem menuItem,
            Intent fillInIntent) throws PendingIntent.CanceledException, RemoteException {
        NotificationVisibility visibility = NotificationVisibility.obtain(
                sourceItem.sbn.getKey(),
                MathUtils.constrain(mFocusedNotification, 0,
                        Math.max(0, mNotificationItems.size() - 1)),
                mNotificationItems.size(),
                true,
                NotificationVisibility.NotificationLocation.LOCATION_MAIN_AREA);
        if (mStatusBarService != null) {
            mStatusBarService.onNotificationActionClick(
                    sourceItem.sbn.getKey(),
                    menuItem.actionIndex,
                    menuItem.action,
                    visibility,
                    false);
        }
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
        menuItem.action.actionIntent.send(mContext, 0, fillInIntent, null, null, null,
                options.toBundle());
    }

    private void clearRemoteInputEditorState() {
        mShowingRemoteInputEditor = false;
        mRemoteInputSourceItem = null;
        mRemoteInputActionItem = null;
        mRemoteInput = null;
        mRemoteInputEditor = null;
        mRemoteInputEditText = null;
    }

    private boolean isShowingNotificationList() {
        return !mShowingNotificationActionMenu && !mShowingRemoteInputEditor;
    }

    private void resetNotificationOverlayState() {
        clearRemoteInputEditorState();
        mShowingNotificationActionMenu = false;
        mActionMenuSourceItem = null;
        mActionMenuItems.clear();
    }

    private void setFocusedRow(int row) {
        mQuickSettingsHeaderFocused = false;
        int previousRow = mFocusedRow;
        mFocusedRow = findFocusableQuickSettingsRow(row, row >= previousRow);
        if (isButtonRowFocused()) {
            mFocusedButton = findNearestVisibleButtonInRow(mFocusedRow, mFocusedButton);
        }
        updateFocus();
    }

    private void activateFocusedButton() {
        if (!isButtonRowFocused()) {
            return;
        }
        activateButton(getFocusedButtonIndex());
    }

    private void activateButton(int index) {
        if (index < 0 || index >= BUTTON_COUNT) {
            return;
        }
        startToggleAnimation(index, !mButtonActive[index]);
        try {
            switch (index) {
                case BUTTON_AIRPLANE:
                    toggleAirplaneMode();
                    break;
                case BUTTON_RINGER:
                    cycleRingerMode();
                    break;
                case BUTTON_DND:
                    toggleDoNotDisturb();
                    break;
                case BUTTON_HOTSPOT:
                    toggleWifiHotspot();
                    break;
                case BUTTON_BATTERY_SAVER:
                    toggleBatterySaver();
                    break;
                case BUTTON_TOUCHSCREEN:
                    toggleTouchscreen();
                    break;
                case BUTTON_MOBILE_DATA:
                    toggleMobileData();
                    break;
                case BUTTON_FLASHLIGHT:
                    toggleFlashlight();
                    break;
                case BUTTON_WIFI:
                    toggleWifi();
                    break;
                case BUTTON_BLUETOOTH:
                    toggleBluetooth();
                    break;
                case BUTTON_USB_TETHER:
                    toggleUsbTethering();
                    break;
                case BUTTON_USB_DEBUGGING:
                    toggleUsbDebugging();
                    break;
            }
        } catch (Exception e) {
            Slog.w(TAG, "Unable to activate quick setting", e);
        }
        updateState();
    }

    private void toggleAirplaneMode() {
        boolean enabled = isAirplaneModeOn();
        Settings.Global.putInt(mContext.getContentResolver(),
                Settings.Global.AIRPLANE_MODE_ON, enabled ? 0 : 1);
        Intent intent = new Intent(Intent.ACTION_AIRPLANE_MODE_CHANGED);
        intent.putExtra("state", !enabled);
        mContext.sendBroadcastAsUser(intent, UserHandle.ALL);
    }

    private void cycleRingerMode() {
        if (mAudioManager == null) {
            return;
        }

        int mode = mAudioManager.getRingerMode();
        int nextMode;
        if (mode == AudioManager.RINGER_MODE_SILENT) {
            nextMode = AudioManager.RINGER_MODE_VIBRATE;
        } else if (mode == AudioManager.RINGER_MODE_VIBRATE) {
            nextMode = AudioManager.RINGER_MODE_NORMAL;
        } else {
            nextMode = AudioManager.RINGER_MODE_SILENT;
        }
        mAudioManager.setRingerMode(nextMode);
    }

    private void toggleDoNotDisturb() {
        if (mNotificationManager == null) {
            return;
        }

        int filter = mNotificationManager.getCurrentInterruptionFilter();
        mNotificationManager.setInterruptionFilter(
                filter == NotificationManager.INTERRUPTION_FILTER_ALL
                        ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        : NotificationManager.INTERRUPTION_FILTER_ALL);
    }

    private void toggleWifiHotspot() {
        if (mConnectivityManager == null) {
            return;
        }

        boolean enabled = isWifiHotspotOn();
        if (enabled) {
            mConnectivityManager.stopTethering(ConnectivityManager.TETHERING_WIFI);
        } else {
            mConnectivityManager.startTethering(ConnectivityManager.TETHERING_WIFI,
                    false, new ConnectivityManager.OnStartTetheringCallback() {
                        @Override
                        public void onTetheringStarted() {
                            mRoot.post(mRefreshStateRunnable);
                        }

                        @Override
                        public void onTetheringFailed() {
                            mRoot.post(mRefreshStateRunnable);
                            Slog.w(TAG, "Unable to start Wi-Fi hotspot");
                        }
                    });
        }
    }

    private void toggleBatterySaver() {
        if (mPowerManager == null) {
            return;
        }
        mPowerManager.setPowerSaveModeEnabled(!mPowerManager.isPowerSaveMode());
    }

    private void toggleTouchscreen() {
        refreshTouchscreenState();
        boolean enabled = !mTouchscreenEnabled;
        setTouchscreenEnabled(enabled);
    }

    private void toggleMobileData() {
        if (mTelephonyManager == null) {
            return;
        }
        mTelephonyManager.setDataEnabled(!mTelephonyManager.isDataEnabled());
    }

    private void toggleWifi() {
        if (mWifiManager == null) {
            return;
        }
        boolean enabled = isWifiOn();
        mWifiManager.setWifiEnabled(!enabled);
    }

    private void toggleBluetooth() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            return;
        }
        boolean enabled = isBluetoothOn();
        if (enabled) {
            adapter.disable();
        } else {
            adapter.enable();
        }
    }

    private void toggleUsbTethering() {
        if (mConnectivityManager == null) {
            return;
        }
        boolean enabled = isUsbTetheringOn();
        if (enabled) {
            mConnectivityManager.stopTethering(ConnectivityManager.TETHERING_USB);
            return;
        }
        mConnectivityManager.startTethering(ConnectivityManager.TETHERING_USB,
                false, new ConnectivityManager.OnStartTetheringCallback() {
                    @Override
                    public void onTetheringStarted() {
                        mRoot.post(mRefreshStateRunnable);
                    }

                    @Override
                    public void onTetheringFailed() {
                        mRoot.post(mRefreshStateRunnable);
                        Slog.w(TAG, "Unable to start USB tethering");
                    }
                });
    }

    private void toggleUsbDebugging() {
        boolean enabled = isUsbDebuggingOn();
        if (!enabled) {
            Settings.Global.putInt(mContext.getContentResolver(),
                    Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1);
        }
        Settings.Global.putInt(mContext.getContentResolver(),
                Settings.Global.ADB_ENABLED, enabled ? 0 : 1);
    }

    private void toggleFlashlight() throws CameraAccessException {
        if (mCameraManager == null) {
            return;
        }
        String cameraId = getRearFlashCameraId();
        if (cameraId == null) {
            return;
        }
        boolean enabled = !mFlashlightEnabled;
        mCameraManager.setTorchMode(cameraId, enabled);
    }

    private void changeFocusedVolume(boolean raise) {
        if (mAudioManager == null) {
            return;
        }

        try {
            int stream = getFocusedVolumeControl().stream;
            int min = mAudioManager.getStreamMinVolume(stream);
            int max = mAudioManager.getStreamMaxVolume(stream);
            int current = mAudioManager.getStreamVolume(stream);
            int next = MathUtils.constrain(current + (raise ? 1 : -1), min, max);
            mAudioManager.setStreamVolume(stream, next, 0);
            updateState();
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to change volume", e);
        }
    }

    private void setVolumeFromTouch(int index, float x, int width) {
        if (mAudioManager == null || width <= 0) {
            return;
        }

        try {
            VolumeControl control = mVolumeControls[index];
            int min = mAudioManager.getStreamMinVolume(control.stream);
            int max = mAudioManager.getStreamMaxVolume(control.stream);
            float fraction = MathUtils.constrain(x / width, 0f, 1f);
            int volume = MathUtils.constrain(Math.round(min + fraction * (max - min)), min, max);
            int volumeRow = getRowForVolumeControl(index);
            if (volumeRow >= 0) {
                mFocusedRow = volumeRow;
            }
            mAudioManager.setStreamVolume(control.stream, volume, 0);
            updateState();
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to set volume from touch", e);
        }
    }

    private void changeBrightness(boolean raise) {
        float gammaFraction = getBrightnessGammaFraction();
        if (Float.isNaN(gammaFraction)) {
            return;
        }
        float nextFraction = MathUtils.constrain(
                gammaFraction + (raise ? 1f : -1f) / BRIGHTNESS_STEPS, 0f, 1f);
        setBrightnessFraction(nextFraction);
    }

    private void setBrightnessFromTouch(float x, int width) {
        if (width <= 0) {
            return;
        }
        float fraction = MathUtils.constrain(x / width, 0f, 1f);
        mFocusedRow = getBrightnessRowIndex();
        setBrightnessFraction(fraction);
    }

    private void setBrightnessFraction(float fraction) {
        if (mDisplayManager == null || mPowerManager == null) {
            return;
        }

        try {
            setAutoBrightnessEnabled(false);
            float minBrightness = getMinimumBrightness();
            float maxBrightness = getMaximumBrightness();
            float minGamma = BrightnessUtils.convertLinearToGamma(minBrightness);
            float maxGamma = BrightnessUtils.convertLinearToGamma(maxBrightness);
            float gammaBrightness = minGamma + (maxGamma - minGamma)
                    * MathUtils.constrain(fraction, 0f, 1f);
            float linearBrightness = BrightnessUtils.convertGammaToLinear(gammaBrightness);
            mDisplayManager.setBrightness(Display.DEFAULT_DISPLAY, MathUtils.constrain(
                    linearBrightness, minBrightness, maxBrightness));
            updateState();
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to change brightness", e);
        }
    }

    private void updateState() {
        updateState(true);
    }

    private void updateState(boolean updateSelection) {
        mHeader.setVisibility(mMode == MODE_QUICK_SETTINGS && mShowingQuickSettingsConfig
                ? View.GONE : View.VISIBLE);
        try {
            refreshTouchscreenState();
            updateButtonState(BUTTON_AIRPLANE, () -> isAirplaneModeOn() ? "ON" : "OFF");
            updateButtonState(BUTTON_RINGER, () -> getRingerLabel());
            updateButtonState(BUTTON_DND, () -> isDoNotDisturbOn() ? "ON" : "OFF");
            updateButtonState(BUTTON_HOTSPOT, () -> isWifiHotspotOn() ? "ON" : "OFF");
            updateButtonState(BUTTON_BATTERY_SAVER, () -> isBatterySaverOn() ? "ON" : "OFF");
            updateButtonState(BUTTON_TOUCHSCREEN, () -> mTouchscreenEnabled ? "ON" : "OFF");
            updateButtonState(BUTTON_MOBILE_DATA, () -> isMobileDataOn() ? "ON" : "OFF");
            updateButtonState(BUTTON_FLASHLIGHT, () -> mFlashlightEnabled ? "ON" : "OFF");
            updateButtonState(BUTTON_WIFI, () -> isWifiOn() ? "ON" : "OFF");
            updateButtonState(BUTTON_BLUETOOTH, () -> isBluetoothOn() ? "ON" : "OFF");
            updateButtonState(BUTTON_USB_TETHER, () -> isUsbTetheringOn() ? "ON" : "OFF");
            updateButtonState(BUTTON_USB_DEBUGGING, () -> isUsbDebuggingOn() ? "ON" : "OFF");
            updateBrightness();
            updateVolumes();
            if (updateSelection) {
                updateFocus();
            } else if (!mShowingQuickSettingsConfig && !mQuickSettingsHeaderFocused) {
                // Refresh changing captions without moving focus or scrolling the page.
                if (isBrightnessRowFocused()) {
                    mCaption.setText(getBrightnessCaption());
                } else if (isVolumeRowFocused()) {
                    mCaption.setText(getFocusedVolumeCaption());
                }
            }
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to refresh quick settings overlay", e);
        }
    }

    private void updateButtonState(int index, Supplier<String> readState) {
        String state;
        try {
            state = readState.get();
        } catch (RuntimeException e) {
            // A temporarily unavailable service must not prevent other tiles refreshing.
            state = "N/A";
            Slog.w(TAG, "Unable to refresh quick setting " + index, e);
        }
        if (!TextUtils.equals(mButtonStates[index].getText(), state)) {
            mButtonStates[index].setText(state);
            boolean active = index != BUTTON_RINGER && "ON".equals(state);
            boolean activeChanged = mButtonActive[index] != active;
            mButtonActive[index] = active;
            mButtons[index].setContentDescription(mButtonLabels[index] + ", " + state);
            if (activeChanged && active && mToggleAnimators[index] != null) {
                // Reveal the confirmed ON state immediately; let OFF feedback finish.
                mToggleAnimators[index].cancel();
            }
            updateButtonAppearance(index);
        }
    }

    private void updateButtonAppearance(int index) {
        boolean focused = mMode == MODE_QUICK_SETTINGS && !mShowingQuickSettingsConfig
                && !mQuickSettingsHeaderFocused && isButtonRowFocused()
                && index == getFocusedButtonIndex();
        int fillColor = mButtonActive[index] ? 0xff2d6cdf : 0xff263038;
        int borderColor = focused ? 0xffffffff : 0xff4c5963;
        if (mToggleFeedback[index] == null) {
            mButtons[index].setBackground(makeBackground(fillColor, borderColor, dp(12)));
        } else {
            // Keep feedback behind the icon and focus border, including while turning off.
            mButtons[index].setBackground(new LayerDrawable(new Drawable[] {
                    makeBackground(fillColor, 0, dp(12)),
                    mToggleFeedback[index],
                    makeBackground(Color.TRANSPARENT, borderColor, dp(12))
            }));
        }
    }

    private void startToggleAnimation(int index, boolean turningOn) {
        if (mToggleAnimators[index] != null) {
            mToggleAnimators[index].cancel();
        }
        ToggleFeedbackDrawable feedback = new ToggleFeedbackDrawable(dp(12));
        mToggleFeedback[index] = feedback;
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        mToggleAnimators[index] = animator;
        int duration = TOGGLE_ANIMATION_DURATION_MS
                + (turningOn ? TOGGLE_FADE_OUT_DURATION_MS : 0);
        animator.setDuration(duration);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(animation -> {
            float elapsed = (float) animation.getAnimatedValue() * duration;
            float size;
            float opacity;
            if (turningOn) {
                size = Math.min(1f, elapsed / TOGGLE_ANIMATION_DURATION_MS);
                opacity = 1f - Math.max(0f, (elapsed - TOGGLE_ANIMATION_DURATION_MS)
                        / TOGGLE_FADE_OUT_DURATION_MS);
            } else {
                // Briefly reveal the full tile, then contract to its center.
                opacity = Math.min(1f, elapsed / TOGGLE_FADE_IN_DURATION_MS);
                size = 1f - Math.max(0f, (elapsed - TOGGLE_FADE_IN_DURATION_MS)
                        / (TOGGLE_ANIMATION_DURATION_MS - TOGGLE_FADE_IN_DURATION_MS));
            }
            // Smooth the expansion/contraction without changing the phase timings.
            size = size * size * (3f - 2f * size);
            feedback.setProgress(turningOn ? Math.max(0.04f, size) : size, opacity);
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mToggleAnimators[index] == animation) {
                    mToggleAnimators[index] = null;
                    mToggleFeedback[index] = null;
                    updateButtonAppearance(index);
                }
            }
        });
        updateButtonAppearance(index);
        animator.start();
    }

    private void cancelToggleAnimations() {
        for (ValueAnimator animator : mToggleAnimators) {
            if (animator != null) {
                animator.cancel();
            }
        }
    }

    // Query every setting for as long as the page is visible. Radio requests can finish
    // much later than the click, and other settings (such as airplane mode) can change
    // them indirectly. Never substitute a requested value for the service's state.
    private void refreshVisibleState() {
        mRoot.removeCallbacks(mRefreshStateRunnable);
        if (!mShowing || mMode != MODE_QUICK_SETTINGS) {
            return;
        }
        updateState(false);
        requestRunningAppsCount();
        mRoot.postDelayed(mRefreshStateRunnable, STATE_REFRESH_INTERVAL_MS);
    }

    private void requestRunningAppsCount() {
        if (mRunningAppsRequestPending) {
            return;
        }
        mRunningAppsRequestPending = true;
        final int generation = ++mRunningAppsRequestGeneration;
        Intent intent = new Intent(Intent.ACTION_GET_FOREGROUND_SERVICE_MANAGER_COUNT)
                .setPackage(mSystemUiPackage).addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        try {
            // SystemUI owns the authoritative list (including profile and visibility filtering).
            // Query asynchronously so the policy/UI thread never waits for its response.
            mContext.sendOrderedBroadcastAsUser(intent, UserHandle.SYSTEM, null,
                    new BroadcastReceiver() {
                        @Override
                        public void onReceive(Context context, Intent result) {
                            if (generation != mRunningAppsRequestGeneration) {
                                return;
                            }
                            mRunningAppsRequestPending = false;
                            if (!mShowing || mMode != MODE_QUICK_SETTINGS) {
                                return;
                            }
                            updateRunningAppsCount(getResultCode());
                        }
                    }, mRoot.getHandler(), -1, null, null);
        } catch (RuntimeException e) {
            mRunningAppsRequestPending = false;
            Slog.w(TAG, "Unable to query running apps", e);
        }
    }

    private void showRunningApps() {
        // The keyguard-level overlay would cover SystemUI's dialog if left attached.
        hide();
        mContext.sendBroadcastAsUser(new Intent(Intent.ACTION_SHOW_FOREGROUND_SERVICE_MANAGER)
                .setPackage(mSystemUiPackage).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
                UserHandle.SYSTEM);
    }

    private void updateRunningAppsCount(int count) {
        if (count == mRunningAppsCount) {
            return;
        }
        boolean wasVisible = mRunningAppsCount > 0;
        boolean visible = count > 0;
        boolean focusedRowRemoved = wasVisible && !visible
                && !mQuickSettingsHeaderFocused && isRunningAppsRowFocused();
        mRunningAppsCount = count;
        mRunningApps.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) {
            mRunningApps.setText(mContext.getResources().getQuantityString(
                    com.android.internal.R.plurals.quick_settings_overlay_running_apps_count,
                    count, count));
        }
        if (wasVisible != visible) {
            int row = getVisibleButtonRowCount();
            // Keep focus on the same slider when this row is inserted or removed above it.
            if (visible && mFocusedRow >= row) {
                ++mFocusedRow;
            } else if (!visible && mFocusedRow > row) {
                --mFocusedRow;
            }
            ensureQuickSettingsFocus();
            updateFocus(focusedRowRemoved);
        }
    }

    private void startStateMonitoring() {
        if (mNotificationListener == null) {
            mNotificationListener = new NotificationRefreshListener();
            try {
                mNotificationListener.registerAsSystemService(mContext,
                        new ComponentName(mContext, NotificationRefreshListener.class),
                        UserHandle.USER_ALL);
            } catch (RemoteException | RuntimeException e) {
                mNotificationListener = null;
                Slog.w(TAG, "Unable to monitor notifications", e);
            }
        }
        if (mCameraManager != null && mTorchCallback == null) {
            try {
                getRearFlashCameraId();
                mTorchCallback = new CameraManager.TorchCallback() {
                    @Override
                    public void onTorchModeChanged(String cameraId, boolean enabled) {
                        // Ignore callbacks queued before this monitoring session ended.
                        if (mTorchCallback == this && cameraId.equals(mRearFlashCameraId)) {
                            mFlashlightEnabled = enabled;
                            refreshVisibleState();
                        }
                    }

                    @Override
                    public void onTorchModeUnavailable(String cameraId) {
                        onTorchModeChanged(cameraId, false);
                    }
                };
                // Registration delivers the current torch state as well as future changes.
                mCameraManager.registerTorchCallback(mTorchCallback, mRoot.getHandler());
            } catch (CameraAccessException | RuntimeException e) {
                mTorchCallback = null;
                Slog.w(TAG, "Unable to monitor flashlight state", e);
            }
        }
        refreshVisibleState();
    }

    private void stopStateMonitoring() {
        NotificationRefreshListener listener = mNotificationListener;
        mNotificationListener = null;
        if (listener != null) {
            try {
                listener.unregisterAsSystemService();
            } catch (RemoteException | RuntimeException e) {
                Slog.w(TAG, "Unable to stop monitoring notifications", e);
            }
        }
        mHandler.removeCallbacks(mRefreshNotificationsRunnable);
        mNotificationsDirty = false;
        mNotificationTouchInProgress = false;
        if (mNotificationDismissInProgress) {
            for (NotificationItem item : mNotificationItems) {
                item.row.animate().cancel();
            }
            mNotificationDismissInProgress = false;
        }
        clearNotificationScrollRestore();
        mRoot.removeCallbacks(mRefreshStateRunnable);
        ++mRunningAppsRequestGeneration;
        mRunningAppsRequestPending = false;
        updateRunningAppsCount(-1);
        if (mTorchCallback != null) {
            mCameraManager.unregisterTorchCallback(mTorchCallback);
            mTorchCallback = null;
        }
    }

    private void updateFocus() {
        updateFocus(true);
    }

    private void updateFocus(boolean scrollToSelection) {
        if (mMode == MODE_NOTIFICATIONS) {
            mSettingsButton.setVisibility(View.GONE);
            if (mShowingRemoteInputEditor) {
                if (mRemoteInputEditor != null) {
                    mRemoteInputEditor.setBackground(makeBackground(0xff263038,
                            0xffffffff, dp(12)));
                }
                mCaption.setText(mRemoteInputActionItem != null
                        ? mRemoteInputActionItem.label : "Reply");
                if (scrollToSelection) {
                    scrollFocusedItemIntoView();
                }
                return;
            }
            if (mShowingNotificationActionMenu) {
                for (int i = 0; i < mActionMenuItems.size(); i++) {
                    ActionMenuItem item = mActionMenuItems.get(i);
                    boolean focused = i == mFocusedActionMenuItem;
                    item.row.setBackground(makeBackground(0xff263038,
                            focused ? 0xffffffff : 0xff4c5963, dp(12)));
                }
                mCaption.setText(mActionMenuSourceItem != null
                        ? getNotificationTitle(mActionMenuSourceItem.sbn,
                                mActionMenuSourceItem.redacted
                                        ? NotificationPresentation.REDACTED
                                        : NotificationPresentation.FULL)
                        : "Notification");
                if (scrollToSelection) {
                    scrollFocusedItemIntoView();
                }
                return;
            }
            for (int i = 0; i < mNotificationItems.size(); i++) {
                NotificationItem item = mNotificationItems.get(i);
                boolean focused = i == mFocusedNotification;
                item.row.setBackground(makeBackground(0xff263038,
                        focused ? 0xffffffff : 0xff4c5963, dp(12)));
            }
            mCaption.setText(mNotificationsCaption);
            if (scrollToSelection) {
                scrollFocusedItemIntoView();
            }
            return;
        }

        mSettingsButton.setVisibility(mShowingQuickSettingsConfig ? View.GONE : View.VISIBLE);
        if (mShowingQuickSettingsConfig) {
            for (int i = 0; i < mConfigItems.size(); i++) {
                ConfigItem item = mConfigItems.get(i);
                boolean focused = i == mFocusedConfigItem;
                item.row.setBackground(makeBackground(0xff263038,
                        focused ? 0xffffffff : 0xff4c5963, dp(12)));
            }
            if (scrollToSelection) {
                scrollFocusedItemIntoView();
            }
            return;
        }

        mSettingsButton.setBackground(makeBackground(
                0xff263038,
                mQuickSettingsHeaderFocused ? 0xffffffff : 0xff4c5963, dp(12)));
        for (int i = 0; i < mButtons.length; i++) {
            updateButtonAppearance(i);
        }
        boolean runningAppsFocused = !mQuickSettingsHeaderFocused && isRunningAppsRowFocused();
        mRunningApps.setBackground(makeBackground(0xff263038,
                runningAppsFocused ? 0xffffffff : 0xff4c5963, dp(12)));
        boolean brightnessFocused = !mQuickSettingsHeaderFocused && isBrightnessRowFocused();
        mBrightnessControl.row.setBackground(makeBackground(
                0xff263038,
                brightnessFocused ? 0xffffffff : 0xff4c5963, dp(12)));
        for (int i = 0; i < mVolumeControls.length; i++) {
            VolumeControl control = mVolumeControls[i];
            boolean focused = !mQuickSettingsHeaderFocused
                    && getVolumeControlIndexForRow(mFocusedRow) == i;
            control.row.setBackground(makeBackground(0xff263038,
                    focused ? 0xffffffff : 0xff4c5963, dp(12)));
        }
        if (mQuickSettingsHeaderFocused) {
            mCaption.setText(mConfigureQuickSettingsLabel);
        } else if (isRunningAppsRowFocused()) {
            mCaption.setText(com.android.internal.R.string.quick_settings_overlay_running_apps);
        } else if (isBrightnessRowFocused()) {
            mCaption.setText(getBrightnessCaption());
        } else if (isVolumeRowFocused()) {
            mCaption.setText(getFocusedVolumeCaption());
        } else {
            mCaption.setText(mButtonLabels[getFocusedButtonIndex()]);
        }
        if (scrollToSelection) {
            scrollFocusedItemIntoView();
        }
    }

    private void updateBrightness() {
        boolean autoBrightness = isAutoBrightnessOn();
        mBrightnessControl.bar.setAlpha(autoBrightness ? 0.45f : 1f);
	// Disable the "Auto" label for now
        // mBrightnessControl.autoLabel.setVisibility(autoBrightness ? View.VISIBLE : View.GONE);
        float fraction = getBrightnessGammaFraction();
        setSliderFill(mBrightnessControl.fill, mBrightnessControl.empty,
                Float.isNaN(fraction) ? 0f : fraction);
    }

    private void updateVolumes() {
        if (mAudioManager == null) {
            for (VolumeControl control : mVolumeControls) {
                setSliderFill(control.fill, control.empty, 0f);
            }
            return;
        }

        for (VolumeControl control : mVolumeControls) {
            int min = mAudioManager.getStreamMinVolume(control.stream);
            int max = mAudioManager.getStreamMaxVolume(control.stream);
            int current = mAudioManager.getStreamVolume(control.stream);
            float fraction = MathUtils.constrain((current - min) / (float) Math.max(1, max - min),
                    0f, 1f);
            setSliderFill(control.fill, control.empty, fraction);
        }
    }

    private void setSliderFill(View fill, View empty, float fraction) {
        LinearLayout.LayoutParams fillParams =
                (LinearLayout.LayoutParams) fill.getLayoutParams();
        LinearLayout.LayoutParams emptyParams =
                (LinearLayout.LayoutParams) empty.getLayoutParams();
        if (fillParams.weight == fraction && emptyParams.weight == 1f - fraction) {
            return;
        }
        fillParams.weight = fraction;
        emptyParams.weight = 1f - fraction;
        fill.setLayoutParams(fillParams);
        empty.setLayoutParams(emptyParams);
    }

    private boolean isAirplaneModeOn() {
        return Settings.Global.getInt(mContext.getContentResolver(),
                Settings.Global.AIRPLANE_MODE_ON, 0) != 0;
    }

    private String getRingerLabel() {
        if (mAudioManager == null) {
            return "N/A";
        }

        switch (mAudioManager.getRingerMode()) {
            case AudioManager.RINGER_MODE_SILENT:
                return "Silent";
            case AudioManager.RINGER_MODE_VIBRATE:
                return "Vibrate";
            case AudioManager.RINGER_MODE_NORMAL:
                return "Ring";
            default:
                return "Unknown";
        }
    }

    private boolean isDoNotDisturbOn() {
        return mNotificationManager != null
                && mNotificationManager.getCurrentInterruptionFilter()
                        != NotificationManager.INTERRUPTION_FILTER_ALL;
    }

    private boolean isWifiHotspotOn() {
        return isTetheringActive(mTetheringManager != null
                ? mTetheringManager.getTetherableWifiRegexs() : null);
    }

    private boolean isBatterySaverOn() {
        return mPowerManager != null && mPowerManager.isPowerSaveMode();
    }

    private boolean isMobileDataOn() {
        return mTelephonyManager != null && mTelephonyManager.isDataEnabled();
    }

    private boolean isWifiOn() {
        return mWifiManager != null && mWifiManager.isWifiEnabled();
    }

    private boolean isBluetoothOn() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        return adapter != null && adapter.isEnabled();
    }

    private boolean isUsbTetheringOn() {
        return isTetheringActive(mTetheringManager != null
                ? mTetheringManager.getTetherableUsbRegexs() : null);
    }

    private boolean isUsbDebuggingOn() {
        return Settings.Global.getInt(mContext.getContentResolver(),
                Settings.Global.ADB_ENABLED, 0) != 0;
    }

    private boolean isTetheringActive(String[] tetherableRegexs) {
        if (mTetheringManager == null || tetherableRegexs == null
                || tetherableRegexs.length == 0) {
            return false;
        }
        for (String iface : mTetheringManager.getTetheredIfaces()) {
            for (String regex : tetherableRegexs) {
                if (iface.matches(regex)) {
                    return true;
                }
            }
        }
        return false;
    }

    private String getRearFlashCameraId() throws CameraAccessException {
        if (mRearFlashCameraId != null || mCameraManager == null) {
            return mRearFlashCameraId;
        }
        for (String id : mCameraManager.getCameraIdList()) {
            CameraCharacteristics characteristics = mCameraManager.getCameraCharacteristics(id);
            Boolean flashAvailable = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            Integer lensFacing = characteristics.get(CameraCharacteristics.LENS_FACING);
            if (flashAvailable != null && flashAvailable
                    && lensFacing != null
                    && lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
                mRearFlashCameraId = id;
                break;
            }
        }
        return mRearFlashCameraId;
    }

    private void refreshTouchscreenState() {
        mTouchscreenDeviceIds.clear();
        if (mInputManager == null) {
            mTouchscreenEnabled = true;
            return;
        }
        try {
            int[] ids = mInputManager.getInputDeviceIds();
            for (int id : ids) {
                InputDevice device = mInputManager.getInputDevice(id);
                if (device == null || device.isVirtual()) {
                    continue;
                }
                if ((device.getSources() & InputDevice.SOURCE_TOUCHSCREEN)
                        == InputDevice.SOURCE_TOUCHSCREEN) {
                    mTouchscreenDeviceIds.add(id);
                }
            }
            if (mTouchscreenDeviceIds.isEmpty()) {
                mTouchscreenEnabled = true;
                return;
            }
            boolean allDisabled = true;
            for (int id : mTouchscreenDeviceIds) {
                if (mInputManager.isInputDeviceEnabled(id)) {
                    allDisabled = false;
                    break;
                }
            }
            mTouchscreenEnabled = !allDisabled;
        } catch (SecurityException e) {
            Slog.e(TAG, "Missing permission to query input devices", e);
            mTouchscreenEnabled = true;
            mTouchscreenDeviceIds.clear();
        } catch (RuntimeException e) {
            Slog.e(TAG, "Failed to inspect touchscreen devices", e);
            mTouchscreenEnabled = true;
        }
    }

    private void setTouchscreenEnabled(boolean enabled) {
        for (int id : mTouchscreenDeviceIds) {
            try {
                if (enabled) {
                    mInputManager.enableInputDevice(id);
                } else {
                    mInputManager.disableInputDevice(id);
                }
            } catch (SecurityException e) {
                Slog.e(TAG, "Permission denied toggling input device " + id, e);
            } catch (RuntimeException e) {
                Slog.e(TAG, "Failed toggling input device " + id, e);
            }
        }
        refreshTouchscreenState();
    }

    private boolean isButtonRowFocused() {
        return mFocusedRow < getVisibleButtonRowCount();
    }

    private boolean isBrightnessRowFocused() {
        return getBrightnessRowIndex() >= 0 && mFocusedRow == getBrightnessRowIndex();
    }

    private boolean isRunningAppsRowFocused() {
        return mRunningAppsCount > 0 && mFocusedRow == getVisibleButtonRowCount();
    }

    private boolean isVolumeRowFocused() {
        return getVolumeControlIndexForRow(mFocusedRow) >= 0;
    }

    private VolumeControl getFocusedVolumeControl() {
        int volumeIndex = getVolumeControlIndexForRow(mFocusedRow);
        return mVolumeControls[Math.max(0, volumeIndex)];
    }

    private int getFocusedButtonIndex() {
        return getButtonIndexAtPosition(mFocusedRow, mFocusedButton);
    }

    private void showQuickSettingsConfig() {
        mShowingQuickSettingsConfig = true;
        mQuickSettingsHeaderFocused = false;
        mFocusedConfigItem = MathUtils.constrain(mFocusedConfigItem, 0,
                Math.max(0, mConfigItems.size() - 1));
        updatePageVisibility();
        mScrollView.scrollTo(0, 0);
        mRoot.requestFocus();
        updateFocus();
    }

    private void closeQuickSettingsConfig() {
        mShowingQuickSettingsConfig = false;
        mQuickSettingsHeaderFocused = true;
        ensureQuickSettingsFocus();
        updatePageVisibility();
        mRoot.requestFocus();
        updateFocus();
    }

    private void updatePageVisibility() {
        mQuickSettingsContainer.setVisibility(
                mMode == MODE_QUICK_SETTINGS && !mShowingQuickSettingsConfig
                        ? View.VISIBLE : View.GONE);
        mQuickSettingsConfigContainer.setVisibility(
                mMode == MODE_QUICK_SETTINGS && mShowingQuickSettingsConfig
                        ? View.VISIBLE : View.GONE);
        mNotificationsContainer.setVisibility(
                mMode == MODE_NOTIFICATIONS ? View.VISIBLE : View.GONE);
    }

    private void loadButtonVisibility() {
        int visibleMask = Settings.Secure.getIntForUser(mContext.getContentResolver(),
                SETTING_VISIBLE_QUICK_SETTINGS_BUTTONS, Integer.MIN_VALUE,
                UserHandle.USER_CURRENT_OR_SELF);
        if (visibleMask == Integer.MIN_VALUE) {
            visibleMask = DEFAULT_VISIBLE_BUTTON_MASK;
        } else {
            int storedCount = Settings.Secure.getIntForUser(mContext.getContentResolver(),
                    SETTING_VISIBLE_QUICK_SETTINGS_BUTTONS_VERSION, LEGACY_BUTTON_COUNT,
                    UserHandle.USER_CURRENT_OR_SELF);
            for (int i = storedCount; i < BUTTON_COUNT; i++) {
                visibleMask |= 1 << i;
            }
        }
        for (int i = 0; i < BUTTON_COUNT; i++) {
            mButtonVisibility[i] = (visibleMask & (1 << i)) != 0;
        }
    }

    private void loadSliderVisibility() {
        int visibleMask = Settings.Secure.getIntForUser(mContext.getContentResolver(),
                SETTING_VISIBLE_QUICK_SETTINGS_SLIDERS, DEFAULT_VISIBLE_SLIDER_MASK,
                UserHandle.USER_CURRENT_OR_SELF);
        for (int i = 0; i < SLIDER_COUNT; i++) {
            mSliderVisibility[i] = (visibleMask & (1 << i)) != 0;
        }
    }

    private void saveButtonVisibility() {
        int visibleMask = 0;
        for (int i = 0; i < BUTTON_COUNT; i++) {
            if (mButtonVisibility[i]) {
                visibleMask |= 1 << i;
            }
        }
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                SETTING_VISIBLE_QUICK_SETTINGS_BUTTONS, visibleMask,
                UserHandle.USER_CURRENT_OR_SELF);
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                SETTING_VISIBLE_QUICK_SETTINGS_BUTTONS_VERSION, BUTTON_COUNT,
                UserHandle.USER_CURRENT_OR_SELF);
    }

    private void saveSliderVisibility() {
        int visibleMask = 0;
        for (int i = 0; i < SLIDER_COUNT; i++) {
            if (mSliderVisibility[i]) {
                visibleMask |= 1 << i;
            }
        }
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                SETTING_VISIBLE_QUICK_SETTINGS_SLIDERS, visibleMask,
                UserHandle.USER_CURRENT_OR_SELF);
    }

    private void toggleConfigItem(ConfigItem item) {
        if (item.type == ConfigItem.TYPE_BUTTON) {
            toggleQuickSettingsButtonVisibility(item.index);
        } else {
            toggleQuickSettingsSliderVisibility(item.index);
        }
    }

    private void toggleQuickSettingsButtonVisibility(int buttonIndex) {
        mButtonVisibility[buttonIndex] = !mButtonVisibility[buttonIndex];
        saveButtonVisibility();
        applyButtonVisibility();
        ensureQuickSettingsFocus();
        updateFocus();
    }

    private void toggleQuickSettingsSliderVisibility(int sliderIndex) {
        mSliderVisibility[sliderIndex] = !mSliderVisibility[sliderIndex];
        saveSliderVisibility();
        applyButtonVisibility();
        ensureQuickSettingsFocus();
        updateFocus();
    }

    private void applyButtonVisibility() {
        mVisibleButtonIndices.clear();
        for (LinearLayout row : mButtonRows) {
            row.removeAllViews();
        }
        for (int i = 0; i < BUTTON_COUNT; i++) {
            if (!mButtonVisibility[i]) {
                mButtons[i].setVisibility(View.GONE);
                continue;
            }
            mButtons[i].setVisibility(View.VISIBLE);
            mVisibleButtonIndices.add(i);
            int position = mVisibleButtonIndices.size() - 1;
            int row = position / BUTTONS_PER_ROW;
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    dp(62), dp(62));
            if (position % BUTTONS_PER_ROW > 0) {
                params.leftMargin = dp(8);
            }
            mButtonRows[row].addView(mButtons[i], params);
        }
        for (int row = ROW_FIRST_BUTTONS; row < mButtonRows.length; row++) {
            mButtonRows[row].setVisibility(rowHasVisibleButtons(row) ? View.VISIBLE : View.GONE);
        }
        for (ConfigItem item : mConfigItems) {
            item.state.setText(isConfigItemVisible(item)
                    ? mConfigItemShownLabel : mConfigItemHiddenLabel);
        }
        mBrightnessControl.row.setVisibility(mSliderVisibility[SLIDER_BRIGHTNESS]
                ? View.VISIBLE : View.GONE);
        for (int i = 0; i < mVolumeControls.length; i++) {
            mVolumeControls[i].row.setVisibility(mSliderVisibility[SLIDER_CALL_VOLUME + i]
                    ? View.VISIBLE : View.GONE);
        }
    }

    private boolean isConfigItemVisible(ConfigItem item) {
        return item.type == ConfigItem.TYPE_BUTTON
                ? mButtonVisibility[item.index]
                : mSliderVisibility[item.index];
    }

    private void ensureQuickSettingsFocus() {
        if (mMode != MODE_QUICK_SETTINGS || mShowingQuickSettingsConfig || mQuickSettingsHeaderFocused) {
            return;
        }
        if (getQuickSettingsContentRowCount() == 0) {
            mQuickSettingsHeaderFocused = true;
            return;
        }
        if (isButtonRowFocused() && rowHasVisibleButtons(mFocusedRow)) {
            mFocusedButton = findNearestVisibleButtonInRow(mFocusedRow, mFocusedButton);
            return;
        }
        mFocusedRow = findFocusableQuickSettingsRow(mFocusedRow, true);
        if (isButtonRowFocused()) {
            mFocusedButton = findNearestVisibleButtonInRow(mFocusedRow, mFocusedButton);
        }
    }

    private void focusFirstQuickSettingsControl() {
        if (getQuickSettingsContentRowCount() == 0) {
            mQuickSettingsHeaderFocused = true;
            updateFocus();
            return;
        }
        mQuickSettingsHeaderFocused = false;
        mFocusedRow = getFirstQuickSettingsFocusableRow();
        if (isButtonRowFocused()) {
            mFocusedButton = findNearestVisibleButtonInRow(mFocusedRow, 0);
        }
        updateFocus();
    }

    private int getFirstQuickSettingsFocusableRow() {
        return findFocusableQuickSettingsRow(ROW_FIRST_BUTTONS, true);
    }

    private int findFocusableQuickSettingsRow(int requestedRow, boolean preferDown) {
        if (getQuickSettingsContentRowCount() == 0) {
            return ROW_FIRST_BUTTONS;
        }
        int clampedRow = MathUtils.constrain(requestedRow, ROW_FIRST_BUTTONS, getLastRowIndex());
        if (isQuickSettingsRowFocusable(clampedRow)) {
            return clampedRow;
        }
        if (preferDown) {
            for (int row = clampedRow + 1; row <= getLastRowIndex(); row++) {
                if (isQuickSettingsRowFocusable(row)) {
                    return row;
                }
            }
            for (int row = clampedRow - 1; row >= ROW_FIRST_BUTTONS; row--) {
                if (isQuickSettingsRowFocusable(row)) {
                    return row;
                }
            }
        } else {
            for (int row = clampedRow - 1; row >= ROW_FIRST_BUTTONS; row--) {
                if (isQuickSettingsRowFocusable(row)) {
                    return row;
                }
            }
            for (int row = clampedRow + 1; row <= getLastRowIndex(); row++) {
                if (isQuickSettingsRowFocusable(row)) {
                    return row;
                }
            }
        }
        return getBrightnessRowIndex();
    }

    private boolean isQuickSettingsRowFocusable(int row) {
        if (row < ROW_FIRST_BUTTONS || row >= getQuickSettingsContentRowCount()) {
            return false;
        }
        if (row < getVisibleButtonRowCount()) {
            return rowHasVisibleButtons(row);
        }
        return (mRunningAppsCount > 0 && row == getVisibleButtonRowCount())
                || row == getBrightnessRowIndex()
                || getVolumeControlIndexForRow(row) >= 0;
    }

    private boolean rowHasVisibleButtons(int row) {
        return getButtonCountForRow(row) > 0;
    }

    private int findNearestVisibleButtonInRow(int row, int preferredColumn) {
        int count = getButtonCountForRow(row);
        if (count <= 0) {
            return 0;
        }
        return MathUtils.constrain(preferredColumn, 0, count - 1);
    }

    private int findNextVisibleButtonInRow(int row, int currentColumn, boolean right) {
        int count = getButtonCountForRow(row);
        int next = currentColumn + (right ? 1 : -1);
        if (next >= 0 && next < count) {
            return next;
        }
        return -1;
    }

    private int findNearestButtonColumnForRow(int row, int targetCenterX) {
        int count = getButtonCountForRow(row);
        if (count <= 0) {
            return 0;
        }
        if (targetCenterX < 0) {
            return findNearestVisibleButtonInRow(row, mFocusedButton);
        }
        int nearestColumn = 0;
        int smallestDistance = Integer.MAX_VALUE;
        for (int column = 0; column < count; column++) {
            int centerX = getButtonCenterX(row, column);
            int distance = Math.abs(centerX - targetCenterX);
            if (distance < smallestDistance) {
                smallestDistance = distance;
                nearestColumn = column;
            }
        }
        return nearestColumn;
    }

    private int getQuickSettingsFocusedCenterX() {
        View focusedView = getFocusedView();
        return focusedView != null ? getRelativeCenterX(focusedView, mQuickSettingsContainer) : -1;
    }

    private int getButtonCenterX(int row, int column) {
        int buttonIndex = getButtonIndexAtPosition(row, column);
        if (buttonIndex < 0) {
            return -1;
        }
        return getRelativeCenterX(mButtons[buttonIndex], mQuickSettingsContainer);
    }

    private int getVisibleButtonRowCount() {
        return (mVisibleButtonIndices.size() + BUTTONS_PER_ROW - 1) / BUTTONS_PER_ROW;
    }

    private int getBrightnessRowIndex() {
        return mSliderVisibility[SLIDER_BRIGHTNESS]
                ? getVisibleButtonRowCount() + getRunningAppsRowCount() : -1;
    }

    private int getFirstVolumeRowIndex() {
        return getVisibleButtonRowCount() + getRunningAppsRowCount()
                + (mSliderVisibility[SLIDER_BRIGHTNESS] ? 1 : 0);
    }

    private int getLastRowIndex() {
        return Math.max(ROW_FIRST_BUTTONS, getQuickSettingsContentRowCount() - 1);
    }

    private int getQuickSettingsContentRowCount() {
        return getVisibleButtonRowCount() + getRunningAppsRowCount() + getVisibleSliderRowCount();
    }

    private int getRunningAppsRowCount() {
        return mRunningAppsCount > 0 ? 1 : 0;
    }

    private int getVisibleSliderRowCount() {
        int count = 0;
        for (boolean visible : mSliderVisibility) {
            if (visible) {
                count++;
            }
        }
        return count;
    }

    private int getButtonCountForRow(int row) {
        if (row < 0 || row >= getVisibleButtonRowCount()) {
            return 0;
        }
        int start = row * BUTTONS_PER_ROW;
        return Math.min(BUTTONS_PER_ROW, mVisibleButtonIndices.size() - start);
    }

    private int getButtonIndexAtPosition(int row, int column) {
        int count = getButtonCountForRow(row);
        if (column < 0 || column >= count) {
            return -1;
        }
        return mVisibleButtonIndices.get(row * BUTTONS_PER_ROW + column);
    }

    private int getVolumeControlIndexForRow(int row) {
        int firstVolumeRow = getFirstVolumeRowIndex();
        if (row < firstVolumeRow) {
            return -1;
        }
        int currentRow = firstVolumeRow;
        for (int i = 0; i < mVolumeControls.length; i++) {
            if (!mSliderVisibility[SLIDER_CALL_VOLUME + i]) {
                continue;
            }
            if (currentRow == row) {
                return i;
            }
            currentRow++;
        }
        return -1;
    }

    private int getRowForVolumeControl(int volumeIndex) {
        int currentRow = getFirstVolumeRowIndex();
        for (int i = 0; i < mVolumeControls.length; i++) {
            if (!mSliderVisibility[SLIDER_CALL_VOLUME + i]) {
                continue;
            }
            if (i == volumeIndex) {
                return currentRow;
            }
            currentRow++;
        }
        return -1;
    }

    private void focusButton(int buttonIndex) {
        int position = mVisibleButtonIndices.indexOf(buttonIndex);
        if (position < 0) {
            return;
        }
        mQuickSettingsHeaderFocused = false;
        mFocusedRow = position / BUTTONS_PER_ROW;
        mFocusedButton = position % BUTTONS_PER_ROW;
        updateFocus();
    }

    private void toggleAutoBrightness() {
        if (!mAutomaticBrightnessAvailable) {
            return;
        }
        setAutoBrightnessEnabled(!isAutoBrightnessOn());
        updateState();
    }

    private void setAutoBrightnessEnabled(boolean enabled) {
        if (!mAutomaticBrightnessAvailable) {
            return;
        }
        Settings.System.putIntForUser(mContext.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                enabled ? Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                        : Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                UserHandle.USER_CURRENT_OR_SELF);
    }

    private boolean isAutoBrightnessOn() {
        if (!mAutomaticBrightnessAvailable) {
            return false;
        }
        return Settings.System.getIntForUser(mContext.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                UserHandle.USER_CURRENT_OR_SELF)
                == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC;
    }

    private float getBrightnessGammaFraction() {
        if (mDisplayManager == null || mPowerManager == null) {
            return Float.NaN;
        }
        float brightness = mDisplayManager.getBrightness(Display.DEFAULT_DISPLAY);
        if (Float.isNaN(brightness)) {
            return Float.NaN;
        }
        float minBrightness = getMinimumBrightness();
        float maxBrightness = getMaximumBrightness();
        float minGamma = BrightnessUtils.convertLinearToGamma(minBrightness);
        float maxGamma = BrightnessUtils.convertLinearToGamma(maxBrightness);
        float currentGamma = BrightnessUtils.convertLinearToGamma(
                MathUtils.constrain(brightness, minBrightness, maxBrightness));
        return MathUtils.constrain((currentGamma - minGamma) / Math.max(0.0001f,
                maxGamma - minGamma), 0f, 1f);
    }

    private float getMinimumBrightness() {
        return mPowerManager != null
                ? mPowerManager.getBrightnessConstraint(
                        PowerManager.BRIGHTNESS_CONSTRAINT_TYPE_MINIMUM)
                : 0f;
    }

    private float getMaximumBrightness() {
        return mPowerManager != null
                ? mPowerManager.getBrightnessConstraint(
                        PowerManager.BRIGHTNESS_CONSTRAINT_TYPE_MAXIMUM)
                : 1f;
    }

    private String getBrightnessCaption() {
        if (isAutoBrightnessOn()) {
            return mAdaptiveBrightnessLabel;
        }
        float fraction = getBrightnessGammaFraction();
        int percentage = Float.isNaN(fraction) ? 0 : Math.round(fraction * 100f);
        return mBrightnessLabel + " " + percentage + "%";
    }

    private int getOverlayTopOffset() {
        return Math.max(0, dp(36 - VOLUME_ROW_HEIGHT_DP / 8));
    }

    private int getMaxBodyHeight() {
        int screenHeight = mContext.getResources().getDisplayMetrics().heightPixels;
        int headerHeight = mMode == MODE_QUICK_SETTINGS && mShowingQuickSettingsConfig
                ? 0 : HEADER_HEIGHT_DP;
        int reservedHeight = getOverlayTopOffset()
                + mRoot.getPaddingTop()
                + mRoot.getPaddingBottom()
                + dp(headerHeight + 20);
        return Math.max(dp(160), screenHeight - reservedHeight);
    }

    private void scrollFocusedItemIntoView() {
        View focusedView = getFocusedView();
        if (focusedView == null || focusedView.getHeight() == 0) {
            return;
        }
        int focusedTop = getRelativeTop(focusedView, mScrollableContent);
        int focusedBottom = focusedTop + focusedView.getHeight();
        int visibleTop = mScrollView.getScrollY();
        int visibleBottom = visibleTop + mScrollView.getHeight();

        if (focusedTop < visibleTop) {
            mScrollView.scrollTo(0, focusedTop);
        } else if (focusedBottom > visibleBottom) {
            mScrollView.scrollTo(0, focusedBottom - mScrollView.getHeight());
        }
    }

    private View getFocusedView() {
        if (mMode == MODE_NOTIFICATIONS) {
            if (mShowingRemoteInputEditor) {
                return mRemoteInputEditor;
            }
            if (mShowingNotificationActionMenu) {
                if (mActionMenuItems.isEmpty()
                        || mFocusedActionMenuItem >= mActionMenuItems.size()) {
                    return null;
                }
                return mActionMenuItems.get(mFocusedActionMenuItem).row;
            }
            if (mNotificationItems.isEmpty() || mFocusedNotification >= mNotificationItems.size()) {
                return null;
            }
            return mNotificationItems.get(mFocusedNotification).row;
        }
        if (mShowingQuickSettingsConfig) {
            if (mConfigItems.isEmpty() || mFocusedConfigItem >= mConfigItems.size()) {
                return null;
            }
            return mConfigItems.get(mFocusedConfigItem).row;
        }
        if (mQuickSettingsHeaderFocused) {
            return mSettingsButton;
        }
        if (isRunningAppsRowFocused()) {
            return mRunningApps;
        }
        if (isBrightnessRowFocused()) {
            return mBrightnessControl.row;
        }
        if (isVolumeRowFocused()) {
            return getFocusedVolumeControl().row;
        }
        if (isButtonRowFocused()) {
            int buttonIndex = getFocusedButtonIndex();
            return buttonIndex >= 0 ? mButtons[buttonIndex] : null;
        }
        return null;
    }

    private int getRelativeTop(View child, View ancestor) {
        int top = 0;
        View current = child;
        while (current != null && current != ancestor) {
            top += current.getTop();
            if (!(current.getParent() instanceof View)) {
                break;
            }
            current = (View) current.getParent();
        }
        return top;
    }

    private int getRelativeCenterX(View child, View ancestor) {
        int left = 0;
        View current = child;
        while (current != null && current != ancestor) {
            left += current.getLeft();
            if (!(current.getParent() instanceof View)) {
                break;
            }
            current = (View) current.getParent();
        }
        return left + child.getWidth() / 2;
    }

    private String getFocusedVolumeCaption() {
        VolumeControl control = getFocusedVolumeControl();
        if (mAudioManager == null) {
            return control.label;
        }
        int current = mAudioManager.getStreamVolume(control.stream);
        int max = mAudioManager.getStreamMaxVolume(control.stream);
        return control.label + " " + current + "/" + max;
    }

    private int dp(int value) {
        return (int) (value * mContext.getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable makeBackground(int color, int strokeColor, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        if (strokeColor != 0) {
            drawable.setStroke(dp(2), strokeColor);
        }
        return drawable;
    }

    private static final class ToggleFeedbackDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float mCornerRadius;
        private float mSize;

        ToggleFeedbackDrawable(float cornerRadius) {
            mCornerRadius = cornerRadius;
            mPaint.setColor(0xffb0b0b0);
        }

        void setProgress(float size, float opacity) {
            mSize = size;
            mPaint.setAlpha(Math.round(110f * opacity));
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            float halfWidth = bounds.width() * mSize / 2f;
            float halfHeight = bounds.height() * mSize / 2f;
            float radius = mCornerRadius * mSize;
            canvas.drawRoundRect(bounds.exactCenterX() - halfWidth,
                    bounds.exactCenterY() - halfHeight,
                    bounds.exactCenterX() + halfWidth,
                    bounds.exactCenterY() + halfHeight, radius, radius, mPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            mPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            mPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class VolumeControl {
        final String label;
        final int stream;
        final LinearLayout row;
        final View fill;
        final View empty;

        VolumeControl(String label, int stream, LinearLayout row, View fill, View empty) {
            this.label = label;
            this.stream = stream;
            this.row = row;
            this.fill = fill;
            this.empty = empty;
        }
    }

    private static final class BrightnessControl {
        final LinearLayout row;
        final View bar;
        final View fill;
        final View empty;
        final TextView autoLabel;

        BrightnessControl(LinearLayout row, View bar, View fill, View empty,
                TextView autoLabel) {
            this.row = row;
            this.bar = bar;
            this.fill = fill;
            this.empty = empty;
            this.autoLabel = autoLabel;
        }
    }

    private static final class ActionMenuItem {
        final String label;
        final Notification.Action action;
        final int actionIndex;
        final LinearLayout row;

        ActionMenuItem(String label, Notification.Action action, int actionIndex,
                LinearLayout row) {
            this.label = label;
            this.action = action;
            this.actionIndex = actionIndex;
            this.row = row;
        }
    }

    private static final class NotificationItem {
        final StatusBarNotification sbn;
        final LinearLayout row;
        final boolean redacted;

        NotificationItem(StatusBarNotification sbn, LinearLayout row, boolean redacted) {
            this.sbn = sbn;
            this.row = row;
            this.redacted = redacted;
        }
    }

    private static final class NotificationPresentation {
        static final int HIDDEN = 0;
        static final int REDACTED = 1;
        static final int FULL = 2;
    }

    private static final class ConfigItem {
        static final int TYPE_BUTTON = 0;
        static final int TYPE_SLIDER = 1;

        final int type;
        final int index;
        final LinearLayout row;
        final TextView state;

        ConfigItem(int type, int index, LinearLayout row, TextView state) {
            this.type = type;
            this.index = index;
            this.row = row;
            this.state = state;
        }
    }

}
