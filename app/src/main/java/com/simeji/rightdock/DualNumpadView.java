package com.simeji.rightdock;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputConnection;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * 4-column companion keypad designed to pair seamlessly with Simeji's 4 visible columns
 * (8 equal columns across the full unfolded screen, with function keys strictly on the two outer edges):
 *
 * - Right side (default, onLeftSide = false):
 *   [ 3x4 Number grid (1-9, *, 0, .) ] | [ Outer Right Function col: ⌫ / → / ␣ / ↵ ]
 *
 * - Left side (swapped via 123, onLeftSide = true):
 *   [ Outer Left Number-Function col: 記号 / ← / 123 / あA ] | [ 3x4 Number/Symbol grid ]
 */
public class DualNumpadView extends LinearLayout {

    public interface OnSwapListener {
        void onSwapRequested();
    }

    private static final String[][] NUM_GRID = {
            {"1", "2", "3"},
            {"4", "5", "6"},
            {"7", "8", "9"},
            {"*", "0", "."}
    };

    private static final String[][] MATH_SYM_GRID = {
            {"+", "-", "×"},
            {"÷", "(", ")"},
            {"=", "%", ":"},
            {"/", ",", "¥"}
    };

    private static final String[] QUICK_SYMBOLS_RIGHT = {
            "、", "。", "！", "？", "「", "」"
    };

    private static final String[] QUICK_SYMBOLS_LEFT = {
            "+", "-", "(", ")", ":", "/"
    };

    private final WeakReference<InputMethodService> imsRef;
    private final OnSwapListener swapListener;
    private final Handler repeatHandler = new Handler(Looper.getMainLooper());
    private final TextView[][] centerKeys = new TextView[4][3];

    private LinearLayout topContainer;
    private LinearLayout gridContainer;
    private TextView symbolToggleKey;

    private boolean onLeftSide = false;
    private boolean symbolMode = false;
    private int syncedHeightPx = 0;

    private final int panelBg;
    private final int topBarBg;
    private final int keyBg;
    private final int keyPressedBg;
    private final int fnKeyBg;
    private final int dividerColor;
    private final int textColor;
    private final int accentColor;

    public DualNumpadView(Context context, InputMethodService ims, OnSwapListener swapListener) {
        super(context);
        this.imsRef = new WeakReference<>(ims);
        this.swapListener = swapListener;

        boolean nightMode = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;

        if (nightMode) {
            panelBg = Color.parseColor("#212121");
            topBarBg = Color.parseColor("#242424");
            keyBg = Color.parseColor("#2C2C2C");
            keyPressedBg = Color.parseColor("#424242");
            fnKeyBg = Color.parseColor("#242424");
            dividerColor = Color.parseColor("#181818");
            textColor = Color.parseColor("#F2F2F2");
            accentColor = Color.parseColor("#8BC34A");
        } else {
            panelBg = Color.parseColor("#ECEFF1");
            topBarBg = Color.parseColor("#E5E9EC");
            keyBg = Color.parseColor("#FFFFFF");
            keyPressedBg = Color.parseColor("#CFD8DC");
            fnKeyBg = Color.parseColor("#E0E4E8");
            dividerColor = Color.parseColor("#D5DBE0");
            textColor = Color.parseColor("#212121");
            accentColor = Color.parseColor("#558B2F");
        }

        setOrientation(VERTICAL);
        setBackgroundColor(panelBg);
        rebuildUi(false);
    }

    public void setSideMode(boolean leftSide) {
        if (this.onLeftSide != leftSide) {
            this.onLeftSide = leftSide;
            this.symbolMode = false;
            rebuildUi(leftSide);
            if (syncedHeightPx > 0) {
                applyProportionalHeights(syncedHeightPx);
            }
        }
    }

    /**
     * Syncs total height pixel-for-pixel with Simeji's measured input view height,
     * keeping the 4 key rows aligned horizontally with Simeji's 4 key rows.
     */
    public void syncHeight(int simejiHeightPx) {
        if (simejiHeightPx <= 0 || simejiHeightPx == syncedHeightPx) {
            return;
        }
        syncedHeightPx = simejiHeightPx;
        ViewGroup.LayoutParams lp = getLayoutParams();
        if (lp != null && lp.height != simejiHeightPx) {
            lp.height = simejiHeightPx;
            setLayoutParams(lp);
        }
        applyProportionalHeights(simejiHeightPx);
    }

