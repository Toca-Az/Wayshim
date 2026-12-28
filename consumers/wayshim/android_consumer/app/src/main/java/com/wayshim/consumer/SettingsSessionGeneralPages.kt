package com.wayshim.consumer

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.LinearLayout
import android.widget.TextView
import com.wayshim.consumer.hud.HudLayoutProfile
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Page builders for Session & Performance (06), General & Keepalive (07), and
 * HUD layout import/export extracted from [SettingsActivity].
 */
internal object SettingsSessionGeneralPages {
    private const val TAG = "WayshimSettings"

    fun buildSessionPerformancePage(
        act: Activity,
        store: AppSettingsStore,
        sessionService: DisplaySessionService?,
        root: LinearLayout
    ) {
        EditorialUi.addSectionHeader(root, R.string.section_session_multiwindow, "SECTION 01", true)

        val containers = sessionService?.getConnectedContainerIdsByPriority(act) ?: emptyList()
        val activeId = containers.firstOrNull().orEmpty()

        if (containers.isEmpty()) {
            EditorialUi.addRow(
                root,
                act.getString(R.string.container_switcher_label),
                act.getString(R.string.container_empty_hint),
                null
            )
        } else {
            val spinnerLabels = Array(containers.size) { i ->
                val cid = containers[i]
                "$cid — ${formatContainerStatus(act, sessionService, cid)}"
            }
            EditorialUi.addSpinnerRow(
                root,
                R.string.container_switcher_label,
                R.string.container_switcher_hint,
                spinnerLabels,
                0,
                object : AdapterView.OnItemSelectedListener {
                    private var initialized = false

                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                        if (!initialized) {
                            initialized = true
                            return
                        }
                        if (pos <= 0 || pos >= containers.size) return
                        val chosen = containers[pos]
                        ContainerSessionStore.setActiveContainerId(act, chosen)
                        sessionService?.let { svc ->
                            svc.promoteSession(ContainerSessionStore.resolveSocketPath(act, chosen))
                            svc.syncConfiguredSessions()
                        }
                        root.removeAllViews()
                        buildSessionPerformancePage(act, store, sessionService, root)
                    }

                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                }
            )

            val keepAliveAcc = EditorialUi.addAccordion(root, R.string.container_keepalive_label, null, true)
            for (cid in containers) {
                val controls = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }

                val isActive = cid == activeId
                val keepSwitch = EditorialUi.createSwitch(
                    act,
                    ContainerSessionStore.isContainerEnabled(act, cid)
                ) { _, checked ->
                    ContainerSessionStore.setContainerEnabled(act, cid, checked)
                    sessionService?.syncConfiguredSessions()
                }.apply {
                    isEnabled = !isActive
                }
                controls.addView(keepSwitch)

                if (!isActive) {
                    val removeLink = TextView(
                        ContextThemeWrapper(act, R.style.EditorialTextAction),
                        null, 0, R.style.EditorialTextAction
                    ).apply {
                        setText(R.string.container_remove_btn)
                        setTextColor(act.getColor(R.color.smoke))
                        setOnClickListener {
                            ContainerSessionStore.removeContainer(act, cid)
                            sessionService?.syncConfiguredSessions()
                            root.removeAllViews()
                            buildSessionPerformancePage(act, store, sessionService, root)
                        }
                    }
                    val rlp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = EditorialUi.dp(act, 10f)
                    }
                    controls.addView(removeLink, rlp)
                }

