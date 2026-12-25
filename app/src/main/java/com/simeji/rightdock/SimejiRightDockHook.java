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
 * Native Simeji Keyboard/Key 8-column dual-keyboard hook (v2.0.0):
 *
 * Keeps Simeji's entire outer shell 100% intact (full-width toolbar, candidate bar, skin,
 * native bottom nav bar, outer left & right function columns, all Flick/dakuten/symbol/EN logic),
 * and expands the center 3x4 area of any 4x5 (20-key) 12-key keyboard into 8 equal columns:
 *   [Outer Left Fn] [Left 3x4] | [Right 3x4] [Outer Right Fn]
 */
public class SimejiRightDockHook implements IXposedHookLoadPackage {

    private static final String TAG = "[SimejiRightDock] ";
    private static final String SWAP_BTN_TAG = "SIMEJI_PURE_SWAP_BTN";

    private static final String CLS_KEYBOARD = "jp.baidu.simeji.keyboard.Keyboard";
    private static final String CLS_KEY = "jp.baidu.simeji.keyboard.Keyboard$Key";
    private static final String CLS_SIMEJI_KBD = "jp.baidu.simeji.keyboard.SimejiKeyboard";
    private static final String CLS_SIMEJI_KBD_VIEW = "jp.baidu.simeji.keyboard.SimejiKeyboardView";

    private static final String[][] NUM_LABELS = {
            {"1", "2", "3"},
            {"4", "5", "6"},
            {"7", "8", "9"},
            {"@", "0", "#"}
    };

    private static final int[][] NUM_CODES = {
            {49, 50, 51},
            {52, 53, 54},
            {55, 56, 57},
            {64, 48, 35}
    };

    private static final String[][] FALLBACK_KANA_LABELS = {
            {"あ", "か", "さ"},
            {"た", "な", "は"},
            {"ま", "や", "ら"},
            {"^_^", "わ", "、"}
    };

    private static final AtomicBoolean HOOKED = new AtomicBoolean(false);
    private static final AtomicInteger RESUMED_ACTIVITIES = new AtomicInteger(0);

    private static final Map<Object, OriginalKeyboardSnapshot> ORIGINAL_SNAPSHOTS =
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

    /** Last seen 3x4 Kana/English center keys (cloned snapshots) for companion display in 123 mode. */
    private static volatile Object[][] cachedKanaCenterKeys = null;
    /** Last seen 3x4 Number center keys (cloned snapshots) from Simeji's own 123 keyboard. */
    private static volatile Object[][] cachedNumCenterKeys = null;

    /** Currently pressed companion key (for clean press/release handling in onTouchEvent). */
    private static volatile Object pressedCompanionKey = null;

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

