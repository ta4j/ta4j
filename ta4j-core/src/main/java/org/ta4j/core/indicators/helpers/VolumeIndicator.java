/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.helpers;

import org.ta4j.core.BarSeries;
import org.ta4j.core.indicators.RecursiveCachedIndicator;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Volume indicator.
 *
 * <p>
 * Returns the sum of the total traded volumes from the bar series within the
 * bar count.
 *
 * <h2>Algorithm and Complexity</h2>
 * <p>
 * A one-bar window returns the current volume. Longer windows normally update
 * the previous total in O(1) by removing the outgoing volume before adding the
 * current one. When the previous total cannot reliably represent the retained
 * contributions, the indicator sums the retained window again in O(barCount).
 * Unrepresentable window totals return NaN.
 */
public class VolumeIndicator extends RecursiveCachedIndicator<Num> {

    private final int barCount;

    /**
     * Constructor with {@code barCount} = 1.
     *
     * @param series the bar series
     */
    public VolumeIndicator(BarSeries series) {
        this(series, 1);
    }

    /**
     * Constructor.
     *
     * @param series   the bar series
     * @param barCount the time frame
     */
    public VolumeIndicator(BarSeries series, int barCount) {
        super(series);
        this.barCount = barCount;
    }

    /**
     * The rolling window reads only retained bars, so every cached value stays
     * recomputable from the retained window after a head advance: the
     * unstable-range floor applies instead of keeping every cached value.
     */
    @Override
    protected boolean hasRecursiveDependencies() {
        return false;
    }

    @Override
    protected Num calculate(int index) {
        BarSeries series = getBarSeries();
        int beginIndex = series.getBeginIndex();
        Num current = series.getBar(index).getVolume();
        if (!Num.isFinite(current)) {
            return NaN.NaN;
        }
        if (barCount == 1 || index <= beginIndex) {
            return current;
        }

        Num previous = getValue(index - 1);
        if (isResultTransient()) {
            return NaN.NaN;
        }
        int dropIndex = index - barCount;
        if (Num.isFinite(previous)) {
            try {
                if (dropIndex < beginIndex) {
                    Num sum = previous.plus(current);
                    return Num.isFinite(sum) ? sum : NaN.NaN;
                }
                // Low precision can round away retained bars even on modest removals.
                if (!(previous instanceof DecimalNum decimal) || decimal.getMathContext().getPrecision() == 0
                        || decimal.getMathContext().getPrecision() >= 16) {
                    Num outgoing = series.getBar(dropIndex).getVolume();
                    Num retained = previous.minus(outgoing);
                    Num sum = retained.plus(current);
                    if (Num.isFinite(sum) && !RunningTotalIndicator.losesPrecision(series, previous, outgoing, retained,
                            current, sum)) {
                        return sum;
                    }
                }
            } catch (ArithmeticException ignored) {
                // The rolling step may require rounding even when the window is representable.
            }
        }

        try {
            int start = Math.max(beginIndex, dropIndex + 1);
            Num sum = series.numFactory().zero();
            for (int i = start; i <= index; i++) {
                sum = sum.plus(series.getBar(i).getVolume());
            }
            return Num.isFinite(sum) ? sum : NaN.NaN;
        } catch (ArithmeticException e) {
            return NaN.NaN;
        }
    }

    /** @return {@link #barCount} */
    @Override
    public int getCountOfUnstableBars() {
        return Math.max(0, barCount - 1);
    }
}
