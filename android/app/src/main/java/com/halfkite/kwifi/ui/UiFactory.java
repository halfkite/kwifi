package com.halfkite.kwifi.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

public final class UiFactory {
    private UiFactory() {}

    public static LinearLayout card(Context ctx, ThemePalette p) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        int pad = ThemePalette.dp(ctx, 16);
        ll.setPadding(pad, pad, pad, pad);
        ll.setBackground(p.roundRect(ctx, p.card, p.stroke, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = ThemePalette.dp(ctx, 12);
        ll.setLayoutParams(lp);
        return ll;
    }

    public static TextView title(Context ctx, String text, ThemePalette p, float sp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(p.text);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    public static TextView muted(Context ctx, String text, ThemePalette p, float sp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(p.muted);
        return tv;
    }

    public static TextView badge(Context ctx, String text, int bg, int fg) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(11);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(fg);
        int ph = ThemePalette.dp(ctx, 8);
        int pv = ThemePalette.dp(ctx, 3);
        tv.setPadding(ph, pv, ph, pv);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(ThemePalette.dp(ctx, 99));
        tv.setBackground(d);
        return tv;
    }

    public static void styleBadge(Context ctx, TextView tv, String text, int bg, int fg) {
        tv.setText(text);
        tv.setTextColor(fg);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(ThemePalette.dp(ctx, 99));
        tv.setBackground(d);
    }

    public static TextView button(Context ctx, String text, int fill, int stroke, int ink, ThemePalette p) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(ink);
        tv.setGravity(Gravity.CENTER);
        int ph = ThemePalette.dp(ctx, 14);
        int pv = ThemePalette.dp(ctx, 9);
        tv.setPadding(ph, pv, ph, pv);
        tv.setBackground(p.clickableRoundRect(ctx, fill, stroke, 9));
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    public static Switch styledSwitch(Context ctx, ThemePalette p) {
        Switch sw = new Switch(ctx);
        sw.setShowText(false);
        styleSwitchTracks(ctx, sw, p);
        return sw;
    }

    public static void styleSwitchTracks(Context ctx, Switch sw, ThemePalette p) {
        int r = ThemePalette.dp(ctx, 12);
        GradientDrawable trackOff = new GradientDrawable();
        trackOff.setColor(p.panelAlt);
        trackOff.setStroke(ThemePalette.dp(ctx, 1), p.strokeStrong);
        trackOff.setCornerRadius(r);
        trackOff.setSize(ThemePalette.dp(ctx, 42), ThemePalette.dp(ctx, 24));

        GradientDrawable trackOn = new GradientDrawable();
        trackOn.setColor(p.ok);
        trackOn.setCornerRadius(r);
        trackOn.setSize(ThemePalette.dp(ctx, 42), ThemePalette.dp(ctx, 24));

        StateListDrawable tracks = new StateListDrawable();
        tracks.addState(new int[]{android.R.attr.state_checked}, trackOn);
        tracks.addState(new int[]{}, trackOff);
        sw.setTrackDrawable(tracks);

        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(Color.WHITE);
        int sz = ThemePalette.dp(ctx, 18);
        thumb.setSize(sz, sz);
        thumb.setStroke(ThemePalette.dp(ctx, 2), Color.TRANSPARENT);
        sw.setThumbDrawable(thumb);
    }

    public static View divider(Context ctx, ThemePalette p) {
        View v = new View(ctx);
        v.setBackgroundColor(p.stroke);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ThemePalette.dp(ctx, 1)));
        v.setLayoutParams(lp);
        return v;
    }

    public static void setTabular(TextView tv) {
        tv.setFontFeatureSettings("tnum");
    }
}
