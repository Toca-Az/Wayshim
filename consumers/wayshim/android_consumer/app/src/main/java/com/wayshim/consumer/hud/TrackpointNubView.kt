package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * High-precision Virtual TrackPoint Nub (ThinkPad style).
 */
class TrackpointNubView(
    context: Context,
    private val mModel: HudButton,
    private val mDispatcher: MotionDispatcher?
) : View(context) {
    interface MotionDispatcher {
        fun onPointerMove(dx: Float, dy: Float)
        fun onPointerClick(button: Int)
        fun onPointerScroll(dx: Float, dy: Float) {}
    }

    private val mPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var mCenterTouchX = 0f
    private var mCenterTouchY = 0f
    private var mCurrentOffsetX = 0f
    private var mCurrentOffsetY = 0f
    private var mIsDragging = false
    private var mTouchDownTime = 0L
    private var mInEditMode = false

    private val mLoopHandler = Handler(Looper.getMainLooper())
    private val mLoopRunnable = object : Runnable {
        override fun run() {
            if (mIsDragging) {
                dispatchContinuousMotion()
                mLoopHandler.postDelayed(this, 16)
            }
        }
    }

    fun setInEditMode(editMode: Boolean) {
        if (mInEditMode == editMode) return
        mInEditMode = editMode
        if (editMode) {
            mIsDragging = false
            mCurrentOffsetX = 0f
            mCurrentOffsetY = 0f
            mLoopHandler.removeCallbacks(mLoopRunnable)
        }
        invalidate()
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
        val cx = w * 0.5f
        val cy = h * 0.5f
        val radius = minOf(w, h) * 0.5f - 3f * density

        mPaint.style = Paint.Style.FILL
        mPaint.color = 0x66000000
        canvas.drawCircle(cx, cy, radius, mPaint)

        val isScroll = HudButton.MODE_SCROLL == mModel.trackpointMode
        mPaint.style = Paint.Style.STROKE
        mPaint.strokeWidth = 2f * density
        mPaint.color = (if (isScroll) 0xAA80DEEA else 0x88FFFFFF).toInt()
        canvas.drawCircle(cx, cy, radius, mPaint)

        val nubRadius = radius * 0.45f
        val nubCx = cx + mCurrentOffsetX
        val nubCy = cy + mCurrentOffsetY

        mPaint.style = Paint.Style.FILL
        val defaultNubColor = (if (isScroll) 0xFF00838F else 0xFFD32F2F).toInt()
        mPaint.color = if (mModel.bgColor != 0) mModel.bgColor else defaultNubColor
        canvas.drawCircle(nubCx, nubCy, nubRadius, mPaint)

        mPaint.color = (if (isScroll) 0xFFE0F7FA else 0xFFFFFFFF).toInt()
        val dotR = maxOf(1.5f, 2f * density)
        val dotOffset = nubRadius * 0.4f
        canvas.drawCircle(nubCx, nubCy, dotR * 1.1f, mPaint)
        canvas.drawCircle(nubCx - dotOffset, nubCy, dotR, mPaint)
        canvas.drawCircle(nubCx + dotOffset, nubCy, dotR, mPaint)
        canvas.drawCircle(nubCx, nubCy - dotOffset, dotR, mPaint)
        canvas.drawCircle(nubCx, nubCy + dotOffset, dotR, mPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (mInEditMode) return false
        val x = event.x
        val y = event.y
        val cx = width * 0.5f
        val cy = height * 0.5f

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mIsDragging = true
                mTouchDownTime = System.currentTimeMillis()
                mCenterTouchX = x
                mCenterTouchY = y
                if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                updateOffset(x - cx, y - cy)
                mLoopHandler.post(mLoopRunnable)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                updateOffset(x - cx, y - cy)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mIsDragging = false
                mLoopHandler.removeCallbacks(mLoopRunnable)
                val duration = System.currentTimeMillis() - mTouchDownTime
                val dist = hypot((x - mCenterTouchX).toDouble(), (y - mCenterTouchY).toDouble())
                if (event.actionMasked == MotionEvent.ACTION_UP && duration < 250 && dist < 15) {
                    if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    mDispatcher?.onPointerClick(0x110)
                }
                mCurrentOffsetX = 0f
                mCurrentOffsetY = 0f
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        mLoopHandler.removeCallbacks(mLoopRunnable)
        mIsDragging = false
        super.onDetachedFromWindow()
    }

    private fun updateOffset(dxIn: Float, dyIn: Float) {
        var dx = dxIn
        var dy = dyIn
        val density = resources.displayMetrics.density
        val radius = minOf(width.toFloat(), height.toFloat()) * 0.5f - 3f * density
        val maxAllowedTravel = maxOf(0f, radius - radius * 0.45f)
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (dist > maxAllowedTravel && dist > 0f) {
            dx = (dx / dist) * maxAllowedTravel
            dy = (dy / dist) * maxAllowedTravel
        }
        mCurrentOffsetX = dx
        mCurrentOffsetY = dy
        invalidate()
    }

    private fun dispatchContinuousMotion() {
        val d = mDispatcher ?: return
        val density = resources.displayMetrics.density
        val deadzone = mModel.trackpointDeadzoneDp * density
        val dist = hypot(mCurrentOffsetX.toDouble(), mCurrentOffsetY.toDouble()).toFloat()
        if (dist > deadzone) {
            val speedFactor = ((dist - deadzone) / 20f) * mModel.trackpointSensitivity * 8f
            val normX = mCurrentOffsetX / dist
            val normY = mCurrentOffsetY / dist
            if (HudButton.MODE_SCROLL == mModel.trackpointMode) {
                d.onPointerScroll(normX * speedFactor, normY * speedFactor)
            } else {
                d.onPointerMove(normX * speedFactor, normY * speedFactor)
            }
        }
    }
}
