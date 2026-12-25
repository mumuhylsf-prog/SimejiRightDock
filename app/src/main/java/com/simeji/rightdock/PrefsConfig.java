package com.simeji.rightdock;

import android.content.SharedPreferences;
import de.robv.android.xposed.XSharedPreferences;

public final class PrefsConfig {

    public static final String MODULE_PACKAGE = "com.simeji.rightdock";
    public static final String PREFS_NAME = "simeji_right_dock_prefs";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_WIDTH_PERCENT = "width_percent";
    public static final String KEY_TRIGGER_MODE = "trigger_mode";
    public static final String KEY_THRESHOLD_DP = "threshold_dp";
    public static final String KEY_RIGHT_MARGIN_DP = "right_margin_dp";
    public static final String KEY_BOTTOM_MARGIN_DP = "bottom_margin_dp";
    public static final String KEY_SPOOF_DISPLAY_WIDTH = "spoof_display_width";
    public static final String KEY_FLOATING_NO_PUSH = "floating_no_push";
    public static final String KEY_BLEND_NAV_BAR = "blend_nav_bar";
    public static final String KEY_DUAL_SCREEN_RIGHT_DOCK = "dual_screen_right_dock";
    public static final String KEY_CORNER_RADIUS_DP = "corner_radius_dp";
    public static final String KEY_FONT_SCALE_PERCENT = "font_scale_percent";
    public static final String KEY_DEBUG_LOG = "debug_log";

    /** Trigger only when smallestScreenWidthDp >= thresholdDp (unfolded foldables / tablets). */
    public static final int TRIGGER_SMALLEST_WIDTH = 0;
    /** Trigger whenever current screenWidthDp >= thresholdDp (foldables / tablets / phone landscape). */
    public static final int TRIGGER_CURRENT_WIDTH = 1;
    /** Always dock to right half regardless of screen size. */
    public static final int TRIGGER_ALWAYS = 2;

    public static final boolean DEFAULT_ENABLED = true;
    public static final int DEFAULT_WIDTH_PERCENT = 50;
    public static final int DEFAULT_TRIGGER_MODE = TRIGGER_SMALLEST_WIDTH;
    public static final int DEFAULT_THRESHOLD_DP = 600;
    public static final int DEFAULT_RIGHT_MARGIN_DP = 0;
    public static final int DEFAULT_BOTTOM_MARGIN_DP = 0;
    public static final boolean DEFAULT_SPOOF_DISPLAY_WIDTH = true;
    /** Default true to prevent full-screen pages from clipping/pushing on the left half. */
    public static final boolean DEFAULT_FLOATING_NO_PUSH = true;
    /** Default true to blend the native bottom IME nav bar with Simeji's keyboard color without removing it. */
    public static final boolean DEFAULT_BLEND_NAV_BAR = true;
    /** Default true to keep Simeji docked to the right screen even in split-screen / dual-screen mode. */
    public static final boolean DEFAULT_DUAL_SCREEN_RIGHT_DOCK = true;
    /** Top corner radius in dp for the docked keyboard panel. */
    public static final int DEFAULT_CORNER_RADIUS_DP = 16;
    /** Font scale percentage when docked on large screens (default 82% to avoid oversized tablet glyphs). */
    public static final int DEFAULT_FONT_SCALE_PERCENT = 82;
    public static final boolean DEFAULT_DEBUG_LOG = false;

    public final boolean enabled;
    public final int widthPercent;
    public final int triggerMode;
    public final int thresholdDp;
    public final int rightMarginDp;
    public final int bottomMarginDp;
    public final boolean spoofDisplayWidth;
    public final boolean floatingNoPush;
    public final boolean blendNavBar;
    public final boolean dualScreenRightDock;
    public final int cornerRadiusDp;
    public final int fontScalePercent;
    public final boolean debugLog;

    public PrefsConfig(
            boolean enabled,
            int widthPercent,
            int triggerMode,
            int thresholdDp,
            int rightMarginDp,
            int bottomMarginDp,
            boolean spoofDisplayWidth,
            boolean floatingNoPush,
            boolean blendNavBar,
            boolean dualScreenRightDock,
            int cornerRadiusDp,
            int fontScalePercent,
            boolean debugLog) {
        this.enabled = enabled;
        this.widthPercent = clamp(widthPercent, 30, 80);
        this.triggerMode = triggerMode;
        this.thresholdDp = clamp(thresholdDp, 360, 1200);
        this.rightMarginDp = clamp(rightMarginDp, 0, 100);
        this.bottomMarginDp = clamp(bottomMarginDp, 0, 100);
        this.spoofDisplayWidth = spoofDisplayWidth;
        this.floatingNoPush = floatingNoPush;
        this.blendNavBar = blendNavBar;
        this.dualScreenRightDock = dualScreenRightDock;
        this.cornerRadiusDp = clamp(cornerRadiusDp, 0, 28);
        this.fontScalePercent = clamp(fontScalePercent, 60, 115);
        this.debugLog = debugLog;
    }

    public float getWidthRatio() {
        return widthPercent / 100f;
    }

    public float getFontScale() {
        return fontScalePercent / 100f;
    }

    public static PrefsConfig defaults() {
        return new PrefsConfig(
                DEFAULT_ENABLED,
                DEFAULT_WIDTH_PERCENT,
                DEFAULT_TRIGGER_MODE,
                DEFAULT_THRESHOLD_DP,
                DEFAULT_RIGHT_MARGIN_DP,
                DEFAULT_BOTTOM_MARGIN_DP,
                DEFAULT_SPOOF_DISPLAY_WIDTH,
                DEFAULT_FLOATING_NO_PUSH,
                DEFAULT_BLEND_NAV_BAR,
                DEFAULT_DUAL_SCREEN_RIGHT_DOCK,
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
                sp.getInt(KEY_WIDTH_PERCENT, DEFAULT_WIDTH_PERCENT),
                sp.getInt(KEY_TRIGGER_MODE, DEFAULT_TRIGGER_MODE),
                sp.getInt(KEY_THRESHOLD_DP, DEFAULT_THRESHOLD_DP),
                sp.getInt(KEY_RIGHT_MARGIN_DP, DEFAULT_RIGHT_MARGIN_DP),
                sp.getInt(KEY_BOTTOM_MARGIN_DP, DEFAULT_BOTTOM_MARGIN_DP),
                sp.getBoolean(KEY_SPOOF_DISPLAY_WIDTH, DEFAULT_SPOOF_DISPLAY_WIDTH),
                sp.getBoolean(KEY_FLOATING_NO_PUSH, DEFAULT_FLOATING_NO_PUSH),
                sp.getBoolean(KEY_BLEND_NAV_BAR, DEFAULT_BLEND_NAV_BAR),
                sp.getBoolean(KEY_DUAL_SCREEN_RIGHT_DOCK, DEFAULT_DUAL_SCREEN_RIGHT_DOCK),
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
