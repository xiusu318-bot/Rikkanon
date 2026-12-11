package me.rerere.rikkahub.ui.pages.extensions.workspace

import android.content.Context
import android.util.Log
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.workspace.WorkspaceManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class WorkspaceTerminalTabInfo(
    val id: Long,
    val number: Int,
    val title: String?,
    val finished: Boolean,
    val shellPid: Int,
    val foregroundPgid: Int?,
    val foregroundCommand: String? = null,
    val isAtPrompt: Boolean,
    val screenPreview: String = "",
)

data class WorkspaceTerminalInteractResult(
    val id: Long,
    val number: Int,
    val title: String?,
    // "prompt_ready" | "running_or_waiting_input" | "exited_and_closed" | "killed" | "killed_all" |
    // "input_not_accepted" | "wait_cancelled"
    val status: String,
    val isAtPrompt: Boolean,
    val shellPid: Int,
    val foregroundPgid: Int?,
    val foregroundCommand: String? = null,
    val incrementalOutput: String,
    val screenSnapshot: String,
    val timedOut: Boolean,
    val activeSessionsCount: Int = 0,
    /** 本次等待是否被外部取消（用户停止 / 上级代理 stop / 调用被取消） */
    val cancelled: Boolean = false,
    /** 本次调用从开始到返回一共花了多久 */
    val waitedMs: Long = 0L,
    /** 返回时距离终端最后一次产生输出过去了多久 */
    val idleMs: Long = 0L,
    /** 返回时终端里是否还有前台命令在跑（没回到提示符、也没退出） */
    val stillRunning: Boolean = false,
)

/**
 * Owns workspace terminal sessions independently from the terminal page lifecycle.
 *
 * A page only attaches a [com.termux.view.TerminalView] to the selected tab. Navigating away
 * therefore keeps every shell and its screen buffer alive; a session is finished only when its
 * tab is explicitly closed (or the shell exits by itself).
 *
 * Both the UI terminal page and the AI `workspace_terminal` tool share this manager keyed only by
 * workspace [root] and unique tab [WorkspaceTerminalTab.id].
 */
