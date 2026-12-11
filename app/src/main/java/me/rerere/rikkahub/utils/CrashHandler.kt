package me.rerere.rikkahub.utils

import android.content.Context
import android.util.Log
import androidx.core.content.edit

private const val TAG = "CrashHandler"
private const val PREFS_NAME = "crash_handler"
private const val KEY_CRASHED = "crashed"
private const val KEY_STACKTRACE = "stacktrace"
private const val KEY_IS_OOM = "is_oom"
private const val MAX_STACKTRACE_LENGTH = 8000

object CrashHandler {
    fun install(context: Context) {
        val appContext = context.applicationContext
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e(TAG, "Uncaught exception on thread ${thread.name}", throwable)
            markCrashed(appContext, thread, throwable)
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    fun hasCrashed(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CRASHED, false)
    }

    fun isOom(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_IS_OOM, false)
    }

    fun getStackTrace(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_STACKTRACE, null)
    }

    fun clearCrashed(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit { remove(KEY_CRASHED).remove(KEY_STACKTRACE).remove(KEY_IS_OOM) }
    }

    private fun isOutOfMemory(throwable: Throwable): Boolean {
        var current: Throwable? = throwable
        var depth = 0
        while (current != null && depth++ < 8) {
            if (current is OutOfMemoryError) return true
            current = current.cause
        }
        return false
    }

    /**
     * 崩溃现场通常已经没有堆内存可分配，所以分两步写：
     * 1. 先只写 `crashed` 标记和一个极短的摘要（几乎不分配），这一步失败才算真的没救；
     * 2. 再尝试写完整栈，失败也不影响第 1 步已经落盘的标记。
     *
     * 旧实现是先 `stackTraceToString()` 拼出 8000 字符再一次性写入——OOM 时那一步自己就会再抛 OOM，
     * 结果 `crashed` 标记根本没写上，下次启动照常进应用，形成「无限 OOM 但不计入崩溃」。
     */
    private fun markCrashed(context: Context, thread: Thread, throwable: Throwable) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val oom = isOutOfMemory(throwable)

        runCatching {
            prefs.edit(commit = true) {
                putBoolean(KEY_CRASHED, true)
                putBoolean(KEY_IS_OOM, oom)
                // 摘要只取类名 + 线程名，长度有硬上限，避免在这里分配大对象
                val short = "${thread.name}: ${throwable.javaClass.name}"
                putString(KEY_STACKTRACE, short.take(200))
            }
        }.onFailure { Log.e(TAG, "failed to write minimal crash marker", it) }

        if (oom) {
            // OOM 时不要再尝试构造完整栈：既写不进去，也没必要
            return
        }

        runCatching {
            val stackTrace = buildString {
                appendLine("Thread: ${thread.name}")
                appendLine(throwable.stackTraceToString())
            }.take(MAX_STACKTRACE_LENGTH)
            prefs.edit(commit = true) { putString(KEY_STACKTRACE, stackTrace) }
        }.onFailure { Log.e(TAG, "failed to write full stack trace", it) }
    }
}
