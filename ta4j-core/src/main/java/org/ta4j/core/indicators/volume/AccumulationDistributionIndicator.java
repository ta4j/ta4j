/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.volume;

import org.ta4j.core.BarSeries;
import org.ta4j.core.indicators.RecursiveCachedIndicator;
import org.ta4j.core.indicators.helpers.CloseLocationValueIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Accumulation-distribution indicator.
 *
 * <p>
 * A live instance carries accumulated money flow across retained-head advances,
 * including one-bar windows. Without a cached predecessor it starts from the
 * retained bar's money flow; index zero retains its zero baseline.
 * </p>
 *
 * <p>
 * A money flow volume or running sum that is not finite, or that the active
 * {@code MathContext} cannot represent (e.g. {@code RoundingMode.UNNECESSARY}
 * where rounding would be needed), returns {@code NaN}; later values stay
 * {@code NaN} because they build on it.
 * </p>
 */
public class AccumulationDistributionIndicator extends RecursiveCachedIndicator<Num> {

    private final transient CloseLocationValueIndicator clvIndicator;

    /**
     * Constructor.
     *
     * @param series the bar series
     */
    public AccumulationDistributionIndicator(BarSeries series) {
        this(new CloseLocationValueIndicator(series));
    }

    private AccumulationDistributionIndicator(CloseLocationValueIndicator clvIndicator) {
        super(clvIndicator);
        this.clvIndicator = clvIndicator;
    }

    @Override
    protected Num calculate(int index) {
        if (index == 0) {
            return getBarSeries().numFactory().zero();
        }

        // Calculating the money flow multiplier
        Num moneyFlowMultiplier = clvIndicator.getValue(index);
        Num previous = index == getBarSeries().getBeginIndex() ? getCachedValueOrNull(index - 1) : getValue(index - 1);

        try {
            // Calculating the money flow volume
            Num moneyFlowVolume = moneyFlowMultiplier.multipliedBy(getBarSeries().getBar(index).getVolume());
            Num ad = moneyFlowVolume.plus(previous == null ? getBarSeries().numFactory().zero() : previous);
            return Num.isFinite(ad) ? ad : NaN.NaN;
        } catch (ArithmeticException unrepresentable) {
            // the active MathContext cannot represent the money flow volume or the
            // sum, e.g. a product or sum that RoundingMode.UNNECESSARY would round
            return NaN.NaN;
        }
    }

    @Override
    public int getCountOfUnstableBars() {
        return 0;
    }

}
