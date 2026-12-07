/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * Ring-buffer backed cache for indicator values with O(1) eviction and
 * read-optimized locking.
 *
 * <p>
 * This class manages cached indicator results using a dynamically sized
 * circular buffer. It tracks {@code firstCachedIndex} and
 * {@code highestResultIndex} to map series indices to buffer slots efficiently.
 * When the buffer is full, the oldest entries are evicted in O(1) time by
 * advancing the logical range.
 *
 * <p>
 * Thread-safety is achieved via a {@link ReentrantReadWriteLock} combined with
 * an optimistic, lock-free fast path for every read-only query (cache hits,
 * {@link #isCached(int)}, range bounds and {@link #recursivePrefillStart}).
 * Reads validate against the {@code writeStamp} sequence counter and fall back
 * to the read lock only when that validation fails, i.e. a writer is active or
 * a write overlapped the optimistic read; a thread that already holds the write
 * lock (a recursive {@code calculate()} running inside a prefill or a cache
 * miss) reads directly, since no other thread can mutate the buffer. Cache
 * misses and invalidation acquire write locks. The reentrant nature allows
 * recursive indicators to safely call getValue() from within calculate()
 * without deadlocking.
 *
 * <h2>Memory Usage</h2>
 * <p>
 * Each {@code CachedBuffer} allocates an {@code Object[]} array:
 * <ul>
 * <li><strong>Bounded series</strong> (maximumBarCount set): Initial capacity
 * is at most 512 and grows lazily to the smaller of {@code maximumBarCount} and
 * 1,000,000.</li>
 * <li><strong>Unbounded series</strong>: Initial capacity is 512 and grows up
 * to 1,000,000 as needed.</li>
 * </ul>
 *
 * <p>
 * For applications with many indicators on large unbounded series, memory usage
 * can be significant. Consider setting {@code maximumBarCount} on the series to
 * bound memory consumption, especially for live trading scenarios where only
 * recent bars are relevant.
 *
 * <h2>Null Value Handling</h2>
 * <p>
 * This cache correctly distinguishes between "not computed" and "computed as
 * null" using internal sentinel objects. However, the {@link #get(int)} method
 * returns {@code null} for both cases. Use {@link #isCached(int)} to explicitly
 * check if an index has a cached value (including cached null).
 *
 * @param <T> the type of cached values
 *
 * @since 0.22.0
 */
class CachedBuffer<T> {

    /** Default capacity when maximumBarCount is unbounded. */
    private static final int DEFAULT_UNBOUNDED_CAPACITY = 512;

    /** Maximum reasonable capacity to prevent excessive memory usage. */
    private static final int MAX_CAPACITY = 1_000_000;

    /**
     * Sentinel object used to represent "not computed" in the cache. This allows
     * null values to be cached correctly, as null is a legitimate return value for
     * some indicators.
     */
    private static final Object NOT_COMPUTED = new Object();

    /**
     * Sentinel object used to represent a cached null value. This distinguishes
     * "not computed" from "computed and is null".
     */
    private static final Object NULL_VALUE = new Object();

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(false);

    /**
     * Stamp used for optimistic reads.
     *
     * <p>
     * This is a <em>sequence counter</em> (seqlock-style) used to validate
     * lock-free cache hits. Writers flip it from even-&gt;odd when entering the
     * <em>outermost</em> write-locked section and from odd-&gt;even when the
     * protected state is stable again.
     *
     * <p>
     * Important: the odd-&gt;even transition is performed <em>while still
     * holding</em> the outermost write lock, immediately before {@code unlock()}.
     * This ensures that every other writer that successfully acquires the write
     * lock observes an even stamp on entry (preventing consecutive writers from
     * ever running with an even stamp).
     *
     * <p>
     * Readers speculatively read the cache without locking and validate the read by
     * checking the stamp did not change.
     */
    private final AtomicLong writeStamp = new AtomicLong();

    /**
     * The ring buffer storing cached values. Uses {@link #NOT_COMPUTED} to
     * represent "not computed", allowing null values to be cached correctly.
     */
    private Object[] buffer;

    /** Current allocated capacity of the buffer. */
    private int capacity;

    /** Current cache-capacity ceiling derived from series.getMaximumBarCount(). */
    private int maximumCapacity;

    /** The series index of the first (oldest) cached value. */
    private int firstCachedIndex = -1;

    /** The series index of the last (newest) cached value. */
    private int highestResultIndex = -1;

    /**
     * Creates a new cached buffer.
     *
     * @param maximumBarCount the maximum bar count from the series, or
     *                        {@code Integer.MAX_VALUE} for unbounded
     * @return a new empty buffer
     * @throws IllegalArgumentException when {@code maximumBarCount} is not strictly
     *                                  positive
     */
    static <T> CachedBuffer<T> of(int maximumBarCount) {
        return new CachedBuffer<>(effectiveMaximumCapacity(maximumBarCount));
    }

    /**
     * Creates a new cached buffer with a validated capacity ceiling.
     *
     * @param maximumCapacity the effective capacity ceiling, strictly positive
     */
    private CachedBuffer(int maximumCapacity) {
        this.maximumCapacity = maximumCapacity;
        this.capacity = Math.min(DEFAULT_UNBOUNDED_CAPACITY, this.maximumCapacity);
        this.buffer = new Object[capacity];
    }

    /**
     * Gets a cached value, computing it if necessary.
     *
     * @param index      the series index
     * @param calculator function to compute the value if not cached
     * @return the cached or computed value
     */
    T getOrCompute(int index, IntFunction<T> calculator) {
        return getOrCompute(index, calculator, null);
    }

    T getOrCompute(int index, IntFunction<T> calculator, IntConsumer onComputedIndex) {
        // Optimistic fast-path (lock-free) for cache hits.
        long stampBefore = writeStamp.get();
        Object cached = readAtOptimistic(index);
        if (cached != NOT_COMPUTED) {
            if (cached == NULL_VALUE) {
                return null;
            }
            @SuppressWarnings("unchecked")
            T result = (T) cached;
            return result;
        }

        boolean bufferUnchangedSinceAttempt = stampBefore == writeStamp.get() && (stampBefore & 1L) == 0L;
        if (!bufferUnchangedSinceAttempt) {
            // A writer was active: re-read under the read lock, or directly when
            // this thread is that writer (recursive calculate() inside a prefill).
            cached = readAtLocked(index);
            if (cached != NOT_COMPUTED) {
                if (cached == NULL_VALUE) {
                    return null;
                }
                @SuppressWarnings("unchecked")
                T result = (T) cached;
                return result;
            }
        }
        // Otherwise no writer has mutated the buffer since the optimistic
        // attempt, so the slot is still uncomputed: skip the redundant
        // read-lock recheck and go straight to compute-under-write-lock.

        // Miss: compute under write lock (reentrant for recursive indicators)
        lock.writeLock().lock();
        onWriteLockAcquired();
        try {
            cached = readAtUnlocked(index);
            if (cached == NOT_COMPUTED) {
                T result = calculator.apply(index);
                store(index, result);
                if (onComputedIndex != null) {
                    onComputedIndex.accept(index);
                }
                return result;
            }
            if (cached == NULL_VALUE) {
                return null;
            }
            @SuppressWarnings("unchecked")
            T result = (T) cached;
            return result;
        } finally {
            onBeforeWriteLockReleased();
            lock.writeLock().unlock();
        }
    }

    /**
     * Gets a cached value without computing if missing.
     *
     * <p>
     * <strong>Important:</strong> This method returns {@code null} for both "not
     * cached" and "cached null" cases. To distinguish between them, use
     * {@link #isCached(int)} before calling this method.
     *
     * @param index the series index
     * @return the cached value, or null if not cached or if the cached value is
     *         null
     * @see #isCached(int)
     */
    T get(int index) {
        Object cached = readAt(index);
        if (cached == NOT_COMPUTED) {
            return null;
        }
        if (cached == NULL_VALUE) {
            return null;
        }
        @SuppressWarnings("unchecked")
        T result = (T) cached;
        return result;
    }

    /**
     * Gets a cached value, or the result of {@code ifMissing} when the index is not
     * cached. The lookup is a single validated read, so a concurrent eviction
     * cannot turn a cached entry into a {@code null} result. {@code ifMissing} runs
     * after the lookup without the buffer's read lock; it still runs under the
     * write lock when the caller already holds it (a recursive
     * {@code calculate()}).
     *
     * @param index     the series index
     * @param ifMissing supplies the value when the index is not cached
     * @return the cached value (possibly a cached {@code null}), or the supplied
     *         value
     */
    T getOrElse(int index, Supplier<? extends T> ifMissing) {
        Object cached = readAt(index);
        if (cached == NOT_COMPUTED) {
            return ifMissing.get();
        }
        if (cached == NULL_VALUE) {
            return null;
        }
        @SuppressWarnings("unchecked")
        T result = (T) cached;
        return result;
    }

    /**
     * Checks if a value has been cached for the specified index.
     *
     * <p>
     * This method returns {@code true} if the index has a computed value in the
     * cache, including if that value is {@code null}. Use this to distinguish
     * between "not computed" and "computed as null".
     *
     * @param index the series index
     * @return {@code true} if the index has a cached value (including cached null),
     *         {@code false} if not computed or out of range
     * @see #get(int)
     */
    boolean isCached(int index) {
        return readAt(index) != NOT_COMPUTED;
    }

    /**
     * Stores a value in the cache.
     *
     * @param index the series index
     * @param value the value to store
     */
    void put(int index, T value) {
        lock.writeLock().lock();
        try {
            onWriteLockAcquired();
            try {
                store(index, value);
            } finally {
                onBeforeWriteLockReleased();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Prefills missing values up to (but not including) the target index.
     *
     * <p>
     * Ordinary forward prefill starts after the current highest cached index. When
     * a head advance has retained a later cache tail while evicting a lower prefix,
     * a caller can instead start before {@code firstCachedIndex}; the missing
     * prefix is then filled in order without recomputing existing values. A
     * backward read can also leave uncomputed holes inside the represented range;
     * prefill then starts at the first missing index rather than assuming the range
     * is contiguous.
     *
     * @param startIndex  the index to start filling from
     * @param targetIndex the target index (exclusive)
     * @param calculator  function to compute values
     */
    void prefillUntil(int startIndex, int targetIndex, IntFunction<T> calculator) {
        lock.writeLock().lock();
        try {
            onWriteLockAcquired();
            try {
                int fillStart = startIndex;
                if (firstCachedIndex >= 0 && startIndex >= firstCachedIndex) {
                    fillStart = highestResultIndex == Integer.MAX_VALUE ? Integer.MAX_VALUE
                            : Math.max(startIndex, highestResultIndex + 1);
                    int scanEnd = highestResultIndex == Integer.MAX_VALUE ? targetIndex
                            : (int) Math.min((long) targetIndex, (long) highestResultIndex + 1L);
                    for (int i = startIndex; i < scanEnd; i++) {
                        if (readAtUnlocked(i) == NOT_COMPUTED) {
                            fillStart = i;
                            break;
                        }
                    }
                }
                for (int i = fillStart; i < targetIndex; i++) {
                    if (readAtUnlocked(i) == NOT_COMPUTED) {
                        T value = calculator.apply(i);
                        store(i, value);
                    }
                }
            } finally {
                onBeforeWriteLockReleased();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Finds where a recursive calculation must resume. A backward read can both
     * lower the cache's upper bound and leave uncomputed holes inside the
     * represented range.
     *
     * @param firstRetainedIndex the first available series index
     * @param targetIndex        the requested series index
     * @return the first index to prefill, or {@code targetIndex} for a cache hit
     */
    int recursivePrefillStart(int firstRetainedIndex, int targetIndex) {
        long stamp = writeStamp.get();
        if ((stamp & 1L) == 0L) {
            Object[] ringBuffer = buffer;
            int first = firstCachedIndex;
            int highest = highestResultIndex;
            // A stable range never exceeds the ring width. A wider one can only be a
            // torn snapshot: skip the hole scan, which would otherwise walk the
            // whole bogus span before validation rejects it.
            if ((long) highest - first + 1L <= ringBuffer.length) {
                int result = recursivePrefillStart(ringBuffer, first, highest, firstRetainedIndex, targetIndex);
                if (validate(stamp)) {
                    return result;
                }
            }
        }
        if (lock.isWriteLockedByCurrentThread()) {
            return recursivePrefillStart(buffer, firstCachedIndex, highestResultIndex, firstRetainedIndex, targetIndex);
        }
        lock.readLock().lock();
        try {
            return recursivePrefillStart(buffer, firstCachedIndex, highestResultIndex, firstRetainedIndex, targetIndex);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Computes {@link #recursivePrefillStart(int, int)} from one snapshot of the
     * ring state. The snapshot may be torn when read optimistically; callers
     * discard the result unless the write stamp validates. Slots are mapped with
     * {@code ringBuffer.length}, which equals {@code capacity} in every stable
     * state, so a torn snapshot can never index out of bounds.
     */
    private static int recursivePrefillStart(Object[] ringBuffer, int first, int highest, int firstRetainedIndex,
            int targetIndex) {
        if (targetIndex < first) {
            return firstRetainedIndex;
        }
        if (targetIndex > highest) {
            return Math.max(firstRetainedIndex, highest + 1);
        }
        if (readSlot(ringBuffer, first, highest, targetIndex) != NOT_COMPUTED) {
            return targetIndex;
        }
        for (int i = Math.max(firstRetainedIndex, first); i < targetIndex; i++) {
            if (readSlot(ringBuffer, first, highest, i) == NOT_COMPUTED) {
                return i;
            }
        }
        return targetIndex;
    }

    /**
     * Clears all cached values.
     */
    void clear() {
        lock.writeLock().lock();
        try {
            onWriteLockAcquired();
            try {
                clearInternal();
            } finally {
                onBeforeWriteLockReleased();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Clears cached values from the specified index (inclusive) to the end.
     *
     * @param index the first index to invalidate; if negative, clears all
     */
    void invalidateFrom(int index) {
        lock.writeLock().lock();
        try {
            onWriteLockAcquired();
            try {
                if (firstCachedIndex < 0 || index > highestResultIndex) {
                    return;
                }
                if (index < 0 || index <= firstCachedIndex) {
                    clearInternal();
                    return;
                }
                highestResultIndex = index - 1;
            } finally {
                onBeforeWriteLockReleased();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Reconciles the logical range and capacity with a current series snapshot.
     *
     * @param firstRetainedIndex first series index that remains available
     * @param maximumBarCount    current maximum number of retained bars
     * @param invalidateFrom     first changed index to invalidate, or {@code -1}
     *                           when no published value changed
     * @return highest still-cached index, or {@code -1} when empty
     */
    int synchronize(int firstRetainedIndex, int maximumBarCount, int invalidateFrom) {
        lock.writeLock().lock();
        try {
            onWriteLockAcquired();
            try {
                maximumCapacity = effectiveMaximumCapacity(maximumBarCount);

                if (firstCachedIndex >= 0 && firstRetainedIndex > firstCachedIndex) {
                    if (firstRetainedIndex > highestResultIndex) {
                        clearInternal();
                    } else {
                        firstCachedIndex = firstRetainedIndex;
                    }
                }

                if (firstCachedIndex >= 0 && invalidateFrom >= 0 && invalidateFrom <= highestResultIndex) {
                    if (invalidateFrom <= firstCachedIndex) {
                        clearInternal();
                    } else {
                        highestResultIndex = invalidateFrom - 1;
                    }
                }

                if (firstCachedIndex >= 0) {
                    long rangeSize = (long) highestResultIndex - firstCachedIndex + 1L;
                    if (rangeSize > maximumCapacity) {
                        firstCachedIndex = highestResultIndex - maximumCapacity + 1;
                    }
                }

                if (capacity > maximumCapacity) {
                    resizeBuffer(maximumCapacity);
                }
                return highestResultIndex;
            } finally {
                onBeforeWriteLockReleased();
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * @return the highest cached series index, or -1 if empty
     */
    int getHighestResultIndex() {
        long stamp = writeStamp.get();
        if ((stamp & 1L) == 0L) {
            int value = highestResultIndex;
            if (validate(stamp)) {
                return value;
            }
        }
        if (lock.isWriteLockedByCurrentThread()) {
            return highestResultIndex;
        }
        lock.readLock().lock();
        try {
            return highestResultIndex;
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * @return the first cached series index, or -1 if empty
     */
    int getFirstCachedIndex() {
        long stamp = writeStamp.get();
        if ((stamp & 1L) == 0L) {
            int value = firstCachedIndex;
            if (validate(stamp)) {
                return value;
            }
        }
        if (lock.isWriteLockedByCurrentThread()) {
            return firstCachedIndex;
        }
        lock.readLock().lock();
        try {
            return firstCachedIndex;
        } finally {
            lock.readLock().unlock();
        }
    }

    int getCapacity() {
        long stamp = writeStamp.get();
        if ((stamp & 1L) == 0L) {
            int value = capacity;
            if (validate(stamp)) {
                return value;
            }
        }
        if (lock.isWriteLockedByCurrentThread()) {
            return capacity;
        }
        lock.readLock().lock();
        try {
            return capacity;
        } finally {
            lock.readLock().unlock();
        }
    }

    boolean isWriteLockedByCurrentThread() {
        return lock.isWriteLockedByCurrentThread();
    }

    long getWriteStamp() {
        return writeStamp.get();
    }

    private void onWriteLockAcquired() {
        if (lock.getWriteHoldCount() == 1) {
            writeStamp.incrementAndGet();
        }
    }

    private void onBeforeWriteLockReleased() {
        if (lock.getWriteHoldCount() == 1) {
            writeStamp.incrementAndGet();
        }
    }

    /**
     * Lock-free read of one slot, validated against {@link #writeStamp}.
     *
     * @return the stored value, or {@link #NOT_COMPUTED} when the index is not
     *         cached or the stamp validation failed (the caller then falls back to
     *         a locked read)
     */
    private Object readAtOptimistic(int index) {
        long stamp = writeStamp.get();
        if ((stamp & 1L) != 0L) {
            return NOT_COMPUTED;
        }
        Object value = readSlot(buffer, firstCachedIndex, highestResultIndex, index);
        if (value == NOT_COMPUTED || !validate(stamp)) {
            return NOT_COMPUTED;
        }
        return value;
    }

    /**
     * Reads one slot optimistically. When the stamp validation fails (a writer is
     * active or a write overlapped the read), re-reads under the read lock, or
     * directly when the current thread holds the write lock.
     *
     * @return the stored value, {@link #NULL_VALUE}, or {@link #NOT_COMPUTED}
     */
    private Object readAt(int index) {
        long stamp = writeStamp.get();
        if ((stamp & 1L) == 0L) {
            Object value = readSlot(buffer, firstCachedIndex, highestResultIndex, index);
            if (validate(stamp)) {
                return value;
            }
        }
        return readAtLocked(index);
    }

    /**
     * Reads one slot under the read lock, or without locking when the current
     * thread holds the write lock: no other thread can mutate the ring then, and
     * acquiring the reentrant read lock would only add cost.
     */
    private Object readAtLocked(int index) {
        if (lock.isWriteLockedByCurrentThread()) {
            return readAtUnlocked(index);
        }
        lock.readLock().lock();
        try {
            return readAtUnlocked(index);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Validates an optimistic read that started with the even stamp {@code stamp}.
     *
     * <p>
     * The acquire fence keeps the preceding plain reads of the ring state from
     * being reordered after the re-read of the stamp (as in
     * {@code StampedLock.validate}). Writers flip the stamp to odd before the first
     * mutation and back to even after the last, so an unchanged even stamp proves
     * no mutation overlapped the read.
     */
    private boolean validate(long stamp) {
        VarHandle.acquireFence();
        return writeStamp.get() == stamp;
    }

    /**
     * Reads a slot from a snapshot of the ring state. Uses
     * {@code ringBuffer.length} (not {@code capacity}) for the slot so that a torn
     * optimistic snapshot that pairs an old buffer with a new capacity cannot index
     * out of bounds; in every stable state both are equal.
     */
    private static Object readSlot(Object[] ringBuffer, int first, int highest, int index) {
        if (first < 0 || index < first || index > highest) {
            return NOT_COMPUTED;
        }
        Object value = ringBuffer[index % ringBuffer.length];
        if (value == null || value == NOT_COMPUTED) {
            return NOT_COMPUTED;
        }
        return value;
    }

    /**
     * Checks if an index is within the currently cached range.
     *
     * <p>
     * This method reads optimistically and falls back to the read lock when the
     * stamp validation fails (an active writer or a write that overlapped the
     * read). For internal use when a lock is already held, use
     * {@link #isInRangeUnlocked(int)} instead.
     *
     * @param index the series index
     * @return true if the index is within the cached range (may still be not
     *         computed)
     */
    boolean isInRange(int index) {
        long stamp = writeStamp.get();
        if ((stamp & 1L) == 0L) {
            int first = firstCachedIndex;
            int highest = highestResultIndex;
            if (validate(stamp)) {
                return first >= 0 && index >= first && index <= highest;
            }
        }
        if (lock.isWriteLockedByCurrentThread()) {
            return isInRangeUnlocked(index);
        }
        lock.readLock().lock();
        try {
            return isInRangeUnlocked(index);
        } finally {
            lock.readLock().unlock();
        }
    }

    // --- Internal methods (must be called under appropriate lock) ---

    /**
     * Checks if an index is within the currently cached range without acquiring a
     * lock. Callers must hold either the read lock or write lock before calling
     * this method.
     *
     * @param index the series index
     * @return true if the index is within the cached range (may still be not
     *         computed)
     */
    private boolean isInRangeUnlocked(int index) {
        return firstCachedIndex >= 0 && index >= firstCachedIndex && index <= highestResultIndex;
    }

    /**
     * Reads a value from the cache without acquiring a lock. Returns
     * {@link #NOT_COMPUTED} if the index is not in range or not computed.
     *
     * @param index the series index
     * @return the cached value, NULL_VALUE if cached null, or NOT_COMPUTED if not
     *         computed
     */
    private Object readAtUnlocked(int index) {
        return readSlot(buffer, firstCachedIndex, highestResultIndex, index);
    }

    private void store(int index, T value) {
        // Wrap null values in NULL_VALUE sentinel to distinguish from "not computed"
        Object valueToStore = (value == null) ? NULL_VALUE : value;
        if (firstCachedIndex < 0) {
            // First value being cached
            firstCachedIndex = index;
            highestResultIndex = index;
            ensureCapacity(1);
            int slot = indexToSlot(index);
            buffer[slot] = valueToStore;
            return;
        }

        if (index > highestResultIndex) {
            // Extending forward
            int previousHighestIndex = highestResultIndex;
            long requestedRangeSize = (long) index - firstCachedIndex + 1L;
            int newFirstIndex = requestedRangeSize > maximumCapacity ? index - maximumCapacity + 1 : firstCachedIndex;
            if (newFirstIndex > previousHighestIndex) {
                newFirstIndex = index;
            }
            int requiredSize = index - newFirstIndex + 1;
            ensureCapacity(requiredSize);
            clearRange(Math.max(previousHighestIndex + 1, newFirstIndex), index - 1);
            firstCachedIndex = Math.max(firstCachedIndex, newFirstIndex);
            highestResultIndex = index;
            int slot = indexToSlot(index);
            buffer[slot] = valueToStore;

        } else if (index >= firstCachedIndex) {
            // Within existing range; just update
            int slot = indexToSlot(index);
            buffer[slot] = valueToStore;

        } else {
            // Expand backward in place. Absolute slot mapping means an adjacent
            // reverse read overwrites exactly the slot evicted from the high end.
            int previousFirstIndex = firstCachedIndex;
            long requestedRangeSize = (long) highestResultIndex - index + 1L;
            int newHighestIndex = requestedRangeSize > maximumCapacity ? index + maximumCapacity - 1
                    : highestResultIndex;
            if (newHighestIndex < previousFirstIndex) {
                newHighestIndex = index;
            }
            int requiredSize = newHighestIndex - index + 1;
            ensureCapacity(requiredSize);
            clearRange(index + 1, Math.min(previousFirstIndex - 1, newHighestIndex));
            firstCachedIndex = index;
            highestResultIndex = newHighestIndex;
            int slot = indexToSlot(index);
            buffer[slot] = valueToStore;
        }
    }

    private void ensureCapacity(int requiredSize) {
        if (requiredSize > capacity) {
            growBuffer(requiredSize);
        }
    }

    private void growBuffer(int requiredSize) {
        int newCapacity = (int) Math.min(Math.max((long) capacity * 2L, requiredSize), maximumCapacity);
        resizeBuffer(newCapacity);
    }

    private void resizeBuffer(int newCapacity) {
        Object[] newBuffer = new Object[newCapacity];

        // Copy existing values to new buffer using absolute slot mapping
        if (firstCachedIndex >= 0) {
            if ((long) highestResultIndex - firstCachedIndex + 1L > newCapacity) {
                firstCachedIndex = highestResultIndex - newCapacity + 1;
            }
            if (firstCachedIndex > highestResultIndex) {
                // Inconsistent empty range: adopt the empty resized buffer instead
                // of entering the copy loop, which is only bounded by breaking at
                // highestResultIndex and would otherwise loop until integer
                // wraparound.
                buffer = newBuffer;
                capacity = newCapacity;
                return;
            }
            for (int i = firstCachedIndex;; i++) {
                int oldSlot = indexToSlot(i);
                int newSlot = i % newCapacity;
                newBuffer[newSlot] = buffer[oldSlot];
                if (i == highestResultIndex) {
                    break;
                }
            }
        }

        buffer = newBuffer;
        capacity = newCapacity;
    }

    private void clearRange(int fromIndex, int toIndex) {
        for (int i = fromIndex; i <= toIndex; i++) {
            buffer[indexToSlot(i)] = NOT_COMPUTED;
            // Break at toIndex instead of relying on i <= toIndex alone: the
            // guard also keeps i++ from overflowing when toIndex == Integer.MAX_VALUE.
            if (i == toIndex) {
                break;
            }
        }
    }

    private static int effectiveMaximumCapacity(int maximumBarCount) {
        if (maximumBarCount <= 0) {
            throw new IllegalArgumentException("Maximum bar count must be strictly positive");
        }
        return initialMaximumCapacity(maximumBarCount);
    }

    private static int initialMaximumCapacity(int maximumBarCount) {
        return maximumBarCount == Integer.MAX_VALUE ? MAX_CAPACITY : Math.min(maximumBarCount, MAX_CAPACITY);
    }

    /**
     * Maps a series index to a buffer slot using absolute indexing. This ensures
     * slot mapping is stable regardless of eviction.
     */
    private int indexToSlot(int index) {
        return index % capacity;
    }

    private void clearInternal() {
        capacity = Math.min(DEFAULT_UNBOUNDED_CAPACITY, maximumCapacity);
        buffer = new Object[capacity];
        firstCachedIndex = -1;
        highestResultIndex = -1;
    }
}
