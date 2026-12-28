package com.wayshim.consumer

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.CountDownTimer
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.wayshim.consumer.hud.HudLayoutProfile
import org.json.JSONObject

/**
 * Settings host styled with the Economist Editorial layout system:
 * indentation-driven hierarchy, rule weight differentiation (4dp / 2dp / 1dp),
 * borderless text actions and compact discrete buttons, zero corner radius,
 * zero elevation. All preference I/O goes through [AppSettingsStore].
 */
class SettingsActivity : Activity() {

    private enum class Page {
        HOME, DISPLAY, AUDIO_CAMERA, KEYBOARD, TOUCHPAD,
        IMMERSIVE, SESSION_PERF, GENERAL
    }

    private var currentPage = Page.HOME
    private lateinit var store: AppSettingsStore
    private lateinit var inflater: LayoutInflater

    private lateinit var settingsRoot: LinearLayout
    private lateinit var settingsContent: LinearLayout
    private lateinit var txtKicker: TextView
    private lateinit var txtPageTitle: TextView
    private lateinit var btnBack: TextView
    private lateinit var btnLanguage: TextView
    private lateinit var txtVersion: TextView

    private var listeningBinding: KeyBinding? = null
    private var fnKeyHeld = false
    private var pendingModifierKeyCode = 0
    private var pendingModifierScanCode = 0
    private var stopCustomKeyCapture: (() -> Unit)? = null
    private var customKeyConsumer: ((Int) -> Unit)? = null

    private var pendingHudExport: String? = null

    private var mSessionService: DisplaySessionService? = null
    private var mSessionBound = false
    private var mSessionSectionRoot: LinearLayout? = null
    private val mSessionStateListener = Runnable { refreshSessionPageIfVisible() }
    private val mSessionConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            val svc = (service as DisplaySessionService.LocalBinder).getService()
            mSessionService = svc
            svc.addSessionStateListener(mSessionStateListener)
            svc.syncConfiguredSessions()
            refreshSessionPageIfVisible()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            mSessionService?.removeSessionStateListener(mSessionStateListener)
            mSessionService = null
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = AppSettingsStore.from(this)
        inflater = LayoutInflater.from(this)
        pendingHudExport = savedInstanceState?.getString("pending_hud_export")

        setContentView(R.layout.activity_settings)
        settingsRoot = findViewById(R.id.settings_root)
        settingsContent = findViewById(R.id.settings_content)
        txtKicker = findViewById(R.id.txt_kicker)
        txtPageTitle = findViewById(R.id.txt_page_title)
        btnBack = findViewById(R.id.btn_back)
        btnLanguage = findViewById(R.id.btn_language)
        txtVersion = findViewById(R.id.txt_version)

        val screenW = resources.displayMetrics.widthPixels
        settingsRoot.layoutParams?.let { lp ->
            lp.width = minOf(screenW, dp(780))
            settingsRoot.layoutParams = lp
        }

        btnBack.setOnClickListener { showHome() }
        btnLanguage.setOnClickListener { showLanguagePickerDialog() }

        window.setDecorFitsSystemWindows(false)
        val padH = dp(24)
        val padTop = dp(20)
        val padBottom = dp(40)
        settingsRoot.setOnApplyWindowInsetsListener { v, insets ->
            val inRect = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(padH + inRect.left, padTop + inRect.top, padH + inRect.right, padBottom + inRect.bottom)
            insets
        }

