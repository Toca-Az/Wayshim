package com.wayshim.consumer;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;

/** Static vector keycap icon drawing helpers for {@link VirtualKeyboardView}. */
final class VirtualKeyboardIcons {
    private VirtualKeyboardIcons() {}

    static boolean drawKeyIcon(Canvas canvas, String internalLabel, Paint iconPaint,
                               int iconColor, int primaryColor,
                               float cx, float cy, float size,
                               int alpha, float density, int capsState) {
        if ("Caps".equals(internalLabel)) {
            drawShiftIcon(canvas, iconPaint, iconColor, cx, cy, size, alpha, density, capsState);
            return true;
        } else if ("BKSP".equals(internalLabel)) {
            drawBackspaceIcon(canvas, iconPaint, iconColor, cx, cy, size, alpha, density);
            return true;
        } else if ("Enter".equals(internalLabel)) {
            drawEnterIcon(canvas, iconPaint, iconColor, cx, cy, size, alpha, density);
            return true;
        } else if ("HIDE".equals(internalLabel)) {
            drawDismissIcon(canvas, iconPaint, primaryColor, cx, cy, alpha, density);
            return true;
        }
        return false;
    }

    static void drawDismissIcon(Canvas canvas, Paint iconPaint, int primaryColor,
                                float cx, float cy, int alpha, float density) {
        iconPaint.setColor(primaryColor);
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeWidth(2f * density);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);
        iconPaint.setAlpha(alpha);

        float w = 12f * density;
        float h = 4.5f * density;
        float top = cy - h - 8f * density;
        float bottom = cy - 2f * density;

        canvas.drawRoundRect(cx - w, top, cx + w, bottom, 3f * density, 3f * density, iconPaint);
        canvas.drawLine(cx - w * 0.55f, top + 3f * density, cx + w * 0.55f, top + 3f * density, iconPaint);
        canvas.drawLine(cx - 5f * density, cy + 1f * density, cx, cy + 5f * density, iconPaint);
        canvas.drawLine(cx, cy + 5f * density, cx + 5f * density, cy + 1f * density, iconPaint);

        iconPaint.setStyle(Paint.Style.FILL);
        iconPaint.setTextAlign(Paint.Align.CENTER);
        iconPaint.setTypeface(Typeface.DEFAULT_BOLD);
        iconPaint.setTextSize(8.5f * density);
        canvas.drawText("HIDE", cx, cy + 15f * density, iconPaint);
    }

    private static void setupIconPaint(Paint iconPaint, int iconColor, float density, int alpha) {
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeWidth(Math.max(1.5f, 1.6f * density));
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);
        iconPaint.setColor(iconColor);
        iconPaint.setAlpha(alpha);
    }

    static void drawShiftIcon(Canvas canvas, Paint iconPaint, int iconColor,
                                      float cx, float cy, float s,
                                      int alpha, float density, int capsState) {
        setupIconPaint(iconPaint, iconColor, density, alpha);
        Path p = new Path();
        p.moveTo(cx - 0.55f * s, cy + 0.35f * s);
        p.lineTo(cx, cy - 0.45f * s);
        p.lineTo(cx + 0.55f * s, cy + 0.35f * s);
        if (capsState == 0) {
            canvas.drawPath(p, iconPaint);
            canvas.drawLine(cx, cy - 0.45f * s, cx, cy + 0.45f * s, iconPaint);
        } else {
            p.lineTo(cx + 0.28f * s, cy + 0.35f * s);
            p.lineTo(cx + 0.28f * s, cy + 0.55f * s);
            p.lineTo(cx - 0.28f * s, cy + 0.55f * s);
            p.lineTo(cx - 0.28f * s, cy + 0.35f * s);
            p.close();
            iconPaint.setStyle(Paint.Style.FILL);
            canvas.drawPath(p, iconPaint);
            iconPaint.setStyle(Paint.Style.STROKE);
            if (capsState == 2) {
                canvas.drawLine(cx - 0.55f * s, cy + 0.75f * s,
                        cx + 0.55f * s, cy + 0.75f * s, iconPaint);
            }
        }
    }

    static void drawBackspaceIcon(Canvas canvas, Paint iconPaint, int iconColor,
                                          float cx, float cy, float s, int alpha, float density) {
        setupIconPaint(iconPaint, iconColor, density, alpha);
        float hw = 0.62f * s, hh = 0.42f * s, nose = 0.22f * s;
        Path p = new Path();
        p.moveTo(cx - hw + nose, cy - hh);
        p.lineTo(cx + hw - nose, cy - hh);
        p.lineTo(cx + hw, cy);
        p.lineTo(cx + hw - nose, cy + hh);
        p.lineTo(cx - hw + nose, cy + hh);
        p.lineTo(cx - hw, cy);
        p.close();
        canvas.drawPath(p, iconPaint);
        float ix = cx + 0.02f * s, ih = 0.16f * s;
        canvas.drawLine(ix - ih, cy - ih, ix + ih, cy + ih, iconPaint);
        canvas.drawLine(ix - ih, cy + ih, ix + ih, cy - ih, iconPaint);
    }

    static void drawEnterIcon(Canvas canvas, Paint iconPaint, int iconColor,
                                      float cx, float cy, float s, int alpha, float density) {
        setupIconPaint(iconPaint, iconColor, density, alpha);
        Path p = new Path();
        p.moveTo(cx + 0.45f * s, cy - 0.5f * s);
        p.lineTo(cx + 0.45f * s, cy + 0.25f * s);
        p.quadTo(cx + 0.45f * s, cy + 0.45f * s, cx + 0.2f * s, cy + 0.45f * s);
        p.lineTo(cx - 0.35f * s, cy + 0.45f * s);
        canvas.drawPath(p, iconPaint);
        canvas.drawLine(cx - 0.35f * s, cy + 0.45f * s, cx - 0.05f * s, cy + 0.15f * s, iconPaint);
        canvas.drawLine(cx - 0.35f * s, cy + 0.45f * s, cx - 0.05f * s, cy + 0.75f * s, iconPaint);
    }
}
