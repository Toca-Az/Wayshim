package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Customizable On-Screen Scroll Bar widget for HUD.
 */
class HudScrollBarView(
    context: Context,
    private val mModel: HudButton,
    private val mDispatcher: ScrollDispatcher?
) : View(context) {
    fun interface ScrollDispatcher {
        fun onPointerScroll(dx: Float, dy: Float)
    }

    private val mPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mBounds = RectF()
    private val mThumbBounds = RectF()
    private val mArrowPath1 = Path()
    private val mArrowPath2 = Path()

    private var mInEditMode = false
    private var mIsTouching = false
    private var mLastTouchPos = 0f
    private var mAccumulatedDrag = 0f
    private var mThumbOffset = 0f

    init {
        isClickable = true
    }

    fun setInEditMode(editMode: Boolean) {
        if (mInEditMode == editMode) return
        mInEditMode = editMode
        if (editMode) {
            mIsTouching = false
            mThumbOffset = 0f
        }
        invalidate()
    }

    private fun isHorizontal(): Boolean = when {
        "horizontal".equals(mModel.trackpointMode, ignoreCase = true) -> true
        "vertical".equals(mModel.trackpointMode, ignoreCase = true) -> false
        else -> mModel.widthDp > mModel.heightDp
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        setMeasuredDimension((mModel.widthDp * density).roundToInt(), (mModel.heightDp * density).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val isHoriz = isHorizontal()
        val corner = if (mModel.cornerRadiusDp > 0) mModel.cornerRadiusDp * density else 0f
        mBounds.set(2f, 2f, w - 2f, h - 2f)

        mPaint.style = Paint.Style.FILL
        mPaint.color = mModel.resolveFillColor(false)
        canvas.drawRoundRect(mBounds, corner, corner, mPaint)

        if (mModel.borderStrokeWidthDp > 0) {
            mPaint.style = Paint.Style.STROKE
            mPaint.strokeWidth = maxOf(1, (mModel.borderStrokeWidthDp * density).roundToInt()).toFloat()
            mPaint.color = if (mIsTouching) HudButton.DEFAULT_TOUCH_ACCENT_COLOR else mModel.resolveBorderColor()
            canvas.drawRoundRect(mBounds, corner, corner, mPaint)
        }

        val activeAccent = mModel.resolveActiveColor()
        mPaint.style = Paint.Style.FILL
        mPaint.color = if (mIsTouching) HudButton.DEFAULT_TOUCH_ACCENT_COLOR else 0xCCFFFFFF.toInt()

        if (!isHoriz) {
            val cx = w * 0.5f
            val arrowPad = maxOf(4f * density, h * 0.04f)
            val arrowSize = minOf(w * 0.30f, 8f * density)

            mArrowPath1.reset()
            mArrowPath1.moveTo(cx, arrowPad)
            mArrowPath1.lineTo(cx - arrowSize, arrowPad + arrowSize * 1.1f)
            mArrowPath1.lineTo(cx + arrowSize, arrowPad + arrowSize * 1.1f)
            mArrowPath1.close()
            canvas.drawPath(mArrowPath1, mPaint)

            mArrowPath2.reset()
            mArrowPath2.moveTo(cx, h - arrowPad)
            mArrowPath2.lineTo(cx - arrowSize, h - arrowPad - arrowSize * 1.1f)
            mArrowPath2.lineTo(cx + arrowSize, h - arrowPad - arrowSize * 1.1f)
            mArrowPath2.close()
            canvas.drawPath(mArrowPath2, mPaint)

            val reservedEnds = arrowPad + arrowSize * 1.1f + 4f * density
            val availableTrack = h - 2f * reservedEnds
            val thumbH = maxOf(18f * density, minOf(availableTrack * 0.40f, 40f * density))
            val thumbW = maxOf(8f * density, w - 8f * density)
            val maxTravel = maxOf(0f, (availableTrack - thumbH) * 0.5f)
            mThumbOffset = mThumbOffset.coerceIn(-maxTravel, maxTravel)
            val thumbY = (h - thumbH) * 0.5f + mThumbOffset

            mThumbBounds.set(4f * density, thumbY, 4f * density + thumbW, thumbY + thumbH)
            mPaint.color = if (mIsTouching) activeAccent else HudButton.DEFAULT_BORDER_COLOR
            val thumbCorner = if (corner > 0f) minOf(corner, thumbW * 0.5f) else 0f
            canvas.drawRoundRect(mThumbBounds, thumbCorner, thumbCorner, mPaint)

            mPaint.color = (if (mIsTouching) 0xFFFFFFFF else 0xCC121212).toInt()
            mPaint.style = Paint.Style.STROKE
            mPaint.strokeWidth = 1.2f * density
            val thumbCy = thumbY + thumbH * 0.5f
            val lineW = thumbW * 0.35f
            canvas.drawLine(cx - lineW, thumbCy - 3f * density, cx + lineW, thumbCy - 3f * density, mPaint)
            canvas.drawLine(cx - lineW, thumbCy, cx + lineW, thumbCy, mPaint)
            canvas.drawLine(cx - lineW, thumbCy + 3f * density, cx + lineW, thumbCy + 3f * density, mPaint)
            mPaint.style = Paint.Style.FILL
        } else {
            val cy = h * 0.5f
            val arrowPad = maxOf(4f * density, w * 0.04f)
            val arrowSize = minOf(h * 0.30f, 8f * density)

            mArrowPath1.reset()
            mArrowPath1.moveTo(arrowPad, cy)
            mArrowPath1.lineTo(arrowPad + arrowSize * 1.1f, cy - arrowSize)
            mArrowPath1.lineTo(arrowPad + arrowSize * 1.1f, cy + arrowSize)
            mArrowPath1.close()
            canvas.drawPath(mArrowPath1, mPaint)

            mArrowPath2.reset()
            mArrowPath2.moveTo(w - arrowPad, cy)
            mArrowPath2.lineTo(w - arrowPad - arrowSize * 1.1f, cy - arrowSize)
            mArrowPath2.lineTo(w - arrowPad - arrowSize * 1.1f, cy + arrowSize)
            mArrowPath2.close()
            canvas.drawPath(mArrowPath2, mPaint)

            val reservedEnds = arrowPad + arrowSize * 1.1f + 4f * density
            val availableTrack = w - 2f * reservedEnds
            val thumbW = maxOf(18f * density, minOf(availableTrack * 0.40f, 40f * density))
            val thumbH = maxOf(8f * density, h - 8f * density)
            val maxTravel = maxOf(0f, (availableTrack - thumbW) * 0.5f)
            mThumbOffset = mThumbOffset.coerceIn(-maxTravel, maxTravel)
            val thumbX = (w - thumbW) * 0.5f + mThumbOffset

            mThumbBounds.set(thumbX, 4f * density, thumbX + thumbW, 4f * density + thumbH)
            mPaint.color = if (mIsTouching) activeAccent else HudButton.DEFAULT_BORDER_COLOR
            val thumbCorner = if (corner > 0f) minOf(corner, thumbH * 0.5f) else 0f
            canvas.drawRoundRect(mThumbBounds, thumbCorner, thumbCorner, mPaint)

            mPaint.color = (if (mIsTouching) 0xFFFFFFFF else 0xCC121212).toInt()
            mPaint.style = Paint.Style.STROKE
            mPaint.strokeWidth = 1.2f * density
            val thumbCx = thumbX + thumbW * 0.5f
            val lineH = thumbH * 0.35f
            canvas.drawLine(thumbCx - 3f * density, cy - lineH, thumbCx - 3f * density, cy + lineH, mPaint)
            canvas.drawLine(thumbCx, cy - lineH, thumbCx, cy + lineH, mPaint)
            canvas.drawLine(thumbCx + 3f * density, cy - lineH, thumbCx + 3f * density, cy + lineH, mPaint)
            mPaint.style = Paint.Style.FILL
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (mInEditMode) return false

        val density = resources.displayMetrics.density
        val isHoriz = isHorizontal()
        val pos = if (isHoriz) event.x else event.y
        val totalLen = (if (isHoriz) width else height).toFloat()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mIsTouching = true
                mLastTouchPos = pos
                mAccumulatedDrag = 0f
                mThumbOffset = 0f
                if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

                if (pos < totalLen * 0.25f) {
                    if (isHoriz && "horizontal".equals(mModel.trackpointMode, ignoreCase = true)) {
                        mDispatcher?.onPointerScroll(1f, -2.0f)
                    } else {
                        mDispatcher?.onPointerScroll(0f, 2.0f)
                    }
                } else if (pos > totalLen * 0.75f) {
                    if (isHoriz && "horizontal".equals(mModel.trackpointMode, ignoreCase = true)) {
                        mDispatcher?.onPointerScroll(1f, 2.0f)
                    } else {
                        mDispatcher?.onPointerScroll(0f, -2.0f)
                    }
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val d = mDispatcher ?: return true
                val delta = pos - mLastTouchPos
                mLastTouchPos = pos
                mThumbOffset += delta * 0.6f

                val sens = if (mModel.trackpointSensitivity > 0f) mModel.trackpointSensitivity else 1.5f
                if (!isHoriz) {
                    d.onPointerScroll(0f, -delta * sens * 0.25f)
                } else if ("horizontal".equals(mModel.trackpointMode, ignoreCase = true)) {
                    d.onPointerScroll(1f, delta * sens * 0.25f)
                } else {
                    d.onPointerScroll(0f, -delta * sens * 0.25f)
                }

                mAccumulatedDrag += abs(delta)
                if (mAccumulatedDrag > 12f * density) {
                    mAccumulatedDrag = 0f
                    if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mIsTouching = false
                mThumbOffset = 0f
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
