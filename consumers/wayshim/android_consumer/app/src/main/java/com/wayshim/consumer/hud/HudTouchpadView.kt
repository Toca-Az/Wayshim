package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Dedicated Steam Deck style On-Screen Trackpad widget.
 */
class HudTouchpadView(
    context: Context,
    private val mModel: HudButton,
    private val mDispatcher: TouchpadDispatcher?
) : View(context) {
    interface TouchpadDispatcher {
        fun onPointerMove(dx: Float, dy: Float)
        fun onPointerClick(button: Int)
        fun onPointerButton(button: Int, pressed: Boolean)
        fun onPointerScroll(dx: Float, dy: Float)
    }

    private val mPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mBounds = RectF()

    private var mInEditMode = false
    private var mIsTouching = false

    private val mHandler = Handler(Looper.getMainLooper())
    private var mActivePointerId1 = MotionEvent.INVALID_POINTER_ID
    private var mActivePointerId2 = MotionEvent.INVALID_POINTER_ID
    private var mLastX1 = 0f
    private var mLastY1 = 0f
    private var mDownX1 = 0f
    private var mDownY1 = 0f
    private var mLastX2 = 0f
    private var mLastY2 = 0f
    private var mDownX2 = 0f
    private var mDownY2 = 0f
    private var mDownTime1 = 0L
    private var mIsTwoFinger = false
    private var mAccumulatedDistance = 0f

    private var mHoldTriggered = false
    private var mHasMoved = false
    private var mIsDraggingLeftButton = false
    private var mIsDoubleTapCandidate = false
    private var mLastTapUpTime = 0L
    private var mLastTapUpX = 0f
    private var mLastTapUpY = 0f

    private val mHoldRunnable = Runnable {
        if (mIsTouching && !mHasMoved && !mIsTwoFinger) {
            mHoldTriggered = true
            if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            mDispatcher?.onPointerClick(2)
        }
    }

    init {
        isClickable = true
    }

    fun setInEditMode(editMode: Boolean) {
        if (mInEditMode == editMode) return
        mInEditMode = editMode
        if (editMode) {
            mIsTouching = false
            mHandler.removeCallbacks(mHoldRunnable)
            if (mIsDraggingLeftButton) mDispatcher?.onPointerButton(1, false)
            mIsDraggingLeftButton = false
            mActivePointerId1 = MotionEvent.INVALID_POINTER_ID
            mActivePointerId2 = MotionEvent.INVALID_POINTER_ID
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
        val corner = if (mModel.cornerRadiusDp > 0) mModel.cornerRadiusDp * density else 0f
        mBounds.set(2f, 2f, w - 2f, h - 2f)

        mPaint.style = Paint.Style.FILL
        val variant = mModel.styleVariant
        mPaint.color = if (variant == 2) 0x00000000 else mModel.resolveFillColor(false)
        canvas.drawRoundRect(mBounds, corner, corner, mPaint)

        if (mModel.borderStrokeWidthDp > 0) {
            mPaint.style = Paint.Style.STROKE
            mPaint.strokeWidth = maxOf(1, (mModel.borderStrokeWidthDp * density).roundToInt()).toFloat()
            mPaint.color = if (mIsTouching) HudButton.DEFAULT_TOUCH_ACCENT_COLOR else mModel.resolveBorderColor()
            canvas.drawRoundRect(mBounds, corner, corner, mPaint)
        }

        if (variant == 0) {
            val inset = 6f * density
            val innerBounds = RectF(mBounds.left + inset, mBounds.top + inset, mBounds.right - inset, mBounds.bottom - inset)
            val innerCorner = if (corner > 0f) maxOf(0f, corner - inset * 0.7f) else 0f
            mPaint.style = Paint.Style.STROKE
            mPaint.strokeWidth = maxOf(1, (1.0f * density).roundToInt()).toFloat()
            mPaint.color = (if (mIsTouching) 0x88B87BFF else 0x22FFFFFF).toInt()
            canvas.drawRoundRect(innerBounds, innerCorner, innerCorner, mPaint)
        }

        val cx = w * 0.5f
        val cy = h * 0.5f
        if (variant == 1) {
            mPaint.color = Color.WHITE
            HudVectorIcons.drawIcon(context, canvas, HudVectorIcons.ICON_MOUSE_L, cx, cy, 26f * density, mPaint)
        } else {
            val armLen = 7f * density
            val gap = 2.5f * density
            mPaint.style = Paint.Style.STROKE
            mPaint.strokeWidth = 1.2f * density
            mPaint.color = Color.WHITE
            canvas.drawLine(cx - armLen, cy, cx - gap, cy, mPaint)
            canvas.drawLine(cx + gap, cy, cx + armLen, cy, mPaint)
            canvas.drawLine(cx, cy - armLen, cx, cy - gap, mPaint)
            canvas.drawLine(cx, cy + gap, cx, cy + armLen, mPaint)
        }

        mTextPaint.color = Color.WHITE
        mTextPaint.textSize = maxOf(8f * density, 9.5f * density)
        mTextPaint.textAlign = Paint.Align.CENTER
        mTextPaint.typeface = Typeface.DEFAULT_BOLD
        val label = if (mModel.label.isNotEmpty() && "BTN" != mModel.label) mModel.label else "TOUCHPAD"
        canvas.drawText(label, cx, h - 10f * density, mTextPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (mInEditMode) return false
        val density = resources.displayMetrics.density
        val action = event.actionMasked
        val actionIndex = event.actionIndex

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                mActivePointerId1 = event.getPointerId(0)
                mDownX1 = event.getX(0).also { mLastX1 = it }
                mDownY1 = event.getY(0).also { mLastY1 = it }
                mDownTime1 = SystemClock.uptimeMillis()
                mIsTwoFinger = false
                mAccumulatedDistance = 0f
                mIsTouching = true
                mHasMoved = false
                mHoldTriggered = false
                if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

                val timeSinceLastTap = mDownTime1 - mLastTapUpTime
                val distFromLastTap = hypot((mDownX1 - mLastTapUpX).toDouble(), (mDownY1 - mLastTapUpY).toDouble()).toFloat()
                if (timeSinceLastTap < 300 && distFromLastTap < 32f * density) {
                    mIsDoubleTapCandidate = true
                } else {
                    mIsDoubleTapCandidate = false
                    mHandler.postDelayed(mHoldRunnable, 380)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                mHandler.removeCallbacks(mHoldRunnable)
                if (event.pointerCount >= 2) {
                    mIsTwoFinger = true
                    mActivePointerId2 = event.getPointerId(actionIndex)
                    val idx1 = event.findPointerIndex(mActivePointerId1)
                    val idx2 = event.findPointerIndex(mActivePointerId2)
                    if (idx1 >= 0) {
                        mLastX1 = event.getX(idx1)
                        mLastY1 = event.getY(idx1)
                    }
                    if (idx2 >= 0) {
                        mDownX2 = event.getX(idx2).also { mLastX2 = it }
                        mDownY2 = event.getY(idx2).also { mLastY2 = it }
                    }
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val d = mDispatcher ?: return true
                if (mIsTwoFinger && event.pointerCount >= 2) {
                    mHandler.removeCallbacks(mHoldRunnable)
                    val idx1 = event.findPointerIndex(mActivePointerId1)
                    val idx2 = event.findPointerIndex(mActivePointerId2)
                    if (idx1 >= 0 && idx2 >= 0) {
                        val curAvgY = (event.getY(idx1) + event.getY(idx2)) * 0.5f
                        val curAvgX = (event.getX(idx1) + event.getX(idx2)) * 0.5f
                        val dy = curAvgY - (mLastY1 + mLastY2) * 0.5f
                        val dx = curAvgX - (mLastX1 + mLastX2) * 0.5f
                        mLastX1 = event.getX(idx1); mLastY1 = event.getY(idx1)
                        mLastX2 = event.getX(idx2); mLastY2 = event.getY(idx2)
                        if (abs(dy) > 1.0f) d.onPointerScroll(0f, -dy)
                        if (abs(dx) > 1.0f) d.onPointerScroll(1f, dx)
                    }
                } else if (mActivePointerId1 != MotionEvent.INVALID_POINTER_ID) {
                    val idx1 = event.findPointerIndex(mActivePointerId1)
                    if (idx1 >= 0) {
                        val curX = event.getX(idx1)
                        val curY = event.getY(idx1)
                        val dx = curX - mLastX1
                        val dy = curY - mLastY1
                        mLastX1 = curX
                        mLastY1 = curY

                        if (hypot((curX - mDownX1).toDouble(), (curY - mDownY1).toDouble()) > 7f * density) {
                            mHasMoved = true
                            mHandler.removeCallbacks(mHoldRunnable)
                        }
                        if (mIsDoubleTapCandidate && mHasMoved && !mIsDraggingLeftButton) {
                            mIsDraggingLeftButton = true
                            d.onPointerButton(1, true)
                            if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        }
                        val sens = if (mModel.trackpointSensitivity > 0f) mModel.trackpointSensitivity else 1.4f
                        d.onPointerMove(dx * sens, dy * sens)
                        mAccumulatedDistance += hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        if (mAccumulatedDistance > 18f * density) {
                            mAccumulatedDistance = 0f
                            if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(actionIndex) == mActivePointerId2) {
                    val duration = SystemClock.uptimeMillis() - mDownTime1
                    val idx2 = event.findPointerIndex(mActivePointerId2)
                    val dist2 = if (idx2 >= 0) {
                        hypot((event.getX(idx2) - mDownX2).toDouble(), (event.getY(idx2) - mDownY2).toDouble()).toFloat()
                    } else 0f
                    if (duration < 250 && dist2 < 18f * density) {
                        mDispatcher?.onPointerClick(2)
                        if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    mActivePointerId2 = MotionEvent.INVALID_POINTER_ID
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                mHandler.removeCallbacks(mHoldRunnable)
                val now = SystemClock.uptimeMillis()
                val duration = now - mDownTime1

                when {
                    mIsDraggingLeftButton -> {
                        mDispatcher?.onPointerButton(1, false)
                        mIsDraggingLeftButton = false
                        mIsDoubleTapCandidate = false
                        mLastTapUpTime = 0L
                    }
                    mHoldTriggered -> {
                        mHoldTriggered = false
                        mLastTapUpTime = 0L
                    }
                    !mIsTwoFinger && !mHasMoved && duration < 280 -> {
                        if (mIsDoubleTapCandidate) {
                            mDispatcher?.let { d ->
                                d.onPointerClick(1)
                                postDelayed({ d.onPointerClick(1) }, 45)
                            }
                            if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            mIsDoubleTapCandidate = false
                            mLastTapUpTime = 0L
                        } else {
                            mDispatcher?.onPointerClick(1)
                            if (mModel.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            mLastTapUpTime = now
                            mLastTapUpX = mDownX1
                            mLastTapUpY = mDownY1
                        }
                    }
                    else -> mLastTapUpTime = 0L
                }

                mIsTouching = false
                mActivePointerId1 = MotionEvent.INVALID_POINTER_ID
                mActivePointerId2 = MotionEvent.INVALID_POINTER_ID
                mIsTwoFinger = false
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                mHandler.removeCallbacks(mHoldRunnable)
                if (mIsDraggingLeftButton) mDispatcher?.onPointerButton(1, false)
                mIsDraggingLeftButton = false
                mIsDoubleTapCandidate = false
                mHoldTriggered = false
                mIsTouching = false
                mActivePointerId1 = MotionEvent.INVALID_POINTER_ID
                mActivePointerId2 = MotionEvent.INVALID_POINTER_ID
                mIsTwoFinger = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
