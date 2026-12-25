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
 * Native-styled companion keypad matching Simeji's 5-column x 4-row grid + top bar:
 * - Left column: 記号 (toggle symbols), ←, 123 (swap keyboards), ⇄ (swap)
 * - Center 3x4 grid: 1-9, *, 0, . (or common Japanese/ASCII symbols when 記号 is toggled)
 * - Right column: ⌫ (repeat backspace), →, ␣ (space), ↵ (enter / editor action)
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

    private static final String[][] SYM_GRID = {
            {"、", "。", "！"},
            {"？", "（", "）"},
            {"「", "」", "ー"},
            {"・", "～", "…"}
    };

    private static final String[] QUICK_BAR_SYMBOLS = {
            "、", "。", "！", "？", "「", "」", "ー", "・"
    };

    private final WeakReference<InputMethodService> imsRef;
    private final OnSwapListener swapListener;
    private final Handler repeatHandler = new Handler(Looper.getMainLooper());
    private final TextView[][] centerKeys = new TextView[4][3];
    private TextView symbolToggleKey;
    private boolean symbolMode = false;

    private final boolean nightMode;
    private final int panelBg;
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

        this.nightMode = (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;

        if (nightMode) {
            panelBg = Color.parseColor("#212121");
            keyBg = Color.parseColor("#2C2C2C");
            keyPressedBg = Color.parseColor("#424242");
            fnKeyBg = Color.parseColor("#242424");
            dividerColor = Color.parseColor("#181818");
            textColor = Color.parseColor("#F2F2F2");
            accentColor = Color.parseColor("#8BC34A");
        } else {
            panelBg = Color.parseColor("#ECEFF1");
            keyBg = Color.parseColor("#FFFFFF");
            keyPressedBg = Color.parseColor("#CFD8DC");
            fnKeyBg = Color.parseColor("#E0E4E8");
            dividerColor = Color.parseColor("#D5DBE0");
            textColor = Color.parseColor("#212121");
            accentColor = Color.parseColor("#558B2F");
        }

        setOrientation(VERTICAL);
        setBackgroundColor(panelBg);

        buildTopQuickBar(context);
        buildDivider(context);
        buildKeypadGrid(context);
    }

    private void buildTopQuickBar(Context context) {
        LinearLayout topBar = new LinearLayout(context);
        topBar.setOrientation(HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(fnKeyBg);
        int barHeight = dp(context, 44);
        addView(topBar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, barHeight));

        for (String sym : QUICK_BAR_SYMBOLS) {
            TextView tv = new TextView(context);
            tv.setText(sym);
            tv.setTextColor(textColor);
            tv.setTextSize(15f);
            tv.setGravity(Gravity.CENTER);
            tv.setBackground(makeKeyBackground(fnKeyBg, keyPressedBg));
            tv.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                commitText(sym);
            });
            topBar.addView(tv, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        TextView swapBtn = new TextView(context);
        swapBtn.setText("⇄");
        swapBtn.setTextColor(accentColor);
        swapBtn.setTextSize(18f);
        swapBtn.setTypeface(Typeface.DEFAULT_BOLD);
        swapBtn.setGravity(Gravity.CENTER);
        swapBtn.setBackground(makeKeyBackground(fnKeyBg, keyPressedBg));
        swapBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (swapListener != null) {
                swapListener.onSwapRequested();
            }
        });
        topBar.addView(swapBtn, new LayoutParams(dp(context, 48), ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void buildDivider(Context context) {
        View line = new View(context);
        line.setBackgroundColor(dividerColor);
        addView(line, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(context, 1))));
    }

    private void buildKeypadGrid(Context context) {
        LinearLayout grid = new LinearLayout(context);
        grid.setOrientation(VERTICAL);
        grid.setBackgroundColor(dividerColor);
        LayoutParams gridLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        addView(grid, gridLp);

        int gap = Math.max(1, dp(context, 1));

        for (int row = 0; row < 4; row++) {
            LinearLayout rowLayout = new LinearLayout(context);
            rowLayout.setOrientation(HORIZONTAL);
            LayoutParams rowLp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            if (row > 0) {
                rowLp.topMargin = gap;
            }
            grid.addView(rowLayout, rowLp);

            // Column 0: Left function key (mirrors Simeji's 記号 / ← / 123 / ⇄)
            View leftFn = createLeftFunctionKey(context, row);
            LayoutParams leftLp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            rowLayout.addView(leftFn, leftLp);

            // Columns 1..3: Center 3x4 Number / Symbol keys
            for (int col = 0; col < 3; col++) {
                final int r = row;
                final int c = col;
                TextView key = createKeyView(context, NUM_GRID[r][c], keyBg, textColor, 20f, false);
                key.setOnClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    String txt = symbolMode ? SYM_GRID[r][c] : NUM_GRID[r][c];
                    commitText(txt);
                });
                centerKeys[r][c] = key;
                LayoutParams kp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                kp.leftMargin = gap;
                rowLayout.addView(key, kp);
            }

            // Column 4: Right function key (mirrors Simeji's ⌫ / → / ␣ / ↵)
            View rightFn = createRightFunctionKey(context, row);
            LayoutParams rightLp = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            rightLp.leftMargin = gap;
            rowLayout.addView(rightFn, rightLp);
        }
    }

    private View createLeftFunctionKey(Context context, int row) {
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
                // Pressing 123 swaps the left and right keyboards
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
                TextView tv = createKeyView(context, "⇄", fnKeyBg, accentColor, 18f, true);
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
                    centerKeys[r][c].setText(symbolMode ? SYM_GRID[r][c] : NUM_GRID[r][c]);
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
