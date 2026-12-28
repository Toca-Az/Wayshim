package com.wayshim.consumer

import android.app.Activity
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.graphics.Typeface
import kotlin.math.roundToInt

/**
 * Page builders for Display (01), Audio & Camera (02), and Touchpad & Mouse (04)
 * extracted from [SettingsActivity].
 */
internal object SettingsDisplayAudioTouchpadPages {
    private val LATENCY_MS = intArrayOf(0, 16, 32, 48)
    private val DPI_SCALE_120_VALUES = intArrayOf(120, 150, 180, 210, 240, 300, 360)

    fun buildDisplayPage(act: Activity, store: AppSettingsStore, root: LinearLayout) {
        EditorialUi.addSectionHeader(root, R.string.cat_display_title, "SECTION 01", true)

        val widthInput = createCompactNumberInput(act, R.string.width_hint, store.getCustomWidth().toString()).apply {
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    s?.toString()?.trim()?.toIntOrNull()?.let { store.putInt(AppSettingsStore.KEY_CUSTOM_WIDTH, it) }
                }
            })
        }

        val heightInput = createCompactNumberInput(act, R.string.height_hint, store.getCustomHeight().toString()).apply {
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    s?.toString()?.trim()?.toIntOrNull()?.let { store.putInt(AppSettingsStore.KEY_CUSTOM_HEIGHT, it) }
                }
            })
        }

        EditorialUi.addSpinnerRow(
            root,
            R.string.cat_display_title,
            R.string.resolution_hint,
            act.resources.getStringArray(R.array.res_preset_labels),
            0,
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    val wh = resolvePreset(act, pos) ?: return
                    widthInput.setText(wh[0].toString())
                    heightInput.setText(wh[1].toString())
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        )

        val whPair = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(widthInput, LinearLayout.LayoutParams(EditorialUi.dp(act, 74f), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(TextView(act).apply {
                text = " × "
                typeface = Typeface.MONOSPACE
                setTextColor(act.getColor(R.color.smoke))
            })
            addView(heightInput, LinearLayout.LayoutParams(EditorialUi.dp(act, 74f), ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        EditorialUi.addRow(
            root,
            "${act.getString(R.string.width_hint)} × ${act.getString(R.string.height_hint)}",
            null,
            whPair
        )

        EditorialUi.addPrefSwitchRow(
            root, store, R.string.auto_stretch_switch, R.string.auto_stretch_hint,
            AppSettingsStore.KEY_AUTO_STRETCH, true
        )

        val curScale120 = store.getDisplayScale120()
        val scaleIdx = DPI_SCALE_120_VALUES.indexOf(curScale120).coerceAtLeast(0)
        EditorialUi.addSpinnerRow(
            root,
            R.string.dpi_scale_label,
            R.string.dpi_scale_hint,
            act.resources.getStringArray(R.array.dpi_scale_labels),
            scaleIdx,
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (pos in DPI_SCALE_120_VALUES.indices) {
                        store.setDisplayScale120(DPI_SCALE_120_VALUES[pos])
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        )

        EditorialUi.addSectionEndRule(root)
    }

    fun buildAudioCameraPage(act: Activity, store: AppSettingsStore, root: LinearLayout) {
        EditorialUi.addSectionHeader(root, R.string.cat_audio_camera_title, "SECTION 01", true)

        EditorialUi.addPrefSwitchRow(root, store, R.string.mic_switch, R.string.mic_hint, AppSettingsStore.KEY_MIC_ENABLED, false)
        EditorialUi.addPrefSwitchRow(root, store, R.string.camera_switch, R.string.camera_hint, AppSettingsStore.KEY_CAMERA_ENABLED, false)
        EditorialUi.addPrefSwitchRow(root, store, R.string.audio_keepalive_switch, R.string.audio_keepalive_hint, AppSettingsStore.KEY_AUDIO_KEEPALIVE, false)

        val latAcc = EditorialUi.addAccordion(root, R.string.audio_latency_title, R.string.latency_hint, false)
        addLatencyRow(act, store, latAcc, R.string.latency_speaker_label, AppSettingsStore.KEY_SPEAKER_LATENCY_MS)
        addLatencyRow(act, store, latAcc, R.string.latency_mic_label, AppSettingsStore.KEY_MIC_LATENCY_MS)

        EditorialUi.addSectionEndRule(root)
    }

    fun buildTouchpadPage(act: Activity, inflater: LayoutInflater, store: AppSettingsStore, root: LinearLayout) {
        EditorialUi.addSectionHeader(root, R.string.touchpad_section_basic, "SECTION 01", true)

        EditorialUi.addPrefSwitchRow(root, store, R.string.touchpad_mode_switch, R.string.touchpad_hint, AppSettingsStore.KEY_TOUCHPAD_MODE, false)
        EditorialUi.addPrefSwitchRow(root, store, R.string.pointer_capture_switch, R.string.pointer_capture_hint, AppSettingsStore.KEY_POINTER_CAPTURE, false)
        EditorialUi.addFloatSliderRow(
            root, store, R.string.mouse_sensitivity_label, R.string.mouse_accel_value,
            null, AppSettingsStore.KEY_MOUSE_SPEED, 0.5f, 10.0f, 0.05f, 1.0f
        )
        EditorialUi.addFloatSliderRow(
            root, store, R.string.mouse_pointer_speed_title, R.string.mouse_accel_value,
            null, AppSettingsStore.KEY_EVDEV_MOUSE_SPEED, 0.5f, 10.0f, 0.05f, AppSettingsStore.DEFAULT_EVDEV_MOUSE_SPEED
        )
        EditorialUi.addPrefSwitchRow(root, store, R.string.pointer_accel_switch, R.string.pointer_accel_hint, AppSettingsStore.KEY_POINTER_ACCEL, false)
        EditorialUi.addSectionEndRule(root)

        EditorialUi.addSectionHeader(root, R.string.touchpad_section_scroll, "SECTION 02", false)

        EditorialUi.addPrefSwitchRow(root, store, R.string.pad_tap, R.string.pad_tip, AppSettingsStore.KEY_PAD_TAP, true)
        EditorialUi.addPrefSwitchRow(root, store, R.string.scroll_reverse_switch, R.string.scroll_reverse_hint, AppSettingsStore.KEY_SCROLL_REVERSE, false)
        EditorialUi.addFloatSliderRow(
            root, store, R.string.scroll_speed_label, R.string.scroll_speed_value,
            null, AppSettingsStore.KEY_SCROLL_SPEED, 0.05f, 3.0f, 0.05f, 0.5f
        )
        EditorialUi.addPrefSwitchRow(
            root, store, R.string.disable_multi_finger_switch, R.string.disable_multi_finger_hint,
            AppSettingsStore.KEY_DISABLE_MULTI_FINGER_GESTURES, false
        )

        val advancedBox = EditorialUi.addAccordion(root, R.string.touchpad_section_advanced, null, false)

        val guardRow = inflater.inflate(R.layout.item_editorial_seekbar, advancedBox, false)
        val guardLabel = guardRow.findViewById<TextView>(R.id.txt_seek_label)
        val guardValue = guardRow.findViewById<TextView>(R.id.txt_seek_value)
        val guard = store.getInt(AppSettingsStore.KEY_PAD_SCROLL_GUARD_MS, 0).coerceIn(0, 1000)
        guardLabel.text = act.getString(R.string.pad_guard, guard)
        guardValue.text = "${guard}ms"
        val guardSeek = guardRow.findViewById<SeekBar>(R.id.sb_editorial)
        guardSeek.max = 20
        guardSeek.progress = (guard / 50f).roundToInt()
        guardSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                val ms = progress * 50
                guardLabel.text = act.getString(R.string.pad_guard, ms)
                guardValue.text = "${ms}ms"
                if (fromUser) store.putInt(AppSettingsStore.KEY_PAD_SCROLL_GUARD_MS, ms)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
        advancedBox.addView(guardRow)

        EditorialUi.addFloatSliderRow(
            advancedBox, store, R.string.scroll_threshold_label,
            R.string.threshold_factor_value, R.string.scroll_threshold_hint,
            AppSettingsStore.KEY_SCROLL_THRESHOLD, 0.05f, 3.0f, 0.05f, 0.5f
        )
        EditorialUi.addFloatSliderRow(
            advancedBox, store, R.string.move_threshold_label,
            R.string.threshold_factor_value, R.string.move_threshold_hint,
            AppSettingsStore.KEY_MOVE_THRESHOLD, 0.1f, 8.0f, 0.05f, 2.35f
        )
        EditorialUi.addFloatSliderRow(
            advancedBox, store, R.string.gesture_scale_label, R.string.gesture_scale_value,
            R.string.gesture_scale_hint,
            AppSettingsStore.KEY_GESTURE_SCALE, 100f, 3000f, 20f, 800f
        )

        EditorialUi.addSectionEndRule(root)
    }

    private fun addLatencyRow(act: Activity, store: AppSettingsStore, root: LinearLayout, labelRes: Int, key: String) {
        val cur = store.getInt(key, 0)
        var idx = LATENCY_MS.indexOf(cur).coerceAtLeast(0)
        if (idx == 0 && cur > 0) {
            idx = if (cur <= 24) 1 else if (cur <= 40) 2 else 3
        }
        EditorialUi.addSpinnerRow(
            root,
            labelRes,
            null,
            act.resources.getStringArray(R.array.latency_labels),
            idx,
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    store.putInt(key, LATENCY_MS[pos])
                }
                override fun onNothingSelected(p: AdapterView<*>?) = Unit
            }
        )
    }

    private fun createCompactNumberInput(act: Activity, hintRes: Int, initialText: String): EditText =
        EditText(act).apply {
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER
            setHint(hintRes)
            setText(initialText)
            setTextColor(act.getColor(R.color.ink))
            textSize = 13f
            typeface = Typeface.MONOSPACE
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_editorial_input)
            val padH = EditorialUi.dp(act, 8f)
            val padV = EditorialUi.dp(act, 6f)
            setPadding(padH, padV, padH, padV)
        }

    private fun resolvePreset(act: Activity, pos: Int): IntArray? = when (pos) {
        1 -> intArrayOf(0, 0)
        2 -> intArrayOf(3840, 2160)
        3 -> intArrayOf(2560, 1440)
        4 -> intArrayOf(1920, 1080)
        5 -> intArrayOf(1280, 720)
        6 -> intArrayOf(854, 480)
        7 -> scaleScreen(act, 1.0f)
        8 -> scaleScreen(act, 0.8f)
        9 -> scaleScreen(act, 0.75f)
        10 -> scaleScreen(act, 0.5f)
        11 -> scaleScreen(act, 0.25f)
        12 -> intArrayOf(2560, 1600)
        13 -> intArrayOf(1920, 1200)
        else -> null
    }

    private fun scaleScreen(act: Activity, f: Float): IntArray {
        val wm = act.getSystemService(WindowManager::class.java)
        val b = wm.maximumWindowMetrics.bounds
        val longSide = maxOf(b.width(), b.height())
        val shortSide = minOf(b.width(), b.height())
        val w = (longSide * f).roundToInt() and 1.inv()
        val h = (shortSide * f).roundToInt() and 1.inv()
        return intArrayOf(w, h)
    }
}
