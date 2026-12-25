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
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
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
 * Native Simeji Keyboard/Key 8-column dual-keyboard hook (v2.0.3):
 *
 * - Keeps each internal key list's (mKeys / m2019Keys / m2019NoPaddingKeys) original 20 Key
 *   object references intact at indices 0..19 so Simeji's dynamic composing keys
 *   (^_^ -> ゛゜小, 123 -> カナ, ␣ -> 変換) stay 100% attached and functional.
 * - Uses synthetic private codes (-90001..-90012) on companion keys so '0' never collides with
 *   Simeji's Hiragana keycode 48 (^_^).
 * - Removes the floating ⇄ overlay button (controlled via SettingsActivity instead).
 */
public class SimejiRightDockHook implements IXposedHookLoadPackage {

    private static final String TAG = "[SimejiRightDock] ";

    private static final String CLS_KEYBOARD = "jp.baidu.simeji.keyboard.Keyboard";
    private static final String CLS_KEY = "jp.baidu.simeji.keyboard.Keyboard$Key";
    private static final String CLS_SIMEJI_KBD = "jp.baidu.simeji.keyboard.SimejiKeyboard";
    private static final String CLS_SIMEJI_KBD_VIEW = "jp.baidu.simeji.keyboard.SimejiKeyboardView";
    private static final String CLS_KBD_VIEW_D = "com.adamrocker.android.input.simeji.kbd.d";
    private static final String CLS_KEY_DRAW_HELP = "jp.baidu.simeji.keyboard.SimejiKeyboardView$KeyDrawHelp";
    /** Fixed 72dp pet/recommend container above toolbar in res/layout/input_main_layout.xml */
    private static final int ID_UPPER_PET_BAR = 0x7f0a09d5;
    /** Main toolbar/candidate RelativeLayout in res/layout/input_main_layout.xml */
    private static final int ID_TOOLBAR_CONTAINER = 0x7f0a0767;
    private static final String FLICK_BUBBLE_TAG = "SIMEJI_COMPANION_FLICK_BUBBLE";

    private static final String[] KEY_LIST_FIELDS = {"mKeys", "m2019Keys", "m2019NoPaddingKeys"};

    private static final int COMPANION_CODE_BASE = -90001;

    private static final String[][] NUM_LABELS = {
            {"1", "2", "3"},
            {"4", "5", "6"},
            {"7", "8", "9"},
            {"@", "0", "#"}
    };

    /** 4-way flick tables: {center, left, up, right, down} */
    private static final String[][][] NUM_FLICK = {
            {{"1", "☆", "♪", "→", "1"}, {"2", "¥", "$", "€", "2"}, {"3", "%", "°", "#", "3"}},
            {{"4", "○", "×", "△", "4"}, {"5", "*", "・", "&", "5"}, {"6", "+", "-", "=", "6"}},
            {{"7", "「", "」", "(", ")"}, {"8", ":", "@", "~", "8"}, {"9", "^", "|", "\\", "/"}},
            {{"@", "&", "~", "…", "_"}, {"0", "+", "=", "%", "-"}, {"#", ".", "^", ",", "*"}}
    };

    private static final String[][][] KANA_FLICK = {
            {{"あ", "い", "う", "え", "お"}, {"か", "き", "く", "け", "こ"}, {"さ", "し", "す", "せ", "そ"}},
            {{"た", "ち", "つ", "て", "と"}, {"な", "に", "ぬ", "ね", "の"}, {"は", "ひ", "ふ", "へ", "ほ"}},
            {{"ま", "み", "む", "め", "も"}, {"や", "「", "ゆ", "」", "よ"}, {"ら", "り", "る", "れ", "ろ"}},
            {{"^_^", "^_^", "^_^", "^_^", "^_^"}, {"わ", "を", "ん", "ー", "わ"}, {"、", "。", "？", "！", "、"}}
    };

