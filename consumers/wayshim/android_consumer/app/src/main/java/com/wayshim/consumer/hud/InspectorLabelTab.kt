package com.wayshim.consumer.hud

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.wayshim.consumer.R

/** Label tab (Text vs Vector Icon, Alignment, Text Color) for [HudPropertyInspectorView]. */
internal class InspectorLabelTab(
    private val mCtx: Context,
    private val mHost: HudPropertyInspectorView
) {
    val view: ScrollView
    private val mPillText: TextView
    private val mPillIcon: TextView
    private val mTextSection: LinearLayout
    private val mIconSection: LinearLayout
    private val mLabelInput: EditText
    private val mBtnAlignLeft: Button
    private val mBtnAlignCenter: Button
    private val mBtnAlignRight: Button

    init {
        val content = HudInspectorUi.createTabContent(mCtx)

        val p2 = HudInspectorUi.dp(mCtx, 2f)
        mPillText = createSegmentedPill(mCtx.getString(R.string.hud_editor_text_pill), true) { setLabelMode(false) }
        mPillIcon = createSegmentedPill(mCtx.getString(R.string.hud_editor_icon_pill), false) { setLabelMode(true) }
        val pillSwitch = LinearLayout(mCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(p2, p2, p2, p2)
            setBackgroundResource(R.drawable.bg_editorial_card)
            addView(mPillText, LinearLayout.LayoutParams(0, HudInspectorUi.dp(mCtx, 30f), 1f))
            addView(mPillIcon, LinearLayout.LayoutParams(0, HudInspectorUi.dp(mCtx, 30f), 1f))
        }
        content.addView(pillSwitch)

        mLabelInput = EditText(mCtx).apply {
            setTextColor(HudInspectorUi.COLOR_INK)
            textSize = 14f
            isSingleLine = true
            setBackgroundResource(R.drawable.bg_editorial_input)
            setPadding(HudInspectorUi.dp(mCtx, 12f), 0, HudInspectorUi.dp(mCtx, 12f), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, HudInspectorUi.dp(mCtx, 36f)
            ).apply {
                topMargin = HudInspectorUi.dp(mCtx, 6f)
                bottomMargin = HudInspectorUi.dp(mCtx, 10f)
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable) {
                    if (mHost.isProgrammaticChange()) return
                    val b = mHost.activeButton()
                    val text = s.toString()
                    if (b != null && text != b.label) {
                        b.label = text
                        mHost.notifyModelChanged()
                    }
                }
            })
        }

        mBtnAlignLeft = createAlignButton(mCtx.getString(R.string.hud_direction_left), HudButton.ALIGN_LEFT)
        mBtnAlignCenter = createAlignButton(mCtx.getString(R.string.hud_editor_center), HudButton.ALIGN_CENTER)
        mBtnAlignRight = createAlignButton(mCtx.getString(R.string.hud_direction_right), HudButton.ALIGN_RIGHT)
        val alignRow = LinearLayout(mCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, HudInspectorUi.dp(mCtx, 2f), 0, HudInspectorUi.dp(mCtx, 10f))
            addView(mBtnAlignLeft, LinearLayout.LayoutParams(0, HudInspectorUi.dp(mCtx, 32f), 1f))
            addView(mBtnAlignCenter, LinearLayout.LayoutParams(0, HudInspectorUi.dp(mCtx, 32f), 1f))
            addView(mBtnAlignRight, LinearLayout.LayoutParams(0, HudInspectorUi.dp(mCtx, 32f), 1f))
        }

        mTextSection = LinearLayout(mCtx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, HudInspectorUi.dp(mCtx, 10f), 0, 0)
            addView(TextView(mCtx).apply {
                setText(R.string.hud_display_label)
                setTextColor(HudInspectorUi.COLOR_INK)
                textSize = 12f
                setTypeface(Typeface.DEFAULT_BOLD)
            })
            addView(mLabelInput)
            addView(HudInspectorUi.createSectionHeader(mCtx, mCtx.getString(R.string.hud_editor_text_alignment)))
            addView(alignRow)
            addView(HudInspectorUi.createSectionHeader(mCtx, mCtx.getString(R.string.hud_editor_text_color)))
            addView(HudInspectorUi.createColorSwatchRow(
                mCtx, mHost,
                intArrayOf(0xFFFFFFFF.toInt(), 0xFFA39CB8.toInt(), 0xFF80DEEA.toInt(), 0xFFF38BA8.toInt(), 0xFFF9E2AF.toInt(), 0xFFA6E3A1.toInt()),
                28, 10, false
            ) { b, c -> b.textColor = c })
        }
        content.addView(mTextSection)

        mIconSection = LinearLayout(mCtx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, HudInspectorUi.dp(mCtx, 10f), 0, 0)
            addView(HudInspectorUi.createSectionHeader(mCtx, mCtx.getString(R.string.hud_editor_select_icon)))
            buildIconPresetsGrid(this)
        }
        content.addView(mIconSection)

        view = HudInspectorUi.createTabScrollView(mCtx, content)
    }

    fun bind(b: HudButton) {
        mLabelInput.setText(b.label)
        val hasIcon = !b.iconId.isNullOrEmpty() && HudVectorIcons.ICON_NONE != b.iconId
        updateSegmentedPill(mPillText, !hasIcon)
        updateSegmentedPill(mPillIcon, hasIcon)
        mTextSection.visibility = if (!hasIcon) View.VISIBLE else View.GONE
        mIconSection.visibility = if (hasIcon) View.VISIBLE else View.GONE
        updateAlignButtons(b)
    }

    private fun createSegmentedPill(title: String, active: Boolean, onClick: () -> Unit): TextView =
        TextView(mCtx).apply {
            text = title
            textSize = 11.5f
            setTypeface(Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { onClick() }
            updateSegmentedPill(this, active)
        }

    private fun updateSegmentedPill(tv: TextView, active: Boolean) {
        tv.setBackgroundColor(if (active) HudInspectorUi.COLOR_TAB_ACTIVE else Color.TRANSPARENT)
        tv.setTextColor(if (active) Color.WHITE else HudInspectorUi.COLOR_TEXT_MUTED)
    }

    private fun setLabelMode(isIcon: Boolean) {
        val b = mHost.activeButton() ?: return
        if (isIcon) {
            if (b.iconId.isNullOrEmpty() || HudVectorIcons.ICON_NONE == b.iconId) {
                b.iconId = HudVectorIcons.ALL_ICONS[0]
            }
        } else {
            b.iconId = null
        }
        updateSegmentedPill(mPillText, !isIcon)
        updateSegmentedPill(mPillIcon, isIcon)
        mTextSection.visibility = if (!isIcon) View.VISIBLE else View.GONE
        mIconSection.visibility = if (isIcon) View.VISIBLE else View.GONE
        mHost.notifyModelChanged()
    }

    private fun createAlignButton(label: String, alignValue: Int): Button =
        Button(mCtx, null, android.R.attr.buttonBarButtonStyle).apply {
            text = label
            textSize = 11f
            setTypeface(Typeface.DEFAULT_BOLD)
            isAllCaps = false
            setPadding(0, 0, 0, 0)
            minHeight = 0
            minimumHeight = 0
            setOnClickListener {
                mHost.activeButton()?.let { active ->
                    active.textAlign = alignValue
                    updateAlignButtons(active)
                    mHost.notifyModelChanged()
                }
            }
        }

    private fun updateAlignButtons(b: HudButton) {
        updateAlignBtnStyle(mBtnAlignLeft, b.textAlign == HudButton.ALIGN_LEFT)
        updateAlignBtnStyle(mBtnAlignCenter, b.textAlign == HudButton.ALIGN_CENTER)
        updateAlignBtnStyle(mBtnAlignRight, b.textAlign == HudButton.ALIGN_RIGHT)
    }

    private fun updateAlignBtnStyle(b: Button, active: Boolean) {
        b.background = GradientDrawable().apply {
            cornerRadius = 0f
            setColor(if (active) HudInspectorUi.COLOR_TAB_ACTIVE else HudInspectorUi.COLOR_BODY_BG)
            setStroke(
                HudInspectorUi.dp(mCtx, 1f),
                if (active) HudInspectorUi.COLOR_TAB_ACTIVE else HudInspectorUi.COLOR_DIVIDER
            )
        }
        b.stateListAnimator = null
        b.setTextColor(if (active) Color.WHITE else HudInspectorUi.COLOR_INK)
    }

    private fun buildIconPresetsGrid(content: LinearLayout) {
        for (i in content.childCount - 1 downTo 0) {
            if (content.getChildAt(i) is GridLayout) content.removeViewAt(i)
        }
        val isLandscape = mCtx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val grid = GridLayout(mCtx).apply {
            columnCount = if (isLandscape) 4 else 3
            alignmentMode = GridLayout.ALIGN_BOUNDS
            addView(createIconPresetCard(HudVectorIcons.ICON_NONE, mCtx.getString(R.string.hud_editor_none_text)))
            for (i in HudVectorIcons.ALL_ICONS.indices) {
                addView(createIconPresetCard(HudVectorIcons.ALL_ICONS[i], mCtx.getString(HudVectorIcons.ICON_LABELS[i])))
            }
        }
        content.addView(grid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun createIconPresetCard(iconId: String, label: String): View {
        val active = mHost.activeButton()
        val isSelected = if (active == null) false
        else if (HudVectorIcons.ICON_NONE == iconId) active.iconId.isNullOrEmpty() || HudVectorIcons.ICON_NONE == active.iconId
        else iconId == active.iconId

        val iconColor = if (isSelected) HudInspectorUi.COLOR_TAB_ACTIVE else HudInspectorUi.COLOR_INK
        val iconView = object : View(mCtx) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                p.color = iconColor
                HudVectorIcons.drawIcon(context, canvas, iconId, width * 0.5f, height * 0.5f, height * 0.75f, p)
            }
        }

        val m3 = HudInspectorUi.dp(mCtx, 3f)
        return LinearLayout(mCtx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = 0f
                setColor(if (isSelected) HudInspectorUi.COLOR_NESTED else HudInspectorUi.COLOR_BODY_BG)
                setStroke(
                    HudInspectorUi.dp(mCtx, if (isSelected) 1.5f else 1f),
                    if (isSelected) HudInspectorUi.COLOR_TAB_ACTIVE else HudInspectorUi.COLOR_DIVIDER
                )
            }
            setPadding(
                HudInspectorUi.dp(mCtx, 4f), HudInspectorUi.dp(mCtx, 6f),
                HudInspectorUi.dp(mCtx, 4f), HudInspectorUi.dp(mCtx, 6f)
            )
            addView(iconView, LinearLayout.LayoutParams(HudInspectorUi.dp(mCtx, 28f), HudInspectorUi.dp(mCtx, 24f)))
            addView(TextView(mCtx).apply {
                text = label
                textSize = 9.5f
                setTextColor(if (isSelected) HudInspectorUi.COLOR_TAB_ACTIVE else HudInspectorUi.COLOR_TEXT_MUTED)
                isSingleLine = true
                gravity = Gravity.CENTER
            })
            setOnClickListener {
                mHost.activeButton()?.let { b ->
                    b.iconId = if (HudVectorIcons.ICON_NONE == iconId) null else iconId
                    mHost.notifyModelChanged()
                    buildIconPresetsGrid(mIconSection)
                }
            }
            layoutParams = GridLayout.LayoutParams().apply {
                width = 0
                height = HudInspectorUi.dp(mCtx, 52f)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(m3, m3, m3, m3)
            }
        }
    }
}
