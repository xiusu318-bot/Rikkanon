package me.rerere.ai.util

import android.util.Log
import me.rerere.ai.BuildConfig

internal inline fun debugLogI(tag: String, message: () -> String) {
    if (BuildConfig.DEBUG) {
        Log.i(tag, message())
    }
}

internal inline fun debugLogD(tag: String, message: () -> String) {
    if (BuildConfig.DEBUG) {
        Log.d(tag, message())
    }
}
