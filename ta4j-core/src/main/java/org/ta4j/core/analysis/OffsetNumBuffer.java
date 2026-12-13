/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.ta4j.core.BarSeries;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Compact, offset-aware storage for {@link Num} values addressed by absolute
 * series indexes.
 *
 * <p>
 * Analysis results are indexed by absolute series index, but the retained
 * window of a {@link BarSeries} may start far from zero (a large
 * {@code beginIndex} after leading-bar removal). Allocating one slot per
 * absolute index ({@code endIndex + 1}) overflows {@code int} arithmetic near
 * {@link Integer#MAX_VALUE} and wastes memory for offset windows. This buffer
 * stores exactly one slot per logical bar of the window
 * {@code [startIndex, endIndex]} and maps absolute indexes to positions with
 * {@code index - startIndex}.
 *
 * <p>
 * Reads outside the window return the configured {@code neutral} value instead
 * of throwing, so absolute-indexed lookups on offset series never fail.
 * Mutating operations outside the window are ignored, and index ranges are
 * clamped to the window.
 *
 * @since 0.25.1
 */
final class OffsetNumBuffer {

    private final int startIndex;
    private final int endIndex;
    private final List<Num> values;
    private final Num neutral;
    private Num baseline;

    /**
     * Constructor.
     *
     * @param startIndex   the first absolute index of the window
     * @param endIndex     the last absolute index of the window
     * @param initialValue the value pre-filling the window
     * @param neutral      the value returned for reads outside the window
     */
    OffsetNumBuffer(int startIndex, int endIndex, Num initialValue, Num neutral) {
        this.startIndex = startIndex;
        this.endIndex = endIndex;
        this.neutral = Objects.requireNonNull(neutral);
        this.values = new ArrayList<>(Collections.nCopies(sizeOf(startIndex, endIndex), initialValue));
        this.baseline = initialValue;
    }

    private OffsetNumBuffer(OffsetNumBuffer source) {
        this.startIndex = source.startIndex;
        this.endIndex = source.endIndex;
        this.neutral = source.neutral;
        this.values = new ArrayList<>(source.values);
        this.baseline = source.baseline;
    }

    /**
     * Returns an independent buffer over the same window holding the same values,
     * so updates can be staged and published only once they are known valid.
     *
     * @return the copy
     */
    OffsetNumBuffer copy() {
        return new OffsetNumBuffer(this);
    }

    /**
     * Replaces every value with those of a buffer over the same window.
     *
     * @param source a buffer {@link #copy() copied} from this one
     */
    void replaceWith(OffsetNumBuffer source) {
        for (int position = 0; position < values.size(); position++) {
            values.set(position, source.values.get(position));
        }
        this.baseline = source.baseline;
    }

    /**
     * Returns the value entering the window: the initial value, adjusted by any
     * result carried in from before the window's first slot.
     *
     * @return the baseline
     */
    Num baseline() {
        return baseline;
    }

    /**
     * Multiplies the baseline, carrying a realized ratio in from before the window.
     *
     * @param factor the carried ratio
     */
    void multiplyBaseline(Num factor) {
        baseline = baseline.multipliedBy(factor);
    }

    /**
     * Adds to the baseline, carrying a realized delta in from before the window.
     * Unrepresentable sums are undefined.
     *
     * @param delta the carried delta
     */
    void addBaseline(Num delta) {
        baseline = sumOrNaN(baseline, delta);
    }

    /**
     * Returns a buffer covering no index; every read yields {@code neutral}.
     *
     * @param neutral the value returned for every read
     * @return an empty buffer
     */
    static OffsetNumBuffer empty(Num neutral) {
        return new OffsetNumBuffer(-1, -1, neutral, neutral);
    }

    private static int sizeOf(int startIndex, int endIndex) {
        if (startIndex == -1 && endIndex == -1) {
            return 0;
        }
        if (startIndex < 0 || endIndex < startIndex) {
            throw new IllegalArgumentException("Offset buffer range must be non-inverted and non-negative: ["
                    + startIndex + ", " + endIndex + "]");
        }
        long span = (long) endIndex - startIndex + 1L;
        if (span >= Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "Offset buffer range is too large to materialize: [" + startIndex + ", " + endIndex + "]");
        }
        return (int) span;
    }

    /**
     * Returns the number of logical bars covered by the window.
     *
     * @return the window size
     */
    int size() {
        return values.size();
    }

    /**
     * Checks whether the buffer is empty.
     *
     * @return {@code true} if the buffer contains no elements
     */
    boolean isEmpty() {
        return values.isEmpty();
    }

    Stream<Num> stream() {
        return values.stream();
    }

    /**
     * Checks whether the given absolute index lies within the window.
     *
     * @param index the absolute index
     * @return {@code true} when the index is within {@code [startIndex, endIndex]}
     */
    boolean contains(int index) {
        long position = (long) index - (long) startIndex;
        return position >= 0 && position < values.size();
    }

    /**
     * Returns the value at the given absolute index, or the neutral value when the
     * index lies outside the window.
     *
     * @param index the absolute index
     * @return the stored or neutral value
     */
    Num get(int index) {
        long position = (long) index - (long) startIndex;
        if (position < 0 || position >= values.size()) {
            return neutral;
        }
        return values.get((int) position);
    }

    /**
     * Adds the given delta at the index. Indexes outside the window are ignored.
     *
     * @param index the absolute index
     * @param delta the delta to add
     */
    void add(int index, Num delta) {
        long position = (long) index - (long) startIndex;
        if (position < 0 || position >= values.size()) {
            return;
        }
        values.set((int) position, sumOrNaN(values.get((int) position), delta));
    }

    /**
     * Adds the given delta over the absolute index range, clamped to the window.
     * Ranges entirely outside the window are ignored.
     *
     * @param fromIndex the first absolute index of the range
     * @param toIndex   the last absolute index of the range
     * @param delta     the delta to add
     */
    void addRange(int fromIndex, int toIndex, Num delta) {
        long from = Math.max((long) fromIndex, (long) startIndex);
        long to = Math.min((long) toIndex, (long) endIndex);
        if (from > to) {
            return;
        }
        int firstPosition = (int) (from - startIndex);
        int lastPosition = (int) Math.min(to - startIndex, values.size() - 1L);
        for (int position = firstPosition; position <= lastPosition; position++) {
            values.set(position, sumOrNaN(values.get(position), delta));
        }
    }

    private static Num sumOrNaN(Num value, Num delta) {
        if (!Num.isFinite(value) || !Num.isFinite(delta)) {
            return NaN.NaN;
        }
        try {
            Num sum = value.plus(delta);
            return Num.isFinite(sum) ? sum : NaN.NaN;
        } catch (ArithmeticException e) {
            return NaN.NaN;
        }
    }

    /**
     * Multiplies the value at the index by the factor. Indexes outside the window
     * are ignored.
     *
     * @param index  the absolute index
     * @param factor the factor to multiply by
     */
    void multiply(int index, Num factor) {
        long position = (long) index - (long) startIndex;
        if (position < 0 || position >= values.size()) {
            return;
        }
        values.set((int) position, values.get((int) position).multipliedBy(factor));
    }

    /**
     * Multiplies the values over the absolute index range by the factor, clamped to
     * the window. Ranges entirely outside the window are ignored.
     *
     * @param fromIndex the first absolute index of the range
     * @param toIndex   the last absolute index of the range
     * @param factor    the factor to multiply by
     */
    void multiplyRange(int fromIndex, int toIndex, Num factor) {
        long from = Math.max((long) fromIndex, (long) startIndex);
        long to = Math.min((long) toIndex, (long) endIndex);
        if (from > to) {
            return;
        }
        int firstPosition = (int) (from - startIndex);
        int lastPosition = (int) Math.min(to - startIndex, values.size() - 1L);
        for (int position = firstPosition; position <= lastPosition; position++) {
            values.set(position, values.get(position).multipliedBy(factor));
        }
    }

    /**
     * Returns the value at the given position within the window.
     *
     * @param position the zero-based position within the window
     * @return the value at that position
     */
    Num at(int position) {
        return values.get(position);
    }
}
