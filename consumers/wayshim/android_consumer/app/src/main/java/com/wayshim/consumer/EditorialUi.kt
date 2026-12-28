package com.wayshim.consumer

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Typeface
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.function.IntConsumer
import kotlin.math.roundToInt

/**
 * Shared Economist Editorial UI factory used across Settings, HUD Editor,
 * and configuration dialogs.
 */
object EditorialUi {
    @JvmStatic
    fun dp(ctx: Context, dp: Float): Int =
        (dp * ctx.resources.displayMetrics.density).roundToInt()

    @JvmStatic
    fun addSectionHeader(root: LinearLayout, titleRes: Int, indexLabel: String, primary: Boolean) {
        val ctx = root.context
        val v = LayoutInflater.from(ctx).inflate(R.layout.item_editorial_section, root, false)
        v.findViewById<View>(R.id.section_top_rule)
            .setBackgroundColor(ctx.getColor(if (primary) R.color.violet else R.color.rule_strong))
        v.findViewById<TextView>(R.id.txt_section_title).setText(titleRes)
        v.findViewById<TextView>(R.id.txt_section_index).text = indexLabel
        root.addView(v)
    }

    @JvmStatic
    fun addSectionEndRule(root: LinearLayout) {
        val ctx = root.context
        val rule = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, dp(ctx, 1f))
            )
            setBackgroundColor(ctx.getColor(R.color.rule))
        }
        root.addView(rule)
    }

    @JvmStatic
    fun addRow(root: LinearLayout, title: CharSequence, desc: CharSequence?, control: View?): View {
        val ctx = root.context
        val row = LayoutInflater.from(ctx).inflate(R.layout.item_editorial_row, root, false)
        row.findViewById<TextView>(R.id.txt_row_title).text = title
        val descTv = row.findViewById<TextView>(R.id.txt_row_desc)
        if (!desc.isNullOrEmpty()) {
            descTv.text = desc
            descTv.visibility = View.VISIBLE
        }
        val slot = row.findViewById<FrameLayout>(R.id.row_control_slot)
        if (control != null) slot.addView(control) else slot.visibility = View.GONE
        root.addView(row)
        return row
    }

    @JvmStatic
    fun createSwitch(
        ctx: Context,
        checked: Boolean,
        listener: CompoundButton.OnCheckedChangeListener?
    ): Switch = Switch(
        ContextThemeWrapper(ctx, R.style.EditorialSwitch),
        null, 0, R.style.EditorialSwitch
    ).apply {
        isClickable = true
        isFocusable = true
        isChecked = checked
        if (listener != null) setOnCheckedChangeListener(listener)
    }

    @JvmStatic
    fun addSwitchRow(
        root: LinearLayout,
        labelRes: Int,
        hintRes: Int?,
        checked: Boolean,
        listener: CompoundButton.OnCheckedChangeListener?
    ) {
        val ctx = root.context
        val sw = createSwitch(ctx, checked, listener)
        val row = addRow(root, ctx.getString(labelRes), hintRes?.let { ctx.getString(it) }, sw)
        row.setOnClickListener { sw.toggle() }
    }

    @JvmStatic
    fun addPrefSwitchRow(
        root: LinearLayout,
        store: AppSettingsStore,
        labelRes: Int,
        hintRes: Int?,
        key: String,
        defValue: Boolean
    ) {
        addSwitchRow(root, labelRes, hintRes, store.getBoolean(key, defValue)) { _, checked ->
            store.putBoolean(key, checked)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun createSpinner(
        ctx: Context,
        items: Array<String>,
        selection: Int,
        onSelected: ((Int) -> Unit)? = null
    ): Spinner {
        val adapter = ArrayAdapter(ctx, R.layout.item_editorial_spinner, items).apply {
            setDropDownViewResource(R.layout.item_editorial_spinner_dropdown)
        }
        return Spinner(ctx).apply {
            this.adapter = adapter
            setPopupBackgroundResource(R.drawable.bg_editorial_popup)
            setSelection(selection.coerceIn(0, maxOf(0, items.size - 1)), false)
            setBackgroundResource(R.drawable.bg_editorial_card)
            setPadding(dp(ctx, 10f), dp(ctx, 6f), dp(ctx, 10f), dp(ctx, 6f))
            if (onSelected != null) {
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) =
                        onSelected(pos)
                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                }
            }
        }
    }

    @JvmStatic
    fun addSpinnerRow(
        root: LinearLayout,
        labelRes: Int,
        hintRes: Int?,
        items: Array<String>,
        selection: Int,
        onSelected: ((Int) -> Unit)?
    ) {
        val ctx = root.context
        val sp = createSpinner(ctx, items, selection, onSelected)
        addRow(root, ctx.getString(labelRes), hintRes?.let { ctx.getString(it) }, sp)
    }

    @JvmStatic
    fun createTextAction(
        ctx: Context,
        text: CharSequence,
        onClick: View.OnClickListener?
    ): TextView = TextView(
        ContextThemeWrapper(ctx, R.style.EditorialTextAction),
        null, 0, R.style.EditorialTextAction
    ).apply {
        this.text = text
        isClickable = true
        if (onClick != null) setOnClickListener(onClick)
    }

    @JvmStatic
    fun addTextActionRow(
        root: LinearLayout,
        titleRes: Int,
        descRes: Int?,
        actionTextRes: Int,
        onClick: View.OnClickListener?
    ) {
        val ctx = root.context
        val action = createTextAction(ctx, "${ctx.getString(actionTextRes)} ›", onClick)
        val row = addRow(root, ctx.getString(titleRes), descRes?.let { ctx.getString(it) }, action)
        row.setOnClickListener(onClick)
    }

    @JvmStatic
    fun createCompactButton(ctx: Context, text: CharSequence, styleRes: Int): Button =
        Button(ContextThemeWrapper(ctx, styleRes), null, 0, styleRes).apply {
            this.text = text
            stateListAnimator = null
        }

    @JvmStatic
    fun addCompactButtonRow(
        root: LinearLayout,
        titleRes: Int,
        descRes: Int?,
        btnTextRes: Int,
        styleRes: Int,
        onClick: View.OnClickListener?
    ) {
        val ctx = root.context
        val b = createCompactButton(ctx, ctx.getString(btnTextRes), styleRes).apply {
            setOnClickListener(onClick)
        }
        addRow(root, ctx.getString(titleRes), descRes?.let { ctx.getString(it) }, b)
    }

    @JvmStatic
    fun addFloatSliderRow(
        root: LinearLayout,
        store: AppSettingsStore,
        labelRes: Int,
        valueFormatRes: Int,
        hintRes: Int?,
        key: String,
        min: Float,
        max: Float,
        step: Float,
        defValue: Float
    ) {
        val ctx = root.context
        val row = LayoutInflater.from(ctx).inflate(R.layout.item_editorial_seekbar, root, false)
        row.findViewById<TextView>(R.id.txt_seek_label).setText(labelRes)
        val valueTv = row.findViewById<TextView>(R.id.txt_seek_value)
        val hintTv = row.findViewById<TextView>(R.id.txt_seek_hint)
        if (hintRes != null) {
            hintTv.setText(hintRes)
            hintTv.visibility = View.VISIBLE
        }
        val seek = row.findViewById<SeekBar>(R.id.sb_editorial)
        seek.max = ((max - min) / step).roundToInt()
        val cur = store.getFloat(key, defValue).coerceIn(min, max)
        seek.progress = ((cur - min) / step).roundToInt()
        valueTv.text = ctx.getString(valueFormatRes, cur)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                val valFloat = min + progress * step
                valueTv.text = ctx.getString(valueFormatRes, valFloat)
                if (fromUser) store.putFloat(key, valFloat)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })
        root.addView(row)
    }

    @JvmStatic
    fun addAccordion(
        root: LinearLayout,
        titleRes: Int,
        descRes: Int?,
        initiallyOpen: Boolean
    ): LinearLayout {
        val ctx = root.context
        val view = LayoutInflater.from(ctx).inflate(R.layout.item_editorial_accordion, root, false)
        val header = view.findViewById<View>(R.id.accordion_header)
        val titleTv = view.findViewById<TextView>(R.id.txt_accordion_title)
        val descTv = view.findViewById<TextView>(R.id.txt_accordion_desc)
        val glyphTv = view.findViewById<TextView>(R.id.txt_accordion_glyph)
        val bodyWrapper = view.findViewById<View>(R.id.accordion_body_wrapper)
        val body = view.findViewById<LinearLayout>(R.id.accordion_body)

        titleTv.setText(titleRes)
        if (descRes != null) {
            descTv.setText(descRes)
            descTv.visibility = View.VISIBLE
        }

        fun syncState() {
            val open = bodyWrapper.visibility == View.VISIBLE
            glyphTv.text = if (open) "−" else "+"
            glyphTv.setTextColor(ctx.getColor(if (open) R.color.violet else R.color.smoke))
            if (open) {
                header.setBackgroundResource(R.drawable.bg_accordion_open)
                header.setPadding(dp(ctx, 14f), dp(ctx, 14f), dp(ctx, 14f), dp(ctx, 14f))
            } else {
                header.setBackgroundResource(R.drawable.bg_editorial_row_selector)
                header.setPadding(0, dp(ctx, 14f), 0, dp(ctx, 14f))
            }
        }
        bodyWrapper.visibility = if (initiallyOpen) View.VISIBLE else View.GONE
        syncState()

        header.setOnClickListener {
            bodyWrapper.visibility = if (bodyWrapper.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            syncState()
        }

        root.addView(view)
        return body
    }

    @JvmStatic
    fun showDialog(ctx: Context, content: View, maxWidthDp: Int, maxHeightDp: Int): AlertDialog {
        val dialog = AlertDialog.Builder(ctx).setView(content).create()
        dialog.show()
        dialog.window?.let { win ->
            win.setBackgroundDrawableResource(R.drawable.bg_editorial_popup)
            val dm = ctx.resources.displayMetrics
            val w = if (maxWidthDp > 0) minOf(dp(ctx, maxWidthDp.toFloat()), dm.widthPixels - dp(ctx, 32f))
            else ViewGroup.LayoutParams.WRAP_CONTENT
            val h = if (maxHeightDp > 0) minOf(dp(ctx, maxHeightDp.toFloat()), dm.heightPixels - dp(ctx, 40f))
            else ViewGroup.LayoutParams.WRAP_CONTENT
            if (maxWidthDp > 0 || maxHeightDp > 0) win.setLayout(w, h)
        }
        return dialog
    }

    @JvmStatic
    fun showListDialog(
        ctx: Context,
        titleRes: Int,
        items: Array<out CharSequence>,
        checkedIndex: Int,
        onSelected: IntConsumer
    ) {
        val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_editorial_list, null)
        view.findViewById<TextView>(R.id.txt_list_dialog_title).setText(titleRes)
        val container = view.findViewById<LinearLayout>(R.id.list_dialog_items)
        val dialog = AlertDialog.Builder(ctx).setView(view).create()

        items.forEachIndexed { idx, item ->
            val selected = idx == checkedIndex
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_editorial_row_selector)
                setPadding(dp(ctx, 4f), dp(ctx, 12f), dp(ctx, 4f), dp(ctx, 12f))
            }
            if (checkedIndex >= 0) {
                row.addView(TextView(ctx).apply {
                    typeface = Typeface.MONOSPACE
                    textSize = 13f
                    text = if (selected) "■ " else "□ "
                    setTextColor(ctx.getColor(if (selected) R.color.violet else R.color.smoke))
                })
            }
            row.addView(TextView(ctx).apply {
                text = item
                textSize = 14f
                setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(ctx.getColor(if (selected) R.color.violet else R.color.ink))
            })
            row.setOnClickListener {
                dialog.dismiss()
                onSelected.accept(idx)
            }
            container.addView(row)
            container.addView(View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, dp(ctx, 1f))
                )
                setBackgroundColor(ctx.getColor(R.color.rule))
            })
        }

        view.findViewById<View>(R.id.btn_list_dialog_cancel).setOnClickListener { dialog.dismiss() }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_editorial_popup)
    }

    private const val EDITORIAL_TOAST_TAG = "wayshim_editorial_toast"

    @JvmStatic
    fun showToast(ctx: Context?, stringRes: Int) {
        if (ctx == null) return
        showToast(ctx, ctx.getString(stringRes))
    }

    @JvmStatic
    fun showToast(ctx: Context?, message: CharSequence?) {
        if (ctx == null || message == null) return
        val activity = findActivity(ctx)
        val decor = activity?.takeIf { !it.isFinishing && !it.isDestroyed }?.window?.decorView as? ViewGroup
        if (decor == null) {
            Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
            return
        }
        decor.post {
            if (activity.isFinishing || activity.isDestroyed) return@post
            decor.findViewWithTag<View>(EDITORIAL_TOAST_TAG)?.let { existing ->
                existing.animate().cancel()
                decor.removeView(existing)
            }

            val banner = LinearLayout(activity).apply {
                tag = EDITORIAL_TOAST_TAG
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_editorial_popup)
                elevation = 0f
                isClickable = false
                isFocusable = false
            }

            val maxW = minOf(
                dp(activity, 440f),
                activity.resources.displayMetrics.widthPixels - dp(activity, 48f)
            )

            banner.addView(
                View(activity).apply { setBackgroundColor(activity.getColor(R.color.violet)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 2f))
            )

            val header = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(activity.getColor(R.color.paper_nested))
                setPadding(dp(activity, 12f), dp(activity, 5f), dp(activity, 12f), dp(activity, 5f))
                addView(
                    TextView(activity).apply {
                        text = "WAYSHIM // NOTICE"
                        setTextColor(activity.getColor(R.color.violet))
                        textSize = 9.5f
                        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        letterSpacing = 0.08f
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                addView(
                    TextView(activity).apply {
                        text = "■"
                        setTextColor(activity.getColor(R.color.smoke))
                        textSize = 8.5f
                        setPadding(dp(activity, 12f), 0, 0, 0)
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                )
            }
            banner.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            banner.addView(
                View(activity).apply { setBackgroundColor(activity.getColor(R.color.rule)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, dp(activity, 1f)))
            )

            banner.addView(
                TextView(activity).apply {
                    text = message
                    setTextColor(activity.getColor(R.color.ink))
                    textSize = 13f
                    setLineSpacing(dp(activity, 2f).toFloat(), 1f)
                    setPadding(dp(activity, 12f), dp(activity, 9f), dp(activity, 14f), dp(activity, 10f))
                    this.maxWidth = maxW
                    minWidth = minOf(dp(activity, 220f), maxW)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )

            val lp = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = dp(activity, 40f) }
            banner.alpha = 0f
            decor.addView(banner, lp)

            banner.animate().alpha(1f).setDuration(100).withEndAction {
                banner.postDelayed({
                    banner.animate().alpha(0f).setDuration(180).withEndAction {
                        if (banner.parent === decor) decor.removeView(banner)
                    }.start()
                }, 1800L)
            }.start()
        }
    }

    private fun findActivity(ctx: Context): Activity? {
        var cur: Context? = ctx
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            cur = cur.baseContext
        }
        return null
    }
}