    private static final String[][] FALLBACK_KANA_LABELS = {
            {"あ", "か", "さ"},
            {"た", "な", "は"},
            {"ま", "や", "ら"},
            {"^_^", "わ", "、"}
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
    private static volatile Object pressedCompanionKey = null;
    private static volatile float companionDownX = 0f;
    private static volatile float companionDownY = 0f;
    private static volatile int lastCompanionFlickDir = -1;
    private static final ThreadLocal<Boolean> IN_INVALIDATE = ThreadLocal.withInitial(() -> Boolean.FALSE);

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

        log("Loaded v2.0.3 native Keyboard hook in package: " + lpparam.packageName);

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
            log("SimejiKeyboardView or SimejiKeyboard not found in this process.");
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

                        transformOrRestoreKeyboard(kbdView.getContext(), keyboard, cl, true);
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

        Class<?> kbdClass = XposedHelpers.findClassIfExists(CLS_KEYBOARD, cl);
        if (kbdClass != null) {
            XposedHelpers.findAndHookMethod(
                    kbdClass,
                    "changeShiftKeys",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!isDualActive) {
                                return;
                            }
                            Object keyboard = param.thisObject;
                            for (String field : KEY_LIST_FIELDS) {
                                List<Object> list = getKeyListField(keyboard, field);
                                if (list != null) {
                                    for (int i = 0; i < Math.min(20, list.size()); i++) {
                                        resetKeyHelp(list.get(i), cl, false);
                                    }
                                }
                            }
                            View kbdView = activeKbdViewRef.get();
                            if (kbdView != null) {
                                try {
                                    XposedHelpers.callMethod(kbdView, "invalidateAllKeys");
                                } catch (Throwable ignored) {
                                    kbdView.invalidate();
                                }
                            }
                        }
                    });
        }

        XposedHelpers.findAndHookMethod(
                kbdViewClass,
                "invalidateShiftChange",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!isDualActive) {
                            return;
                        }
                        resetOriginalKeysHelpOnView((View) param.thisObject, cl);
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!isDualActive) {
                            return;
                        }
                        View kbdView = (View) param.thisObject;
                        try {
                            XposedHelpers.callMethod(kbdView, "invalidateAllKeys");
                        } catch (Throwable ignored) {
                            kbdView.invalidate();
                        }
                    }
                });

        // Reset KeyDrawHelp.isInit whenever Simeji invalidates keys so dynamic icon/label
        // updates (^_^ -> ゛゜小, 123 -> カナ, ␣ -> 変換) always redraw visually right away.
        Class<?> keyClass = XposedHelpers.findClassIfExists(CLS_KEY, cl);
        if (keyClass != null) {
            XposedHelpers.findAndHookMethod(
                    kbdViewClass,
                    "invalidateKey",
                    keyClass,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isDualActive || Boolean.TRUE.equals(IN_INVALIDATE.get())) {
                                return;
                            }
                            Object key = param.args[0];
                            if (key != null && !COMPANION_KEYS.containsKey(key)) {
                                resetKeyHelp(key, cl, false);
                            }
                        }
                    });
        }

        XposedHelpers.findAndHookMethod(
                kbdViewClass,
                "invalidateKey",
                int.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!isDualActive || Boolean.TRUE.equals(IN_INVALIDATE.get())) {
                            return;
                        }
                        int idx = (Integer) param.args[0];
                        if (idx >= 0 && idx < 20) {
                            try {
                                Object[] keys = (Object[]) XposedHelpers.callMethod(param.thisObject, "getKeys");
                                if (keys != null && idx < keys.length && keys[idx] != null) {
                                    resetKeyHelp(keys[idx], cl, false);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                });

        XposedHelpers.findAndHookMethod(
                kbdViewClass,
                "invalidateAllKeys",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!isDualActive || Boolean.TRUE.equals(IN_INVALIDATE.get())) {
                            return;
                        }
                        IN_INVALIDATE.set(Boolean.TRUE);
                        try {
                            resetOriginalKeysHelpOnView((View) param.thisObject, cl);
                        } finally {
                            IN_INVALIDATE.set(Boolean.FALSE);
                        }
                    }
                });

        // Hook com.adamrocker.android.input.simeji.kbd.d.setKeyInputStatus(boolean) which Simeji
        // calls when entering/leaving composing mode (^_^ <-> ゛゜小, 123 <-> カナ, ␣ <-> 変換).
        Class<?> kbdViewDClass = XposedHelpers.findClassIfExists(CLS_KBD_VIEW_D, cl);
        if (kbdViewDClass != null) {
            XposedHelpers.findAndHookMethod(
                    kbdViewDClass,
                    "setKeyInputStatus",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!isDualActive) {
                                return;
                            }
                            View kbdView = (View) param.thisObject;
                            syncComposingKeyStateAndRedraw(kbdView, cl);
                        }
                    });
        }

        log("Hooked SimejiKeyboardView, setKeyInputStatus, ShiftChange & Invalidate (v2.2.0).");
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

    private void transformOrRestoreKeyboard(
            Context context,
            Object keyboard,
            ClassLoader cl,
            boolean detect123Transition) {
        try {
            KeyboardMultiListSnapshot snap = KEYBOARD_SNAPSHOTS.get(keyboard);
            if (snap == null) {
                snap = KeyboardMultiListSnapshot.capture(keyboard);
                if (snap == null) {
                    // Not a 4x5 20-key 12-key keyboard (e.g. QWERTY) -> leave untouched!
                    return;
                }
                KEYBOARD_SNAPSHOTS.put(keyboard, snap);
            }

            if (!isDualActive) {
                restoreMultiListSnapshot(keyboard, snap, cl);
                return;
            }

            // Cache center 3x4 keys from primary list for companion rendering
            if (snap.isNumberKeyboard) {
                cachedNumCenterKeys = snap.primaryListSnap.center3x4Keys;
            } else {
                cachedKanaCenterKeys = snap.primaryListSnap.center3x4Keys;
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

            Class<?> keyClass = XposedHelpers.findClass(CLS_KEY, cl);
            Constructor<?> copyCtor = keyClass.getConstructor(keyClass);

            // Transform EACH internal key list independently in-place, preserving every original
            // Key object instance at indices 0..19 so Simeji's internal references never detach!
            for (Map.Entry<String, ListSnapshot> entry : snap.listSnapshots.entrySet()) {
                String fieldName = entry.getKey();
                ListSnapshot ls = entry.getValue();

                // 1. Reposition this list's OWN 20 original Key objects
                for (int r = 0; r < 4; r++) {
                    Object leftFn = ls.grid4x5[r][0];
                    applyKeyGeometry(leftFn, 0, ls.rowY[r], colW, ls.rowH[r], cl, false);

                    for (int c = 0; c < 3; c++) {
                        Object activeKey = ls.grid4x5[r][c + 1];
                        int x = activeOnRight
                                ? (colW * 4 + gapPx + c * colW)
                                : (colW + c * colW);
                        applyKeyGeometry(activeKey, x, ls.rowY[r], colW, ls.rowH[r], cl, false);
                    }

                    Object rightFn = ls.grid4x5[r][4];
                    applyKeyGeometry(rightFn, colW * 7 + gapPx, ls.rowY[r], rightColW, ls.rowH[r], cl, false);
                }

                // 2. Build 12 companion Key objects with synthetic private codes (-90001..-90012)
                //    so Simeji's renderer NEVER confuses '0' with Hiragana code 48 (^_^)!
                List<Object> updatedList = new ArrayList<>(32);
                updatedList.addAll(ls.originalKeys);

                int idx = 0;
                for (int r = 0; r < 4; r++) {
                    for (int c = 0; c < 3; c++) {
                        int syntheticCode = COMPANION_CODE_BASE - idx;
                        idx++;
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

                        // Always assign non-colliding synthetic code & clear shift/backIndex metadata
                        // so Simeji NEVER mistakes companion '0' for ^_^ / dakuten on input clear!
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
                        COMPANION_KEYS.put(compKey, new CompanionKeyMeta(commitText, flickChars));
                        updatedList.add(compKey);
                    }
                }

                // Mutate the existing List instance in-place (preserving List object identity too!)
                List<Object> targetList = getKeyListField(keyboard, fieldName);
                if (targetList != null) {
                    targetList.clear();
                    targetList.addAll(updatedList);
                } else {
                    XposedHelpers.setObjectField(keyboard, fieldName, updatedList);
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
            log("Error transforming keyboard: " + t);
        }
    }

    /**
     * Bidirectionally syncs icon/label/codes changes made by Simeji's setKeyInputStatus
     * (^_^ <-> ゛゜小, 123 <-> カナ, ␣ <-> 変換) between mKeys, m2019Keys, and m2019NoPaddingKeys,
     * copying whichever list actually changed from the initial snapshot without overwriting it.
     */
    private void syncComposingKeyStateAndRedraw(View kbdView, ClassLoader cl) {
        try {
            Object keyboard = XposedHelpers.callMethod(kbdView, "getKeyboard");
            if (keyboard == null) {
                keyboard = activeKeyboardRef.get();
            }
            if (keyboard == null) {
                return;
            }
            KeyboardMultiListSnapshot snap = KEYBOARD_SNAPSHOTS.get(keyboard);
            List<Object> baseList = getKeyListField(keyboard, "mKeys");
            List<Object> k2019 = getKeyListField(keyboard, "m2019Keys");
            List<Object> kNoPad = getKeyListField(keyboard, "m2019NoPaddingKeys");

            if (baseList != null && k2019 != null && baseList.size() >= 20 && k2019.size() >= 20) {
                ListSnapshot baseSnap = snap != null ? snap.listSnapshots.get("mKeys") : null;
                ListSnapshot k2019Snap = snap != null ? snap.listSnapshots.get("m2019Keys") : null;

                for (int i = 0; i < 20; i++) {
                    Object a = baseList.get(i);
                    Object b = k2019.get(i);
                    if (a == null || b == null || a == b) {
                        continue;
                    }
                    Drawable iconA = (Drawable) XposedHelpers.getObjectField(a, "icon");
                    Drawable iconB = (Drawable) XposedHelpers.getObjectField(b, "icon");
                    CharSequence lblA = (CharSequence) XposedHelpers.getObjectField(a, "label");
                    CharSequence lblB = (CharSequence) XposedHelpers.getObjectField(b, "label");

                    boolean aChanged = baseSnap != null && (iconA != baseSnap.lastIcons[i]
                            || !eq(lblA, baseSnap.lastLabels[i]));
                    boolean bChanged = k2019Snap != null && (iconB != k2019Snap.lastIcons[i]
                            || !eq(lblB, k2019Snap.lastLabels[i]));

                    Object src = null;
                    if (aChanged && !bChanged) {
                        src = a;
                    } else if (bChanged && !aChanged) {
                        src = b;
                    }

                    if (src != null) {
                        Drawable newIcon = (Drawable) XposedHelpers.getObjectField(src, "icon");
                        CharSequence newLbl = (CharSequence) XposedHelpers.getObjectField(src, "label");
                        Object newCodes = XposedHelpers.getObjectField(src, "codes");

                        for (Object dst : new Object[]{a, b, (kNoPad != null && i < kNoPad.size()) ? kNoPad.get(i) : null}) {
                            if (dst != null && dst != src) {
                                XposedHelpers.setObjectField(dst, "icon", newIcon);
                                XposedHelpers.setObjectField(dst, "label", newLbl);
                                XposedHelpers.setObjectField(dst, "codes", newCodes);
                            }
                            if (dst != null) {
                                resetKeyHelp(dst, cl, false);
                            }
                        }
                        if (baseSnap != null) {
                            baseSnap.lastIcons[i] = newIcon;
                            baseSnap.lastLabels[i] = newLbl;
                        }
                        if (k2019Snap != null) {
                            k2019Snap.lastIcons[i] = newIcon;
                            k2019Snap.lastLabels[i] = newLbl;
                        }
                    }
                }
            }
            resetOriginalKeysHelpOnView(kbdView, cl);
            XposedHelpers.callMethod(kbdView, "invalidateAllKeys");
        } catch (Throwable ignored) {
            kbdView.invalidate();
        }
    }

    private static boolean eq(CharSequence a, CharSequence b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.toString().equals(b.toString());
    }

    private void restoreMultiListSnapshot(Object keyboard, KeyboardMultiListSnapshot snap, ClassLoader cl) {
        for (Map.Entry<String, ListSnapshot> entry : snap.listSnapshots.entrySet()) {
            String fieldName = entry.getKey();
            ListSnapshot ls = entry.getValue();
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
            List<Object> targetList = getKeyListField(keyboard, fieldName);
            if (targetList != null) {
                targetList.clear();
                targetList.addAll(ls.originalKeys);
            } else {
                XposedHelpers.setObjectField(keyboard, fieldName, new ArrayList<>(ls.originalKeys));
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
                showCompanionFlickBubble(kbdView, hit, 0);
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
                showCompanionFlickBubble(kbdView, activeKey, dir);
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            pressedCompanionKey = null;
            lastCompanionFlickDir = -1;
            hideCompanionFlickBubble();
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
                dispatchCompanionKey(activeKey, dir);
            }
            return true;
        }

        return true;
    }

    /** Returns 0=center, 1=left, 2=up, 3=right, 4=down. */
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

    private void showCompanionFlickBubble(View kbdView, Object key, int dir) {
        CompanionKeyMeta meta = COMPANION_KEYS.get(key);
        InputMethodService ims = activeImsRef.get();
        if (meta == null || ims == null || ims.getWindow() == null) {
            return;
        }
        View inputFrameView = ims.getWindow().findViewById(android.R.id.inputArea);
        if (!(inputFrameView instanceof FrameLayout)) {
            return;
        }
        FrameLayout inputFrame = (FrameLayout) inputFrameView;
        String text = (meta.flickChars != null && dir >= 0 && dir < meta.flickChars.length)
                ? meta.flickChars[dir]
                : meta.commitText;
        if (text == null || text.isEmpty()) {
            return;
        }

        TextView bubble = inputFrame.findViewWithTag(FLICK_BUBBLE_TAG);
        if (bubble == null) {
            bubble = new TextView(ims);
            bubble.setTag(FLICK_BUBBLE_TAG);
            bubble.setTextColor(Color.WHITE);
            bubble.setTextSize(22f);
            bubble.setTypeface(Typeface.DEFAULT_BOLD);
            bubble.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#7CB342"));
            bg.setCornerRadius(dpToPx(ims, 10));
            bubble.setBackground(bg);
            bubble.setElevation(dpToPx(ims, 6));
            inputFrame.addView(bubble, new FrameLayout.LayoutParams(
                    dpToPx(ims, 56), dpToPx(ims, 52), Gravity.TOP | Gravity.START));
        }
        bubble.setText(text);
        bubble.setVisibility(View.VISIBLE);

        int[] kbdLoc = new int[2];
        int[] frameLoc = new int[2];
        kbdView.getLocationInWindow(kbdLoc);
        inputFrame.getLocationInWindow(frameLoc);

        int kx = XposedHelpers.getIntField(key, "x");
        int ky = XposedHelpers.getIntField(key, "y");
        int kw = XposedHelpers.getIntField(key, "width");
        int bubbleW = dpToPx(ims, 56);
        int bubbleH = dpToPx(ims, 52);
        int shift = dpToPx(ims, 14);
        int dxOff = (dir == 1) ? -shift : ((dir == 3) ? shift : 0);
        int dyOff = (dir == 2) ? -shift : ((dir == 4) ? shift : 0);

        int bx = (kbdLoc[0] - frameLoc[0]) + kbdView.getPaddingLeft() + kx + (kw - bubbleW) / 2 + dxOff;
        int by = (kbdLoc[1] - frameLoc[1]) + kbdView.getPaddingTop() + ky - bubbleH - dpToPx(ims, 6) + dyOff;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) bubble.getLayoutParams();
        lp.leftMargin = Math.max(0, bx);
        lp.topMargin = Math.max(0, by);
        bubble.setLayoutParams(lp);
        bubble.bringToFront();
    }

    private void hideCompanionFlickBubble() {
        InputMethodService ims = activeImsRef.get();
        if (ims == null || ims.getWindow() == null) {
            return;
        }
        View inputFrameView = ims.getWindow().findViewById(android.R.id.inputArea);
        if (inputFrameView instanceof FrameLayout) {
            View bubble = inputFrameView.findViewWithTag(FLICK_BUBBLE_TAG);
            if (bubble != null) {
                bubble.setVisibility(View.GONE);
            }
        }
    }

    private void resetOriginalKeysHelpOnView(View kbdView, ClassLoader cl) {
        try {
            Object[] keys = (Object[]) XposedHelpers.callMethod(kbdView, "getKeys");
            if (keys != null) {
                for (int i = 0; i < Math.min(20, keys.length); i++) {
                    if (keys[i] != null) {
                        resetKeyHelp(keys[i], cl, false);
                    }
                }
            }
        } catch (Throwable ignored) {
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

    private void dispatchCompanionKey(Object key, int flickDir) {
        CompanionKeyMeta meta = COMPANION_KEYS.get(key);
        if (meta == null) {
            return;
        }
        InputMethodService ims = activeImsRef.get();
        if (ims == null) {
            return;
        }
        String text = (meta.flickChars != null && flickDir >= 0 && flickDir < meta.flickChars.length)
                ? meta.flickChars[flickDir]
                : meta.commitText;
        InputConnection ic = ims.getCurrentInputConnection();
        if (ic != null && text != null && !text.isEmpty()) {
            ic.commitText(text, 1);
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

        View simejiInputView = inputFrame.getChildCount() > 0 ? inputFrame.getChildAt(0) : null;
        if (simejiInputView != null) {
            if (isDualActive && config.compactTopBar) {
                compressTopBar(simejiInputView, 0);
            }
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

    /**
     * Collapses Simeji's fixed 72dp upper pet/recommend bar (0x7f0a09d5) AND clamps the
     * main toolbar/candidate container (0x7f0a0767) to a compact 40dp single row with scaled icons.
     */
    private void compressTopBar(View root, int depth) {
        if (root == null || depth > 12) {
            return;
        }
        if (depth == 0) {
            View upperBar = root.findViewById(ID_UPPER_PET_BAR);
            if (upperBar != null) {
                collapseView(upperBar);
            }
            View toolbarContainer = root.findViewById(ID_TOOLBAR_CONTAINER);
            if (toolbarContainer != null) {
                int compactH = dpToPx(root.getContext(), 40);
                ViewGroup.LayoutParams lp = toolbarContainer.getLayoutParams();
                if (lp != null && lp.height != compactH) {
                    lp.height = compactH;
                    toolbarContainer.setLayoutParams(lp);
                }
                scaleToolbarIcons(toolbarContainer, 0.78f, 0);
            }
        }
        String clsName = root.getClass().getName();
        if (clsName.contains("AiGptAnimalIconView")
                || clsName.contains("RecommendTipsView")
                || clsName.contains("PetView")) {
            collapseView(root);
            return;
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                compressTopBar(vg.getChildAt(i), depth + 1);
            }
        }
    }

    private void scaleToolbarIcons(View v, float scale, int depth) {
        if (v == null || depth > 5) {
            return;
        }
        if (v instanceof android.widget.ImageView) {
            v.setScaleX(scale);
            v.setScaleY(scale);
        } else if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                scaleToolbarIcons(vg.getChildAt(i), scale, depth + 1);
            }
        }
    }

    private void collapseView(View v) {
        if (v.getVisibility() != View.GONE) {
            v.setVisibility(View.GONE);
        }
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp != null && lp.height != 0) {
            lp.height = 0;
            v.setLayoutParams(lp);
        }
    }

    private void reapplyActiveKeyboard() {
        View kbdView = activeKbdViewRef.get();
        Object keyboard = activeKeyboardRef.get();
        if (kbdView == null || keyboard == null) {
            return;
        }
        transformOrRestoreKeyboard(kbdView.getContext(), keyboard, kbdView.getClass().getClassLoader(), false);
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

        CompanionKeyMeta(String commitText, String[] flickChars) {
            this.commitText = commitText;
            this.flickChars = flickChars;
        }
    }

    private static final class ListSnapshot {
        final List<Object> originalKeys;
        final List<KeyGeom> originalGeoms;
        final Object[][] grid4x5;
        final Object[][] center3x4Keys;
        final int[] rowY = new int[4];
        final int[] rowH = new int[4];
        final Drawable[] lastIcons = new Drawable[20];
        final CharSequence[] lastLabels = new CharSequence[20];

        ListSnapshot(List<Object> keys, Object[][] grid4x5) {
            this.originalKeys = new ArrayList<>(keys);
            this.originalGeoms = new ArrayList<>(keys.size());
            for (int i = 0; i < keys.size(); i++) {
                Object k = keys.get(i);
                this.originalGeoms.add(new KeyGeom(k));
                if (i < 20) {
                    this.lastIcons[i] = (Drawable) XposedHelpers.getObjectField(k, "icon");
                    this.lastLabels[i] = (CharSequence) XposedHelpers.getObjectField(k, "label");
                }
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
            for (String field : KEY_LIST_FIELDS) {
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
                    && ((c1[0] == 49 && c2[0] == 50) || (c1[0] == -201 && c2[0] == -202 && l1 != null && "1".equals(l1.toString().trim())));
        }
    }
}
