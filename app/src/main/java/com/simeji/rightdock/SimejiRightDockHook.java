package com.simeji.rightdock;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;

import java.lang.ref.WeakReference;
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
    private static final String HOST_TAG = "SIMEJI_DUAL_KEYBOARD_HOST";

    private static final AtomicBoolean HOOKED = new AtomicBoolean(false);
    private static final AtomicInteger RESUMED_ACTIVITIES = new AtomicInteger(0);
    private static final ThreadLocal<Boolean> IN_SELF_CALL = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static volatile XSharedPreferences xPrefs;
    private static volatile PrefsConfig config = PrefsConfig.defaults();
    private static volatile WeakReference<InputMethodService> activeImsRef = new WeakReference<>(null);
    private static volatile boolean isDualActive = false;
    private static volatile boolean simejiOnRight = false;
    private static volatile boolean swapStateInitialized = false;
    private static volatile int cachedHalfWidthPx = 0;
    private static volatile int cachedSimejiRenderWidthPx = 0;
    private static volatile int cachedColWidthPx = 0;
    private static volatile int cachedRealWidthPx = 0;
    private static volatile float cachedDensity = 1f;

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
        simejiOnRight = config.defaultSimejiOnRight;
        swapStateInitialized = true;

        log("Loaded v1.2.0 in package: " + lpparam.packageName);

        hookActivityLifecycle();
        hookInputMethodService();
        hookDisplayMetrics();
        hookPopupAndTextSize();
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
                    isDualActive = false;
                    cachedHalfWidthPx = 0;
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
                        applyDualKeyboardLayout(ims);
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
                        applyDualKeyboardLayout(ims);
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
                        applyDualKeyboardLayout(ims);
                    }
                });

        XposedHelpers.findAndHookMethod(
                InputMethodService.class,
                "updateInputViewShown",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        applyDualKeyboardLayout(ims);
                    }
                });
    }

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
                        int targetW = cachedSimejiRenderWidthPx;
                        float fontScale = config.getFontScale();
                        boolean needWidth = targetW > 0 && orig.widthPixels > targetW;
                        boolean needFont = Math.abs(fontScale - 1.0f) > 0.01f;
                        if (needWidth || needFont) {
                            DisplayMetrics copy = new DisplayMetrics();
                            copy.setTo(orig);
                            if (needWidth) {
                                copy.widthPixels = targetW;
                            }
                            if (needFont) {
                                copy.scaledDensity = orig.scaledDensity * fontScale;
                            }
                            param.setResult(copy);
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(
                Resources.class,
                "getConfiguration",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!shouldSpoofDisplay()) {
                            return;
                        }
                        Configuration orig = (Configuration) param.getResult();
                        if (orig == null) {
                            return;
                        }
                        int targetWidthDp = cachedDensity > 0f
                                ? Math.max(320, Math.round(cachedSimejiRenderWidthPx / cachedDensity))
                                : 400;
                        float fontScale = config.getFontScale();
                        boolean needWidthDp = orig.screenWidthDp > targetWidthDp
                                || orig.smallestScreenWidthDp >= 600;
                        boolean needFont = Math.abs(fontScale - 1.0f) > 0.01f;
                        if (needWidthDp || needFont) {
                            Configuration copy = new Configuration(orig);
                            if (needWidthDp) {
                                copy.screenWidthDp = Math.min(orig.screenWidthDp, targetWidthDp);
                                copy.smallestScreenWidthDp = Math.min(orig.smallestScreenWidthDp, targetWidthDp);
                            }
                            if (needFont) {
                                copy.fontScale = orig.fontScale * fontScale;
                            }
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
                        int targetW = cachedSimejiRenderWidthPx;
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
                        int targetW = cachedSimejiRenderWidthPx;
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
                        int targetW = cachedSimejiRenderWidthPx;
                        if (p != null && targetW > 0 && p.x > targetW) {
                            p.x = targetW;
                        }
                    }
                });
    }

    private void hookPopupAndTextSize() {
        XposedHelpers.findAndHookMethod(
                PopupWindow.class,
                "showAtLocation",
                View.class,
                int.class,
                int.class,
                int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!isDualActive || !simejiOnRight || cachedHalfWidthPx <= 0
                                || RESUMED_ACTIVITIES.get() > 0) {
                            return;
                        }
                        int gravity = (Integer) param.args[1];
                        int x = (Integer) param.args[2];
                        int hGrav = gravity & Gravity.HORIZONTAL_GRAVITY_MASK;
                        int shiftX = cachedHalfWidthPx - cachedColWidthPx;
                        if (hGrav != Gravity.RIGHT && hGrav != Gravity.END && x < shiftX) {
                            param.args[2] = x + shiftX;
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(
                PopupWindow.class,
                "update",
                int.class,
                int.class,
                int.class,
                int.class,
                boolean.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!isDualActive || !simejiOnRight || cachedHalfWidthPx <= 0
                                || RESUMED_ACTIVITIES.get() > 0) {
                            return;
                        }
                        int x = (Integer) param.args[0];
                        int shiftX = cachedHalfWidthPx - cachedColWidthPx;
                        if (x >= 0 && x < shiftX) {
                            param.args[0] = x + shiftX;
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(
                Paint.class,
                "setTextSize",
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!isDualActive || RESUMED_ACTIVITIES.get() > 0 || activeImsRef.get() == null) {
                            return;
                        }
                        float scale = config.getFontScale();
                        if (Math.abs(scale - 1.0f) <= 0.01f) {
                            return;
                        }
                        float size = (Float) param.args[0];
                        float thresholdPx = 14f * Math.max(1f, cachedDensity);
                        if (size >= thresholdPx) {
                            param.args[0] = size * scale;
                        }
                    }
                });
    }

    private boolean shouldSpoofDisplay() {
        if (Boolean.TRUE.equals(IN_SELF_CALL.get())) {
            return false;
        }
        if (!config.spoofDisplayWidth || !isDualActive || cachedHalfWidthPx <= 0) {
            return false;
        }
        if (RESUMED_ACTIVITIES.get() > 0) {
            return false;
        }
        return activeImsRef.get() != null;
    }

    private boolean reloadAndUpdateState(InputMethodService ims) {
        PrefsConfig prev = config;
        config = PrefsConfig.reload(xPrefs);
        if (!swapStateInitialized || prev.defaultSimejiOnRight != config.defaultSimejiOnRight) {
            simejiOnRight = config.defaultSimejiOnRight;
            swapStateInitialized = true;
        }

        if (!config.enabled) {
            isDualActive = false;
            cachedHalfWidthPx = 0;
            return false;
        }

        ScreenMetrics metrics = getRealScreenMetrics(ims);
        cachedRealWidthPx = metrics.maxWidthPx;
        cachedDensity = metrics.density;

        // Landscape uses system default full-width Simeji.
        boolean isLandscape = metrics.maxWidthPx > metrics.maxHeightPx;
        if (!isLandscape) {
            IN_SELF_CALL.set(Boolean.TRUE);
            try {
                isLandscape = ims.getResources().getConfiguration().orientation
                        == Configuration.ORIENTATION_LANDSCAPE;
            } finally {
                IN_SELF_CALL.set(Boolean.FALSE);
            }
        }

        boolean active = !isLandscape && metrics.smallestWidthDp >= config.thresholdDp;
        isDualActive = active;
        cachedColWidthPx = active ? Math.round(metrics.maxWidthPx / 8f) : 0;
        cachedHalfWidthPx = active ? (metrics.maxWidthPx / 2) : 0;
        // Simeji renders 5 equal columns (5/8 of full screen); we clip 1 redundant inner function column
        // so 4 columns of Simeji + 4 columns of DualNumpadView = 8 seamless columns across the screen.
        cachedSimejiRenderWidthPx = active ? (cachedColWidthPx * 5) : 0;

        logDebug("State: active=" + active
                + ", landscape=" + isLandscape
                + ", screen=" + metrics.maxWidthPx + "x" + metrics.maxHeightPx
                + ", swDp=" + Math.round(metrics.smallestWidthDp)
                + ", halfW=" + cachedHalfWidthPx
                + ", simejiOnRight=" + simejiOnRight);
        return active;
    }

    private void applyDualKeyboardLayout(InputMethodService ims) {
        Dialog dialog = ims.getWindow();
        if (dialog == null) {
            return;
        }
        Window window = dialog.getWindow();
        if (window == null) {
            return;
        }

        View inputFrameView = dialog.findViewById(android.R.id.inputArea);
        if (!(inputFrameView instanceof FrameLayout)) {
            return;
        }
        FrameLayout inputFrame = (FrameLayout) inputFrameView;

        // Always keep mInputArea transparent and full-width (never paint the whole screen).
        View inputArea = getViewField(ims, "mInputArea");
        if (inputArea != null) {
            inputArea.setBackground(null);
            inputArea.setClipToOutline(false);
            ViewGroup.LayoutParams lp = inputArea.getLayoutParams();
            if (lp != null && lp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                inputArea.setLayoutParams(lp);
            }
        }

        if (!isDualActive || cachedHalfWidthPx <= 0) {
            unwrapDualHostIfPresent(inputFrame);
            return;
        }

        // Blend native bottom navigation bar color without removing it.
        if (config.blendNavBar) {
            blendBottomNavBar(ims, window);
        }

        DualKeyboardHost host = findDualHost(inputFrame);
        if (host == null) {
            if (inputFrame.getChildCount() == 0) {
                return;
            }
            View simejiView = inputFrame.getChildAt(0);
            inputFrame.removeView(simejiView);

            host = new DualKeyboardHost(ims, simejiView);
            host.setTag(HOST_TAG);
            inputFrame.addView(host, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM));
        }

        host.updateLayout(cachedRealWidthPx, cachedHalfWidthPx, simejiOnRight, config.cornerRadiusDp);
    }

    private void unwrapDualHostIfPresent(FrameLayout inputFrame) {
        DualKeyboardHost host = findDualHost(inputFrame);
        if (host == null) {
            return;
        }
        View simejiView = host.extractSimejiView();
        inputFrame.removeView(host);
        if (simejiView != null) {
            ViewParent parent = simejiView.getParent();
            if (parent instanceof ViewGroup) {
                ((ViewGroup) parent).removeView(simejiView);
            }
            inputFrame.addView(simejiView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private DualKeyboardHost findDualHost(FrameLayout inputFrame) {
        for (int i = 0; i < inputFrame.getChildCount(); i++) {
            View child = inputFrame.getChildAt(i);
            if (child instanceof DualKeyboardHost && HOST_TAG.equals(child.getTag())) {
                return (DualKeyboardHost) child;
            }
        }
        return null;
    }

    private void blendBottomNavBar(InputMethodService ims, Window window) {
        boolean nightMode = (ims.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int navColor = nightMode ? Color.parseColor("#212121") : Color.parseColor("#ECEFF1");
        try {
            window.setNavigationBarColor(navColor);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.setNavigationBarContrastEnforced(false);
            }
        } catch (Throwable ignored) {
        }
    }

    private void toggleSwap(InputMethodService ims) {
        simejiOnRight = !simejiOnRight;
        logDebug("Swapped dual keyboards: simejiOnRight=" + simejiOnRight);
        applyDualKeyboardLayout(ims);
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

            int maxWidthPx = 0;
            int maxHeightPx = 0;

            if (wm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Rect bounds = wm.getMaximumWindowMetrics().getBounds();
                    maxWidthPx = bounds.width();
                    maxHeightPx = bounds.height();
                } else {
                    Point size = new Point();
                    Display display = wm.getDefaultDisplay();
                    if (display != null) {
                        display.getRealSize(size);
                        maxWidthPx = size.x;
                        maxHeightPx = size.y;
                    }
                }
            }

            if (maxWidthPx <= 0 || maxHeightPx <= 0) {
                DisplayMetrics dm = context.getResources().getDisplayMetrics();
                maxWidthPx = dm.widthPixels;
                maxHeightPx = dm.heightPixels;
            }

            return new ScreenMetrics(maxWidthPx, maxHeightPx, density);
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
        final int maxWidthPx;
        final int maxHeightPx;
        final float density;
        final float smallestWidthDp;

        ScreenMetrics(int maxWidthPx, int maxHeightPx, float density) {
            this.maxWidthPx = maxWidthPx;
            this.maxHeightPx = maxHeightPx;
            this.density = density;
            this.smallestWidthDp = Math.min(maxWidthPx, maxHeightPx) / density;
        }
    }

    /**
     * Horizontal full-width dual-keyboard host wrapping:
     * - SimejiWrapper (50% width, intercepts clean tap on Simeji's "123" key to swap sides)
     * - 1px center divider
     * - DualNumpadView (50% width, native-styled number pad + function keys)
     */
    private final class DualKeyboardHost extends LinearLayout {

        private final WeakReference<InputMethodService> imsRef;
        private final SimejiWrapper simejiWrapper;
        private final View centerDivider;
        private final DualNumpadView numpadView;
        private final View simejiView;
        private boolean currentSimejiOnRight;

        DualKeyboardHost(InputMethodService ims, View simejiView) {
            super(ims);
            this.imsRef = new WeakReference<>(ims);
            this.simejiView = simejiView;

            setOrientation(HORIZONTAL);
            setGravity(Gravity.BOTTOM);

            boolean nightMode = (ims.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            setBackgroundColor(nightMode ? Color.parseColor("#212121") : Color.parseColor("#ECEFF1"));

            this.simejiWrapper = new SimejiWrapper(ims, () -> {
                InputMethodService service = imsRef.get();
                if (service != null) {
                    toggleSwap(service);
                }
            });
            this.simejiWrapper.setClipChildren(true);
            this.simejiWrapper.setClipToPadding(true);
            this.simejiWrapper.addView(simejiView, new FrameLayout.LayoutParams(
                    cachedSimejiRenderWidthPx > 0 ? cachedSimejiRenderWidthPx : ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.LEFT));

            this.centerDivider = new View(ims);
            this.centerDivider.setBackgroundColor(
                    nightMode ? Color.parseColor("#141414") : Color.parseColor("#CFD8DC"));

            this.numpadView = new DualNumpadView(ims, ims, () -> {
                InputMethodService service = imsRef.get();
                if (service != null) {
                    toggleSwap(service);
                }
            });

            // Sync DualNumpadView & centerDivider height pixel-for-pixel to Simeji's measured height
            // (never MATCH_PARENT, which would stretch to full screen height!).
            simejiView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int h = b - t;
                if (h > 0) {
                    numpadView.syncHeight(h);
                    ViewGroup.LayoutParams divLp = centerDivider.getLayoutParams();
                    if (divLp != null && divLp.height != h) {
                        divLp.height = h;
                        centerDivider.setLayoutParams(divLp);
                    }
                }
            });

            this.currentSimejiOnRight = simejiOnRight;
            addChildrenInOrder(currentSimejiOnRight);
        }

        private void addChildrenInOrder(boolean onRight) {
            removeAllViews();
            int divW = Math.max(1, dpToPx(getContext(), 1));
            int h = simejiView.getHeight();
            int numpadH = h > 0 ? h : dpToPx(getContext(), 280);

            LayoutParams simejiLp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            LayoutParams divLp = new LayoutParams(divW, numpadH);
            LayoutParams numpadLp = new LayoutParams(0, numpadH, 1f);

            numpadView.setSideMode(onRight);

            if (onRight) {
                addView(numpadView, numpadLp);
                addView(centerDivider, divLp);
                addView(simejiWrapper, simejiLp);
            } else {
                addView(simejiWrapper, simejiLp);
                addView(centerDivider, divLp);
                addView(numpadView, numpadLp);
            }

            if (h > 0) {
                numpadView.syncHeight(h);
            }
        }

        void updateLayout(int totalWidthPx, int halfWidthPx, boolean onRight, int cornerRadiusDp) {
            if (onRight != currentSimejiOnRight) {
                currentSimejiOnRight = onRight;
                addChildrenInOrder(onRight);
            }

            // Keep Simeji rendered at 5 columns wide and clip the inner redundant function column:
            // - Left side: translationX = 0 (clips Simeji's rightmost 5th column)
            // - Right side: translationX = -colWidth (clips Simeji's leftmost 1st column)
            int renderW = cachedSimejiRenderWidthPx > 0 ? cachedSimejiRenderWidthPx : (halfWidthPx * 5 / 4);
            ViewGroup.LayoutParams svLp = simejiView.getLayoutParams();
            if (svLp != null && svLp.width != renderW) {
                svLp.width = renderW;
                simejiView.setLayoutParams(svLp);
            }
            simejiView.setTranslationX(onRight ? -cachedColWidthPx : 0f);

            int h = simejiView.getHeight();
            if (h > 0) {
                numpadView.syncHeight(h);
            }

            if (cornerRadiusDp > 0) {
                final int radiusPx = dpToPx(getContext(), cornerRadiusDp);
                setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight() + radiusPx, radiusPx);
                    }
                });
                setClipToOutline(true);
            } else {
                setClipToOutline(false);
                setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            }

            requestLayout();
        }

        View extractSimejiView() {
            simejiView.setTranslationX(0f);
            simejiWrapper.removeView(simejiView);
            return simejiView;
        }
    }

    /**
     * Wraps Simeji's input view and detects a clean tap on the "123" key (left column, 3rd row)
     * to trigger left/right keyboard swap when swapOnSimeji123 is enabled.
     */
    private final class SimejiWrapper extends FrameLayout {

        private final Runnable onSwap;
        private boolean tracking123 = false;
        private float downX;
        private float downY;
        private long downTime;

        SimejiWrapper(Context context, Runnable onSwap) {
            super(context);
            this.onSwap = onSwap;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            // Only intercept Simeji's "123" key when Simeji is on the left (where Col 1 is visible)
            if (!config.swapOnSimeji123 || simejiOnRight || getWidth() <= 0 || getHeight() <= 0) {
                return super.dispatchTouchEvent(ev);
            }

            int action = ev.getActionMasked();
            float x = ev.getX();
            float y = ev.getY();

            if (action == MotionEvent.ACTION_DOWN) {
                float fromBottom = getHeight() - y;
                // In 4-visible-column SimejiWrapper, Col 1 ("123") is 0..25% width
                boolean inLeftCol = x >= 0 && x <= getWidth() * 0.25f;
                boolean inRow123 = fromBottom >= getHeight() * 0.16f && fromBottom <= getHeight() * 0.35f;
                tracking123 = inLeftCol && inRow123;
                downX = x;
                downY = y;
                downTime = ev.getEventTime();
                if (tracking123) {
                    return true;
                }
            } else if (tracking123) {
                float slop = 18f * Math.max(1f, cachedDensity);
                if (action == MotionEvent.ACTION_MOVE) {
                    if (Math.hypot(x - downX, y - downY) > slop) {
                        tracking123 = false;
                    }
                    return true;
                } else if (action == MotionEvent.ACTION_UP) {
                    boolean quickTap = (ev.getEventTime() - downTime) < 350
                            && Math.hypot(x - downX, y - downY) <= slop;
                    tracking123 = false;
                    if (quickTap && onSwap != null) {
                        onSwap.run();
                        return true;
                    }
                    return true;
                } else if (action == MotionEvent.ACTION_CANCEL) {
                    tracking123 = false;
                    return true;
                }
            }

            return super.dispatchTouchEvent(ev);
        }
    }
}
