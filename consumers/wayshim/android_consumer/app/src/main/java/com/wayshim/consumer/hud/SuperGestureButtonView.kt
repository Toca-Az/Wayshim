package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Super Gesture Button View: Tap, Long-press, and 4-way Swipes.
 */
class SuperGestureButtonView(
    context: Context,
    private val mModel: HudButton,
    private val mListener: GestureListener?
) : View(context) {
    interface GestureListener {
        fun onSingleTap(button: HudButton)
        fun onLongPress(button: HudButton)
        fun onSwipe(button: HudButton, direction: Int)
    }

    private val mPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF5F2F8.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val mBounds = RectF()

    private var mDownX = 0f
    private var mDownY = 0f
    private var mDownTime = 0L
    private var mIsPressed = false
    private var mGestureFired = false
    private var mInEditMode = false

    fun setInEditMode(editMode: Boolean) {
        mInEditMode = editMode
        if (editMode) {
            mIsPressed = false
            mGestureFired = false
        }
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
        mBounds.set(2f, 2f, w - 2f, h - 2f)

        mPaint.style = Paint.Style.FILL
        val targetCol = if (mIsPressed) 0xFF5B1987.toInt() else mModel.resolveBgColor()
        mPaint.color = HudButton.withOpacity(targetCol, mModel.opacity)
        val corner = mModel.cornerRadiusDp * density
        canvas.drawRoundRect(mBounds, corner, corner, mPaint)

        mPaint.style = Paint.Style.STROKE
        mPaint.strokeWidth = maxOf(1, (1f * density).roundToInt()).toFloat()
        mPaint.color = if (mIsPressed) 0xFF5B1987.toInt() else mModel.resolveBorderColor()
        canvas.drawRoundRect(mBounds, corner, corner, mPaint)

        mTextPaint.color = if (mIsPressed) 0xFFFFFFFF.toInt() else mModel.resolveTextColor()
        val label = mModel.label
        val maxTextWidth = maxOf(10f * density, w - 30f * density)
        var textSize = minOf(w * 0.20f, minOf(h * 0.24f, 14f * density))
        mTextPaint.textSize = textSize
        val textW = mTextPaint.measureText(label)
        if (textW > maxTextWidth && textW > 0f) {
            textSize = maxOf(7f * density, textSize * (maxTextWidth / textW))
            mTextPaint.textSize = textSize
        }
        val textY = h * 0.5f - ((mTextPaint.descent() + mTextPaint.ascent()) * 0.5f)
        val textX = when (mModel.textAlign) {
            HudButton.ALIGN_LEFT -> { mTextPaint.textAlign = Paint.Align.LEFT; 14f * density }
            HudButton.ALIGN_RIGHT -> { mTextPaint.textAlign = Paint.Align.RIGHT; w - 14f * density }
            else -> { mTextPaint.textAlign = Paint.Align.CENTER; w * 0.5f }
        }
        canvas.drawText(label, textX, textY, mTextPaint)

        mPaint.color = (if (mIsPressed) 0xFFFFFFFF else 0xCCF5F2F8).toInt()
        mPaint.style = Paint.Style.STROKE
        mPaint.strokeWidth = 1.8f * density
        mPaint.strokeCap = Paint.Cap.ROUND
        mPaint.strokeJoin = Paint.Join.ROUND

        val cx = w * 0.5f
        val cy = h * 0.5f
        val wing = 2.8f * density
        val depth = 2.5f * density

        val topTip = 4f * density
        canvas.drawLine(cx - wing, topTip + depth, cx, topTip, mPaint)
        canvas.drawLine(cx, topTip, cx + wing, topTip + depth, mPaint)

        val botTip = h - 4f * density
        canvas.drawLine(cx - wing, botTip - depth, cx, botTip, mPaint)
        canvas.drawLine(cx, botTip, cx + wing, botTip - depth, mPaint)

        val leftTip = 4f * density
        canvas.drawLine(leftTip + depth, cy - wing, leftTip, cy, mPaint)
        canvas.drawLine(leftTip, cy, leftTip + depth, cy + wing, mPaint)

        val rightTip = w - 4f * density
        canvas.drawLine(rightTip - depth, cy - wing, rightTip, cy, mPaint)
        canvas.drawLine(rightTip, cy, rightTip - depth, cy + wing, mPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (mInEditMode) return false
        val x = event.x
        val y = event.y
        val density = resources.displayMetrics.density
        val threshold = mModel.swipeThresholdDp * density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mDownX = x
                mDownY = y
                mDownTime = System.currentTimeMillis()
                mIsPressed = true
                mGestureFired = false
                if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!mGestureFired) {
                    val dx = x - mDownX
                    val dy = y - mDownY
                    if (abs(dx) > threshold || abs(dy) > threshold) {
                        mGestureFired = true
                        mIsPressed = false
                        if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
                        invalidate()
                        val dir = if (abs(dx) > abs(dy)) {
                            if (dx > 0) DIR_RIGHT else DIR_LEFT
                        } else {
                            if (dy > 0) DIR_DOWN else DIR_UP
                        }
                        mListener?.onSwipe(mModel, dir)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mIsPressed = false
                invalidate()
                if (!mGestureFired && event.actionMasked == MotionEvent.ACTION_UP) {
                    val duration = System.currentTimeMillis() - mDownTime
                    if (duration > 450) {
                        if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        mListener?.onLongPress(mModel)
                    } else {
                        mListener?.onSingleTap(mModel)
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    companion object {
        const val DIR_LEFT = 0
        const val DIR_RIGHT = 1
        const val DIR_UP = 2
        const val DIR_DOWN = 3
    }
}
