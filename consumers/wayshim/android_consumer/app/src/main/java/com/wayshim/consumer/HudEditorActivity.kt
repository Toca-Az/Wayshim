package com.wayshim.consumer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.wayshim.consumer.hud.HudOverlayView
import com.wayshim.consumer.hud.HudVectorIcons

/**
 * Standalone HUD layout editor.
 *
 * Intentionally has no SurfaceView and never creates a Native transport.
 */
class HudEditorActivity : Activity() {
    private lateinit var store: AppSettingsStore
    private lateinit var mHudOverlay: HudOverlayView
    private lateinit var mKeyboard: VirtualKeyboardView
    private var mLayerButton: View? = null
    private var mKeyboardSettingsButton: View? = null
    private var mKeyboardLayer = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureFullscreenWindow()

        val root = FrameLayout(this).apply {
            setBackgroundColor(getColor(R.color.paper_nested))
            clipChildren = false
            clipToPadding = false
        }

        store = AppSettingsStore.from(this)
        mHudOverlay = HudOverlayView(this, store.raw(), object : HudOverlayView.HudHost {
            override fun sendKey(action: Int, evdevCode: Int) = Unit
            override fun sendTextInput(utf8: ByteArray) = Unit
            override fun sendMouseMotion(dx: Float, dy: Float) = Unit
            override fun sendMouseButton(button: Int, pressed: Boolean) = Unit
            override fun sendMouseScroll(axis: Int, value: Float) = Unit
            override fun toggleVirtualKeyboard() = Unit
            override fun openSettings() {
                startActivity(Intent(this@HudEditorActivity, SettingsActivity::class.java))
            }
            override fun onLayoutSaved() = Unit
            override fun isNativeReady(): Boolean = false
            override fun onEditModeExited() {
                finish()
            }
        })
        root.addView(
            mHudOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        mKeyboard = VirtualKeyboardView(this).apply {
            setSplitDragEnabled(true)
            visibility = View.GONE
        }
        root.addView(
            mKeyboard,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        setContentView(root)
        hideSystemBars()

        mHudOverlay.post {
            if (!isFinishing) {
                mHudOverlay.setEditMode(true)
                mLayerButton = mHudOverlay.addToolbarButton(
                    getString(R.string.keyboard_layer_to_keyboard),
                    if (mKeyboardLayer) HudVectorIcons.ICON_KEYBOARD_OFF else HudVectorIcons.ICON_KEYBOARD
                ) { setKeyboardLayer(!mKeyboardLayer) }
                mKeyboardSettingsButton = mHudOverlay.addToolbarButton(
                    getString(R.string.keyboard_layer_settings),
                    HudVectorIcons.ICON_SETTINGS
                ) { showKeyboardSettings() }
                updateLayerBar()
            }
        }
    }

    private fun updateLayerBar() {
        mLayerButton?.let { btn ->
            mHudOverlay.updateToolbarButtonIcon(
                btn,
                if (mKeyboardLayer) HudVectorIcons.ICON_KEYBOARD_OFF else HudVectorIcons.ICON_KEYBOARD,
                getString(if (mKeyboardLayer) R.string.keyboard_layer_to_hud else R.string.keyboard_layer_to_keyboard)
            )
        }
        mKeyboardSettingsButton?.visibility = if (mKeyboardLayer) View.VISIBLE else View.GONE
    }

    private fun setKeyboardLayer(keyboardLayer: Boolean) {
        mKeyboardLayer = keyboardLayer
        if (keyboardLayer) {
            mHudOverlay.setLayer(HudOverlayView.LAYER_KEYBOARD)
            mKeyboard.visibility = View.VISIBLE
            mKeyboard.refreshKeyboardPreferences()
            positionKeyboard()
        } else {
            mKeyboard.visibility = View.GONE
            mHudOverlay.setLayer(HudOverlayView.LAYER_HUD)
            mHudOverlay.rebuildActiveLayout()
        }
        updateLayerBar()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (mKeyboard.visibility == View.VISIBLE) {
            mKeyboard.post {
                if (mKeyboard.visibility == View.VISIBLE) {
                    mKeyboard.refreshKeyboardPreferences()
                    positionKeyboard()
                }
            }
        }
        updateLayerBar()
    }

    private fun positionKeyboard() {
        mKeyboard.applyContainerLayoutParams()
        if (!mKeyboard.isSplitArcMode) {
            mKeyboard.post {
                if (mKeyboard.visibility == View.VISIBLE) {
                    mKeyboard.setInitialPosition()
                }
            }
        }
    }

    private fun showKeyboardSettings() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
        }

