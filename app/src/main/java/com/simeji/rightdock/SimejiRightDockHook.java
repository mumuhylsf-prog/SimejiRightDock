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
import android.graphics.RectF;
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
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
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
 * Pure 20-key Simeji Keyboard/Key 8-column dual-keyboard hook (v3.0.0):
 *
 * Keeps Simeji's mKeys / m2019Keys / m2019NoPaddingKeys at EXACTLY 20 keys (never 32!) so
 * Simeji's internal index-from-end lookups (^_^ -> ゛゜小, 123 -> カナ, ␣ -> 変換, Flick)
 * work 100% natively and companion '0' can NEVER be overwritten as ^_^.
 *
 * The 12 companion keys are drawn directly onto SimejiKeyboardView's Canvas in onDraw()
 * with native rounded keycaps, @ 0 # 4-corner sub-labels from first launch, and 4-way flick.
 */
public class SimejiRightDockHook implements IXposedHookLoadPackage {

    private static final String TAG = "[SimejiRightDock] ";

    private static final String CLS_SIMEJI_KBD = "jp.baidu.simeji.keyboard.SimejiKeyboard";
    private static final String CLS_SIMEJI_KBD_VIEW = "jp.baidu.simeji.keyboard.SimejiKeyboardView";
    private static final String CLS_KEY_DRAW_HELP = "jp.baidu.simeji.keyboard.SimejiKeyboardView$KeyDrawHelp";

    private static final String[] KEY_LIST_FIELDS = {"mKeys", "m2019Keys", "m2019NoPaddingKeys"};

    /** Exact resource IDs from res/layout/input_main_layout.xml in Simeji APK */
    private static final int ID_PET_CONTAINER = 0x7f0a09d5;
    private static final int ID_CANDIDATE_CONTAINER = 0x7f0a01e2;
    private static final String FLICK_BUBBLE_TAG = "SIMEJI_COMPANION_FLICK_BUBBLE";

    private static final String[][] NUM_LABELS = {
            {"1", "2", "3"},
            {"4", "5", "6"},
            {"7", "8", "9"},
            {"@", "0", "#"}
    };

    /** {left, top, right} sub-labels drawn on row 3 (@ 0 #) matching Simeji native 123 layout */
    private static final String[][] NUM_ROW3_SUBS = {
            {"&", "~", "…"},
            {"+", "=", "%"},
            {".", "^", ","}
    };

    /** 4-way flick tables: {center, left, up, right, down} */
    private static final String[][][] NUM_FLICK = {
            {{"1", "☆", "♪", "→", "1"}, {"2", "¥", "$", "€", "2"}, {"3", "%", "°", "#", "3"}},
            {{"4", "○", "×", "△", "4"}, {"5", "*", "・", "&", "5"}, {"6", "+", "-", "=", "6"}},
            {{"7", "「", "」", "(", ")"}, {"8", ":", "@", "~", "8"}, {"9", "^", "|", "\\", "/"}},
            {{"@", "&", "~", "…", "_"}, {"0", "+", "=", "%", "-"}, {"#", ".", "^", ",", "*"}}
    };

    private static final String[][] KANA_LABELS = {
            {"あ", "か", "さ"},
            {"た", "な", "は"},
            {"ま", "や", "ら"},
            {"^_^", "わ", "、"}
    };

    private static final String[][][] KANA_FLICK = {
            {{"あ", "い", "う", "え", "お"}, {"か", "き", "く", "け", "こ"}, {"さ", "し", "す", "せ", "そ"}},
            {{"た", "ち", "つ", "て", "と"}, {"な", "に", "ぬ", "ね", "の"}, {"は", "ひ", "ふ", "へ", "ほ"}},
            {{"ま", "み", "む", "め", "も"}, {"や", "「", "ゆ", "」", "よ"}, {"ら", "り", "る", "れ", "ろ"}},
            {{"^_^", "^_^", "^_^", "^_^", "^_^"}, {"わ", "を", "ん", "ー", "わ"}, {"、", "。", "？", "！", "、"}}
    };

