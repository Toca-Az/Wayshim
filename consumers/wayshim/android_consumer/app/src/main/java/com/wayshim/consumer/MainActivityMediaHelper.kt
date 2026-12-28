package com.wayshim.consumer

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log

/**
 * Audio focus, microphone, and camera permission/lifecycle helper for [MainActivity].
 */
internal class MainActivityMediaHelper {

    private var mAudioManager: AudioManager? = null
    private var mAudioFocusRequest: AudioFocusRequest? = null

    fun setupMediaAudio(act: Activity) {
        act.volumeControlStream = AudioManager.STREAM_MUSIC
        val am = act.getSystemService(AudioManager::class.java) ?: return
        mAudioManager = am

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        mAudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { change -> Log.i(TAG, "audio focus change: $change") }
            .build()
    }

    fun requestMediaAudioFocus() {
        val am = mAudioManager ?: return
        val req = mAudioFocusRequest ?: return
        val result = am.requestAudioFocus(req)
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.w(TAG, "media audio focus not granted: $result")
        }
    }

    fun abandonMediaAudioFocus() {
        val req = mAudioFocusRequest ?: return
        mAudioManager?.abandonAudioFocusRequest(req)
    }

    fun applyCameraState(act: Activity, store: AppSettingsStore, waylandSocketPath: String?) {
        if (!store.isCameraEnabled()) {
            CameraServices.syncEnabled(act, false, waylandSocketPath)
            return
        }
        if (act.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            CameraServices.syncEnabled(act, true, waylandSocketPath)
        } else {
            act.requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    fun applyAudioLatency(store: AppSettingsStore, n: Native?) {
        n?.setAudioLatency(store.getSpeakerLatencyMs(), store.getMicLatencyMs())
    }

    fun applyAudioKeepalive(store: AppSettingsStore, n: Native?) {
        n?.setAudioKeepalive(store.isAudioKeepalive())
    }

    fun applyMicState(act: Activity, store: AppSettingsStore, n: Native?) {
        if (n == null) return
        if (!store.isMicEnabled()) {
            n.setMicEnabled(false)
            return
        }
        if (act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            n.setMicEnabled(true)
        } else {
            act.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_RECORD_AUDIO)
        }
    }

    fun onRequestPermissionsResult(
        act: Activity,
        store: AppSettingsStore,
        n: Native?,
        requestCode: Int,
        grantResults: IntArray
    ) {
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQ_RECORD_AUDIO -> n?.setMicEnabled(granted)
            REQ_CAMERA -> if (granted && store.isCameraEnabled()) {
                CameraServices.syncEnabled(act, true, null)
            }
        }
    }

    companion object {
        private const val TAG = "Wayshim"
        const val REQ_RECORD_AUDIO = 1001
        const val REQ_CAMERA = 1002
    }
}
