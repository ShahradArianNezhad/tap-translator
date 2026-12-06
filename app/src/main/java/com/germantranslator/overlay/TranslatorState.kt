package com.germantranslator.overlay

import android.content.Context

internal object TranslatorState {
    private const val PREFS_NAME = "translator_state"
    private const val KEY_RUNNING = "service_running"
    private const val KEY_CAPTURE_READY = "capture_ready"

    fun isRunning(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_RUNNING, false)

    fun isCaptureReady(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CAPTURE_READY, false)

    fun setRunning(context: Context, running: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_RUNNING, running)
            .apply()
    }

    fun setCaptureReady(context: Context, ready: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CAPTURE_READY, ready)
            .apply()
    }
}