class WorkspaceTerminalSessionManager internal constructor(
    context: Context,
    private val appScope: AppScope,
    private val workspaceManager: WorkspaceManager,
    private val workspaceRepository: WorkspaceRepository,
) {
    private val appContext = context.applicationContext
    private val workspaceStates = MutableStateFlow<Map<String, WorkspaceTerminalTabsState>>(emptyMap())
    internal val allWorkspaceStates: StateFlow<Map<String, WorkspaceTerminalTabsState>> = workspaceStates.asStateFlow()
    private val nextTabId = AtomicLong(1)
    private val creationJobs = mutableMapOf<String, Job>()
    private val creationMutex = Mutex()
    private val tabCursors = ConcurrentHashMap<Long, Int>()
    private val tabTailAnchors = ConcurrentHashMap<Long, String>()

    /** 正在进行中的等待：token -> 等待句柄。外部取消时把句柄置位，等待循环下一次轮询就立刻收手。 */
    private val activeWaits = ConcurrentHashMap<Long, ActiveWait>()
    private val nextWaitToken = AtomicLong(1)

    /** 同一个终端同一时刻只允许一次调用，避免并发调用把增量游标 / 尾部锚点互相写坏。 */
    private val tabCallLocks = ConcurrentHashMap<Long, Mutex>()

    private class ActiveWait(
        val token: Long,
        val root: String,
        val workspaceId: String,
        val tabId: Long,
    ) {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)

        /** 外部取消时 complete，等待循环立刻醒来（不必等满一个轮询周期）。 */
        val wake = kotlinx.coroutines.CompletableDeferred<Unit>()
    }

    internal fun observeWorkspace(root: String): Flow<WorkspaceTerminalTabsState> =
        workspaceStates
            .map { states -> states[root] ?: WorkspaceTerminalTabsState() }
            .distinctUntilChanged()

    internal fun ensureSession(workspace: WorkspaceEntity) {
        launchCreateTab(workspace = workspace, onlyIfEmpty = true)
    }

    internal fun createTab(workspace: WorkspaceEntity) {
        launchCreateTab(workspace = workspace, onlyIfEmpty = false)
    }

    internal fun createTab(root: String, shellCompatibilityMode: Boolean) {
        appScope.launch {
            val workspace = workspaceRepository.getByRoot(root)
                ?: WorkspaceEntity(
                    id = root,
                    name = root,
                    root = root,
                    createdAt = 0L,
                    updatedAt = 0L,
                    shellCompatibilityMode = shellCompatibilityMode,
                )
            launchCreateTab(workspace = workspace, onlyIfEmpty = false)
        }
    }

    internal fun selectTab(root: String, tabId: Long) {
        updateState(root) { state ->
            if (state.tabs.none { it.id == tabId }) state else state.copy(selectedTabId = tabId)
        }
    }

    internal fun closeTab(root: String, tabId: Long) {
        var closedTab: WorkspaceTerminalTab? = null
        updateState(root) { state ->
            val closedIndex = state.tabs.indexOfFirst { it.id == tabId }
            if (closedIndex < 0) return@updateState state

            closedTab = state.tabs[closedIndex]
            val remainingTabs = state.tabs.filterNot { it.id == tabId }
            val selectedTabId = if (state.selectedTabId == tabId) {
                remainingTabs.getOrNull(closedIndex)?.id
                    ?: remainingTabs.getOrNull(closedIndex - 1)?.id
            } else {
                state.selectedTabId
            }
            state.copy(
                tabs = remainingTabs,
                selectedTabId = selectedTabId,
            )
        }

        tabCursors.remove(tabId)
        tabTailAnchors.remove(tabId)
        closedTab?.let { tab ->
            tab.client.terminalView = null
            appScope.launch(Dispatchers.IO) {
                tab.session.finishIfRunning()
            }
        }
    }

    private fun inspectTabState(tab: WorkspaceTerminalTab, previewLines: List<String>? = null): TerminalProcessTreeState {
        if (tab.finished || !tab.session.isRunning) {
            return TerminalProcessTreeState(
                prootPid = 0,
                shellPid = 0,
                foregroundPgid = null,
                foregroundCommand = null,
                isAtPrompt = false,
                processExited = true,
            )
        }
        // Transport is still starting on background thread (e.g. fork or SSH handshake in progress)
        if (!tab.session.isTransportStarted) {
            return TerminalProcessTreeState(
                prootPid = 0,
                shellPid = 0,
                foregroundPgid = null,
                foregroundCommand = null,
                isAtPrompt = false,
                processExited = false,
            )
        }
        val pid = runCatching { tab.session.pid }.getOrDefault(-1)
        if (pid > 0) {
            return inspectTerminalProcessTree(pid)
        }
        // Remote SSH transport (pid == -1): infer prompt readiness from screen tail & output idle state
        val lines = previewLines ?: readTranscript(tab.session)
            .lineSequence()
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }
            .toList()
        val lastLine = lines.lastOrNull()?.trim().orEmpty()
        val idleMs = System.currentTimeMillis() - tab.client.lastOutputAtMs.get()
        val looksLikePrompt = lastLine.endsWith("$") || lastLine.endsWith("#") || lastLine.endsWith("%") || lastLine.endsWith(">")
        return TerminalProcessTreeState(
            prootPid = -1,
            shellPid = -1,
            foregroundPgid = null,
            foregroundCommand = null,
            isAtPrompt = looksLikePrompt && idleMs >= 150L,
            processExited = false,
        )
    }

    /**
     * Returns a snapshot of all live terminal tabs currently open in [root].
     * Automatically cleans up any background tabs whose shell process has already exited.
     */
    fun listActiveTabs(root: String): List<WorkspaceTerminalTabInfo> {
        val state = currentState(root)
        val deadTabIds = mutableListOf<Long>()
        val result = buildList {
            state.tabs.forEach { tab ->
                val nonBlankLines = readTranscript(tab.session)
                    .lineSequence()
                    .map { it.trimEnd() }
                    .filter { it.isNotBlank() }
                    .toList()
                val tree = inspectTabState(tab, nonBlankLines)
                val exited = tab.finished || tree.processExited
                if (exited && tab.client.terminalView == null) {
                    deadTabIds += tab.id
                } else {
                    val previewLines = nonBlankLines.takeLast(6).joinToString("\n")
                    add(
                        WorkspaceTerminalTabInfo(
                            id = tab.id,
                            number = tab.number,
                            title = tab.customTitle ?: tab.title,
                            finished = exited,
                            shellPid = tree.shellPid,
                            foregroundPgid = tree.foregroundPgid,
                            foregroundCommand = tree.foregroundCommand,
                            isAtPrompt = !exited && tree.isAtPrompt,
                            screenPreview = previewLines,
                        )
                    )
                }
            }
        }
        if (deadTabIds.isNotEmpty()) {
            deadTabIds.forEach { deadId -> closeTab(root, deadId) }
        }
        return result
    }

    /**
     * Interacts with a persistent PTY terminal session in [workspace] by unique [tabId].
     *
     * 等待阶段可以被取消：外部取消（用户停止 / 上级代理 stop）会让等待立刻收手并返回一份
     * 「已取消 + 当前屏幕 + 终端仍在」的结果；协程被取消时同样返回这份结果，而不是把这次调用
     * 丢成「没有结果」等后台收尾去补。
     */
    suspend fun interact(
        workspace: WorkspaceEntity,
        tabId: Long? = null,
        title: String? = null,
        input: String? = null,
        sendEnter: Boolean = true,
        waitMs: Long = DEFAULT_WAIT_MS,
        createNew: Boolean = false,
        kill: Boolean = false,
        killAll: Boolean = false,
    ): WorkspaceTerminalInteractResult {
        val startedAtMs = System.currentTimeMillis()
        return try {
            interactInternal(
                workspace = workspace,
                tabId = tabId,
                title = title,
                input = input,
                sendEnter = sendEnter,
                waitMs = waitMs,
                createNew = createNew,
                kill = kill,
                killAll = killAll,
                startedAtMs = startedAtMs,
            )
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw e
        } catch (e: CancellationException) {
            cancelledResult(workspace.root, tabId, startedAtMs, e.message)
        }
    }

    /**
     * 取消正在进行中的终端等待（不杀终端，只是不等了）。
     * [root] / [workspaceId] 都为空表示取消全部。返回被取消的等待数量。
     *
     * 置位后会等这些等待真正收手（最多 [CANCEL_SETTLE_MS]）再返回：这样它们能赶在生成任务被取消之前，
     * 把「已取消 + 屏幕快照」的结果正常写回并落库，而不是被取消打断成「没有结果」。
     */
    fun cancelWaits(root: String? = null, workspaceId: String? = null): Int {
        val targets = activeWaits.values.filter { wait ->
            when {
                root != null -> wait.root == root
                workspaceId != null -> wait.workspaceId == workspaceId
                else -> true
            }
        }
        var count = 0
        targets.forEach { wait ->
            if (wait.cancelled.compareAndSet(false, true)) {
                wait.wake.complete(Unit)
                count++
            }
        }
        if (targets.isNotEmpty()) {
            val deadline = System.currentTimeMillis() + CANCEL_SETTLE_MS
            while (System.currentTimeMillis() < deadline && targets.any { activeWaits.containsKey(it.token) }) {
                Thread.sleep(5)
            }
        }
        if (count > 0) {
            Log.i(
                TAG,
                "cancelWaits: cancelled $count in-flight terminal wait(s) " +
                    "(root=${root ?: "*"}, workspaceId=${workspaceId ?: "*"})"
            )
        }
        return count
    }

    private fun cancelledResult(
        root: String,
        tabId: Long?,
        startedAtMs: Long,
        reason: String?,
    ): WorkspaceTerminalInteractResult {
        val state = currentState(root)
        val tab = state.tabs.firstOrNull { it.id == tabId }
            ?: state.tabs.firstOrNull { it.id == state.selectedTabId }
            ?: state.tabs.lastOrNull()
        val tree = tab?.let { inspectTabState(it) }
        val snapshot = tab?.let { readTranscript(it.session) }
            ?.lineSequence()
            ?.toList()
            ?.takeLast(DEFAULT_TERMINAL_ROWS)
            ?.joinToString("\n")
            ?.trimEnd()
            .orEmpty()
        val now = System.currentTimeMillis()
        return WorkspaceTerminalInteractResult(
            id = tab?.id ?: tabId ?: 0L,
            number = tab?.number ?: 0,
            title = tab?.customTitle ?: tab?.title,
            status = "wait_cancelled",
            isAtPrompt = tree?.isAtPrompt == true,
            shellPid = tree?.shellPid ?: 0,
            foregroundPgid = tree?.foregroundPgid,
            foregroundCommand = tree?.foregroundCommand,
            incrementalOutput = "本次等待已被取消（${reason ?: "调用被取消"}）。终端本身仍在运行，" +
                "可用不带 input 的调用或 list_only=true 查看当前屏幕，或继续等待。",
            screenSnapshot = snapshot,
            timedOut = false,
            activeSessionsCount = state.tabs.count { !it.finished },
            cancelled = true,
            waitedMs = now - startedAtMs,
            idleMs = tab?.let { now - it.client.lastOutputAtMs.get() } ?: 0L,
            stillRunning = tab != null && !tab.finished && tree?.processExited != true && tree?.isAtPrompt != true,
        )
    }

    private suspend fun interactInternal(
        workspace: WorkspaceEntity,
        tabId: Long?,
        title: String?,
        input: String?,
        sendEnter: Boolean,
        waitMs: Long,
        createNew: Boolean,
        kill: Boolean,
        killAll: Boolean,
        startedAtMs: Long,
    ): WorkspaceTerminalInteractResult {
        val root = workspace.root
        if (tabId != null && createNew) {
            error(
                "`id` 与 `new_session=true` 不能同时给：new_session 会新建一个终端并忽略 id。" +
                    "要操作已有终端请去掉 new_session；要新建终端请去掉 id。"
            )
        }
        if (killAll) {
            val existingTabs = currentState(root).tabs
            // 先在 IO 线程把进程全杀掉，再带超时跳主线程移除标签：主线程卡死时 kill 依然生效
            existingTabs.forEach { tab -> closeTabBounded(root, tab) }
            return WorkspaceTerminalInteractResult(
                id = tabId ?: existingTabs.lastOrNull()?.id ?: 0L,
                number = existingTabs.size,
                title = title,
                status = "killed_all",
                isAtPrompt = false,
                shellPid = 0,
                foregroundPgid = null,
                foregroundCommand = null,
                incrementalOutput = "Closed ${existingTabs.size} terminal session(s).",
                screenSnapshot = "",
                timedOut = false,
                activeSessionsCount = currentState(root).tabs.count { !it.finished },
            )
        }

        if (kill) {
            val state = currentState(root)
            val targetId = tabId ?: state.selectedTabId
                ?: state.tabs.lastOrNull()?.id
                ?: error("No active terminal session to kill in workspace")
            val existing = state.tabs.firstOrNull { it.id == targetId }
                ?: error("Terminal session #$targetId not found")
            closeTabBounded(root, existing)
            val remainingCount = currentState(root).tabs.size
            return WorkspaceTerminalInteractResult(
                id = existing.id,
                number = existing.number,
                title = existing.customTitle ?: existing.title,
                status = "killed",
                isAtPrompt = false,
                shellPid = 0,
                foregroundPgid = null,
                foregroundCommand = null,
                incrementalOutput = "",
                screenSnapshot = "",
                timedOut = false,
                activeSessionsCount = remainingCount,
            )
        }

        val targetTab = resolveOrCreateTargetTab(
            workspace = workspace,
            tabId = tabId,
            createNew = createNew,
            initialTitle = title,
        )

        // 同一个终端同一时刻只允许一次调用：并发调用会把增量游标 / 尾部锚点互相写坏
        val callLock = tabCallLocks.computeIfAbsent(targetTab.id) { Mutex() }
        if (!callLock.tryLock()) {
            error(
                "终端 #${targetTab.id} 正在被另一个 workspace_terminal 调用使用。" +
                    "请等它结束后再操作这个终端；要查看状态可用 list_only=true，要强制结束可用 kill=true。"
            )
        }
        val waitToken = nextWaitToken.getAndIncrement()
        val waitHandle = ActiveWait(
            token = waitToken,
            root = root,
            workspaceId = workspace.id,
            tabId = targetTab.id,
        )
        activeWaits[waitToken] = waitHandle
        return try {
            interactWithTab(
                root = root,
                targetTab = targetTab,
                title = title,
                input = input,
                sendEnter = sendEnter,
                waitMs = waitMs,
                startedAtMs = startedAtMs,
                waitHandle = waitHandle,
            )
        } finally {
            activeWaits.remove(waitToken)
            callLock.unlock()
        }
    }

    private suspend fun interactWithTab(
        root: String,
        targetTab: WorkspaceTerminalTab,
        title: String?,
        input: String?,
        sendEnter: Boolean,
        waitMs: Long,
        startedAtMs: Long,
        waitHandle: ActiveWait,
    ): WorkspaceTerminalInteractResult {
        if (!title.isNullOrBlank()) {
            updateCustomTitle(root, targetTab.id, title)
        }

        val beforeTranscript = readTranscript(targetTab.session)
        val cursorOffset = tabCursors[targetTab.id]?.coerceAtMost(beforeTranscript.length) ?: beforeTranscript.length
        val savedAnchor = tabTailAnchors[targetTab.id] ?: extractTailAnchor(beforeTranscript, cursorOffset)
        val sendTimestamp = System.currentTimeMillis()

        val trimmedInput = input?.trim()
        val isExitCommand = trimmedInput == "exit" ||
            trimmedInput?.startsWith("exit ") == true ||
            trimmedInput == "logout" ||
            input == "\u0004"

        if (!input.isNullOrEmpty()) {
            val payload = if (sendEnter && !input.endsWith("\n") && !input.endsWith("\r")) {
                "$input\r"
            } else {
                input
            }
            val bytes = payload.toByteArray(Charsets.UTF_8)
            // emulator 还没初始化时必须先在主线程 updateSize；带超时，主线程忙就放弃而不是无下限挂着
            if (targetTab.session.emulator == null) {
                val sized = onMainBounded {
                    targetTab.session.updateSize(DEFAULT_TERMINAL_COLS, DEFAULT_TERMINAL_ROWS)
                }
                if (sized == null) {
                    return inputNotAccepted(targetTab, root, "主线程无响应，无法初始化终端模拟器")
                }
            }
            // 写输入必须用非阻塞版本并放在 IO 线程：ByteQueue 满了会 wait()，
            // 之前在主线程上写，子进程一停止读 stdin 就会冻结主线程、让工具调用永远挂着且取消不回来
            val accepted = withTimeoutOrNull(WRITE_INPUT_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    targetTab.session.writeNonBlocking(bytes, 0, bytes.size)
                }
            } ?: false
            if (!accepted) {
                return inputNotAccepted(targetTab, root, "终端输入缓冲已满或终端无响应（进程可能已停止读取 stdin）")
            }
        }

        // wait_ms=0 表示「发完 / 读完立刻返回」，由模型自己决定什么时候再读一次。
        // 不设上限：模型愿意等多久就等多久，取消是唯一的出口（外部取消或调用被取消）。
        val boundedWaitMs = waitMs.coerceAtLeast(0L)
        val deadline = System.currentTimeMillis() + boundedWaitMs
        var timedOut = false
        var detectedExit = false
        var waitCancelled = false

        // Wait for output to settle, command to return to top-level prompt, or shell to exit
        while (boundedWaitMs > 0L && System.currentTimeMillis() < deadline) {
            if (waitHandle.wake.isCompleted) {
                waitCancelled = true
                break
            }
            // 外部取消时立刻醒来，不必等满一个轮询周期
            withTimeoutOrNull(POLL_INTERVAL_MS) { waitHandle.wake.await() }
            if (waitHandle.cancelled.get()) {
                // 外部取消：立刻收手，终端本身继续跑
                waitCancelled = true
                break
            }
            val latestTab = currentState(root).tabs.firstOrNull { it.id == targetTab.id }
            if (latestTab == null || latestTab.finished) {
                detectedExit = true
                break
            }

            val tree = inspectTabState(latestTab)
            if (tree.processExited) {
                detectedExit = true
                break
            }

            val now = System.currentTimeMillis()
            val elapsedSinceSend = now - sendTimestamp
            val lastOut = latestTab.client.lastOutputAtMs.get()
            val idleMs = now - maxOf(sendTimestamp, lastOut)

            if (input.isNullOrEmpty()) {
                if (idleMs >= 200L) break
            } else {
                val hasProducedOutput = lastOut >= sendTimestamp
                if (tree.isAtPrompt && elapsedSinceSend >= 150L && idleMs >= 150L) {
                    // Subprocess finished and control returned to top-level shell prompt
                    break
                }
                if (!tree.isAtPrompt && hasProducedOutput && idleMs >= 800L) {
                    // Foreground interactive program (e.g. python REPL, ssh, [y/N] prompt) has settled and is waiting for input
                    break
                }
            }

            if (System.currentTimeMillis() >= deadline) {
                timedOut = true
            }
        }

        val finalTab = currentState(root).tabs.firstOrNull { it.id == targetTab.id } ?: targetTab
        val afterTranscript = readTranscript(finalTab.session)
        val incremental = extractIncrementalTranscript(afterTranscript, cursorOffset, savedAnchor)
        tabCursors[finalTab.id] = afterTranscript.length
        tabTailAnchors[finalTab.id] = extractTailAnchor(afterTranscript, afterTranscript.length)
        val snapshot = afterTranscript.lineSequence().toList().takeLast(DEFAULT_TERMINAL_ROWS).joinToString("\n").trimEnd()
        val finalTree = inspectTabState(finalTab)
        val hasExited = detectedExit || finalTab.finished || finalTree.processExited ||
            (isExitCommand && finalTree.isAtPrompt && finalTree.prootPid > 0 && finalTree.shellPid == finalTree.prootPid)

        // 当终端内顶层 Shell 执行了 exit / Ctrl+D 退出时，自动关闭并移除该终端标签页
        if (hasExited) {
            closeTabBounded(root, finalTab)
        }

        val isAtPrompt = !hasExited && finalTree.isAtPrompt
        val status = when {
            hasExited -> "exited_and_closed"
            waitCancelled -> "wait_cancelled"
            isAtPrompt -> "prompt_ready"
            else -> "running_or_waiting_input"
        }
        val activeCount = currentState(root).tabs.count { !it.finished }
        val nowMs = System.currentTimeMillis()

        return WorkspaceTerminalInteractResult(
            id = finalTab.id,
            number = finalTab.number,
            title = finalTab.customTitle ?: finalTab.title,
            status = status,
            isAtPrompt = isAtPrompt,
            shellPid = if (hasExited) 0 else finalTree.shellPid,
            foregroundPgid = if (hasExited) null else finalTree.foregroundPgid,
            foregroundCommand = if (hasExited) null else finalTree.foregroundCommand,
            incrementalOutput = incremental,
            screenSnapshot = snapshot,
            timedOut = timedOut,
            activeSessionsCount = activeCount,
            cancelled = waitCancelled,
            waitedMs = nowMs - startedAtMs,
            idleMs = nowMs - finalTab.client.lastOutputAtMs.get(),
            stillRunning = !hasExited && !isAtPrompt,
        )
    }

    private suspend fun resolveOrCreateTargetTab(
        workspace: WorkspaceEntity,
        tabId: Long?,
        createNew: Boolean,
        initialTitle: String? = null,
    ): WorkspaceTerminalTab {
        // 创建锁带超时：一次创建卡住（例如主线程正忙）不再堵死后面所有 workspace_terminal 调用
        val resolved = withTimeoutOrNull(CREATION_LOCK_TIMEOUT_MS) {
            creationMutex.withLock {
                resolveOrCreateTargetTabLocked(workspace, tabId, createNew, initialTitle)
            }
        }
        return resolved ?: error(
            "终端忙：等待终端创建锁超过 ${CREATION_LOCK_TIMEOUT_MS}ms。终端本身仍在运行，" +
                "可用 list_only 查看现有会话，或稍后重试。"
        )
    }

    private suspend fun resolveOrCreateTargetTabLocked(
        workspace: WorkspaceEntity,
        tabId: Long?,
        createNew: Boolean,
        initialTitle: String? = null,
    ): WorkspaceTerminalTab {
        val root = workspace.root
        if (!createNew) {
            val state = currentState(root)
            if (tabId != null) {
                val matched = state.tabs.firstOrNull { it.id == tabId }
                if (matched != null) {
                    val exited = matched.finished || inspectTabState(matched).processExited
                    if (!exited) {
                        selectTab(root, matched.id)
                        return matched
                    } else {
                        closeTabBounded(root, matched)
                    }
                } else {
                    error("Terminal session #$tabId does not exist in this workspace. Omit `id` or set `new_session=true` to create a new terminal, or use `list_only=true` to inspect active terminal IDs.")
                }
            } else {
                val aliveSelected = state.tabs.firstOrNull { tab ->
                    tab.id == state.selectedTabId && !tab.finished && !inspectTabState(tab).processExited
                }
                if (aliveSelected != null) return aliveSelected

                val aliveLast = state.tabs.lastOrNull { tab ->
                    !tab.finished && !inspectTabState(tab).processExited
                }
                if (aliveLast != null) {
                    selectTab(root, aliveLast.id)
                    return aliveLast
                }
            }
        }

        val created = withTimeoutOrNull(MAIN_HOP_TIMEOUT_MS) {
            createTabNow(
                workspace = workspace,
                onlyIfEmpty = false,
                initialTitle = initialTitle,
            )
        } ?: error("Failed to create terminal session for workspace $root (创建失败或主线程在 ${MAIN_HOP_TIMEOUT_MS}ms 内没有响应)")

        // Wait for background TermSessionRunner to start transport (local fork or SSH handshake) and render initial prompt
        val start = System.currentTimeMillis()
        val maxStartupWait = if (workspace.isSsh()) 10_000L else 1_000L
        while (System.currentTimeMillis() - start < maxStartupWait) {
            delay(50)
            if (created.finished || !created.session.isRunning) break
            if (created.session.isTransportStarted &&
                created.client.lastOutputAtMs.get() > start &&
                System.currentTimeMillis() - created.client.lastOutputAtMs.get() >= 100L
            ) {
                break
            }
        }
        return created
    }

    private fun readTranscript(session: TerminalSession): String =
        runCatching {
            session.emulator?.screen?.transcriptText?.replace("\r\n", "\n") ?: ""
        }.getOrDefault("")

    /**
     * Extracts a compact tail anchor (up to 512 chars before [endOffset]) for O(1) cursor validation
     * and ring-buffer wrap-around recovery without retaining the full 2000-line transcript in memory.
     */
    private fun extractTailAnchor(transcript: String, endOffset: Int): String {
        val safeEnd = endOffset.coerceIn(0, transcript.length)
        if (safeEnd == 0) return ""
        val rawStart = (safeEnd - 512).coerceAtLeast(0)
        val lineStart = if (rawStart > 0) {
            val nl = transcript.indexOf('\n', rawStart)
            if (nl in rawStart until safeEnd) nl + 1 else rawStart
        } else {
            0
        }
        return transcript.substring(lineStart, safeEnd)
    }

    /**
     * Extracts newly appended terminal output using O(1) [String.regionMatches] on the normal path,
     * falling back to multi-line tail anchor lookup only when the 2000-line scrollback buffer wraps.
     */
    private fun extractIncrementalTranscript(
        after: String,
        cursorOffset: Int,
        savedAnchor: String,
    ): String {
        if (after.isEmpty()) return ""
        if (cursorOffset <= 0 || savedAnchor.isEmpty()) {
            return if (cursorOffset in 0..after.length) after.substring(cursorOffset).trimEnd() else after.trimEnd()
        }
        if (cursorOffset <= after.length &&
            cursorOffset >= savedAnchor.length &&
            after.regionMatches(cursorOffset - savedAnchor.length, savedAnchor, 0, savedAnchor.length)
        ) {
            return after.substring(cursorOffset).trimEnd()
        }
        val directIdx = after.lastIndexOf(savedAnchor)
        if (directIdx >= 0) {
            return after.substring(directIdx + savedAnchor.length).trimStart('\r', '\n').trimEnd()
        }
        val anchorLines = savedAnchor.trimEnd('\n', '\r').lines()
        for (window in minOf(6, anchorLines.size) downTo 2) {
            val subAnchor = anchorLines.takeLast(window).joinToString("\n")
            if (subAnchor.isBlank()) continue
            val matchIdx = after.lastIndexOf(subAnchor)
            if (matchIdx >= 0) {
                return after.substring(matchIdx + subAnchor.length).trimStart('\r', '\n').trimEnd()
            }
        }
        return after.trimEnd()
    }

    internal fun readTabScreenSnapshot(root: String, tabId: Long, maxLines: Int = DEFAULT_TERMINAL_ROWS): String {
        val tab = currentState(root).tabs.firstOrNull { it.id == tabId } ?: return ""
        val transcript = readTranscript(tab.session)
        return transcript.lineSequence().toList().takeLast(maxLines).joinToString("\n").trimEnd()
    }

    internal fun writeToTab(root: String, tabId: Long, text: String, appendEnter: Boolean = true) {
        val tab = currentState(root).tabs.firstOrNull { it.id == tabId && !it.finished } ?: return
        val payload = if (appendEnter && !text.endsWith("\n") && !text.endsWith("\r")) {
            "$text\r"
        } else {
            text
        }
        val bytes = payload.toByteArray(Charsets.UTF_8)
        if (tab.session.emulator == null) {
            tab.session.updateSize(DEFAULT_TERMINAL_COLS, DEFAULT_TERMINAL_ROWS)
        }
        appScope.launch(Dispatchers.IO) {
            tab.session.writeNonBlocking(bytes, 0, bytes.size)
        }
    }

    /**
     * Stops all sessions owned by [root] before its rootfs is replaced or the workspace is deleted.
     */
    internal suspend fun closeWorkspace(root: String) = withContext(Dispatchers.Main.immediate) {
        creationJobs[root]?.cancelAndJoin()

        val state = workspaceStates.getAndUpdate { states -> states - root }[root]
            ?: return@withContext
        state.tabs.forEach { tab ->
            tabCursors.remove(tab.id)
            tabTailAnchors.remove(tab.id)
            tab.client.terminalView = null
            tab.session.finishIfRunning()
        }
    }

    private fun launchCreateTab(workspace: WorkspaceEntity, onlyIfEmpty: Boolean) {
        val root = workspace.root
        if (root in creationJobs) return

        lateinit var job: Job
        job = appScope.launch(start = CoroutineStart.LAZY) {
            try {
                // 界面侧创建同样带超时：一次创建卡住（如 prepareTerminal 阻塞）不再长期占着创建锁，
                // 否则之后所有 workspace_terminal 调用都会一直报「终端忙」
                val created = withTimeoutOrNull(CREATION_LOCK_TIMEOUT_MS) {
                    creationMutex.withLock {
                        createTabNow(workspace = workspace, onlyIfEmpty = onlyIfEmpty)
                    }
                }
                if (created == null) {
                    Log.w(TAG, "launchCreateTab: 等待终端创建锁超过 ${CREATION_LOCK_TIMEOUT_MS}ms，放弃本次创建")
                }
            } finally {
                creationJobs.remove(root, job)
            }
        }
        creationJobs[root] = job
        job.start()
    }

    private suspend fun createTabNow(
        workspace: WorkspaceEntity,
        onlyIfEmpty: Boolean,
        initialTitle: String? = null,
    ): WorkspaceTerminalTab? = withContext(Dispatchers.Main.immediate) {
        val root = workspace.root
        val initialState = currentState(root)
        if (onlyIfEmpty && initialState.tabs.isNotEmpty()) {
            return@withContext initialState.tabs.lastOrNull()
        }
        updateState(root) { it.copy(isCreating = true) }

        try {
            // 不在本机 Rootfs 里运行的终端 (如远程 SSH) 无需准备, 连接在会话启动时建立
            val prepared = if (!workspace.capabilities().rootfs ||
                initialState.readiness == WorkspaceTerminalReadiness.Ready
            ) {
                true
            } else {
                try {
                    withContext(Dispatchers.IO) {
                        if (!workspaceManager.hasRootfs(root)) {
                            false
                        } else {
                            workspaceManager.prepareTerminal(root, appContext.activeDnsServers())
                            true
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    Log.e(TAG, "Failed to prepare terminal for workspace $root", error)
                    false
                }
            }

            if (!prepared) {
                updateState(root) {
                    it.copy(
                        readiness = WorkspaceTerminalReadiness.NotInstalled,
                        isCreating = false,
                    )
                }
                return@withContext null
            }

            val tabId = nextTabId.getAndIncrement()
            val tabNumber = currentState(root).nextTabNumber
            val client = WorkspaceTerminalSessionClient(
                context = appContext,
                onTitleUpdated = { title -> updateTitle(root, tabId, title) },
                onFinished = { markFinished(root = root, tabId = tabId) },
            )
            val session = runCatching {
                createWorkspaceTerminalSession(
                    transport = terminalTransport(workspace),
                    root = root,
                    client = client,
                ).also { termSession ->
                    // Ensure PTY reader/writer threads and screen buffer start immediately even before a TerminalView attaches
                    if (termSession.emulator == null) {
                        termSession.updateSize(DEFAULT_TERMINAL_COLS, DEFAULT_TERMINAL_ROWS)
                    }
                }
            }.onFailure { error ->
                Log.e(TAG, "Failed to create terminal for workspace $root", error)
            }.getOrNull() ?: return@withContext null

            val normalizedCustomTitle = initialTitle?.trim()?.takeIf { it.isNotEmpty() }
            val tab = WorkspaceTerminalTab(
                id = tabId,
                number = tabNumber,
                session = session,
                client = client,
                title = normalizedCustomTitle,
                customTitle = normalizedCustomTitle,
            )
            updateState(root) { state ->
                state.copy(
                    tabs = state.tabs + tab,
                    selectedTabId = tab.id,
                    readiness = WorkspaceTerminalReadiness.Ready,
                    isCreating = false,
                    nextTabNumber = tabNumber + 1,
                )
            }
            tab
        } finally {
            updateState(root) { it.copy(isCreating = false) }
        }
    }

    private fun terminalTransport(workspace: WorkspaceEntity): TerminalTransport =
        if (workspace.isSsh()) {
            val settings = workspace.sshSettings() ?: error("SSH workspace config is missing: ${workspace.id}")
            SshTerminalTransport(address = "${settings.username}@${settings.host}:${settings.port}") { columns, rows ->
                workspaceRepository.openSshShell(workspace, columns, rows)
            }
        } else {
            workspaceManager.terminalLaunch(workspace.root, workspace.shellCompatibilityMode)?.toTransport()
                ?: error("Interactive terminal is not supported")
        }

    private fun updateCustomTitle(root: String, tabId: Long, customTitle: String?) {
        val normalized = customTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return
        workspaceStates.update { states ->
            val state = states[root] ?: return@update states
            if (state.tabs.none { it.id == tabId }) return@update states
            states + (root to state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) tab.copy(customTitle = normalized, title = normalized) else tab
                },
            ))
        }
    }

    private fun updateTitle(root: String, tabId: Long, title: String?) {
        val normalizedTitle = title?.trim()?.takeIf { it.isNotEmpty() }
        workspaceStates.update { states ->
            val state = states[root] ?: return@update states
            if (state.tabs.none { it.id == tabId }) return@update states

            states + (root to state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) {
                        tab.copy(title = tab.customTitle ?: normalizedTitle)
                    } else {
                        tab
                    }
                },
            ))
        }
    }

    private fun markFinished(root: String, tabId: Long) {
        val targetTab = currentState(root).tabs.firstOrNull { it.id == tabId } ?: return
        if (targetTab.client.terminalView == null) {
            // 后台终端（未被 UI 页面挂载查看）退出时直接自动关闭并清理标签页
            closeTab(root, tabId)
            return
        }
        workspaceStates.update { states ->
            val state = states[root] ?: return@update states
            if (state.tabs.none { it.id == tabId }) return@update states

            states + (root to state.copy(
                tabs = state.tabs.map { tab ->
                    if (tab.id == tabId) tab.copy(finished = true) else tab
                },
            ))
        }
    }

    private fun currentState(root: String): WorkspaceTerminalTabsState =
        workspaceStates.value[root] ?: WorkspaceTerminalTabsState()

    private inline fun updateState(
        root: String,
        transform: (WorkspaceTerminalTabsState) -> WorkspaceTerminalTabsState,
    ) {
        workspaceStates.update { states ->
            states + (root to transform(states[root] ?: WorkspaceTerminalTabsState()))
        }
    }

    private companion object {
        const val TAG = "WorkspaceTerminalManager"
        const val DEFAULT_TERMINAL_COLS = 120
        const val DEFAULT_TERMINAL_ROWS = 40

        /** 跳主线程（tab 状态 / emulator 初始化 / 关标签）的最长等待：主线程忙时立即放弃，不再无下限挂着。 */
        const val MAIN_HOP_TIMEOUT_MS = 3_000L

        /** 等终端创建锁的最长时间：一次创建卡住不再堵死后面所有 workspace_terminal 调用。 */
        const val CREATION_LOCK_TIMEOUT_MS = 5_000L

        /** 往 PTY 写输入的最长等待（正常是非阻塞的，这里只是兜底）。 */
        const val WRITE_INPUT_TIMEOUT_MS = 3_000L

        /** 工具未显式给 wait_ms 时的默认等待时长；模型可以自己给任意大的值，没有上限。 */
        const val DEFAULT_WAIT_MS = 15_000L

        /** 等待循环的轮询间隔；外部取消会通过 wake 让它立刻醒来。 */
        const val POLL_INTERVAL_MS = 50L

        /** 取消等待后，最多等这么久让它们把「已取消 + 快照」写回，再去取消生成任务。 */
        const val CANCEL_SETTLE_MS = 300L
    }

    /**
     * 跳主线程执行 [block]，最多等 [MAIN_HOP_TIMEOUT_MS]；主线程忙时返回 null 而不是无限等待。
     * 主线程一旦被别的东西卡住，任何 `withContext(Dispatchers.Main.immediate)` 都会无下限挂着，
     * 而且已经派发出去的任务取消也收不回来，所以这里统一加超时。
     */
    private suspend fun <T> onMainBounded(
        timeoutMs: Long = MAIN_HOP_TIMEOUT_MS,
        block: () -> T,
    ): T? = withTimeoutOrNull(timeoutMs) {
        withContext(Dispatchers.Main.immediate) { block() }
    }

    /**
     * 杀掉终端会话的进程部分。`finishIfRunning()` 只是 synchronized + 扫 /proc，不依赖主线程，
     * 所以放在 IO 线程执行：主线程已经卡死时 kill 依然能生效。
     */
    private suspend fun killSessionOffMain(session: TerminalSession) {
        withContext(Dispatchers.IO) {
            runCatching { session.finishIfRunning() }
                .onFailure { Log.w(TAG, "Failed to kill terminal session off main thread", it) }
        }
    }

    /** 先在 IO 线程把进程杀掉，再（带超时）跳主线程把标签从状态里移除。 */
    private suspend fun closeTabBounded(root: String, tab: WorkspaceTerminalTab) {
        killSessionOffMain(tab.session)
        val closed = onMainBounded { closeTab(root, tab.id) }
        if (closed == null) {
            Log.w(TAG, "Main thread busy: terminal tab ${tab.id} killed but still listed until the UI catches up")
        }
    }

    /** 本次输入没能送进终端：立即返回、不等输出。终端本身仍在运行。 */
    private fun inputNotAccepted(
        tab: WorkspaceTerminalTab,
        root: String,
        reason: String,
    ): WorkspaceTerminalInteractResult {
        val tree = inspectTabState(tab)
        val snapshot = readTranscript(tab.session)
            .lineSequence()
            .toList()
            .takeLast(DEFAULT_TERMINAL_ROWS)
            .joinToString("\n")
            .trimEnd()
        return WorkspaceTerminalInteractResult(
            id = tab.id,
            number = tab.number,
            title = tab.customTitle ?: tab.title,
            status = "input_not_accepted",
            isAtPrompt = tree.isAtPrompt,
            shellPid = tree.shellPid,
            foregroundPgid = tree.foregroundPgid,
            foregroundCommand = tree.foregroundCommand,
            incrementalOutput = "$reason。本次输入未被接受；终端本身仍在运行，" +
                "可用不带 input 的调用或 list_only 查看输出，或 kill=true 关闭。",
            screenSnapshot = snapshot,
            timedOut = false,
            activeSessionsCount = currentState(root).tabs.count { !it.finished },
        )
    }
}

internal data class WorkspaceTerminalTabsState(
    val tabs: List<WorkspaceTerminalTab> = emptyList(),
    val selectedTabId: Long? = null,
    val readiness: WorkspaceTerminalReadiness = WorkspaceTerminalReadiness.Loading,
    val isCreating: Boolean = false,
    val nextTabNumber: Int = 1,
)

internal data class WorkspaceTerminalTab(
    val id: Long,
    val number: Int,
    val session: TerminalSession,
    val client: WorkspaceTerminalSessionClient,
    val title: String? = null,
    val customTitle: String? = null,
    val finished: Boolean = false,
)

internal enum class WorkspaceTerminalReadiness {
    Loading,
    Ready,
    NotInstalled,
}
