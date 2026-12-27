package com.wayshim.consumer;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.util.Log;

/**
 * Audio focus, microphone, and camera permission/lifecycle helper for {@link MainActivity}.
 */
final class MainActivityMediaHelper {

    private static final String TAG = "Wayshim";
    static final int REQ_RECORD_AUDIO = 1001;
    static final int REQ_CAMERA = 1002;

    private AudioManager mAudioManager;
    private AudioFocusRequest mAudioFocusRequest;

    void setupMediaAudio(Activity act) {
        act.setVolumeControlStream(AudioManager.STREAM_MUSIC);
        mAudioManager = act.getSystemService(AudioManager.class);
        if (mAudioManager == null) return;

        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
        mAudioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(change ->
                        Log.i(TAG, "audio focus change: " + change))
                .build();
    }

    void requestMediaAudioFocus() {
        if (mAudioManager == null || mAudioFocusRequest == null) return;
        int result = mAudioManager.requestAudioFocus(mAudioFocusRequest);
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.w(TAG, "media audio focus not granted: " + result);
        }
    }

    void abandonMediaAudioFocus() {
        if (mAudioManager != null && mAudioFocusRequest != null) {
            mAudioManager.abandonAudioFocusRequest(mAudioFocusRequest);
        }
    }

    void resetCameraFlag() {
        // Process-wide camera lifecycle is owned by CameraServices and DisplaySessionService.
    }

    void applyCameraState(Activity act, AppSettingsStore store, String waylandSocketPath) {
        boolean want = store.isCameraEnabled();
        if (!want) {
            CameraServices.syncEnabled(act, false, waylandSocketPath);
            return;
        }
        if (act.checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            CameraServices.syncEnabled(act, true, waylandSocketPath);
        } else {
            act.requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    void applyAudioLatency(AppSettingsStore store, Native n) {
        if (n != null) {
            n.setAudioLatency(store.getSpeakerLatencyMs(), store.getMicLatencyMs());
        }
    }

    void applyAudioKeepalive(AppSettingsStore store, Native n) {
        if (n != null) {
            n.setAudioKeepalive(store.isAudioKeepalive());
        }
    }

    void applyMicState(Activity act, AppSettingsStore store, Native n) {
        if (n == null) return;
        if (!store.isMicEnabled()) {
            n.setMicEnabled(false);
            return;
        }
        if (act.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            n.setMicEnabled(true);
        } else {
            act.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
        }
    }

    void onRequestPermissionsResult(Activity act, AppSettingsStore store, Native n,
                                    int requestCode, int[] grantResults) {
        if (requestCode == REQ_RECORD_AUDIO) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (n != null) n.setMicEnabled(granted);
        } else if (requestCode == REQ_CAMERA) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted && store.isCameraEnabled()) {
                CameraServices.syncEnabled(act, true, null);
            }
        }
    }
}
