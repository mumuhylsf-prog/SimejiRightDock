package com.simeji.rightdock;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class SettingsActivity extends Activity {

    private SharedPreferences prefs;
    private boolean lsposedActive = false;

    @SuppressLint("WorldReadableFiles")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        try {
            // LSPosed hooks MODE_WORLD_READABLE when this module is enabled in LSPosed Manager.
            prefs = getSharedPreferences(PrefsConfig.PREFS_NAME, Context.MODE_WORLD_READABLE);
            lsposedActive = true;
        } catch (SecurityException e) {
            prefs = getSharedPreferences(PrefsConfig.PREFS_NAME, Context.MODE_PRIVATE);
            lsposedActive = false;
        }

        PrefsConfig current = PrefsConfig.from(prefs);
        setContentView(buildUi(current));
    }

    private View buildUi(PrefsConfig current) {
        ScrollView scrollView = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, dp(32));
        scrollView.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // 1. Module Status Banner
        TextView statusBanner = new TextView(this);
        statusBanner.setPadding(dp(12), dp(10), dp(12), dp(10));
        statusBanner.setTextSize(14f);
        if (lsposedActive) {
            statusBanner.setText("LSPosed 配置同步已就绪。\n请确保在 LSPosed 中已勾选「Simeji (com.adamrocker.android.input.simeji)」，修改配置后重新唤起键盘即生效。");
            statusBanner.setBackgroundColor(Color.parseColor("#1F2E7D32"));
            statusBanner.setTextColor(Color.parseColor("#2E7D32"));
        } else {
            statusBanner.setText("未检测到 LSPosed 激活（MODE_WORLD_READABLE 不可用）。\n请先在 LSPosed 管理器中启用本模块并勾选 Simeji，然后重启本设置页。");
            statusBanner.setBackgroundColor(Color.parseColor("#1FC62828"));
            statusBanner.setTextColor(Color.parseColor("#C62828"));
        }
        root.addView(statusBanner, marginBottom(dp(12)));

        // 2. Current Screen Info Card
        TextView screenInfo = new TextView(this);
        screenInfo.setPadding(dp(12), dp(10), dp(12), dp(10));
        screenInfo.setTextSize(13f);
        screenInfo.setBackgroundColor(Color.parseColor("#14888888"));
        screenInfo.setText(buildScreenInfoText(current));
        root.addView(screenInfo, marginBottom(dp(16)));

        // 3. Master Enable Switch
        addSectionTitle(root, "基础开关");
        Switch enableSwitch = addSwitchRow(root, "启用大屏贴靠右半侧", "开启后在大屏条件下自动将 Simeji 固定在右半侧", current.enabled);
        enableSwitch.setOnCheckedChangeListener((btn, checked) -> {
            prefs.edit().putBoolean(PrefsConfig.KEY_ENABLED, checked).apply();
            screenInfo.setText(buildScreenInfoText(PrefsConfig.from(prefs)));
        });

        // 4. Width Ratio SeekBar (30% - 80%, default 50%)
        addSectionTitle(root, "键盘宽度与边距");
        TextView widthLabel = new TextView(this);
        widthLabel.setTextSize(15f);
        widthLabel.setText("键盘宽度占比：" + current.widthPercent + "%（50% 即正好右半屏）");
        root.addView(widthLabel, marginBottom(dp(4)));

        SeekBar widthSeek = new SeekBar(this);
        widthSeek.setMax(50); // 30% .. 80%
        widthSeek.setProgress(current.widthPercent - 30);
        widthSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int pct = 30 + progress;
                widthLabel.setText("键盘宽度占比：" + pct + "%（50% 即正好右半屏）");
                if (fromUser) {
                    prefs.edit().putInt(PrefsConfig.KEY_WIDTH_PERCENT, pct).apply();
                    screenInfo.setText(buildScreenInfoText(PrefsConfig.from(prefs)));
                }
            }
        });
        root.addView(widthSeek, marginBottom(dp(12)));

        // Right Margin SeekBar (0 - 60 dp)
        TextView rightMarginLabel = new TextView(this);
        rightMarginLabel.setTextSize(15f);
        rightMarginLabel.setText("右侧边距：" + current.rightMarginDp + " dp（0 dp 为紧贴右边缘）");
        root.addView(rightMarginLabel, marginBottom(dp(4)));

        SeekBar rightMarginSeek = new SeekBar(this);
        rightMarginSeek.setMax(60);
        rightMarginSeek.setProgress(Math.min(60, current.rightMarginDp));
        rightMarginSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                rightMarginLabel.setText("右侧边距：" + progress + " dp（0 dp 为紧贴右边缘）");
                if (fromUser) {
                    prefs.edit().putInt(PrefsConfig.KEY_RIGHT_MARGIN_DP, progress).apply();
                }
            }
        });
        root.addView(rightMarginSeek, marginBottom(dp(12)));

        // Bottom Margin SeekBar (0 - 60 dp)
        TextView bottomMarginLabel = new TextView(this);
        bottomMarginLabel.setTextSize(15f);
        bottomMarginLabel.setText("底部边距：" + current.bottomMarginDp + " dp（0 dp 为紧贴底部）");
        root.addView(bottomMarginLabel, marginBottom(dp(4)));

        SeekBar bottomMarginSeek = new SeekBar(this);
        bottomMarginSeek.setMax(60);
        bottomMarginSeek.setProgress(Math.min(60, current.bottomMarginDp));
        bottomMarginSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                bottomMarginLabel.setText("底部边距：" + progress + " dp（0 dp 为紧贴底部）");
                if (fromUser) {
                    prefs.edit().putInt(PrefsConfig.KEY_BOTTOM_MARGIN_DP, progress).apply();
                }
            }
        });
        root.addView(bottomMarginSeek, marginBottom(dp(16)));

        // 5. Large-Screen Trigger Condition
        addSectionTitle(root, "大屏触发条件");
        Spinner triggerSpinner = new Spinner(this);
        String[] triggerOptions = new String[]{
                "仅大屏/折叠屏展开 (最小宽度 sw >= 阈值)",
                "大屏或普通手机横屏 (当前宽度 w >= 阈值)",
                "始终贴靠右半侧 (忽略屏幕尺寸，方便测试)"
        };
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item, triggerOptions);
        triggerSpinner.setAdapter(adapter);
        triggerSpinner.setSelection(Math.max(0, Math.min(2, current.triggerMode)));
        triggerSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                prefs.edit().putInt(PrefsConfig.KEY_TRIGGER_MODE, position).apply();
                screenInfo.setText(buildScreenInfoText(PrefsConfig.from(prefs)));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        root.addView(triggerSpinner, marginBottom(dp(10)));

        // Threshold dp SeekBar (400 - 900 dp, step 20)
        TextView thresholdLabel = new TextView(this);
        thresholdLabel.setTextSize(15f);
        thresholdLabel.setText("大屏判定阈值：" + current.thresholdDp + " dp（折叠屏展开通常为 600~840 dp）");
        root.addView(thresholdLabel, marginBottom(dp(4)));

        SeekBar thresholdSeek = new SeekBar(this);
        thresholdSeek.setMax(25); // 400 + 25*20 = 900
        int initialSteps = Math.max(0, Math.min(25, (current.thresholdDp - 400) / 20));
        thresholdSeek.setProgress(initialSteps);
        thresholdSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int dpVal = 400 + progress * 20;
                thresholdLabel.setText("大屏判定阈值：" + dpVal + " dp（折叠屏展开通常为 600~840 dp）");
                if (fromUser) {
                    prefs.edit().putInt(PrefsConfig.KEY_THRESHOLD_DP, dpVal).apply();
                    screenInfo.setText(buildScreenInfoText(PrefsConfig.from(prefs)));
                }
            }
        });
        root.addView(thresholdSeek, marginBottom(dp(16)));

        // 6. Compatibility & Advanced Switches
        addSectionTitle(root, "兼容性与高级选项");

        Switch spoofSwitch = addSwitchRow(
                root,
                "伪装输入法屏幕宽度（推荐开启）",
                "让 Simeji 按右半屏宽度重新排版按键，避免键盘右半截被裁切；若出现异常缩放可尝试关闭",
                current.spoofDisplayWidth);
        spoofSwitch.setOnCheckedChangeListener((btn, checked) ->
                prefs.edit().putBoolean(PrefsConfig.KEY_SPOOF_DISPLAY_WIDTH, checked).apply());

        Switch floatingSwitch = addSwitchRow(
                root,
                "悬浮模式（不顶起下方页面）",
                "关闭时下方应用正常上移避让键盘；开启时键盘直接浮在右下角，左半侧页面位置不变",
                current.floatingNoPush);
        floatingSwitch.setOnCheckedChangeListener((btn, checked) ->
                prefs.edit().putBoolean(PrefsConfig.KEY_FLOATING_NO_PUSH, checked).apply());

        Switch debugSwitch = addSwitchRow(
                root,
                "输出调试日志到 LSPosed",
                "排查机型适配问题时开启，可在 LSPosed 日志查看窗口尺寸与触摸区域",
                current.debugLog);
        debugSwitch.setOnCheckedChangeListener((btn, checked) -> {
            prefs.edit().putBoolean(PrefsConfig.KEY_DEBUG_LOG, checked).apply();
            Toast.makeText(this, checked ? "已开启调试日志" : "已关闭调试日志", Toast.LENGTH_SHORT).show();
        });

        // 7. Quick Test Input Box
        addSectionTitle(root, "实时测试区");
        EditText testInput = new EditText(this);
        testInput.setHint("点击此处唤起 Simeji，直接测试大屏右靠效果...");
        testInput.setInputType(InputType.TYPE_CLASS_TEXT);
        root.addView(testInput, marginBottom(dp(12)));

        return scrollView;
    }

    private String buildScreenInfoText(PrefsConfig cfg) {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float density = dm.density > 0 ? dm.density : 1f;
        int wPx = dm.widthPixels;
        int hPx = dm.heightPixels;
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Rect b = wm.getMaximumWindowMetrics().getBounds();
                wPx = b.width();
                hPx = b.height();
            } else {
                Point p = new Point();
                Display d = wm.getDefaultDisplay();
                if (d != null) {
                    d.getRealSize(p);
                    wPx = p.x;
                    hPx = p.y;
                }
            }
        }
        int wDp = Math.round(wPx / density);
        int swDp = Math.round(Math.min(wPx, hPx) / density);
        boolean willTrigger;
        if (!cfg.enabled) {
            willTrigger = false;
        } else if (cfg.triggerMode == PrefsConfig.TRIGGER_ALWAYS) {
            willTrigger = true;
        } else if (cfg.triggerMode == PrefsConfig.TRIGGER_CURRENT_WIDTH) {
            willTrigger = wDp >= cfg.thresholdDp;
        } else {
            willTrigger = swDp >= cfg.thresholdDp;
        }
        int targetPx = Math.round(wPx * cfg.getWidthRatio());
        return "当前屏幕：" + wPx + "×" + hPx + " px（宽 " + wDp + " dp，最小宽 " + swDp + " dp）\n"
                + "当前状态：" + (willTrigger ? ("已命中大屏条件 → 目标宽度 " + targetPx + " px") : "未命中大屏条件（保持全宽）");
    }

    private void addSectionTitle(LinearLayout root, String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.parseColor("#1976D2"));
        LinearLayout.LayoutParams lp = marginBottom(dp(8));
        lp.topMargin = dp(8);
        root.addView(tv, lp);
    }

    private Switch addSwitchRow(LinearLayout root, String title, String subtitle, boolean checked) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(15f);
        textCol.addView(titleView);

        TextView subView = new TextView(this);
        subView.setText(subtitle);
        subView.setTextSize(12f);
        subView.setAlpha(0.72f);
        textCol.addView(subView);

        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textLp.rightMargin = dp(12);
        row.addView(textCol, textLp);

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        row.addView(sw);

        root.addView(row, marginBottom(dp(12)));
        return sw;
    }

    private LinearLayout.LayoutParams marginBottom(int bottomPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = bottomPx;
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onStartTrackingTouch(SeekBar seekBar) {
        }

        @Override
        public void onStopTrackingTouch(SeekBar seekBar) {
        }
    }
}
