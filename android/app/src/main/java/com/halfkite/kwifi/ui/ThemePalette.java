package com.halfkite.kwifi.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import com.halfkite.kwifi.core.ConfigStore;

public final class ThemePalette {
    public final boolean dark;
    public final int bg;
    public final int card;
    public final int panel;
    public final int panelAlt;
    public final int stroke;
    public final int strokeStrong;

    public final int text;
    public final int text2;
    public final int muted;

    public final int primary;
    public final int primaryInk;

    public final int ok;
    public final int okBg;
    public final int okInk;

    public final int down;
    public final int downFill;
    public final int up;
    public final int upFill;

    public final int warn;
    public final int warnBg;
    public final int warnInk;

    public final int danger;
    public final int dangerBg;
    public final int dangerInk;

    public final int ripple;

    private ThemePalette(boolean dark) {
        this.dark = dark;
        if (dark) {
            bg = 0xFF0B0D10;
            card = 0xFF14171C;
            panel = 0xFF1B1F27;
            panelAlt = 0xFF222731;
            stroke = 0xFF232832;
            strokeStrong = 0xFF323947;
            text = 0xFFF2F4F7;
            text2 = 0xFF98A2B3;
            muted = 0xFF7C8798;
            primary = 0xFFF2F4F7;
            primaryInk = 0xFF0B0D10;
            ok = 0xFF10B981;
            okBg = 0x2410B981;
            okInk = 0xFF34D399;
            down = 0xFF3B82F6;
            downFill = 0x243B82F6;
            up = 0xFF14B8A6;
            upFill = 0x2214B8A6;
            warn = 0xFFF59E0B;
            warnBg = 0x24F59E0B;
            warnInk = 0xFFFBBF24;
            danger = 0xFFEF4444;
            dangerBg = 0x24EF4444;
            dangerInk = 0xFFF87171;
            ripple = 0x26FFFFFF;
        } else {
            bg = 0xFFF5F6F8;
            card = 0xFFFFFFFF;
            panel = 0xFFF2F4F7;
            panelAlt = 0xFFE9ECEF;
            stroke = 0xFFE4E7EC;
            strokeStrong = 0xFFD0D5DD;
            text = 0xFF101828;
            text2 = 0xFF475467;
            muted = 0xFF667085;
            primary = 0xFF101828;
            primaryInk = 0xFFFFFFFF;
            ok = 0xFF059669;
            okBg = 0x1A059669;
            okInk = 0xFF047857;
            down = 0xFF2563EB;
            downFill = 0x1A2563EB;
            up = 0xFF0D9488;
            upFill = 0x180D9488;
            warn = 0xFFD97706;
            warnBg = 0x1AD97706;
            warnInk = 0xFFB45309;
            danger = 0xFFDC2626;
            dangerBg = 0x18DC2626;
            dangerInk = 0xFFB91C1C;
            ripple = 0x14101828;
        }
    }

    public static ThemePalette resolve(Context ctx, String themeMode) {
        boolean isDark;
        if (ConfigStore.THEME_DARK.equals(themeMode)) {
            isDark = true;
        } else if (ConfigStore.THEME_LIGHT.equals(themeMode)) {
            isDark = false;
        } else {
            int night = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            isDark = (night == Configuration.UI_MODE_NIGHT_YES);
        }
        return new ThemePalette(isDark);
    }

    public static int dp(Context ctx, float dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    public GradientDrawable roundRect(Context ctx, int fillColor, int strokeColor, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(ctx, radiusDp));
        if (strokeColor != 0) {
            d.setStroke(Math.max(1, dp(ctx, 1f)), strokeColor);
        }
        return d;
    }

    public Drawable clickableRoundRect(Context ctx, int fillColor, int strokeColor, float radiusDp) {
        GradientDrawable base = roundRect(ctx, fillColor, strokeColor, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(ripple), base, null);
    }
}
