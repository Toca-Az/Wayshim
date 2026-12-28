package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Handheld Console D-Pad widget with sliding continuous direction tracking.
 */
class HudDpadView(
    context: Context,
    val model: HudButton,
    private val mDispatcher: DpadDispatcher?
) : View(context) {
    fun interface DpadDispatcher {
        fun onDpadPress(direction: Int, pressed: Boolean)
    }

    private val mPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mArmPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val mTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val mArmRect = RectF()

    private var mInEditMode = false
    private var mIsPressed = false
    private var mUpActive = false
    private var mDownActive = false
    private var mLeftActive = false
    private var mRightActive = false

    fun setInEditMode(editMode: Boolean) {
        mInEditMode = editMode
        if (editMode) releaseAll()
    }

    private fun isHapticEnabled(): Boolean = model.hapticEnabled

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        setMeasuredDimension((model.widthDp * density).roundToInt(), (model.heightDp * density).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w * 0.5f
        val cy = h * 0.5f
        val minDim = minOf(w, h)
        val radius = minDim * 0.5f - 2f * density

        mPaint.style = Paint.Style.FILL
        mPaint.color = if (model.styleVariant == 2) 0x00000000 else model.resolveFillColor(false)
        canvas.drawCircle(cx, cy, radius, mPaint)

        if (model.borderStrokeWidthDp > 0) {
            mPaint.style = Paint.Style.STROKE
            mPaint.strokeWidth = maxOf(1, (model.borderStrokeWidthDp * density).roundToInt()).toFloat()
            mPaint.color = if (mIsPressed) HudButton.DEFAULT_TOUCH_ACCENT_COLOR else model.resolveBorderColor()
            canvas.drawCircle(cx, cy, radius, mPaint)
        }

        if (model.styleVariant == 1) {
            mPaint.strokeWidth = 1.0f * density
            mPaint.color = 0x33FFFFFF
            canvas.drawCircle(cx, cy, radius * 0.88f, mPaint)
        }

        val armWidth = minDim * 0.32f
        val armLength = radius * 0.85f
        val armCorner = 8f * density

        mArmPaint.style = Paint.Style.FILL
        mArmPaint.color = (model.opacity * 0x22).roundToInt() shl 24
        mArmRect.set(cx - armWidth * 0.5f, cy - armLength, cx + armWidth * 0.5f, cy + armLength)
        canvas.drawRoundRect(mArmRect, armCorner, armCorner, mArmPaint)
        mArmRect.set(cx - armLength, cy - armWidth * 0.5f, cx + armLength, cy + armWidth * 0.5f)
        canvas.drawRoundRect(mArmRect, armCorner, armCorner, mArmPaint)

        mArmPaint.style = Paint.Style.STROKE
        mArmPaint.strokeWidth = 1.2f * density
        mArmPaint.color = if (mIsPressed) 0x999D4EDD.toInt() else 0x55FFFFFF
        mArmRect.set(cx - armWidth * 0.5f, cy - armLength, cx + armWidth * 0.5f, cy + armLength)
        canvas.drawRoundRect(mArmRect, armCorner, armCorner, mArmPaint)
        mArmRect.set(cx - armLength, cy - armWidth * 0.5f, cx + armLength, cy + armWidth * 0.5f)
        canvas.drawRoundRect(mArmRect, armCorner, armCorner, mArmPaint)

        val arrowOffset = armLength * 0.65f
        val arrowSize = minDim * 0.12f
        drawChevron(canvas, cx, cy - arrowOffset, arrowSize, 0f, mUpActive)
        drawChevron(canvas, cx, cy + arrowOffset, arrowSize, 180f, mDownActive)
        drawChevron(canvas, cx - arrowOffset, cy, arrowSize, 270f, mLeftActive)
        drawChevron(canvas, cx + arrowOffset, cy, arrowSize, 90f, mRightActive)

        val pivotR = armWidth * 0.36f
        mPaint.style = Paint.Style.FILL
        mPaint.color = (if (mIsPressed) 0xCC3B3F4A else 0xDD2A2D34).toInt()
        canvas.drawCircle(cx, cy, pivotR, mPaint)
        mPaint.style = Paint.Style.STROKE
        mPaint.strokeWidth = 1.2f * density
        mPaint.color = (if (mIsPressed) 0xFFB87BFF else 0xBBFFFFFF).toInt()
        canvas.drawCircle(cx, cy, pivotR, mPaint)

        mPaint.style = Paint.Style.FILL
        mPaint.color = (if (mIsPressed) 0xFFB87BFF else 0xEEFFFFFF).toInt()
        canvas.drawCircle(cx, cy, 3f * density, mPaint)
    }

    private fun drawChevron(canvas: Canvas, cx: Float, cy: Float, size: Float, rotation: Float, active: Boolean) {
        val path = Path().apply {
            moveTo(0f, -size * 0.55f)
            lineTo(-size * 0.5f, size * 0.35f)
            lineTo(-size * 0.28f, size * 0.35f)
            lineTo(0f, -size * 0.1f)
            lineTo(size * 0.28f, size * 0.35f)
            lineTo(size * 0.5f, size * 0.35f)
            close()
        }
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(rotation)
        mArrowPaint.color = (if (active) 0xFFB87BFF else 0xEEFFFFFF).toInt()
        canvas.drawPath(path, mArrowPaint)
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (mInEditMode) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mIsPressed = true
                updateDirection(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                updateDirection(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mIsPressed = false
                releaseAll()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateDirection(x: Float, y: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val dx = x - w * 0.5f
        val dy = y - h * 0.5f
        val dist = sqrt((dx * dx + dy * dy).toDouble()).toFloat()
        val maxR = minOf(w, h) * 0.5f

        var newUp = false
        var newDown = false
        var newLeft = false
        var newRight = false

        if (dist > maxR * DEADZONE_FRAC) {
            var angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
            if (angle < 0f) angle += 360f
            when {
                angle in 292.5f..<337.5f -> { newUp = true; newRight = true }
                angle in 247.5f..<292.5f -> newUp = true
                angle in 202.5f..<247.5f -> { newUp = true; newLeft = true }
                angle in 157.5f..<202.5f -> newLeft = true
                angle in 112.5f..<157.5f -> { newDown = true; newLeft = true }
                angle in 67.5f..<112.5f -> newDown = true
                angle in 22.5f..<67.5f -> { newDown = true; newRight = true }
                else -> newRight = true
            }
        }

        val changed = newUp != mUpActive || newDown != mDownActive ||
            newLeft != mLeftActive || newRight != mRightActive
        if (mUpActive && !newUp) { mUpActive = false; mDispatcher?.onDpadPress(DIR_UP, false) }
        if (mDownActive && !newDown) { mDownActive = false; mDispatcher?.onDpadPress(DIR_DOWN, false) }
        if (mLeftActive && !newLeft) { mLeftActive = false; mDispatcher?.onDpadPress(DIR_LEFT, false) }
        if (mRightActive && !newRight) { mRightActive = false; mDispatcher?.onDpadPress(DIR_RIGHT, false) }
        if (!mUpActive && newUp) { mUpActive = true; mDispatcher?.onDpadPress(DIR_UP, true) }
        if (!mDownActive && newDown) { mDownActive = true; mDispatcher?.onDpadPress(DIR_DOWN, true) }
        if (!mLeftActive && newLeft) { mLeftActive = true; mDispatcher?.onDpadPress(DIR_LEFT, true) }
        if (!mRightActive && newRight) { mRightActive = true; mDispatcher?.onDpadPress(DIR_RIGHT, true) }

        if (changed) {
            if (isHapticEnabled()) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        releaseAll()
        super.onDetachedFromWindow()
    }

    private fun releaseAll() {
        if (mUpActive) { mUpActive = false; mDispatcher?.onDpadPress(DIR_UP, false) }
        if (mDownActive) { mDownActive = false; mDispatcher?.onDpadPress(DIR_DOWN, false) }
        if (mLeftActive) { mLeftActive = false; mDispatcher?.onDpadPress(DIR_LEFT, false) }
        if (mRightActive) { mRightActive = false; mDispatcher?.onDpadPress(DIR_RIGHT, false) }
    }

    companion object {
        const val DIR_UP = 1
        const val DIR_DOWN = 2
        const val DIR_LEFT = 3
        const val DIR_RIGHT = 4
        private const val DEADZONE_FRAC = 0.18f
    }
}
