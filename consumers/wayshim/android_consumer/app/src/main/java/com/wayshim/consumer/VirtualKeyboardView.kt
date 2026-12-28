package com.wayshim.consumer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.SparseArray
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import com.wayshim.consumer.hud.HudAction
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Virtual Keyboard supporting Portrait Floating QWERTY and Landscape Ergonomic Split Arc.
 */
class VirtualKeyboardView(context: Context) : View(context) {
    fun interface OnDismissListener {
        fun onDismiss()
    }

    interface OnKeyEventListener {
        fun onKeyDown(scanCode: Int)
        fun onKeyUp(scanCode: Int)
        fun onTextInput(text: String)
        fun onScroll(dy: Float)
        fun onClipboardPush() {}
        fun onClipboardPull() {}
    }

    private var leftShiftOn = false
    private var leftCtrlOn = false
    private var leftAltOn = false
    private var leftMetaOn = false
    private var mCapsState = CAPS_OFF
    private var mLastCapsTapTime = 0L
    private var symbolLayerActive = false
    private var mSymbolLayer = 0
    private var mAutoReturnToAbcOnSpace = false

    @JvmField internal val keys: MutableList<VirtualKeyboardKey> = ArrayList()
    @JvmField internal val mArcKeys: MutableList<VirtualKeyboardKey> = ArrayList()
    @JvmField internal val mWingKeys: MutableList<VirtualKeyboardKey> = ArrayList()
    @JvmField internal var mLeftSpaceKey: VirtualKeyboardKey? = null
    @JvmField internal var mRightSpaceKey: VirtualKeyboardKey? = null
    @JvmField internal var mCommaKey: VirtualKeyboardKey? = null
    @JvmField internal var mPeriodKey: VirtualKeyboardKey? = null
    @JvmField internal var mMinusKey: VirtualKeyboardKey? = null
    @JvmField internal var mCapsKey: VirtualKeyboardKey? = null
    @JvmField internal var mEnterKey: VirtualKeyboardKey? = null
    @JvmField internal var mBkspKey: VirtualKeyboardKey? = null
    @JvmField internal var mSymbolToggleKey: VirtualKeyboardKey? = null
    @JvmField internal var mCornerDismissKey: VirtualKeyboardKey? = null
    @JvmField internal var mTouchScrollPadKey: VirtualKeyboardKey? = null

    @JvmField var mSplitLeftPctX = 0f
    @JvmField var mSplitLeftPctY = 0f
    @JvmField var mSplitRightPctX = 0f
    @JvmField var mSplitRightPctY = 0f
    private var mSplitDragEnabled = false
    private var mSplitDragActive = false
    private var mSplitDragRight = false
    private var mSplitDragStartX = 0f
    private var mSplitDragStartY = 0f
    private var mSplitDragStartPctX = 0f
    private var mSplitDragStartPctY = 0f
    @JvmField val mLeftClusterRect = RectF()
    @JvmField val mRightClusterRect = RectF()
    private val mClusterTmp = RectF()

    private var mIsTouchScrolling = false
    private var mTouchScrollPointerId = -1
    private var mTouchScrollLastY = 0f

    private var mSpaceSwipeActive = false
    private var mSpaceDragStartX = 0f
    private var mSpaceLastMoveX = 0f

    private var mDismissListener: OnDismissListener? = null
    private val activePointers = SparseArray<VirtualKeyboardKey>()
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var isDragging = false
    private val dragHandleHeight: Int = dpToPx(20f)

    private var screenWidth = 0
    private var screenHeight = 0
    private var listener: OnKeyEventListener? = null

    var isSplitArcMode: Boolean = false
        private set
    private var mAnimProgress = 1.0f
    private var mAnimator: ValueAnimator? = null

    private val mLongPressHandler = Handler(Looper.getMainLooper())
    private var mPendingLongPressKey: VirtualKeyboardKey? = null
    private var mWingRepeatRunnable: Runnable? = null

    private val mRenderer = VirtualKeyboardRenderer()
    private var keyHeight = 0
    private val padding = 4

    init {
        updateScreenSize()
        initKeys()
        isFocusable = true
        isFocusableInTouchMode = true
        clipToOutline = false
        bringToFront()
    }

    fun setOnDismissListener(l: OnDismissListener?) {
        mDismissListener = l
    }

    fun setOnKeyEventListener(l: OnKeyEventListener?) {
        listener = l
    }

    fun updateScreenSize() {
        try {
            val pp = parent
            if (pp is View) {
                val pw = pp.width
                val ph = pp.height
                if (pw > 0 && ph > 0) {
                    screenWidth = pw
                    screenHeight = ph
                    checkOrientationMode()
                    return
                }
            }
            resources?.let { res ->
                screenWidth = res.displayMetrics.widthPixels
                screenHeight = res.displayMetrics.heightPixels
                checkOrientationMode()
            }
        } catch (e: Exception) {
            Log.e(TAG, "updateScreenSize error", e)
            screenWidth = 1920
            screenHeight = 1080
        }
    }

    private fun prefs(): SharedPreferences = AppSettingsStore.prefs(context)

    private fun checkOrientationMode() {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        isSplitArcMode = isLandscape && prefs().getBoolean(KEY_LANDSCAPE_SPLIT_ARC, true)
        if (isSplitArcMode && !mSplitDragActive) loadSplitOffsets()
    }

