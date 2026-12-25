/*
 * Android-On-Screen — silence the phone while its audio is streamed remotely (M5B).
 *
 * Copyright (C) 2024-2025 Android-On-Screen contributors
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * AudioPlaybackCapture taps the playback mix BEFORE the device volume is
 * applied (the loopback mix is fixed-volume), so setting STREAM_MUSIC to 0
 * silences the phone's speaker WITHOUT affecting what the browser receives.
 * NOTE: the stream MUTE FLAG must not be used here — muting silences both the
 * speaker and the capture. Volume-to-zero only.
 *
 * The pre-session volume is persisted (committed) before zeroing, so a session
 * that ends uncleanly (process killed) can be repaired by recover() on the
 * next service start. restore() only gives the volume back if it is still 0 —
 * if the user turned it up meanwhile, their value wins.
 *
 * Requires android.permission.MODIFY_AUDIO_SETTINGS.
 */
package com.androidonscreen.app.audio;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.util.Log;

public final class AosPhoneMute {

    private static final String TAG = "AOS-PhoneMute";
    private static final String PREFS = "aos_phone_mute";
    private static final String KEY_VOLUME = "volume_before_session";
    private static final Object sLock = new Object();

    private AosPhoneMute() {}

    /**
     * Zero the media volume, remembering the previous value.
     * No-op (returns false) if already quieted by an earlier start() call that
     * has not been stopped yet, or if the volume is already 0 (nothing to restore).
     */
    public static boolean start(Context context) {
        synchronized (sLock) {
            AudioManager am = audioManager(context);
            if (am == null) return false;
            SharedPreferences prefs = prefs(context);
            if (prefs.contains(KEY_VOLUME)) {
                Log.i(TAG, "start: already quieted (saved volume " + prefs.getInt(KEY_VOLUME, -1) + "), no-op");
                return false;
            }
            int volume = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (volume == 0) {
                // Already silent: nothing to give back later; treat as quieted.
                Log.i(TAG, "start: media volume already 0, nothing saved");
                return false;
            }
            // commit (not apply): the marker must survive an immediate process kill
            prefs.edit().putInt(KEY_VOLUME, volume).commit();
            try {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
                Log.i(TAG, "start: media volume " + volume + " -> 0 (saved for restore)");
                return true;
            } catch (SecurityException e) {
                Log.e(TAG, "start: cannot set volume (missing MODIFY_AUDIO_SETTINGS?): " + e);
                prefs.edit().remove(KEY_VOLUME).commit();
                return false;
            }
        }
    }

    /**
     * Give the media volume back if we zeroed it and it is still 0. If the user
     * raised the volume meanwhile, their value stays and the marker is dropped.
     */
    public static void stop(Context context) {
        synchronized (sLock) {
            AudioManager am = audioManager(context);
            if (am == null) return;
            SharedPreferences prefs = prefs(context);
            if (!prefs.contains(KEY_VOLUME)) return; // nothing we did
            int saved = prefs.getInt(KEY_VOLUME, -1);
            int current = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            if (current != 0) {
                Log.i(TAG, "stop: volume is " + current + " (user changed it), leaving as-is; dropping saved " + saved);
                prefs.edit().remove(KEY_VOLUME).commit();
                return;
            }
            try {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0);
                prefs.edit().remove(KEY_VOLUME).commit();
                Log.i(TAG, "stop: media volume restored 0 -> " + saved);
            } catch (SecurityException e) {
                Log.e(TAG, "stop: cannot restore volume: " + e); // marker kept; next recover() retries
            }
        }
    }

    /**
     * Crash/kill recovery: called on service start. Repairs a phone left silent
     * by a session that never ended cleanly.
     */
    public static void recover(Context context) {
        synchronized (sLock) {
            SharedPreferences prefs = prefs(context);
            if (prefs.contains(KEY_VOLUME)) {
                Log.w(TAG, "recover: found leftover quiet marker (volume " + prefs.getInt(KEY_VOLUME, -1)
                        + ") — previous session ended uncleanly, restoring");
                stop(context);
            }
        }
    }

    /** True while a session has the phone quieted (marker present). */
    public static boolean isQuieted(Context context) {
        return prefs(context).contains(KEY_VOLUME);
    }

    private static AudioManager audioManager(Context context) {
        return (AudioManager) context.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}