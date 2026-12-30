package me.rerere.rikkahub.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.finalizeInterruptedParts
import me.rerere.rikkahub.data.model.Conversation
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.Uuid

private const val IDLE_TIMEOUT_MS = 5_000L

class ConversationSession(
    val id: Uuid,
    initial: Conversation,
    private val scope: CoroutineScope,
    private val onIdle: (Uuid) -> Unit,
    private val onGenerationFinished: (Uuid, Throwable?) -> Unit = { _, _ -> },
) {
    // 会话状态
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<Conversation> = _state.asStateFlow()
    private val initializationMutex = Mutex()
    private val metadataMutex = Mutex()
    internal val approvalMutex = Mutex()
    internal val saveMutex = Mutex()
    @Volatile
    private var initialized = false
    val isInitialized: Boolean get() = initialized
    val messageQueue = MessageQueue()

    /**
     * 上一次成功落库（或刚从数据库读出）的节点列表，只保存引用。
     *
     * [MessageNode] 不可变，引用相同即内容与库中一致；保存时用它算出「从哪个下标开始需要重写」，
     * 长会话每轮收尾就不用把整段节点重新序列化再全删全插。null = 不知道库里是什么，保存时整段重写。
     */
    @Volatile
    internal var persistedNodes: List<me.rerere.rikkahub.data.model.MessageNode>? = null

    // 页面切换和 SSE 重连只加载一次；活跃 session 的内存状态始终优先。
    suspend fun initialize(load: suspend () -> Conversation) {
        initializationMutex.withLock {
            if (initialized) return
            val conversation = load()
            synchronized(this) {
                // 加载挂起期间可能已经通过保存或编辑写入了更新的状态。
                if (!initialized) updateConversation(conversation)
            }
        }
    }

    @Synchronized
    fun updateConversation(conversation: Conversation) {
        require(conversation.id == id)
        _state.value = conversation
        initialized = true
    }

    /** 原子地基于当前内存最新状态进行变换，防止流式消息更新与并发子代理注册互相覆写。 */
    @Synchronized
    fun updateConversation(transform: (Conversation) -> Conversation): Conversation {
        val next = transform(_state.value)
        require(next.id == id)
        _state.value = next
        initialized = true
        return next
    }

    // 元数据先应用到最新内存状态；落库只更新对应列，不能用旧消息快照覆盖流式输出。
    internal suspend fun updateMetadata(
        update: (Conversation) -> Conversation,
        persist: suspend (Conversation) -> Unit,
    ) {
        metadataMutex.withLock {
            val updated = synchronized(this) {
                update(state.value).also(::updateConversation)
            }
            persist(updated)
        }
    }

    // 失败和取消也必须保存已收到的内容，收尾未决思考与中断的工具调用（保留已完成的连续工具步骤），且保存完成前不能释放生成任务。
    suspend fun finishGeneration(
        cause: Throwable? = null,
        interruptedErrorMessage: String? = null,
        save: suspend (Conversation) -> Unit,
    ): Conversation =
        withContext(NonCancellable) {
            val status = if (cause is CancellationException) "cancelled" else "interrupted"
            val errorMsg = interruptedErrorMessage ?: when (cause) {
                null -> "Generation finished before tool execution completed."
                is CancellationException -> "Generation cancelled by user before tool execution completed."
                else -> "Generation interrupted before tool execution completed."
            }
            val keepPending = cause == null
            val stripKeys = setOf("rikka_ask_user_spec")
            val conversation = withContext(kotlinx.coroutines.Dispatchers.Default) {
                val current = state.value
                var updatedNodes: MutableList<me.rerere.rikkahub.data.model.MessageNode>? = null
                var droppedAnyNode = false
                for (nodeIdx in current.messageNodes.indices) {
                    val node = current.messageNodes[nodeIdx]
                    var removedBeforeSelected = 0
                    val safeSelect = node.selectIndex.coerceIn(0, (node.messages.size - 1).coerceAtLeast(0))
                    var nodeChanged = safeSelect != node.selectIndex
                    val keptMessages = ArrayList<me.rerere.ai.ui.UIMessage>(node.messages.size)
                    node.messages.forEachIndexed { idx, msg ->
                        val finalized = msg.finalizeInterruptedParts(
                            keepPendingApprovals = keepPending,
                            status = status,
                            errorMessage = errorMsg,
                            stripMetadataKeys = stripKeys,
                        )
                        if (finalized !== msg) nodeChanged = true
                        if (finalized.isEmptyAssistantShell()) {
                            nodeChanged = true
                            if (idx < safeSelect) removedBeforeSelected++
                        } else {
                            keptMessages.add(finalized)
                        }
                    }
                    if (keptMessages.isEmpty()) {
                        droppedAnyNode = true
                        if (updatedNodes == null) {
                            updatedNodes = ArrayList(current.messageNodes.subList(0, nodeIdx))
                        }
                    } else if (droppedAnyNode) {
                        val nextSelect = (safeSelect - removedBeforeSelected).coerceIn(0, keptMessages.lastIndex)
                        updatedNodes!!.add(
                            if (nodeChanged || nextSelect != node.selectIndex) {
                                node.copy(messages = keptMessages, selectIndex = nextSelect)
                            } else {
                                node
                            }
                        )
                    } else if (nodeChanged) {
                        val nextSelect = (safeSelect - removedBeforeSelected).coerceIn(0, keptMessages.lastIndex)
                        val target = updatedNodes ?: ArrayList(current.messageNodes).also { updatedNodes = it }
                        target[nodeIdx] = node.copy(messages = keptMessages, selectIndex = nextSelect)
                    }
                }
                current.copy(
                    messageNodes = updatedNodes ?: current.messageNodes,
                    updateAt = Instant.now(),
                )
            }
            updateConversation(conversation)
            save(conversation)
            conversation
        }

    // 从队列取出到写入会话历史之间，附件仍需作为有效引用保留。
    @Volatile
    var submittingMessage: QueuedMessage? = null
        internal set

    // 原子引用计数
    private val refCount = AtomicInteger(0)

    // 处理状态（如 OCR 识别中）
    val processingStatus = MutableStateFlow<String?>(null)

    // 最近一轮正在写的助手消息，这一轮还没有输出时为空
    val replyMessageId = MutableStateFlow<Uuid?>(null)

    // 最近一次生成任务开始的时间，用来认出这一轮报的错
    val generationStartedAt = MutableStateFlow<Long?>(null)

    // 生成任务（内聚在 session 中）
    private val _generationJob = MutableStateFlow<Job?>(null)
    private val activeJobs = mutableSetOf<Job>()
    val generationJob: StateFlow<Job?> = _generationJob.asStateFlow()
    val isGenerating: Boolean get() = _generationJob.value?.isActive == true
    val isInUse: Boolean
        get() = refCount.get() > 0 || _generationJob.value != null ||
                messageQueue.state.value.messages.isNotEmpty()

    // 空闲检查任务
    private var idleCheckJob: Job? = null

    internal fun acquire(): Int = refCount.incrementAndGet().also {
        cancelIdleCheck()
    }

    internal fun release(): Int = refCount.decrementAndGet().also {
        if (it <= 0) scheduleIdleCheck()
    }

    @Synchronized
    fun setJob(job: Job?, cancelPrevious: Boolean = true) {
        val previous = _generationJob.value
        if (job != null) generationStartedAt.value = System.currentTimeMillis()
        _generationJob.value = job
        if (cancelPrevious) previous?.cancel()
        if (job != null) activeJobs.add(job)
        job?.invokeOnCompletion { cause ->
            synchronized(this) {
                activeJobs.remove(job)
                // Also propagate cancellation when a queued coroutine never entered its body.
                if (!cancelPrevious && cause is CancellationException) previous?.cancel()
                // A replaced job must not clear or advance its successor.
                if (_generationJob.compareAndSet(job, null)) {
                    onGenerationFinished(id, cause)
                    if (refCount.get() <= 0) scheduleIdleCheck()
                }
            }
        }
        job?.start()
    }

    fun getJob(): Job? = _generationJob.value

    @Synchronized
    fun cancelJobs(): List<Job> = activeJobs.toList().also { jobs ->
        // Cancel waiters first so a predecessor finishing cannot start the next approval.
        jobs.asReversed().forEach { it.cancel() }
    }

    private fun scheduleIdleCheck() {
        idleCheckJob?.cancel()
        idleCheckJob = scope.launch {
            delay(IDLE_TIMEOUT_MS)
            if (refCount.get() <= 0 && !isGenerating) {
                onIdle(id)
            }
        }
    }

    private fun cancelIdleCheck() {
        idleCheckJob?.cancel()
        idleCheckJob = null
    }

    @Synchronized
    fun cleanup() {
        _generationJob.value = null
        cancelJobs()
        idleCheckJob?.cancel()
        idleCheckJob = null
    }
}

/** Serialize approval saves without cancelling earlier decisions; stopping cancels the whole chain. */
internal suspend fun afterPreviousGeneration(previous: Job?, block: suspend () -> Unit) {
    try {
        previous?.join()
        block()
    } catch (e: CancellationException) {
        previous?.cancel()
        withContext(NonCancellable) { previous?.join() }
        throw e
    }
}
