package com.simeji.rightdock;

import android.content.SharedPreferences;
import de.robv.android.xposed.XSharedPreferences;

public final class PrefsConfig {

    public static final String MODULE_PACKAGE = "com.simeji.rightdock";
    public static final String PREFS_NAME = "simeji_right_dock_prefs";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_THRESHOLD_DP = "threshold_dp";
    public static final String KEY_DEFAULT_SIMEJI_ON_RIGHT = "default_simeji_on_right";
    public static final String KEY_SWAP_ON_SIMEJI_123 = "swap_on_simeji_123";
    public static final String KEY_SPOOF_DISPLAY_WIDTH = "spoof_display_width";
    public static final String KEY_BLEND_NAV_BAR = "blend_nav_bar";
    public static final String KEY_CORNER_RADIUS_DP = "corner_radius_dp";
    public static final String KEY_FONT_SCALE_PERCENT = "font_scale_percent";
    public static final String KEY_DEBUG_LOG = "debug_log";

    public static final boolean DEFAULT_ENABLED = true;
    public static final int DEFAULT_THRESHOLD_DP = 600;
    /** Default false: Simeji Kana on LEFT, Native Numpad + Function keys on RIGHT. */
    public static final boolean DEFAULT_SIMEJI_ON_RIGHT = false;
    public static final boolean DEFAULT_SWAP_ON_SIMEJI_123 = true;
    public static final boolean DEFAULT_SPOOF_DISPLAY_WIDTH = true;
    public static final boolean DEFAULT_BLEND_NAV_BAR = true;
    public static final int DEFAULT_CORNER_RADIUS_DP = 16;
    public static final int DEFAULT_FONT_SCALE_PERCENT = 82;
    public static final boolean DEFAULT_DEBUG_LOG = false;

    public final boolean enabled;
    public final int thresholdDp;
    public final boolean defaultSimejiOnRight;
    public final boolean swapOnSimeji123;
    public final boolean spoofDisplayWidth;
    public final boolean blendNavBar;
    public final int cornerRadiusDp;
    public final int fontScalePercent;
    public final boolean debugLog;

    public PrefsConfig(
            boolean enabled,
            int thresholdDp,
            boolean defaultSimejiOnRight,
            boolean swapOnSimeji123,
            boolean spoofDisplayWidth,
            boolean blendNavBar,
            int cornerRadiusDp,
            int fontScalePercent,
            boolean debugLog) {
        this.enabled = enabled;
        this.thresholdDp = clamp(thresholdDp, 360, 1200);
        this.defaultSimejiOnRight = defaultSimejiOnRight;
        this.swapOnSimeji123 = swapOnSimeji123;
        this.spoofDisplayWidth = spoofDisplayWidth;
        this.blendNavBar = blendNavBar;
        this.cornerRadiusDp = clamp(cornerRadiusDp, 0, 28);
        this.fontScalePercent = clamp(fontScalePercent, 60, 115);
        this.debugLog = debugLog;
    }

    public float getFontScale() {
        return fontScalePercent / 100f;
    }

    public static PrefsConfig defaults() {
        return new PrefsConfig(
                DEFAULT_ENABLED,
                DEFAULT_THRESHOLD_DP,
                DEFAULT_SIMEJI_ON_RIGHT,
                DEFAULT_SWAP_ON_SIMEJI_123,
                DEFAULT_SPOOF_DISPLAY_WIDTH,
                DEFAULT_BLEND_NAV_BAR,
                DEFAULT_CORNER_RADIUS_DP,
                DEFAULT_FONT_SCALE_PERCENT,
                DEFAULT_DEBUG_LOG);
    }

    public static PrefsConfig from(SharedPreferences sp) {
        if (sp == null) {
            return defaults();
        }
        return new PrefsConfig(
                sp.getBoolean(KEY_ENABLED, DEFAULT_ENABLED),
                sp.getInt(KEY_THRESHOLD_DP, DEFAULT_THRESHOLD_DP),
                sp.getBoolean(KEY_DEFAULT_SIMEJI_ON_RIGHT, DEFAULT_SIMEJI_ON_RIGHT),
                sp.getBoolean(KEY_SWAP_ON_SIMEJI_123, DEFAULT_SWAP_ON_SIMEJI_123),
                sp.getBoolean(KEY_SPOOF_DISPLAY_WIDTH, DEFAULT_SPOOF_DISPLAY_WIDTH),
                sp.getBoolean(KEY_BLEND_NAV_BAR, DEFAULT_BLEND_NAV_BAR),
                sp.getInt(KEY_CORNER_RADIUS_DP, DEFAULT_CORNER_RADIUS_DP),
                sp.getInt(KEY_FONT_SCALE_PERCENT, DEFAULT_FONT_SCALE_PERCENT),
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