        showHome()
    }

    override fun onStart() {
        super.onStart()
        val intent = Intent(this, DisplaySessionService::class.java)
        startForegroundService(intent)
        mSessionBound = bindService(intent, mSessionConnection, BIND_AUTO_CREATE)
    }

    override fun onStop() {
        mSessionService?.removeSessionStateListener(mSessionStateListener)
        if (mSessionBound) {
            unbindService(mSessionConnection)
            mSessionBound = false
        }
        mSessionService = null
        super.onStop()
    }

    private fun refreshSessionPageIfVisible() {
        val sectionRoot = mSessionSectionRoot ?: return
        if (currentPage == Page.SESSION_PERF) {
            sectionRoot.removeAllViews()
            SettingsSessionGeneralPages.buildSessionPerformancePage(this, store, mSessionService, sectionRoot)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pending_hud_export", pendingHudExport)
    }

    private fun preparePage(page: Page, kicker: String, titleRes: Int) {
        stopListening()
        mSessionSectionRoot = null
        currentPage = page
        settingsContent.removeAllViews()
        txtKicker.text = kicker
        txtPageTitle.setText(titleRes)

        val isHome = page == Page.HOME
        btnBack.visibility = if (isHome) View.GONE else View.VISIBLE
        btnLanguage.visibility = if (isHome) View.VISIBLE else View.GONE
        txtVersion.visibility = if (isHome) View.VISIBLE else View.GONE
    }

    private fun showHome() {
        preparePage(Page.HOME, "WAYSHIM // EDITION", R.string.settings_title)

        val langOptions = resources.getStringArray(R.array.language_options)
        val curLangIdx = LocaleHelper.indexOf(LocaleHelper.getSavedLanguage(this))
        btnLanguage.text = "${langOptions[curLangIdx]} ▾"

        addCategoryRow("01", R.string.cat_display_title, R.string.cat_display_subtitle) { showDisplayPage() }
        addCategoryRow("02", R.string.cat_audio_camera_title, R.string.cat_audio_camera_subtitle) { showAudioCameraPage() }
        addCategoryRow("03", R.string.cat_keyboard_title, R.string.cat_keyboard_subtitle) { showKeyboardPage() }
        addCategoryRow("04", R.string.cat_touchpad_title, R.string.cat_touchpad_subtitle) { showTouchpadPage() }
        addCategoryRow("05", R.string.cat_immersive_title, R.string.cat_immersive_subtitle) { showImmersivePage() }
        addCategoryRow("06", R.string.cat_session_perf_title, R.string.cat_session_perf_subtitle) { showSessionPerfPage() }
        addCategoryRow("07", R.string.cat_general_title, R.string.cat_general_subtitle) { showGeneralPage() }

        txtVersion.text = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    }

    private fun addCategoryRow(chapterNum: String, titleRes: Int, subtitleRes: Int, onClick: () -> Unit) {
        val row = inflater.inflate(R.layout.item_editorial_category, settingsContent, false)
        row.findViewById<TextView>(R.id.txt_chapter_num).text = chapterNum
        row.findViewById<TextView>(R.id.txt_cat_title).setText(titleRes)
        row.findViewById<TextView>(R.id.txt_cat_subtitle).setText(subtitleRes)
        row.setOnClickListener { onClick() }
        settingsContent.addView(row)
    }

    private fun showDisplayPage() {
        preparePage(Page.DISPLAY, "01 // DISPLAY", R.string.cat_display_title)
        SettingsDisplayAudioTouchpadPages.buildDisplayPage(this, store, settingsContent)
    }

    private fun showAudioCameraPage() {
        preparePage(Page.AUDIO_CAMERA, "02 // AUDIO & CAMERA", R.string.cat_audio_camera_title)
        SettingsDisplayAudioTouchpadPages.buildAudioCameraPage(this, store, settingsContent)
    }

    private fun showKeyboardPage() {
        preparePage(Page.KEYBOARD, "03 // KEYBOARD & HUD", R.string.cat_keyboard_title)
        buildVirtualKeyboardSection(settingsContent)
        buildLocalShortcutsAndPolicySection(settingsContent)
    }

    private fun showTouchpadPage() {
        preparePage(Page.TOUCHPAD, "04 // TOUCHPAD & MOUSE", R.string.cat_touchpad_title)
        SettingsDisplayAudioTouchpadPages.buildTouchpadPage(this, inflater, store, settingsContent)
    }

    private fun showImmersivePage() {
        preparePage(Page.IMMERSIVE, "05 // IMMERSIVE", R.string.cat_immersive_title)

        EditorialUi.addSectionHeader(settingsContent, R.string.section_immersive_inputs_source, "SECTION 01", true)

        val source = ImmersiveInputSource.read(store.raw())
        val sources = arrayOf(
            ImmersiveInputSource.KEYBOARD_AND_POINTER,
            ImmersiveInputSource.DIRECT_EVENT_NODES
        )
        val selectedIndex = if (source == ImmersiveInputSource.KEYBOARD_AND_POINTER) 0 else 1

        val allSourceLabels = resources.getStringArray(R.array.immersive_source_options)
        val sourceLabels = Array(sources.size) { i ->
            val idx = sources[i].menuIndex()
            if (idx in allSourceLabels.indices) allSourceLabels[idx] else sources[i].name
        }

        EditorialUi.addSpinnerRow(
            settingsContent,
            R.string.section_immersive_inputs_source,
            sourceHintFor(source),
            sourceLabels,
            selectedIndex,
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (position !in sources.indices) return
                    val picked = sources[position]
                    if (picked == ImmersiveInputSource.read(store.raw())) return
                    store.putString(ImmersiveInputSource.KEY_PREFERENCE, picked.preferenceValue)
                    showImmersivePage()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        )

        if (source.isLightweightDirect()) {
            EditorialUi.addPrefSwitchRow(
                settingsContent, store, R.string.immersive_auto_enter,
                R.string.immersive_keyboard_pointer_auto_hint,
                AppSettingsStore.KEY_IMMERSIVE_AUTO_ENTER, true
            )
        } else {
            EditorialUi.addPrefSwitchRow(
                settingsContent, store, R.string.immersive_switch, R.string.immersive_hint,
                AppSettingsStore.KEY_IMMERSIVE_ENABLED, false
            )
        }

        KeyBinding(
            settingsContent, AppSettingsStore.KEY_IMMERSIVE_KEYCODE,
            AppSettingsStore.KEY_IMMERSIVE_SCANCODE, null, R.string.bind_immersive_key_button, false
        )

        if (!source.isLightweightDirect()) {
            EditorialUi.addPrefSwitchRow(
                settingsContent, store, R.string.immersive_hud_touch_switch,
                R.string.immersive_hud_touch_hint,
                AppSettingsStore.KEY_IMMERSIVE_HUD_TOUCH,
                AppSettingsStore.DEFAULT_IMMERSIVE_HUD_TOUCH
            )
        }
        EditorialUi.addSectionEndRule(settingsContent)

        EditorialUi.addSectionHeader(settingsContent, R.string.section_immersive_compat, "SECTION 02", false)
        EditorialUi.addPrefSwitchRow(
            settingsContent, store, R.string.immersive_oplus_refresh_rate_switch,
            R.string.immersive_oplus_refresh_rate_hint,
            AppSettingsStore.KEY_OPLUS_REFRESH_RATE_LOCK, OplusRefreshRateLease.DEFAULT_ENABLED
        )
        EditorialUi.addSectionEndRule(settingsContent)
    }

    private fun showSessionPerfPage() {
        preparePage(Page.SESSION_PERF, "06 // SESSION & PERF", R.string.cat_session_perf_title)
        mSessionSectionRoot = settingsContent
        SettingsSessionGeneralPages.buildSessionPerformancePage(this, store, mSessionService, settingsContent)
    }

    private fun showGeneralPage() {
        preparePage(Page.GENERAL, "07 // GENERAL", R.string.cat_general_title)
        SettingsSessionGeneralPages.buildGeneralPage(this, store, settingsContent)
    }

    private fun sourceHintFor(source: ImmersiveInputSource): Int =
        if (source == ImmersiveInputSource.KEYBOARD_AND_POINTER) {
            R.string.immersive_inputs_keyboard_pointer_hint
        } else {
            R.string.immersive_inputs_direct_blurb
        }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (listeningBinding != null) return
        if (currentPage != Page.HOME) {
            showHome()
        } else {
            super.onBackPressed()
        }
    }

    private fun buildVirtualKeyboardSection(root: LinearLayout) {
        EditorialUi.addSectionHeader(root, R.string.section_virtual_keyboard, "SECTION 01", true)

        EditorialUi.addPrefSwitchRow(
            root, store, R.string.landscape_split_keyboard,
            R.string.landscape_split_keyboard_hint,
            AppSettingsStore.KEY_LANDSCAPE_SPLIT_ARC, true
        )

        EditorialUi.addTextActionRow(root, R.string.customize_keyboard_wings, null, R.string.customize_keyboard_wings) {
            KeyboardWingsDialog.show(this, null)
        }

        EditorialUi.addSpinnerRow(
            root,
            R.string.keyboard_handedness,
            null,
            resources.getStringArray(R.array.keyboard_handedness_options),
            if ("right" == store.getString(AppSettingsStore.KEY_KEYBOARD_HANDEDNESS, "left")) 1 else 0,
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    store.putString(AppSettingsStore.KEY_KEYBOARD_HANDEDNESS, if (pos == 1) "right" else "left")
                }
                override fun onNothingSelected(p: AdapterView<*>?) = Unit
            }
        )

        val themeSel = store.getInt(AppSettingsStore.KEY_KEYBOARD_THEME, VirtualKeyboardView.THEME_FILLED)
            .coerceIn(VirtualKeyboardView.THEME_FILLED, VirtualKeyboardView.THEME_TRANSPARENT_FULL)
        EditorialUi.addSpinnerRow(
            root,
            R.string.keyboard_theme,
            null,
            resources.getStringArray(R.array.keyboard_theme_options),
            themeSel,
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    store.putInt(AppSettingsStore.KEY_KEYBOARD_THEME, pos)
                }
                override fun onNothingSelected(p: AdapterView<*>?) = Unit
            }
        )

        EditorialUi.addPrefSwitchRow(root, store, R.string.keyboard_haptic_feedback, null, AppSettingsStore.KEY_HAPTIC_FEEDBACK, true)
        EditorialUi.addSectionEndRule(root)

        EditorialUi.addSectionHeader(root, R.string.hud_controls_switch, "SECTION 02", false)
        EditorialUi.addPrefSwitchRow(root, store, R.string.hud_controls_switch, R.string.hud_controls_hint, AppSettingsStore.KEY_USE_HUD_OVERLAY, true)

        EditorialUi.addCompactButtonRow(
            root, R.string.hud_edit_layout, null,
            R.string.hud_edit_layout, R.style.EditorialButtonPrimary
        ) {
            store.putBoolean(AppSettingsStore.KEY_USE_HUD_OVERLAY, true)
            startActivity(Intent(this, HudEditorActivity::class.java))
        }

        val ioAcc = EditorialUi.addAccordion(root, R.string.hud_export_layout, null, false)
        EditorialUi.addTextActionRow(ioAcc, R.string.hud_export_layout, null, R.string.hud_export_layout) { exportHudLayout() }
        EditorialUi.addTextActionRow(ioAcc, R.string.hud_import_layout, null, R.string.hud_import_layout) { importHudLayout() }
        EditorialUi.addSectionEndRule(root)
    }

    private fun buildLocalShortcutsAndPolicySection(root: LinearLayout) {
        EditorialUi.addSectionHeader(root, R.string.section_local_shortcuts, "SECTION 03", false)

        val scAcc = EditorialUi.addAccordion(root, R.string.section_local_shortcuts, R.string.local_shortcuts_hint, true)
        KeyBinding(
            scAcc, LocalShortcuts.KEY_HUD_TOGGLE_KEYCODE,
            LocalShortcuts.KEY_HUD_TOGGLE_SCANCODE, LocalShortcuts.KEY_HUD_TOGGLE_MODS,
            R.string.bind_hud_toggle_button, true
        )
        KeyBinding(
            scAcc, LocalShortcuts.KEY_CLIP_UP_KEYCODE,
            LocalShortcuts.KEY_CLIP_UP_SCANCODE, LocalShortcuts.KEY_CLIP_UP_MODS,
            R.string.bind_clip_up_button, true
        )
        KeyBinding(
            scAcc, LocalShortcuts.KEY_CLIP_DOWN_KEYCODE,
            LocalShortcuts.KEY_CLIP_DOWN_SCANCODE, LocalShortcuts.KEY_CLIP_DOWN_MODS,
            R.string.bind_clip_down_button, true
        )

        val policyAcc = EditorialUi.addAccordion(root, R.string.section_kbd_key_policy, R.string.kbd_key_policy_hint, false)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val captureBtn = EditorialUi.createCompactButton(this, getString(R.string.kbd_key_add_custom), R.style.EditorialButtonDark)
        captureBtn.setOnClickListener {
            stopListening()
            captureBtn.setText(R.string.kbd_key_capturing)
            val timer = object : CountDownTimer(5000, 1000) {
                override fun onTick(millisUntilFinished: Long) = Unit
                override fun onFinish() {
                    stopCustomKeyCapture = null
                    customKeyConsumer = null
                    captureBtn.setText(R.string.kbd_key_add_custom)
                }
            }
            stopCustomKeyCapture = {
                timer.cancel()
                captureBtn.setText(R.string.kbd_key_add_custom)
            }
            customKeyConsumer = { scanCode ->
                timer.cancel()
                stopCustomKeyCapture = null
                customKeyConsumer = null
                captureBtn.setText(R.string.kbd_key_add_custom)
                if (scanCode > 0) {
                    KeyboardKeyPolicy.addCustomCode(store.raw(), scanCode)
                    populateKeyboardKeyPolicyRows(list)
                }
            }
            timer.start()
        }
        EditorialUi.addRow(policyAcc, getString(R.string.kbd_key_add_custom), null, captureBtn)
        policyAcc.addView(list)
        populateKeyboardKeyPolicyRows(list)

        EditorialUi.addSectionEndRule(root)
    }

    private inner class KeyBinding(
        root: LinearLayout,
        private val keyPref: String,
        private val scanPref: String?,
        private val modsPref: String?,
        private val buttonLabelRes: Int,
        allowClear: Boolean
    ) {
        private val button: Button
        private val clearAction: TextView?
        private val status: TextView
        private var timer: CountDownTimer? = null

        init {
            val controls = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            button = EditorialUi.createCompactButton(
                this@SettingsActivity,
                getString(buttonLabelRes),
                R.style.EditorialButtonSecondary
            ).apply {
                setOnClickListener { startListening() }
            }
            controls.addView(button)

            clearAction = if (allowClear) {
                TextView(
                    ContextThemeWrapper(this@SettingsActivity, R.style.EditorialTextAction),
                    null, 0, R.style.EditorialTextAction
                ).apply {
                    setText(R.string.clear_key_binding)
                    setTextColor(getColor(R.color.smoke))
                    setOnClickListener { bind(UNBOUND, UNBOUND, 0) }
                    controls.addView(
                        this,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginStart = dp(10) }
                    )
                }
            } else {
                null
            }

            val row = EditorialUi.addRow(root, getString(buttonLabelRes), " ", controls)
            status = row.findViewById<TextView>(R.id.txt_row_desc).apply {
                typeface = Typeface.MONOSPACE
                fontFeatureSettings = "tnum"
            }

            updateStatus()
        }

        private fun startListening() {
            if (listeningBinding === this) return
            stopListening()
            listeningBinding = this
            button.text = getString(R.string.listening_countdown, 5)
            timer = object : CountDownTimer(5000, 1000) {
                override fun onTick(millisUntilFinished: Long) {
                    button.text = getString(R.string.listening_countdown, (millisUntilFinished / 1000).toInt())
                }
                override fun onFinish() {
                    bind(UNBOUND, UNBOUND, 0)
                }
            }.start()
        }

        fun cancel() {
            fnKeyHeld = false
            pendingModifierKeyCode = 0
            pendingModifierScanCode = 0
            timer?.cancel()
            timer = null
            button.setText(buttonLabelRes)
        }

        fun supportsCombos(): Boolean = modsPref != null

        fun bind(keycode: Int, scancode: Int, mods: Int) {
            cancel()
            listeningBinding = null
            store.raw().edit().apply {
                putInt(keyPref, keycode)
                if (scanPref != null) putInt(scanPref, scancode)
                if (modsPref != null) putInt(modsPref, mods)
            }.apply()
            updateStatus()
        }

        fun updateStatus() {
            val bound = store.getInt(keyPref, UNBOUND)
            val scan = if (scanPref == null) UNBOUND else store.getInt(scanPref, UNBOUND)
            val mods = if (modsPref == null) 0 else store.getInt(modsPref, 0)
            clearAction?.visibility = if (bound != UNBOUND || scan > 0) View.VISIBLE else View.GONE
            if (bound == UNBOUND && scan <= 0) {
                status.setText(R.string.status_current_none)
                status.setTextColor(getColor(R.color.smoke))
                return
            }
            val name = LocalShortcuts.formatCombo(mods, KeyCodeMapper.keyName(this@SettingsActivity, bound, scan))
            if (scanPref != null && resolveEvdev(bound, scan) <= 0) {
                status.text = getString(R.string.status_current_no_scancode, name)
                status.setTextColor(getColor(R.color.violet))
                return
            }
            status.text = getString(R.string.status_current, name)
            status.setTextColor(getColor(R.color.ink))
        }

        private fun resolveEvdev(keycode: Int, scancode: Int): Int = when {
            scancode > 0 -> scancode
            keycode == UNBOUND -> -1
            else -> KeyCodeMapper.getScanCode(keycode)
        }
    }

    private fun showLanguagePickerDialog() {
        val langOptions = resources.getStringArray(R.array.language_options)
        val curIdx = LocaleHelper.indexOf(LocaleHelper.getSavedLanguage(this))
        EditorialUi.showListDialog(this, R.string.section_language, langOptions, curIdx) { which ->
            if (which in LocaleHelper.LANGUAGE_VALUES.indices && which != curIdx) {
                store.putString(LocaleHelper.KEY_APP_LANGUAGE, LocaleHelper.LANGUAGE_VALUES[which])
                recreate()
            }
        }
    }

    private fun stopListening() {
        listeningBinding?.cancel()
        listeningBinding = null
        stopCustomKeyCapture?.invoke()
        stopCustomKeyCapture = null
        customKeyConsumer = null
    }

    private fun populateKeyboardKeyPolicyRows(list: LinearLayout) {
        list.removeAllViews()

        val optionLabels = ArrayList<String>().apply {
            add(getString(R.string.kbd_key_policy_android))
            add(getString(R.string.kbd_key_policy_desktop))
        }
        val optionValues = ArrayList<String>().apply {
            add(KeyboardKeyPolicy.MODE_ANDROID)
            add(KeyboardKeyPolicy.MODE_DESKTOP)
        }
        for (target in KeyboardKeyPolicy.BIND_TARGETS) {
            optionLabels.add(getString(R.string.kbd_key_policy_bind_prefix, target.resolveLabel(this)))
            optionValues.add(KeyboardKeyPolicy.MODE_BIND_PREFIX + target.evdevCode)
        }

        for (spec in KeyboardKeyPolicy.KNOWN_KEYS) {
            addKeyboardKeyPolicyRow(list, spec.evdevCode, getString(spec.labelRes), false, optionLabels, optionValues)
        }
        for (customCode in KeyboardKeyPolicy.customCodes(store.raw())) {
            addKeyboardKeyPolicyRow(
                list, customCode, getString(R.string.kbd_key_custom_label, customCode),
                true, optionLabels, optionValues
            )
        }
    }

    private fun addKeyboardKeyPolicyRow(
        list: LinearLayout,
        evdevCode: Int,
        title: String,
        isCustom: Boolean,
        optionLabels: List<String>,
        optionValues: List<String>
    ) {
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val current = KeyboardKeyPolicy.getPolicy(store.raw(), evdevCode)
        val selected = optionValues.indexOf(current).let { if (it < 0) 1 else it }
        val spinner = EditorialUi.createSpinner(this, optionLabels.toTypedArray(), selected)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (pos in optionValues.indices) {
                    KeyboardKeyPolicy.setPolicy(store.raw(), evdevCode, optionValues[pos])
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        controls.addView(spinner)

        if (isCustom) {
            val removeLink = TextView(
                ContextThemeWrapper(this, R.style.EditorialTextAction),
                null, 0, R.style.EditorialTextAction
            ).apply {
                text = "✕"
                setTextColor(getColor(R.color.smoke))
                setOnClickListener {
                    KeyboardKeyPolicy.removeCustomCode(store.raw(), evdevCode)
                    populateKeyboardKeyPolicyRows(list)
                }
            }
            controls.addView(
                removeLink,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(6) }
            )
        }

        val labelText = if (isCustom) title else "$title ($evdevCode)"
        EditorialUi.addRow(list, labelText, null, controls)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val consumer = customKeyConsumer
        val binding = listeningBinding
        if (consumer == null && binding == null) {
            return super.dispatchKeyEvent(event)
        }
        val action = event.action
        val keyCode = event.keyCode
        if (action == KeyEvent.ACTION_UP) {
            if (LocalShortcuts.isFnKey(keyCode, event.scanCode)) fnKeyHeld = false
            if (binding != null && binding.supportsCombos() &&
                pendingModifierKeyCode != 0 && keyCode == pendingModifierKeyCode
            ) {
                val boundKey = pendingModifierKeyCode
                val boundScan = pendingModifierScanCode
                pendingModifierKeyCode = 0
                pendingModifierScanCode = 0
                binding.bind(boundKey, boundScan, 0)
                Log.i(TAG, "Bound single modifier keycode: $boundKey scancode: $boundScan")
            }
            return true
        }
        if (action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
        if (consumer != null) {
            var scan = event.scanCode
            if (scan <= 0 && keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                scan = KeyCodeMapper.getScanCode(keyCode)
            }
            if (scan > 0) consumer(scan)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN || binding == null) return true
        if (binding.supportsCombos()) {
            if (LocalShortcuts.isFnKey(keyCode, event.scanCode)) {
                fnKeyHeld = true
                pendingModifierKeyCode = keyCode
                pendingModifierScanCode = event.scanCode
                return true
            }
            if (KeyEvent.isModifierKey(keyCode)) {
                pendingModifierKeyCode = keyCode
                pendingModifierScanCode = event.scanCode
                return true
            }
        }
        pendingModifierKeyCode = 0
        pendingModifierScanCode = 0

        val mods = if (binding.supportsCombos()) LocalShortcuts.modsFromKeyEvent(event, fnKeyHeld) else 0
        binding.bind(keyCode, event.scanCode, mods)
        Log.i(TAG, "Bound keycode: $keyCode scancode: ${event.scanCode} mods: $mods")
        return true
    }

    private fun exportHudLayout() {
        SettingsSessionGeneralPages.chooseHudSlot(this, R.string.hud_export_choose) { slot ->
            try {
                val json = store.getString(AppSettingsStore.KEY_HUD_LAYOUT_PROFILE, null)
                pendingHudExport = HudLayoutProfile.fromJSON(json).exportSlot(slot).toString()
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "wayshim-hud-layout-${slot + 1}.json")
                }
                startActivityForResult(intent, REQ_EXPORT_HUD_LAYOUT)
            } catch (_: ActivityNotFoundException) {
                EditorialUi.showToast(this, R.string.toast_no_picker)
            } catch (e: Exception) {
                Log.w(TAG, "HUD export preparation failed", e)
                EditorialUi.showToast(this, R.string.hud_export_failed)
            }
        }
    }

    private fun importHudLayout() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain"))
        }
        try {
            startActivityForResult(intent, REQ_IMPORT_HUD_LAYOUT)
        } catch (_: ActivityNotFoundException) {
            EditorialUi.showToast(this, R.string.toast_no_picker)
        }
    }

    private fun chooseHudImportDestination(document: JSONObject, source: Int) {
        SettingsSessionGeneralPages.chooseHudSlot(this, R.string.hud_import_choose) { destination ->
            SettingsSessionGeneralPages.applyImportedHudLayout(this, store, document, source, destination)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        val uri = data.data ?: return
        when (requestCode) {
            REQ_EXPORT_HUD_LAYOUT -> {
                val exportJson = pendingHudExport
                if (exportJson == null) {
                    EditorialUi.showToast(this, R.string.hud_export_failed)
                } else {
                    SettingsSessionGeneralPages.writeTextToUri(this, uri, exportJson)
                    pendingHudExport = null
                }
            }
            REQ_IMPORT_HUD_LAYOUT -> {
                val text = SettingsSessionGeneralPages.readTextFromUri(this, uri)
                if (text == null) {
                    EditorialUi.showToast(this, R.string.toast_read_failed)
                    return
                }
                try {
                    val document = JSONObject(text)
                    if (!document.has("format") && (document.has("layout_2") || document.has("layout_3"))) {
                        SettingsSessionGeneralPages.chooseHudSlot(this, R.string.hud_import_source_choose) { source ->
                            chooseHudImportDestination(document, source)
                        }
                    } else {
                        chooseHudImportDestination(document, 0)
                    }
                } catch (_: Exception) {
                    EditorialUi.showToast(this, R.string.hud_import_failed)
                }
            }
        }
    }

    private fun dp(dp: Int): Int = EditorialUi.dp(this, dp.toFloat())

    companion object {
        private const val TAG = "WayshimSettings"
        const val KEY_DISPLAY_SCALE_120 = AppSettingsStore.KEY_DISPLAY_SCALE_120
        private const val UNBOUND = -1
        private const val REQ_EXPORT_HUD_LAYOUT = 2002
        private const val REQ_IMPORT_HUD_LAYOUT = 2003

        @JvmStatic
        fun showKeepaliveGuideDialog(activity: Activity?, onDone: (() -> Unit)?) {
            if (activity == null || activity.isFinishing || activity.isDestroyed) return
            val pm = activity.getSystemService(PowerManager::class.java)
            val ignoringBattery = pm?.isIgnoringBatteryOptimizations(activity.packageName) == true

            val statusLine = activity.getString(
                if (ignoringBattery) R.string.keepalive_battery_status_granted
                else R.string.keepalive_battery_status_denied
            )
            val msg = "$statusLine\n\n${activity.getString(R.string.keepalive_hint)}"

            val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_editorial_info, null)
            dialogView.findViewById<TextView>(R.id.txt_dialog_title).setText(R.string.keepalive_dialog_title)
            dialogView.findViewById<TextView>(R.id.txt_dialog_message).text = msg

            val primaryBtn = dialogView.findViewById<Button>(R.id.btn_dialog_primary).apply {
                setText(R.string.keepalive_dialog_got_it)
            }
            val secondaryBtn = dialogView.findViewById<Button>(R.id.btn_dialog_secondary).apply {
                visibility = View.VISIBLE
                setText(if (ignoringBattery) R.string.keepalive_btn_app_details else R.string.keepalive_btn_battery)
            }

            val dialog = Dialog(activity).apply {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                dialogView.background = null
                setContentView(dialogView)
                setOnCancelListener { onDone?.invoke() }
            }

            primaryBtn.setOnClickListener {
                dialog.dismiss()
                onDone?.invoke()
            }
            secondaryBtn.setOnClickListener {
                dialog.dismiss()
                onDone?.invoke()
                try {
                    val intent = Intent(
                        if (ignoringBattery) Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                        else Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
                    ).apply {
                        data = Uri.parse("package:${activity.packageName}")
                    }
                    activity.startActivity(intent)
                } catch (_: Exception) {
                }
            }
            dialog.show()
            dialog.window?.let { win ->
                win.setBackgroundDrawableResource(R.drawable.bg_editorial_popup)
                win.setElevation(0f)
                win.decorView.elevation = 0f
                val maxW = EditorialUi.dp(activity, 460f)
                val availW = activity.resources.displayMetrics.widthPixels - EditorialUi.dp(activity, 32f)
                win.setLayout(minOf(maxW, availW), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        }
    }
}
