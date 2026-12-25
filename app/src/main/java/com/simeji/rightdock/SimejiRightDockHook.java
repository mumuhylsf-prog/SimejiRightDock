package com.simeji.rightdock;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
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
 * 100% Native Simeji Component 32-key dual-keyboard hook (v4.0.0):
 *
 * - ZERO custom hand-drawn views, ZERO custom Canvas/Path petals, ZERO raw commitText bypasses.
 * - Key rendering: Simeji's own SimejiKeyboardView.mKeys[0..31] drawn by native onDrawKeys2019,
 *   while Keyboard.mKeys / m2019Keys / m2019NoPaddingKeys stay at EXACTLY 20 keys so Simeji's
 *   internal composing indexing (^_^ -> ゛゜小, 123 -> カナ, ␣ -> 変換) is 100% native.
 * - Flick flower popup: directly invokes Simeji's own com.adamrocker.android.input.simeji.kbd.a
 *   native methods V(Key), c1(a$a[], boolean), d1(a$a, boolean), f1() using Simeji's own
 *   skin-themed a$a Drawables from a.g2.
 * - Key input & sound/haptics/composing: directly invokes Simeji's own d.u(char) and
 *   OnKeyboardActionListener.onPress/onKey/onRelease.
 */
public class SimejiRightDockHook implements IXposedHookLoadPackage {

    private static final String TAG = "[SimejiRightDock] ";

    private static final String CLS_KEY = "jp.baidu.simeji.keyboard.Keyboard$Key";
    private static final String CLS_SIMEJI_KBD = "jp.baidu.simeji.keyboard.SimejiKeyboard";
    private static final String CLS_SIMEJI_KBD_VIEW = "jp.baidu.simeji.keyboard.SimejiKeyboardView";
    private static final String CLS_KEY_DRAW_HELP = "jp.baidu.simeji.keyboard.SimejiKeyboardView$KeyDrawHelp";
    private static final String CLS_FLICK_PETAL = "com.adamrocker.android.input.simeji.kbd.a$a";

    private static final String[] ALL_LIST_FIELDS = {"mKeys", "m2019Keys", "m2019NoPaddingKeys"};

    private static final int COMPANION_CODE_BASE = -90001;

    private static final String[][] NUM_LABELS = {
            {"1", "2", "3"},
            {"4", "5", "6"},
            {"7", "8", "9"},
            {"@", "0", "#"}
    };

