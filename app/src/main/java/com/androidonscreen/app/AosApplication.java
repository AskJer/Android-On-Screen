/*
 * Android-On-Screen — Application entry point.
 *
 * Copyright (C) 2024-2025 Android-On-Screen contributors
 * SPDX-License-Identifier: GPL-2.0-only
 */
package com.androidonscreen.app;

import android.app.Application;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Installs a file-backed uncaught-exception reporter.
 *
 * Motivation: on some test hardware (Android 7, LG X210) the logd daemon is
 * broken and logcat returns nothing, and older devices have tiny logcat
 * buffers. Without logcat, crashes are undiagnosable from the host. Every
 * uncaught exception is therefore appended (with timestamp and thread name)
 * to {@code filesDir/crash-log.txt} before being delegated to the previous
 * handler so the platform still gets to report it normally.
 *
 * Read the file with:
 *   adb shell run-as com.androidonscreen.app cat files/crash-log.txt
 */
public class AosApplication extends Application {
    private static final String TAG = "AOS-Crash";

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "AosApplication onCreate — crash reporter installed");
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            Log.e(TAG, "uncaught exception on thread " + thread.getName(), throwable);
            writeCrashFile(thread.getName(), throwable);
            if (prev != null) {
                prev.uncaughtException(thread, throwable);
            }
        });
    }

    private void writeCrashFile(String threadName, Throwable t) {
        File f = new File(getFilesDir(), "crash-log.txt");
        try (PrintWriter w = new PrintWriter(new FileWriter(f, true))) {
            w.append("==== crash ")
                    .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                            .format(new Date()))
                    .append(" thread=").append(threadName).append(" ====\n");
            t.printStackTrace(w);
            w.flush();
        } catch (IOException io) {
            Log.e(TAG, "failed to write crash file", io);
        }
    }
}