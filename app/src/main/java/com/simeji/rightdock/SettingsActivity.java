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
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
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
        root.setPadding(pad, pad, pad, dp(40));
        scrollView.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // 1. Status Banner
        TextView statusBanner = new TextView(this);
        statusBanner.setPadding(dp(12), dp(10), dp(12), dp(10));
        statusBanner.setTextSize(14f);
        if (lsposedActive) {
            statusBanner.setText("LSPosed 配置同步已就绪（v1.3.0 8列双键盘模式）。\n两侧功能栏置外、中间双九宫格、等高对齐；横屏与外屏保持系统默认。");
            statusBanner.setBackgroundColor(Color.parseColor("#1F2E7D32"));
            statusBanner.setTextColor(Color.parseColor("#4CAF50"));
        } else {
            statusBanner.setText("未检测到 LSPosed 激活。\n请先在 LSPosed 管理器中启用本模块并勾选 Simeji，然后重启本设置页。");
            statusBanner.setBackgroundColor(Color.parseColor("#1FC62828"));
            statusBanner.setTextColor(Color.parseColor("#EF5350"));
        }
        root.addView(statusBanner, marginBottom(dp(12)));

        // 2. Screen Info Card
        TextView screenInfo = new TextView(this);
        screenInfo.setPadding(dp(12), dp(10), dp(12), dp(10));
        screenInfo.setTextSize(13f);
        screenInfo.setBackgroundColor(Color.parseColor("#14888888"));
        screenInfo.setText(buildScreenInfoText(current));
        root.addView(screenInfo, marginBottom(dp(16)));

        // 3. Core Dual-Keyboard Controls
        addSectionTitle(root, "左右双键盘设置");

        Switch enableSwitch = addSwitchRow(
                root,
                "启用大屏左右双键盘",
                "大屏竖屏展开时启用（一侧 Simeji 九键 + 另一侧原生数字与功能键盘）；横屏自动使用系统默认",
                current.enabled);
        enableSwitch.setOnCheckedChangeListener((btn, checked) -> {
            prefs.edit().putBoolean(PrefsConfig.KEY_ENABLED, checked).apply();
            screenInfo.setText(buildScreenInfoText(PrefsConfig.from(prefs)));
        });

        Switch defaultRightSwitch = addSwitchRow(
                root,
                "默认将 Simeji 放在右侧（关闭则在左侧）",
                "关闭时：左 Simeji 九键 + 右数字键盘（按键弹窗零偏移）；开启时：左数字键盘 + 右 Simeji 九键",
                current.defaultSimejiOnRight);
        defaultRightSwitch.setOnCheckedChangeListener((btn, checked) ->
                prefs.edit().putBoolean(PrefsConfig.KEY_DEFAULT_SIMEJI_ON_RIGHT, checked).apply());

        Switch swap123Switch = addSwitchRow(
                root,
                "按 Simeji 的「123」键直接交换左右键盘",
                "开启后，点任意一侧的「123」或顶部「⇄」都可直接互换左右两半键盘",
                current.swapOnSimeji123);
        swap123Switch.setOnCheckedChangeListener((btn, checked) ->
                prefs.edit().putBoolean(PrefsConfig.KEY_SWAP_ON_SIMEJI_123, checked).apply());

        // 4. Appearance & Font Scale
        addSectionTitle(root, "字体、圆角与底栏");

        TextView fontLabel = new TextView(this);
        fontLabel.setTextSize(15f);
        fontLabel.setText("Simeji 按键字体缩放：" + current.fontScalePercent + "%（默认 65%，与右侧数字键盘齐平）");
        root.addView(fontLabel, marginBottom(dp(4)));

        SeekBar fontSeek = new SeekBar(this);
        fontSeek.setMax(65); // 45 .. 110
        fontSeek.setProgress(Math.max(0, Math.min(65, current.fontScalePercent - 45)));
        fontSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int pct = 45 + progress;
                fontLabel.setText("Simeji 按键字体缩放：" + pct + "%（默认 65%，与右侧数字键盘齐平）");
                if (fromUser) {
                    prefs.edit().putInt(PrefsConfig.KEY_FONT_SCALE_PERCENT, pct).apply();
                }
            }
        });
        root.addView(fontSeek, marginBottom(dp(12)));

        TextView cornerLabel = new TextView(this);
        cornerLabel.setTextSize(15f);
        cornerLabel.setText("键盘顶部圆角：" + current.cornerRadiusDp + " dp（0 dp 为直角）");
        root.addView(cornerLabel, marginBottom(dp(4)));

        SeekBar cornerSeek = new SeekBar(this);
        cornerSeek.setMax(28);
        cornerSeek.setProgress(Math.min(28, current.cornerRadiusDp));
        cornerSeek.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                cornerLabel.setText("键盘顶部圆角：" + progress + " dp（0 dp 为直角）");
                if (fromUser) {
                    prefs.edit().putInt(PrefsConfig.KEY_CORNER_RADIUS_DP, progress).apply();
                }
            }
        });
        root.addView(cornerSeek, marginBottom(dp(12)));

        Switch blendNavSwitch = addSwitchRow(
                root,
                "优化底部原生黑条（保留导航栏与切键盘按钮）",
                "将原生底部导航栏纯黑底色融合为与键盘一致的深灰/浅灰",
                current.blendNavBar);
        blendNavSwitch.setOnCheckedChangeListener((btn, checked) ->
                prefs.edit().putBoolean(PrefsConfig.KEY_BLEND_NAV_BAR, checked).apply());

        // 5. Threshold & Compatibility
        addSectionTitle(root, "大屏阈值与兼容性");

        TextView thresholdLabel = new TextView(this);
        thresholdLabel.setTextSize(15f);
        thresholdLabel.setText("大屏判定阈值：" + current.thresholdDp + " dp（折叠屏展开通常为 600~840 dp）");
        root.addView(thresholdLabel, marginBottom(dp(4)));

        SeekBar thresholdSeek = new SeekBar(this);
        thresholdSeek.setMax(25); // 400 .. 900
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
        root.addView(thresholdSeek, marginBottom(dp(12)));

        Switch spoofSwitch = addSwitchRow(
                root,
                "伪装输入法屏幕宽度（推荐开启）",
                "让 Simeji 按半屏宽度精准排版，避免按键裁切与平板超大资源错配",
                current.spoofDisplayWidth);
        spoofSwitch.setOnCheckedChangeListener((btn, checked) ->
                prefs.edit().putBoolean(PrefsConfig.KEY_SPOOF_DISPLAY_WIDTH, checked).apply());

        Switch debugSwitch = addSwitchRow(
                root,
                "输出调试日志到 LSPosed",
                "排查问题时开启，可在 LSPosed 日志查看 [SimejiRightDock] 输出",
                current.debugLog);
        debugSwitch.setOnCheckedChangeListener((btn, checked) -> {
            prefs.edit().putBoolean(PrefsConfig.KEY_DEBUG_LOG, checked).apply();
            Toast.makeText(this, checked ? "已开启调试日志" : "已关闭调试日志", Toast.LENGTH_SHORT).show();
        });

        // 6. Test Box
        addSectionTitle(root, "实时测试区");
        EditText testInput = new EditText(this);
        testInput.setHint("点击此处唤起 Simeji，测试左右双键盘与「123」交换...");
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
        boolean isLandscape = wPx > hPx;
        boolean willTrigger = cfg.enabled && !isLandscape && swDp >= cfg.thresholdDp;
        String status = !cfg.enabled
                ? "模块已关闭"
                : (isLandscape
                ? "当前横屏 → 自动使用系统默认"
                : (willTrigger
                ? ("已命中大屏竖屏 → 启用左右双键盘（每侧 " + (wPx / 2) + " px）")
                : "未命中大屏阈值（外屏保持全宽）"));
        return "当前屏幕：" + wPx + "×" + hPx + " px（宽 " + wDp + " dp，最小宽 " + swDp + " dp）\n"
                + "当前状态：" + status;
    }

    private void addSectionTitle(LinearLayout root, String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.parseColor("#42A5F5"));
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
