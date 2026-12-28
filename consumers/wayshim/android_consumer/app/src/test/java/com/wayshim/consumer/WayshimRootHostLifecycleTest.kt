package com.wayshim.consumer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class WayshimRootHostLifecycleTest {
    private class FakeSessionOps : WayshimRootHost.SessionOps {
        val nextHandle = AtomicLong(100L)
        val destroyCounts = ConcurrentHashMap<Long, AtomicInteger>()
        val createdHandles: MutableSet<Long> = ConcurrentHashMap.newKeySet()
        val setStateTargetCalls = AtomicInteger(0)

        override fun create(): Long {
            val h = nextHandle.getAndIncrement()
            createdHandles.add(h)
            destroyCounts[h] = AtomicInteger(0)
            return h
        }

        override fun setStateTarget(handle: Long, target: Runnable) {
            setStateTargetCalls.incrementAndGet()
        }

        override fun destroy(handle: Long) {
            destroyCounts.computeIfAbsent(handle) { AtomicInteger(0) }.incrementAndGet()
        }

        fun assertAllCreatedDestroyedExactlyOnce() {
            for (h in createdHandles) {
                val count = destroyCounts[h]
                assertEquals("Handle $h destroy count", 1, count?.get() ?: 0)
            }
            assertEquals(createdHandles.size, destroyCounts.size)
        }
    }

    @Test
    fun createAndShutdownConcurrently_destroysInFlightHandleOnceAndBlocksPublish() {
        val inCreate = CountDownLatch(1)
        val allowCreateFinish = CountDownLatch(1)
        val base = FakeSessionOps()
        val blockingOps = object : WayshimRootHost.SessionOps {
            override fun create(): Long {
                val h = base.create()
                inCreate.countDown()
                try {
                    assertTrue(allowCreateFinish.await(5, TimeUnit.SECONDS))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                return h
            }

            override fun setStateTarget(handle: Long, target: Runnable) = base.setStateTarget(handle, target)
            override fun destroy(handle: Long) = base.destroy(handle)
        }

        val host = WayshimRootHost(1000, blockingOps)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val createFuture: Future<Long> = pool.submit<Long> { host.createSession() }
            assertTrue(inCreate.await(5, TimeUnit.SECONDS))

            val shutdownFuture = pool.submit { host.shutdownAll() }
            shutdownFuture.get(5, TimeUnit.SECONDS)

            allowCreateFinish.countDown()
            val sessionId = createFuture.get(5, TimeUnit.SECONDS)
            assertEquals(0L, sessionId)
            assertEquals(0, host.sessionCount())
            assertEquals(0L, host.createSession())
            base.assertAllCreatedDestroyedExactlyOnce()
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun binderDeathAndCreateConcurrently_destroysEveryHandleOnce() {
        repeat(30) {
            val ops = FakeSessionOps()
            val host = WayshimRootHost(1000, ops)
            val exitCalls = AtomicInteger(0)
            val startGate = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(4)
            try {
                val futures = ArrayList<Future<*>>()
                repeat(3) {
                    futures.add(pool.submit {
                        awaitGate(startGate)
                        host.createSession()
                    })
                }
                futures.add(pool.submit {
                    awaitGate(startGate)
                    host.handleClientDeath { exitCalls.incrementAndGet() }
                })
                startGate.countDown()
                futures.forEach { it.get(5, TimeUnit.SECONDS) }
                assertEquals(1, exitCalls.get())
                assertEquals(0, host.sessionCount())
                assertEquals(0L, host.createSession())
                ops.assertAllCreatedDestroyedExactlyOnce()
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun destroyAndRpcConcurrently_waitsForInFlightRpcBeforeDestroy() {
        val ops = FakeSessionOps()
        val host = WayshimRootHost(1000, ops)
        val id = host.createSession()
        assertTrue(id > 0L)

        val enteredRpc = CountDownLatch(1)
        val releaseRpc = CountDownLatch(1)
        val destroyedDuringRpc = AtomicBoolean(false)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val rpcFuture = pool.submit<Boolean> {
                host.runWithSession(id) { handle ->
                    enteredRpc.countDown()
                    try {
                        assertTrue(releaseRpc.await(5, TimeUnit.SECONDS))
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    val d = ops.destroyCounts[handle]
                    if (d != null && d.get() > 0) destroyedDuringRpc.set(true)
                }
            }

            assertTrue(enteredRpc.await(5, TimeUnit.SECONDS))
            val destroyFuture = pool.submit { host.destroySession(id) }
            Thread.sleep(30)
            assertFalse(destroyFuture.isDone)

            releaseRpc.countDown()
            assertTrue(rpcFuture.get(5, TimeUnit.SECONDS))
            destroyFuture.get(5, TimeUnit.SECONDS)

            assertFalse(destroyedDuringRpc.get())
            assertFalse(host.runWithSession(id) {})
            assertEquals(0, host.sessionCount())
            ops.assertAllCreatedDestroyedExactlyOnce()
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun duplicateDestroySameSession_destroysExactlyOnce() {
        val ops = FakeSessionOps()
        val host = WayshimRootHost(1000, ops)
        val id = host.createSession()
        assertTrue(id > 0L)

        val startGate = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = (0 until 4).map {
                pool.submit {
                    awaitGate(startGate)
                    host.destroySession(id)
                }
            }
            startGate.countDown()
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
            host.destroySession(id)
            assertEquals(0, host.sessionCount())
            ops.assertAllCreatedDestroyedExactlyOnce()
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun nativeCreateFailure_returnsZeroWithoutPublishOrDestroy() {
        val setStateCalls = AtomicInteger(0)
        val destroyCalls = AtomicInteger(0)
        val host = WayshimRootHost(1000, object : WayshimRootHost.SessionOps {
            override fun create(): Long = 0L
            override fun setStateTarget(handle: Long, target: Runnable) {
                setStateCalls.incrementAndGet()
            }
            override fun destroy(handle: Long) {
                destroyCalls.incrementAndGet()
            }
        })

        assertEquals(0L, host.createSession())
        assertEquals(0, setStateCalls.get())
        assertEquals(0, destroyCalls.get())
        assertEquals(0, host.sessionCount())
        host.shutdownAll()
    }

    @Test
    fun stateTargetInitFailure_destroysCreatedHandleOnce() {
        val base = FakeSessionOps()
        val host = WayshimRootHost(1000, object : WayshimRootHost.SessionOps {
            override fun create(): Long = base.create()
            override fun setStateTarget(handle: Long, target: Runnable) {
                throw IllegalStateException("simulated state target init failure")
            }
            override fun destroy(handle: Long) = base.destroy(handle)
        })

        try {
            host.createSession()
            fail("Expected IllegalStateException")
        } catch (_: IllegalStateException) {
        }
        assertEquals(0, host.sessionCount())
        base.assertAllCreatedDestroyedExactlyOnce()
        host.shutdownAll()
    }

    @Test
    fun concurrentMultiSessionCreateAndDestroy_hasNoLeakOrDoubleDestroy() {
        val ops = FakeSessionOps()
        val host = WayshimRootHost(1000, ops)
        val ids = Collections.synchronizedList(ArrayList<Long>())
        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures = (0 until 8).map {
                pool.submit {
                    for (i in 0 until 20) {
                        val id = host.createSession()
                        if (id > 0L) {
                            ids.add(id)
                            host.runWithSession(id) {}
                            if (i % 2 == 0) host.destroySession(id)
                        }
                    }
                }
            }
            futures.forEach { it.get(10, TimeUnit.SECONDS) }
            host.shutdownAll()
            assertEquals(0, host.sessionCount())
            assertEquals(160, ids.size)
            ops.assertAllCreatedDestroyedExactlyOnce()
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun repeatedShutdownAll_isIdempotentAndRejectsNewSessions() {
        val ops = FakeSessionOps()
        val host = WayshimRootHost(1000, ops)
        assertTrue(host.createSession() > 0L)
        assertTrue(host.createSession() > 0L)

        val startGate = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = (0 until 4).map {
                pool.submit {
                    awaitGate(startGate)
                    host.shutdownAll()
                }
            }
            startGate.countDown()
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
            host.shutdownAll()
            assertEquals(0L, host.createSession())
            assertEquals(0, host.sessionCount())
            ops.assertAllCreatedDestroyedExactlyOnce()
        } finally {
            pool.shutdownNow()
        }
    }

    private fun awaitGate(latch: CountDownLatch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS))
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
