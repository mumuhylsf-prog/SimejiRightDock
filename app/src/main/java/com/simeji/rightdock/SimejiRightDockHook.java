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
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;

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
    private static volatile int cachedContainerLeftPx = 0;
    private static volatile float cachedDensity = 1f;
    private static volatile boolean cachedDualScreen = false;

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
        hookPopupWindowAndTextSize();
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
                    cachedDualScreen = false;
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
                        float fontScale = config.getFontScale();
                        boolean needWidthSpoof = targetW > 0 && orig.widthPixels > targetW;
                        boolean needFontScale = Math.abs(fontScale - 1.0f) > 0.01f;
                        if (needWidthSpoof || needFontScale) {
                            DisplayMetrics copy = new DisplayMetrics();
                            copy.setTo(orig);
                            if (needWidthSpoof) {
                                copy.widthPixels = targetW;
                            }
                            if (needFontScale) {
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
                                ? Math.max(320, Math.round(cachedTargetWidthPx / cachedDensity))
                                : 400;
                        float fontScale = config.getFontScale();
                        boolean needWidthDp = orig.screenWidthDp > targetWidthDp
                                || orig.smallestScreenWidthDp >= 600;
                        boolean needFontScale = Math.abs(fontScale - 1.0f) > 0.01f;
                        if (needWidthDp || needFontScale) {
                            Configuration copy = new Configuration(orig);
                            if (needWidthDp) {
                                copy.screenWidthDp = Math.min(orig.screenWidthDp, targetWidthDp);
                                copy.smallestScreenWidthDp = Math.min(orig.smallestScreenWidthDp, targetWidthDp);
                            }
                            if (needFontScale) {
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

    /**
     * 1. Shifts Simeji's key-preview / flick PopupWindows horizontally by cachedContainerLeftPx
     *    so bubbles appear directly over the right-docked keyboard instead of the left half.
     * 2. Scales oversized key glyph Paint text sizes when fontScalePercent != 100.
     */
    private void hookPopupWindowAndTextSize() {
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
                        if (!isDockingActive || cachedContainerLeftPx <= 0 || RESUMED_ACTIVITIES.get() > 0) {
                            return;
                        }
                        int gravity = (Integer) param.args[1];
                        int x = (Integer) param.args[2];
                        int hGrav = gravity & Gravity.HORIZONTAL_GRAVITY_MASK;
                        if (hGrav != Gravity.RIGHT && hGrav != Gravity.END && x < cachedContainerLeftPx) {
                            param.args[2] = x + cachedContainerLeftPx;
                            logDebug("Shifted PopupWindow.showAtLocation x: " + x + " -> " + (x + cachedContainerLeftPx));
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
                        if (!isDockingActive || cachedContainerLeftPx <= 0 || RESUMED_ACTIVITIES.get() > 0) {
                            return;
                        }
                        int x = (Integer) param.args[0];
                        if (x >= 0 && x < cachedContainerLeftPx) {
                            param.args[0] = x + cachedContainerLeftPx;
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
                        if (!isDockingActive || RESUMED_ACTIVITIES.get() > 0 || activeImsRef.get() == null) {
                            return;
                        }
                        float scale = config.getFontScale();
                        if (Math.abs(scale - 1.0f) <= 0.01f) {
                            return;
                        }
                        float size = (Float) param.args[0];
                        // Target key glyphs (>= ~18dp) without shrinking tiny candidate/sub-label text
                        float thresholdPx = 18f * Math.max(1f, cachedDensity);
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
        if (!config.spoofDisplayWidth || !isDockingActive || cachedTargetWidthPx <= 0) {
            return false;
        }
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
            cachedDualScreen = false;
            return false;
        }

        ScreenMetrics metrics = getRealScreenMetrics(ims);
        cachedRealWidthPx = metrics.maxWidthPx;
        cachedDensity = metrics.density;

        // Detect dual-screen / split-screen state (e.g. current window bounds narrower than max display bounds)
        boolean isSplitOrDual = metrics.currentWidthPx > 0
                && metrics.maxWidthPx > 0
                && metrics.currentWidthPx < metrics.maxWidthPx - 40;
        cachedDualScreen = isSplitOrDual;

        boolean dock;
        if (config.dualScreenRightDock && isSplitOrDual) {
            dock = true;
        } else {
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
        }

        int targetW;
        if (!dock) {
            targetW = 0;
        } else if (config.dualScreenRightDock && isSplitOrDual) {
            // In dual-screen / split-screen mode, dock cleanly to the right half of the display.
            targetW = Math.round(metrics.maxWidthPx * 0.50f);
        } else {
            targetW = Math.round(metrics.maxWidthPx * config.getWidthRatio());
        }

        isDockingActive = dock;
        cachedTargetWidthPx = targetW;
        int rightMarginPx = dpToPx(ims, config.rightMarginDp);
        cachedContainerLeftPx = dock ? Math.max(0, metrics.maxWidthPx - targetW - rightMarginPx) : 0;

        logDebug("State updated: dock=" + dock
                + ", dualScreen=" + isSplitOrDual
                + ", max=" + metrics.maxWidthPx + "x" + metrics.maxHeightPx
                + ", cur=" + metrics.currentWidthPx + "x" + metrics.currentHeightPx
                + " (wDp=" + Math.round(metrics.widthDp)
                + ", swDp=" + Math.round(metrics.smallestWidthDp) + ")"
                + ", targetW=" + targetW);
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
            // Ensure SoftInputWindow itself spans the full display so OEM split-screen IME
            // cannot force it onto the left pane when typing in the left split app.
            ensureFullWidthWindow(window);

            // Make full-width IME backdrop transparent so the left half shows the app underneath.
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            decorView.setBackgroundColor(Color.TRANSPARENT);
            if (rootView != null) {
                rootView.setBackgroundColor(Color.TRANSPARENT);
            }

            // Optimize the native bottom navigation bar without removing it:
            // keep left half transparent and blend the right half seamlessly with Simeji's keyboard tone.
            if (config.blendNavBar) {
                optimizeBottomNavBar(ims, window, decorView, inputArea, inputFrame);
            }

            if (inputArea != null) {
                applyContainerLayout(inputArea, targetW, rightMarginPx, bottomMarginPx, true);
                applyTopCornerRounding(ims, inputArea, config.cornerRadiusDp);
                watchContainerLayout(ims, inputArea);
            } else {
                if (inputFrame != null) {
                    applyContainerLayout(inputFrame, targetW, rightMarginPx, bottomMarginPx, true);
                    applyTopCornerRounding(ims, inputFrame, config.cornerRadiusDp);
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
                clearCornerRounding(inputArea);
            } else {
                if (inputFrame != null) {
                    applyContainerLayout(inputFrame, ViewGroup.LayoutParams.MATCH_PARENT, 0, 0, false);
                    clearCornerRounding(inputFrame);
                }
                if (candidatesFrame != null) {
                    applyContainerLayout(candidatesFrame, ViewGroup.LayoutParams.MATCH_PARENT, 0, 0, false);
                }
            }
        }
    }

    /**
     * Prevents OEM multi-window/split-screen IME controllers from locking the SoftInputWindow
     * to the left pane when dualScreenRightDock is enabled.
     */
    private void ensureFullWidthWindow(Window window) {
        if (!config.dualScreenRightDock) {
            return;
        }
        WindowManager.LayoutParams wlp = window.getAttributes();
        if (wlp == null) {
            return;
        }
        boolean changed = false;
        if (wlp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
            wlp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            changed = true;
        }
        if (wlp.x != 0) {
            wlp.x = 0;
            changed = true;
        }
        if (changed) {
            window.setAttributes(wlp);
            logDebug("Reset SoftInputWindow attributes to full-width for right-screen docking");
        }
    }

    /**
     * Keeps the native bottom navigation bar (and its keyboard-switch / hide buttons) intact,
     * while eliminating the harsh #000000 black strip by matching Simeji's actual keyboard tone.
     */
    private void optimizeBottomNavBar(
            InputMethodService ims,
            Window window,
            View decorView,
            View inputArea,
            View inputFrame) {
        try {
            window.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.setNavigationBarContrastEnforced(false);
            }
        } catch (Throwable ignored) {
        }

        // Also clear any harsh black android.R.id.navigationBarBackground view inside decorView
        View navBg = decorView.findViewById(android.R.id.navigationBarBackground);
        if (navBg != null) {
            navBg.setBackgroundColor(Color.TRANSPARENT);
        }

        int blendedColor = resolveKeyboardSurfaceColor(ims, inputFrame);
        int radiusPx = dpToPx(ims, config.cornerRadiusDp);

        GradientDrawable surface = new GradientDrawable();
        surface.setColor(blendedColor);
        if (radiusPx > 0) {
            surface.setCornerRadii(new float[]{
                    radiusPx, radiusPx,
                    radiusPx, radiusPx,
                    0f, 0f,
                    0f, 0f
            });
        }

        if (inputArea != null) {
            inputArea.setBackground(surface);
        } else if (inputFrame != null) {
            inputFrame.setBackground(surface);
        }

        // Replace pure-black (#000000) spacer views inside inputFrame (if Simeji paints its own nav spacer black)
        if (inputFrame instanceof ViewGroup) {
            softenPureBlackSpacer((ViewGroup) inputFrame, blendedColor, 0);
        }

        logDebug("Blended native bottom nav bar with color=#" + Integer.toHexString(blendedColor));
    }

    private int resolveKeyboardSurfaceColor(Context context, View inputFrame) {
        Integer sampled = findKeyboardBackgroundColor(inputFrame, 0);
        if (sampled != null) {
            return sampled;
        }
        boolean nightMode = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        // Match Simeji's standard dark/light surface tones instead of pure #000000
        return nightMode ? Color.parseColor("#212121") : Color.parseColor("#F0F2F5");
    }

    private Integer findKeyboardBackgroundColor(View view, int depth) {
        if (view == null || depth > 5) {
            return null;
        }
        Drawable bg = view.getBackground();
        if (bg instanceof ColorDrawable) {
            int c = ((ColorDrawable) bg).getColor();
            int alpha = Color.alpha(c);
            // Ignore fully transparent and pure #000000 black (which is usually the nav bar spacer)
            if (alpha >= 200 && (c & 0x00FFFFFF) != 0x000000) {
                return c;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                Integer found = findKeyboardBackgroundColor(vg.getChildAt(i), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private void softenPureBlackSpacer(ViewGroup group, int replacementColor, int depth) {
        if (depth > 3) {
            return;
        }
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            Drawable bg = child.getBackground();
            if (bg instanceof ColorDrawable) {
                int c = ((ColorDrawable) bg).getColor();
                if (Color.alpha(c) >= 240 && (c & 0x00FFFFFF) == 0x000000) {
                    child.setBackgroundColor(replacementColor);
                }
            }
            if (child instanceof ViewGroup) {
                softenPureBlackSpacer((ViewGroup) child, replacementColor, depth + 1);
            }
        }
    }

    private void applyTopCornerRounding(Context context, View container, int radiusDp) {
        if (radiusDp <= 0) {
            clearCornerRounding(container);
            return;
        }
        final int radiusPx = dpToPx(context, radiusDp);
        container.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                // Extend bottom by radiusPx so only top-left and top-right corners are rounded
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight() + radiusPx, radiusPx);
            }
        });
        container.setClipToOutline(true);
    }

    private void clearCornerRounding(View container) {
        container.setClipToOutline(false);
        container.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        container.setBackground(null);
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
            bottom = Math.max(top + targetContainer.getHeight(), decorView.getHeight());
        } else {
            int realW = cachedRealWidthPx > 0 ? cachedRealWidthPx : decorView.getWidth();
            int rightMarginPx = dpToPx(ims, config.rightMarginDp);
            right = Math.max(0, realW - rightMarginPx);
            left = Math.max(0, right - cachedTargetWidthPx);
            top = outInsets.visibleTopInsets;
            bottom = Math.max(top, decorView.getHeight());
        }

        outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION;
        outInsets.touchableRegion.set(left, top, right, bottom);

        // Fix full-screen left-half page clipping/push-up:
        // Report zero bottom IME inset to underlying full-screen apps so the left half is never cut off.
        if (config.floatingNoPush) {
            int decorHeight = decorView.getHeight();
            if (decorHeight > 0) {
                outInsets.contentTopInsets = decorHeight;
                outInsets.visibleTopInsets = decorHeight;
            }
        }

        logDebug("Adjusted touchableRegion: [" + left + ", " + top + ", " + right + ", " + bottom + "]"
                + ", contentTop=" + outInsets.contentTopInsets
                + ", visibleTop=" + outInsets.visibleTopInsets
                + ", dualScreen=" + cachedDualScreen);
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
            int currentWidthPx = 0;
            int currentHeightPx = 0;

            if (wm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Rect maxBounds = wm.getMaximumWindowMetrics().getBounds();
                    maxWidthPx = maxBounds.width();
                    maxHeightPx = maxBounds.height();

                    Rect curBounds = wm.getCurrentWindowMetrics().getBounds();
                    currentWidthPx = curBounds.width();
                    currentHeightPx = curBounds.height();
                } else {
                    Point size = new Point();
                    Display display = wm.getDefaultDisplay();
                    if (display != null) {
                        display.getRealSize(size);
                        maxWidthPx = size.x;
                        maxHeightPx = size.y;
                        currentWidthPx = size.x;
                        currentHeightPx = size.y;
                    }
                }
            }

            if (maxWidthPx <= 0 || maxHeightPx <= 0) {
                DisplayMetrics dm = context.getResources().getDisplayMetrics();
                maxWidthPx = dm.widthPixels;
                maxHeightPx = dm.heightPixels;
                currentWidthPx = maxWidthPx;
                currentHeightPx = maxHeightPx;
            }

            return new ScreenMetrics(maxWidthPx, maxHeightPx, currentWidthPx, currentHeightPx, density);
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
        final int currentWidthPx;
        final int currentHeightPx;
        final float density;
        final float widthDp;
        final float smallestWidthDp;

        ScreenMetrics(int maxWidthPx, int maxHeightPx, int currentWidthPx, int currentHeightPx, float density) {
            this.maxWidthPx = maxWidthPx;
            this.maxHeightPx = maxHeightPx;
            this.currentWidthPx = currentWidthPx;
            this.currentHeightPx = currentHeightPx;
            this.density = density;
            this.widthDp = maxWidthPx / density;
            this.smallestWidthDp = Math.min(maxWidthPx, maxHeightPx) / density;
        }
    }
}