        log("Loaded v2.0.0 native Keyboard hook in package: " + lpparam.packageName);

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
            log("SimejiKeyboardView or SimejiKeyboard not found in this process, skipping keyboard hook.");
            return;
        }

        // 1. Hook SimejiKeyboardView.setKeyboard(SimejiKeyboard)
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

        // 2. Hook SimejiKeyboardView.onTouchEvent(MotionEvent) to safely handle companion keys
        //    (indices 20..31) without letting FlickKeyboardView index 20-element arrays out of bounds.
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

        // 3. Hook Keyboard.changeShiftKeys(boolean) & SimejiKeyboardView.invalidateShiftChange()
        //    so dynamic key swaps (e.g. ^_^ -> ゛゜小 while composing, or EN shift) redraw immediately.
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
                            List<Object> keys = getActiveKeyList(keyboard);
                            if (keys != null) {
                                for (Object k : keys) {
                                    resetKeyHelp(k, cl, false);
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
                            logDebug("Keyboard.changeShiftKeys(" + param.args[0] + ") -> refreshed all key draw helpers");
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
                        View kbdView = (View) param.thisObject;
                        try {
                            Object[] keys = (Object[]) XposedHelpers.callMethod(kbdView, "getKeys");
                            if (keys != null) {
                                for (Object k : keys) {
                                    if (k != null) {
                                        resetKeyHelp(k, cl, false);
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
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

        log("Hooked SimejiKeyboardView.setKeyboard, onTouchEvent & ShiftChange successfully.");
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
     * Transforms a 4x5 (20-key) Simeji 12-key keyboard into an 8-column (32-key) dual keyboard
     * while preserving Simeji's original outer left & right function columns and all 20 original keys.
     */
    @SuppressWarnings("unchecked")
    private void transformOrRestoreKeyboard(
            Context context,
            Object keyboard,
            ClassLoader cl,
            boolean detect123Transition) {
        try {
            // Capture original snapshot once per Keyboard instance
            OriginalKeyboardSnapshot snap = ORIGINAL_SNAPSHOTS.get(keyboard);
            if (snap == null) {
                List<Object> currentList = getActiveKeyList(keyboard);
                if (currentList == null || currentList.size() != 20) {
                    // Not a 4x5 12-key keyboard (e.g. QWERTY 26-key) -> leave 100% untouched!
                    return;
                }
                Object[][] grid4x5 = organizeAs4x5(currentList);
                if (grid4x5 == null) {
                    return;
                }
                snap = new OriginalKeyboardSnapshot(keyboard, currentList, grid4x5);
                ORIGINAL_SNAPSHOTS.put(keyboard, snap);
            }

            if (!isDualActive) {
                restoreSnapshot(keyboard, snap);
                return;
            }

            // Cache center 3x4 keys for companion use
            if (snap.isNumberKeyboard) {
                cachedNumCenterKeys = snap.center3x4Keys;
            } else {
                cachedKanaCenterKeys = snap.center3x4Keys;
            }

            // Detect 123 mode transition: Kana/English <-> Number triggers automatic side swap
            if (detect123Transition && config.swapOn123) {
                if (lastWasNumberKeyboard != null && lastWasNumberKeyboard != snap.isNumberKeyboard) {
                    kanaOnRight = !kanaOnRight;
                    logDebug("Detected 123 mode switch (" + lastWasNumberKeyboard + " -> "
                            + snap.isNumberKeyboard + "), swapped kanaOnRight=" + kanaOnRight);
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

            // Decide which 3x4 slot (Left cols 1..3 vs Right cols 4..6) holds active vs companion keys:
            // - If active is Kana/English: active goes to Right if kanaOnRight else Left.
            // - If active is Number: active goes to Left if kanaOnRight else Right.
            boolean activeOnRight = snap.isNumberKeyboard ? !kanaOnRight : kanaOnRight;

            // 1. Reposition all 20 original Simeji keys (indices 0..19 preserved!)
            List<Object> newKeys = new ArrayList<>(32);
            for (int r = 0; r < 4; r++) {
                // Col 0: Outer Left Function Key (100% original Simeji key)
                Object leftFn = snap.grid4x5[r][0];
                applyKeyGeometry(leftFn, 0, snap.rowY[r], colW, snap.rowH[r], cl, false);

                // Active 3x4 keys (100% original Simeji keys)
                for (int c = 0; c < 3; c++) {
                    Object activeKey = snap.grid4x5[r][c + 1];
                    int x = activeOnRight
                            ? (colW * 4 + gapPx + c * colW)
                            : (colW + c * colW);
                    applyKeyGeometry(activeKey, x, snap.rowY[r], colW, snap.rowH[r], cl, false);
                }

                // Col 7: Outer Right Function Key (100% original Simeji key)
                Object rightFn = snap.grid4x5[r][4];
                applyKeyGeometry(rightFn, colW * 7 + gapPx, snap.rowY[r], rightColW, snap.rowH[r], cl, false);
            }

            // Keep original 20 keys at indices 0..19 so Simeji's internal index maps never break
            newKeys.addAll(snap.originalKeys);

            // 2. Build & append 12 real Keyboard$Key objects for the opposite 3x4 slot (indices 20..31)
            Class<?> keyClass = XposedHelpers.findClass(CLS_KEY, cl);
            Constructor<?> copyCtor = keyClass.getConstructor(keyClass);

            for (int r = 0; r < 4; r++) {
                for (int c = 0; c < 3; c++) {
                    Object template = snap.grid4x5[r][c + 1];
                    Object compKey;
                    String commitText;
                    int primaryCode;

                    if (snap.isNumberKeyboard) {
                        // Active is Number -> Companion is Kana (from cached real Kana keys if available)
                        Object cachedKana = (cachedKanaCenterKeys != null) ? cachedKanaCenterKeys[r][c] : null;
                        if (cachedKana != null) {
                            compKey = copyCtor.newInstance(cachedKana);
                            CharSequence lbl = (CharSequence) XposedHelpers.getObjectField(cachedKana, "label");
                            int[] codes = (int[]) XposedHelpers.getObjectField(cachedKana, "codes");
                            commitText = lbl != null ? lbl.toString() : FALLBACK_KANA_LABELS[r][c];
                            primaryCode = (codes != null && codes.length > 0) ? codes[0] : 0;
                        } else {
                            compKey = copyCtor.newInstance(template);
                            commitText = FALLBACK_KANA_LABELS[r][c];
                            primaryCode = 0;
                            XposedHelpers.setObjectField(compKey, "label", commitText);
                            XposedHelpers.setObjectField(compKey, "icon", null);
                            XposedHelpers.setObjectField(compKey, "iconPreview", null);
                        }
                    } else {
                        // Active is Kana/English -> Companion is Simeji Number (1..9, @, 0, #)
                        Object cachedNum = (cachedNumCenterKeys != null) ? cachedNumCenterKeys[r][c] : null;
                        commitText = NUM_LABELS[r][c];
                        primaryCode = NUM_CODES[r][c];
                        if (cachedNum != null) {
                            compKey = copyCtor.newInstance(cachedNum);
                        } else {
                            compKey = copyCtor.newInstance(template);
                            XposedHelpers.setObjectField(compKey, "label", commitText);
                            XposedHelpers.setObjectField(compKey, "icon", null);
                            XposedHelpers.setObjectField(compKey, "iconPreview", null);
                            XposedHelpers.setObjectField(compKey, "topLabel", null);
                            XposedHelpers.setObjectField(compKey, "subLabels", null);
                        }
                        XposedHelpers.setObjectField(compKey, "codes", new int[]{primaryCode});
                    }

                    XposedHelpers.setObjectField(compKey, "keyboard", keyboard);
                    XposedHelpers.setBooleanField(compKey, "functionKey", false);
                    XposedHelpers.setBooleanField(compKey, "pressed", false);
                    XposedHelpers.setBooleanField(compKey, "on", false);
                    XposedHelpers.setBooleanField(compKey, "selected", false);

                    int compX = activeOnRight
                            ? (colW + c * colW)
                            : (colW * 4 + gapPx + c * colW);
                    applyKeyGeometry(compKey, compX, snap.rowY[r], colW, snap.rowH[r], cl, true);

                    COMPANION_KEYS.put(compKey, new CompanionKeyMeta(commitText, primaryCode, !snap.isNumberKeyboard));
                    newKeys.add(compKey);
                }
            }

            setAllKeyLists(keyboard, newKeys);
            XposedHelpers.setObjectField(keyboard, "mGridNeighbors", null);
            try {
                XposedHelpers.callMethod(keyboard, "computeNearestNeighbors");
            } catch (Throwable ignored) {
            }

            logDebug("Transformed 12-key keyboard to 8 columns (32 keys): isNum=" + snap.isNumberKeyboard
                    + ", activeOnRight=" + activeOnRight + ", colW=" + colW + ", totalW=" + totalWidth);
        } catch (Throwable t) {
            log("Error transforming keyboard: " + t);
        }
    }

    private void restoreSnapshot(Object keyboard, OriginalKeyboardSnapshot snap) {
        ClassLoader cl = keyboard.getClass().getClassLoader();
        for (int i = 0; i < snap.originalKeys.size(); i++) {
            Object key = snap.originalKeys.get(i);
            KeyGeom g = snap.originalGeoms.get(i);
            XposedHelpers.setIntField(key, "x", g.x);
            XposedHelpers.setIntField(key, "y", g.y);
            XposedHelpers.setIntField(key, "width", g.width);
            XposedHelpers.setIntField(key, "height", g.height);
            XposedHelpers.setFloatField(key, "width2019", g.width2019);
            XposedHelpers.setFloatField(key, "frameWidth", g.frameWidth);
            XposedHelpers.setIntField(key, "gap", g.gap);
            resetKeyHelp(key, cl, false);
        }
        setAllKeyLists(keyboard, new ArrayList<>(snap.originalKeys));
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
                Class<?> helpCls = XposedHelpers.findClassIfExists(
                        "jp.baidu.simeji.keyboard.SimejiKeyboardView$KeyDrawHelp", cl);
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
                kbdView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                try {
                    XposedHelpers.callMethod(hit, "onPressed");
                    XposedHelpers.callMethod(kbdView, "invalidateKey", hit);
                } catch (Throwable ignored) {
                    kbdView.invalidate();
                }
                return true;
            }
            return false;
        }

        Object activeKey = pressedCompanionKey;
        if (activeKey == null) {
            return false;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            pressedCompanionKey = null;
            boolean inside = action == MotionEvent.ACTION_UP && isPointInsideKey(activeKey, x, y);
            try {
                XposedHelpers.callMethod(activeKey, "onReleased", inside);
                XposedHelpers.callMethod(kbdView, "invalidateKey", activeKey);
            } catch (Throwable ignored) {
                kbdView.invalidate();
            }
            if (inside) {
                dispatchCompanionKey(activeKey);
            }
            return true;
        }

        return true;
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

    private void dispatchCompanionKey(Object key) {
        CompanionKeyMeta meta = COMPANION_KEYS.get(key);
        if (meta == null) {
            return;
        }
        InputMethodService ims = activeImsRef.get();
        if (ims == null) {
            return;
        }
        InputConnection ic = ims.getCurrentInputConnection();
        if (ic != null && meta.commitText != null && !meta.commitText.isEmpty()) {
            ic.commitText(meta.commitText, 1);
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

        // Keep mInputArea transparent and full-width (never paint above keyboard)
        View inputArea = getViewField(ims, "mInputArea");
        if (inputArea != null) {
            inputArea.setBackground(null);
            inputArea.setClipToOutline(false);
        }

        // Apply rounded corners ONLY to Simeji's actual inputView (WRAP_CONTENT height)
        View simejiInputView = null;
        for (int i = 0; i < inputFrame.getChildCount(); i++) {
            View child = inputFrame.getChildAt(i);
            if (!SWAP_BTN_TAG.equals(child.getTag())) {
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

        // Blend native bottom navigation bar color without removing it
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

        // Subtle pure-swap ⇄ pill anchored to Simeji's own top-right toolbar (NOT the top of the screen!)
        updatePureSwapButton(ims, inputFrame, simejiInputView);
    }

    private void updatePureSwapButton(InputMethodService ims, FrameLayout inputFrame, View simejiInputView) {
        View existing = inputFrame.findViewWithTag(SWAP_BTN_TAG);
        if (!isDualActive || !config.showSwapButton) {
            if (existing != null) {
                inputFrame.removeView(existing);
            }
            return;
        }

        TextView swapBtn;
        if (existing instanceof TextView) {
            swapBtn = (TextView) existing;
        } else {
            swapBtn = new TextView(ims);
            swapBtn.setTag(SWAP_BTN_TAG);
            swapBtn.setText("⇄");
            swapBtn.setTextColor(Color.parseColor("#8BC34A"));
            swapBtn.setTextSize(15f);
            swapBtn.setTypeface(Typeface.DEFAULT_BOLD);
            swapBtn.setGravity(Gravity.CENTER);

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#CC2A2A2A"));
            bg.setCornerRadius(dpToPx(ims, 14));
            bg.setStroke(dpToPx(ims, 1), Color.parseColor("#558BC34A"));
            swapBtn.setBackground(bg);

            swapBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                // Pure swap ONLY — does NOT trigger 123 mode change!
                kanaOnRight = !kanaOnRight;
                reapplyActiveKeyboard();
            });

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    dpToPx(ims, 36), dpToPx(ims, 28), Gravity.BOTTOM | Gravity.END);
            lp.rightMargin = dpToPx(ims, 14);
            lp.bottomMargin = dpToPx(ims, 260);
            inputFrame.addView(swapBtn, lp);
        }

        if (simejiInputView != null) {
            Runnable syncPos = () -> {
                int h = simejiInputView.getHeight();
                if (h > dpToPx(ims, 60)) {
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) swapBtn.getLayoutParams();
                    int desiredBottom = Math.max(0, h - dpToPx(ims, 36));
                    if (lp.bottomMargin != desiredBottom) {
                        lp.bottomMargin = desiredBottom;
                        swapBtn.setLayoutParams(lp);
                    }
                }
            };
            syncPos.run();
            simejiInputView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncPos.run());
        }
        swapBtn.bringToFront();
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
    private static List<Object> getActiveKeyList(Object keyboard) {
        try {
            Object list = XposedHelpers.callMethod(keyboard, "getKeys");
            if (list instanceof List && !((List<?>) list).isEmpty()) {
                return (List<Object>) list;
            }
        } catch (Throwable ignored) {
        }
        for (String field : new String[]{"m2019Keys", "mKeys", "m2019NoPaddingKeys"}) {
            try {
                Object val = XposedHelpers.getObjectField(keyboard, field);
                if (val instanceof List && !((List<?>) val).isEmpty()) {
                    return (List<Object>) val;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void setAllKeyLists(Object keyboard, List<Object> keys) {
        for (String field : new String[]{"mKeys", "m2019Keys", "m2019NoPaddingKeys"}) {
            try {
                Object cur = XposedHelpers.getObjectField(keyboard, field);
                if (cur instanceof List) {
                    XposedHelpers.setObjectField(keyboard, field, new ArrayList<>(keys));
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Organizes 20 keys into a 4-row x 5-column matrix sorted by y then x.
     * Returns null if keys do not form a clean 4x5 grid.
     */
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
        final int primaryCode;
        final boolean isNumeric;

        CompanionKeyMeta(String commitText, int primaryCode, boolean isNumeric) {
            this.commitText = commitText;
            this.primaryCode = primaryCode;
            this.isNumeric = isNumeric;
        }
    }

    private static final class OriginalKeyboardSnapshot {
        final List<Object> originalKeys;
        final List<KeyGeom> originalGeoms;
        final Object[][] grid4x5;
        final Object[][] center3x4Keys;
        final int[] rowY = new int[4];
        final int[] rowH = new int[4];
        final int totalWidth;
        final boolean isNumberKeyboard;

        OriginalKeyboardSnapshot(Object keyboard, List<Object> keys, Object[][] grid4x5) {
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
            this.totalWidth = XposedHelpers.getIntField(keyboard, "mTotalWidth");
            this.isNumberKeyboard = detectNumberKeyboard(grid4x5);
        }

        private static boolean detectNumberKeyboard(Object[][] grid) {
            Object k1 = grid[0][1];
            CharSequence label = (CharSequence) XposedHelpers.getObjectField(k1, "label");
            if (label != null && "1".equals(label.toString().trim())) {
                return true;
            }
            int[] codes = (int[]) XposedHelpers.getObjectField(k1, "codes");
            return codes != null && codes.length > 0 && (codes[0] == 49 || codes[0] == -201);
        }
    }
}
