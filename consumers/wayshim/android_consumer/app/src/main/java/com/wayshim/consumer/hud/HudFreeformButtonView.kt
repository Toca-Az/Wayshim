package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Visual Freeform Button View with touch down/up states and swipe-up popup support.
 */
class HudFreeformButtonView(
    context: Context,
    val model: HudButton,
    private val mListener: ButtonActionListener?
) : View(context) {
    interface ButtonActionListener {
        fun onButtonPress(button: HudButton, isDown: Boolean)
        fun onPopupTrigger(button: HudButton)
        fun onButtonLongPress(button: HudButton) {}
    }

    private val mPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF5F2F8.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val mBounds = RectF()
    private val mPath = Path()
    private val mRadii = FloatArray(8)
    private val mPress = HudButtonPress()

    private var mIsPressed = false
    private var mDownX = 0f
    private var mDownY = 0f
    private var mPopupTriggered = false
    private var mLongPressArmed = false
    private var mLongPressFired = false
    private var mInEditMode = false

    private val mRepeatHandler = Handler(Looper.getMainLooper())
    private val mRepeatTick = object : Runnable {
        override fun run() {
            if (!mIsPressed || mListener == null) return
            mPress.repeat { sendPrimaryTap() }
            mRepeatHandler.postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    private val mLongPressTick = Runnable {
        if (!mIsPressed || !mLongPressArmed) return@Runnable
        mLongPressFired = true
        mPress.cancel()
        stopRepeat()
        if (model.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        mListener?.onButtonLongPress(model)
    }

    fun setInEditMode(editMode: Boolean) {
        mInEditMode = editMode
        if (editMode) stopRepeat()
    }

    private fun sendPrimaryTap() {
        val l = mListener ?: return
        l.onButtonPress(model, true)
        l.onButtonPress(model, false)
    }

    private fun dropLongPress() {
        mLongPressArmed = false
        mRepeatHandler.removeCallbacks(mLongPressTick)
    }

    override fun onDetachedFromWindow() {
        mIsPressed = false
        mPress.cancel()
        stopRepeat()
        dropLongPress()
        super.onDetachedFromWindow()
    }

    private fun isRepeatable(): Boolean =
        !model.sendOnRelease && HudAction.TYPE_KEY == model.action.type &&
            model.action.code > 0 && model.action.repeat

    private fun startRepeat() {
        mRepeatHandler.removeCallbacks(mRepeatTick)
        if (!isRepeatable()) return
        mRepeatHandler.postDelayed(mRepeatTick, REPEAT_INITIAL_DELAY_MS)
    }

    private fun stopRepeat() {
        mRepeatHandler.removeCallbacks(mRepeatTick)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        setMeasuredDimension((model.widthDp * density).roundToInt(), (model.heightDp * density).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        mBounds.set(2f, 2f, w - 2f, h - 2f)

        mPaint.style = Paint.Style.FILL
        mPaint.color = model.resolveFillColor(mIsPressed)
        val corner = model.cornerRadiusDp * density
        computeRadii(model.cornerShape, corner, mRadii)
        mPath.reset()
        mPath.addRoundRect(mBounds, mRadii, Path.Direction.CW)
        canvas.drawPath(mPath, mPaint)

        if (model.borderStrokeWidthDp > 0) {
            mPaint.style = Paint.Style.STROKE
            mPaint.strokeWidth = maxOf(1, (model.borderStrokeWidthDp * density).roundToInt()).toFloat()
            mPaint.color = if (mIsPressed) HudButton.DEFAULT_TOUCH_ACCENT_COLOR else model.resolveBorderColor()
            canvas.drawPath(mPath, mPaint)
        }

        val iconId = model.iconId
        if (!iconId.isNullOrEmpty() && HudVectorIcons.ICON_NONE != iconId) {
            mPaint.color = if (mIsPressed) 0xFFFFFFFF.toInt() else model.resolveTextColor()
            HudVectorIcons.drawIcon(context, canvas, iconId, w * 0.5f, h * 0.5f, minOf(w, h) * 0.46f, mPaint)
        } else {
            mTextPaint.color = if (mIsPressed) 0xFFFFFFFF.toInt() else model.resolveTextColor()
            val label = model.label
            val maxTextWidth = w - 16f * density
            val textSize = minOf(w, h) * 0.35f
            mTextPaint.textSize = textSize
            val textW = mTextPaint.measureText(label)
            if (textW > maxTextWidth && textW > 0f) {
                mTextPaint.textSize = maxOf(8f * density, textSize * (maxTextWidth / textW))
            }
            val textY = h * 0.5f - ((mTextPaint.descent() + mTextPaint.ascent()) * 0.5f)
            val textX = when (model.textAlign) {
                HudButton.ALIGN_LEFT -> { mTextPaint.textAlign = Paint.Align.LEFT; 10f * density }
                HudButton.ALIGN_RIGHT -> { mTextPaint.textAlign = Paint.Align.RIGHT; w - 10f * density }
                else -> { mTextPaint.textAlign = Paint.Align.CENTER; w * 0.5f }
            }
            canvas.drawText(label, textX, textY, mTextPaint)
        }

        if (model.popupAction != null) {
            mPaint.style = Paint.Style.FILL
            mPaint.color = (if (mIsPressed) 0xFFFFFFFF else 0xCCFFFFFF).toInt()
            val sz = 3.5f * density
            canvas.drawRect(w - 5f * density - sz, 5f * density, w - 5f * density, 5f * density + sz, mPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (mInEditMode) return false
        val y = event.y
        val density = resources.displayMetrics.density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mDownX = event.x
                mDownY = y
                mIsPressed = true
                mPopupTriggered = false
                mLongPressFired = false
                if (model.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                invalidate()
                if (model.longPressAction != null) {
                    mLongPressArmed = true
                    mRepeatHandler.postDelayed(
                        mLongPressTick,
                        model.longPressMs.coerceIn(HudButton.LONG_PRESS_MIN_MS, HudButton.LONG_PRESS_MAX_MS).toLong()
                    )
                }
                mPress.down(model.sendOnRelease) { sendPrimaryTap() }
                startRepeat()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (mLongPressArmed && hypot((event.x - mDownX).toDouble(), (y - mDownY).toDouble()) > LONG_PRESS_SLOP_DP * density) {
                    dropLongPress()
                }
                if (!mLongPressFired && model.popupAction != null && !mPopupTriggered && (mDownY - y) > 30f * density) {
                    mPopupTriggered = true
                    mIsPressed = false
                    stopRepeat()
                    dropLongPress()
                    mPress.cancel()
                    if (model.hapticEnabled) performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    invalidate()
                    mListener?.onPopupTrigger(model)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val canceled = event.actionMasked == MotionEvent.ACTION_CANCEL
                mIsPressed = false
                stopRepeat()
                dropLongPress()
                invalidate()
                if (mLongPressFired) {
                    mLongPressFired = false
                    return true
                }
                if (canceled) {
                    mPress.cancel()
                    return true
                }
                if (mPopupTriggered) return true
                mPress.up { sendPrimaryTap() }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    companion object {
        private const val LONG_PRESS_SLOP_DP = 12f
        private const val REPEAT_INITIAL_DELAY_MS = 320L
        private const val REPEAT_INTERVAL_MS = 60L

        @JvmStatic
        fun computeRadii(shape: Int, r: Float, outRadii: FloatArray) {
            outRadii.fill(0f)
            when (shape) {
                HudButton.CORNER_TOP_LEFT -> { outRadii[0] = r; outRadii[1] = r }
                HudButton.CORNER_TOP_RIGHT -> { outRadii[2] = r; outRadii[3] = r }
                HudButton.CORNER_BOTTOM_LEFT -> { outRadii[6] = r; outRadii[7] = r }
                HudButton.CORNER_BOTTOM_RIGHT -> { outRadii[4] = r; outRadii[5] = r }
                HudButton.CORNER_LEFT_BOTH -> { outRadii[0] = r; outRadii[1] = r; outRadii[6] = r; outRadii[7] = r }
                HudButton.CORNER_RIGHT_BOTH -> { outRadii[2] = r; outRadii[3] = r; outRadii[4] = r; outRadii[5] = r }
                HudButton.CORNER_ALL -> outRadii.fill(r)
            }
        }
    }
}
