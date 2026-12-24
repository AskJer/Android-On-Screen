/*
 * Android-On-Screen — audio playback capture for the M5A audio channel.
 *
 * Copyright (C) 2024-2025 Android-On-Screen contributors
 * SPDX-License-Identifier: GPL-2.0-only
 *
 * Captures other apps' audio via MediaProjection's AudioPlaybackCapture
 * (Android 10+/API 29+). Produces 16-bit PCM which the facade forwards to
 * connected WebSocket clients. On failure (old Android, DRM-locked content,
 * capture config rejected) the caller degrades gracefully to no-audio.
 *
 * No runtime permission is needed: AudioPlaybackCapture uses the existing
 * MediaProjection grant, not the microphone.
 */
package com.androidonscreen.app.audio;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.util.Log;

import androidx.annotation.RequiresApi;

public class AosAudioCapturer {

    private static final String TAG = "AOS-Audio";

    public static final int SAMPLE_RATE = 48000;
    public static final int CHANNELS = 2;
    public static final int BITS = 16;

    public interface PcmConsumer {
        void consume(byte[] pcm, int len);
    }

    private final MediaProjection mProjection;
    private AudioRecord mRecord;
    private Thread mReadThread;
    private volatile boolean mRunning;
    private volatile int mActualSampleRate = SAMPLE_RATE;
    private volatile int mActualChannels = CHANNELS;

    public AosAudioCapturer(MediaProjection projection) {
        mProjection = projection;
    }

    /**
     * JSON description of the format actually in use.
     * @param type "hello" for the initial frame, "update" when announced mid-stream.
     */
    public String infoJson(String type) {
        return String.format(java.util.Locale.US,
                "{\"type\":\"%s\",\"supported\":true,\"codec\":\"pcm_s16le\",\"bits\":%d,\"channels\":%d,\"sampleRate\":%d}",
                type, BITS, mActualChannels, mActualSampleRate);
    }

    /**
     * Build the AudioRecord and start the read loop.
     * @return true if recording started
     */
    @RequiresApi(29)
    public boolean start(PcmConsumer consumer) {
        if (mRunning) return true;
        try {
            // capture everything we're allowed to: media, games, and unknown-usage streams
            AudioPlaybackCaptureConfiguration cfg =
                    new AudioPlaybackCaptureConfiguration.Builder(mProjection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .build();

            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build();

            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) {
                Log.e(TAG, "capturer: getMinBufferSize returned " + minBuf);
                return false;
            }

            AudioRecord record = new AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(cfg)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(minBuf * 4)
                    .build();

            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "capturer: AudioRecord not initialized (state=" + record.getState() + ")");
                record.release();
                return false;
            }

            mActualSampleRate = record.getSampleRate();
            mActualChannels = record.getChannelCount();

            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                Log.e(TAG, "capturer: startRecording() did not take (state=" + record.getRecordingState() + ")");
                record.stop();
                record.release();
                return false;
            }

            mRecord = record;
            mRunning = true;
            Log.i(TAG, "capturer: recording " + mActualSampleRate + " Hz, " + mActualChannels + " ch, s16le, minBuf=" + minBuf);

            final int chunkBytes = Math.max(minBuf, 3840); // ~20 ms at 48k stereo s16
            final byte[] buf = new byte[chunkBytes];
            mReadThread = new Thread(() -> {
                long frames = 0;
                while (mRunning) {
                    int read = record.read(buf, 0, buf.length);
                    if (read > 0) {
                        consumer.consume(buf, read);
                        frames += read;
                        if ((frames / chunkBytes) % 250 == 0) { // ~every 5 s of audio
                            Log.d(TAG, "capturer: streamed " + (frames / (mActualSampleRate * mActualChannels * 2)) + " s of audio");
                        }
                    } else if (read < 0) {
                        Log.e(TAG, "capturer: read() error " + read);
                        break;
                    }
                }
                Log.i(TAG, "capturer: read loop exited");
            }, "AosAudioCapturer");
            mReadThread.setDaemon(true);
            mReadThread.start();
            return true;
        } catch (Exception e) {
            Log.e(TAG, "capturer: failed to start: " + e, e);
            stop();
            return false;
        }
    }

    public void stop() {
        mRunning = false;
        if (mReadThread != null) {
            try {
                mReadThread.join(500);
            } catch (InterruptedException ignored) {
            }
            mReadThread = null;
        }
        if (mRecord != null) {
            try {
                mRecord.stop();
            } catch (IllegalStateException ignored) {
            }
            mRecord.release();
            mRecord = null;
            Log.i(TAG, "capturer: stopped");
        }
    }

    public static boolean isSupported() {
        return Build.VERSION.SDK_INT >= 29;
    }
}