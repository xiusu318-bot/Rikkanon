package me.rerere.rikkahub.utils

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 逃生出口与启动健康度。
 *
 * 刻意**完全独立于 DataStore**（自己的 SharedPreferences）：设置文件整体损坏时，
 * 「关插件 / 关界面自定义 / 进最小模式」这些开关必须仍然可用，否则逃生出口会跟着一起坏掉。
 *
 * 解决的问题：`CrashHandler` 只能看见「未捕获的 Java 异常」。ANR、原生崩溃（PRoot / Pine hook / jlatexmath）、
 * 低内存被杀、过度占用资源被杀**都不会抛异常**，进程直接消失，`crashed` 标记永远写不上，
 * 于是每次启动都照常进应用、照常打开那条毒会话，形成「无限卡死 / 无限 OOM 但不计入崩溃」。
 *
 * 这里用三条互相独立的信号兜底：
 * 1. [onLaunchStart] 的 in-progress 心跳：上一次启动没走到 [markHealthy] 就消失了 = 一次坏启动；
 * 2. Android 11+ 的 [ApplicationExitInfo]：系统记录的退出原因（ANR / 原生崩溃 / 低内存 / 过度占用资源）；
 * 3. 主线程看门狗 [startWatchdog]：在进程被系统杀死之前，先把「主线程卡住」记下来。
 *
 * 所有写入都只用 `commit()` 且只写很小的值：崩溃 / OOM 状态下没有堆内存可分配，
 * 任何 `stackTraceToString()` 之类的操作都会让标记写不进去。
 */
object LaunchGuard {
    private const val TAG = "LaunchGuard"
    private const val PREFS = "escape_hatch"

    private const val KEY_IN_PROGRESS = "launch_in_progress"
    private const val KEY_STARTED_AT = "launch_started_at"
    private const val KEY_HEALTHY_AT = "last_healthy_at"
    private const val KEY_BAD_COUNT = "bad_launch_count"
    private const val KEY_LAST_EXIT_REASON = "last_exit_reason"
    private const val KEY_LAST_EXIT_DESC = "last_exit_desc"
    private const val KEY_DISABLE_PLUGINS = "force_disable_plugins"
    private const val KEY_DISABLE_CUSTOM_UI = "force_disable_custom_ui"
    private const val KEY_SETTINGS_FAILED = "settings_load_failed"
    private const val KEY_QUARANTINE = "quarantined_conversations"
    private const val KEY_OPENED_CONVERSATION = "last_opened_conversation"
    private const val KEY_STALL_COUNT = "stall_count"
    private const val KEY_STALL_MAX_MS = "stall_max_ms"

    // ---- 用户在「设置 → 偏好 → 启动健康度与逃生出口」里的选择，镜像到这里 ----
    // 启动时 SettingsStore 还不存在（Koin 之前），而且设置文件本身可能已损坏，
    // 所以逃生出口一律只读这个 SharedPreferences，Settings 加载成功后再由 syncFromSettings 同步过来。
    private const val KEY_USER_ENABLED = "user_enable_guard"
    private const val KEY_USER_WATCHDOG = "user_enable_watchdog"
    private const val KEY_USER_AUTO_MINIMAL = "user_auto_minimal_mode"
    private const val KEY_USER_STALL_TIMEOUT_MS = "user_stall_timeout_ms"
    private const val KEY_USER_BAD_THRESHOLD = "user_bad_launch_threshold"

    /** 整个逃生出口的总闸。为 true 时连 CrashHandler 都不装、不跳安全模式，等于这套东西不存在。 */
    private const val KEY_HATCH_DISABLED = "hatch_disabled"

