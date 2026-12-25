package com.simeji.rightdock;

import android.content.SharedPreferences;
import de.robv.android.xposed.XSharedPreferences;

public final class PrefsConfig {

    public static final String MODULE_PACKAGE = "com.simeji.rightdock";
    public static final String PREFS_NAME = "simeji_right_dock_prefs";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_THRESHOLD_DP = "threshold_dp";
    public static final String KEY_DEFAULT_KANA_ON_RIGHT = "default_kana_on_right";
    public static final String KEY_SWAP_ON_123 = "swap_on_123";
    public static final String KEY_SHOW_SWAP_BUTTON = "show_swap_button";
    public static final String KEY_BLEND_NAV_BAR = "blend_nav_bar";
    public static final String KEY_CORNER_RADIUS_DP = "corner_radius_dp";
    public static final String KEY_FONT_SCALE_PERCENT = "font_scale_percent";
    public static final String KEY_CENTER_GAP_DP = "center_gap_dp";
    public static final String KEY_DEBUG_LOG = "debug_log";

    public static final boolean DEFAULT_ENABLED = true;
    public static final int DEFAULT_THRESHOLD_DP = 600;
    /** Default false: Left = Kana/English 3x4, Right = Number 3x4. */
    public static final boolean DEFAULT_KANA_ON_RIGHT = false;
    public static final boolean DEFAULT_SWAP_ON_123 = true;
    public static final boolean DEFAULT_SHOW_SWAP_BUTTON = true;
    public static final boolean DEFAULT_BLEND_NAV_BAR = true;
    public static final int DEFAULT_CORNER_RADIUS_DP = 16;
    public static final int DEFAULT_FONT_SCALE_PERCENT = 72;
    public static final int DEFAULT_CENTER_GAP_DP = 2;
    public static final boolean DEFAULT_DEBUG_LOG = false;

    public final boolean enabled;
    public final int thresholdDp;
    public final boolean defaultKanaOnRight;
    public final boolean swapOn123;
    public final boolean showSwapButton;
    public final boolean blendNavBar;
    public final int cornerRadiusDp;
    public final int fontScalePercent;
    public final int centerGapDp;
    public final boolean debugLog;

    public PrefsConfig(
            boolean enabled,
            int thresholdDp,
            boolean defaultKanaOnRight,
            boolean swapOn123,
            boolean showSwapButton,
            boolean blendNavBar,
            int cornerRadiusDp,
            int fontScalePercent,
            int centerGapDp,
            boolean debugLog) {
        this.enabled = enabled;
        this.thresholdDp = clamp(thresholdDp, 360, 1200);
        this.defaultKanaOnRight = defaultKanaOnRight;
        this.swapOn123 = swapOn123;
        this.showSwapButton = showSwapButton;
        this.blendNavBar = blendNavBar;
        this.cornerRadiusDp = clamp(cornerRadiusDp, 0, 28);
        this.fontScalePercent = clamp(fontScalePercent, 45, 110);
        this.centerGapDp = clamp(centerGapDp, 0, 24);
        this.debugLog = debugLog;
    }

    public float getFontScale() {
        return fontScalePercent / 100f;
    }

    public static PrefsConfig defaults() {
        return new PrefsConfig(
                DEFAULT_ENABLED,
                DEFAULT_THRESHOLD_DP,
                DEFAULT_KANA_ON_RIGHT,
                DEFAULT_SWAP_ON_123,
                DEFAULT_SHOW_SWAP_BUTTON,
                DEFAULT_BLEND_NAV_BAR,
                DEFAULT_CORNER_RADIUS_DP,
                DEFAULT_FONT_SCALE_PERCENT,
                DEFAULT_CENTER_GAP_DP,
                DEFAULT_DEBUG_LOG);
    }

    public static PrefsConfig from(SharedPreferences sp) {
        if (sp == null) {
            return defaults();
        }
        return new PrefsConfig(
                sp.getBoolean(KEY_ENABLED, DEFAULT_ENABLED),
                sp.getInt(KEY_THRESHOLD_DP, DEFAULT_THRESHOLD_DP),
                sp.getBoolean(KEY_DEFAULT_KANA_ON_RIGHT, DEFAULT_KANA_ON_RIGHT),
                sp.getBoolean(KEY_SWAP_ON_123, DEFAULT_SWAP_ON_123),
                sp.getBoolean(KEY_SHOW_SWAP_BUTTON, DEFAULT_SHOW_SWAP_BUTTON),
                sp.getBoolean(KEY_BLEND_NAV_BAR, DEFAULT_BLEND_NAV_BAR),
                sp.getInt(KEY_CORNER_RADIUS_DP, DEFAULT_CORNER_RADIUS_DP),
                sp.getInt(KEY_FONT_SCALE_PERCENT, DEFAULT_FONT_SCALE_PERCENT),
                sp.getInt(KEY_CENTER_GAP_DP, DEFAULT_CENTER_GAP_DP),
                sp.getBoolean(KEY_DEBUG_LOG, DEFAULT_DEBUG_LOG));
    }

    public static PrefsConfig reload(XSharedPreferences xsp) {
        if (xsp == null) {
            return defaults();
        }
        try {
            xsp.reload();
        } catch (Throwable ignored) {
        }
        return from(xsp);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
