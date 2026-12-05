package com.halfkite.kwifi.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import com.halfkite.kwifi.core.HotspotEngine;
import com.halfkite.kwifi.core.Models.TrafficSample;
import java.util.List;

/**
 * Zero-allocation dual-line throughput chart backed by fixed-size primitive arrays.
 */
public final class SparklineView extends View {
    private static final int CAP = HotspotEngine.HISTORY_CAP;

    private final long[] downBuf = new long[CAP];
    private final long[] upBuf = new long[CAP];
    private int count = 0;
    private long peakBps = 1024;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint downLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint downFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint upLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint upFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path downPath = new Path();
    private final Path downArea = new Path();
    private final Path upPath = new Path();
    private final Path upArea = new Path();

    private String peakLabel = "峰值 1.0 KB/s";

    public SparklineView(Context context, ThemePalette palette) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(Math.max(1f, density * 0.8f));

        downLine.setStyle(Paint.Style.STROKE);
        downLine.setStrokeWidth(density * 2f);
        downLine.setStrokeJoin(Paint.Join.ROUND);
        downLine.setStrokeCap(Paint.Cap.ROUND);
        downFill.setStyle(Paint.Style.FILL);

        upLine.setStyle(Paint.Style.STROKE);
        upLine.setStrokeWidth(density * 1.8f);
        upLine.setStrokeJoin(Paint.Join.ROUND);
        upLine.setStrokeCap(Paint.Cap.ROUND);
        upFill.setStyle(Paint.Style.FILL);

        textPaint.setTextSize(density * 10.5f);
        textPaint.setTextAlign(Paint.Align.RIGHT);

        applyPalette(palette);
    }

    public void applyPalette(ThemePalette p) {
        gridPaint.setColor(p.stroke);
        downLine.setColor(p.down);
        downFill.setColor(p.downFill);
        upLine.setColor(p.up);
        upFill.setColor(p.upFill);
        textPaint.setColor(p.muted);
        invalidate();
    }

    public void setSamples(List<TrafficSample> samples) {
        if (samples == null || samples.isEmpty()) {
            count = 0;
            peakBps = 1024;
            peakLabel = "峰值 0 B/s";
            invalidate();
            return;
        }
        int n = Math.min(CAP, samples.size());
        int start = samples.size() - n;
        long max = 1024L;
        for (int i = 0; i < n; i++) {
            TrafficSample s = samples.get(start + i);
            downBuf[i] = Math.max(0L, s.inBps);
            upBuf[i] = Math.max(0L, s.outBps);
            if (downBuf[i] > max) max = downBuf[i];
            if (upBuf[i] > max) max = upBuf[i];
        }
        count = n;
        peakBps = max;
        peakLabel = "峰值 " + HotspotEngine.formatRate(max);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 8 || h <= 8) return;

        float padTop = ThemePalette.dp(getContext(), 6);
        float padBottom = ThemePalette.dp(getContext(), 2);
        float plotH = Math.max(4f, h - padTop - padBottom);

        // Two subtle horizontal reference lines
        float g1 = padTop + plotH * 0.33f;
        float g2 = padTop + plotH * 0.66f;
        canvas.drawLine(0, g1, w, g1, gridPaint);
        canvas.drawLine(0, g2, w, g2, gridPaint);

        canvas.drawText(peakLabel, w - ThemePalette.dp(getContext(), 4), padTop + ThemePalette.dp(getContext(), 9), textPaint);

        if (count < 2) return;

        downPath.reset();
        downArea.reset();
        upPath.reset();
        upArea.reset();

        float denom = (float) Math.max(1, count - 1);
        for (int i = 0; i < count; i++) {
            float x = (i / denom) * w;
            float yDown = h - padBottom - (downBuf[i] / (float) peakBps) * plotH;
            float yUp = h - padBottom - (upBuf[i] / (float) peakBps) * plotH;
            if (i == 0) {
                downPath.moveTo(x, yDown);
                downArea.moveTo(x, h);
                downArea.lineTo(x, yDown);

                upPath.moveTo(x, yUp);
                upArea.moveTo(x, h);
                upArea.lineTo(x, yUp);
            } else {
                downPath.lineTo(x, yDown);
                downArea.lineTo(x, yDown);

                upPath.lineTo(x, yUp);
                upArea.lineTo(x, yUp);
            }
        }
        downArea.lineTo(w, h);
        downArea.close();
        upArea.lineTo(w, h);
        upArea.close();

        canvas.drawPath(downArea, downFill);
        canvas.drawPath(upArea, upFill);
        canvas.drawPath(downPath, downLine);
        canvas.drawPath(upPath, upLine);
    }
}
