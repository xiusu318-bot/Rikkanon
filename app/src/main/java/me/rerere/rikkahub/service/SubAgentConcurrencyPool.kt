package me.rerere.rikkahub.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.uuid.Uuid

/**
 * 按父会话隔离的子代理并发限流池：
 * - 以 [activeChildren] 集合（而非裸计数器）追踪实际占用槽位的子代理，杜绝重复计数与泄漏；
 * - 排队等待者在取消/异常路径上在 [NonCancellable] 下清理队列与可能刚分配的槽位，并立即取消自身 [CompletableDeferred]，
 *   防止后续 release 唤醒已死协程造成永久槽位泄漏；
 * - 严格 FIFO：队列非空时新任务不可插队；当并发上限被动态调高时，优先唤醒队列头部等待者，并支持外部主动触发 [refreshAllWaitQueues]；
 * - 支持同一子代理多次/并发注册槽位获取通知，旧请求完成时仅清理自己的信号，不误删新请求信号。
 */
internal class SubAgentConcurrencyPool {
    private data class Waiter(
        val childId: Uuid,
        val deferred: CompletableDeferred<Unit>,
        val onWaitingQueue: (Int) -> Unit,
    )

    private val mutex = Mutex()
    private val activeChildren = HashMap<Uuid, LinkedHashSet<Uuid>>()
    private val waitQueues = HashMap<Uuid, ArrayDeque<Waiter>>()
    private val slotAcquiredSignals = ConcurrentHashMap<Uuid, CopyOnWriteArrayList<CompletableDeferred<Unit>>>()

    fun registerSlotAcquiredSignal(childId: Uuid): CompletableDeferred<Unit> {
        val deferred = CompletableDeferred<Unit>()
        slotAcquiredSignals.getOrPut(childId) { CopyOnWriteArrayList() }.add(deferred)
        return deferred
    }

    fun unregisterSlotAcquiredSignal(childId: Uuid, signal: CompletableDeferred<Unit>) {
        val list = slotAcquiredSignals[childId] ?: return
        list.remove(signal)
        if (list.isEmpty()) {
            slotAcquiredSignals.remove(childId, list)
        }
    }

    private fun notifySlotAcquired(childId: Uuid) {
        val list = slotAcquiredSignals.remove(childId) ?: return
        list.forEach { it.complete(Unit) }
    }

    suspend fun <T> withSlot(
        parentId: Uuid,
        childId: Uuid,
        getMaxConcurrency: suspend () -> Int,
        onWaitingQueue: (Int) -> Unit,
        onAcquired: () -> Unit,
        onCancelled: () -> Unit = {},
        block: suspend () -> T,
    ): T {
        var alreadyHeld = false
        val waiter: Waiter? = mutex.withLock {
            val limit = getMaxConcurrency().coerceAtLeast(1)
            // 先按最新上限尽可能唤醒已在排队的旧任务，防止新任务插队，也让调大上限立即生效
            drainWaitersLocked(parentId, limit)

            val active = activeChildren[parentId]
            if (active != null && childId in active) {
                alreadyHeld = true
                notifySlotAcquired(childId)
                null
            } else {
                val queue = waitQueues[parentId]
                val activeCount = active?.size ?: 0
                if (activeCount < limit && queue.isNullOrEmpty()) {
                    activeChildren.getOrPut(parentId) { LinkedHashSet() }.add(childId)
                    notifySlotAcquired(childId)
                    null
                } else {
                    val targetQueue = waitQueues.getOrPut(parentId) { ArrayDeque() }
                    val newWaiter = Waiter(
                        childId = childId,
                        deferred = CompletableDeferred(),
                        onWaitingQueue = onWaitingQueue,
                    )
                    targetQueue.addLast(newWaiter)
                    onWaitingQueue(targetQueue.size)
                    newWaiter
                }
            }
        }

        if (waiter != null) {
            try {
                waiter.deferred.await()
                notifySlotAcquired(childId)
            } catch (e: Throwable) {
                // 立刻取消 waiter.deferred，确保尚未被唤醒的条目即使并发撞上 release 也不会返回 true 造成泄漏
                waiter.deferred.cancel(e as? CancellationException)
                onCancelled()
                withContext(NonCancellable) {
                    val limit = runCatching { getMaxConcurrency().coerceAtLeast(1) }.getOrDefault(1)
                    mutex.withLock {
                        val queue = waitQueues[parentId]
                        val removed = queue?.remove(waiter) == true
                        if (removed) {
                            notifyQueuePositionsLocked(queue)
                            cleanupEmptyParentLocked(parentId)
                        } else if (activeChildren[parentId]?.contains(childId) == true) {
                            // 恰好在被 release 移出队列并记入 active 的瞬间被取消：立即归还槽位并唤醒下一个
                            releaseLocked(parentId, childId, limit)
                        } else {
                            cleanupEmptyParentLocked(parentId)
                        }
                    }
                }
                throw e
            }
        }

        onAcquired()
        try {
            return block()
        } finally {
            if (!alreadyHeld) {
                withContext(NonCancellable) {
                    val limit = runCatching { getMaxConcurrency().coerceAtLeast(1) }.getOrDefault(1)
                    mutex.withLock {
                        releaseLocked(parentId, childId, limit)
                    }
                }
            }
        }
    }

