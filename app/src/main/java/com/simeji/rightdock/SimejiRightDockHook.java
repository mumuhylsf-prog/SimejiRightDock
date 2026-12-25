package com.simeji.rightdock;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Native 32-key Simeji dual-keyboard hook (v3.2.0):
 *
 * - Keeps Keyboard.mKeys / m2019Keys / m2019NoPaddingKeys at EXACTLY 20 keys (so
 *   keyboard.getKeys().size() == 20 ALWAYS! Simeji's ^_^ -> ゛゜小, 123 -> カナ, ␣ -> 変換
 *   work 100% natively and companion '0' can NEVER be overwritten as ^_^).
 * - Expands ONLY SimejiKeyboardView.mKeys (Key[20] -> Key[32]) in setKeyboard() after-hook,
 *   so Simeji's own native onDrawKeys2019 draws all 32 keys with identical skin, font, and keycaps.
 * - Preloads Simeji's real keyboard_12key_simeji_symbol_port_2019 XML on first launch so
 *   @ 0 # show authentic Simeji sub-labels (& @ ~ ..., + 0 = %, . # ^ ,) immediately.
 */
public class SimejiRightDockHook implements IXposedHookLoadPackage {

    private static final String TAG = "[SimejiRightDock] ";

    private static final String CLS_KEY = "jp.baidu.simeji.keyboard.Keyboard$Key";
    private static final String CLS_SIMEJI_KBD = "jp.baidu.simeji.keyboard.SimejiKeyboard";
    private static final String CLS_SIMEJI_KBD_VIEW = "jp.baidu.simeji.keyboard.SimejiKeyboardView";
    private static final String CLS_KEY_DRAW_HELP = "jp.baidu.simeji.keyboard.SimejiKeyboardView$KeyDrawHelp";

    private static final String[] ALL_LIST_FIELDS = {"mKeys", "m2019Keys", "m2019NoPaddingKeys"};

    private static final int COMPANION_CODE_BASE = -90001;
    private static final String FLICK_FLOWER_TAG = "SIMEJI_COMPANION_FLICK_FLOWER";

    private static final String[][] NUM_LABELS = {
            {"1", "2", "3"},
            {"4", "5", "6"},
            {"7", "8", "9"},
            {"@", "0", "#"}
    };

    /**
     * Exact native Simeji 123 flick table:
     * - 1..9 are plain single-tap digits (null = no flick flower, matching native Simeji).
     * - @, 0, # have 3-way flick {center, left, up, right, down(null)}.
     */
    private static final String[][][] NUM_FLICK = {
            {null, null, null},
            {null, null, null},
            {null, null, null},
            {{"@", "&", "~", "…", null}, {"0", "+", "=", "%", null}, {"#", ".", "^", ",", null}}
    };

    private static final String[][] FALLBACK_KANA_LABELS = {
            {"あ", "か", "さ"},
            {"た", "な", "は"},
            {"ま", "や", "ら"},
            {"^_^", "わ", "、"}
    };

    private static final String[][][] KANA_FLICK = {
            {{"あ", "い", "う", "え", "お"}, {"か", "き", "く", "け", "こ"}, {"さ", "し", "す", "せ", "そ"}},
            {{"た", "ち", "つ", "て", "と"}, {"な", "に", "ぬ", "ね", "の"}, {"は", "ひ", "ふ", "へ", "ほ"}},
            {{"ま", "み", "む", "め", "も"}, {"や", "「", "ゆ", "」", "よ"}, {"ら", "り", "る", "れ", "ろ"}},
            {null, {"わ", "を", "ん", "ー", null}, {"、", "。", "？", "！", null}}
    };

    private static final AtomicBoolean HOOKED = new AtomicBoolean(false);
    private static final AtomicInteger RESUMED_ACTIVITIES = new AtomicInteger(0);

    private static final Map<Object, KeyboardMultiListSnapshot> KEYBOARD_SNAPSHOTS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, CompanionKeyMeta> COMPANION_KEYS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile XSharedPreferences xPrefs;
    private static volatile PrefsConfig config = PrefsConfig.defaults();
    private static volatile WeakReference<InputMethodService> activeImsRef = new WeakReference<>(null);
    private static volatile WeakReference<View> activeKbdViewRef = new WeakReference<>(null);
    private static volatile WeakReference<Object> activeKeyboardRef = new WeakReference<>(null);

    private static volatile boolean isDualActive = false;
    private static volatile boolean kanaOnRight = false;
    private static volatile boolean swapInitialized = false;
    private static volatile Boolean lastWasNumberKeyboard = null;
    private static volatile float cachedDensity = 1f;

    private static volatile Object[][] cachedKanaCenterKeys = null;
    private static volatile Object[][] cachedNumCenterKeys = null;
    private static volatile boolean preloadedNumTried = false;

    private static volatile Object pressedCompanionKey = null;
    private static volatile float companionDownX = 0f;
    private static volatile float companionDownY = 0f;
    private static volatile int lastCompanionFlickDir = -1;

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
        kanaOnRight = config.defaultKanaOnRight;
        swapInitialized = true;