    /**
     * Exact native Simeji 123 flick table:
     * - 1..9 are plain single-tap digits (null = no flower).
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
    private static volatile int cachedKanaTextSize = 0;
    private static volatile int cachedNumTextSize = 0;
    private static volatile float cachedCompNumTextSize = 0f;
    private static volatile float cachedCompNumSubTextSize = 0f;
    private static volatile float cachedCompNumTextYOffset = Float.NaN;
    private static volatile boolean preloadedNumTried = false;
    private static volatile Object cachedKanaReplaceTable = null;
    private static volatile Object cachedTemplateRow = null;
    private static volatile int cachedTemplateE2 = 0;
    private static volatile int cachedTemplateF2 = 0;
    private static volatile int cachedKaomojiKeyCode = -214;
    private static volatile Drawable cachedNativeDakutenIcon = null;
    private static volatile CharSequence cachedNativeDakutenLabel = null;
    private static volatile WeakReference<Object> activeCompanionKaomojiKeyRef = new WeakReference<>(null);
    private static volatile Drawable companionKaomojiDefaultIcon = null;
    private static volatile CharSequence companionKaomojiDefaultLabel = null;
    private static final ThreadLocal<Boolean> FORCE_HIRAGANA_MODE = new ThreadLocal<>();

    private static volatile Object pressedCompanionKey = null;
    private static volatile Object activeNativePetals = null; // a$a[]
    private static volatile boolean nativeFlowerShown = false;
    private static volatile float companionDownX = 0f;
    private static volatile float companionDownY = 0f;
    private static volatile int lastCompanionFlickDir = -1;
    private static volatile Runnable pendingFlowerRunnable = null;
    private static volatile WeakReference<View> pendingFlowerViewRef = new WeakReference<>(null);
    private static final ThreadLocal<Boolean> IN_KEYBOARD_DRAW = new ThreadLocal<>();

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

        log("Loaded v4.2.2 (100% native Simeji components) in package: " + lpparam.packageName);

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
                "onUpdateSelection",
                int.class,
                int.class,
                int.class,
                int.class,
                int.class,
                int.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!isDualActive || !isActiveKeyboardNumber()) {
                            return;
                        }
                        View kbdView = activeKbdViewRef.get();
                        if (kbdView != null) {
                            kbdView.post(() -> syncCompanionKaomojiKeyVisual(kbdView, hasActiveComposingText()));
                        }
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

                        reposition20KeysOnKeyboard(kbdView.getContext(), keyboard, cl, true);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        View kbdView = (View) param.thisObject;
                        Object keyboard = param.args[0];
                        if (keyboard == null || !isDualActive) {
                            return;
                        }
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
                        if (handleCompanionKeyTouch(kbdView, ev, cl)) {
                            param.setResult(Boolean.TRUE);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!isDualActive || !isActiveKeyboardNumber()) {
                            return;
                        }
                        MotionEvent ev = (MotionEvent) param.args[0];
                        if (ev != null && ev.getActionMasked() == MotionEvent.ACTION_UP) {
                            View kbdView = (View) param.thisObject;
                            kbdView.post(() -> syncCompanionKaomojiKeyVisual(kbdView, hasActiveComposingText()));
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(
                kbdViewClass,
                "onDraw",
                Canvas.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        IN_KEYBOARD_DRAW.set(Boolean.TRUE);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        IN_KEYBOARD_DRAW.set(Boolean.FALSE);
                    }
                });

        // Suppress the blue key-preview / long-press popup on 1..9 when main keyboard is 123
        Class<?> keyClass = XposedHelpers.findClassIfExists(CLS_KEY, cl);
        try {
            XposedHelpers.findAndHookMethod(
                    kbdViewClass,
                    "showPreview",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (shouldSuppressNumberPreview((View) param.thisObject, (Integer) param.args[0])) {
                                param.setResult(null);
                            }
                        }
                    });
        } catch (Throwable ignored) {
        }
        if (keyClass != null) {
            try {
                XposedHelpers.findAndHookMethod(
                        kbdViewClass,
                        "openPopupIfRequired",
                        keyClass,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (isDigit1To9KeyOnNumberMain(param.args[0])) {
                                    param.setResult(Boolean.FALSE);
                                }
                            }
                        });
            } catch (Throwable ignored) {
            }
            Class<?> kbdDClass = XposedHelpers.findClassIfExists("com.adamrocker.android.input.simeji.kbd.d", cl);
            if (kbdDClass != null) {
                try {
                    XposedHelpers.findAndHookMethod(
                            kbdDClass,
                            "V",
                            keyClass,
                            new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (isDigit1To9KeyOnNumberMain(param.args[0])) {
                                        param.setResult(null);
                                    }
                                }
                            });
                } catch (Throwable ignored) {
                }
            }
        }

        // Hook DefaultSoftKeyboard.isHiraganaMode() so companion ^_^ can invoke Simeji's exact native
        // Kaomoji handler even while the active main keyboard is 123.
        Class<?> defaultSoftKbdCls = XposedHelpers.findClassIfExists(
                "jp.co.omronsoft.openwnn.DefaultSoftKeyboard", cl);
        if (defaultSoftKbdCls != null) {
            try {
                XposedHelpers.findAndHookMethod(
                        defaultSoftKbdCls,
                        "isHiraganaMode",
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (Boolean.TRUE.equals(FORCE_HIRAGANA_MODE.get())) {
                                    param.setResult(Boolean.TRUE);
                                }
                            }
                        });
            } catch (Throwable ignored) {
            }
        }

        // Hook d.setKeyInputStatus(boolean) to sync companion ^_^ <-> ゛゜小 icon/label in real time
        Class<?> kbdDForStatus = XposedHelpers.findClassIfExists("com.adamrocker.android.input.simeji.kbd.d", cl);
        if (kbdDForStatus != null) {
            try {
                XposedHelpers.findAndHookMethod(
                        kbdDForStatus,
                        "setKeyInputStatus",
                        boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (!isDualActive) {
                                    return;
                                }
                                View kbdView = (View) param.thisObject;
                                boolean isInputting = Boolean.TRUE.equals(param.args[0]);
                                if (!isActiveKeyboardNumber() && isInputting) {
                                    captureNativeDakutenVisual(kbdView);
                                } else if (isActiveKeyboardNumber()) {
                                    syncCompanionKaomojiKeyVisual(kbdView, isInputting);
                                }
                            }
                        });
            } catch (Throwable ignored) {
            }
        }

        // Hook SimejiKeyboardView.initKeyHelp to lock companion number textSize across JP <-> EN switches
        if (keyClass != null) {
            try {
                XposedHelpers.findAndHookMethod(
                        kbdViewClass,
                        "initKeyHelp",
                        keyClass,
                        float.class,
                        String.class,
                        boolean.class,
                        boolean.class,
                        boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (!isDualActive) {
                                    return;
                                }
                                Object key = param.args[0];
                                if (key == null || !COMPANION_KEYS.containsKey(key)) {
                                    return;
                                }
                                Object kbd = activeKeyboardRef.get();
                                KeyboardMultiListSnapshot snap = kbd != null ? KEYBOARD_SNAPSHOTS.get(kbd) : null;
                                if (snap == null || snap.isNumberKeyboard) {
                                    return;
                                }
                                try {
                                    Object help = XposedHelpers.getObjectField(key, "help");
                                    if (help == null) {
                                        return;
                                    }
                                    if (snap.isJapaneseKanaKeyboard) {
                                        float ts = XposedHelpers.getFloatField(help, "textSize");
                                        float sts = XposedHelpers.getFloatField(help, "subTextSize");
                                        float ty = XposedHelpers.getFloatField(help, "textY");
                                        int ky = XposedHelpers.getIntField(key, "y");
                                        if (ts > 0f) {
                                            cachedCompNumTextSize = ts;
                                        }
                                        if (sts > 0f) {
                                            cachedCompNumSubTextSize = sts;
                                        }
                                        if (ty > 0f) {
                                            cachedCompNumTextYOffset = ty - ky;
                                        }
                                    } else {
                                        // English mode: lock companion number font size & vertical baseline to exact Japanese-mode values
                                        if (cachedCompNumTextSize > 0f) {
                                            XposedHelpers.setFloatField(help, "textSize", cachedCompNumTextSize);
                                        }
                                        if (cachedCompNumSubTextSize > 0f) {
                                            XposedHelpers.setFloatField(help, "subTextSize", cachedCompNumSubTextSize);
                                        }
                                        if (!Float.isNaN(cachedCompNumTextYOffset)) {
                                            int ky = XposedHelpers.getIntField(key, "y");
                                            XposedHelpers.setFloatField(help, "textY", ky + cachedCompNumTextYOffset);
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });
            } catch (Throwable ignored) {
            }
        }

        log("Hooked SimejiKeyboardView (v4.2.2: 100% native Simeji flick & input).");
    }

    private void hookPaintTextSize() {
        XposedHelpers.findAndHookMethod(
                Paint.class,
                "setTextSize",
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        // Only scale text during SimejiKeyboardView.onDraw so native flick flowers,
                        // candidate bar, and toolbar keep their 100% native Simeji font size!
                        if (!isDualActive || !Boolean.TRUE.equals(IN_KEYBOARD_DRAW.get())) {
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
                try {
                    int ts = XposedHelpers.getIntField(numKbd, "mTextSize");
                    if (ts > 0) {
                        cachedNumTextSize = ts;
                    }
                } catch (Throwable ignored) {
                }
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
                try {
                    int ts = XposedHelpers.getIntField(keyboard, "mTextSize");
                    if (ts > 0) {
                        cachedNumTextSize = ts;
                    }
                } catch (Throwable ignored) {
                }
            } else {
                // Only cache Japanese Hiragana 12-key (Row 0 Col 1 == "あ") so 123 mode
                // never accidentally displays English 9-key as its companion.
                if (snap.isJapaneseKanaKeyboard) {
                    cachedKanaCenterKeys = snap.primaryListSnap.center3x4Keys;
                    try {
                        int ts = XposedHelpers.getIntField(keyboard, "mTextSize");
                        if (ts > 0) {
                            cachedKanaTextSize = ts;
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        Object kaomojiKey = cachedKanaCenterKeys[3][0];
                        if (kaomojiKey != null) {
                            int[] kcodes = (int[]) XposedHelpers.getObjectField(kaomojiKey, "codes");
                            if (kcodes != null && kcodes.length > 0) {
                                cachedKaomojiKeyCode = kcodes[0];
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    cacheKanaReplaceTableFromActiveView();
                }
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

            List<Object> liveList = new ArrayList<>(20);
            for (int i = 0; i < 20; i++) {
                Object k = Array.get(rawArr, i);
                Array.set(expandedArr, i, k);
                if (k != null) {
                    liveList.add(k);
                }
            }

            ListSnapshot ls = snap.primaryListSnap;
            Object[][] liveGrid = organizeAs4x5(liveList);
            Object[][] refGrid = (liveGrid != null) ? liveGrid : ls.grid4x5;
            int standardCenterBackIndex = 0;
            try {
                Object midCenter = refGrid[1][2];
                if (midCenter != null) {
                    standardCenterBackIndex = XposedHelpers.getIntField(midCenter, "backIndex");
                }
            } catch (Throwable ignored) {
            }
            int idx = 0;
            for (int r = 0; r < 4; r++) {
                for (int c = 0; c < 3; c++) {
                    int syntheticCode = COMPANION_CODE_BASE - idx;
                    Object template = refGrid[r][c + 1];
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
                    XposedHelpers.setIntField(compKey, "backIndex", standardCenterBackIndex);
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
                    applyKeyGeometryFromTemplate(compKey, template, compX, ls.rowY[r], colW, ls.rowH[r], cl, true);

                    // Normalize companion font size so numbers stay identical across JP <-> EN switches
                    // and companion Kana matches native Kana text size even while 123 is active.
                    try {
                        int activeTextSize = XposedHelpers.getIntField(keyboard, "mTextSize");
                        int targetTextSize = snap.isNumberKeyboard ? cachedKanaTextSize : cachedNumTextSize;
                        if (activeTextSize > 0 && targetTextSize > 0 && activeTextSize != targetTextSize) {
                            float origScale = XposedHelpers.getFloatField(compKey, "keyLabelScale");
                            if (origScale <= 0f) {
                                origScale = 1.0f;
                            }
                            XposedHelpers.setFloatField(compKey, "keyLabelScale",
                                    origScale * ((float) targetTextSize / (float) activeTextSize));
                        }
                    } catch (Throwable ignored) {
                    }

                    String[] flickChars = snap.isNumberKeyboard
                            ? KANA_FLICK[r][c]
                            : NUM_FLICK[r][c];
                    boolean isKaomojiSlot = snap.isNumberKeyboard && r == 3 && c == 0;
                    COMPANION_KEYS.put(compKey, new CompanionKeyMeta(
                            commitText, flickChars, isKaomojiSlot));
                    if (isKaomojiSlot) {
                        activeCompanionKaomojiKeyRef = new WeakReference<>(compKey);
                        companionKaomojiDefaultIcon = (Drawable) XposedHelpers.getObjectField(compKey, "icon");
                        companionKaomojiDefaultLabel = (CharSequence) XposedHelpers.getObjectField(compKey, "label");
                    }

                    Array.set(expandedArr, 20 + idx, compKey);
                    idx++;
                }
            }

            XposedHelpers.setObjectField(kbdView, "mKeys", expandedArr);
            if (snap.isNumberKeyboard) {
                syncCompanionKaomojiKeyVisual(kbdView, hasActiveComposingText());
            } else {
                activeCompanionKaomojiKeyRef.clear();
            }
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

    /**
     * Applies exact pixel geometry to a companion key by syncing frameHeight, height, y, and edgeFlags
     * from the active keyboard's same-row template key so left & right 3x4 pads match to 0px.
     */
    private void applyKeyGeometryFromTemplate(
            Object key, Object template, int x, int y, int width, int height, ClassLoader cl, boolean forceNewHelp) {
        int finalY = y;
        int finalH = height;
        float finalFrameH = (float) height;
        int finalEdgeFlags = 0;
        if (template != null) {
            try {
                finalY = XposedHelpers.getIntField(template, "y");
                finalH = XposedHelpers.getIntField(template, "height");
                finalFrameH = XposedHelpers.getFloatField(template, "frameHeight");
                // Keep only vertical edge flags (EDGE_TOP=4, EDGE_BOTTOM=8); clear horizontal edges
                finalEdgeFlags = XposedHelpers.getIntField(template, "edgeFlags") & (4 | 8);
            } catch (Throwable ignored) {
            }
        }
        XposedHelpers.setIntField(key, "x", x);
        XposedHelpers.setIntField(key, "y", finalY);
        XposedHelpers.setIntField(key, "width", width);
        XposedHelpers.setIntField(key, "height", finalH);
        XposedHelpers.setFloatField(key, "width2019", (float) width);
        XposedHelpers.setFloatField(key, "frameWidth", (float) width);
        try {
            XposedHelpers.setFloatField(key, "frameHeight", finalFrameH);
            XposedHelpers.setIntField(key, "edgeFlags", finalEdgeFlags);
        } catch (Throwable ignored) {
        }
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

    private boolean handleCompanionKeyTouch(View kbdView, MotionEvent ev, ClassLoader cl) {
        int action = ev.getActionMasked();
        int x = Math.round(ev.getX()) - kbdView.getPaddingLeft();
        int y = Math.round(ev.getY()) - kbdView.getPaddingTop();

        if (action == MotionEvent.ACTION_DOWN) {
            Object hit = findCompanionKeyAt(kbdView, x, y);
            if (hit != null) {
                cancelPendingFlower();
                dismissNativeSimejiFlower(kbdView, false);
                pressedCompanionKey = hit;
                nativeFlowerShown = false;
                companionDownX = ev.getX();
                companionDownY = ev.getY();
                lastCompanionFlickDir = 0;

                // Trigger Simeji's own native key press highlight & sound/haptic
                try {
                    XposedHelpers.callMethod(hit, "onPressed");
                    XposedHelpers.callMethod(kbdView, "invalidateKey", hit);
                    Object listener = XposedHelpers.callMethod(kbdView, "getOnKeyboardActionListener");
                    if (listener != null) {
                        XposedHelpers.callMethod(listener, "onPress", 0);
                    }
                } catch (Throwable ignored) {
                    kbdView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    kbdView.invalidate();
                }

                // Match native Simeji: quick tap shows NO flower; show native flower only after
                // holding >= 170ms or dragging >= 14dp.
                final Object targetKey = hit;
                Runnable showTask = () -> {
                    if (pressedCompanionKey == targetKey && !nativeFlowerShown) {
                        showNativeSimejiFlower(kbdView, targetKey, cl, 0);
                    }
                };
                pendingFlowerRunnable = showTask;
                pendingFlowerViewRef = new WeakReference<>(kbdView);
                kbdView.postDelayed(showTask, 170);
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
            if (dir != 0 && !nativeFlowerShown) {
                cancelPendingFlower();
                showNativeSimejiFlower(kbdView, activeKey, cl, dir);
                lastCompanionFlickDir = dir;
            } else if (nativeFlowerShown && dir != lastCompanionFlickDir) {
                lastCompanionFlickDir = dir;
                updateNativeSimejiFlowerDirection(kbdView, dir);
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            cancelPendingFlower();
            int finalDir = lastCompanionFlickDir;
            pressedCompanionKey = null;
            lastCompanionFlickDir = -1;
            if (nativeFlowerShown) {
                boolean playDismissAnim = (action == MotionEvent.ACTION_UP && finalDir > 0);
                dismissNativeSimejiFlower(kbdView, playDismissAnim);
            }

            boolean doCommit = action == MotionEvent.ACTION_UP;
            try {
                XposedHelpers.callMethod(activeKey, "onReleased", doCommit);
                XposedHelpers.callMethod(kbdView, "invalidateKey", activeKey);
                Object listener = XposedHelpers.callMethod(kbdView, "getOnKeyboardActionListener");
                if (listener != null) {
                    XposedHelpers.callMethod(listener, "onRelease", 0);
                }
            } catch (Throwable ignored) {
                kbdView.invalidate();
            }
            if (doCommit) {
                float dx = ev.getX() - companionDownX;
                float dy = ev.getY() - companionDownY;
                int dir = computeFlickDirection(dx, dy);
                dispatchCompanionViaNativeSimeji(kbdView, activeKey, dir);
            }
            return true;
        }

        return true;
    }

    private void cancelPendingFlower() {
        Runnable r = pendingFlowerRunnable;
        pendingFlowerRunnable = null;
        View v = pendingFlowerViewRef.get();
        if (r != null && v != null) {
            v.removeCallbacks(r);
        }
    }

    private void showNativeSimejiFlower(View kbdView, Object key, ClassLoader cl, int initialDir) {
        activeNativePetals = null;
        CompanionKeyMeta meta = COMPANION_KEYS.get(key);
        if (meta == null || meta.flickChars == null) {
            return;
        }
        try {
            Object petalsArr = buildNativePetalsFromSkin(kbdView, key, meta.flickChars, cl);
            if (petalsArr == null) {
                return;
            }
            activeNativePetals = petalsArr;
            nativeFlowerShown = true;
            XposedHelpers.callMethod(kbdView, "V", key);
            if (initialDir > 0 && initialDir < Array.getLength(petalsArr)) {
                Object petal = Array.get(petalsArr, initialDir);
                if (petal != null) {
                    XposedHelpers.callMethod(kbdView, "d1", petal, true);
                    return;
                }
            }
            XposedHelpers.callMethod(kbdView, "c1", petalsArr, true);
        } catch (Throwable t) {
            nativeFlowerShown = false;
            log("Native flower show failed: " + t);
        }
    }

    private void updateNativeSimejiFlowerDirection(View kbdView, int dir) {
        Object petalsArr = activeNativePetals;
        if (petalsArr == null) {
            return;
        }
        try {
            if (dir == 0) {
                XposedHelpers.callMethod(kbdView, "c1", petalsArr, true);
            } else if (dir >= 1 && dir < Array.getLength(petalsArr)) {
                Object petal = Array.get(petalsArr, dir);
                if (petal != null) {
                    XposedHelpers.callMethod(kbdView, "d1", petal, true);
                }
            }
        } catch (Throwable t) {
            log("Native flower dir update failed: " + t);
        }
    }

    /**
     * Dismisses Simeji's native flower popup.
     * - When animated=true (single flick petal active on ACTION_UP), calls W0(true) ONLY so
     *   KeyPreviewChoreographer.dismissCurrentFlick() plays Simeji's native fade/shrink animation.
     * - When animated=false (all 5 petals open or cancel), calls V0() to hide all petals cleanly.
     */
    private void dismissNativeSimejiFlower(View kbdView, boolean animated) {
        activeNativePetals = null;
        nativeFlowerShown = false;
        if (animated) {
            try {
                XposedHelpers.callMethod(kbdView, "W0", true);
                return;
            } catch (Throwable ignored) {
            }
        }
        try {
            XposedHelpers.callMethod(kbdView, "V0");
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.callMethod(kbdView, "W0", true);
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.callMethod(kbdView, "removePreview");
        } catch (Throwable ignored) {
        }
    }

    /**
     * Builds a native a$a[5] array by cloning Simeji's own skin-themed a$a Drawables from kbdView.g2,
     * rigidly translating each petal's (a, b) coordinates using FlickKeyboardView.B1()'s exact formula:
     *   tmpl[1].a = refCx - a.e2
     *   tmpl[1].b = refCy - a.f2 / 2
     * Works identically in 123, Kana, and English modes with zero pixel error.
     */
    private Object buildNativePetalsFromSkin(View kbdView, Object compKey, String[] flickChars, ClassLoader cl) {
        try {
            Object templateRow = findTemplatePetalRow(kbdView);
            int e2 = 0;
            int f2 = 0;
            if (templateRow != null) {
                try {
                    e2 = XposedHelpers.getIntField(kbdView, "e2");
                    f2 = XposedHelpers.getIntField(kbdView, "f2");
                    cachedTemplateRow = templateRow;
                    cachedTemplateE2 = e2;
                    cachedTemplateF2 = f2;
                } catch (Throwable ignored) {
                }
            } else if (cachedTemplateRow != null) {
                templateRow = cachedTemplateRow;
                e2 = cachedTemplateE2;
                f2 = cachedTemplateF2;
            }
            if (templateRow == null) {
                log("buildNativePetalsFromSkin: no templateRow in g2");
                return null;
            }
            int deltaX = 0;
            int deltaY = 0;
            try {
                Object tmplLeft = Array.getLength(templateRow) > 1 ? Array.get(templateRow, 1) : null;
                if (tmplLeft != null) {
                    int refCx = XposedHelpers.getIntField(tmplLeft, "a") + e2;
                    int refCy = XposedHelpers.getIntField(tmplLeft, "b") + f2 / 2;
                    int compCx = XposedHelpers.getIntField(compKey, "x")
                            + XposedHelpers.getIntField(compKey, "width") / 2;
                    int compCy = XposedHelpers.getIntField(compKey, "y")
                            + XposedHelpers.getIntField(compKey, "height") / 2;
                    deltaX = compCx - refCx;
                    deltaY = compCy - refCy;
                }
            } catch (Throwable t) {
                log("petal delta calc error: " + t);
            }

            Class<?> petalCls = XposedHelpers.findClass(CLS_FLICK_PETAL, cl);
            Constructor<?> ctor = petalCls.getDeclaredConstructor(
                    int.class, int.class, int.class, Drawable.class, String.class, boolean.class);
            ctor.setAccessible(true);

            int count = Math.min(5, Array.getLength(templateRow));
            Object result = Array.newInstance(petalCls, count);

            for (int i = 0; i < count; i++) {
                String ch = (i < flickChars.length) ? flickChars[i] : null;
                Object tmpl = Array.get(templateRow, i);
                if (ch == null || ch.isEmpty() || tmpl == null) {
                    Array.set(result, i, null);
                    continue;
                }
                int fa = XposedHelpers.getIntField(tmpl, "a") + deltaX;
                int fb = XposedHelpers.getIntField(tmpl, "b") + deltaY;
                int fc = XposedHelpers.getIntField(tmpl, "c");
                Drawable fi = (Drawable) XposedHelpers.getObjectField(tmpl, "i");
                boolean fg = XposedHelpers.getBooleanField(tmpl, "g");

                Object petal = ctor.newInstance(fa, fb, fc, fi, ch, fg);
                XposedHelpers.setCharField(petal, "d", ch.charAt(0));
                XposedHelpers.setObjectField(petal, "e", ch);
                XposedHelpers.setIntField(petal, "f", XposedHelpers.getIntField(tmpl, "f"));
                XposedHelpers.setBooleanField(petal, "h", XposedHelpers.getBooleanField(tmpl, "h"));
                Array.set(result, i, petal);
            }
            return result;
        } catch (Throwable t) {
            log("buildNativePetalsFromSkin error: " + t);
            return null;
        }
    }

    private Object findTemplatePetalRow(View kbdView) {
        try {
            Object g2 = XposedHelpers.getObjectField(kbdView, "g2");
            if (g2 == null || !g2.getClass().isArray()) {
                return null;
            }
            int rows = Array.getLength(g2);
            // First pass: prefer a row with all 5 petals non-null
            for (int r = 0; r < rows; r++) {
                Object row = Array.get(g2, r);
                if (isFullFivePetalRow(row)) {
                    return row;
                }
            }
            // Second pass: any row with >=4 entries and a non-null left petal (index 1)
            for (int r = 0; r < rows; r++) {
                Object row = Array.get(g2, r);
                if (row != null && row.getClass().isArray() && Array.getLength(row) >= 4
                        && Array.get(row, 1) != null) {
                    return row;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isFullFivePetalRow(Object row) {
        if (row == null || !row.getClass().isArray() || Array.getLength(row) < 5) {
            return false;
        }
        for (int k = 0; k < 5; k++) {
            if (Array.get(row, k) == null) {
                return false;
            }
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

    /**
     * Dispatches companion key input directly through Simeji's own native input pipeline:
     *   - Kaomoji / ゛゜小 slot (when main keyboard is 123): NEVER send raw keyCode 48 (which types '0'
     *     in 123 mode!). Instead dispatch OpenWnnEvent.REPLACE_CHAR with Simeji's native Hiragana
     *     dakuten/handakuten/small-kana table; if not composing (returns false), open Simeji's native
     *     Symbol/Kaomoji mode via OpenWnnEvent.CHANGE_MODE.
     *   - Single char: d.u(char) + immediate OpenWnnEvent.UPDATE_CANDIDATE so prediction updates with
     *     zero delay even when the active main keyboard is 123.
     */
    private void dispatchCompanionViaNativeSimeji(View kbdView, Object key, int flickDir) {
        CompanionKeyMeta meta = COMPANION_KEYS.get(key);
        if (meta == null) {
            return;
        }
        ClassLoader cl = kbdView.getClass().getClassLoader();
        if (meta.isKaomojiSlot) {
            if (dispatchNativeDakutenOrKaomoji(kbdView, cl)) {
                return;
            }
            return;
        }
        String text = (meta.flickChars != null && flickDir >= 0 && flickDir < meta.flickChars.length
                && meta.flickChars[flickDir] != null)
                ? meta.flickChars[flickDir]
                : meta.commitText;
        if (text == null || text.isEmpty()) {
            return;
        }

        // First try Simeji's own d.u(char) so Kana enters native composing/candidates cleanly
        if (text.length() == 1) {
            char ch = text.charAt(0);
            try {
                // If typing Hiragana from the companion Kana pad while main keyboard is 123,
                // ensure OpenWnnJAJP's converter is in 12-key Hiragana mode so prediction is instant!
                if (isHiraganaChar(ch)) {
                    ensureHiraganaConverterMode(cl);
                }
                XposedHelpers.callMethod(kbdView, "u", ch);
                triggerImmediateCandidateUpdate(cl);
                if (isActiveKeyboardNumber()) {
                    syncCompanionKaomojiKeyVisual(kbdView, hasActiveComposingText());
                }
                return;
            } catch (Throwable ignored) {
            }
        }
        // Next try Simeji's OnKeyboardActionListener.onText(CharSequence)
        try {
            Object listener = XposedHelpers.callMethod(kbdView, "getOnKeyboardActionListener");
            if (listener != null) {
                XposedHelpers.callMethod(listener, "onText", text);
                triggerImmediateCandidateUpdate(cl);
                return;
            }
        } catch (Throwable ignored) {
        }
        // Final fallback
        InputMethodService ims = activeImsRef.get();
        if (ims != null) {
            InputConnection ic = ims.getCurrentInputConnection();
            if (ic != null) {
                ic.commitText(text, 1);
            }
        }
    }

    private void cacheKanaReplaceTableFromActiveView() {
        try {
            View kbdView = activeKbdViewRef.get();
            if (kbdView == null) {
                return;
            }
            Object listener = XposedHelpers.callMethod(kbdView, "getOnKeyboardActionListener");
            if (listener != null) {
                Object table = XposedHelpers.callMethod(listener, "getReplaceTable");
                if (table instanceof Map && !((Map<?, ?>) table).isEmpty()) {
                    cachedKanaReplaceTable = table;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isHiraganaChar(char ch) {
        return (ch >= '\u3041' && ch <= '\u3096') || ch == 'ー' || ch == '、' || ch == '。';
    }

    private boolean isActiveKeyboardNumber() {
        Object kbd = activeKeyboardRef.get();
        if (kbd == null) {
            return false;
        }
        KeyboardMultiListSnapshot snap = KEYBOARD_SNAPSHOTS.get(kbd);
        return snap != null && snap.isNumberKeyboard;
    }

    private boolean isDigit1To9KeyOnNumberMain(Object key) {
        if (!isDualActive || key == null || !isActiveKeyboardNumber()) {
            return false;
        }
        try {
            int[] codes = (int[]) XposedHelpers.getObjectField(key, "codes");
            if (codes != null && codes.length > 0) {
                int code = codes[0];
                return code >= '1' && code <= '9';
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean shouldSuppressNumberPreview(View kbdView, int keyIndex) {
        if (!isDualActive || !isActiveKeyboardNumber() || keyIndex < 0) {
            return false;
        }
        try {
            Object[] keys = (Object[]) XposedHelpers.callMethod(kbdView, "getKeys");
            if (keys != null && keyIndex < keys.length) {
                return isDigit1To9KeyOnNumberMain(keys[keyIndex]);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void ensureHiraganaConverterMode(ClassLoader cl) {
        InputMethodService ims = activeImsRef.get();
        if (ims == null) {
            return;
        }
        try {
            XposedHelpers.setBooleanField(ims, "mDirectInputMode", false);
        } catch (Throwable ignored) {
        }
        try {
            Class<?> openWnnJajpCls = XposedHelpers.findClass("jp.co.omronsoft.openwnn.OpenWnnJAJP", cl);
            Method changeMode = openWnnJajpCls.getDeclaredMethod("changeEngineMode", int.class);
            changeMode.setAccessible(true);
            // 0 = ENGINE_MODE_DEFAULT -> restores mConverterJAJP + Hiragana composing/prediction
            changeMode.invoke(ims, 0);
        } catch (Throwable t) {
            log("OpenWnnJAJP.changeEngineMode(0) error: " + t);
        }
        try {
            Object jajpConverter = XposedHelpers.getObjectField(ims, "mConverterJAJP");
            if (jajpConverter != null) {
                XposedHelpers.setObjectField(ims, "mConverter", jajpConverter);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean hasActiveComposingText() {
        InputMethodService ims = activeImsRef.get();
        if (ims == null) {
            return false;
        }
        try {
            Object composingText = XposedHelpers.getObjectField(ims, "mComposingText");
            if (composingText != null) {
                int s0 = (Integer) XposedHelpers.callMethod(composingText, "size", 0);
                int s1 = (Integer) XposedHelpers.callMethod(composingText, "size", 1);
                return s0 > 0 || s1 > 0;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void captureNativeDakutenVisual(View kbdView) {
        try {
            Object kbd = activeKeyboardRef.get();
            if (kbd == null) {
                return;
            }
            KeyboardMultiListSnapshot snap = KEYBOARD_SNAPSHOTS.get(kbd);
            if (snap == null || !snap.isJapaneseKanaKeyboard) {
                return;
            }
            Object nativeKey = snap.primaryListSnap.center3x4Keys[3][0];
            if (nativeKey == null) {
                return;
            }
            Drawable icon = (Drawable) XposedHelpers.getObjectField(nativeKey, "icon");
            CharSequence label = (CharSequence) XposedHelpers.getObjectField(nativeKey, "label");
            if (icon != null || (label != null && label.length() > 0)) {
                cachedNativeDakutenIcon = icon;
                cachedNativeDakutenLabel = label;
            }
        } catch (Throwable ignored) {
        }
    }

    private void syncCompanionKaomojiKeyVisual(View kbdView, boolean isComposing) {
        Object compKey = activeCompanionKaomojiKeyRef.get();
        if (compKey == null || kbdView == null) {
            return;
        }
        try {
            if (isComposing) {
                Drawable dakutenIcon = cachedNativeDakutenIcon;
                CharSequence dakutenLabel = cachedNativeDakutenLabel;
                if (dakutenIcon == null && (dakutenLabel == null || dakutenLabel.length() == 0)) {
                    Context ctx = kbdView.getContext();
                    int resId = ctx.getResources().getIdentifier(
                            "key_12key_dakuten_new", "drawable", ctx.getPackageName());
                    if (resId != 0) {
                        dakutenIcon = ctx.getResources().getDrawable(resId, ctx.getTheme());
                        cachedNativeDakutenIcon = dakutenIcon;
                    } else {
                        dakutenLabel = "゛゜小";
                    }
                }
                XposedHelpers.setObjectField(compKey, "icon", dakutenIcon);
                XposedHelpers.setObjectField(compKey, "label", dakutenIcon != null ? null : dakutenLabel);
            } else {
                XposedHelpers.setObjectField(compKey, "icon", companionKaomojiDefaultIcon);
                XposedHelpers.setObjectField(compKey, "label", companionKaomojiDefaultLabel);
            }
            resetKeyHelp(compKey, kbdView.getClass().getClassLoader(), false);
            XposedHelpers.callMethod(kbdView, "invalidateKey", compKey);
        } catch (Throwable ignored) {
            kbdView.invalidate();
        }
    }

    private boolean dispatchNativeDakutenOrKaomoji(View kbdView, ClassLoader cl) {
        try {
            InputMethodService ims = activeImsRef.get();
            Class<?> eventCls = XposedHelpers.findClassIfExists("jp.co.omronsoft.openwnn.OpenWnnEvent", cl);
            if (ims == null || eventCls == null) {
                log("dispatchNativeDakutenOrKaomoji: ims or OpenWnnEvent is null");
                return false;
            }

            // Check whether OpenWnnSimeji (activeImsRef) currently has composing text in LAYER0 or LAYER1
            int size0 = 0;
            int size1 = 0;
            try {
                Object composingText = XposedHelpers.getObjectField(ims, "mComposingText");
                if (composingText != null) {
                    size0 = (Integer) XposedHelpers.callMethod(composingText, "size", 0);
                    size1 = (Integer) XposedHelpers.callMethod(composingText, "size", 1);
                }
            } catch (Throwable t) {
                log("mComposingText inspect on IMS error: " + t);
            }

            boolean hasComposing = (size0 > 0 || size1 > 0);
            if (hasComposing) {
                ensureHiraganaConverterMode(cl);
                Object table = cachedKanaReplaceTable;
                if (table == null) {
                    table = buildDefaultHiraganaReplaceTable();
                }
                int replaceCode = XposedHelpers.getStaticIntField(eventCls, "REPLACE_CHAR");
                Object replaceEvent = XposedHelpers.newInstance(eventCls, replaceCode, table);
                Object handled = XposedHelpers.callMethod(ims, "onEvent", replaceEvent);
                triggerImmediateCandidateUpdate(cl);
                syncCompanionKaomojiKeyVisual(kbdView, hasActiveComposingText());
                log("dakuten REPLACE_CHAR size0=" + size0 + " size1=" + size1 + " handled=" + handled);
                return true;
            }

            // Not composing -> invoke Simeji's exact native Kaomoji key handler with Hiragana mode forced
            Object listener = XposedHelpers.callMethod(kbdView, "getOnKeyboardActionListener");
            if (listener != null) {
                int code = cachedKaomojiKeyCode;
                FORCE_HIRAGANA_MODE.set(Boolean.TRUE);
                try {
                    XposedHelpers.callMethod(listener, "onKey", code, new int[]{code});
                } finally {
                    FORCE_HIRAGANA_MODE.set(Boolean.FALSE);
                }
                log("kaomoji native onKey code=" + code);
                return true;
            }
            return false;
        } catch (Throwable t) {
            log("dispatchNativeDakutenOrKaomoji error: " + t);
            return false;
        }
    }

    private void triggerImmediateCandidateUpdate(ClassLoader cl) {
        try {
            InputMethodService ims = activeImsRef.get();
            Class<?> eventCls = XposedHelpers.findClassIfExists("jp.co.omronsoft.openwnn.OpenWnnEvent", cl);
            if (ims == null) {
                return;
            }
            try {
                XposedHelpers.callMethod(ims, "updatePrediction");
            } catch (Throwable ignored) {
            }
            if (eventCls != null) {
                int updateCode = XposedHelpers.getStaticIntField(eventCls, "UPDATE_CANDIDATE");
                Object updateEvent = XposedHelpers.newInstance(eventCls, updateCode);
                XposedHelpers.callMethod(ims, "onEvent", updateEvent);
            }
        } catch (Throwable ignored) {
        }
    }

    private static java.util.HashMap<String, String> buildDefaultHiraganaReplaceTable() {
        java.util.HashMap<String, String> m = new java.util.HashMap<>();
        String[][] cycles = {
                {"あ", "ぁ"}, {"い", "ぃ"}, {"う", "ぅ", "ゔ"}, {"え", "ぇ"}, {"お", "ぉ"},
                {"か", "が"}, {"き", "ぎ"}, {"く", "ぐ"}, {"け", "げ"}, {"こ", "ご"},
                {"さ", "ざ"}, {"し", "じ"}, {"す", "ず"}, {"せ", "ぜ"}, {"そ", "ぞ"},
                {"た", "だ"}, {"ち", "ぢ"}, {"つ", "っ", "づ"}, {"て", "で"}, {"と", "ど"},
                {"は", "ば", "ぱ"}, {"ひ", "び", "ぴ"}, {"ふ", "ぶ", "ぷ"}, {"へ", "べ", "ぺ"}, {"ほ", "ぼ", "ぽ"},
                {"や", "ゃ"}, {"ゆ", "ゅ"}, {"よ", "ょ"}, {"わ", "ゎ"}
        };
        for (String[] cycle : cycles) {
            for (int i = 0; i < cycle.length; i++) {
                m.put(cycle[i], cycle[(i + 1) % cycle.length]);
            }
        }
        return m;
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

        View simejiInputView = inputFrame.getChildCount() > 0 ? inputFrame.getChildAt(0) : null;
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
        final boolean isJapaneseKanaKeyboard;

        private KeyboardMultiListSnapshot(
                Map<String, ListSnapshot> listSnapshots,
                ListSnapshot primaryListSnap,
                int totalWidth,
                boolean isNumberKeyboard,
                boolean isJapaneseKanaKeyboard) {
            this.listSnapshots = listSnapshots;
            this.primaryListSnap = primaryListSnap;
            this.totalWidth = totalWidth;
            this.isNumberKeyboard = isNumberKeyboard;
            this.isJapaneseKanaKeyboard = isJapaneseKanaKeyboard;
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
            boolean isJaKana = detectJapaneseKanaKeyboard(primary.grid4x5);
            return new KeyboardMultiListSnapshot(map, primary, totalW, isNum, isJaKana);
        }

        private static boolean detectJapaneseKanaKeyboard(Object[][] grid) {
            CharSequence l1 = (CharSequence) XposedHelpers.getObjectField(grid[0][1], "label");
            CharSequence l2 = (CharSequence) XposedHelpers.getObjectField(grid[0][2], "label");
            return l1 != null && "あ".equals(l1.toString().trim())
                    && l2 != null && "か".equals(l2.toString().trim());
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
