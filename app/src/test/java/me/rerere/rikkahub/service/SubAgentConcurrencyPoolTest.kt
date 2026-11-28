package me.rerere.rikkahub.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.Uuid

class SubAgentConcurrencyPoolTest {

    @Test
    fun `custom concurrency limit allows full parallel execution without premature queuing`() = runBlocking {
        val pool = SubAgentConcurrencyPool()
        val parentId = Uuid.random()
        val limit = 4
        val started = AtomicInteger(0)
        val allFourStarted = CompletableDeferred<Unit>()
        val releaseAll = CompletableDeferred<Unit>()
        val fifthQueued = CompletableDeferred<Int>()

        val jobs = (1..4).map {
            val childId = Uuid.random()
            launch(Dispatchers.Default) {
                pool.withSlot(
                    parentId = parentId,
                    childId = childId,
                    getMaxConcurrency = { limit },
                    onWaitingQueue = { error("First 4 tasks should not queue when limit=4") },
                    onAcquired = {
                        if (started.incrementAndGet() == 4) {
                            allFourStarted.complete(Unit)
                        }
                    },
                ) {
                    releaseAll.await()
                }
            }
        }

        withTimeout(3_000) { allFourStarted.await() }
        assertEquals(4, pool.activeCount(parentId))
        assertEquals(0, pool.waitingCount(parentId))

        val fifth = launch(Dispatchers.Default) {
            pool.withSlot(
                parentId = parentId,
                childId = Uuid.random(),
                getMaxConcurrency = { limit },
                onWaitingQueue = { pos -> fifthQueued.complete(pos) },
                onAcquired = {},
            ) {
                // finishes immediately once acquired
            }
        }

        assertEquals(1, withTimeout(3_000) { fifthQueued.await() })
        assertEquals(1, pool.waitingCount(parentId))

        releaseAll.complete(Unit)
        jobs.forEach { it.join() }
        fifth.join()

        assertEquals(0, pool.activeCount(parentId))
        assertEquals(0, pool.waitingCount(parentId))
    }

    @Test
    fun `cancelling queued waiters never leaks concurrency slots and updates remaining queue positions`() = runBlocking {
        val pool = SubAgentConcurrencyPool()
        val parentId = Uuid.random()
        val limit = 2

        val activeGates = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        val activeStarted = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        val activeJobs = (0..1).map { idx ->
            launch(Dispatchers.Default) {
                pool.withSlot(
                    parentId = parentId,
                    childId = Uuid.random(),
                    getMaxConcurrency = { limit },
                    onWaitingQueue = {},
                    onAcquired = { activeStarted[idx].complete(Unit) },
                ) {
                    activeGates[idx].await()
                }
            }
        }
        activeStarted.forEach { withTimeout(3_000) { it.await() } }

        // Enqueue 3 waiters: #1, #2, #3
        val w1Queued = CompletableDeferred<Int>()
        val w1Cancelled = CompletableDeferred<Unit>()
        val w1 = launch(Dispatchers.Default) {
            pool.withSlot(
                parentId = parentId,
                childId = Uuid.random(),
                getMaxConcurrency = { limit },
                onWaitingQueue = { w1Queued.complete(it) },
                onAcquired = {},
                onCancelled = { w1Cancelled.complete(Unit) },
            ) {}
        }
        assertEquals(1, withTimeout(3_000) { w1Queued.await() })

        val w2Positions = CopyOnWriteArrayList<Int>()
        val w2Queued = CompletableDeferred<Unit>()
        val w2Acquired = CompletableDeferred<Unit>()
        val w2Gate = CompletableDeferred<Unit>()
        val w2 = launch(Dispatchers.Default) {
            pool.withSlot(
                parentId = parentId,
                childId = Uuid.random(),
                getMaxConcurrency = { limit },
                onWaitingQueue = { pos ->
                    w2Positions.add(pos)
                    w2Queued.complete(Unit)
                },
                onAcquired = { w2Acquired.complete(Unit) },
            ) {
                w2Gate.await()
            }
        }
        withTimeout(3_000) { w2Queued.await() }

        // Cancel w1 while waiting: must trigger onCancelled, remove from queue, and re-number w2 to #1
        w1.cancelAndJoin()
        withTimeout(3_000) { w1Cancelled.await() }
        assertEquals(2, pool.activeCount(parentId))
        assertEquals(1, pool.waitingCount(parentId))
        assertEquals(1, w2Positions.last())

        // Release both active slots -> w2 runs; after w2 finishes, activeCount must be 0 (zero leak!)
        activeGates.forEach { it.complete(Unit) }
        activeJobs.forEach { it.join() }
        withTimeout(3_000) { w2Acquired.await() }
        assertEquals(1, pool.activeCount(parentId))

        w2Gate.complete(Unit)
        w2.join()
        assertEquals(0, pool.activeCount(parentId))
        assertEquals(0, pool.waitingCount(parentId))

        // Verify full capacity (2) is still available after cancellation
        val postStarted = AtomicInteger(0)
        val postBothStarted = CompletableDeferred<Unit>()
        val postGate = CompletableDeferred<Unit>()
        val postJobs = (1..2).map {
            launch(Dispatchers.Default) {
                pool.withSlot(
                    parentId = parentId,
                    childId = Uuid.random(),
                    getMaxConcurrency = { limit },
                    onWaitingQueue = { error("Slots leaked! Should not queue when only 2 tasks run with limit=2") },
                    onAcquired = {
                        if (postStarted.incrementAndGet() == 2) postBothStarted.complete(Unit)
                    },
                ) {
                    postGate.await()
                }
            }
        }
        withTimeout(3_000) { postBothStarted.await() }
        postGate.complete(Unit)
        postJobs.forEach { it.join() }
        assertEquals(0, pool.activeCount(parentId))
    }

