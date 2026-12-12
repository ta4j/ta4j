/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.averages;

import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.RecursiveCachedIndicator;
import org.ta4j.core.num.Num;

import static org.ta4j.core.num.NaN.NaN;

/**
 * Base class for Exponential Moving Average implementations.
 *
 * <p>
 * Provides robust NaN handling to prevent contamination of future values when
 * invalid data is encountered. When a NaN value is detected, it is returned
 * immediately. If a previous value is NaN, the indicator resets to the current
 * value to allow graceful recovery.
 *
 * <p>
 * On a bounded (moving) series the recurrence continues across head advances:
 * retained cached values are full-history values, and each appended bar extends
 * the chain from its cached predecessor, so results match an unbounded series
 * at a per-bar cost independent of the maximum bar count. The recursion is
 * re-seeded at the retained head only when no cached predecessor exists (for
 * example a fresh indicator, or a read after the cache was invalidated); in
 * that case the declared unstable bars after that head are warm-up values
 * ({@code NaN}), exactly as on an unbounded series starting there. Warm-up is
 * counted from where the chain was seeded, so a continued chain keeps its
 * full-history warm-up even when the window is shorter than the warm-up. The
 * source is consumed during this warm-up too, so nested recurrences do not lose
 * their initial raw inputs before the average becomes stable.
 */
public abstract class AbstractEMAIndicator extends RecursiveCachedIndicator<Num> {

    private final Indicator<Num> indicator;
    private final int barCount;
    private final transient Num multiplier;
    /**
     * First index of the live recurrence: the retained head at which the chain was
     * last seeded because no cached predecessor existed. Warm-up is measured from
     * here, so a chain continued across head advances keeps full-history warm-up.
     */
    private volatile transient int chainStartIndex = getBarSeries().getBeginIndex();

    /**
     * Constructor.
     *
     * @param indicator  the {@link Indicator}
     * @param barCount   the time frame
     * @param multiplier the multiplier
     * @throws IllegalArgumentException if {@code barCount < 1} or
     *                                  {@code multiplier} is not finite
     */
    protected AbstractEMAIndicator(Indicator<Num> indicator, int barCount, double multiplier) {
        super(validatedSource(indicator, barCount, multiplier));
        this.indicator = indicator;
        this.barCount = barCount;
        this.multiplier = getBarSeries().numFactory().numOf(multiplier);
    }

    private static Indicator<Num> validatedSource(Indicator<Num> indicator, int barCount, double multiplier) {
        if (barCount < 1 || !Double.isFinite(multiplier)) {
            throw new IllegalArgumentException("barCount must be >= 1 and multiplier finite");
        }
        return indicator;
    }

    @Override
    protected Num calculate(int index) {
        for (int attempt = 0;; attempt++) {
            if (seriesChangeRetriesExhausted(attempt)) {
                return NaN;
            }
            int beginIndex = getBarSeries().getBeginIndex();
            if (beginIndex < 0) {
                // Empty series: there is no bar to seed from or recurse to.
                return NaN;
            }
            Num value;
            if (index < beginIndex) {
                // Preserve an already consumed head, including a terminal value, and a head
                // that
                // continues from a retained cached predecessor. Without either, a removed-index
                // alias must not prefill later bars or move the fresh chain's warm-up anchor
                // into removed history.
                boolean consumedHead = beginIndex == getBarSeries().getEndIndex()
                        || getCachedValueOrNull(beginIndex) != null || getCachedValueOrNull(beginIndex - 1) != null;
                value = consumedHead ? getValue(beginIndex) : seed(beginIndex);
            } else {
                Num predecessor = index == beginIndex ? getCachedValueOrNull(index - 1) : getValue(index - 1);
                value = predecessor == null ? seed(index) : continueChain(index, predecessor);
            }
            if (getBarSeries().getBeginIndex() == beginIndex) {
                return value;
            }
            // The head advanced while this value was computed, so its predecessor
            // or source may have been read from bars that are now removed. Retry
            // against the new head: the value is then either a continuation or a
            // re-seed at that head, never a mix of the two.
        }
    }

    private Num seed(int index) {
        // No retained predecessor: the chain is (re)seeded at the retained head.
        chainStartIndex = index;
        Num current = indicator.getValue(index);
        if (getCountOfUnstableBars() > 0) {
            return NaN;
        }
        // Seed the recursion through the initialValue extension point instead of
        // chasing getValue(index - 1) into removed history or self-recursion.
        return Num.isFinite(current) ? initialValue(index, current) : NaN;
    }

    private Num continueChain(int index, Num prevValue) {
        // Consume recursive inputs before their raw bars leave a moving window,
        // even while this average is still unstable.
        Num current = indicator.getValue(index);
        if (index < (long) chainStartIndex + getCountOfUnstableBars()) {
            // Warm-up is counted from where the chain was seeded, not from the
            // current head: a chain carried across head advances keeps its
            // full-history warm-up even when the window is shorter than it.
            return NaN;
        }

        // Check for NaN in current value
        if (!Num.isFinite(current)) {
            return NaN;
        }

        if (!Num.isFinite(prevValue)) {
            // Graceful recovery: reset to current value when previous is NaN
            // This prevents contamination of future values
            return initialValue(index, current);
        }

        // Standard EMA calculation
        try {
            Num value = prevValue.plus(current.minus(prevValue).multipliedBy(multiplier));
            // A NaN result lets the next finite input restart the chain
            return Num.isFinite(value) ? value : NaN;
        } catch (ArithmeticException unrepresentable) {
            // the active MathContext cannot represent an intermediate or the result,
            // e.g. a difference that RoundingMode.UNNECESSARY would have to round
            return NaN;
        }
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " barCount: " + barCount;
    }

    public int getBarCount() {
        return barCount;
    }

    /**
     * Returns the first value used after warm-up or after a NaN reset.
     *
     * @param index   current index
     * @param current current source value
     * @return initial EMA value
     * @since 0.22.9
     */
    protected Num initialValue(int index, Num current) {
        return current;
    }

}
