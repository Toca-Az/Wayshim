package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.widget.FrameLayout
import com.wayshim.consumer.R
import kotlin.math.roundToInt

/**
 * A container widget that keeps several keys together so they can be moved,
 * snapped and duplicated as a single unit.
 */
class HudGroupView(
    context: Context,
    val model: HudButton,
    private val mListener: HudFreeformButtonView.ButtonActionListener
) : FrameLayout(context) {
    private val mFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val mBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(dp(6f).toFloat(), dp(4f).toFloat()), 0f)
    }
    private val mHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val mRect = RectF()
    private var mInEditMode = false
    private var mDropTarget = false

    init {
        clipChildren = false
        clipToPadding = false
        setWillNotDraw(false)
        buildChildren()
    }

    fun setInEditMode(editMode: Boolean) {
        mInEditMode = editMode
        for (i in 0 until childCount) {
            (getChildAt(i) as? HudFreeformButtonView)?.setInEditMode(editMode)
        }
        invalidate()
    }

    fun setDropTarget(dropTarget: Boolean) {
        if (mDropTarget == dropTarget) return
        mDropTarget = dropTarget
        invalidate()
    }

    fun rebuildChildren() {
        buildChildren()
        requestLayout()
        invalidate()
    }

    private fun buildChildren() {
        removeAllViews()
        val density = resources.displayMetrics.density
        for (child in model.children) {
            val view = HudFreeformButtonView(context, child, mListener).apply {
                setInEditMode(mInEditMode)
            }
            val w = maxOf(1, (child.widthDp * density).roundToInt())
            val h = maxOf(1, (child.heightDp * density).roundToInt())
            addView(view, LayoutParams(w, h))
        }
    }

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()
    private fun padPx(): Int = maxOf(0, dp(model.padDp.toFloat()))

    private fun cellWidth(): Int = (0 until childCount).maxOfOrNull { getChildAt(it).measuredWidth } ?: 0
    private fun cellHeight(): Int = (0 until childCount).maxOfOrNull { getChildAt(it).measuredHeight } ?: 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        var width = maxOf(1, (model.widthDp * density).roundToInt())
        var height = maxOf(1, (model.heightDp * density).roundToInt())
        val pad = padPx()
        val gap = dp(GAP_DP.toFloat())
        val count = childCount
        val contentWidth = maxOf(1, width - pad * 2)

        var cellW = 0
        var cellH = 0
        for (i in 0 until count) {
            val child = getChildAt(i)
            cellW = maxOf(cellW, child.layoutParams.width)
            cellH = maxOf(cellH, child.layoutParams.height)
        }

        val needed = if (count == 0 || cellH <= 0) {
            pad * 2 + dp(EMPTY_MIN_HEIGHT_DP.toFloat())
        } else {
            val cols = columnCount(contentWidth, cellW, gap, count)
            val rows = (count + cols - 1) / cols
            pad * 2 + rows * cellH + maxOf(0, rows - 1) * gap
        }
        if (needed > height) height = needed
        val minWidth = pad * 2 + cellW
        if (count > 0 && minWidth > width) width = minWidth

        model.widthDp = maxOf(1, (width / density).roundToInt())
        model.heightDp = maxOf(1, (height / density).roundToInt())

        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val count = childCount
        if (count == 0) return
        val pad = padPx()
        val gap = dp(GAP_DP.toFloat())
        val contentWidth = maxOf(1, measuredWidth - pad * 2)
        val contentHeight = maxOf(1, measuredHeight - pad * 2)

        val cellW = maxOf(1, cellWidth())
        val cellH = maxOf(1, cellHeight())
        val cols = columnCount(contentWidth, cellW, gap, count)
        val rows = (count + cols - 1) / cols

        val gridW = cols * cellW + maxOf(0, cols - 1) * gap
        val gridH = rows * cellH + maxOf(0, rows - 1) * gap
        val originX = pad + maxOf(0, (contentWidth - gridW) / 2)
        val originY = pad + maxOf(0, (contentHeight - gridH) / 2)

        for (i in 0 until count) {
            val child = getChildAt(i)
            val row = i / cols
            val col = i % cols
            val cellLeft = originX + col * (cellW + gap)
            val cellTop = originY + row * (cellH + gap)
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            val cx = cellLeft + (cellW - cw) / 2
            val cy = cellTop + (cellH - ch) / 2
            child.layout(cx, cy, cx + cw, cy + ch)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val corner = model.cornerRadiusDp * resources.displayMetrics.density
        mRect.set(1f, 1f, (width - 1).toFloat(), (height - 1).toFloat())
        mFillPaint.color = model.resolveBgColor()
        var alpha = (model.opacity.coerceIn(0.12f, 0.35f) * 255).roundToInt()
        if (mDropTarget) alpha = minOf(255, alpha + 70)
        mFillPaint.alpha = alpha
        canvas.drawRoundRect(mRect, corner, corner, mFillPaint)

        if (mInEditMode && childCount == 0) {
            mHintPaint.color = 0xB3FFFFFF.toInt()
            mHintPaint.textSize = 11f * resources.displayMetrics.scaledDensity
            val textY = height * 0.5f - ((mHintPaint.descent() + mHintPaint.ascent()) * 0.5f)
            canvas.drawText(context.getString(R.string.hud_group_drop_hint), width * 0.5f, textY, mHintPaint)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val density = resources.displayMetrics.density
        val stroke = maxOf(1f, 1.5f * density)
        val corner = model.cornerRadiusDp * density
        mRect.set(stroke, stroke, width - stroke, height - stroke)
        when {
            mDropTarget -> {
                mBorderPaint.pathEffect = null
                mBorderPaint.strokeWidth = stroke
                mBorderPaint.color = HudButton.DEFAULT_ACTIVE_COLOR
            }
            mInEditMode -> {
                mBorderPaint.pathEffect = DashPathEffect(floatArrayOf(dp(6f).toFloat(), dp(4f).toFloat()), 0f)
                mBorderPaint.strokeWidth = stroke
                mBorderPaint.color = 0x8A80DEEA.toInt()
            }
            else -> {
                mBorderPaint.pathEffect = null
                mBorderPaint.strokeWidth = maxOf(1f, density)
                mBorderPaint.color = 0x33FFFFFF
            }
        }
        canvas.drawRoundRect(mRect, corner, corner, mBorderPaint)
    }

    companion object {
        private const val GAP_DP = 4
        private const val EMPTY_MIN_HEIGHT_DP = 48

        private fun columnCount(contentWidth: Int, cellWidth: Int, gap: Int, count: Int): Int {
            if (cellWidth <= 0) return maxOf(1, count)
            return ((contentWidth + gap) / (cellWidth + gap)).coerceIn(1, maxOf(1, count))
        }
    }
}