    /**
     * 逃生出口是否被彻底关闭。
     *
     * 关闭后的效果：应用入口不装 [CrashHandler]、不跑看门狗、不做健康判定，
     * 主界面不再拦去安全模式。等于回到上游 RikkaHub 的行为。
     *
     * 刻意**不**受影响的是那些「bug 修复」而非逃生机制的部分：
     * 设置读取失败降级（不再 halt）、坏字段容错、`coerceInputValues`、LaTeX 防线。
     */
    fun isHatchDisabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HATCH_DISABLED, false)

    /**
     * 彻底关闭 / 重新开启逃生出口。
     *
     * 关闭后安全模式页面就进不去了（它 `exported=false`，只有主界面会跳它），
     * 所以要留一个能重新打开的入口：设置页、诊断模式 Tab 4，或者 root 改 `escape_hatch.xml`。
     */
    fun setHatchDisabled(context: Context, disabled: Boolean) {
        prefs(context).edit(commit = true) { putBoolean(KEY_HATCH_DISABLED, disabled) }
        if (disabled) {
            // 顺手清掉残留状态，免得重新打开时拿旧数据误判
            prefs(context).edit(commit = true) {
                putInt(KEY_BAD_COUNT, 0)
                putInt(KEY_STALL_COUNT, 0)
                putLong(KEY_STALL_MAX_MS, 0L)
                putBoolean(KEY_IN_PROGRESS, false)
                putBoolean(KEY_DISABLE_PLUGINS, false)
                putBoolean(KEY_DISABLE_CUSTOM_UI, false)
            }
        }
    }

    /** 连续这么多次坏启动就自动进最小模式（可在设置里改）。 */
    const val BAD_LAUNCH_THRESHOLD = 2

    /** 主线程多久没响应算一次卡顿。默认 10s：冷启动时主线程本来就可能连续阻塞几秒。 */
    private const val STALL_TIMEOUT_MS = 10_000L

    /** 主界面稳定跑满这么久才算一次健康启动（见 RikkaHubApp）。 */
    const val HEALTHY_WINDOW_MS = 15_000L

    /** 隔离名单上限：超出时丢弃最早加入的。 */
    private const val QUARANTINE_MAX = 20

    private const val WATCHDOG_PERIOD_MS = 2_000L
    private const val DESC_MAX_LENGTH = 300

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- 用户开关（镜像自 Settings）

    /**
     * Settings 加载成功后调用，把用户在设置里的选择镜像到 escape_hatch。
     * 在这之前 LaunchGuard 用内置默认值。
     */
    fun syncFromSettings(
        context: Context,
        enabled: Boolean,
        watchdog: Boolean,
        autoMinimalMode: Boolean,
        stallTimeoutSec: Int,
        badLaunchThreshold: Int,
    ) {
        val p = prefs(context)
        val timeoutMs = stallTimeoutSec.coerceIn(3, 60) * 1000L
        val threshold = badLaunchThreshold.coerceIn(1, 10)
        // settingsFlow 每次 update 都发射，拖滑块时每秒几十次。值没变就不写盘，
        // 否则每次发射都 commit() 同步 fsync 是白给的开销。
        if (p.getBoolean(KEY_USER_ENABLED, true) == enabled &&
            p.getBoolean(KEY_USER_WATCHDOG, false) == watchdog &&
            p.getBoolean(KEY_USER_AUTO_MINIMAL, true) == autoMinimalMode &&
            p.getLong(KEY_USER_STALL_TIMEOUT_MS, STALL_TIMEOUT_MS) == timeoutMs &&
            p.getInt(KEY_USER_BAD_THRESHOLD, BAD_LAUNCH_THRESHOLD) == threshold
        ) {
            return
        }
        // apply() 异步写：这些是用户偏好，下次启动才读，不需要同步落盘
        p.edit {
            putBoolean(KEY_USER_ENABLED, enabled)
            putBoolean(KEY_USER_WATCHDOG, watchdog)
            putBoolean(KEY_USER_AUTO_MINIMAL, autoMinimalMode)
            putLong(KEY_USER_STALL_TIMEOUT_MS, timeoutMs)
            putInt(KEY_USER_BAD_THRESHOLD, threshold)
        }
    }

    /** 整个启动健康度检测的总开关。关掉后不记坏启动、不跑看门狗、不自动进最小模式。 */
    fun isEnabled(context: Context): Boolean =
        !isHatchDisabled(context) && prefs(context).getBoolean(KEY_USER_ENABLED, true)

    /**
     * 立即生效地开关整个检测。
     *
     * 安全模式里用：用户想彻底退出这套机制时，不必先去设置页（App 一启动就崩的话也进不去）。
     * 写的是 escape_hatch 里的镜像值，所以下次 [syncFromSettings] 之前都有效；
     * 调用方应当同时把 Settings 里的 [Settings.enableLaunchGuard] 也改掉，否则会被覆盖回去。
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit(commit = true) { putBoolean(KEY_USER_ENABLED, enabled) }
    }

    /** 看门狗默认关闭：它只是诊断工具，不参与「启动是否健康」的判定。 */
    private fun watchdogEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_USER_WATCHDOG, false)

    private fun autoMinimalModeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_USER_AUTO_MINIMAL, true)

    private fun stallTimeoutMs(context: Context): Long =
        prefs(context).getLong(KEY_USER_STALL_TIMEOUT_MS, STALL_TIMEOUT_MS)

    private fun badLaunchThreshold(context: Context): Int =
        prefs(context).getInt(KEY_USER_BAD_THRESHOLD, BAD_LAUNCH_THRESHOLD)

    // ---------------------------------------------------------------- 启动生命周期

    /**
     * 在 `Application.onCreate` 最开头调用。返回本次启动是否应当直接进最小模式。
     *
     * 上一次启动若没走到 [markHealthy] 就消失（ANR 被杀 / OOM 被杀 / 原生崩溃 / 闪退），
     * 计一次坏启动；连续达到 [BAD_LAUNCH_THRESHOLD] 就自动打开最小模式。
     */
    fun onLaunchStart(context: Context): Boolean {
        val p = prefs(context)
        if (!isEnabled(context)) {
            // 用户关掉了整个检测：什么都不记，只保留「逃生开关仍可手动用」的能力
            Log.i(TAG, "launch guard disabled by user, skipping health tracking")
            return false
        }
        val wasInProgress = p.getBoolean(KEY_IN_PROGRESS, false)
        // 同步读上次退出原因：它决定要不要进最小模式，不能推迟到后台线程。
        // binder 调用几毫秒，换来「用户划掉 / 后台冻结被杀不算坏启动」的准确性。
        val exitReason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { readPreviousExitReason(context.applicationContext) }
                .onFailure { Log.w(TAG, "readPreviousExitReason failed", it) }
                .getOrNull()
        } else {
            null
        }
        var badCount = p.getInt(KEY_BAD_COUNT, 0)
        // 关键：进程消失只是必要条件，必须叠加「退出原因是坏的」。
        // 只看「有没有活过健康窗口」会把用户主动划掉、后台被冻结 / 回收都算成坏启动。
        if (wasInProgress && isBadExitReason(exitReason)) {
            badCount += 1
            Log.w(TAG, "bad launch #$badCount, previous exit reason=${exitReasonName(exitReason)}")
            // 上次打开的那条会话是本次坏启动的头号嫌疑：隔离它，下次不再自动打开
            p.getString(KEY_OPENED_CONVERSATION, null)?.let { quarantine(context, it) }
        } else if (wasInProgress) {
            Log.i(TAG, "previous launch ended early but not badly (reason=${exitReasonName(exitReason)})")
        }
        val now = System.currentTimeMillis()
        p.edit(commit = true) {
            putBoolean(KEY_IN_PROGRESS, true)
            putLong(KEY_STARTED_AT, now)
            putInt(KEY_BAD_COUNT, badCount)
            putInt(KEY_STALL_COUNT, 0)
            putLong(KEY_STALL_MAX_MS, 0L)
        }
        if (badCount >= badLaunchThreshold(context) && autoMinimalModeEnabled(context)) {
            Log.w(TAG, "bad launch count reached threshold, minimal mode will be offered")
        }
        return shouldEnterMinimalMode(context)
    }

    /**
     * 上次的退出原因算不算「启动有问题」。
     *
     * 只有真正说明「这次启动炸了」的原因才算：ANR / 崩溃 / 原生崩溃 / 被信号杀死。
     *
     * 刻意**不算**的：
     * - `USER_REQUESTED`：用户自己划掉的
     * - `FREEZER`（API 33+）：系统冻结后台进程
     * - `LOW_MEMORY`：后台被内存回收杀掉是常态
     * - `EXCESSIVE_RESOURCE_USAGE`：这个 App 有工作区 / PRoot / 后台服务，挂后台久了
     *   被系统以「资源占用过多」杀掉是可能的，算成坏启动会误判
     * - `PACKAGE_UPDATED` / `PERMISSION_CHANGE`：系统行为
     * - `UNKNOWN` 以及任何未来新增的原因：保守处理，宁可漏判也不误判
     * - `null`：Android 11 以下拿不到 `ApplicationExitInfo`，此时只靠 CrashHandler + 看门狗 + 手动安全模式
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun isBadExitReason(reason: Int?): Boolean = when (reason) {
        null -> false
        ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_SIGNALED,
        -> true

        else -> false
    }

    private fun exitReasonName(reason: Int?): String = when (reason) {
        null -> "unknown(no exit info)"
        else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) exitReasonNameApi30(reason) else "reason_$reason"
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun exitReasonNameApi30(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resource_usage"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user_requested"
        ApplicationExitInfo.REASON_UNKNOWN -> "unknown"
        else -> "reason_$reason"
    }

    /** 主界面稳定运行一段时间后调用：本次启动算健康，清掉 in-progress 与坏启动计数。 */
    fun markHealthy(context: Context) {
        // 看门狗只负责判断「这次启动健不健康」，判定健康后立刻停掉：
        // 之后每 2s 唤醒一次主线程是纯开销。会话中途的 ANR 由 ApplicationExitInfo 兜底
        // （它按 lastHealthyAt 过滤，能看到健康之后发生的退出）。
        stopWatchdog()
        prefs(context).edit(commit = true) {
            putBoolean(KEY_IN_PROGRESS, false)
            putLong(KEY_HEALTHY_AT, System.currentTimeMillis())
            putInt(KEY_BAD_COUNT, 0)
            putInt(KEY_STALL_COUNT, 0)
        }
    }

    /**
     * 要不要在这次启动时把用户拦到安全模式。
     *
     * 纯由「连续坏启动次数」决定，**不再有「永久强制弹」的标记**：那种标记一旦被写上，
     * 就只有「重置全部设置」能清，而安全模式里的按钮又能写它，形成循环。
     */
    fun shouldEnterMinimalMode(context: Context): Boolean {
        if (!isEnabled(context) || !autoMinimalModeEnabled(context)) return false
        return prefs(context).getInt(KEY_BAD_COUNT, 0) >= badLaunchThreshold(context)
    }

    /**
     * 打开「跳过插件与界面自定义」的降级。**不涉及「是否弹安全模式」**，
     * 那个由 [dismissSafeModePrompt] 单独处理。
     */
    fun enterMinimalMode(context: Context) {
        prefs(context).edit(commit = true) {
            putBoolean(KEY_DISABLE_PLUGINS, true)
            putBoolean(KEY_DISABLE_CUSTOM_UI, true)
        }
    }

    /**
     * 用户已经在安全模式里做过选择了：不再拦他。
     *
     * 只清「坏启动计数」和「启动中」标记，**保留**他刚设的降级开关
     * （点「只关插件与界面自定义后进入」就是要带着降级进去，不能顺手把插件恢复）。
     */
    fun dismissSafeModePrompt(context: Context) {
        prefs(context).edit(commit = true) {
            putInt(KEY_BAD_COUNT, 0)
            putBoolean(KEY_IN_PROGRESS, false)
            putLong(KEY_HEALTHY_AT, System.currentTimeMillis())
        }
    }

    /** 彻底恢复：清掉降级开关和坏启动计数（设置页的「解除隔离并退出最小模式」用）。 */
    fun leaveMinimalMode(context: Context) {
        prefs(context).edit(commit = true) {
            putBoolean(KEY_DISABLE_PLUGINS, false)
            putBoolean(KEY_DISABLE_CUSTOM_UI, false)
            putInt(KEY_BAD_COUNT, 0)
            putBoolean(KEY_IN_PROGRESS, false)
            putLong(KEY_HEALTHY_AT, System.currentTimeMillis())
        }
    }

    // ---------------------------------------------------------------- 各模块的强制开关

    /** 启动时是否要跳过插件加载（最小模式或用户手动关掉）。 */
    fun forceDisablePlugins(context: Context): Boolean = prefs(context).getBoolean(KEY_DISABLE_PLUGINS, false)

    fun setForceDisablePlugins(context: Context, disabled: Boolean) {
        prefs(context).edit(commit = true) { putBoolean(KEY_DISABLE_PLUGINS, disabled) }
    }

    /** 启动时是否要跳过界面自定义（最小模式或用户手动关掉）。 */
    fun forceDisableCustomUi(context: Context): Boolean = prefs(context).getBoolean(KEY_DISABLE_CUSTOM_UI, false)

    fun setForceDisableCustomUi(context: Context, disabled: Boolean) {
        prefs(context).edit(commit = true) { putBoolean(KEY_DISABLE_CUSTOM_UI, disabled) }
    }

    // ---------------------------------------------------------------- 设置读取失败

    fun setSettingsLoadFailed(context: Context, failed: Boolean) {
        prefs(context).edit(commit = true) { putBoolean(KEY_SETTINGS_FAILED, failed) }
    }

    fun settingsLoadFailed(context: Context): Boolean = prefs(context).getBoolean(KEY_SETTINGS_FAILED, false)

    // ---------------------------------------------------------------- 毒会话隔离

    /** 记录本次启动实际打开的会话 id，坏启动时用它做自动隔离。 */
    fun noteOpenedConversation(context: Context, conversationId: String?) {
        prefs(context).edit(commit = true) {
            if (conversationId == null) remove(KEY_OPENED_CONVERSATION) else putString(KEY_OPENED_CONVERSATION, conversationId)
        }
    }

    fun quarantine(context: Context, conversationId: String) {
        val p = prefs(context)
        val current = quarantinedConversations(context)
        if (conversationId in current) return
        // 上限：超出时丢弃最早加入的。用换行分隔的字符串而不是 StringSet，因为
        // getStringSet 返回的集合不保证插入顺序，没法做 FIFO 淘汰。
        val updated = (current + conversationId).takeLast(QUARANTINE_MAX)
        p.edit(commit = true) { putString(KEY_QUARANTINE, updated.joinToString("\n")) }
        Log.w(TAG, "quarantined conversation $conversationId")
    }

    /**
     * 对话被删除时从隔离名单移除。
     *
     * 否则名单会攒下一堆已经不存在了的 UUID。删对话的路径（`ChatVM.deleteConversation`）应当调用它。
     */
    fun unquarantine(context: Context, conversationId: String) {
        val p = prefs(context)
        val current = quarantinedConversations(context)
        if (conversationId !in current) return
        p.edit(commit = true) { putString(KEY_QUARANTINE, (current - conversationId).joinToString("\n")) }
    }

    fun isQuarantined(context: Context, conversationId: String?): Boolean {
        if (conversationId == null) return false
        return conversationId in quarantinedConversations(context)
    }

    fun clearQuarantine(context: Context) {
        prefs(context).edit(commit = true) { remove(KEY_QUARANTINE) }
    }

    /** 按加入顺序返回；用换行分隔的字符串存储（StringSet 不保证插入顺序）。 */
    fun quarantinedConversations(context: Context): List<String> =
        prefs(context).getString(KEY_QUARANTINE, null)
            ?.split("\n")
            ?.filter { it.isNotBlank() }
            ?: emptyList()

    // ---------------------------------------------------------------- 退出原因（Android 11+）

    @RequiresApi(Build.VERSION_CODES.R)
    private fun readPreviousExitReason(context: Context): Int? {
        val p = prefs(context)
        val since = p.getLong(KEY_HEALTHY_AT, 0L)
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
        val history = am.getHistoricalProcessExitReasons(context.packageName, 0, 8)
        // 只认「上次健康之后」发生的退出，避免把很久以前的崩溃反复算进来
        val last = history.firstOrNull { it.timestamp > since } ?: return null
        p.edit(commit = true) {
            putString(KEY_LAST_EXIT_REASON, exitReasonNameApi30(last.reason))
            putString(KEY_LAST_EXIT_DESC, last.description?.take(DESC_MAX_LENGTH) ?: "")
        }
        return last.reason
    }

    /** 给安全模式界面看的一句话说明。 */
    fun summary(context: Context): String {
        val p = prefs(context)
        val parts = buildList {
            p.getString(KEY_LAST_EXIT_REASON, null)?.let { add("上次退出原因：$it") }
            p.getString(KEY_LAST_EXIT_DESC, null)?.takeIf { it.isNotBlank() }?.let { add(it) }
            val bad = p.getInt(KEY_BAD_COUNT, 0)
            if (bad > 0) add("连续坏启动：$bad 次")
            val stalls = p.getInt(KEY_STALL_COUNT, 0)
            if (stalls > 0) add("主线程卡顿：$stalls 次（最长 ${p.getLong(KEY_STALL_MAX_MS, 0L) / 1000} 秒）")
            val quarantined = quarantinedConversations(context)
            if (quarantined.isNotEmpty()) add("已隔离会话：${quarantined.size} 个")
            if (p.getBoolean(KEY_SETTINGS_FAILED, false)) add("设置读取失败：已临时使用默认设置")
        }
        return if (parts.isEmpty()) "没有记录到异常" else parts.joinToString("\n")
    }

    // ---------------------------------------------------------------- 设置内提醒

    enum class AlertLevel { Warning, Error }

    /** 一条设置内提醒。UI 负责把它渲染成醒目的提示卡。 */
    data class Alert(
        val level: AlertLevel,
        val title: String,
        val detail: String,
        /** 提醒的唯一标识，用于「忽略」后不再提示 */
        val id: String,
    )

    /**
     * 需要在设置里提醒用户的事项。
     *
     * 看门狗只是诊断工具，所以它的提醒是 [AlertLevel.Warning]：告诉用户「主线程卡过」，
     * 但不采取任何动作，也不影响坏启动判定。
     */
    fun alerts(context: Context): List<Alert> {
        // 总开关关掉后不再提醒：历史记录还留在 escape_hatch 里，但用户既然关了检测，
        // 就不该再在设置里被这些旧数据打扰。
        if (!isEnabled(context)) return emptyList()
        val p = prefs(context)
        val result = mutableListOf<Alert>()

        val stalls = p.getInt(KEY_STALL_COUNT, 0)
        if (stalls > 0) {
            val maxMs = p.getLong(KEY_STALL_MAX_MS, 0L)
            result += Alert(
                level = AlertLevel.Warning,
                title = "检测到主线程卡顿 $stalls 次",
                detail = "最长一次卡了 ${maxMs / 1000} 秒。说明启动阶段有耗时过长的操作" +
                    "（常见原因：超长消息排版、LaTeX 公式解析、大量插件初始化）。",
                id = "stall",
            )
        }

        val bad = p.getInt(KEY_BAD_COUNT, 0)
        if (bad > 0) {
            val reason = p.getString(KEY_LAST_EXIT_REASON, null) ?: "未知"
            result += Alert(
                level = AlertLevel.Error,
                title = "连续 $bad 次启动异常",
                detail = "上次退出原因：$reason。已自动跳过插件和主题加载。",
                id = "bad_launch",
            )
        }

        val quarantined = quarantinedConversations(context)
        if (quarantined.isNotEmpty()) {
            result += Alert(
                level = AlertLevel.Warning,
                title = "已隔离 ${quarantined.size} 个会话",
                detail = "这些会话在打开时发生过启动异常，已不再自动打开。可以在下方解除隔离。",
                id = "quarantine",
            )
        }

        if (p.getBoolean(KEY_SETTINGS_FAILED, false)) {
            result += Alert(
                level = AlertLevel.Error,
                title = "设置读取失败，已临时使用默认设置",
                detail = "原设置文件已另存为 settings.corrupt-<时间戳>，可以导出抢救。",
                id = "settings_failed",
            )
        }

        return result.filterNot { it.id in dismissedAlerts(context) }
    }

    private const val KEY_DISMISSED_ALERTS = "dismissed_alerts"

    fun dismissAlert(context: Context, id: String) {
        val p = prefs(context)
        val current = p.getStringSet(KEY_DISMISSED_ALERTS, emptySet()).orEmpty()
        p.edit(commit = true) { putStringSet(KEY_DISMISSED_ALERTS, current + id) }
    }

    fun dismissedAlerts(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_DISMISSED_ALERTS, emptySet()).orEmpty()

    fun clearDismissedAlerts(context: Context) {
        prefs(context).edit(commit = true) { remove(KEY_DISMISSED_ALERTS) }
    }

    /** 有没有需要提醒的事项（给「偏好设置」入口打标记用）。 */
    fun hasAlerts(context: Context): Boolean = alerts(context).isNotEmpty()

    // ---------------------------------------------------------------- 即时提醒（Snackbar）

    private const val ALERT_COOLDOWN_MS = 30_000L

    @Volatile
    private var lastAlertEmitAt = 0L

    private val _alertEvents = MutableSharedFlow<Alert>(extraBufferCapacity = 4)

    /** 看门狗检测到卡顿时发出，UI 层弹 Snackbar 带「查看」动作跳到安全设置页。 */
    val alertEvents: SharedFlow<Alert> = _alertEvents.asSharedFlow()

    private fun tryEmitAlert(alert: Alert) {
        val now = SystemClock.uptimeMillis()
        // 冷却：主线程反复卡顿时不要刷屏
        if (now - lastAlertEmitAt < ALERT_COOLDOWN_MS) return
        lastAlertEmitAt = now
        _alertEvents.tryEmit(alert)
    }

    // ---------------------------------------------------------------- 主线程看门狗

    @Volatile
    private var lastBeatUptime = 0L

    @Volatile
    private var watchdogRunning = false

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private val beatRunnable = Runnable { lastBeatUptime = SystemClock.uptimeMillis() }

    /**
     * 主线程看门狗：每 [WATCHDOG_PERIOD_MS] 往主线程投一次心跳，
     * 超过 [STALL_TIMEOUT_MS] 没回来就记一次卡顿。
     *
     * 只写 int / long，**不构造任何字符串或栈信息**：ANR 现场通常堆内存已经很紧，
     * 写不进去的标记等于没有标记。
     */
    fun startWatchdog(context: Context) {
        if (watchdogRunning) return
        if (!isEnabled(context) || !watchdogEnabled(context)) {
            Log.i(TAG, "watchdog disabled, not starting")
            return
        }
        watchdogRunning = true
        val appContext = context.applicationContext
        val timeoutMs = stallTimeoutMs(appContext)
        lastBeatUptime = SystemClock.uptimeMillis()
        Thread({
            var reportedForThisStall = false
            while (watchdogRunning) {
                try {
                    Thread.sleep(WATCHDOG_PERIOD_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                mainHandler.post(beatRunnable)
                val stalledFor = SystemClock.uptimeMillis() - lastBeatUptime
                if (stalledFor < timeoutMs) {
                    reportedForThisStall = false
                    continue
                }
                if (reportedForThisStall) continue
                reportedForThisStall = true
                // 纯诊断：只记次数和最长时长，供「设置 → 启动健康度与逃生出口」里查看。
                // 刻意**不**改 bad_launch_count、**不**隔离会话：卡死是否算「启动有问题」
                // 完全交给系统记录的退出原因判定，看门狗只负责提醒。
                val p = prefs(appContext)
                val count = p.getInt(KEY_STALL_COUNT, 0) + 1
                val maxMs = maxOf(p.getLong(KEY_STALL_MAX_MS, 0L), stalledFor)
                p.edit(commit = true) {
                    putInt(KEY_STALL_COUNT, count)
                    putLong(KEY_STALL_MAX_MS, maxMs)
                }
                Log.w(TAG, "main thread stalled ${stalledFor}ms (count=$count)")
                // 主动提醒：弹 Snackbar，用户点「查看」直达安全设置页。
                // 只是引导去看，不做任何自动动作。
                tryEmitAlert(
                    Alert(
                        level = AlertLevel.Warning,
                        title = "检测到主线程卡顿 ${stalledFor / 1000} 秒",
                        detail = "启动阶段有耗时过长的操作。",
                        id = "stall",
                    )
                )
            }
        }, "launch-guard-watchdog").apply {
            isDaemon = true
            start()
        }
    }

    fun stopWatchdog() {
        watchdogRunning = false
    }

    // ---------------------------------------------------------------- 内存压力

    /**
     * [android.content.ComponentCallbacks2.onTrimMemory] 里调用。
     *
     * 目前只记日志，不落盘也不显示：内存告急还没有对应的降级动作，告诉用户「系统曾要求释放内存」
     * 也没有可操作性。保留这个入口是为了将来做「高压时清 Markdown / LaTeX 缓存」时能直接接上。
     */
    fun noteMemoryPressure(context: Context, level: Int) {
        // 每次切后台都会来，不算内存压力
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        Log.d(TAG, "onTrimMemory level=$level")
    }
}
