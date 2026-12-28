package com.wayshim.consumer.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.wayshim.consumer.R
import kotlin.math.roundToInt

/**
 * 8-Shape Corner Selector matching Zalith Launcher specification.
 */
class HudCornerShapePickerView(context: Context) : LinearLayout(context) {
    fun interface OnShapeSelectedListener {
        fun onShapeSelected(shape: Int)
    }

    private class ShapeDef(val shape: Int, val title: Int)

    private val mCards = arrayOfNulls<ShapeCardView>(8)
    var selectedShape: Int = HudButton.CORNER_ALL
        set(shape) {
            if (field != shape) {
                field = shape
                updateSelectionState()
            }
        }
    private var mListener: OnShapeSelectedListener? = null
    private lateinit var mGrid: GridLayout

    init {
        initView()
    }

    private fun dp(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun initView() {
        orientation = VERTICAL
        mGrid = GridLayout(context).apply {
            columnCount = 4
            rowCount = GridLayout.UNDEFINED
            alignmentMode = GridLayout.ALIGN_BOUNDS
        }

        SHAPES.forEachIndexed { i, def ->
            val card = ShapeCardView(context, def.shape, context.getString(def.title)).apply {
                setOnClickListener {
                    selectedShape = def.shape
                    mListener?.onShapeSelected(def.shape)
                }
            }
            mCards[i] = card
            val glp = GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(i % 4, 1f)
                rowSpec = GridLayout.spec(i / 4)
                setMargins(dp(3f), dp(3f), dp(3f), dp(3f))
            }
            mGrid.addView(card, glp)
        }

        addView(mGrid, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        updateSelectionState()
    }

    fun setColumnCountForOrientation(isLandscape: Boolean) {
        val cols = if (isLandscape) 4 else 2
        mCards.forEachIndexed { i, card ->
            val glp = card?.layoutParams as? GridLayout.LayoutParams ?: return@forEachIndexed
            glp.columnSpec = GridLayout.spec(i % cols, 1f)
            glp.rowSpec = GridLayout.spec(i / cols)
        }
        mGrid.columnCount = cols
    }

    fun setOnShapeSelectedListener(listener: OnShapeSelectedListener?) {
        mListener = listener
    }

    private fun updateSelectionState() {
        mCards.forEach { card ->
            if (card != null) card.isSelected = card.mShape == selectedShape
        }
    }

    private inner class ShapeCardView(
        context: Context,
        val mShape: Int,
        title: String
    ) : LinearLayout(context) {
        private val mTitleView: TextView
        private val mIconPreview: MiniShapePreview

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4f), dp(6f), dp(4f), dp(6f))

            mIconPreview = MiniShapePreview(context, mShape)
            addView(mIconPreview, LayoutParams(dp(44f), dp(22f)))

            mTitleView = TextView(context).apply {
                text = title
                textSize = 9f
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(mTitleView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4f)
            })
            updateCardBackground(false)
        }

        override fun setSelected(selected: Boolean) {
            super.setSelected(selected)
            updateCardBackground(selected)
            mTitleView.setTextColor(if (selected) Color.WHITE else 0xFFC3C3CD.toInt())
            mIconPreview.setActive(selected)
        }

        private fun updateCardBackground(selected: Boolean) {
            background = GradientDrawable().apply {
                cornerRadius = dp(8f).toFloat()
                setColor(if (selected) BG_ACTIVE else BG_NORMAL)
                setStroke(dp(if (selected) 1.5f else 1.0f), if (selected) STROKE_ACTIVE else STROKE_NORMAL)
            }
        }
    }

    private class MiniShapePreview(context: Context, private val mShape: Int) : View(context) {
        private var mIsActive = false
        private val mPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val mBounds = RectF()
        private val mPath = Path()
        private val mRadii = FloatArray(8)

        fun setActive(active: Boolean) {
            if (mIsActive != active) {
                mIsActive = active
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            mBounds.set(1f, 1f, w - 1f, h - 1f)
            HudFreeformButtonView.computeRadii(mShape, minOf(w, h) * 0.45f, mRadii)
            mPath.reset()
            mPath.addRoundRect(mBounds, mRadii, Path.Direction.CW)
            mPaint.color = if (mIsActive) SHAPE_ACTIVE else SHAPE_NORMAL
            canvas.drawPath(mPath, mPaint)
        }
    }

    companion object {
        private const val BG_NORMAL = 0xFF3A3A3A.toInt()
        private const val BG_ACTIVE = 0xFF4E495C.toInt()
        private const val STROKE_NORMAL = 0xFF5A5A5A.toInt()
        private const val STROKE_ACTIVE = 0xFF80DEEA.toInt()
        private const val SHAPE_NORMAL = 0xFFD2D2DC.toInt()
        private const val SHAPE_ACTIVE = 0xFFA39CB8.toInt()

        private val SHAPES = arrayOf(
            ShapeDef(HudButton.CORNER_TOP_LEFT, R.string.hud_editor_shape_top_left),
            ShapeDef(HudButton.CORNER_TOP_RIGHT, R.string.hud_editor_shape_top_right),
            ShapeDef(HudButton.CORNER_BOTTOM_LEFT, R.string.hud_editor_shape_bottom_left),
            ShapeDef(HudButton.CORNER_BOTTOM_RIGHT, R.string.hud_editor_shape_bottom_right),
            ShapeDef(HudButton.CORNER_LEFT_BOTH, R.string.hud_editor_shape_left),
            ShapeDef(HudButton.CORNER_RIGHT_BOTH, R.string.hud_editor_shape_right),
            ShapeDef(HudButton.CORNER_ALL, R.string.hud_editor_shape_all),
            ShapeDef(HudButton.CORNER_NONE, R.string.hud_editor_shape_none)
        )
    }
}
