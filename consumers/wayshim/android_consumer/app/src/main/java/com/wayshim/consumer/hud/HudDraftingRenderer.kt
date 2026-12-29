package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.TextView
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R
import kotlin.math.roundToInt

/**
 * Pure architectural drafting canvas renderer and first-time notice dialog
 * helper for [HudOverlayView].
 */
internal class HudDraftingRenderer(private val mContext: Context, density: Float) {
    private val mGuidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF5B1987.toInt()
        strokeWidth = 2f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
    }
    private val mSelfGuidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4A4256.toInt()
        strokeWidth = 2f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(4f, 4f), 0f)
    }
    private val mSelectBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF5B1987.toInt()
        strokeWidth = 1.5f * density
        style = Paint.Style.STROKE
    }
    private val mHandleDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF5B1987.toInt()
        style = Paint.Style.FILL
    }
    private val mQuickActionBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mQuickActionTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10.5f * density
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }
    private val mGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55D9D9D9
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }

    fun drawEditOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        density: Float,
        activeVerticalGuides: List<Float>,
        activeHorizontalGuides: List<Float>,
        activeSelfVerticalGuides: List<Float>,
        activeSelfHorizontalGuides: List<Float>,
        selectedView: View?,
        selectedButton: HudButton?
    ) {
        canvas.drawColor(0xF5F5F2F8.toInt())

        val minor = 16f * density
        val major = 64f * density
        mGridPaint.color = 0x66D9D9D9
        mGridPaint.strokeWidth = 1f
        var gx = minor
        while (gx < w) {
            canvas.drawLine(gx, 0f, gx, h, mGridPaint)
            gx += minor
        }
        var gy = minor
        while (gy < h) {
            canvas.drawLine(0f, gy, w, gy, mGridPaint)
            gy += minor
        }
        mGridPaint.color = 0x334A4256
        mGridPaint.strokeWidth = 1f * density
        gx = major
        while (gx < w) {
            canvas.drawLine(gx, 0f, gx, h, mGridPaint)
            gx += major
        }
        gy = major
        while (gy < h) {
            canvas.drawLine(0f, gy, w, gy, mGridPaint)
            gy += major
        }

        val margin = 10f * density
        val tick = 6f * density
        mGridPaint.color = 0x884A4256.toInt()
        mGridPaint.strokeWidth = 1f * density
        canvas.drawRect(margin, margin, w - margin, h - margin, mGridPaint)
        canvas.drawLine(w * 0.5f, margin, w * 0.5f, margin + tick, mGridPaint)
        canvas.drawLine(w * 0.5f, h - margin - tick, w * 0.5f, h - margin, mGridPaint)
        canvas.drawLine(margin, h * 0.5f, margin + tick, h * 0.5f, mGridPaint)
        canvas.drawLine(w - margin - tick, h * 0.5f, w - margin, h * 0.5f, mGridPaint)

        activeVerticalGuides.forEach { canvas.drawLine(it, 0f, it, h, mGuidePaint) }
        activeHorizontalGuides.forEach { canvas.drawLine(0f, it, w, it, mGuidePaint) }
        activeSelfVerticalGuides.forEach { canvas.drawLine(it, 0f, it, h, mSelfGuidePaint) }
        activeSelfHorizontalGuides.forEach { canvas.drawLine(0f, it, w, it, mSelfGuidePaint) }

        if (selectedView != null && selectedButton != null) {
            var bw = selectedView.width.toFloat()
            var bh = selectedView.height.toFloat()
            if (bw <= 0 || bh <= 0) {
                bw = selectedButton.widthDp * density
                bh = selectedButton.heightDp * density
            }
            val pad = 3f * density
            val left = selectedView.x - pad
            val top = selectedView.y - pad
            val right = selectedView.x + bw + pad
            val bottom = selectedView.y + bh + pad

            canvas.drawRect(left, top, right, bottom, mSelectBorderPaint)

            val hs = 3.5f * density
            canvas.drawRect(left - hs, top - hs, left + hs, top + hs, mHandleDotPaint)
            canvas.drawRect(right - hs, bottom - hs, right + hs, bottom + hs, mHandleDotPaint)

            mQuickActionTextPaint.color = 0xFF5B1987.toInt()
            val dimLabel = "${(bw / density).roundToInt()} × ${(bh / density).roundToInt()} dp"
            canvas.drawText(dimLabel, (left + right) * 0.5f, top - 6f * density, mQuickActionTextPaint)

            val pillH = 26f * density
            val pillW = 46f * density
            val pillY = bottom + 8f * density
            val gap = 6f * density
            val centerX = (left + right) * 0.5f
            val p2 = centerX - pillW * 0.5f
            val p1 = p2 - gap - pillW
            val p3 = p2 + pillW + gap

            drawActionPillWithIcon(canvas, p1, pillY, pillW, pillH, 0xFFFFFFFF.toInt(), 0xFF5B1987.toInt(), HudVectorIcons.ICON_CUSTOM, 0xFF5B1987.toInt(), density)
            drawActionPillWithIcon(canvas, p2, pillY, pillW, pillH, 0xFFFFFFFF.toInt(), 0xFF121212.toInt(), HudVectorIcons.ICON_COPY, 0xFF121212.toInt(), density)
            drawActionPillWithIcon(canvas, p3, pillY, pillW, pillH, 0xFFFFFFFF.toInt(), 0xFF4A4256.toInt(), HudVectorIcons.ICON_DELETE, 0xFF5B1987.toInt(), density)
        }
    }

    private fun drawActionPillWithIcon(
        canvas: Canvas,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        bgColor: Int,
        strokeColor: Int,
        iconId: String,
        iconColor: Int,
        density: Float
    ) {
        val r = RectF(x, y, x + w, y + h)
        mQuickActionBgPaint.style = Paint.Style.FILL
        mQuickActionBgPaint.color = bgColor
        canvas.drawRect(r, mQuickActionBgPaint)

        mQuickActionBgPaint.style = Paint.Style.STROKE
        mQuickActionBgPaint.strokeWidth = 1f * density
        mQuickActionBgPaint.color = strokeColor
        canvas.drawRect(r, mQuickActionBgPaint)

        mQuickActionTextPaint.color = iconColor
        HudVectorIcons.drawIcon(mContext, canvas, iconId, x + w * 0.5f, y + h * 0.5f, 15f * density, mQuickActionTextPaint)
    }

    companion object {
        @JvmStatic
        fun showFirstTimeNoticeDialog(ctx: Context, onAcknowledged: Runnable?) {
            val dialogView = LayoutInflater.from(ctx).inflate(R.layout.dialog_editorial_info, null)
            dialogView.findViewById<TextView>(R.id.txt_dialog_title).setText(R.string.hud_overlay_orientation_title)
            dialogView.findViewById<TextView>(R.id.txt_dialog_message).setText(R.string.hud_overlay_orientation_message)
            val gotIt = dialogView.findViewById<Button>(R.id.btn_dialog_primary).apply {
                setText(R.string.hud_overlay_got_it)
            }
            val dialog = EditorialUi.showDialog(ctx, dialogView, 440, 0).apply {
                setCancelable(false)
            }
            gotIt.setOnClickListener {
                onAcknowledged?.run()
                dialog.dismiss()
            }
        }
    }
}
