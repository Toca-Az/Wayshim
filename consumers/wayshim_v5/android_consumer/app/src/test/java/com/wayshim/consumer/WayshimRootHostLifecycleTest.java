package com.wayshim.consumer;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class WayshimRootHostLifecycleTest {

    private static final class FakeSessionOps implements WayshimRootHost.SessionOps {
        final AtomicLong nextHandle = new AtomicLong(100L);
        final ConcurrentHashMap<Long, AtomicInteger> destroyCounts = new ConcurrentHashMap<>();
        final Set<Long> createdHandles = ConcurrentHashMap.newKeySet();
        final AtomicInteger setStateTargetCalls = new AtomicInteger(0);

        @Override
        public long create() {
            long h = nextHandle.getAndIncrement();
            createdHandles.add(h);
            destroyCounts.put(h, new AtomicInteger(0));
            return h;
        }

        @Override
        public void setStateTarget(long handle, Runnable target) {
            setStateTargetCalls.incrementAndGet();
        }

        @Override
        public void destroy(long handle) {
            destroyCounts.computeIfAbsent(handle, k -> new AtomicInteger(0)).incrementAndGet();
        }

        void assertAllCreatedDestroyedExactlyOnce() {
            for (long h : createdHandles) {
                AtomicInteger count = destroyCounts.get(h);
                assertEquals("Handle " + h + " destroy count", 1, count != null ? count.get() : 0);
            }
            assertEquals(createdHandles.size(), destroyCounts.size());
        }
    }

    @Test
    public void createAndShutdownConcurrently_destroysInFlightHandleOnceAndBlocksPublish() throws Exception {
        CountDownLatch inCreate = new CountDownLatch(1);
        CountDownLatch allowCreateFinish = new CountDownLatch(1);
        FakeSessionOps base = new FakeSessionOps();
        WayshimRootHost.SessionOps blockingOps = new WayshimRootHost.SessionOps() {
            @Override
            public long create() {
                long h = base.create();
                inCreate.countDown();
                try {
                    assertTrue(allowCreateFinish.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return h;
            }

            @Override
            public void setStateTarget(long handle, Runnable target) {
                base.setStateTarget(handle, target);
            }

            @Override
            public void destroy(long handle) {
                base.destroy(handle);
            }
        };

        WayshimRootHost host = new WayshimRootHost(1000, blockingOps);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Long> createFuture = pool.submit(host::createSession);
            assertTrue(inCreate.await(5, TimeUnit.SECONDS));

            Future<?> shutdownFuture = pool.submit(host::shutdownAll);
            shutdownFuture.get(5, TimeUnit.SECONDS);

            allowCreateFinish.countDown();
            long sessionId = createFuture.get(5, TimeUnit.SECONDS);
            assertEquals(0L, sessionId);
            assertEquals(0, host.sessionCount());
            assertEquals(0L, host.createSession());
            base.assertAllCreatedDestroyedExactlyOnce();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void binderDeathAndCreateConcurrently_destroysEveryHandleOnce() throws Exception {
        for (int iter = 0; iter < 30; iter++) {
            FakeSessionOps ops = new FakeSessionOps();
            WayshimRootHost host = new WayshimRootHost(1000, ops);
            AtomicInteger exitCalls = new AtomicInteger(0);
            CountDownLatch startGate = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(4);
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (int i = 0; i < 3; i++) {
                    futures.add(pool.submit(() -> {
                        awaitGate(startGate);
                        host.createSession();
                    }));
                }
                futures.add(pool.submit(() -> {
                    awaitGate(startGate);
                    host.handleClientDeath(exitCalls::incrementAndGet);
                }));
                startGate.countDown();
                for (Future<?> f : futures) {
                    f.get(5, TimeUnit.SECONDS);
                }
                assertEquals(1, exitCalls.get());
                assertEquals(0, host.sessionCount());
                assertEquals(0L, host.createSession());
                ops.assertAllCreatedDestroyedExactlyOnce();
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    public void destroyAndRpcConcurrently_waitsForInFlightRpcBeforeDestroy() throws Exception {
        FakeSessionOps ops = new FakeSessionOps();
        WayshimRootHost host = new WayshimRootHost(1000, ops);
        long id = host.createSession();
        assertTrue(id > 0L);

        CountDownLatch enteredRpc = new CountDownLatch(1);
        CountDownLatch releaseRpc = new CountDownLatch(1);
        AtomicBoolean destroyedDuringRpc = new AtomicBoolean(false);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> rpcFuture = pool.submit(() -> host.runWithSession(id, handle -> {
                enteredRpc.countDown();
                try {
                    assertTrue(releaseRpc.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                AtomicInteger d = ops.destroyCounts.get(handle);
                if (d != null && d.get() > 0) {
                    destroyedDuringRpc.set(true);
                }
            }));

            assertTrue(enteredRpc.await(5, TimeUnit.SECONDS));
            Future<?> destroyFuture = pool.submit(() -> host.destroySession(id));
            Thread.sleep(30);
            assertFalse(destroyFuture.isDone());

            releaseRpc.countDown();
            assertTrue(rpcFuture.get(5, TimeUnit.SECONDS));
            destroyFuture.get(5, TimeUnit.SECONDS);

            assertFalse(destroyedDuringRpc.get());
            assertFalse(host.runWithSession(id, h -> {}));
            assertEquals(0, host.sessionCount());
            ops.assertAllCreatedDestroyedExactlyOnce();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void duplicateDestroySameSession_destroysExactlyOnce() throws Exception {
        FakeSessionOps ops = new FakeSessionOps();
        WayshimRootHost host = new WayshimRootHost(1000, ops);
        long id = host.createSession();
        assertTrue(id > 0L);

        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    awaitGate(startGate);
                    host.destroySession(id);
                }));
            }
            startGate.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
            host.destroySession(id);
            assertEquals(0, host.sessionCount());
            ops.assertAllCreatedDestroyedExactlyOnce();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void nativeCreateFailure_returnsZeroWithoutPublishOrDestroy() {
        AtomicInteger setStateCalls = new AtomicInteger(0);
        AtomicInteger destroyCalls = new AtomicInteger(0);
        WayshimRootHost host = new WayshimRootHost(1000, new WayshimRootHost.SessionOps() {
            @Override
            public long create() {
                return 0L;
            }

            @Override
            public void setStateTarget(long handle, Runnable target) {
                setStateCalls.incrementAndGet();
            }

            @Override
            public void destroy(long handle) {
                destroyCalls.incrementAndGet();
            }
        });

        assertEquals(0L, host.createSession());
        assertEquals(0, setStateCalls.get());
        assertEquals(0, destroyCalls.get());
        assertEquals(0, host.sessionCount());
        host.shutdownAll();
    }

    @Test
    public void stateTargetInitFailure_destroysCreatedHandleOnce() {
        FakeSessionOps base = new FakeSessionOps();
        WayshimRootHost host = new WayshimRootHost(1000, new WayshimRootHost.SessionOps() {
            @Override
            public long create() {
                return base.create();
            }

            @Override
            public void setStateTarget(long handle, Runnable target) {
                throw new IllegalStateException("simulated state target init failure");
            }

            @Override
            public void destroy(long handle) {
                base.destroy(handle);
            }
        });

        try {
            host.createSession();
            fail("Expected IllegalStateException");
        } catch (IllegalStateException expected) {
            // expected
        }
        assertEquals(0, host.sessionCount());
        base.assertAllCreatedDestroyedExactlyOnce();
        host.shutdownAll();
    }

    @Test
    public void concurrentMultiSessionCreateAndDestroy_hasNoLeakOrDoubleDestroy() throws Exception {
        FakeSessionOps ops = new FakeSessionOps();
        WayshimRootHost host = new WayshimRootHost(1000, ops);
        List<Long> ids = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 20; i++) {
                        long id = host.createSession();
                        if (id > 0L) {
                            ids.add(id);
                            host.runWithSession(id, h -> {});
                            if (i % 2 == 0) {
                                host.destroySession(id);
                            }
                        }
                    }
                }));
            }
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
            host.shutdownAll();
            assertEquals(0, host.sessionCount());
            assertEquals(160, ids.size());
            ops.assertAllCreatedDestroyedExactlyOnce();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void repeatedShutdownAll_isIdempotentAndRejectsNewSessions() throws Exception {
        FakeSessionOps ops = new FakeSessionOps();
        WayshimRootHost host = new WayshimRootHost(1000, ops);
        assertTrue(host.createSession() > 0L);
        assertTrue(host.createSession() > 0L);

        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    awaitGate(startGate);
                    host.shutdownAll();
                }));
            }
            startGate.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
            host.shutdownAll();
            assertEquals(0L, host.createSession());
            assertEquals(0, host.sessionCount());
            ops.assertAllCreatedDestroyedExactlyOnce();
        } finally {
            pool.shutdownNow();
        }
    }

    private static void awaitGate(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