        content.addView(View(this).apply {
            setBackgroundColor(getColor(R.color.violet))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)).apply {
            bottomMargin = dp(12)
        })

        content.addView(TextView(this).apply {
            setText(R.string.keyboard_layer_settings)
            textSize = 18f
            setTypeface(Typeface.SERIF, Typeface.BOLD)
            setTextColor(getColor(R.color.ink))
            setPadding(0, 0, 0, dp(10))
        })

        EditorialUi.addSwitchRow(
            content,
            R.string.landscape_split_keyboard,
            null,
            store.getBoolean(AppSettingsStore.KEY_LANDSCAPE_SPLIT_ARC, true)
        ) { _, checked ->
            store.putBoolean(AppSettingsStore.KEY_LANDSCAPE_SPLIT_ARC, checked)
            onKeyboardStyleChanged()
        }

        EditorialUi.addSpinnerRow(
            content,
            R.string.keyboard_handedness,
            null,
            resources.getStringArray(R.array.keyboard_handedness_options),
            if ("right" == store.getString(AppSettingsStore.KEY_KEYBOARD_HANDEDNESS, "left")) 1 else 0,
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    store.putString(AppSettingsStore.KEY_KEYBOARD_HANDEDNESS, if (pos == 1) "right" else "left")
                    onKeyboardStyleChanged()
                }
                override fun onNothingSelected(p: AdapterView<*>?) = Unit
            }
        )

        val themeSel = store.getInt(AppSettingsStore.KEY_KEYBOARD_THEME, VirtualKeyboardView.THEME_FILLED)
            .coerceIn(VirtualKeyboardView.THEME_FILLED, VirtualKeyboardView.THEME_TRANSPARENT_FULL)
        EditorialUi.addSpinnerRow(
            content,
            R.string.keyboard_theme,
            null,
            resources.getStringArray(R.array.keyboard_theme_options),
            themeSel,
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    store.putInt(AppSettingsStore.KEY_KEYBOARD_THEME, pos)
                    onKeyboardStyleChanged()
                }
                override fun onNothingSelected(p: AdapterView<*>?) = Unit
            }
        )

        EditorialUi.addPrefSwitchRow(
            content,
            store,
            R.string.keyboard_haptic_feedback,
            null,
            AppSettingsStore.KEY_HAPTIC_FEEDBACK,
            true
        )

        EditorialUi.addTextActionRow(
            content,
            R.string.customize_keyboard_wings,
            null,
            R.string.customize_keyboard_wings
        ) {
            KeyboardWingsDialog.show(this) { onKeyboardStyleChanged() }
        }
        EditorialUi.addSectionEndRule(content)

        val scroll = ScrollView(this).apply { addView(content) }
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(dp(20), dp(8), dp(20), dp(16))
        }
        val done = EditorialUi.createCompactButton(
            this,
            getString(R.string.keyboard_wings_done),
            R.style.EditorialButtonPrimary
        )
        footer.addView(done)

        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(footer)
        }

        val dialog = EditorialUi.showDialog(this, wrapper, 520, 0)
        done.setOnClickListener { dialog.dismiss() }
    }

    private fun onKeyboardStyleChanged() {
        mKeyboard.refreshKeyboardPreferences()
        positionKeyboard()
    }

    private fun dp(value: Int): Int = EditorialUi.dp(this, value.toFloat())

    @Suppress("DEPRECATION")
    private fun configureFullscreenWindow() {
        window.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN)
        val paperBg = getColor(R.color.paper_nested)
        window.statusBarColor = paperBg
        window.navigationBarColor = paperBg
        window.navigationBarDividerColor = paperBg
        window.setDecorFitsSystemWindows(false)
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        val decor = window.decorView
        val controller = window.insetsController
        if (controller != null) {
            controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            decor.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (mKeyboardLayer) {
            setKeyboardLayer(false)
            return
        }
        if (mHudOverlay.isEditMode()) {
            mHudOverlay.requestExit()
            return
        }
        super.onBackPressed()
    }
}
