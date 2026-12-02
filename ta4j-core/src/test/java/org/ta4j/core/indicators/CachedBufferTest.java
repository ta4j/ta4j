/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for {@link CachedBuffer}.
 */
public class CachedBufferTest {

    @Test
    public void testBasicGetOrCompute() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);
        AtomicInteger computations = new AtomicInteger(0);

        Integer result = buffer.getOrCompute(5, i -> {
            computations.incrementAndGet();
            return i * 2;
        });

        assertEquals(Integer.valueOf(10), result);
        assertEquals(1, computations.get());

        // Second call should use cache
        result = buffer.getOrCompute(5, i -> {
            computations.incrementAndGet();
            return i * 2;
        });

        assertEquals(Integer.valueOf(10), result);
        assertEquals(1, computations.get());
    }

    @Test
    public void testSynchronizeShrinksAndLazilyRegrowsCapacity() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(Integer.MAX_VALUE);
        for (int i = 0; i < 10; i++) {
            buffer.put(i, i);
        }

        assertEquals(9, buffer.synchronize(5, 3, -1));
        assertEquals(7, buffer.getFirstCachedIndex());
        assertNull(buffer.get(6));
        assertEquals(Integer.valueOf(7), buffer.get(7));
        assertEquals(Integer.valueOf(9), buffer.get(9));

        buffer.synchronize(7, 6, -1);
        buffer.put(10, 10);
        buffer.put(6, 6);

        assertEquals(6, buffer.getFirstCachedIndex());
        assertEquals(10, buffer.getHighestResultIndex());
        for (int i = 6; i <= 10; i++) {
            assertEquals(Integer.valueOf(i), buffer.get(i));
        }
    }

    @Test
    public void testSynchronizeInvalidatesTailAndDiscardsRemovedPrefix() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);
        for (int i = 0; i < 8; i++) {
            buffer.put(i, i);
        }

        assertEquals(4, buffer.synchronize(2, 10, 5));
        assertEquals(2, buffer.getFirstCachedIndex());
        assertEquals(Integer.valueOf(2), buffer.get(2));
        assertEquals(Integer.valueOf(4), buffer.get(4));
        assertNull(buffer.get(5));

        buffer.put(5, 50);
        assertEquals(Integer.valueOf(50), buffer.get(5));
        assertNull(buffer.get(6));
    }

    @Test
    public void testAdjacentReverseExpansionPreservesOverlappingValues() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(4);
        for (int i = 6; i <= 9; i++) {
            buffer.put(i, i);
        }

        for (int i = 5; i >= 0; i--) {
            buffer.put(i, i);
            assertEquals(i, buffer.getFirstCachedIndex());
            assertEquals(i + 3, buffer.getHighestResultIndex());
            for (int retained = i; retained <= i + 3; retained++) {
                assertEquals(Integer.valueOf(retained), buffer.get(retained));
            }
        }
    }

    @Test
    public void testFullInvalidationReleasesExpandedStorageAndRegrowsLazily() {
        CachedBuffer<Object> buffer = CachedBuffer.of(Integer.MAX_VALUE);
        for (int i = 0; i < 600; i++) {
            buffer.put(i, new Object());
        }
        assertEquals(1024, buffer.getCapacity());

        buffer.invalidateFrom(0);

        assertEquals(512, buffer.getCapacity());
        assertEquals(-1, buffer.getFirstCachedIndex());
        assertEquals(-1, buffer.getHighestResultIndex());
        for (int i = 0; i < 600; i++) {
            assertFalse(buffer.isCached(i));
        }

        for (int i = 0; i < 600; i++) {
            buffer.put(i, new Object());
        }
        assertEquals(1024, buffer.getCapacity());
    }

    @Test
    public void testSynchronizeClearsWhenRetentionPassesCachedRange() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);
        for (int i = 0; i < 5; i++) {
            buffer.put(i, i);
        }

        assertEquals(-1, buffer.synchronize(9, 10, -1));

        assertEquals(-1, buffer.getFirstCachedIndex());
        assertEquals(-1, buffer.getHighestResultIndex());
        assertFalse(buffer.isCached(4));
    }

    @Test
    public void testGetOrElseDistinguishesMissingFromCachedNull() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);
        buffer.put(3, 30);
        buffer.put(4, null);

        assertEquals(30, buffer.getOrElse(3, () -> -1));
        assertNull(buffer.getOrElse(4, () -> -1));
        assertEquals(-1, buffer.getOrElse(5, () -> -1));

        buffer.synchronize(4, 10, -1);

        assertEquals(-1, buffer.getOrElse(3, () -> -1));
    }

    @Test
    public void testSynchronizeClearsWhenChangeIsAtOrBelowFirstCachedIndex() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);
        for (int i = 3; i < 8; i++) {
            buffer.put(i, i);
        }

        assertEquals(-1, buffer.synchronize(3, 10, 3));

        assertEquals(-1, buffer.getFirstCachedIndex());
        assertEquals(-1, buffer.getHighestResultIndex());
        assertFalse(buffer.isCached(7));
    }

    @Test
    public void testWriteStampFlipsDuringWriteLockAndReturnsEvenAfterwards() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);

        long initialStamp = buffer.getWriteStamp();
        assertEquals(0L, initialStamp & 1L, "writeStamp should start even");

        AtomicLong stampDuringWrite = new AtomicLong(Long.MIN_VALUE);
        buffer.prefillUntil(0, 1, i -> {
            stampDuringWrite.set(buffer.getWriteStamp());
            return i;
        });

        long capturedStamp = stampDuringWrite.get();
        assertEquals(1L, capturedStamp & 1L, "writeStamp should be odd while write lock held");

        long finalStamp = buffer.getWriteStamp();
        assertEquals(0L, finalStamp & 1L, "writeStamp should be even after write completes");
        assertEquals(initialStamp + 2L, finalStamp, "Outer write lock should flip stamp twice");
    }

    @Test
    public void testPrefillUntilReleasesWriteLockAndRestoresEvenStampWhenCalculatorThrows() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);

        assertThrows(IllegalStateException.class, () -> buffer.prefillUntil(0, 2, i -> {
            if (i == 1) {
                throw new IllegalStateException("boom");
            }
            return i;
        }));

        assertFalse(buffer.isWriteLockedByCurrentThread(), "write lock should be released after exception");
        assertEquals(0L, buffer.getWriteStamp() & 1L, "writeStamp should return to an even value after exception");
        assertEquals(Integer.valueOf(0), buffer.get(0), "successful values before the exception should remain cached");
        assertNull(buffer.get(1), "failed index should not be cached");
    }

    @Test
    public void testRingBufferEvictionWithSmallCapacity() {
        // Test with small maximumBarCount (3) and >10 bars to verify wraparound
        CachedBuffer<Integer> buffer = CachedBuffer.of(3);
        AtomicInteger computations = new AtomicInteger(0);

        // Fill indices 0, 1, 2
        for (int i = 0; i < 3; i++) {
            buffer.getOrCompute(i, x -> {
                computations.incrementAndGet();
                return x * 10;
            });
        }
        assertEquals(3, computations.get());
        assertEquals(0, buffer.getFirstCachedIndex());
        assertEquals(2, buffer.getHighestResultIndex());

        // Add indices 3, 4, 5 - should evict 0, 1, 2
        for (int i = 3; i < 6; i++) {
            buffer.getOrCompute(i, x -> {
                computations.incrementAndGet();
                return x * 10;
            });
        }
        assertEquals(6, computations.get());
        assertEquals(3, buffer.getFirstCachedIndex());
        assertEquals(5, buffer.getHighestResultIndex());

        // Verify values 3, 4, 5 are still cached
        int prevComputations = computations.get();
        assertEquals(Integer.valueOf(30), buffer.get(3));
        assertEquals(Integer.valueOf(40), buffer.get(4));
        assertEquals(Integer.valueOf(50), buffer.get(5));
        assertEquals(prevComputations, computations.get()); // No new computations

        // Values 0, 1, 2 should be evicted (null)
        assertNull(buffer.get(0));
        assertNull(buffer.get(1));
        assertNull(buffer.get(2));

        // Continue advancing to 10+ to test full wraparound
        for (int i = 6; i <= 12; i++) {
            buffer.getOrCompute(i, x -> {
                computations.incrementAndGet();
                return x * 10;
            });
        }

        // Buffer should contain 10, 11, 12
        assertEquals(10, buffer.getFirstCachedIndex());
        assertEquals(12, buffer.getHighestResultIndex());

        assertEquals(Integer.valueOf(100), buffer.get(10));
        assertEquals(Integer.valueOf(110), buffer.get(11));
        assertEquals(Integer.valueOf(120), buffer.get(12));
    }

    @Test
    public void testConcurrentAccessSingleComputationPerIndex() throws InterruptedException {
        CachedBuffer<Integer> buffer = CachedBuffer.of(100);
        AtomicInteger computations = new AtomicInteger(0);

        int threads = 8;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);

        for (int i = 0; i < threads; i++) {
            executor.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    buffer.getOrCompute(42, x -> {
                        computations.incrementAndGet();
                        // Simulate some work
                        try {
                            Thread.sleep(10);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return x * 2;
                    });
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();
        start.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS), "Concurrent tasks did not finish in time");
        executor.shutdownNow();

        // Only one computation should occur despite concurrent access
        assertEquals(1, computations.get(), "Only one computation should be performed for the same index");
    }

    @Test
    public void testPrefillUntil() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(100);
        AtomicInteger computations = new AtomicInteger(0);

        // Prefill 0 to 9 (exclusive of 10)
        buffer.prefillUntil(0, 10, i -> {
            computations.incrementAndGet();
            return i * 3;
        });

        assertEquals(10, computations.get());
        assertEquals(0, buffer.getFirstCachedIndex());
        assertEquals(9, buffer.getHighestResultIndex());

        // Verify all values
        for (int i = 0; i < 10; i++) {
            assertEquals(Integer.valueOf(i * 3), buffer.get(i));
        }

        // Another prefill should not recompute existing values
        computations.set(0);
        buffer.prefillUntil(5, 15, i -> {
            computations.incrementAndGet();
            return i * 3;
        });

        // Should only compute 10-14 (5 values)
        assertEquals(5, computations.get());
        assertEquals(14, buffer.getHighestResultIndex());
    }

    @Test
    public void testPrefillUntilFillsHolesFromFirstMissingIndex() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(64);

        for (int i = 0; i < 100; i++) {
            buffer.put(i, i);
        }
        // A backward read truncates the retained tail, leaving the hole [11, 35]
        // inside the represented [10, 73] range.
        buffer.put(10, 10);

        assertFalse(buffer.isCached(20));
        assertTrue(buffer.isCached(50));
        assertEquals(11, buffer.recursivePrefillStart(10, 20));

        // A prefill starting inside the hole must fill it, not jump past the
        // reported highest index and skip the gap. Only the range at or above
        // the requested start index is filled.
        buffer.prefillUntil(15, 40, i -> i);

        assertTrue(buffer.isCached(20));
        assertEquals(Integer.valueOf(20), buffer.get(20));
        assertTrue(buffer.isCached(39));
        assertEquals(Integer.valueOf(50), buffer.get(50));
        assertEquals(11, buffer.recursivePrefillStart(10, 14));

        // A prefill rooted at the first missing index completes the whole hole.
        buffer.prefillUntil(11, 40, i -> i);

        assertEquals(14, buffer.recursivePrefillStart(10, 14));
    }

    @Test
    public void testClear() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);

        buffer.put(0, 100);
        buffer.put(1, 200);
        buffer.put(2, 300);

        assertEquals(0, buffer.getFirstCachedIndex());
        assertEquals(2, buffer.getHighestResultIndex());

        buffer.clear();

        assertEquals(-1, buffer.getFirstCachedIndex());
        assertEquals(-1, buffer.getHighestResultIndex());
        assertNull(buffer.get(0));
        assertNull(buffer.get(1));
        assertNull(buffer.get(2));
    }

    @Test
    public void testInvalidateFrom() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);

        for (int i = 0; i < 5; i++) {
            buffer.put(i, i * 10);
        }

        assertEquals(0, buffer.getFirstCachedIndex());
        assertEquals(4, buffer.getHighestResultIndex());

        // Invalidate from index 2
        buffer.invalidateFrom(2);

        assertEquals(0, buffer.getFirstCachedIndex());
        assertEquals(1, buffer.getHighestResultIndex());

        // Values 0, 1 should still be cached
        assertEquals(Integer.valueOf(0), buffer.get(0));
        assertEquals(Integer.valueOf(10), buffer.get(1));

        // Values 2, 3, 4 should be invalidated
        assertNull(buffer.get(2));
        assertNull(buffer.get(3));
        assertNull(buffer.get(4));
    }

    @Test
    public void testInvalidateFromNegativeClearsAll() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);

        buffer.put(0, 100);
        buffer.put(1, 200);

        buffer.invalidateFrom(-1);

        assertEquals(-1, buffer.getFirstCachedIndex());
        assertEquals(-1, buffer.getHighestResultIndex());
    }

    @Test
    public void testInvalidateFromBeyondHighestIsNoOp() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);

        buffer.put(0, 100);
        buffer.put(1, 200);

        buffer.invalidateFrom(10);

        assertEquals(0, buffer.getFirstCachedIndex());
        assertEquals(1, buffer.getHighestResultIndex());
        assertEquals(Integer.valueOf(100), buffer.get(0));
        assertEquals(Integer.valueOf(200), buffer.get(1));
    }

    @Test
    public void testUnboundedBufferGrows() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(Integer.MAX_VALUE);

        // Store values at large indices
        buffer.put(0, 0);
        buffer.put(1000, 1000);

        assertEquals(Integer.valueOf(0), buffer.get(0));
        assertEquals(Integer.valueOf(1000), buffer.get(1000));
        assertEquals(0, buffer.getFirstCachedIndex());
        assertEquals(1000, buffer.getHighestResultIndex());
    }

    @Test
    public void testIsInRange() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);

        assertFalse(buffer.isInRange(0));

        buffer.put(5, 50);
        buffer.put(7, 70);

        assertTrue(buffer.isInRange(5));
        assertTrue(buffer.isInRange(6));
        assertTrue(buffer.isInRange(7));
        assertFalse(buffer.isInRange(4));
        assertFalse(buffer.isInRange(8));
    }

    @Test
    public void testStoreBeforeFirstCachedIndexInBoundedBuffer() {
        // Test storing an index before firstCachedIndex in a bounded buffer
        // This is the bug case: the slot mapping becomes inconsistent
        CachedBuffer<Integer> buffer = CachedBuffer.of(5);

        // First, store values at indices 10, 11, 12, 13, 14 (fills capacity)
        for (int i = 10; i < 15; i++) {
            buffer.put(i, i * 100);
        }

        assertEquals(10, buffer.getFirstCachedIndex());
        assertEquals(14, buffer.getHighestResultIndex());

        // Verify initial values are correct
        assertEquals(Integer.valueOf(1000), buffer.get(10));
        assertEquals(Integer.valueOf(1100), buffer.get(11));
        assertEquals(Integer.valueOf(1200), buffer.get(12));
        assertEquals(Integer.valueOf(1300), buffer.get(13));
        assertEquals(Integer.valueOf(1400), buffer.get(14));

        // Now store at index 8 (before firstCachedIndex). This should clear the buffer
        // and restart since slot mapping would be broken
        buffer.put(8, 800);

        // The value at index 8 should be retrievable
        assertEquals(Integer.valueOf(800), buffer.get(8));

        Integer val10 = buffer.get(10);
        Integer val11 = buffer.get(11);

        // These should either be null (buffer was cleared) or correct values (buffer
        // rebuilt)
        // They should NOT be wrong values due to slot mapping inconsistency
        if (val10 != null) {
            assertEquals(Integer.valueOf(1000), val10, "Value at index 10 should be correct if still cached");
        }
        if (val11 != null) {
            assertEquals(Integer.valueOf(1100), val11, "Value at index 11 should be correct if still cached");
        }
    }

    @Test
    public void testStoreBeforeFirstCachedIndexWithEviction() {
        // Bounded buffer with backward insert should rebuild to avoid stale slots
        CachedBuffer<Integer> buffer = CachedBuffer.of(3);

        // Store at indices 5, 6, 7 (fills capacity of 3)
        buffer.put(5, 500);
        buffer.put(6, 600);
        buffer.put(7, 700);

        assertEquals(5, buffer.getFirstCachedIndex());
        assertEquals(7, buffer.getHighestResultIndex());

        // Insert before firstCachedIndex; buffer should rebuild and keep consistency
        buffer.put(2, 200);

        // The value at index 2 should be retrievable
        assertEquals(Integer.valueOf(200), buffer.get(2));

        // After rebuild, firstCachedIndex should be 2 and highestResultIndex should
        // not exceed capacity window
        assertEquals(2, buffer.getFirstCachedIndex());
        assertTrue(buffer.getHighestResultIndex() >= 2 && buffer.getHighestResultIndex() <= 4);

        // Any retained overlapping values must be correct, not stale
        Integer val3 = buffer.get(3);
        Integer val4 = buffer.get(4);
        // Indices 3 and 4 were never stored, so they must be null
        assertNull(val3, "Index 3 was never stored, should be null");
        assertNull(val4, "Index 4 was never stored, should be null");
    }

    @Test
    public void testStoreBeforeFirstCachedIndexSlotMappingConsistency() {
        // This test specifically verifies that slot mapping remains consistent
        // after storing before firstCachedIndex
        CachedBuffer<Integer> buffer = CachedBuffer.of(3);

        // Store at indices 5, 6, 7
        // Slot mapping: index 5 -> slot 0, index 6 -> slot 1, index 7 -> slot 2
        buffer.put(5, 555);
        buffer.put(6, 666);
        buffer.put(7, 777);

        // Verify initial state
        assertEquals(Integer.valueOf(555), buffer.get(5));
        assertEquals(Integer.valueOf(666), buffer.get(6));
        assertEquals(Integer.valueOf(777), buffer.get(7));

        // Now store at index 3 (before firstCachedIndex=5)
        buffer.put(3, 333);

        // The value we just stored should be correct (slot 0 was overwritten)
        assertEquals(Integer.valueOf(333), buffer.get(3), "Value at index 3 should be what we stored");

        Integer val4 = buffer.get(4);
        assertNull(val4, "Index 4 was never stored, must be null (not stale value from old index 6)");

        if (buffer.isInRange(5)) {
            Integer val5 = buffer.get(5);
            if (val5 != null) {
                assertEquals(Integer.valueOf(555), val5, "Index 5 should have its original value 555, not stale 777");
            }
        }
    }

    @Test
    public void testNullValueCaching() {
        // Test that null values are cached correctly and not recomputed
        CachedBuffer<String> buffer = CachedBuffer.of(10);
        AtomicInteger computations = new AtomicInteger(0);

        // First call: compute null value
        String result1 = buffer.getOrCompute(5, i -> {
            computations.incrementAndGet();
            return null; // Legitimate null return value
        });

        assertNull(result1, "First call should return null");
        assertEquals(1, computations.get(), "Should have computed once");

        // Second call: should use cached null, not recompute
        String result2 = buffer.getOrCompute(5, i -> {
            computations.incrementAndGet();
            return null;
        });

        assertNull(result2, "Second call should return cached null");
        assertEquals(1, computations.get(), "Should not recompute - null is cached");

        // Verify get() also returns cached null
        String result3 = buffer.get(5);
        assertNull(result3, "get() should return cached null");
    }

    @Test
    public void testIsCachedDistinguishesNotComputedFromCachedNull() {
        CachedBuffer<String> buffer = CachedBuffer.of(10);

        // Index 5 has not been computed yet
        assertFalse(buffer.isCached(5), "Index 5 should not be cached initially");
        assertNull(buffer.get(5), "get() should return null for not-computed index");

        // Cache a null value at index 5
        buffer.getOrCompute(5, i -> null);

        // Now index 5 is cached (with null value)
        assertTrue(buffer.isCached(5), "Index 5 should be cached after computation");
        assertNull(buffer.get(5), "get() should still return null for cached null value");

        // Index 6 is still not cached
        assertFalse(buffer.isCached(6), "Index 6 should not be cached");
    }

    @Test
    public void testIsCachedWithNonNullValues() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);

        assertFalse(buffer.isCached(3), "Index should not be cached initially");

        buffer.put(3, 300);

        assertTrue(buffer.isCached(3), "Index should be cached after put");
        assertEquals(Integer.valueOf(300), buffer.get(3));

        // Out-of-range index
        assertFalse(buffer.isCached(100), "Out-of-range index should not be cached");
    }

    @Test
    public void testConcurrentBufferGrowthStress() throws InterruptedException {
        // Stress test: multiple threads concurrently writing to an unbounded buffer
        // that must grow. Modest thread count is sufficient to expose race conditions.
        CachedBuffer<Integer> buffer = CachedBuffer.of(Integer.MAX_VALUE);
        int threads = 8;
        int operationsPerThread = 200;
        AtomicInteger computations = new AtomicInteger(0);

        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);

        for (int t = 0; t < threads; t++) {
            final int threadId = t;
            executor.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    // Each thread writes to its own range of indices
                    int baseIndex = threadId * operationsPerThread;
                    for (int i = 0; i < operationsPerThread; i++) {
                        int index = baseIndex + i;
                        buffer.getOrCompute(index, x -> {
                            computations.incrementAndGet();
                            return x * 2;
                        });
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();
        start.countDown();
        assertTrue(done.await(60, TimeUnit.SECONDS), "Stress test did not complete in time");
        executor.shutdownNow();

        // All indices should have been computed exactly once
        assertEquals(threads * operationsPerThread, computations.get(), "Each index should be computed exactly once");

        // Verify all values are correct
        for (int t = 0; t < threads; t++) {
            int baseIndex = t * operationsPerThread;
            for (int i = 0; i < operationsPerThread; i++) {
                int index = baseIndex + i;
                Integer value = buffer.get(index);
                assertEquals(Integer.valueOf(index * 2), value, "Value at index " + index + " should be correct");
            }
        }
    }

    @Test
    public void testConcurrentReadWriteStress() throws InterruptedException {
        // Stress test: mix of readers and writers operating concurrently.
        // Moderate iteration count catches race conditions without excessive runtime.
        CachedBuffer<Integer> buffer = CachedBuffer.of(100);
        int threads = 8;
        int iterationsPerThread = 500;
        AtomicInteger computations = new AtomicInteger(0);
        AtomicLong readChecksum = new AtomicLong(0);

        // Pre-populate some values
        for (int i = 0; i < 50; i++) {
            buffer.put(i, i * 10);
        }

        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);

        for (int t = 0; t < threads; t++) {
            final int threadId = t;
            executor.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    long localChecksum = 0;
                    for (int i = 0; i < iterationsPerThread; i++) {
                        if (threadId % 2 == 0) {
                            // Reader thread: read random indices
                            int index = (threadId * 7 + i) % 100;
                            Integer value = buffer.get(index);
                            if (value != null) {
                                localChecksum += value;
                            }
                        } else {
                            // Writer thread: compute or update values
                            int index = 50 + (threadId * 3 + i) % 50;
                            buffer.getOrCompute(index, x -> {
                                computations.incrementAndGet();
                                return x * 10;
                            });
                        }
                    }
                    readChecksum.addAndGet(localChecksum);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();
        start.countDown();
        assertTrue(done.await(60, TimeUnit.SECONDS), "Mixed read/write stress test did not complete in time");
        executor.shutdownNow();

        // Verify buffer integrity: all cached values should be consistent
        for (int i = 0; i < 100; i++) {
            Integer value = buffer.get(i);
            if (value != null) {
                assertEquals(Integer.valueOf(i * 10), value, "Cached value at index " + i + " should be index * 10");
            }
        }
    }

    @Test
    public void testLargeGapForwardEvictionDoesNotCorruptRange() {
        // Test case for bug: when a large gap requires evicting more items than
        // actually cached, firstCachedIndex was advanced by the calculated evictCount
        // instead of the actual number of evicted items, corrupting the range.
        CachedBuffer<Integer> buffer = CachedBuffer.of(5);

        // Cache values at indices 0, 1, 2 (3 entries, capacity is 5)
        buffer.put(0, 1000);
        buffer.put(1, 1001);
        buffer.put(2, 1002);

        assertEquals(0, buffer.getFirstCachedIndex());
        assertEquals(2, buffer.getHighestResultIndex());

        // Verify initial values
        assertEquals(Integer.valueOf(1000), buffer.get(0));
        assertEquals(Integer.valueOf(1001), buffer.get(1));
        assertEquals(Integer.valueOf(1002), buffer.get(2));

        // Now store at index 100 - a large jump.
        // newSize = (highestResultIndex - firstCachedIndex + 1) + gap
        // = (2 - 0 + 1) + (100 - 2) = 3 + 98 = 101
        // evictCount = 101 - 5 = 96
        // But we only have 3 cached entries (0, 1, 2)!
        // The loop should only clear 3 entries, not advance firstCachedIndex by 96.
        buffer.put(100, 2000);

        // After storing, the range should be valid:
        // - highestResultIndex should be 100
        assertEquals(100, buffer.getHighestResultIndex());

        // Critical assertion: when we evict all existing entries due to a large gap,
        // firstCachedIndex should be set to the new index (100), not an incorrect
        // value derived from adding evictCount to the old firstCachedIndex.
        // BUG: firstCachedIndex would be 96 (0 + 96) instead of 100
        assertEquals(100, buffer.getFirstCachedIndex(),
                "When all entries are evicted by large gap, firstCachedIndex should equal new index");

        // The stored value should be correct
        assertEquals(Integer.valueOf(2000), buffer.get(100));

        // Indices in the "phantom" range (if bug existed) should not return values
        Integer val96 = buffer.get(96);
        Integer val97 = buffer.get(97);
        Integer val98 = buffer.get(98);
        Integer val99 = buffer.get(99);

        // All these should be null - they were never stored
        assertNull(val96, "Index 96 was never stored, must be null");
        assertNull(val97, "Index 97 was never stored, must be null");
        assertNull(val98, "Index 98 was never stored, must be null");
        assertNull(val99, "Index 99 was never stored, must be null");

        // Also verify that old indices are properly evicted
        assertNull(buffer.get(0), "Index 0 should be evicted");
        assertNull(buffer.get(1), "Index 1 should be evicted");
        assertNull(buffer.get(2), "Index 2 should be evicted");
    }

    @Test
    public void testLargeGapForwardEvictionPreservesInvariant() {
        // Additional test: verify the invariant
        // highestResultIndex - firstCachedIndex + 1 <= capacity
        CachedBuffer<Integer> buffer = CachedBuffer.of(10);

        // Cache 5 values
        for (int i = 0; i < 5; i++) {
            buffer.put(i, i * 100);
        }

        assertEquals(0, buffer.getFirstCachedIndex());
        assertEquals(4, buffer.getHighestResultIndex());

        // Jump to index 1000
        buffer.put(1000, 9999);

        int first = buffer.getFirstCachedIndex();
        int highest = buffer.getHighestResultIndex();
        int rangeSize = highest - first + 1;

        // The invariant must hold: rangeSize <= capacity (10)
        assertTrue(rangeSize <= 10, "Range size (" + rangeSize + ") must be <= capacity (10)");

        // The new value should be retrievable
        assertEquals(Integer.valueOf(9999), buffer.get(1000));
    }

    @Test
    void backwardJumpPastCapacityStartsAtTheInsertedBar() {
        CachedBuffer<Integer> buffer = CachedBuffer.of(5);
        buffer.put(100, 1000);
        buffer.put(101, 1001);

        buffer.put(10, 2000);

        assertEquals(Integer.valueOf(2000), buffer.get(10));
        assertEquals(10, buffer.getHighestResultIndex());
        assertNull(buffer.get(100));
        assertNull(buffer.get(101));
    }

    @Test
    public void testOptimisticReadWithBufferGrowth() throws InterruptedException {
        // Test that optimistic reads work correctly when the buffer grows.
        // This verifies that using localBuffer.length (not capacity) for slot
        // calculation
        // is correct, since it matches the buffer we're actually reading from.
        CachedBuffer<Integer> buffer = CachedBuffer.of(Integer.MAX_VALUE); // Unbounded
        int readers = 4;
        int writers = 2;
        int iterations = 2000;
        AtomicInteger incorrectReads = new AtomicInteger(0);
        AtomicInteger maxIndex = new AtomicInteger(0);

        ExecutorService executor = Executors.newFixedThreadPool(readers + writers);
        CountDownLatch ready = new CountDownLatch(readers + writers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(readers + writers);

        // Writer threads that grow the buffer by writing at increasing indices
        for (int w = 0; w < writers; w++) {
            final int writerId = w;
            executor.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        // Write at progressively larger indices to trigger buffer growth
                        int index = writerId * iterations + i;
                        buffer.put(index, index); // Store index as value for verification
                        maxIndex.updateAndGet(current -> Math.max(current, index));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        // Reader threads verify values are correct (value == index when present)
        for (int r = 0; r < readers; r++) {
            executor.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    for (int i = 0; i < iterations * 2; i++) {
                        int index = i % (maxIndex.get() + 1);
                        Integer value = buffer.get(index);
                        // Value should be either null (not yet written or evicted) or equal to index
                        if (value != null && !value.equals(index)) {
                            incorrectReads.incrementAndGet();
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();
        start.countDown();
        assertTrue(done.await(60, TimeUnit.SECONDS), "Buffer growth read test did not complete in time");
        executor.shutdownNow();

        assertEquals(0, incorrectReads.get(), "No incorrect reads should occur during buffer growth");
    }

    @Test
    public void testOptimisticReadCorrectnessUnderContention() throws InterruptedException {
        // Test that optimistic reads never return wrong values under write contention.
        // Lower iteration count is sufficient to validate correctness without long
        // runtime.
        CachedBuffer<Integer> buffer = CachedBuffer.of(1000);
        int readers = 4;
        int writers = 2;
        int iterations = 1000;
        AtomicInteger incorrectReads = new AtomicInteger(0);

        // Pre-populate with known values
        for (int i = 0; i < 1000; i++) {
            buffer.put(i, i);
        }

        ExecutorService executor = Executors.newFixedThreadPool(readers + writers);
        CountDownLatch ready = new CountDownLatch(readers + writers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(readers + writers);

        // Reader threads verify values are correct
        for (int r = 0; r < readers; r++) {
            executor.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        int index = i % 1000;
                        Integer value = buffer.get(index);
                        // Value should be either null (evicted) or equal to index
                        if (value != null && !value.equals(index)) {
                            incorrectReads.incrementAndGet();
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        // Writer threads invalidate and recompute
        for (int w = 0; w < writers; w++) {
            final int writerId = w;
            executor.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    for (int i = 0; i < iterations / 10; i++) {
                        int index = (writerId * 100 + i) % 1000;
                        buffer.invalidateFrom(index);
                        buffer.put(index, index);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();
        start.countDown();
        assertTrue(done.await(60, TimeUnit.SECONDS), "Optimistic read test did not complete in time");
        executor.shutdownNow();

        assertEquals(0, incorrectReads.get(), "No incorrect reads should occur under contention");
    }

    @Test
    public void testReadOnlyQueriesInsideWriteLockReturnOwnStateWithoutDeadlock() {
        // A recursive calculate() runs while its thread holds the write lock (odd
        // stamp). Every read-only query must answer from the current state
        // without deadlocking and without leaving the write-locked section.
        CachedBuffer<Integer> buffer = CachedBuffer.of(1000);
        for (int i = 0; i < 10; i++) {
            buffer.put(i, i * 10);
        }
        long stampBefore = buffer.getWriteStamp();
        List<String> failures = new ArrayList<>();

        buffer.prefillUntil(10, 13, i -> {
            if ((buffer.getWriteStamp() & 1L) == 0L) {
                failures.add("stamp should be odd while prefilling " + i);
            }
            if (!buffer.isCached(i - 1) || !Integer.valueOf((i - 1) * 10).equals(buffer.get(i - 1))) {
                failures.add("previous value must be visible to the writer at " + i);
            }
            if (buffer.isCached(i)) {
                failures.add("index " + i + " must not be cached before it is stored");
            }
            if (buffer.getOrElse(i, () -> -1) != -1) {
                failures.add("getOrElse must report a miss at " + i);
            }
            if (buffer.getFirstCachedIndex() != 0 || buffer.getHighestResultIndex() != i - 1) {
                failures.add("range must be [0, " + (i - 1) + "] at " + i);
            }
            if (buffer.recursivePrefillStart(0, i) != i || buffer.recursivePrefillStart(0, i - 1) != i - 1) {
                failures.add("recursivePrefillStart must resume at the miss " + i);
            }
            if (!buffer.isInRange(i - 1) || buffer.isInRange(i) || buffer.getCapacity() < i) {
                failures.add("range/capacity queries inconsistent at " + i);
            }
            // a nested hit through getOrCompute must not recompute
            Integer previous = buffer.getOrCompute(i - 1, x -> {
                failures.add("cached predecessor recomputed at " + x);
                return -1;
            });
            if (!Integer.valueOf((i - 1) * 10).equals(previous)) {
                failures.add("nested getOrCompute returned " + previous + " at " + i);
            }
            return i * 10;
        });

        assertEquals(List.of(), failures);
        assertFalse(buffer.isWriteLockedByCurrentThread());
        assertEquals(stampBefore + 2L, buffer.getWriteStamp(), "only the outermost write section flips the stamp");
        assertEquals(12, buffer.getHighestResultIndex());
        assertEquals(Integer.valueOf(120), buffer.get(12));
    }

    @Test
    public void testReadOnlyQueriesWaitForActiveWriterOnOtherThread() throws Exception {
        // While another thread holds the write lock the optimistic path must not
        // validate. Each query runs as the first and only call of its own reader,
        // so every query on its own must park on the read lock and then observe
        // the state the writer published.
        Map<String, Function<CachedBuffer<Integer>, Object>> queries = new LinkedHashMap<>();
        queries.put("isCached", buffer -> buffer.isCached(1));
        queries.put("get", buffer -> buffer.get(1));
        queries.put("getOrElse", buffer -> buffer.getOrElse(1, () -> -1));
        queries.put("getOrCompute", buffer -> buffer.getOrCompute(1, i -> -1));
        queries.put("getHighestResultIndex", CachedBuffer::getHighestResultIndex);
        queries.put("getFirstCachedIndex", CachedBuffer::getFirstCachedIndex);
        queries.put("isInRange", buffer -> buffer.isInRange(1));
        queries.put("getCapacity", CachedBuffer::getCapacity);
        queries.put("recursivePrefillStart", buffer -> buffer.recursivePrefillStart(0, 1));
        Map<String, Object> expected = Map.of("isCached", true, "get", 42, "getOrElse", 42, "getOrCompute", 42,
                "getHighestResultIndex", 1, "getFirstCachedIndex", 0, "isInRange", true, "getCapacity", 512,
                "recursivePrefillStart", 1);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            for (Map.Entry<String, Function<CachedBuffer<Integer>, Object>> query : queries.entrySet()) {
                CachedBuffer<Integer> buffer = CachedBuffer.of(1000);
                buffer.put(0, 0);
                CountDownLatch writerInside = new CountDownLatch(1);
                CountDownLatch releaseWriter = new CountDownLatch(1);
                try {
                    Future<Integer> writer = executor.submit(() -> buffer.getOrCompute(1, i -> {
                        writerInside.countDown();
                        try {
                            // no timeout of its own: the coordinator bounds the observation
                            // and its finally block always releases the writer
                            releaseWriter.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return 42;
                    }));
                    assertTrue(writerInside.await(10, TimeUnit.SECONDS));

                    AtomicReference<Thread> readerThread = new AtomicReference<>();
                    CompletableFuture<Object> reader = CompletableFuture.supplyAsync(() -> {
                        readerThread.set(Thread.currentThread());
                        return query.getValue().apply(buffer);
                    }, executor);
                    // Wait until the reader is parked on the lock instead of sleeping.
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (readerThread.get() == null || readerThread.get().getState() != Thread.State.WAITING) {
                        assertTrue(System.nanoTime() < deadline,
                                query.getKey() + " did not block on the active writer");
                        Thread.onSpinWait();
                    }
                    assertFalse(reader.isDone(),
                            query.getKey() + " completed while another thread held the write lock");

                    releaseWriter.countDown();
                    assertEquals(Integer.valueOf(42), writer.get(10, TimeUnit.SECONDS));
                    assertEquals(expected.get(query.getKey()), reader.get(10, TimeUnit.SECONDS), query.getKey());
                } finally {
                    releaseWriter.countDown();
                }
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void testOptimisticReadsNeverObserveTornRingState() throws Exception {
        // One writer keeps growing, wrapping, truncating, shrinking and clearing a
        // small ring, which reallocates the backing array and moves the logical
        // range. Readers use only the optimistic query paths and check invariants
        // that a torn snapshot (old array with new bounds, or vice versa) would
        // break: a value read for index i must be the value stored for i.
        CachedBuffer<Integer> buffer = CachedBuffer.of(64);
        int readers = 4;
        AtomicBoolean stop = new AtomicBoolean();
        // Counts completed writer mutations. Readers also store values (their
        // getOrCompute misses), so only this counter, not the write stamp, tells
        // that the writer itself mutated the ring during a reader's query.
        AtomicLong writerMutations = new AtomicLong();
        AtomicReference<String> violation = new AtomicReference<>();
        // The writer starts mutating only once every reader has completed a probe,
        // then keeps mutating (bounded) until every reader has had one optimistic
        // query that a writer mutation overlapped (the writer completed a mutation
        // between the samples taken right before and right after that query), so
        // the test cannot pass with readers that never overlapped the writes.
        CountDownLatch readersProbing = new CountDownLatch(readers);
        CountDownLatch readersProbedDuringMutation = new CountDownLatch(readers);
        ExecutorService executor = Executors.newFixedThreadPool(readers + 1);
        try {
            List<Future<?>> futures = new ArrayList<>();
            futures.add(executor.submit(() -> {
                assertTrue(readersProbing.await(10, TimeUnit.SECONDS), "readers did not start probing");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                int next = 0;
                for (int round = 0; (round < 30_000 || readersProbedDuringMutation.getCount() > 0)
                        && violation.get() == null; round++) {
                    // bound only the wait for missing probes; the timed Future#get calls
                    // bound the fixed rounds
                    assertTrue(readersProbedDuringMutation.getCount() == 0 || System.nanoTime() < deadline,
                            "readers did not probe during mutation");
                    for (int k = 0; k < 40; k++) {
                        buffer.put(next, next);
                        writerMutations.incrementAndGet();
                        next++;
                    }
                    switch (round % 5) {
                    case 0 -> buffer.invalidateFrom(next - 7);
                    case 1 -> buffer.synchronize(Math.max(0, next - 20), 16, -1);
                    case 2 -> buffer.synchronize(Math.max(0, next - 30), 64, next - 3);
                    case 3 -> {
                        int backward = Math.max(0, buffer.getFirstCachedIndex() - 1);
                        buffer.put(backward, backward);
                    }
                    default -> {
                        buffer.clear();
                        next += 17;
                    }
                    }
                    writerMutations.incrementAndGet();
                    next = buffer.getHighestResultIndex() + 1 > 0 ? buffer.getHighestResultIndex() + 1 : next;
                }
                stop.set(true);
                return null;
            }));
            for (int r = 0; r < readers; r++) {
                futures.add(executor.submit(() -> {
                    long probes = 0;
                    boolean probedDuringMutation = false;
                    while (!stop.get() && violation.get() == null) {
                        // Each query is validated on its own; two consecutive queries
                        // may straddle a write, so only per-call invariants are checked.
                        int highest = buffer.getHighestResultIndex();
                        if (highest < -1 || buffer.getFirstCachedIndex() < -1) {
                            violation.compareAndSet(null, "negative range bound below -1");
                        }
                        int probe = highest < 0 ? (int) (probes % 100) : Math.max(0, highest - (int) (probes % 80));
                        // The overlap sample brackets this one optimistic query: a counted probe
                        // had a writer mutation complete inside the window of that single query.
                        long mutationsBefore = writerMutations.get();
                        Integer value = buffer.get(probe);
                        boolean overlapped = writerMutations.get() != mutationsBefore;
                        if (value != null && value != probe) {
                            violation.compareAndSet(null, "get(" + probe + ") returned " + value);
                        }
                        // A distinct fallback keeps a miss distinguishable from a hit.
                        Integer orElse = buffer.getOrElse(probe, () -> -1 - probe);
                        if (orElse == null || (orElse != probe && orElse != -1 - probe)) {
                            violation.compareAndSet(null, "getOrElse(" + probe + ") returned " + orElse);
                        }
                        int start = buffer.recursivePrefillStart(0, probe);
                        if (start < 0 || start > probe) {
                            violation.compareAndSet(null, "recursivePrefillStart(0, " + probe + ") = " + start);
                        }
                        buffer.isCached(probe);
                        buffer.isInRange(probe);
                        if (probes++ == 0) {
                            readersProbing.countDown();
                        }
                        if (overlapped && !probedDuringMutation) {
                            probedDuringMutation = true;
                            readersProbedDuringMutation.countDown();
                        }
                        // getOrCompute may store a missing value itself; reader stores never count
                        // as overlap, because the sample reads only the writer's counter.
                        Integer computed = buffer.getOrCompute(probe, i -> i);
                        if (computed == null || computed != probe) {
                            violation.compareAndSet(null, "getOrCompute(" + probe + ") returned " + computed);
                        }
                    }
                    if (violation.get() != null) {
                        // left early because a reader found a violation: release the
                        // writer instead of letting it time out on a latch
                        if (probes == 0) {
                            readersProbing.countDown();
                        }
                        if (!probedDuringMutation) {
                            readersProbedDuringMutation.countDown();
                        }
                    }
                }));
            }
            for (Future<?> future : futures) {
                try {
                    future.get(60, TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    // report the observed violation, not its knock-on failure
                    assertNull(violation.get());
                    throw e;
                }
            }
        } finally {
            stop.set(true);
            executor.shutdownNow();
        }
        assertNull(violation.get());
        assertEquals(0L, readersProbedDuringMutation.getCount(), "every reader must probe while the ring mutates");
        assertEquals(0L, buffer.getWriteStamp() & 1L);
    }

    @Test
    public void testOptimisticReadsNeverMissRetainedEntriesDuringResize() throws Exception {
        // Indices 1024..1123 stay cached throughout: the writer grows the ring well
        // past its initial capacity (reallocating it several times), truncates back
        // to the retained range, shrinks the ring, and raises the ceiling again. The
        // retained indices map to different slots at the different ring widths
        // (index 1024 is slot 504 at width 520), so pairing an array with the wrong
        // bounds cannot go unnoticed. A false miss from a torn or mis-validated
        // optimistic read would surface as the distinct fallback value or a
        // recomputation.
        int base = 1024;
        int retained = 100;
        CachedBuffer<Integer> buffer = CachedBuffer.of(1_000_000);
        for (int i = base; i < base + retained; i++) {
            buffer.put(i, i);
        }
        int readers = 4;
        AtomicBoolean stop = new AtomicBoolean();
        AtomicReference<String> violation = new AtomicReference<>();
        // The writer starts mutating only once every reader has completed a probe,
        // then keeps mutating (bounded) until every reader has had one optimistic
        // query that a write overlapped (the write stamp changed between the
        // samples taken right before and right after that query), so the test
        // cannot pass with readers that never overlapped the writes.
        CountDownLatch readersProbing = new CountDownLatch(readers);
        CountDownLatch readersProbedDuringMutation = new CountDownLatch(readers);
        ExecutorService executor = Executors.newFixedThreadPool(readers + 1);
        try {
            List<Future<?>> futures = new ArrayList<>();
            futures.add(executor.submit(() -> {
                assertTrue(readersProbing.await(10, TimeUnit.SECONDS), "readers did not start probing");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                for (int round = 0; (round < 300 || readersProbedDuringMutation.getCount() > 0)
                        && violation.get() == null; round++) {
                    // bound only the wait for missing probes; the timed Future#get calls
                    // bound the fixed rounds
                    assertTrue(readersProbedDuringMutation.getCount() == 0 || System.nanoTime() < deadline,
                            "readers did not probe during mutation");
                    for (int i = base + retained; i < base + 3_000; i++) {
                        buffer.put(i, i);
                    }
                    buffer.synchronize(0, 1_000_000, base + retained);
                    buffer.synchronize(0, 520, -1);
                    buffer.synchronize(0, 1_000_000, -1);
                }
                stop.set(true);
                return null;
            }));
            for (int r = 0; r < readers; r++) {
                int offset = r;
                futures.add(executor.submit(() -> {
                    long probes = 0;
                    boolean probedDuringMutation = false;
                    while (!stop.get() && violation.get() == null) {
                        int probe = base + (int) ((probes * 7 + offset) % retained);
                        // The overlap sample brackets this one optimistic query.
                        long stampBefore = buffer.getWriteStamp();
                        Integer orElse = buffer.getOrElse(probe, () -> -1);
                        boolean overlapped = buffer.getWriteStamp() != stampBefore;
                        if (orElse == null || orElse != probe) {
                            violation.compareAndSet(null, "getOrElse(" + probe + ") returned " + orElse);
                        }
                        Integer value = buffer.get(probe);
                        if (value == null || value != probe) {
                            violation.compareAndSet(null, "get(" + probe + ") returned " + value);
                        }
                        if (!buffer.isCached(probe) || !buffer.isInRange(probe)) {
                            violation.compareAndSet(null, "retained index " + probe + " reported as missing");
                        }
                        Integer computed = buffer.getOrCompute(probe, i -> -2);
                        if (computed == null || computed != probe) {
                            violation.compareAndSet(null, "getOrCompute(" + probe + ") returned " + computed);
                        }
                        if (buffer.recursivePrefillStart(base, probe) != probe) {
                            violation.compareAndSet(null,
                                    "recursivePrefillStart(" + base + ", " + probe + ") did not hit");
                        }
                        if (buffer.getFirstCachedIndex() != base) {
                            violation.compareAndSet(null, "first cached index moved off " + base);
                        }
                        if (probes++ == 0) {
                            readersProbing.countDown();
                        }
                        if (overlapped && !probedDuringMutation) {
                            probedDuringMutation = true;
                            readersProbedDuringMutation.countDown();
                        }
                    }
                    if (violation.get() != null) {
                        // left early because a reader found a violation: release the
                        // writer instead of letting it time out on a latch
                        if (probes == 0) {
                            readersProbing.countDown();
                        }
                        if (!probedDuringMutation) {
                            readersProbedDuringMutation.countDown();
                        }
                    }
                }));
            }
            for (Future<?> future : futures) {
                try {
                    future.get(60, TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    // report the observed violation, not its knock-on failure
                    assertNull(violation.get());
                    throw e;
                }
            }
        } finally {
            stop.set(true);
            executor.shutdownNow();
        }
        assertNull(violation.get());
        assertEquals(0L, readersProbedDuringMutation.getCount(), "every reader must probe while the ring resizes");
        assertEquals(Integer.valueOf(base + retained - 1), buffer.get(base + retained - 1));
    }
}