    @Test
    fun `increasing max concurrency immediately wakes waiting tasks in FIFO order`() = runBlocking {
        val pool = SubAgentConcurrencyPool()
        val parentId = Uuid.random()
        val limit = AtomicInteger(1)

        val gate1 = CompletableDeferred<Unit>()
        val acquired1 = CompletableDeferred<Unit>()
        val job1 = launch(Dispatchers.Default) {
            pool.withSlot(
                parentId = parentId,
                childId = Uuid.random(),
                getMaxConcurrency = { limit.get() },
                onWaitingQueue = {},
                onAcquired = { acquired1.complete(Unit) },
            ) {
                gate1.await()
            }
        }
        withTimeout(3_000) { acquired1.await() }

        val order = CopyOnWriteArrayList<String>()
        val q2 = CompletableDeferred<Unit>()
        val q3 = CompletableDeferred<Unit>()
        val a2 = CompletableDeferred<Unit>()
        val a3 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        val gate3 = CompletableDeferred<Unit>()

        val job2 = launch(Dispatchers.Default) {
            pool.withSlot(
                parentId = parentId,
                childId = Uuid.random(),
                getMaxConcurrency = { limit.get() },
                onWaitingQueue = { q2.complete(Unit) },
                onAcquired = {
                    order.add("w2")
                    a2.complete(Unit)
                },
            ) {
                gate2.await()
            }
        }
        withTimeout(3_000) { q2.await() }

        val job3 = launch(Dispatchers.Default) {
            pool.withSlot(
                parentId = parentId,
                childId = Uuid.random(),
                getMaxConcurrency = { limit.get() },
                onWaitingQueue = { q3.complete(Unit) },
                onAcquired = {
                    order.add("w3")
                    a3.complete(Unit)
                },
            ) {
                gate3.await()
            }
        }
        withTimeout(3_000) { q3.await() }
        assertEquals(1, pool.activeCount(parentId))
        assertEquals(2, pool.waitingCount(parentId))

        // Raise limit from 1 -> 3 while job1 is still holding its slot
        limit.set(3)
        pool.refreshAllWaitQueues { limit.get() }

        withTimeout(3_000) {
            a2.await()
            a3.await()
        }
        assertEquals(3, pool.activeCount(parentId))
        assertEquals(0, pool.waitingCount(parentId))
        assertEquals(listOf("w2", "w3"), order.toList())

        gate1.complete(Unit)
        gate2.complete(Unit)
        gate3.complete(Unit)
        job1.join()
        job2.join()
        job3.join()
        assertEquals(0, pool.activeCount(parentId))
    }

    @Test
    fun `unregistering an old slot signal for same child does not remove newer signal`() = runBlocking {
        val pool = SubAgentConcurrencyPool()
        val parentId = Uuid.random()
        val childId = Uuid.random()

        val oldSignal = pool.registerSlotAcquiredSignal(childId)
        val newSignal = pool.registerSlotAcquiredSignal(childId)

        // Old request finishes and unregisters only its own signal
        pool.unregisterSlotAcquiredSignal(childId, oldSignal)
        assertFalse(newSignal.isCompleted)

        pool.withSlot(
            parentId = parentId,
            childId = childId,
            getMaxConcurrency = { 2 },
            onWaitingQueue = {},
            onAcquired = {},
        ) {
            // acquired!
        }

        assertTrue(newSignal.isCompleted)
        assertFalse(oldSignal.isCompleted)
    }
}