    private fun loadSplitOffsets() {
        val p = prefs()
        mSplitLeftPctX = p.getFloat(KEY_SPLIT_LEFT_X, 0f)
        mSplitLeftPctY = p.getFloat(KEY_SPLIT_LEFT_Y, 0f)
        mSplitRightPctX = p.getFloat(KEY_SPLIT_RIGHT_X, 0f)
        mSplitRightPctY = p.getFloat(KEY_SPLIT_RIGHT_Y, 0f)
    }

    private fun saveSplitOffsets() {
        prefs().edit()
            .putFloat(KEY_SPLIT_LEFT_X, mSplitLeftPctX)
            .putFloat(KEY_SPLIT_LEFT_Y, mSplitLeftPctY)
            .putFloat(KEY_SPLIT_RIGHT_X, mSplitRightPctX)
            .putFloat(KEY_SPLIT_RIGHT_Y, mSplitRightPctY)
            .apply()
    }

    fun applyContainerLayoutParams(): Boolean {
        updateScreenSize()
        val lp = layoutParams ?: return false
        if (isSplitArcMode) {
            if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT ||
                lp.height != ViewGroup.LayoutParams.MATCH_PARENT
            ) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT
                layoutParams = lp
            }
            translationX = 0f
            translationY = 0f
            return false
        }
        if (lp.width != ViewGroup.LayoutParams.WRAP_CONTENT ||
            lp.height != ViewGroup.LayoutParams.WRAP_CONTENT
        ) {
            lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            layoutParams = lp
            return false
        }
        return true
    }

    fun setSplitDragEnabled(enabled: Boolean) {
        mSplitDragEnabled = enabled
        if (!enabled) mSplitDragActive = false
    }

    fun refreshKeyboardPreferences() {
        updateScreenSize()
        initArcKeys()
        initTopWings()
        if (width > 0 && height > 0) {
            if (isSplitArcMode) {
                layoutSplitArc(width, height)
            } else {
                keyHeight = VirtualKeyboardLayoutHelper.layoutPortraitKeys(width, height, dragHandleHeight, padding, keys)
            }
        }
        applySymbolLayer()
        requestLayout()
        invalidate()
    }

    fun showWithAnimation() {
        cancelAnimation()
        checkOrientationMode()
        rotation = 0f
        visibility = VISIBLE
        bringToFront()
        mAnimProgress = 0f

        mAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener { a ->
                mAnimProgress = a.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    mAnimProgress = 1f
                    invalidate()
                }
            })
            start()
        }
    }

    fun hideWithAnimation(onComplete: Runnable?) {
        cancelAnimation()
        mAnimator = ValueAnimator.ofFloat(mAnimProgress, 0f).apply {
            duration = 150
            interpolator = AccelerateInterpolator(1.5f)
            addUpdateListener { a ->
                mAnimProgress = a.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    mAnimProgress = 0f
                    visibility = GONE
                    onComplete?.run()
                    mDismissListener?.onDismiss()
                }
            })
            start()
        }
    }

    private fun cancelAnimation() {
        mAnimator?.cancel()
        mAnimator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        try {
            var p = parent
            while (p is ViewGroup) {
                p.clipChildren = false
                p.clipToPadding = false
                p = p.parent
            }
            (rootView as? ViewGroup)?.let {
                it.clipChildren = false
                it.clipToPadding = false
            }
            bringToFront()
        } catch (e: Exception) {
            Log.e(TAG, "onAttachedToWindow error", e)
        }
    }

    override fun setVisibility(visibility: Int) {
        try {
            super.setVisibility(visibility)
            if (visibility == VISIBLE) {
                checkOrientationMode()
                post {
                    try {
                        setInitialPosition()
                        applySymbolLayer()
                    } catch (e: Exception) {
                        Log.e(TAG, "setVisibility VISIBLE init error", e)
                    }
                }
            } else if (visibility == GONE) {
                resetAllKeyStates()
                applySymbolLayer()
                invalidate()
            }
        } catch (e: Exception) {
            Log.e(TAG, "setVisibility error", e)
        }
    }

    private fun resetAllKeyStates() {
        leftShiftOn = false
        leftCtrlOn = false
        leftAltOn = false
        leftMetaOn = false
        mCapsState = CAPS_OFF
        symbolLayerActive = false
        mSymbolLayer = 0
        mAutoReturnToAbcOnSpace = false
        keys.forEach { it.modActive = false; it.pressed = false }
        mArcKeys.forEach { it.modActive = false; it.pressed = false }
        mWingKeys.forEach { it.pressed = false; it.modActive = false }
        listOf(
            mLeftSpaceKey, mRightSpaceKey, mCommaKey, mPeriodKey, mMinusKey,
            mCapsKey, mEnterKey, mBkspKey, mSymbolToggleKey, mCornerDismissKey
        ).forEach { it?.pressed = false }
    }

    private fun initKeys() {
        VirtualKeyboardKey.buildStandardKeys(keys)
        initArcKeys()
        initTopWings()

        mLeftSpaceKey = VirtualKeyboardKey("", KeyEvent.KEYCODE_SPACE, 1f, false).apply {
            isSpace = true
            internalLabel = "SpaceL"
        }
        mRightSpaceKey = VirtualKeyboardKey("", KeyEvent.KEYCODE_SPACE, 1f, false).apply {
            isSpace = true
            internalLabel = "SpaceR"
        }
        mCommaKey = VirtualKeyboardKey(",", KeyEvent.KEYCODE_COMMA, 1f, false).apply { internalLabel = "," }
        mPeriodKey = VirtualKeyboardKey(".", KeyEvent.KEYCODE_PERIOD, 1f, false).apply { internalLabel = "." }
        mMinusKey = VirtualKeyboardKey("-", KeyEvent.KEYCODE_MINUS, 1f, false).apply { internalLabel = "-" }
        mCapsKey = VirtualKeyboardKey("Caps", KeyEvent.KEYCODE_CAPS_LOCK, 1f, false).apply { internalLabel = "Caps" }
        mEnterKey = VirtualKeyboardKey("Enter", KeyEvent.KEYCODE_ENTER, 1f, false).apply { internalLabel = "Enter" }
        mBkspKey = VirtualKeyboardKey("BKSP", KeyEvent.KEYCODE_DEL, 1f, false).apply { internalLabel = "BKSP" }
        mSymbolToggleKey = VirtualKeyboardKey("?123", KeyEvent.KEYCODE_UNKNOWN, 1f, false).apply { isSymbolToggle = true }
        mCornerDismissKey = VirtualKeyboardKey("DOWN", KeyEvent.KEYCODE_UNKNOWN, 1f, false).apply { isCornerDismiss = true }
        mTouchScrollPadKey = VirtualKeyboardKey("SCROLL", KeyEvent.KEYCODE_UNKNOWN, 1f, false).apply { isTouchScrollPad = true }
    }

    fun isRightHanded(): Boolean = "right" == prefs().getString(KEY_KEYBOARD_HANDEDNESS, "left")
    fun isTouchScrollEnabled(): Boolean = prefs().getBoolean("enable_touch_scroll_pad", true)
    fun getKeyboardTheme(): Int = prefs().getInt(KEY_KEYBOARD_THEME, THEME_FILLED)

    private fun initArcKeys() = VirtualKeyboardKey.buildArcKeys(mArcKeys, mSymbolLayer, isRightHanded())
    private fun initTopWings() = VirtualKeyboardKey.buildTopWings(context, mWingKeys)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        try {
            updateScreenSize()
            if (isSplitArcMode) {
                val pw = MeasureSpec.getSize(widthMeasureSpec).let { if (it <= 0) screenWidth else it }
                val ph = MeasureSpec.getSize(heightMeasureSpec).let { if (it <= 0) screenHeight else it }
                setMeasuredDimension(pw, ph)
                return
            }
            var desiredWidth = maxOf(400, (screenWidth * 0.45f).toInt())
            val maxWidth = MeasureSpec.getSize(widthMeasureSpec)
            if (maxWidth > 0 && desiredWidth > maxWidth) desiredWidth = maxWidth
            val rowCount = KeyboardKeySpecs.STANDARD_ROWS.size
            val keyH = dpToPx(32f)
            var totalHeight = dragHandleHeight + padding + rowCount * (keyH + padding) + padding
            if (totalHeight <= 0) totalHeight = 350
            setMeasuredDimension(desiredWidth, totalHeight)
        } catch (e: Exception) {
            Log.e(TAG, "onMeasure error", e)
            setMeasuredDimension(600, 350)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateScreenSize()
        try {
            rotation = 0f
            if (isSplitArcMode) {
                layoutSplitArc(w, h)
            } else {
                keyHeight = VirtualKeyboardLayoutHelper.layoutPortraitKeys(w, h, dragHandleHeight, padding, keys)
                post { setInitialPosition() }
            }
        } catch (e: Exception) {
            Log.e(TAG, "onSizeChanged error", e)
        }
    }

    private fun layoutSplitArc(viewW: Int, viewH: Int) {
        VirtualKeyboardLayoutHelper.layoutSplitArc(
            this, viewW, viewH, prefs(), resources.displayMetrics.density,
            mSymbolLayer, isRightHanded(), isTouchScrollEnabled()
        )
    }

    private fun saveKeyboardPosition() {
        val pp = parent as? View ?: return
        val pw = pp.width
        val ph = pp.height
        if (pw <= 0 || ph <= 0) return
        val px = (translationX + width * 0.5f) / pw
        val py = (translationY + height * 0.5f) / ph
        prefs().edit().putFloat("keyboard_pos_x_pct", px).putFloat("keyboard_pos_y_pct", py).apply()
    }

    fun setInitialPosition() {
        if (isSplitArcMode) {
            translationX = 0f
            translationY = 0f
            bringToFront()
            return
        }
        try {
            if (width == 0 || height == 0) {
                post { setInitialPosition() }
                return
            }
            val w = width
            val h = height
            val pp = parent as? View
            val pw = pp?.width ?: 0
            val ph = pp?.height ?: 0
            if (pw <= 0 || ph <= 0) {
                post { setInitialPosition() }
                return
            }
            val p = prefs()
            val savedX = p.getFloat("keyboard_pos_x_pct", -1f)
            val savedY = p.getFloat("keyboard_pos_y_pct", -1f)
            val x = if (savedX >= 0f && savedY >= 0f) savedX * pw - w * 0.5f else (pw - w) / 2f
            val y = if (savedX >= 0f && savedY >= 0f) savedY * ph - h * 0.5f else (ph - h - dpToPx(50f)).toFloat()
            translationX = x.coerceIn(0f, (pw - w).toFloat())
            translationY = y.coerceIn(0f, (ph - h).toFloat())
            bringToFront()
        } catch (e: Exception) {
            Log.e(TAG, "setInitialPosition error", e)
        }
    }

    private fun updateSymbolLayer() {
        symbolLayerActive = leftShiftOn
        applySymbolLayer()
    }

    private fun applySymbolLayer() {
        try {
            for (k in keys) {
                val sym = k.symbolChar
                if (k.hasSymbol && sym != null) {
                    if (symbolLayerActive) {
                        k.currentLabel = sym
                        k.currentKeyCode = getKeyCodeForSymbol(sym)
                    } else {
                        k.currentLabel = k.defaultLabel
                        k.currentKeyCode = k.defaultKeyCode
                    }
                }
                when (k.internalLabel) {
                    "ShiftL", "ShiftR" -> k.modActive = leftShiftOn
                    "CtrlL" -> k.modActive = leftCtrlOn
                    "AltL" -> k.modActive = leftAltOn
                    "Caps" -> k.modActive = mCapsState != CAPS_OFF
                }
            }
            for (k in mWingKeys) {
                if ("Caps" == k.internalLabel) k.modActive = mCapsState != CAPS_OFF
            }
            invalidate()
        } catch (e: Exception) {
            Log.e(TAG, "applySymbolLayer error", e)
        }
    }

    private fun getKeyCodeForSymbol(symbol: String): Int {
        for ((key, value) in KeyboardKeySpecs.SYMBOL_CHAR_MAP) {
            if (value == symbol) return KeyboardKeySpecs.getKeyCodeForLabel(key)
        }
        return KeyEvent.KEYCODE_UNKNOWN
    }

    private fun sendKey(keyCode: Int, down: Boolean) {
        val l = listener ?: return
        val scan = KeyCodeMapper.getScanCode(keyCode)
        if (scan != -1) {
            if (down) l.onKeyDown(scan) else l.onKeyUp(scan)
        }
    }

    private fun sendKeyWithCaps(keyCode: Int, down: Boolean) {
        if (listener == null) return
        val isLetter = keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z
        if (isLetter && mCapsState != CAPS_OFF) {
            if (down) {
                sendKey(KeyEvent.KEYCODE_SHIFT_LEFT, true)
                sendKey(keyCode, true)
            } else {
                sendKey(keyCode, false)
                sendKey(KeyEvent.KEYCODE_SHIFT_LEFT, false)
            }
        } else {
            sendKey(keyCode, down)
        }
    }

    private fun executeCombination(targetKey: VirtualKeyboardKey) {
        val mods = ArrayList<VirtualKeyboardKey>()
        val all = ArrayList<VirtualKeyboardKey>(keys.size + mArcKeys.size + mWingKeys.size).apply {
            addAll(keys)
            addAll(mArcKeys)
            addAll(mWingKeys)
        }
        for (k in all) {
            if (isLeftModifier(k) && getLeftModifierState(k) && k !in mods) mods.add(k)
        }
        for (i in 0 until activePointers.size()) {
            val held = activePointers.valueAt(i)
            if (held != null && held.isWing && isLeftModifier(held) && held !in mods) mods.add(held)
        }
        if (mods.isEmpty()) return

        mods.forEach { sendKeyData(it, true) }

        val lbl = targetKey.currentLabel ?: targetKey.defaultLabel
        val info = KeyboardKeySpecs.SYMBOL_MAP[lbl]
        if (info != null) {
            if (info.needsShift) sendKey(KeyEvent.KEYCODE_SHIFT_LEFT, true)
            sendKey(info.baseKeyCode, true)
            sendKey(info.baseKeyCode, false)
            if (info.needsShift) sendKey(KeyEvent.KEYCODE_SHIFT_LEFT, false)
        } else if (targetKey.isWing && targetKey.customAction != null) {
            dispatchWingAction(targetKey.customAction, true)
            dispatchWingAction(targetKey.customAction, false)
        } else {
            sendKey(targetKey.currentKeyCode, true)
            sendKey(targetKey.currentKeyCode, false)
        }

        for (i in mods.size - 1 downTo 0) sendKeyData(mods[i], false)

        leftShiftOn = false
        leftCtrlOn = false
        leftAltOn = false
        leftMetaOn = false
        all.forEach { if (isLeftModifier(it)) it.modActive = false }
        consumeCapsOnce(targetKey.currentKeyCode)
        updateSymbolLayer()
        invalidate()
    }

    private fun dispatchNormalOrSymbolKey(key: VirtualKeyboardKey, isDown: Boolean) {
        val lbl = key.currentLabel ?: key.defaultLabel
        val info = KeyboardKeySpecs.SYMBOL_MAP[lbl]
        if (info != null) {
            if (isDown) {
                if (info.needsShift) sendKey(KeyEvent.KEYCODE_SHIFT_LEFT, true)
                sendKey(info.baseKeyCode, true)
                sendKey(info.baseKeyCode, false)
                if (info.needsShift) sendKey(KeyEvent.KEYCODE_SHIFT_LEFT, false)
                if (mSymbolLayer > 0 && !(lbl.length == 1 && lbl[0].isDigit())) {
                    mAutoReturnToAbcOnSpace = true
                }
            }
            return
        }

        if (lbl.length == 1 && !lbl[0].isLetterOrDigit()) {
            if (isDown) {
                listener?.onTextInput(lbl)
                if (mSymbolLayer > 0) mAutoReturnToAbcOnSpace = true
            }
            return
        }

        val code = key.currentKeyCode
        if (isDown) {
            sendKeyWithCaps(code, true)
        } else {
            sendKeyWithCaps(code, false)
            consumeCapsOnce(code)
        }
    }

    private fun isLeftModifier(k: VirtualKeyboardKey?): Boolean =
        when (k?.internalLabel) {
            "ShiftL", "CtrlL", "AltL", "MetaL", "ShiftR", "CtrlR", "AltR" -> true
            else -> false
        }

    private fun getLeftModifierState(k: VirtualKeyboardKey?): Boolean =
        when (k?.internalLabel) {
            "ShiftL", "ShiftR" -> leftShiftOn
            "CtrlL", "CtrlR" -> leftCtrlOn
            "AltL", "AltR" -> leftAltOn
            "MetaL" -> leftMetaOn
            else -> false
        }

    private fun tapCapsKey() {
        val now = SystemClock.uptimeMillis()
        mCapsState = when (mCapsState) {
            CAPS_LOCK -> CAPS_OFF
            CAPS_ONCE -> if (now - mLastCapsTapTime <= CAPS_DOUBLE_TAP_MS) CAPS_LOCK else CAPS_OFF
            else -> CAPS_ONCE
        }
        mLastCapsTapTime = now
        applySymbolLayer()
        invalidate()
    }

    private fun consumeCapsOnce(keyCode: Int) {
        if (mCapsState == CAPS_ONCE && isPrintableKeyCode(keyCode)) {
            mCapsState = CAPS_OFF
            applySymbolLayer()
        }
    }

    private fun isPrintableKeyCode(keyCode: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SPACE || keyCode == KeyEvent.KEYCODE_UNKNOWN) return false
        if (isDirectionKey(keyCode)) return false
        if (keyCode == KeyEvent.KEYCODE_MOVE_HOME || keyCode == KeyEvent.KEYCODE_MOVE_END) return false
        if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL) return false
        if (keyCode == KeyEvent.KEYCODE_ENTER) return false
        return keyCode > 0
    }

    private fun toggleLeftModifier(k: VirtualKeyboardKey) {
        val newState = when (k.internalLabel) {
            "ShiftL", "ShiftR" -> (!leftShiftOn).also { leftShiftOn = it }
            "CtrlL", "CtrlR" -> (!leftCtrlOn).also { leftCtrlOn = it }
            "AltL", "AltR" -> (!leftAltOn).also { leftAltOn = it }
            "MetaL" -> (!leftMetaOn).also { leftMetaOn = it }
            else -> return
        }
        k.modActive = newState
        updateSymbolLayer()
        invalidate()
    }

    private fun hasAnyActiveModifier(): Boolean =
        leftShiftOn || leftCtrlOn || leftAltOn || leftMetaOn ||
            mWingKeys.any { it.modActive && isLeftModifier(it) }

    private fun isHapticEnabled(): Boolean = prefs().getBoolean(KEY_HAPTIC_FEEDBACK, true)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return try {
            val action = event.actionMasked
            val x = event.x
            val y = event.y

            if (!isSplitArcMode && action == MotionEvent.ACTION_DOWN && y < dragHandleHeight) {
                isDragging = true
                lastRawX = x
                lastRawY = y
                bringToFront()
                return true
            }

            if (!isSplitArcMode && isDragging) {
                when (action) {
                    MotionEvent.ACTION_MOVE -> {
                        translationX += event.x - lastRawX
                        translationY += event.y - lastRawY
                        lastRawX = event.x
                        lastRawY = event.y
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        isDragging = false
                        saveKeyboardPosition()
                    }
                }
                return true
            }

            if (isSplitArcMode && handleSplitHalfDrag(action, x, y)) return true

            val pointerIndex = event.actionIndex
            val pointerId = event.getPointerId(pointerIndex)
            val touchX = event.getX(pointerIndex)
            val touchY = event.getY(pointerIndex)
            val hitKey = VirtualKeyboardLayoutHelper.findKeyAt(
                this, touchX, touchY, isSplitArcMode, isTouchScrollEnabled()
            )

            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
                    handlePointerDown(action, pointerId, touchX, touchY, hitKey)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
                    handlePointerUp(pointerId)
                MotionEvent.ACTION_MOVE -> handlePointerMove(event)
                MotionEvent.ACTION_CANCEL -> {
                    handleTouchCancel()
                    true
                }
                else -> true
            }
        } catch (e: Exception) {
            Log.e(TAG, "onTouchEvent error", e)
            false
        }
    }

    private fun handlePointerDown(
        action: Int,
        pointerId: Int,
        touchX: Float,
        touchY: Float,
        hitKey: VirtualKeyboardKey?
    ): Boolean {
        if (action == MotionEvent.ACTION_POINTER_DOWN || activePointers.size() > 0) {
            mPendingLongPressKey = null
            mLongPressHandler.removeCallbacksAndMessages(null)
        }
        if (hitKey == null) return false

        if (isHapticEnabled()) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

        if (hitKey === mTouchScrollPadKey) {
            mIsTouchScrolling = true
            mTouchScrollPointerId = pointerId
            mTouchScrollLastY = touchY
            activePointers.put(pointerId, hitKey)
            hitKey.pressed = true
            invalidate()
            return true
        }

        if (hitKey === mCornerDismissKey || hitKey.isCornerDismiss) {
            hideWithAnimation(null)
            return true
        }

        if (hitKey === mSymbolToggleKey || hitKey.isSymbolToggle) {
            mSymbolLayer = if (mSymbolLayer == 0) 1 else 0
            mAutoReturnToAbcOnSpace = false
            initArcKeys()
            layoutSplitArc(width, height)
            invalidate()
            return true
        }

        if (hitKey === mCapsKey || "Caps" == hitKey.internalLabel) {
            if (mSymbolLayer == 1 || mSymbolLayer == 2) {
                mSymbolLayer = if (mSymbolLayer == 1) 2 else 1
                initArcKeys()
                layoutSplitArc(width, height)
                invalidate()
            } else {
                tapCapsKey()
            }
            return true
        }

        if (isLeftModifier(hitKey)) {
            toggleLeftModifier(hitKey)
            return true
        }

        if (hitKey.isWing) {
            activePointers.put(pointerId, hitKey)
            hitKey.pressed = true
            if (hasAnyActiveModifier()) {
                hitKey.comboFired = true
                executeCombination(hitKey)
            } else {
                val act = hitKey.customAction
                if (act != null) dispatchWingAction(act, true) else sendKey(hitKey.currentKeyCode, true)
                startWingRepeat(hitKey)
            }
            invalidate()
            return true
        }

        if (hitKey === mLeftSpaceKey || hitKey === mRightSpaceKey) {
            activePointers.put(pointerId, hitKey)
            hitKey.pressed = true
            mSpaceSwipeActive = false
            mSpaceDragStartX = touchX
            mSpaceLastMoveX = touchX
            invalidate()
            return true
        }

        if (hitKey.isArc && hitKey.longPressNumber != null) {
            mPendingLongPressKey = hitKey
            mLongPressHandler.postDelayed({
                if (mPendingLongPressKey === hitKey) {
                    mPendingLongPressKey = null
                    hitKey.longPressFired = true
                    if (isHapticEnabled()) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    val numKeyCode = KeyboardKeySpecs.getKeyCodeForLabel(hitKey.longPressNumber!!)
                    sendKey(numKeyCode, true)
                    postDelayed({ sendKey(numKeyCode, false) }, 40)
                    hitKey.pressed = false
                    invalidate()
                }
            }, 350)
        }

        activePointers.put(pointerId, hitKey)
        hitKey.pressed = true
        if (hasAnyActiveModifier()) {
            hitKey.comboFired = true
            executeCombination(hitKey)
        } else if (hitKey.longPressNumber == null) {
            val code = hitKey.currentKeyCode
            if (isDirectionKey(code) || code == KeyEvent.KEYCODE_MOVE_HOME || code == KeyEvent.KEYCODE_MOVE_END) {
                sendKey(code, true)
            } else {
                dispatchNormalOrSymbolKey(hitKey, true)
            }
        }
        invalidate()
        return true
    }

    private fun handlePointerUp(pointerId: Int): Boolean {
        mPendingLongPressKey = null
        mLongPressHandler.removeCallbacksAndMessages(null)

        val released = activePointers.get(pointerId)
            ?: return mIsTouchScrolling || activePointers.size() > 0

        if (released === mTouchScrollPadKey || pointerId == mTouchScrollPointerId) {
            mIsTouchScrolling = false
            mTouchScrollPointerId = -1
            mTouchScrollPadKey?.pressed = false
            activePointers.remove(pointerId)
            invalidate()
            if (released === mTouchScrollPadKey) return true
        }

        when {
            released.comboFired -> released.comboFired = false
            released.isArc && released.longPressNumber != null -> {
                if (!released.longPressFired) {
                    if (hasAnyActiveModifier()) {
                        executeCombination(released)
                    } else {
                        dispatchNormalOrSymbolKey(released, true)
                        postDelayed({ dispatchNormalOrSymbolKey(released, false) }, 30)
                    }
                }
                released.longPressFired = false
            }
            released.isWing && !isLeftModifier(released) -> {
                stopWingRepeat()
                val act = released.customAction
                if (act != null) dispatchWingAction(act, false) else sendKey(released.currentKeyCode, false)
            }
            released === mLeftSpaceKey || released === mRightSpaceKey -> {
                if (mSpaceSwipeActive) {
                    mSpaceSwipeActive = false
                } else if (hasAnyActiveModifier()) {
                    released.comboFired = true
                    executeCombination(released)
                } else {
                    sendKey(KeyEvent.KEYCODE_SPACE, true)
                    postDelayed({ sendKey(KeyEvent.KEYCODE_SPACE, false) }, 30)
                    if (mAutoReturnToAbcOnSpace && mSymbolLayer > 0) {
                        mAutoReturnToAbcOnSpace = false
                        mSymbolLayer = 0
                        initArcKeys()
                        layoutSplitArc(width, height)
                    }
                }
            }
            else -> {
                val relCode = released.currentKeyCode
                if (isDirectionKey(relCode) || relCode == KeyEvent.KEYCODE_MOVE_HOME || relCode == KeyEvent.KEYCODE_MOVE_END) {
                    sendKey(relCode, false)
                } else if (!isLeftModifier(released) && "Caps" != released.internalLabel) {
                    dispatchNormalOrSymbolKey(released, false)
                }
            }
        }
        released.pressed = false
        activePointers.remove(pointerId)
        invalidate()
        return true
    }

    private fun handlePointerMove(event: MotionEvent): Boolean {
        if (!mIsTouchScrolling && activePointers.size() == 0) return false
        if (mIsTouchScrolling && mTouchScrollPointerId >= 0) {
            val idx = event.findPointerIndex(mTouchScrollPointerId)
            if (idx >= 0) {
                val py = event.getY(idx)
                val dy = py - mTouchScrollLastY
                mTouchScrollLastY = py
                if (abs(dy) > 0.5f) listener?.onScroll(dy)
            }
        }

        val density = resources.displayMetrics.density
        for (i in 0 until activePointers.size()) {
            val pid = activePointers.keyAt(i)
            val key = activePointers.valueAt(i)
            if (key === mTouchScrollPadKey) continue
            val idx = event.findPointerIndex(pid)
            if (idx < 0) continue
            val px = event.getX(idx)
            val py = event.getY(idx)

            if (key === mLeftSpaceKey || key === mRightSpaceKey) {
                val totalDx = px - mSpaceDragStartX
                if (!mSpaceSwipeActive && abs(totalDx) > 10f * density) {
                    mSpaceSwipeActive = true
                    mSpaceLastMoveX = px
                }
                if (mSpaceSwipeActive) {
                    var delta = px - mSpaceLastMoveX
                    val stepPx = 9f * density
                    while (delta >= stepPx) {
                        sendKey(KeyEvent.KEYCODE_DPAD_RIGHT, true)
                        sendKey(KeyEvent.KEYCODE_DPAD_RIGHT, false)
                        if (isHapticEnabled()) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        delta -= stepPx
                        mSpaceLastMoveX += stepPx
                    }
                    while (delta <= -stepPx) {
                        sendKey(KeyEvent.KEYCODE_DPAD_LEFT, true)
                        sendKey(KeyEvent.KEYCODE_DPAD_LEFT, false)
                        if (isHapticEnabled()) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        delta += stepPx
                        mSpaceLastMoveX -= stepPx
                    }
                }
                continue
            }

            val stillHit = if (key.isWing) key.wingBounds.contains(px, py) else key.rect.contains(px.toInt(), py.toInt())
            if (!stillHit) {
                mPendingLongPressKey = null
                mLongPressHandler.removeCallbacksAndMessages(null)
                key.pressed = false
                if (key.comboFired) {
                    key.comboFired = false
                } else if (key.isWing && key.customAction != null) {
                    if (!(isLeftModifier(key) && HudAction.TYPE_MODIFIER == key.customAction!!.type)) {
                        dispatchWingAction(key.customAction, false)
                    }
                } else if (!key.longPressFired && key !== mLeftSpaceKey && key !== mRightSpaceKey) {
                    val kc = key.currentKeyCode
                    if (isDirectionKey(kc) || kc == KeyEvent.KEYCODE_MOVE_HOME || kc == KeyEvent.KEYCODE_MOVE_END) {
                        sendKey(kc, false)
                    } else if (!isLeftModifier(key) && "Caps" != key.internalLabel) {
                        dispatchNormalOrSymbolKey(key, false)
                    }
                }
                key.longPressFired = false
                activePointers.remove(pid)
                invalidate()
            }
        }
        return true
    }

    private fun handleTouchCancel() {
        stopWingRepeat()
        mPendingLongPressKey = null
        mLongPressHandler.removeCallbacksAndMessages(null)
        mIsTouchScrolling = false
        mTouchScrollPointerId = -1
        mTouchScrollPadKey?.pressed = false
        for (i in 0 until activePointers.size()) {
            val key = activePointers.valueAt(i)
            key.pressed = false
            key.longPressFired = false
            if (key === mTouchScrollPadKey) continue
            if (key.comboFired) {
                key.comboFired = false
            } else if (key.isWing && key.customAction != null) {
                if (!(isLeftModifier(key) && HudAction.TYPE_MODIFIER == key.customAction!!.type)) {
                    dispatchWingAction(key.customAction, false)
                }
            } else if (key !== mLeftSpaceKey && key !== mRightSpaceKey) {
                val kc = key.currentKeyCode
                if (isDirectionKey(kc) || kc == KeyEvent.KEYCODE_MOVE_HOME || kc == KeyEvent.KEYCODE_MOVE_END) {
                    sendKey(kc, false)
                } else if (!isLeftModifier(key) && "Caps" != key.internalLabel) {
                    dispatchNormalOrSymbolKey(key, false)
                }
            }
        }
        activePointers.clear()
        leftShiftOn = false
        leftCtrlOn = false
        leftAltOn = false
        leftMetaOn = false
        updateSymbolLayer()
        invalidate()
    }

    private fun dispatchWingAction(action: HudAction?, isDown: Boolean) {
        val l = listener ?: return
        if (action == null) return
        when (action.type) {
            HudAction.TYPE_KEY, HudAction.TYPE_MODIFIER ->
                if (isDown) l.onKeyDown(action.code) else l.onKeyUp(action.code)
            HudAction.TYPE_COMBO -> if (isDown) {
                HudAction.sendComboKeys(this, action.comboKeys) { down, code ->
                    if (down) l.onKeyDown(code) else l.onKeyUp(code)
                }
            }
            HudAction.TYPE_TEXT -> if (isDown && action.text.isNotEmpty()) l.onTextInput(action.text)
            HudAction.TYPE_SYSTEM -> if (isDown) {
                when (action.systemCommand) {
                    "clipboard_push" -> l.onClipboardPush()
                    "clipboard_pull" -> l.onClipboardPull()
                }
            }
        }
    }

    private fun sendKeyData(key: VirtualKeyboardKey?, isDown: Boolean) {
        if (key == null) return
        val act = key.customAction
        if (key.isWing && act != null &&
            (HudAction.TYPE_KEY == act.type || HudAction.TYPE_MODIFIER == act.type)
        ) {
            dispatchWingAction(act, isDown)
        } else {
            sendKey(key.currentKeyCode, isDown)
        }
    }

    private fun isDirectionKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_DPAD_UP ||
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT

    private fun startWingRepeat(key: VirtualKeyboardKey?) {
        stopWingRepeat()
        if (key == null) return
        val code = key.currentKeyCode
        val repeatable = isDirectionKey(code) ||
            code == KeyEvent.KEYCODE_FORWARD_DEL ||
            code == KeyEvent.KEYCODE_DEL ||
            code == KeyEvent.KEYCODE_TAB ||
            code == KeyEvent.KEYCODE_PAGE_UP ||
            code == KeyEvent.KEYCODE_PAGE_DOWN ||
            key.customAction?.repeat == true
        if (!repeatable) return

        val runnable = object : Runnable {
            override fun run() {
                if (key.pressed) {
                    if (isHapticEnabled()) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    val act = key.customAction
                    if (act != null) {
                        dispatchWingAction(act, true)
                        postDelayed({ dispatchWingAction(act, false) }, 20)
                    } else {
                        sendKey(key.currentKeyCode, true)
                        postDelayed({ sendKey(key.currentKeyCode, false) }, 20)
                    }
                    mLongPressHandler.postDelayed(this, WING_REPEAT_INTERVAL_MS)
                }
            }
        }
        mWingRepeatRunnable = runnable
        mLongPressHandler.postDelayed(runnable, WING_REPEAT_INITIAL_DELAY_MS)
    }

    private fun stopWingRepeat() {
        mWingRepeatRunnable?.let {
            mLongPressHandler.removeCallbacks(it)
            mWingRepeatRunnable = null
        }
    }

    private fun handleSplitHalfDrag(action: Int, x: Float, y: Float): Boolean {
        if (!mSplitDragEnabled) {
            mSplitDragActive = false
            return false
        }
        if (action == MotionEvent.ACTION_DOWN) {
            if (activePointers.size() > 0) return false
            if (VirtualKeyboardLayoutHelper.findKeyAt(this, x, y, isSplitArcMode, isTouchScrollEnabled()) != null) {
                return false
            }
            val onLeft = mLeftClusterRect.contains(x, y)
            val onRight = mRightClusterRect.contains(x, y)
            if (!onLeft && !onRight) return false
            val right = if (onLeft && onRight) {
                VirtualKeyboardLayoutHelper.distanceToRect(mRightClusterRect, x, y) <
                    VirtualKeyboardLayoutHelper.distanceToRect(mLeftClusterRect, x, y)
            } else {
                onRight
            }
            mSplitDragActive = true
            mSplitDragRight = right
            mSplitDragStartX = x
            mSplitDragStartY = y
            mSplitDragStartPctX = if (right) mSplitRightPctX else mSplitLeftPctX
            mSplitDragStartPctY = if (right) mSplitRightPctY else mSplitLeftPctY
            bringToFront()
            return true
        }
        if (!mSplitDragActive) return false

        val w = width
        val h = height
        if (w <= 0 || h <= 0) return true

        if (action == MotionEvent.ACTION_MOVE) {
            val pctX = mSplitDragStartPctX + (x - mSplitDragStartX) / w
            val pctY = mSplitDragStartPctY + (y - mSplitDragStartY) / h
            val clamped = VirtualKeyboardLayoutHelper.clampHalfOffset(
                if (mSplitDragRight) mRightClusterRect else mLeftClusterRect,
                if (mSplitDragRight) mSplitRightPctX else mSplitLeftPctX,
                if (mSplitDragRight) mSplitRightPctY else mSplitLeftPctY,
                pctX, pctY, w, h, mClusterTmp, dpToPx(56f)
            )
            if (mSplitDragRight) {
                mSplitRightPctX = clamped[0]
                mSplitRightPctY = clamped[1]
            } else {
                mSplitLeftPctX = clamped[0]
                mSplitLeftPctY = clamped[1]
            }
            layoutSplitArc(w, h)
            invalidate()
            return true
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mSplitDragActive = false
            saveSplitOffsets()
            return true
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        try {
            val density = resources.displayMetrics.density
            val theme = getKeyboardTheme()
            if (isSplitArcMode) {
                mRenderer.drawSplitArc(
                    canvas, this, mAnimProgress, theme, density,
                    mSymbolLayer, mCapsState, mCapsState != CAPS_OFF || leftShiftOn,
                    isTouchScrollEnabled()
                )
                return
            }
            mRenderer.drawPortrait(
                canvas, width, height, dragHandleHeight,
                keyHeight, theme, density, mCapsState, keys
            )
        } catch (e: Exception) {
            Log.e(TAG, "onDraw error", e)
        }
    }

    private fun dpToPx(dp: Float): Int = try {
        (dp * resources.displayMetrics.density).roundToInt()
    } catch (_: Exception) {
        dp.roundToInt()
    }

    companion object {
        private const val TAG = "VirtualKeyboard"
        const val KEY_LANDSCAPE_SPLIT_ARC = "landscape_split_arc"
        private const val KEY_SPLIT_LEFT_X = "keyboard_split_left_x_pct"
        private const val KEY_SPLIT_LEFT_Y = "keyboard_split_left_y_pct"
        private const val KEY_SPLIT_RIGHT_X = "keyboard_split_right_x_pct"
        private const val KEY_SPLIT_RIGHT_Y = "keyboard_split_right_y_pct"
        const val KEY_SPLIT_ARC_TOP_WINGS = "split_arc_top_wings"

        const val KEY_HAPTIC_FEEDBACK = "haptic_feedback_enabled"
        const val KEY_KEYBOARD_HANDEDNESS = "keyboard_handedness"
        const val KEY_KEYBOARD_THEME = "keyboard_theme"

        const val THEME_FILLED = 0
        const val THEME_BORDER_ONLY = 1
        const val THEME_TRANSPARENT_FULL = 2

        private const val CAPS_OFF = 0
        private const val CAPS_ONCE = 1
        private const val CAPS_LOCK = 2
        private const val CAPS_DOUBLE_TAP_MS = 350L
        private const val WING_REPEAT_INITIAL_DELAY_MS = 320L
        private const val WING_REPEAT_INTERVAL_MS = 60L
    }
}