    private static final AtomicBoolean HOOKED = new AtomicBoolean(false);
    private static final AtomicInteger RESUMED_ACTIVITIES = new AtomicInteger(0);

    private static final Map<Object, KeyboardMultiListSnapshot> KEYBOARD_SNAPSHOTS =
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

    /** Active companion 3x4 geometry for direct Canvas drawing & touch handling */
    private static volatile CompanionGridState companionGrid = null;
    private static volatile CompanionCell pressedCell = null;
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

        log("Loaded v3.0.0 pure-20-key dual-keyboard hook in package: " + lpparam.packageName);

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
                    companionGrid = null;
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

        // 1. Reposition Simeji's 20 original keys (NEVER change list size from 20!)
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

        // 2. Draw our 12 companion keys directly into the empty 3-column slot on Simeji's Canvas
        XposedHelpers.findAndHookMethod(
                kbdViewClass,
                "onDraw",
                Canvas.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!isDualActive) {
                            return;
                        }
                        CompanionGridState grid = companionGrid;
                        if (grid == null) {
                            return;
                        }
                        View kbdView = (View) param.thisObject;
                        Canvas canvas = (Canvas) param.args[0];
                        drawCompanionGrid(kbdView, canvas, grid);
                    }
                });

        // 3. Intercept touches ONLY inside the 3-column companion slot
        XposedHelpers.findAndHookMethod(
                kbdViewClass,
                "onTouchEvent",
                MotionEvent.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!isDualActive || companionGrid == null) {
                            return;
                        }
                        View kbdView = (View) param.thisObject;
                        MotionEvent ev = (MotionEvent) param.args[0];
                        if (handleCompanionTouch(kbdView, ev)) {
                            param.setResult(Boolean.TRUE);
                        }
                    }
                });

        log("Hooked SimejiKeyboardView setKeyboard/onDraw/onTouchEvent (v3.0.0 pure-20-key).");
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
            companionGrid = null;
            return false;
        }

        ScreenMetrics metrics = getRealScreenMetrics(ims);
        cachedDensity = metrics.density;

        boolean isLandscape = metrics.maxWidthPx > metrics.maxHeightPx
                || ims.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;

        boolean active = !isLandscape && metrics.smallestWidthDp >= config.thresholdDp;
        isDualActive = active;
        if (!active) {
            companionGrid = null;
        }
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
                    // Not a 4x5 20-key 12-key keyboard (e.g. QWERTY) -> disable companion & leave untouched!
                    companionGrid = null;
                    return;
                }
                KEYBOARD_SNAPSHOTS.put(keyboard, snap);
            }

            if (!isDualActive) {
                companionGrid = null;
                restoreMultiListSnapshot(keyboard, snap, cl);
                return;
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

            // Reposition ONLY the 20 original Key objects in-place (list size stays EXACTLY 20!)
            for (ListSnapshot ls : snap.listSnapshots.values()) {
                for (int r = 0; r < 4; r++) {
                    Object leftFn = ls.grid4x5[r][0];
                    applyKeyGeometry(leftFn, 0, ls.rowY[r], colW, ls.rowH[r], cl);

                    for (int c = 0; c < 3; c++) {
                        Object activeKey = ls.grid4x5[r][c + 1];
                        int x = activeOnRight
                                ? (colW * 4 + gapPx + c * colW)
                                : (colW + c * colW);
                        applyKeyGeometry(activeKey, x, ls.rowY[r], colW, ls.rowH[r], cl);
                    }

                    Object rightFn = ls.grid4x5[r][4];
                    applyKeyGeometry(rightFn, colW * 7 + gapPx, ls.rowY[r], rightColW, ls.rowH[r], cl);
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

            // Build companion 3x4 grid geometry for direct Canvas drawing & touch handling
            int compStartX = activeOnRight ? colW : (colW * 4 + gapPx);
            boolean companionIsNumbers = !snap.isNumberKeyboard;
            companionGrid = new CompanionGridState(
                    compStartX,
                    colW,
                    snap.primaryListSnap.rowY,
                    snap.primaryListSnap.rowH,
                    companionIsNumbers);
        } catch (Throwable t) {
            log("Error transforming keyboard: " + t);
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
                resetKeyHelp(key, cl);
            }
        }
        XposedHelpers.setObjectField(keyboard, "mGridNeighbors", null);
        try {
            XposedHelpers.callMethod(keyboard, "computeNearestNeighbors");
        } catch (Throwable ignored) {
        }
    }

    private void applyKeyGeometry(Object key, int x, int y, int width, int height, ClassLoader cl) {
        XposedHelpers.setIntField(key, "x", x);
        XposedHelpers.setIntField(key, "y", y);
        XposedHelpers.setIntField(key, "width", width);
        XposedHelpers.setIntField(key, "height", height);
        XposedHelpers.setFloatField(key, "width2019", (float) width);
        XposedHelpers.setFloatField(key, "frameWidth", (float) width);
        XposedHelpers.setIntField(key, "gap", 0);
        resetKeyHelp(key, cl);
    }

    private void resetKeyHelp(Object key, ClassLoader cl) {
        try {
            Object help = XposedHelpers.getObjectField(key, "help");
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

    /**
     * Draws the 12 companion keys directly into SimejiKeyboardView's empty 3-column slot
     * with Simeji-matched rounded key caps, font size, and @ 0 # 4-corner sub-labels.
     */
    private void drawCompanionGrid(View kbdView, Canvas canvas, CompanionGridState grid) {
        Context ctx = kbdView.getContext();
        boolean nightMode = (ctx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;

        int keyFill = nightMode ? Color.parseColor("#2B2B2B") : Color.parseColor("#FFFFFF");
        int keyPressed = nightMode ? Color.parseColor("#454545") : Color.parseColor("#D5DBE0");
        int textColor = nightMode ? Color.parseColor("#F2F2F2") : Color.parseColor("#212121");
        int subColor = nightMode ? Color.parseColor("#9E9E9E") : Color.parseColor("#757575");

        int padL = kbdView.getPaddingLeft();
        int padT = kbdView.getPaddingTop();
        float insetX = dpToPx(ctx, 2);
        float insetY = dpToPx(ctx, 2);
        float cornerR = dpToPx(ctx, 6);

        Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint mainPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        mainPaint.setColor(textColor);
        mainPaint.setTextAlign(Paint.Align.CENTER);
        mainPaint.setTextSize(dpToPx(ctx, 21) * config.getFontScale());

        Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        subPaint.setColor(subColor);
        subPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setTextSize(dpToPx(ctx, 11) * config.getFontScale());

        RectF rect = new RectF();
        CompanionCell active = pressedCell;

        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 3; c++) {
                CompanionCell cell = grid.cells[r][c];
                boolean isPressed = (active == cell);
                bgPaint.setColor(isPressed ? keyPressed : keyFill);

                float left = padL + cell.x + insetX;
                float top = padT + cell.y + insetY;
                float right = padL + cell.x + cell.w - insetX;
                float bottom = padT + cell.y + cell.h - insetY;
                rect.set(left, top, right, bottom);
                canvas.drawRoundRect(rect, cornerR, cornerR, bgPaint);

                float cx = (left + right) * 0.5f;
                float cy = (top + bottom) * 0.5f;
                Paint.FontMetrics fm = mainPaint.getFontMetrics();
                float baseline = cy - (fm.ascent + fm.descent) * 0.5f;
                canvas.drawText(cell.label, cx, baseline, mainPaint);

                // Draw native-style 3-direction sub-labels on @ 0 # from the very first launch
                if (grid.isNumbers && r == 3) {
                    String[] subs = NUM_ROW3_SUBS[c];
                    Paint.FontMetrics sfm = subPaint.getFontMetrics();
                    float sBase = cy - (sfm.ascent + sfm.descent) * 0.5f;
                    // Left sub-label
                    canvas.drawText(subs[0], left + (right - left) * 0.18f, sBase, subPaint);
                    // Top sub-label
                    canvas.drawText(subs[1], cx, top - sfm.ascent + dpToPx(ctx, 2), subPaint);
                    // Right sub-label
                    canvas.drawText(subs[2], right - (right - left) * 0.18f, sBase, subPaint);
                }
            }
        }
    }

    private boolean handleCompanionTouch(View kbdView, MotionEvent ev) {
        CompanionGridState grid = companionGrid;
        if (grid == null) {
            return false;
        }
        int action = ev.getActionMasked();
        int x = Math.round(ev.getX()) - kbdView.getPaddingLeft();
        int y = Math.round(ev.getY()) - kbdView.getPaddingTop();

        if (action == MotionEvent.ACTION_DOWN) {
            CompanionCell hit = grid.findCell(x, y);
            if (hit != null) {
                pressedCell = hit;
                companionDownX = ev.getX();
                companionDownY = ev.getY();
                lastCompanionFlickDir = 0;
                kbdView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                kbdView.invalidate();
                showCompanionFlickBubble(kbdView, hit, 0);
                return true;
            }
            return false;
        }

        CompanionCell active = pressedCell;
        if (active == null) {
            return false;
        }

        if (action == MotionEvent.ACTION_MOVE) {
            float dx = ev.getX() - companionDownX;
            float dy = ev.getY() - companionDownY;
            int dir = computeFlickDirection(dx, dy);
            if (dir != lastCompanionFlickDir) {
                lastCompanionFlickDir = dir;
                showCompanionFlickBubble(kbdView, active, dir);
            }
            return true;
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            pressedCell = null;
            lastCompanionFlickDir = -1;
            hideCompanionFlickBubble();
            kbdView.invalidate();
            if (action == MotionEvent.ACTION_UP) {
                float dx = ev.getX() - companionDownX;
                float dy = ev.getY() - companionDownY;
                int dir = computeFlickDirection(dx, dy);
                commitCompanionCell(active, dir);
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

    private void commitCompanionCell(CompanionCell cell, int dir) {
        InputMethodService ims = activeImsRef.get();
        if (ims == null) {
            return;
        }
        String text = (cell.flickChars != null && dir >= 0 && dir < cell.flickChars.length)
                ? cell.flickChars[dir]
                : cell.label;
        InputConnection ic = ims.getCurrentInputConnection();
        if (ic != null && text != null && !text.isEmpty()) {
            ic.commitText(text, 1);
        }
    }

    private void showCompanionFlickBubble(View kbdView, CompanionCell cell, int dir) {
        InputMethodService ims = activeImsRef.get();
        if (ims == null || ims.getWindow() == null) {
            return;
        }
        View inputFrameView = ims.getWindow().findViewById(android.R.id.inputArea);
        if (!(inputFrameView instanceof FrameLayout)) {
            return;
        }
        FrameLayout inputFrame = (FrameLayout) inputFrameView;
        String text = (cell.flickChars != null && dir >= 0 && dir < cell.flickChars.length)
                ? cell.flickChars[dir]
                : cell.label;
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

        int bubbleW = dpToPx(ims, 56);
        int bubbleH = dpToPx(ims, 52);
        int shift = dpToPx(ims, 14);
        int dxOff = (dir == 1) ? -shift : ((dir == 3) ? shift : 0);
        int dyOff = (dir == 2) ? -shift : ((dir == 4) ? shift : 0);

        int bx = (kbdLoc[0] - frameLoc[0]) + kbdView.getPaddingLeft() + cell.x + (cell.w - bubbleW) / 2 + dxOff;
        int by = (kbdLoc[1] - frameLoc[1]) + kbdView.getPaddingTop() + cell.y - bubbleH - dpToPx(ims, 6) + dyOff;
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
            if (!FLICK_BUBBLE_TAG.equals(child.getTag())) {
                simejiInputView = child;
                break;
            }
        }

        if (simejiInputView != null) {
            if (isDualActive && config.compactTopBar) {
                compressTopBar(simejiInputView);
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
     * Collapses @id/pet_container (0x7f0a09d5) and compresses @id/candidate_container (0x7f0a01e2)
     * to a compact 42dp single-row toolbar/candidate bar with 0.78x scaled icons.
     */
    private void compressTopBar(View root) {
        if (root == null) {
            return;
        }
        View petContainer = root.findViewById(ID_PET_CONTAINER);
        if (petContainer != null) {
            collapseView(petContainer);
        }
        View candContainer = root.findViewById(ID_CANDIDATE_CONTAINER);
        if (candContainer != null) {
            int compactH = dpToPx(root.getContext(), 42);
            ViewGroup.LayoutParams lp = candContainer.getLayoutParams();
            if (lp != null && lp.height != compactH) {
                lp.height = compactH;
                candContainer.setLayoutParams(lp);
            }
            scaleToolbarIcons(candContainer, 0.78f, 0);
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

    private void scaleToolbarIcons(View v, float scale, int depth) {
        if (v == null || depth > 6) {
            return;
        }
        if (v instanceof ImageView) {
            v.setScaleX(scale);
            v.setScaleY(scale);
        } else if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                scaleToolbarIcons(vg.getChildAt(i), scale, depth + 1);
            }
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

    private static final class CompanionCell {
        final int x, y, w, h;
        final String label;
        final String[] flickChars;

        CompanionCell(int x, int y, int w, int h, String label, String[] flickChars) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.label = label;
            this.flickChars = flickChars;
        }

        boolean contains(int px, int py) {
            return px >= x && px < x + w && py >= y && py < y + h;
        }
    }

    private static final class CompanionGridState {
        final CompanionCell[][] cells = new CompanionCell[4][3];
        final boolean isNumbers;

        CompanionGridState(int startX, int colW, int[] rowY, int[] rowH, boolean isNumbers) {
            this.isNumbers = isNumbers;
            for (int r = 0; r < 4; r++) {
                for (int c = 0; c < 3; c++) {
                    String lbl = isNumbers ? NUM_LABELS[r][c] : KANA_LABELS[r][c];
                    String[] flick = isNumbers ? NUM_FLICK[r][c] : KANA_FLICK[r][c];
                    cells[r][c] = new CompanionCell(startX + c * colW, rowY[r], colW, rowH[r], lbl, flick);
                }
            }
        }

        CompanionCell findCell(int px, int py) {
            for (int r = 0; r < 4; r++) {
                for (int c = 0; c < 3; c++) {
                    if (cells[r][c].contains(px, py)) {
                        return cells[r][c];
                    }
                }
            }
            return null;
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

    private static final class ListSnapshot {
        final List<Object> originalKeys;
        final List<KeyGeom> originalGeoms;
        final Object[][] grid4x5;
        final int[] rowY = new int[4];
        final int[] rowH = new int[4];

        ListSnapshot(List<Object> keys, Object[][] grid4x5) {
            this.originalKeys = new ArrayList<>(keys);
            this.originalGeoms = new ArrayList<>(keys.size());
            for (Object k : keys) {
                this.originalGeoms.add(new KeyGeom(k));
            }
            this.grid4x5 = grid4x5;
            for (int r = 0; r < 4; r++) {
                this.rowY[r] = XposedHelpers.getIntField(grid4x5[r][0], "y");
                this.rowH[r] = XposedHelpers.getIntField(grid4x5[r][0], "height");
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
                    && ((c1[0] == 49 && c2[0] == 50)
                    || (c1[0] == -201 && c2[0] == -202 && l1 != null && "1".equals(l1.toString().trim())));
        }
    }
}
