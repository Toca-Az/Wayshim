package com.wayshim.consumer.hud

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.wayshim.consumer.EditorialUi
import com.wayshim.consumer.R
import kotlin.math.roundToInt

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
        fun onPickActionRequested(button: HudButton, targetSlot: Int)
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
    private var mIsPreviewing = false

    private lateinit var mSidebarContainer: LinearLayout
    private lateinit var mTabButtons: Array<TextView>
    private var mCurrentTab = 0

    private lateinit var mTransformTab: InspectorTransformTab
    private lateinit var mLabelTab: InspectorLabelTab
    private lateinit var mEventTab: InspectorEventTab
    private lateinit var mStyleTab: InspectorStyleTab

    private var mUserPanelWidth = 0
    private var mUserPanelHeight = 0

    init {
        initView()
    }

    override fun activeButton(): HudButton? = mActiveButton
    override fun isProgrammaticChange(): Boolean = mIsProgrammaticChange

    override fun notifyModelChanged() {
        mActiveButton?.let { mCallback?.onModelChanged(it) }
    }

    override fun onPickAction(slot: Int) {
        mActiveButton?.let { mCallback?.onPickActionRequested(it, slot) }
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
        LayoutInflater.from(context).inflate(R.layout.view_hud_property_inspector, this, true)

        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val p = parent as? View ?: return@addOnLayoutChangeListener
            translationX = translationX.coerceIn(0f, (p.width - width).coerceAtLeast(0).toFloat())
            translationY = translationY.coerceIn(0f, (p.height - height).coerceAtLeast(0).toFloat())
        }

        val dragListener = object : OnTouchListener {
            private var dX = 0f
            private var dY = 0f
            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dX = translationX - event.rawX
                        dY = translationY - event.rawY
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val p = parent as? View
                        var targetX = event.rawX + dX
                        var targetY = event.rawY + dY
                        if (p != null && p.width > 0 && p.height > 0) {
                            targetX = targetX.coerceIn(0f, (p.width - width).coerceAtLeast(0).toFloat())
                            targetY = targetY.coerceIn(0f, (p.height - height).coerceAtLeast(0).toFloat())
                        }
                        translationX = targetX
                        translationY = targetY
                    }
                }
                return v.id == R.id.inspector_drag_handle
            }
        }
        findViewById<View>(R.id.inspector_center_area).setOnTouchListener(dragListener)
        findViewById<View>(R.id.inspector_drag_handle).setOnTouchListener(dragListener)

        mSidebarContainer = findViewById(R.id.inspector_sidebar)
        mTabButtons = arrayOf(
            findViewById(R.id.tab_transform),
            findViewById(R.id.tab_label),
            findViewById(R.id.tab_event),
            findViewById(R.id.tab_style)
        )
        mTabButtons.forEachIndexed { idx, tb -> tb.setOnClickListener { selectTab(idx) } }

        mTransformTab = InspectorTransformTab(context, this, false)
        mLabelTab = InspectorLabelTab(context, this)
        mEventTab = InspectorEventTab(context, this)
        mStyleTab = InspectorStyleTab(context, this)
        findViewById<FrameLayout>(R.id.inspector_tab_content).apply {
            addView(mTransformTab.view)
            addView(mLabelTab.view)
            addView(mEventTab.view)
            addView(mStyleTab.view)
        }

        findViewById<Button>(R.id.btn_preview).setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { showPreview(true); true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { showPreview(false); true }
                else -> false
            }
        }
        findViewById<Button>(R.id.btn_delete).setOnClickListener {
            mActiveButton?.let { mCallback?.onDeleteRequested(it) }
        }
        findViewById<Button>(R.id.btn_copy).setOnClickListener {
            mActiveButton?.let { mCallback?.onDuplicateRequested(it) }
        }
        findViewById<Button>(R.id.btn_cancel).setOnClickListener {
            mCallback?.onCancelRequested()
        }
        findViewById<Button>(R.id.btn_done).setOnClickListener {
            mCallback?.onCloseRequested()
        }

        findViewById<View>(R.id.inspector_resize_handle).setOnTouchListener(object : OnTouchListener {
            private var startX = 0f
            private var startY = 0f
            private var startWidth = 0
            private var startHeight = 0
            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        startY = event.rawY
                        startWidth = width
                        startHeight = height
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val p = parent as? View ?: return true
                        if (p.width <= 0 || p.height <= 0) return true
                        mUserPanelWidth = (startWidth + (event.rawX - startX).roundToInt())
                            .coerceIn(minOf(dp(320f), p.width), p.width)
                        mUserPanelHeight = (startHeight + (event.rawY - startY).roundToInt())
                            .coerceIn(minOf(dp(200f), p.height), p.height)
                        adaptSize(p.width, p.height)
                    }
                }
                return true
            }
        })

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

    private fun selectTab(index: Int) {
        mCurrentTab = index
        mTabButtons.forEachIndexed { i, tb ->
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
        if (p != null && p.width > 0 && p.height > 0) adaptSize(p.width, p.height)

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
                1 -> "ESC"; 14 -> "BKSP"; 15 -> "TAB"; 28 -> "ENTER"
                29, 97 -> "CTRL"; 42, 54 -> "SHIFT"; 56, 100 -> "ALT"
                57 -> "SPACE"; 125, 126 -> "SUPER"
                102 -> "HOME"; 103 -> "UP"; 104 -> "PGUP"; 105 -> "LEFT"
                106 -> "RIGHT"; 107 -> "END"; 108 -> "DOWN"; 109 -> "PGDN"
                110 -> "INS"; 111 -> "DEL"; 58 -> "CAPS"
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
}
