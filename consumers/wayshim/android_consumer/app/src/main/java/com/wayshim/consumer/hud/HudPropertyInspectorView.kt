package com.wayshim.consumer.hud

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R

/**
 * Floating Property Inspector shell (Economist Editorial styling).
 * Sidebar tabs: Transform, Label, Event, Style.
 */
@SuppressLint("ViewConstructor")
class HudPropertyInspectorView(
    context: Context,
    private val mCallback: InspectorCallback?
) : LinearLayout(context), HudInspectorUi.Host {

    interface InspectorCallback {
        fun onModelChanged(button: HudButton)
        fun onDeleteRequested(button: HudButton)
        fun onDuplicateRequested(button: HudButton)
        fun onPickActionRequested(button: HudButton, targetSlot: Int) // 0=main, 1=popup, 2..5=directions, 6=long press
        fun onGroupAddKeyRequested(group: HudButton)
        fun onGroupAddExistingRequested(group: HudButton)
        fun onGroupChildRebindRequested(group: HudButton, child: HudButton)
        fun onGroupChildDetachRequested(group: HudButton, child: HudButton)
        fun onGroupChildRemoveRequested(group: HudButton, child: HudButton)
        fun onCloseRequested()
        fun onCancelRequested()
    }

    private var mActiveButton: HudButton? = null
    private var mIsProgrammaticChange = false
    private val mAspectRatioLocked = false
    private var mIsPreviewing = false

    private lateinit var mSidebarContainer: LinearLayout
    private lateinit var mTabButtons: Array<TextView>
    private var mCurrentTab = 0

    private lateinit var mTransformTab: InspectorTransformTab
    private lateinit var mLabelTab: InspectorLabelTab
    private lateinit var mEventTab: InspectorEventTab
    private lateinit var mStyleTab: InspectorStyleTab

    private var mDragStartX = 0f
    private var mDragStartY = 0f
    private var mUserPanelWidth = 0
    private var mUserPanelHeight = 0

    init {
        initView()
    }

    override fun activeButton(): HudButton? = mActiveButton

    override fun isProgrammaticChange(): Boolean = mIsProgrammaticChange

    override fun notifyModelChanged() {
        val btn = mActiveButton ?: return
        mCallback?.onModelChanged(btn)
    }

    override fun onPickAction(slot: Int) {
        val btn = mActiveButton ?: return
        mCallback?.onPickActionRequested(btn, slot)
    }

    override fun onSliderDragStart() {
        if (alpha > 0.0f) {
            animate().cancel()
            alpha = 0.0f
        }
    }

    override fun onSliderDragEnd() {
        animate().cancel()
        animate().alpha(1.0f).setDuration(120).start()
    }

    private fun dp(value: Float): Int = EditorialUi.dp(context, value)

    @SuppressLint("ClickableViewAccessibility")
    private fun initView() {
        orientation = VERTICAL
        setBackgroundResource(R.drawable.bg_editorial_popup)
        elevation = 0f
        isClickable = true

        val topRule = View(context).apply {
            setBackgroundColor(HudInspectorUi.COLOR_TAB_ACTIVE)
        }
        addView(topRule, LayoutParams(LayoutParams.MATCH_PARENT, dp(3f)))

        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val parent = parent as? View ?: return@addOnLayoutChangeListener
            translationX = translationX.coerceIn(0f, (parent.width - width).coerceAtLeast(0).toFloat())
            translationY = translationY.coerceIn(0f, (parent.height - height).coerceAtLeast(0).toFloat())
        }

        val centerArea = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        mDragStartX = event.rawX - translationX
                        mDragStartY = event.rawY - translationY
                    }
                    MotionEvent.ACTION_MOVE -> {
                        var targetX = event.rawX - mDragStartX
                        var targetY = event.rawY - mDragStartY
                        val p = parent as? View
                        if (p != null && p.width > 0 && p.height > 0) {
                            targetX = targetX.coerceIn(0f, (p.width - width).coerceAtLeast(0).toFloat())
                            targetY = targetY.coerceIn(0f, (p.height - height).coerceAtLeast(0).toFloat())
                        }
                        translationX = targetX
                        translationY = targetY
                    }
                }
                false
            }
        }

        mSidebarContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(HudInspectorUi.COLOR_NESTED)
            setPadding(0, dp(12f), 0, dp(12f))
            layoutParams = LayoutParams(dp(102f), LayoutParams.MATCH_PARENT)
        }

        val tabs = arrayOf(
            context.getString(R.string.hud_editor_transform),
            context.getString(R.string.hud_editor_label),
            context.getString(R.string.hud_editor_event),
            context.getString(R.string.hud_editor_style)
        )
        mTabButtons = Array(tabs.size) { tabIndex ->
            TextView(context).apply {
                text = tabs[tabIndex]
                textSize = 12f
                setTypeface(Typeface.SERIF, Typeface.BOLD)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                isSingleLine = true
                includeFontPadding = false
                setPadding(dp(12f), dp(10f), dp(8f), dp(10f))
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(2f)
                }
                setOnClickListener { selectTab(tabIndex) }
                mSidebarContainer.addView(this)
            }
        }
        centerArea.addView(mSidebarContainer)

        val divider = View(context).apply { setBackgroundColor(HudInspectorUi.COLOR_DIVIDER) }
        centerArea.addView(divider, LayoutParams(dp(1f), LayoutParams.MATCH_PARENT))

        val tabContentContainer = FrameLayout(context).apply {
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
        }
        centerArea.addView(tabContentContainer, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        mTransformTab = InspectorTransformTab(context, this, mAspectRatioLocked)
        mLabelTab = InspectorLabelTab(context, this)
        mEventTab = InspectorEventTab(context, this)
        mStyleTab = InspectorStyleTab(context, this)
        tabContentContainer.addView(mTransformTab.view)
        tabContentContainer.addView(mLabelTab.view)
        tabContentContainer.addView(mEventTab.view)
        tabContentContainer.addView(mStyleTab.view)

        addView(centerArea)

        val footerRule = View(context).apply { setBackgroundColor(HudInspectorUi.COLOR_INK) }
        addView(footerRule, LayoutParams(LayoutParams.MATCH_PARENT, dp(1f)))

        val footer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            setBackgroundColor(HudInspectorUi.COLOR_BODY_BG)
        }

        val dotsView = Dots2x2View(context).apply {
            isClickable = true
            setOnTouchListener(object : OnTouchListener {
                private var dX = 0f
                private var dY = 0f
                override fun onTouch(v: View, event: MotionEvent): Boolean {
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            dX = translationX - event.rawX
                            dY = translationY - event.rawY
                            return true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val p = parent as? View
                            if (p != null) {
                                translationX = (event.rawX + dX).coerceIn(0f, (p.width - width).coerceAtLeast(0).toFloat())
                                translationY = (event.rawY + dY).coerceIn(0f, (p.height - height).coerceAtLeast(0).toFloat())
                            }
                            return true
                        }
                    }
                    return false
                }
            })
        }
        footer.addView(dotsView, LayoutParams(dp(28f), dp(28f)))

        val btnPreview = createFooterButton(
            context.getString(R.string.hud_editor_preview),
            HudInspectorUi.COLOR_TAB_ACTIVE,
            Color.WHITE
        ).apply {
            setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        showPreview(true)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        showPreview(false)
                        true
                    }
                    else -> false
                }
            }
        }
        footer.addView(btnPreview)

        footer.addView(createFooterButton(
            context.getString(R.string.hud_editor_delete),
            HudInspectorUi.COLOR_BODY_BG,
            HudInspectorUi.COLOR_INK
        ).apply {
            setOnClickListener { mActiveButton?.let { mCallback?.onDeleteRequested(it) } }
        })

        footer.addView(createFooterButton(
            context.getString(R.string.hud_editor_copy),
            HudInspectorUi.COLOR_BODY_BG,
            HudInspectorUi.COLOR_INK
        ).apply {
            setOnClickListener { mActiveButton?.let { mCallback?.onDuplicateRequested(it) } }
        })

        footer.addView(createFooterButton(
            context.getString(R.string.hud_overlay_cancel),
            HudInspectorUi.COLOR_BODY_BG,
            HudInspectorUi.COLOR_INK
        ).apply {
            setOnClickListener { mCallback?.onCancelRequested() }
        })

        footer.addView(createFooterButton(
            context.getString(R.string.hud_editor_done),
            HudInspectorUi.COLOR_TAB_ACTIVE,
            Color.WHITE
        ).apply {
            setOnClickListener { mCallback?.onCloseRequested() }
        })

        val resizeHandle = TextView(context).apply {
            text = "◢"
            textSize = 18f
            setTextColor(HudInspectorUi.COLOR_TEXT_MUTED)
            gravity = Gravity.CENTER
            contentDescription = context.getString(R.string.hud_resize_panel)
            setOnTouchListener(object : OnTouchListener {
                private var startX = 0f
                private var startY = 0f
                private var startWidth = 0
                private var startHeight = 0
                override fun onTouch(v: View, event: MotionEvent): Boolean {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            startX = event.rawX
                            startY = event.rawY
                            startWidth = this@HudPropertyInspectorView.width
                            startHeight = this@HudPropertyInspectorView.height
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val p = this@HudPropertyInspectorView.parent as? View ?: return true
                            if (p.width <= 0 || p.height <= 0) return true
                            mUserPanelWidth = (startWidth + Math.round(event.rawX - startX))
                                .coerceIn(minOf(dp(320f), p.width), p.width)
                            mUserPanelHeight = (startHeight + Math.round(event.rawY - startY))
                                .coerceIn(minOf(dp(200f), p.height), p.height)
                            adaptSize(p.width, p.height)
                        }
                    }
                    return true
                }
            })
        }
        footer.addView(resizeHandle, LayoutParams(dp(28f), dp(32f)))

        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, dp(48f)))
        selectTab(0)
    }

    fun isPreviewing(): Boolean = mIsPreviewing

    fun showPreview(preview: Boolean) {
        mIsPreviewing = preview
        if (preview) {
            animate().alpha(0.0f).setDuration(120).withEndAction {
                if (mIsPreviewing) visibility = INVISIBLE
            }.start()
        } else {
            visibility = VISIBLE
            animate().alpha(1.0f).setDuration(120).start()
        }
    }

    fun exitPreview() = showPreview(false)

    private fun createFooterButton(text: String, bgColor: Int, textColor: Int): Button =
        Button(context, null, android.R.attr.buttonBarButtonStyle).apply {
            this.text = text
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textColor)
            isAllCaps = false
            isSingleLine = true
            setAutoSizeTextTypeUniformWithConfiguration(8, 11, 1, TypedValue.COMPLEX_UNIT_SP)
            minWidth = 0
            minHeight = 0
            stateListAnimator = null
            setPadding(dp(2f), dp(6f), dp(2f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = 0f
                setColor(bgColor)
                if (bgColor == HudInspectorUi.COLOR_BODY_BG) {
                    setStroke(dp(1f), HudInspectorUi.COLOR_INK)
                }
            }
            layoutParams = LayoutParams(0, dp(32f), 1f).apply { leftMargin = dp(4f) }
        }

    private fun selectTab(index: Int) {
        mCurrentTab = index
        for (i in mTabButtons.indices) {
            val tb = mTabButtons[i]
            if (i == index) {
                tb.setBackgroundResource(R.drawable.bg_accordion_open)
                tb.setTextColor(HudInspectorUi.COLOR_TAB_ACTIVE)
            } else {
                tb.setBackgroundColor(Color.TRANSPARENT)
                tb.setTextColor(HudInspectorUi.COLOR_TEXT_MUTED)
            }
        }
        mTransformTab.view.visibility = if (index == 0) VISIBLE else GONE
        mLabelTab.view.visibility = if (index == 1) VISIBLE else GONE
        mEventTab.view.visibility = if (index == 2) VISIBLE else GONE
        mStyleTab.view.visibility = if (index == 3) VISIBLE else GONE
    }

    fun adaptSize(parentW: Int, parentH: Int) {
        if (parentW <= 0 || parentH <= 0) return
        val isLandscape = parentW > parentH
        val targetW = (if (mUserPanelWidth > 0) mUserPanelWidth else dp(if (isLandscape) 480f else 370f))
            .coerceIn(1, parentW)
        val targetH = (if (mUserPanelHeight > 0) mUserPanelHeight else dp(if (isLandscape) 280f else 380f))
            .coerceIn(1, parentH)

        layoutParams?.let { lp ->
            if (lp.width != targetW || lp.height != targetH) {
                lp.width = targetW
                lp.height = targetH
                layoutParams = lp
            }
        }

        mSidebarContainer.layoutParams?.let { sLp ->
            val sw = dp(if (isLandscape) 116f else 100f)
            if (sLp.width != sw) {
                sLp.width = sw
                mSidebarContainer.layoutParams = sLp
            }
        }

        mTransformTab.adaptColumns(targetW >= dp(440f))
    }

    fun bindButton(b: HudButton?) {
        mActiveButton = b
        if (b == null) {
            visibility = GONE
            return
        }
        visibility = VISIBLE

        val p = parent as? View
        if (p != null && p.width > 0 && p.height > 0) {
            adaptSize(p.width, p.height)
        }

        val isSpecialControl = b.widgetType == HudButton.WIDGET_DPAD ||
            b.widgetType == HudButton.WIDGET_TOUCHPAD ||
            b.widgetType == HudButton.WIDGET_SCROLLBAR ||
            b.widgetType == HudButton.WIDGET_GROUP
        mTabButtons[1].visibility = if (isSpecialControl) GONE else VISIBLE
        if (isSpecialControl && mCurrentTab == 1) selectTab(0)

        val isGroup = b.widgetType == HudButton.WIDGET_GROUP
        mTabButtons[2].visibility = if (isGroup) GONE else VISIBLE
        if (isGroup && mCurrentTab == 2) selectTab(0)

        mIsProgrammaticChange = true
        try {
            mTransformTab.bind(b)
            mLabelTab.bind(b)
            mEventTab.bind(b)
            mStyleTab.bind(b)
        } finally {
            mIsProgrammaticChange = false
        }
    }

    companion object {
        private val ROW_1 = arrayOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P")
        private val ROW_2 = arrayOf("A", "S", "D", "F", "G", "H", "J", "K", "L")
        private val ROW_3 = arrayOf("Z", "X", "C", "V", "B", "N", "M")

        @JvmStatic
        fun labelForEvdev(context: Context, keycode: Int): String {
            if (keycode <= 0) return context.getString(R.string.hud_none)
            return when (keycode) {
                1 -> "ESC"
                14 -> "BKSP"
                15 -> "TAB"
                28 -> "ENTER"
                29, 97 -> "CTRL"
                42, 54 -> "SHIFT"
                56, 100 -> "ALT"
                57 -> "SPACE"
                125, 126 -> "SUPER"
                102 -> "HOME"
                103 -> "UP"
                104 -> "PGUP"
                105 -> "LEFT"
                106 -> "RIGHT"
                107 -> "END"
                108 -> "DOWN"
                109 -> "PGDN"
                110 -> "INS"
                111 -> "DEL"
                58 -> "CAPS"
                2 -> "1"; 3 -> "2"; 4 -> "3"; 5 -> "4"; 6 -> "5"
                7 -> "6"; 8 -> "7"; 9 -> "8"; 10 -> "9"; 11 -> "0"
                59 -> "F1"; 60 -> "F2"; 61 -> "F3"; 62 -> "F4"; 63 -> "F5"; 64 -> "F6"
                65 -> "F7"; 66 -> "F8"; 67 -> "F9"; 68 -> "F10"; 87 -> "F11"; 88 -> "F12"
                12 -> "-"; 13 -> "="; 26 -> "["; 27 -> "]"; 43 -> "\\"; 39 -> ";"
                40 -> "'"; 41 -> "`"; 51 -> ","; 52 -> "."; 53 -> "/"
                in 16..25 -> ROW_1[keycode - 16]
                in 30..38 -> ROW_2[keycode - 30]
                in 44..50 -> ROW_3[keycode - 44]
                else -> "KEY_$keycode"
            }
        }
    }

    private class Dots2x2View(context: Context) : View(context) {
        private val mPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = HudInspectorUi.COLOR_TEXT_MUTED
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val r = minOf(w, h) * 0.12f
            val c1 = w * 0.3f
            val c2 = w * 0.7f
            val r1 = h * 0.3f
            val r2 = h * 0.7f
            canvas.drawCircle(c1, r1, r, mPaint)
            canvas.drawCircle(c2, r1, r, mPaint)
            canvas.drawCircle(c1, r2, r, mPaint)
            canvas.drawCircle(c2, r2, r, mPaint)
        }
    }
}