        log("Loaded v3.2.0 (Keyboard=20, View.mKeys=32) in package: " + lpparam.packageName);

        hookActivityLifecycle();
        hookInputMethodService();
        hookSimejiKeyboardEngine(lpparam.classLoader);
        hookPaintTextSize();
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
                if (activeImsRef.get() == param.thisObject) {
                    activeImsRef.clear();
                    isDualActive = false;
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
                        applyShellPolish(ims);
                        reapplyActiveKeyboard();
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
                        applyShellPolish(ims);
                        reapplyActiveKeyboard();
                    }
                });

        XposedHelpers.findAndHookMethod(
                InputMethodService.class,
                "setInputView",
                View.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        InputMethodService ims = (InputMethodService) param.thisObject;
                        applyShellPolish(ims);
                    }
                });
    }

    private void hookSimejiKeyboardEngine(ClassLoader cl) {
        Class<?> kbdViewClass = XposedHelpers.findClassIfExists(CLS_SIMEJI_KBD_VIEW, cl);
        Class<?> simejiKbdClass = XposedHelpers.findClassIfExists(CLS_SIMEJI_KBD, cl);
        if (kbdViewClass == null || simejiKbdClass == null) {
            log("SimejiKeyboardView or SimejiKeyboard not found.");
            return;
        }

        XposedHelpers.findAndHookMethod(
                kbdViewClass,
                "setKeyboard",
                simejiKbdClass,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        View kbdView = (View) param.thisObject;
                        Object keyboard = param.args[0];
                        if (keyboard == null) {
                            return;
                        }
                        activeKbdViewRef = new WeakReference<>(kbdView);
                        activeKeyboardRef = new WeakReference<>(keyboard);

                        InputMethodService ims = activeImsRef.get();
                        if (ims != null) {
                            reloadAndUpdateState(ims);
                        }

                        // Step 1: Reposition ONLY the 20 original keys inside Keyboard (size stays 20!)
                        reposition20KeysOnKeyboard(kbdView.getContext(), keyboard, cl, true);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        View kbdView = (View) param.thisObject;
                        Object keyboard = param.args[0];
                        if (keyboard == null || !isDualActive) {
                            return;
                        }
                        // Step 2: Expand ONLY SimejiKeyboardView.mKeys (Key[20] -> Key[32])
                        // so Simeji natively renders all 32 keys while Keyboard.getKeys() stays 20!
                        expandViewKeysTo32(kbdView, keyboard, cl);
                    }
                });

        XposedHelpers.findAndHookMethod(
                kbdViewClass,
                "onTouchEvent",
                MotionEvent.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!isDualActive) {
                            return;
                        }
                        View kbdView = (View) param.thisObject;
                        MotionEvent ev = (MotionEvent) param.args[0];
                        if (handleCompanionKeyTouch(kbdView, ev)) {
                            param.setResult(Boolean.TRUE);
                        }
                    }
                });

        log("Hooked SimejiKeyboardView (v3.2.0: Keyboard=20, View.mKeys=32).");
    }

    private void hookPaintTextSize() {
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

    private boolean reloadAndUpdateState(InputMethodService ims) {
        PrefsConfig prev = config;
        config = PrefsConfig.reload(xPrefs);
        if (!swapInitialized || prev.defaultKanaOnRight != config.defaultKanaOnRight) {
            kanaOnRight = config.defaultKanaOnRight;
            swapInitialized = true;
        }

        if (!config.enabled) {
            isDualActive = false;
            return false;
        }

        ScreenMetrics metrics = getRealScreenMetrics(ims);
        cachedDensity = metrics.density;

        boolean isLandscape = metrics.maxWidthPx > metrics.maxHeightPx
                || ims.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;

        boolean active = !isLandscape && metrics.smallestWidthDp >= config.thresholdDp;
        isDualActive = active;
        return active;
    }

    /**
     * Preloads Simeji's authentic keyboard_12key_simeji_symbol_port_2019 XML once on startup
     * so @ 0 # show Simeji's real native sub-labels (& @ ~ ..., + 0 = %, . # ^ ,) from first launch.
     */
    private void ensurePreloadedNumberKeys(Context context, ClassLoader cl) {
        if (cachedNumCenterKeys != null || preloadedNumTried) {
            return;
        }
        preloadedNumTried = true;
        try {
            int resId = context.getResources().getIdentifier(
                    "keyboard_12key_simeji_symbol_port_2019", "xml", context.getPackageName());
            if (resId == 0) {
                return;
            }
            Class<?> simejiKbdClass = XposedHelpers.findClass(CLS_SIMEJI_KBD, cl);
            Object numKbd = XposedHelpers.newInstance(simejiKbdClass, context, resId);
            KeyboardMultiListSnapshot numSnap = KeyboardMultiListSnapshot.capture(numKbd);
            if (numSnap != null) {
                cachedNumCenterKeys = numSnap.primaryListSnap.center3x4Keys;
                log("Preloaded authentic symbol_port_2019 number keys for first launch.");
            }
        } catch (Throwable t) {
            log("Preload symbol_port_2019 skipped: " + t);
        }
    }

    private void reposition20KeysOnKeyboard(
            Context context,
            Object keyboard,
            ClassLoader cl,
            boolean detect123Transition) {
        try {
            KeyboardMultiListSnapshot snap = KEYBOARD_SNAPSHOTS.get(keyboard);
            if (snap == null) {
                snap = KeyboardMultiListSnapshot.capture(keyboard);
                if (snap == null) {
                    return;
                }
                KEYBOARD_SNAPSHOTS.put(keyboard, snap);
            }

            if (!isDualActive) {
                restoreMultiListSnapshot(keyboard, snap, cl);
                return;
            }

            if (snap.isNumberKeyboard) {
                cachedNumCenterKeys = snap.primaryListSnap.center3x4Keys;
            } else {
                cachedKanaCenterKeys = snap.primaryListSnap.center3x4Keys;
                ensurePreloadedNumberKeys(context, cl);
            }

            if (detect123Transition && config.swapOn123) {
                if (lastWasNumberKeyboard != null && lastWasNumberKeyboard != snap.isNumberKeyboard) {
                    kanaOnRight = !kanaOnRight;
                }
                lastWasNumberKeyboard = snap.isNumberKeyboard;
            }

            int totalWidth = snap.totalWidth;
            if (totalWidth <= 0) {
                totalWidth = XposedHelpers.getIntField(keyboard, "mTotalWidth");
            }
            if (totalWidth <= 0) {
                return;
            }

            int gapPx = dpToPx(context, config.centerGapDp);
            int usableW = Math.max(8, totalWidth - gapPx);
            int colW = usableW / 8;
            int rightColW = totalWidth - (colW * 7 + gapPx);
            boolean activeOnRight = snap.isNumberKeyboard ? !kanaOnRight : kanaOnRight;

            // Reposition ONLY the 20 original Key objects in-place (Keyboard lists ALWAYS stay size 20!)
            for (ListSnapshot ls : snap.listSnapshots.values()) {
                for (int r = 0; r < 4; r++) {
                    applyKeyGeometry(ls.grid4x5[r][0], 0, ls.rowY[r], colW, ls.rowH[r], cl, false);
                    for (int c = 0; c < 3; c++) {
                        int x = activeOnRight
                                ? (colW * 4 + gapPx + c * colW)
                                : (colW + c * colW);
                        applyKeyGeometry(ls.grid4x5[r][c + 1], x, ls.rowY[r], colW, ls.rowH[r], cl, false);
                    }
                    applyKeyGeometry(ls.grid4x5[r][4], colW * 7 + gapPx, ls.rowY[r], rightColW, ls.rowH[r], cl, false);
                }
            }

            try {
                XposedHelpers.setIntField(keyboard, "mDefaultWidth", colW);
            } catch (Throwable ignored) {
            }
            XposedHelpers.setObjectField(keyboard, "mGridNeighbors", null);
            try {
                XposedHelpers.callMethod(keyboard, "computeNearestNeighbors");
            } catch (Throwable ignored) {
            }
            try {
                XposedHelpers.callMethod(keyboard, "updateResponedArea");
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            log("Error repositioning 20 keys: " + t);
        }
    }

    /**
     * Expands ONLY SimejiKeyboardView.mKeys from Key[20] to Key[32], keeping indices 0..19 as
     * Simeji's exact 20 Key references and appending 12 native companion Keyboard$Key objects.
     */
    private void expandViewKeysTo32(View kbdView, Object keyboard, ClassLoader cl) {
        try {
            KeyboardMultiListSnapshot snap = KEYBOARD_SNAPSHOTS.get(keyboard);
            if (snap == null) {
                return;
            }
            Object rawArr = XposedHelpers.getObjectField(kbdView, "mKeys");
            if (rawArr == null || !rawArr.getClass().isArray()) {
                return;
            }
            int len = Array.getLength(rawArr);
            if (len != 20) {
                return;
            }

            int totalWidth = snap.totalWidth;
            if (totalWidth <= 0) {
                totalWidth = XposedHelpers.getIntField(keyboard, "mTotalWidth");
            }
            if (totalWidth <= 0) {
                return;
            }

            Context ctx = kbdView.getContext();
            int gapPx = dpToPx(ctx, config.centerGapDp);
            int usableW = Math.max(8, totalWidth - gapPx);
            int colW = usableW / 8;
            boolean activeOnRight = snap.isNumberKeyboard ? !kanaOnRight : kanaOnRight;

            Class<?> keyClass = XposedHelpers.findClass(CLS_KEY, cl);
            Constructor<?> copyCtor = keyClass.getConstructor(keyClass);
            Object expandedArr = Array.newInstance(keyClass, 32);

            // Copy original 20 Key references verbatim into indices 0..19
            for (int i = 0; i < 20; i++) {
                Array.set(expandedArr, i, Array.get(rawArr, i));
            }

            ListSnapshot ls = snap.primaryListSnap;
            int idx = 0;
            for (int r = 0; r < 4; r++) {
                for (int c = 0; c < 3; c++) {
                    int syntheticCode = COMPANION_CODE_BASE - idx;
                    Object template = ls.grid4x5[r][c + 1];
                    Object compKey;
                    String commitText;

                    if (snap.isNumberKeyboard) {
                        Object cachedKana = (cachedKanaCenterKeys != null) ? cachedKanaCenterKeys[r][c] : null;
                        if (cachedKana != null) {
                            compKey = copyCtor.newInstance(cachedKana);
                            CharSequence lbl = (CharSequence) XposedHelpers.getObjectField(cachedKana, "label");
                            commitText = lbl != null ? lbl.toString() : FALLBACK_KANA_LABELS[r][c];
                        } else {
                            compKey = copyCtor.newInstance(template);
                            commitText = FALLBACK_KANA_LABELS[r][c];
                            XposedHelpers.setObjectField(compKey, "label", commitText);
                            XposedHelpers.setObjectField(compKey, "icon", null);
                            XposedHelpers.setObjectField(compKey, "iconPreview", null);
                        }
                    } else {
                        Object cachedNum = (cachedNumCenterKeys != null) ? cachedNumCenterKeys[r][c] : null;
                        commitText = NUM_LABELS[r][c];
                        if (cachedNum != null) {
                            compKey = copyCtor.newInstance(cachedNum);
                            XposedHelpers.setObjectField(compKey, "label", commitText);
                            XposedHelpers.setObjectField(compKey, "icon", null);
                            XposedHelpers.setObjectField(compKey, "iconPreview", null);
                        } else {
                            compKey = copyCtor.newInstance(template);
                            XposedHelpers.setObjectField(compKey, "label", commitText);
                            XposedHelpers.setObjectField(compKey, "icon", null);
                            XposedHelpers.setObjectField(compKey, "iconPreview", null);
                            XposedHelpers.setObjectField(compKey, "topLabel", null);
                            XposedHelpers.setObjectField(compKey, "subLabels", null);
                        }
                    }

                    XposedHelpers.setObjectField(compKey, "codes", new int[]{syntheticCode});
                    XposedHelpers.setIntField(compKey, "backIndex", -1);
                    XposedHelpers.setIntField(compKey, "shiftCode", 0);
                    XposedHelpers.setObjectField(compKey, "shiftLabel", null);
                    XposedHelpers.setObjectField(compKey, "keyboard", keyboard);
                    XposedHelpers.setBooleanField(compKey, "functionKey", false);
                    XposedHelpers.setBooleanField(compKey, "pressed", false);
                    XposedHelpers.setBooleanField(compKey, "on", false);
                    XposedHelpers.setBooleanField(compKey, "selected", false);

                    int compX = activeOnRight
                            ? (colW + c * colW)
                            : (colW * 4 + gapPx + c * colW);
                    applyKeyGeometry(compKey, compX, ls.rowY[r], colW, ls.rowH[r], cl, true);

                    String[] flickChars = snap.isNumberKeyboard
                            ? KANA_FLICK[r][c]
                            : NUM_FLICK[r][c];
                    COMPANION_KEYS.put(compKey, new CompanionKeyMeta(
                            commitText, flickChars, snap.isNumberKeyboard && r == 3 && c == 0));

                    Array.set(expandedArr, 20 + idx, compKey);
                    idx++;
                }
            }

            XposedHelpers.setObjectField(kbdView, "mKeys", expandedArr);
        } catch (Throwable t) {
            log("Error expanding View.mKeys to 32: " + t);
        }
    }

    private void restoreMultiListSnapshot(Object keyboard, KeyboardMultiListSnapshot snap, ClassLoader cl) {
        for (ListSnapshot ls : snap.listSnapshots.values()) {
            for (int i = 0; i < ls.originalKeys.size(); i++) {
                Object key = ls.originalKeys.get(i);
                KeyGeom g = ls.originalGeoms.get(i);
                XposedHelpers.setIntField(key, "x", g.x);
                XposedHelpers.setIntField(key, "y", g.y);
                XposedHelpers.setIntField(key, "width", g.width);
                XposedHelpers.setIntField(key, "height", g.height);
                XposedHelpers.setFloatField(key, "width2019", g.width2019);
                XposedHelpers.setFloatField(key, "frameWidth", g.frameWidth);
                XposedHelpers.setIntField(key, "gap", g.gap);
                resetKeyHelp(key, cl, false);
            }
        }
        XposedHelpers.setObjectField(keyboard, "mGridNeighbors", null);
        try {
            XposedHelpers.callMethod(keyboard, "computeNearestNeighbors");
        } catch (Throwable ignored) {
        }
    }

    private void applyKeyGeometry(
            Object key, int x, int y, int width, int height, ClassLoader cl, boolean forceNewHelp) {
        XposedHelpers.setIntField(key, "x", x);
        XposedHelpers.setIntField(key, "y", y);
        XposedHelpers.setIntField(key, "width", width);
        XposedHelpers.setIntField(key, "height", height);
        XposedHelpers.setFloatField(key, "width2019", (float) width);
        XposedHelpers.setFloatField(key, "frameWidth", (float) width);
        XposedHelpers.setIntField(key, "gap", 0);
        resetKeyHelp(key, cl, forceNewHelp);
    }

    private void resetKeyHelp(Object key, ClassLoader cl, boolean forceNew) {
        try {
            Object help = forceNew ? null : XposedHelpers.getObjectField(key, "help");
            if (help == null && cl != null) {
                Class<?> helpCls = XposedHelpers.findClassIfExists(CLS_KEY_DRAW_HELP, cl);
                if (helpCls != null) {
                    help = XposedHelpers.newInstance(helpCls);
                    XposedHelpers.setObjectField(key, "help", help);
                }
            }
            if (help != null) {
                XposedHelpers.setBooleanField(help, "isInit", false);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean handleCompanionKeyTouch(View kbdView, MotionEvent ev) {
        int action = ev.getActionMasked();
        int x = Math.round(ev.getX()) - kbdView.getPaddingLeft();
        int y = Math.round(ev.getY()) - kbdView.getPaddingTop();

        if (action == MotionEvent.ACTION_DOWN) {
            Object hit = findCompanionKeyAt(kbdView, x, y);
            if (hit != null) {
                pressedCompanionKey = hit;
                companionDownX = ev.getX();
                companionDownY = ev.getY();
                lastCompanionFlickDir = 0;
                kbdView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                try {
                    XposedHelpers.callMethod(hit, "onPressed");
                    XposedHelpers.callMethod(kbdView, "invalidateKey", hit);
                } catch (Throwable ignored) {
                    kbdView.invalidate();
                }
                showNativeFlowerGuide(kbdView, hit, 0);
                return true;
            }
            return false;
        }

        Object activeKey = pressedCompanionKey;
        if (activeKey == null) {
            return false;
        }

        if (action == MotionEvent.ACTION_MOVE) {
            float dx = ev.getX() - companionDownX;
            float dy = ev.getY() - companionDownY;
            int dir = computeFlickDirection(dx, dy);
            if (dir != lastCompanionFlickDir) {
                lastCompanionFlickDir = dir;
                showNativeFlowerGuide(kbdView, activeKey, dir);
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            pressedCompanionKey = null;
            lastCompanionFlickDir = -1;
            hideFlickFlower();
            boolean doCommit = action == MotionEvent.ACTION_UP;
            try {
                XposedHelpers.callMethod(activeKey, "onReleased", doCommit);
                XposedHelpers.callMethod(kbdView, "invalidateKey", activeKey);
            } catch (Throwable ignored) {
                kbdView.invalidate();
            }
            if (doCommit) {
                float dx = ev.getX() - companionDownX;
                float dy = ev.getY() - companionDownY;
                int dir = computeFlickDirection(dx, dy);
                dispatchCompanionKey(kbdView, activeKey, dir);
            }
            return true;
        }

        return true;
    }

    private int computeFlickDirection(float dx, float dy) {
        float threshold = 14f * Math.max(1f, cachedDensity);
        if (Math.hypot(dx, dy) < threshold) {
            return 0;
        }
        if (Math.abs(dx) >= Math.abs(dy)) {
            return dx < 0 ? 1 : 3;
        } else {
            return dy < 0 ? 2 : 4;
        }
    }

    private Object findCompanionKeyAt(View kbdView, int x, int y) {
        try {
            Object[] keys = (Object[]) XposedHelpers.callMethod(kbdView, "getKeys");
            if (keys == null) {
                return null;
            }
            for (int i = 20; i < keys.length; i++) {
                Object key = keys[i];
                if (key != null && COMPANION_KEYS.containsKey(key) && isPointInsideKey(key, x, y)) {
                    return key;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private boolean isPointInsideKey(Object key, int x, int y) {
        int kx = XposedHelpers.getIntField(key, "x");
        int ky = XposedHelpers.getIntField(key, "y");
        int kw = XposedHelpers.getIntField(key, "width");
        int kh = XposedHelpers.getIntField(key, "height");
        return x >= kx && x < kx + kw && y >= ky && y < ky + kh;
    }

    private void dispatchCompanionKey(View kbdView, Object key, int flickDir) {
        CompanionKeyMeta meta = COMPANION_KEYS.get(key);
        if (meta == null) {
            return;
        }
        if (meta.isKaomojiSlot) {
            try {
                Object listener = XposedHelpers.callMethod(kbdView, "getOnKeyboardActionListener");
                if (listener != null) {
                    XposedHelpers.callMethod(listener, "onKey", 48, new int[]{48});
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        InputMethodService ims = activeImsRef.get();
        if (ims == null) {
            return;
        }
        String text = (meta.flickChars != null && flickDir >= 0 && flickDir < meta.flickChars.length
                && meta.flickChars[flickDir] != null)
                ? meta.flickChars[flickDir]
                : meta.commitText;
        InputConnection ic = ims.getCurrentInputConnection();
        if (ic != null && text != null && !text.isEmpty()) {
            ic.commitText(text, 1);
        }
    }

    /**
     * Renders Simeji's exact 4-petal green flower flick guide around the pressed key:
     * - When dir == 0 (holding center): shows all valid directional petals (left/up/right/down)
     *   pointing inward toward the pressed key, matching Simeji's native flower guide.
     * - When dir == 1..4 (flicked to a petal): shows ONLY the active petal highlighted.
     * - Keys without flick (e.g. digits 1..9) show no flower at all (matching native Simeji).
     */
    private void showNativeFlowerGuide(View kbdView, Object key, int dir) {
        CompanionKeyMeta meta = COMPANION_KEYS.get(key);
        InputMethodService ims = activeImsRef.get();
        if (meta == null || meta.flickChars == null || ims == null || ims.getWindow() == null) {
            hideFlickFlower();
            return;
        }
        View inputFrameView = ims.getWindow().findViewById(android.R.id.inputArea);
        if (!(inputFrameView instanceof FrameLayout)) {
            return;
        }
        FrameLayout inputFrame = (FrameLayout) inputFrameView;

        FlickFlowerOverlay overlay = inputFrame.findViewWithTag(FLICK_FLOWER_TAG);
        if (overlay == null) {
            overlay = new FlickFlowerOverlay(ims);
            overlay.setTag(FLICK_FLOWER_TAG);
            inputFrame.addView(overlay, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        }

        int[] kbdLoc = new int[2];
        int[] frameLoc = new int[2];
        kbdView.getLocationInWindow(kbdLoc);
        inputFrame.getLocationInWindow(frameLoc);

        int kx = (kbdLoc[0] - frameLoc[0]) + kbdView.getPaddingLeft() + XposedHelpers.getIntField(key, "x");
        int ky = (kbdLoc[1] - frameLoc[1]) + kbdView.getPaddingTop() + XposedHelpers.getIntField(key, "y");
        int kw = XposedHelpers.getIntField(key, "width");
        int kh = XposedHelpers.getIntField(key, "height");

        overlay.update(kx, ky, kw, kh, meta.flickChars, dir);
        overlay.setVisibility(View.VISIBLE);
        overlay.bringToFront();
    }

    private void hideFlickFlower() {
        InputMethodService ims = activeImsRef.get();
        if (ims == null || ims.getWindow() == null) {
            return;
        }
        View inputFrameView = ims.getWindow().findViewById(android.R.id.inputArea);
        if (inputFrameView instanceof FrameLayout) {
            View overlay = inputFrameView.findViewWithTag(FLICK_FLOWER_TAG);
            if (overlay != null) {
                overlay.setVisibility(View.GONE);
            }
        }
    }

    private void applyShellPolish(InputMethodService ims) {
        Dialog dialog = ims.getWindow();
        if (dialog == null || dialog.getWindow() == null) {
            return;
        }
        Window window = dialog.getWindow();
        View inputFrameView = dialog.findViewById(android.R.id.inputArea);
        if (!(inputFrameView instanceof FrameLayout)) {
            return;
        }
        FrameLayout inputFrame = (FrameLayout) inputFrameView;

        View inputArea = getViewField(ims, "mInputArea");
        if (inputArea != null) {
            inputArea.setBackground(null);
            inputArea.setClipToOutline(false);
        }

        View simejiInputView = null;
        for (int i = 0; i < inputFrame.getChildCount(); i++) {
            View child = inputFrame.getChildAt(i);
            if (!FLICK_FLOWER_TAG.equals(child.getTag())) {
                simejiInputView = child;
                break;
            }
        }

        if (simejiInputView != null) {
            if (isDualActive && config.cornerRadiusDp > 0) {
                final int radiusPx = dpToPx(ims, config.cornerRadiusDp);
                simejiInputView.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight() + radiusPx, radiusPx);
                    }
                });
                simejiInputView.setClipToOutline(true);
            } else {
                simejiInputView.setClipToOutline(false);
                simejiInputView.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            }
        }

        if (isDualActive && config.blendNavBar) {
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
    }

    private void reapplyActiveKeyboard() {
        View kbdView = activeKbdViewRef.get();
        Object keyboard = activeKeyboardRef.get();
        if (kbdView == null || keyboard == null) {
            return;
        }
        reposition20KeysOnKeyboard(kbdView.getContext(), keyboard, kbdView.getClass().getClassLoader(), false);
        try {
            XposedHelpers.callMethod(kbdView, "setKeyboard", keyboard);
            XposedHelpers.callMethod(kbdView, "invalidateAllKeys");
        } catch (Throwable t) {
            kbdView.invalidate();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> getKeyListField(Object keyboard, String fieldName) {
        try {
            Object val = XposedHelpers.getObjectField(keyboard, fieldName);
            if (val instanceof List) {
                return (List<Object>) val;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object[][] organizeAs4x5(List<Object> keys) {
        if (keys.size() != 20) {
            return null;
        }
        List<Object> sorted = new ArrayList<>(keys);
        sorted.sort(Comparator
                .comparingInt((Object k) -> XposedHelpers.getIntField(k, "y"))
                .thenComparingInt(k -> XposedHelpers.getIntField(k, "x")));

        Object[][] grid = new Object[4][5];
        for (int r = 0; r < 4; r++) {
            int rowY = XposedHelpers.getIntField(sorted.get(r * 5), "y");
            for (int c = 0; c < 5; c++) {
                Object k = sorted.get(r * 5 + c);
                int ky = XposedHelpers.getIntField(k, "y");
                if (Math.abs(ky - rowY) > 20) {
                    return null;
                }
                grid[r][c] = k;
            }
        }
        return grid;
    }

    private ScreenMetrics getRealScreenMetrics(Context context) {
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
    }

    private int dpToPx(Context context, int dp) {
        if (dp <= 0) {
            return 0;
        }
        float density = context.getResources().getDisplayMetrics().density;
        return Math.round(dp * density);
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

    /**
     * Full-frame non-intercepting overlay that draws Simeji's exact 4-petal green flower flick guide
     * (left/up/right/down pentagon petals pointing inward toward the pressed key).
     */
    private final class FlickFlowerOverlay extends View {
        private final Paint petalPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint activePetalPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        private int kx, ky, kw, kh;
        private String[] flickChars;
        private int activeDir;

        FlickFlowerOverlay(Context context) {
            super(context);
            petalPaint.setColor(Color.parseColor("#8BC34A"));
            petalPaint.setStyle(Paint.Style.FILL);
            activePetalPaint.setColor(Color.parseColor("#7CB342"));
            activePetalPaint.setStyle(Paint.Style.FILL);
            textPaint.setColor(Color.WHITE);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTextSize(dpToPx(context, 18));
        }

        void update(int kx, int ky, int kw, int kh, String[] flickChars, int activeDir) {
            this.kx = kx;
            this.ky = ky;
            this.kw = kw;
            this.kh = kh;
            this.flickChars = flickChars;
            this.activeDir = activeDir;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (flickChars == null || kw <= 0 || kh <= 0) {
                return;
            }
            float r = dpToPx(getContext(), 7);
            float tip = Math.min(kw, kh) * 0.18f;

            // dir: 1=left, 2=up, 3=right, 4=down
            for (int d = 1; d <= 4; d++) {
                if (d >= flickChars.length || flickChars[d] == null || flickChars[d].isEmpty()) {
                    continue;
                }
                if (activeDir != 0 && activeDir != d) {
                    continue;
                }
                Paint p = (activeDir == d) ? activePetalPaint : petalPaint;
                drawPetal(canvas, d, flickChars[d], r, tip, p);
            }
        }

        private void drawPetal(Canvas canvas, int dir, String label, float r, float tip, Paint paint) {
            float left, top, right, bottom;
            float textCx, textCy;
            path.reset();

            if (dir == 1) { // LEFT petal pointing right into key
                left = kx - kw;
                right = kx + tip * 0.5f;
                top = ky;
                bottom = ky + kh;
                float boxR = right - tip;
                path.moveTo(left + r, top);
                path.lineTo(boxR, top);
                path.lineTo(right, (top + bottom) * 0.5f);
                path.lineTo(boxR, bottom);
                path.lineTo(left + r, bottom);
                path.quadTo(left, bottom, left, bottom - r);
                path.lineTo(left, top + r);
                path.quadTo(left, top, left + r, top);
                textCx = (left + boxR) * 0.5f;
                textCy = (top + bottom) * 0.5f;
            } else if (dir == 3) { // RIGHT petal pointing left into key
                left = kx + kw - tip * 0.5f;
                right = kx + kw * 2;
                top = ky;
                bottom = ky + kh;
                float boxL = left + tip;
                path.moveTo(right - r, top);
                path.quadTo(right, top, right, top + r);
                path.lineTo(right, bottom - r);
                path.quadTo(right, bottom, right - r, bottom);
                path.lineTo(boxL, bottom);
                path.lineTo(left, (top + bottom) * 0.5f);
                path.lineTo(boxL, top);
                textCx = (boxL + right) * 0.5f;
                textCy = (top + bottom) * 0.5f;
            } else if (dir == 2) { // TOP petal pointing down into key
                left = kx;
                right = kx + kw;
                top = ky - kh;
                bottom = ky + tip * 0.5f;
                float boxB = bottom - tip;
                path.moveTo(left + r, top);
                path.lineTo(right - r, top);
                path.quadTo(right, top, right, top + r);
                path.lineTo(right, boxB);
                path.lineTo((left + right) * 0.5f, bottom);
                path.lineTo(left, boxB);
                path.lineTo(left, top + r);
                path.quadTo(left, top, left + r, top);
                textCx = (left + right) * 0.5f;
                textCy = (top + boxB) * 0.5f;
            } else { // BOTTOM petal pointing up into key
                left = kx;
                right = kx + kw;
                top = ky + kh - tip * 0.5f;
                bottom = ky + kh * 2;
                float boxT = top + tip;
                path.moveTo((left + right) * 0.5f, top);
                path.lineTo(right, boxT);
                path.lineTo(right, bottom - r);
                path.quadTo(right, bottom, right - r, bottom);
                path.lineTo(left + r, bottom);
                path.quadTo(left, bottom, left, bottom - r);
                path.lineTo(left, boxT);
                textCx = (left + right) * 0.5f;
                textCy = (boxT + bottom) * 0.5f;
            }
            path.close();
            canvas.drawPath(path, paint);

            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float baseline = textCy - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(label, textCx, baseline, textPaint);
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

    private static final class KeyGeom {
        final int x, y, width, height, gap;
        final float width2019, frameWidth;

        KeyGeom(Object key) {
            this.x = XposedHelpers.getIntField(key, "x");
            this.y = XposedHelpers.getIntField(key, "y");
            this.width = XposedHelpers.getIntField(key, "width");
            this.height = XposedHelpers.getIntField(key, "height");
            this.gap = XposedHelpers.getIntField(key, "gap");
            this.width2019 = XposedHelpers.getFloatField(key, "width2019");
            this.frameWidth = XposedHelpers.getFloatField(key, "frameWidth");
        }
    }

    private static final class CompanionKeyMeta {
        final String commitText;
        final String[] flickChars;
        final boolean isKaomojiSlot;

        CompanionKeyMeta(String commitText, String[] flickChars, boolean isKaomojiSlot) {
            this.commitText = commitText;
            this.flickChars = flickChars;
            this.isKaomojiSlot = isKaomojiSlot;
        }
    }

    private static final class ListSnapshot {
        final List<Object> originalKeys;
        final List<KeyGeom> originalGeoms;
        final Object[][] grid4x5;
        final Object[][] center3x4Keys;
        final int[] rowY = new int[4];
        final int[] rowH = new int[4];

        ListSnapshot(List<Object> keys, Object[][] grid4x5) {
            this.originalKeys = new ArrayList<>(keys);
            this.originalGeoms = new ArrayList<>(keys.size());
            for (Object k : keys) {
                this.originalGeoms.add(new KeyGeom(k));
            }
            this.grid4x5 = grid4x5;
            this.center3x4Keys = new Object[4][3];
            for (int r = 0; r < 4; r++) {
                this.rowY[r] = XposedHelpers.getIntField(grid4x5[r][0], "y");
                this.rowH[r] = XposedHelpers.getIntField(grid4x5[r][0], "height");
                for (int c = 0; c < 3; c++) {
                    this.center3x4Keys[r][c] = grid4x5[r][c + 1];
                }
            }
        }
    }

    private static final class KeyboardMultiListSnapshot {
        final Map<String, ListSnapshot> listSnapshots;
        final ListSnapshot primaryListSnap;
        final int totalWidth;
        final boolean isNumberKeyboard;

        private KeyboardMultiListSnapshot(
                Map<String, ListSnapshot> listSnapshots,
                ListSnapshot primaryListSnap,
                int totalWidth,
                boolean isNumberKeyboard) {
            this.listSnapshots = listSnapshots;
            this.primaryListSnap = primaryListSnap;
            this.totalWidth = totalWidth;
            this.isNumberKeyboard = isNumberKeyboard;
        }

        static KeyboardMultiListSnapshot capture(Object keyboard) {
            Map<String, ListSnapshot> map = new LinkedHashMap<>();
            ListSnapshot primary = null;
            for (String field : ALL_LIST_FIELDS) {
                List<Object> list = getKeyListField(keyboard, field);
                if (list != null && list.size() == 20) {
                    Object[][] grid = organizeAs4x5(list);
                    if (grid != null) {
                        ListSnapshot ls = new ListSnapshot(list, grid);
                        map.put(field, ls);
                        if (primary == null || "m2019Keys".equals(field)) {
                            primary = ls;
                        }
                    }
                }
            }
            if (map.isEmpty() || primary == null) {
                return null;
            }
            int totalW = XposedHelpers.getIntField(keyboard, "mTotalWidth");
            boolean isNum = detectNumberKeyboard(primary.grid4x5);
            return new KeyboardMultiListSnapshot(map, primary, totalW, isNum);
        }

        private static boolean detectNumberKeyboard(Object[][] grid) {
            CharSequence l1 = (CharSequence) XposedHelpers.getObjectField(grid[0][1], "label");
            CharSequence l2 = (CharSequence) XposedHelpers.getObjectField(grid[0][2], "label");
            CharSequence l3 = (CharSequence) XposedHelpers.getObjectField(grid[0][3], "label");
            if (l1 != null && l2 != null && l3 != null
                    && "1".equals(l1.toString().trim())
                    && "2".equals(l2.toString().trim())
                    && "3".equals(l3.toString().trim())) {
                return true;
            }
            int[] c1 = (int[]) XposedHelpers.getObjectField(grid[0][1], "codes");
            int[] c2 = (int[]) XposedHelpers.getObjectField(grid[0][2], "codes");
            return c1 != null && c1.length > 0 && c2 != null && c2.length > 0
                    && ((c1[0] == 49 && c2[0] == 50)
                    || (c1[0] == -201 && c2[0] == -202 && l1 != null && "1".equals(l1.toString().trim())));
        }
    }
}