    /**
     * 当并发上限配置发生变化（例如用户将 subAgentMaxConcurrency 调高）时调用，
     * 立即唤醒所有有等待队列且存在空闲名额的父会话。
     */
    suspend fun refreshAllWaitQueues(getLimitForParent: suspend (Uuid) -> Int) {
        val queuedParents = mutex.withLock {
            waitQueues.entries.filter { it.value.isNotEmpty() }.map { it.key }
        }
        for (parentId in queuedParents) {
            val limit = runCatching { getLimitForParent(parentId).coerceAtLeast(1) }.getOrNull() ?: continue
            mutex.withLock {
                drainWaitersLocked(parentId, limit)
                cleanupEmptyParentLocked(parentId)
            }
        }
    }

    suspend fun activeCount(parentId: Uuid): Int = mutex.withLock {
        activeChildren[parentId]?.size ?: 0
    }

    suspend fun waitingCount(parentId: Uuid): Int = mutex.withLock {
        waitQueues[parentId]?.size ?: 0
    }

    private fun releaseLocked(parentId: Uuid, childId: Uuid, limit: Int) {
        activeChildren[parentId]?.remove(childId)
        drainWaitersLocked(parentId, limit)
        cleanupEmptyParentLocked(parentId)
    }

    private fun drainWaitersLocked(parentId: Uuid, limit: Int) {
        val queue = waitQueues[parentId] ?: return
        if (queue.isEmpty()) return
        val active = activeChildren.getOrPut(parentId) { LinkedHashSet() }
        var wokeAny = false
        while (queue.isNotEmpty() && active.size < limit) {
            val next = queue.removeFirst()
            if (next.deferred.isCancelled) continue
            if (next.deferred.complete(Unit)) {
                active.add(next.childId)
                notifySlotAcquired(next.childId)
                wokeAny = true
            }
        }
        if (wokeAny) {
            notifyQueuePositionsLocked(queue)
        }
    }

    private fun notifyQueuePositionsLocked(queue: ArrayDeque<Waiter>?) {
        if (queue == null || queue.isEmpty()) return
        queue.forEachIndexed { index, waiter ->
            waiter.onWaitingQueue(index + 1)
        }
    }

    private fun cleanupEmptyParentLocked(parentId: Uuid) {
        val activeEmpty = activeChildren[parentId].isNullOrEmpty()
        val queueEmpty = waitQueues[parentId].isNullOrEmpty()
        if (activeEmpty) activeChildren.remove(parentId)
        if (queueEmpty) waitQueues.remove(parentId)
    }
}
