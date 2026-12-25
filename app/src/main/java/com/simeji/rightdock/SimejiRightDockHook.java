package com.simeji.rightdock;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class SimejiRightDockHook implements IXposedHookLoadPackage {

    private static final String TAG = "[SimejiRightDock] ";

    private static final AtomicBoolean HOOKED = new AtomicBoolean(false);
    private static final AtomicInteger RESUMED_ACTIVITIES = new AtomicInteger(0);
    private static final ThreadLocal<Boolean> IN_SELF_CALL = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static final Set<View> WATCHED_VIEWS =
            Collections.newSetFromMap(new WeakHashMap<>());

    private static volatile XSharedPreferences xPrefs;
    private static volatile PrefsConfig config = PrefsConfig.defaults();
    private static volatile WeakReference<InputMethodService> activeImsRef = new WeakReference<>(null);
    private static volatile boolean isDockingActive = false;
    private static volatile int cachedTargetWidthPx = 0;
    private static volatile int cachedRealWidthPx = 0;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (PrefsConfig.MODULE_PACKAGE.equals(lpparam.packageName)) {
            return;
        }
        if (!HOOKED.compareAndSet(false, true)) {
            return;
        }

        xPrefs = new XSharedPreferences(PrefsConfig.MODULE_PACKAGE, PrefsConfig.PREFS_NAME);
        xPrefs.makeWorldReadable();
        config = PrefsConfig.reload(xPrefs);

        log("Loaded in package: " + lpparam.packageName);

        hookActivityLifecycle();
        hookInputMethodService();
        hookDisplayMetrics();
    }

    private void hookActivityLifecycle() {
        XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                RESUMED_ACTIVITIES.incrementAndGet();
            }
        });

        XposedHelpers.findAndHookMethod(Activity.class, "onPause", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                RESUMED_ACTIVITIES.updateAndGet(v -> Math.max(0, v - 1));
            }
        });
    }

    private void hookInputMethodService() {
        XposedHelpers.findAndHookMethod(InputMethodService.class, "onCreate", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                InputMethodService ims = (InputMethodService) param.thisObject;
                activeImsRef = new WeakReference<>(ims);
                reloadAndUpdateState(ims);
            }
        });

        XposedHelpers.findAndHookMethod(InputMethodService.class, "onDestroy", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                InputMethodService cur = activeImsRef.get();
                if (cur == param.thisObject) {
                    activeImsRef.clear();
                    isDockingActive = false;
                    cachedTargetWidthPx = 0;
                }
            }
        });

        XposedHelpers.findAndHookMethod(
                InputMethodService.class,
                "onConfigurationChanged",
                Configuration.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        activeImsRef = new WeakReference<>(ims);
                        reloadAndUpdateState(ims);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        applyRightDock(ims);
                    }
                });

        XposedHelpers.findAndHookMethod(
                InputMethodService.class,
                "onEvaluateFullscreenMode",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        if (reloadAndUpdateState(ims)) {
                            param.setResult(false);
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(
                InputMethodService.class,
                "setInputView",
                View.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        activeImsRef = new WeakReference<>(ims);
                        reloadAndUpdateState(ims);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        applyRightDock(ims);
                    }
                });

        XposedHelpers.findAndHookMethod(
                InputMethodService.class,
                "setCandidatesView",
                View.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        applyRightDock(ims);
                    }
                });

        XposedHelpers.findAndHookMethod(
                InputMethodService.class,
                "onStartInputView",
                EditorInfo.class,
                boolean.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        activeImsRef = new WeakReference<>(ims);
                        reloadAndUpdateState(ims);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        applyRightDock(ims);
                    }
                });

        XposedHelpers.findAndHookMethod(
                InputMethodService.class,
                "updateInputViewShown",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        applyRightDock(ims);
                    }
                });

        XposedHelpers.findAndHookMethod(
                InputMethodService.class,
                "onComputeInsets",
                InputMethodService.Insets.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        InputMethodService.Insets outInsets = (InputMethodService.Insets) param.args[0];
                        adjustTouchableInsets(ims, outInsets);
                    }
                });
    }

    /**
     * Optionally spoofs screen width for IME-internal key layout calculation so that
     * IMEs computing key widths from DisplayMetrics.widthPixels render at targetWidthPx
     * instead of clipping off the right edge.
     */
    private void hookDisplayMetrics() {
        XposedHelpers.findAndHookMethod(
                Resources.class,
                "getDisplayMetrics",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!shouldSpoofDisplay()) {
                            return;
                        }
                        DisplayMetrics orig = (DisplayMetrics) param.getResult();
                        if (orig == null) {
                            return;
                        }
                        int targetW = cachedTargetWidthPx;
                        if (targetW > 0 && orig.widthPixels > targetW) {
                            // Return a copy so the shared Resources DisplayMetrics is never mutated permanently.
                            DisplayMetrics copy = new DisplayMetrics();
                            copy.setTo(orig);
                            copy.widthPixels = targetW;
                            param.setResult(copy);
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(
                Display.class,
                "getMetrics",
                DisplayMetrics.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!shouldSpoofDisplay()) {
                            return;
                        }
                        DisplayMetrics dm = (DisplayMetrics) param.args[0];
                        int targetW = cachedTargetWidthPx;
                        if (dm != null && targetW > 0 && dm.widthPixels > targetW) {
                            dm.widthPixels = targetW;
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(
                Display.class,
                "getRealMetrics",
                DisplayMetrics.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!shouldSpoofDisplay()) {
                            return;
                        }
                        DisplayMetrics dm = (DisplayMetrics) param.args[0];
                        int targetW = cachedTargetWidthPx;
                        if (dm != null && targetW > 0 && dm.widthPixels > targetW) {
                            dm.widthPixels = targetW;
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(
                Display.class,
                "getSize",
                Point.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!shouldSpoofDisplay()) {
                            return;
                        }
                        Point p = (Point) param.args[0];
                        int targetW = cachedTargetWidthPx;
                        if (p != null && targetW > 0 && p.x > targetW) {
                            p.x = targetW;
                        }
                    }
                });
    }

    private boolean shouldSpoofDisplay() {
        if (Boolean.TRUE.equals(IN_SELF_CALL.get())) {
            return false;
        }
        if (!config.spoofDisplayWidth || !isDockingActive || cachedTargetWidthPx <= 0) {
            return false;
        }
        // Do not shrink Simeji's own Settings UI when an Activity is in the foreground.
        if (RESUMED_ACTIVITIES.get() > 0) {
            return false;
        }
        return activeImsRef.get() != null;
    }

    private boolean reloadAndUpdateState(InputMethodService ims) {
        config = PrefsConfig.reload(xPrefs);
        if (!config.enabled) {
            isDockingActive = false;
            cachedTargetWidthPx = 0;
            return false;
        }

        ScreenMetrics metrics = getRealScreenMetrics(ims);
        cachedRealWidthPx = metrics.widthPx;

        boolean dock;
        switch (config.triggerMode) {
            case PrefsConfig.TRIGGER_ALWAYS:
                dock = true;
                break;
            case PrefsConfig.TRIGGER_CURRENT_WIDTH:
                dock = metrics.widthDp >= config.thresholdDp;
                break;
            case PrefsConfig.TRIGGER_SMALLEST_WIDTH:
            default:
                dock = metrics.smallestWidthDp >= config.thresholdDp;
                break;
        }

        int targetW = dock ? Math.round(metrics.widthPx * config.getWidthRatio()) : 0;
        isDockingActive = dock;
        cachedTargetWidthPx = targetW;

        logDebug("State updated: dock=" + dock
                + ", real=" + metrics.widthPx + "x" + metrics.heightPx
                + " (wDp=" + Math.round(metrics.widthDp)
                + ", swDp=" + Math.round(metrics.smallestWidthDp) + ")"
                + ", targetW=" + targetW
                + ", mode=" + config.triggerMode
                + ", threshold=" + config.thresholdDp);
        return dock;
    }

    private void applyRightDock(InputMethodService ims) {
        Dialog dialog = ims.getWindow();
        if (dialog == null) {
            return;
        }
        Window window = dialog.getWindow();
        if (window == null) {
            return;
        }
        View decorView = window.getDecorView();
        if (decorView == null) {
            return;
        }

        View rootView = getViewField(ims, "mRootView");
        View inputArea = getViewField(ims, "mInputArea");
        View inputFrame = dialog.findViewById(android.R.id.inputArea);
        View candidatesFrame = dialog.findViewById(android.R.id.candidatesArea);

        // Fallback if OEM renamed mInputArea
        if (inputArea == null && inputFrame != null && inputFrame.getParent() instanceof View) {
            View parent = (View) inputFrame.getParent();
            if (parent != rootView && parent != decorView) {
                inputArea = parent;
            }
        }

        boolean dock = isDockingActive && cachedTargetWidthPx > 0;
        int targetW = cachedTargetWidthPx;
        int rightMarginPx = dpToPx(ims, config.rightMarginDp);
        int bottomMarginPx = dpToPx(ims, config.bottomMarginDp);

        if (dock) {
            // Make full-width IME backdrop transparent so the left half shows the app underneath.
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            decorView.setBackgroundColor(Color.TRANSPARENT);
            if (rootView != null) {
                rootView.setBackgroundColor(Color.TRANSPARENT);
            }

            if (inputArea != null) {
                applyContainerLayout(inputArea, targetW, rightMarginPx, bottomMarginPx, true);
                watchContainerLayout(ims, inputArea);
            } else {
                if (inputFrame != null) {
                    applyContainerLayout(inputFrame, targetW, rightMarginPx, bottomMarginPx, true);
                    watchContainerLayout(ims, inputFrame);
                }
                if (candidatesFrame != null) {
                    applyContainerLayout(candidatesFrame, targetW, rightMarginPx, 0, true);
                    watchContainerLayout(ims, candidatesFrame);
                }
            }
        } else {
            // Restore normal full-width layout when folded / small screen.
            if (inputArea != null) {
                applyContainerLayout(inputArea, ViewGroup.LayoutParams.MATCH_PARENT, 0, 0, false);
            } else {
                if (inputFrame != null) {
                    applyContainerLayout(inputFrame, ViewGroup.LayoutParams.MATCH_PARENT, 0, 0, false);
                }
                if (candidatesFrame != null) {
                    applyContainerLayout(candidatesFrame, ViewGroup.LayoutParams.MATCH_PARENT, 0, 0, false);
                }
            }
        }
    }

    private void applyContainerLayout(
            View container,
            int targetWidth,
            int rightMarginPx,
            int bottomMarginPx,
            boolean alignRight) {
        ViewGroup.LayoutParams lp = container.getLayoutParams();
        if (lp == null) {
            return;
        }

        boolean changed = false;
        if (lp.width != targetWidth) {
            lp.width = targetWidth;
            changed = true;
        }

        int desiredGravity = alignRight ? (Gravity.RIGHT | Gravity.BOTTOM) : Gravity.BOTTOM;

        if (lp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) lp;
            if (llp.gravity != desiredGravity) {
                llp.gravity = desiredGravity;
                changed = true;
            }
            if (llp.rightMargin != rightMarginPx || llp.bottomMargin != bottomMarginPx) {
                llp.rightMargin = rightMarginPx;
                llp.bottomMargin = bottomMarginPx;
                changed = true;
            }
        } else if (lp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
            if (flp.gravity != desiredGravity) {
                flp.gravity = desiredGravity;
                changed = true;
            }
            if (flp.rightMargin != rightMarginPx || flp.bottomMargin != bottomMarginPx) {
                flp.rightMargin = rightMarginPx;
                flp.bottomMargin = bottomMarginPx;
                changed = true;
            }
        } else if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            if (mlp.rightMargin != rightMarginPx || mlp.bottomMargin != bottomMarginPx) {
                mlp.rightMargin = rightMarginPx;
                mlp.bottomMargin = bottomMarginPx;
                changed = true;
            }
        }

        if (changed) {
            container.setLayoutParams(lp);
            container.requestLayout();
            logDebug("Applied container layout: view=" + container.getClass().getSimpleName()
                    + ", width=" + targetWidth
                    + ", rightMargin=" + rightMarginPx
                    + ", bottomMargin=" + bottomMarginPx
                    + ", alignRight=" + alignRight);
        }
    }

    private void watchContainerLayout(InputMethodService ims, View container) {
        if (WATCHED_VIEWS.contains(container)) {
            return;
        }
        WATCHED_VIEWS.add(container);
        WeakReference<InputMethodService> imsRef = new WeakReference<>(ims);
        container.addOnLayoutChangeListener((v, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> {
            if (!isDockingActive || cachedTargetWidthPx <= 0) {
                return;
            }
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp != null && lp.width != cachedTargetWidthPx) {
                InputMethodService service = imsRef.get();
                if (service != null) {
                    v.post(() -> applyRightDock(service));
                }
            }
        });
    }

    private void adjustTouchableInsets(InputMethodService ims, InputMethodService.Insets outInsets) {
        if (!isDockingActive || cachedTargetWidthPx <= 0 || outInsets == null) {
            return;
        }

        Dialog dialog = ims.getWindow();
        if (dialog == null || dialog.getWindow() == null) {
            return;
        }
        View decorView = dialog.getWindow().getDecorView();
        if (decorView == null) {
            return;
        }

        View targetContainer = getViewField(ims, "mInputArea");
        if (targetContainer == null) {
            targetContainer = dialog.findViewById(android.R.id.inputArea);
        }

        int left;
        int top;
        int right;
        int bottom;

        if (targetContainer != null
                && targetContainer.getVisibility() == View.VISIBLE
                && targetContainer.getWidth() > 0
                && targetContainer.getHeight() > 0
                && targetContainer.getWidth() <= cachedTargetWidthPx + 8) {
            int[] loc = new int[2];
            targetContainer.getLocationInWindow(loc);
            left = loc[0];
            top = loc[1];
            right = left + targetContainer.getWidth();
            bottom = top + targetContainer.getHeight();
        } else {
            int realW = cachedRealWidthPx > 0 ? cachedRealWidthPx : decorView.getWidth();
            int rightMarginPx = dpToPx(ims, config.rightMarginDp);
            int bottomMarginPx = dpToPx(ims, config.bottomMarginDp);
            right = Math.max(0, realW - rightMarginPx);
            left = Math.max(0, right - cachedTargetWidthPx);
            top = outInsets.visibleTopInsets;
            bottom = Math.max(top, decorView.getHeight() - bottomMarginPx);
        }

        outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION;
        outInsets.touchableRegion.set(left, top, right, bottom);

        if (config.floatingNoPush) {
            int decorHeight = decorView.getHeight();
            if (decorHeight > 0) {
                outInsets.contentTopInsets = decorHeight;
                outInsets.visibleTopInsets = decorHeight;
            }
        }

        logDebug("Adjusted touchableRegion: [" + left + ", " + top + ", " + right + ", " + bottom + "]"
                + ", contentTop=" + outInsets.contentTopInsets
                + ", visibleTop=" + outInsets.visibleTopInsets);
    }

    private ScreenMetrics getRealScreenMetrics(Context context) {
        IN_SELF_CALL.set(Boolean.TRUE);
        try {
            WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            float density = Resources.getSystem().getDisplayMetrics().density;
            if (density <= 0f) {
                density = context.getResources().getDisplayMetrics().density;
            }
            if (density <= 0f) {
                density = 1f;
            }

            int widthPx = 0;
            int heightPx = 0;

            if (wm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Rect bounds = wm.getMaximumWindowMetrics().getBounds();
                    widthPx = bounds.width();
                    heightPx = bounds.height();
                } else {
                    Point size = new Point();
                    Display display = wm.getDefaultDisplay();
                    if (display != null) {
                        display.getRealSize(size);
                        widthPx = size.x;
                        heightPx = size.y;
                    }
                }
            }

            if (widthPx <= 0 || heightPx <= 0) {
                DisplayMetrics dm = context.getResources().getDisplayMetrics();
                widthPx = dm.widthPixels;
                heightPx = dm.heightPixels;
            }

            return new ScreenMetrics(widthPx, heightPx, density);
        } finally {
            IN_SELF_CALL.set(Boolean.FALSE);
        }
    }

    private int dpToPx(Context context, int dp) {
        if (dp <= 0) {
            return 0;
        }
        IN_SELF_CALL.set(Boolean.TRUE);
        try {
            float density = context.getResources().getDisplayMetrics().density;
            return Math.round(dp * density);
        } finally {
            IN_SELF_CALL.set(Boolean.FALSE);
        }
    }

    private static View getViewField(Object target, String fieldName) {
        try {
            Object val = XposedHelpers.getObjectField(target, fieldName);
            return val instanceof View ? (View) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void log(String msg) {
        XposedBridge.log(TAG + msg);
    }

    private void logDebug(String msg) {
        if (config.debugLog) {
            XposedBridge.log(TAG + msg);
        }
    }

    private static final class ScreenMetrics {
        final int widthPx;
        final int heightPx;
        final float widthDp;
        final float smallestWidthDp;

        ScreenMetrics(int widthPx, int heightPx, float density) {
            this.widthPx = widthPx;
            this.heightPx = heightPx;
            this.widthDp = widthPx / density;
            this.smallestWidthDp = Math.min(widthPx, heightPx) / density;
        }
    }
}