    private void applyProportionalHeights(int totalHeightPx) {
        if (topContainer == null || gridContainer == null) {
            return;
        }
        // In Simeji's 12-key layout, top candidate/toolbar is ~34% and 4-row key grid is ~66%.
        int topH = Math.round(totalHeightPx * 0.34f);
        int gridH = Math.max(1, totalHeightPx - topH);

        LayoutParams topLp = (LayoutParams) topContainer.getLayoutParams();
        if (topLp != null && topLp.height != topH) {
            topLp.height = topH;
            topLp.weight = 0f;
            topContainer.setLayoutParams(topLp);
        }

        LayoutParams gridLp = (LayoutParams) gridContainer.getLayoutParams();
        if (gridLp != null && gridLp.height != gridH) {
            gridLp.height = gridH;
            gridLp.weight = 0f;
            gridContainer.setLayoutParams(gridLp);
        }
    }

    private void rebuildUi(boolean leftSide) {
        removeAllViews();
        symbolToggleKey = null;
        Context context = getContext();

        // Top bar area (aligned with Simeji's top candidate/toolbar area, buttons at bottom of bar)
        topContainer = new LinearLayout(context);
        topContainer.setOrientation(VERTICAL);
        topContainer.setGravity(Gravity.BOTTOM);
        topContainer.setBackgroundColor(topBarBg);
        addView(topContainer, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 96)));

        LinearLayout toolbarRow = new LinearLayout(context);
        toolbarRow.setOrientation(HORIZONTAL);
        toolbarRow.setGravity(Gravity.CENTER_VERTICAL);
        topContainer.addView(toolbarRow, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 48)));

        String[] quickSyms = leftSide ? QUICK_SYMBOLS_LEFT : QUICK_SYMBOLS_RIGHT;

        if (leftSide) {
            toolbarRow.addView(createSwapToolbarBtn(context),
                    new LayoutParams(dp(context, 48), ViewGroup.LayoutParams.MATCH_PARENT));
        }

        for (String sym : quickSyms) {
            TextView tv = new TextView(context);
            tv.setText(sym);
            tv.setTextColor(textColor);
            tv.setTextSize(15f);
            tv.setGravity(Gravity.CENTER);
            tv.setBackground(makeKeyBackground(topBarBg, keyPressedBg));
            tv.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                commitText(sym);
            });
            toolbarRow.addView(tv, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        if (!leftSide) {
            toolbarRow.addView(createSwapToolbarBtn(context),
                    new LayoutParams(dp(context, 46), ViewGroup.LayoutParams.MATCH_PARENT));
            toolbarRow.addView(createHideKeyboardBtn(context),
                    new LayoutParams(dp(context, 46), ViewGroup.LayoutParams.MATCH_PARENT));
        }

        View topDivider = new View(context);
        topDivider.setBackgroundColor(dividerColor);
        topContainer.addView(topDivider,
                new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(context, 1))));

        // 4x4 Key Grid (3 number columns + 1 outer function column)
        gridContainer = new LinearLayout(context);
        gridContainer.setOrientation(VERTICAL);
        gridContainer.setBackgroundColor(dividerColor);
        addView(gridContainer, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        int gap = Math.max(1, dp(context, 1));

        for (int row = 0; row < 4; row++) {
            LinearLayout rowLayout = new LinearLayout(context);
            rowLayout.setOrientation(HORIZONTAL);
            LayoutParams rowLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            if (row > 0) {
                rowLp.topMargin = gap;
            }
            gridContainer.addView(rowLayout, rowLp);

            if (leftSide) {
                // Outer LEFT function column (Number-keyboard function keys: 記号 / ← / 123 / あA)
                View fn = createLeftNumberFunctionKey(context, row);
                rowLayout.addView(fn, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            }

            // 3x4 Number / Symbol Grid
            for (int col = 0; col < 3; col++) {
                final int r = row;
                final int c = col;
                TextView key = createKeyView(context, NUM_GRID[r][c], keyBg, textColor, 20f, false);
                key.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    String txt = symbolMode ? MATH_SYM_GRID[r][c] : NUM_GRID[r][c];
                    commitText(txt);
                });
                centerKeys[r][c] = key;
                LayoutParams kp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (leftSide || col > 0) {
                    kp.leftMargin = gap;
                }
                rowLayout.addView(key, kp);
            }

            if (!leftSide) {
                // Outer RIGHT function column (⌫ / → / ␣ / ↵)
                View fn = createRightFunctionKey(context, row);
                LayoutParams fnLp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                fnLp.leftMargin = gap;
                rowLayout.addView(fn, fnLp);
            }
        }
    }

    private TextView createSwapToolbarBtn(Context context) {
        TextView btn = new TextView(context);
        btn.setText("⇄");
        btn.setTextColor(accentColor);
        btn.setTextSize(18f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(makeKeyBackground(topBarBg, keyPressedBg));
        btn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (swapListener != null) {
                swapListener.onSwapRequested();
            }
        });
        return btn;
    }

    private TextView createHideKeyboardBtn(Context context) {
        TextView btn = new TextView(context);
        btn.setText("⌄");
        btn.setTextColor(textColor);
        btn.setTextSize(20f);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(makeKeyBackground(topBarBg, keyPressedBg));
        btn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            InputMethodService ims = imsRef.get();
            if (ims != null) {
                ims.requestHideSelf(0);
            }
        });
        return btn;
    }

    private View createLeftNumberFunctionKey(Context context, int row) {
        switch (row) {
            case 0: {
                TextView tv = createKeyView(context, "記号", fnKeyBg, textColor, 15f, false);
                symbolToggleKey = tv;
                tv.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    toggleSymbolMode();
                });
                return tv;
            }
            case 1: {
                TextView tv = createKeyView(context, "←", fnKeyBg, textColor, 18f, false);
                attachRepeatableKey(tv, KeyEvent.KEYCODE_DPAD_LEFT);
                return tv;
            }
            case 2: {
                TextView tv = createKeyView(context, "123", fnKeyBg, accentColor, 15f, true);
                tv.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    if (swapListener != null) {
                        swapListener.onSwapRequested();
                    }
                });
                return tv;
            }
            case 3:
            default: {
                TextView tv = createKeyView(context, "あA", fnKeyBg, accentColor, 15f, true);
                tv.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    if (swapListener != null) {
                        swapListener.onSwapRequested();
                    }
                });
                return tv;
            }
        }
    }

    private View createRightFunctionKey(Context context, int row) {
        switch (row) {
            case 0: {
                TextView tv = createKeyView(context, "⌫", fnKeyBg, textColor, 18f, false);
                attachRepeatableKey(tv, KeyEvent.KEYCODE_DEL);
                return tv;
            }
            case 1: {
                TextView tv = createKeyView(context, "→", fnKeyBg, textColor, 18f, false);
                attachRepeatableKey(tv, KeyEvent.KEYCODE_DPAD_RIGHT);
                return tv;
            }
            case 2: {
                TextView tv = createKeyView(context, "␣", fnKeyBg, textColor, 18f, false);
                tv.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    commitText(" ");
                });
                return tv;
            }
            case 3:
            default: {
                TextView tv = createKeyView(context, "↵", fnKeyBg, textColor, 20f, true);
                tv.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    sendEnterOrAction();
                });
                return tv;
            }
        }
    }

    private void toggleSymbolMode() {
        symbolMode = !symbolMode;
        if (symbolToggleKey != null) {
            symbolToggleKey.setText(symbolMode ? "数字" : "記号");
            symbolToggleKey.setTextColor(symbolMode ? accentColor : textColor);
        }
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 3; c++) {
                if (centerKeys[r][c] != null) {
                    centerKeys[r][c].setText(symbolMode ? MATH_SYM_GRID[r][c] : NUM_GRID[r][c]);
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachRepeatableKey(View view, int keyCode) {
        final Runnable repeatRunnable = new Runnable() {
            @Override
            public void run() {
                sendKey(keyCode);
                repeatHandler.postDelayed(this, 65);
            }
        };

        view.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    sendKey(keyCode);
                    repeatHandler.removeCallbacks(repeatRunnable);
                    repeatHandler.postDelayed(repeatRunnable, 360);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    repeatHandler.removeCallbacks(repeatRunnable);
                    return true;
                default:
                    return false;
            }
        });
    }

    private TextView createKeyView(
            Context context,
            String label,
            int normalColor,
            int labelColor,
            float textSizeSp,
            boolean bold) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextColor(labelColor);
        tv.setTextSize(textSizeSp);
        if (bold) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(makeKeyBackground(normalColor, keyPressedBg));
        return tv;
    }

    private StateListDrawable makeKeyBackground(int normalColor, int pressedColor) {
        StateListDrawable sld = new StateListDrawable();
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(pressedColor);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(normalColor);
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    private void commitText(String text) {
        InputMethodService ims = imsRef.get();
        if (ims == null) {
            return;
        }
        InputConnection ic = ims.getCurrentInputConnection();
        if (ic != null) {
            ic.commitText(text, 1);
        }
    }

    private void sendKey(int keyCode) {
        InputMethodService ims = imsRef.get();
        if (ims != null) {
            ims.sendDownUpKeyEvents(keyCode);
        }
    }

    private void sendEnterOrAction() {
        InputMethodService ims = imsRef.get();
        if (ims == null) {
            return;
        }
        if (!ims.sendDefaultEditorAction(true)) {
            ims.sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
        }
    }

    private static int dp(Context context, int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