                val row = EditorialUi.addRow(keepAliveAcc, cid, formatContainerStatus(act, sessionService, cid), controls)
                row.findViewById<TextView>(R.id.txt_row_desc).apply {
                    typeface = Typeface.MONOSPACE
                    fontFeatureSettings = "tnum"
                }
            }
        }
        EditorialUi.addSectionEndRule(root)

        EditorialUi.addSectionHeader(root, R.string.section_performance, "SECTION 02", false)

        val secTargetIds = ArrayList<String>().apply { add("") }
        val secTargetLabels = ArrayList<String>().apply { add(act.getString(R.string.second_window_default_target)) }
        for (cid in containers) {
            if (ContainerSessionStore.DEFAULT_CONTAINER_ID == cid) continue
            secTargetIds.add(cid)
            secTargetLabels.add(cid)
        }

        val savedSecSock = store.getSecondWindowSocket()
        var secSelIdx = 0
        for (i in 1 until secTargetIds.size) {
            if (ContainerSessionStore.resolveSocketPath(act, secTargetIds[i]) == savedSecSock) {
                secSelIdx = i
                break
            }
        }

        val secTargetSpinner = EditorialUi.createSpinner(act, secTargetLabels.toTypedArray(), secSelIdx)
        secTargetSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            private var initialized = false

            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!initialized) {
                    initialized = true
                    return
                }
                val targetId = secTargetIds.getOrElse(pos) { "" }
                val sockPath = if (targetId.isEmpty()) "" else ContainerSessionStore.resolveSocketPath(act, targetId)
                store.setSecondWindowSocket(sockPath)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        EditorialUi.addRow(root, act.getString(R.string.second_window_label), null, secTargetSpinner)

        EditorialUi.addCompactButtonRow(
            root, R.string.second_window_open, null,
            R.string.second_window_open, R.style.EditorialButtonDark
        ) {
            val i = Intent(act, SecondaryActivity::class.java)
            val pos = secTargetSpinner.selectedItemPosition
            val targetId = secTargetIds.getOrElse(pos) { "" }
            val sp = if (targetId.isEmpty()) "" else ContainerSessionStore.resolveSocketPath(act, targetId)
            if (targetId.isNotEmpty()) {
                ContainerSessionStore.setContainerEnabled(act, targetId, true)
                sessionService?.syncConfiguredSessions()
            }
            if (sp.isNotEmpty()) i.putExtra(MainActivity.EXTRA_SOCKET_PATH, sp)
            if (targetId.isNotEmpty()) i.putExtra(MainActivity.EXTRA_WINDOW_NAME, targetId)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            act.startActivity(i)
        }

        EditorialUi.addPrefSwitchRow(
            root, store, R.string.topapp_switch, R.string.topapp_hint,
            AppSettingsStore.KEY_TOPAPP_SCHEDULING, store.isTopAppScheduling()
        )

        EditorialUi.addSectionEndRule(root)
    }

    fun buildGeneralPage(act: Activity, store: AppSettingsStore, root: LinearLayout) {
        EditorialUi.addSectionHeader(root, R.string.section_language, "SECTION 01", true)

        val saved = LocaleHelper.getSavedLanguage(act)
        val currentIdx = LocaleHelper.indexOf(saved)

        EditorialUi.addSpinnerRow(
            root,
            R.string.language_label,
            R.string.language_hint,
            act.resources.getStringArray(R.array.language_options),
            currentIdx,
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (pos !in LocaleHelper.LANGUAGE_VALUES.indices || pos == currentIdx) return
                    store.putString(LocaleHelper.KEY_APP_LANGUAGE, LocaleHelper.LANGUAGE_VALUES[pos])
                    act.recreate()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        )
        EditorialUi.addSectionEndRule(root)

        EditorialUi.addSectionHeader(root, R.string.section_keepalive, "SECTION 02", false)

        val pm = act.getSystemService(PowerManager::class.java)
        val ignoring = pm?.isIgnoringBatteryOptimizations(act.packageName) == true

        val badge = TextView(act).apply {
            setText(if (ignoring) R.string.keepalive_battery_status_granted else R.string.keepalive_battery_status_denied)
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(act.getColor(if (ignoring) R.color.ink else R.color.violet))
        }
        EditorialUi.addRow(root, act.getString(R.string.section_keepalive), act.getString(R.string.keepalive_hint), badge)

        EditorialUi.addTextActionRow(
            root, R.string.keepalive_btn_app_details, null, R.string.keepalive_btn_app_details
        ) {
            act.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${act.packageName}")
            })
        }
        EditorialUi.addTextActionRow(
            root, R.string.keepalive_btn_guide, null, R.string.keepalive_btn_guide
        ) {
            SettingsActivity.showKeepaliveGuideDialog(act, null)
        }
        EditorialUi.addSectionEndRule(root)
    }

    fun chooseHudSlot(act: Activity, title: Int, onSelected: (Int) -> Unit) {
        val slots = arrayOf(
            act.getString(R.string.hud_slot_1),
            act.getString(R.string.hud_slot_2),
            act.getString(R.string.hud_slot_3)
        )
        EditorialUi.showListDialog(act, title, slots, -1, onSelected)
    }

    fun writeTextToUri(act: Activity, uri: Uri, text: String) {
        try {
            val out = act.contentResolver.openOutputStream(uri, "wt")
                ?: throw IOException("no output stream")
            out.use { stream ->
                stream.write(text.toByteArray(StandardCharsets.UTF_8))
                stream.flush()
            }
            EditorialUi.showToast(act, R.string.hud_export_done)
        } catch (e: Exception) {
            Log.w(TAG, "writeTextToUri failed", e)
            EditorialUi.showToast(act, R.string.hud_export_failed)
        }
    }

    fun applyImportedHudLayout(
        act: Activity,
        store: AppSettingsStore,
        document: JSONObject,
        source: Int,
        destination: Int
    ) {
        try {
            val profile = HudLayoutProfile.fromJSON(store.getString(AppSettingsStore.KEY_HUD_LAYOUT_PROFILE, null))
            profile.importSlot(document, source, destination)
            store.raw().edit()
                .putString(AppSettingsStore.KEY_HUD_LAYOUT_PROFILE, profile.toJSON().toString())
                .putBoolean(AppSettingsStore.KEY_USE_HUD_OVERLAY, true)
                .apply()
            EditorialUi.showToast(act, R.string.hud_import_done)
        } catch (e: Exception) {
            Log.w(TAG, "Invalid HUD layout import", e)
            EditorialUi.showToast(act, R.string.hud_import_failed)
        }
    }

    fun readTextFromUri(act: Activity, uri: Uri): String? = try {
        act.contentResolver.openInputStream(uri)?.use { input ->
            input.readBytes().toString(StandardCharsets.UTF_8)
        }
    } catch (e: Exception) {
        Log.w(TAG, "readTextFromUri failed", e)
        null
    }

    private fun formatContainerStatus(
        act: Activity,
        sessionService: DisplaySessionService?,
        containerId: String
    ): String {
        if (sessionService == null) return act.getString(R.string.container_status_stopped)
        val sockPath = ContainerSessionStore.resolveSocketPath(act, containerId)
        val status = sessionService.getSessionClientStatus(sockPath)
        return when {
            status > 1 -> act.getString(R.string.container_status_connected, status)
            status == 1 -> act.getString(R.string.container_status_waiting)
            else -> act.getString(R.string.container_status_stopped)
        }
    }
}
