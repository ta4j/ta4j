/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.regime;

import java.util.Objects;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.RecursiveCachedIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.DifferenceIndicator;
import org.ta4j.core.indicators.helpers.RunningTotalIndicator;
import org.ta4j.core.indicators.numeric.NumericIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Efficiency decay: how far Kaufman's efficiency ratio has fallen from its peak
 * since the current trend began.
 *
 * <pre>
 * ER[i]    = |price[i] - price[i - n]| / sum(|price[k] - price[k - 1]|, k = i - n + 1 .. i)
 * dir[i]   = sign(price[i] - price[i - n])
 * peak[i]  = max(ER[j .. i]), where j is the first bar of the current run of equal, non-zero dir
 * value[i] = 1 - ER[i] / peak[i]
 * </pre>
 *
 * <p>
 * The value is {@code 0} while the trend is as efficient as it has been since
 * it began and approaches {@code 1} as the trend turns into noise. The trend
 * restarts when the direction of the {@code n}-bar change flips. The default
 * window is 20 bars. Values are {@code NaN} during warm-up ({@code n} bars), on
 * bars without a direction (no net change or no movement) and on undefined
 * prices; the peak restarts after such a bar. Each bar costs O(1) for
 * sequential reads.
 *
 * <p>
 * The running peak depends on every bar since the trend began, so on a bounded
 * series it carries state computed from bars that were since removed.
 *
 * @see <a href=
 *      "https://school.stockcharts.com/doku.php?id=technical_indicators:kaufman_s_adaptive_moving_average">
 *      Kaufman efficiency ratio</a>
 * @since 0.30.2
 */
@SuppressFBWarnings(value = "CT_CONSTRUCTOR_THROW", justification = "Fail-fast parameter validation is a documented constructor contract; subclassing remains supported.")
public class EfficiencyDecayIndicator extends CachedIndicator<Num> {

    /** Default efficiency-ratio window. */
    public static final int DEFAULT_BAR_COUNT = 20;

    private final Indicator<Num> priceIndicator;
    private final int barCount;
    private final transient EfficiencyRatio efficiencyRatio;
    private final transient PeakEfficiency peakEfficiency;

    /**
     * Creates efficiency decay of close prices with a 20-bar window.
     *
     * @param series bar series
     * @since 0.30.2
     */
    public EfficiencyDecayIndicator(BarSeries series) {
        this(new ClosePriceIndicator(series), DEFAULT_BAR_COUNT);
    }

    /**
     * Creates efficiency decay of a price indicator.
     *
     * @param priceIndicator price source
     * @param barCount       efficiency-ratio window (at least 1)
     * @since 0.30.2
     */
    public EfficiencyDecayIndicator(Indicator<Num> priceIndicator, int barCount) {
        super(Objects.requireNonNull(priceIndicator, "priceIndicator must not be null"));
        if (barCount < 1) {
            throw new IllegalArgumentException("barCount must be >= 1");
        }
        this.priceIndicator = priceIndicator;
        this.barCount = barCount;
        this.efficiencyRatio = new EfficiencyRatio(priceIndicator, barCount);
        this.peakEfficiency = new PeakEfficiency(efficiencyRatio);
    }

    @Override
    protected Num calculate(int index) {
        if (index < getBarSeries().getBeginIndex() + getCountOfUnstableBars()) {
            return NaN.NaN;
        }
        Num ratio = efficiencyRatio.getValue(index);
        Num peak = peakEfficiency.getValue(index).abs();
        if (!Num.isFinite(ratio) || !Num.isFinite(peak) || !peak.isPositive()) {
            return NaN.NaN;
        }
        return getBarSeries().numFactory().one().minus(ratio.dividedBy(peak));
    }

    /**
     * Returns Kaufman's efficiency ratio at an index.
     *
     * @param index bar index
     * @return efficiency ratio in {@code [0, 1]}, or {@code NaN} when undefined
     * @since 0.30.2
     */
    public Num efficiencyRatio(int index) {
        return efficiencyRatio.getValue(index);
    }

    /**
     * Returns the highest efficiency ratio since the current trend began.
     *
     * @param index bar index
     * @return peak efficiency ratio, or {@code NaN} when undefined
     * @since 0.30.2
     */
    public Num peakEfficiencyRatio(int index) {
        return peakEfficiency.getValue(index).abs();
    }

    @Override
    protected boolean hasRecursiveDependencies() {
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.30.2
     */
    @Override
    public int getCountOfUnstableBars() {
        return efficiencyRatio.getCountOfUnstableBars();
    }

    /**
     * @return the price source
     * @since 0.30.2
     */
    public Indicator<Num> getPriceIndicator() {
        return priceIndicator;
    }

    /**
     * @return the efficiency-ratio window
     * @since 0.30.2
     */
    public int getBarCount() {
        return barCount;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " barCount: " + barCount;
    }

    /**
     * Signed Kaufman efficiency ratio: positive for a net rise, negative for a net
     * fall, so the peak tracker can detect direction flips without a second read.
     */
    private static final class EfficiencyRatio extends CachedIndicator<Num> {

        private final Indicator<Num> price;
        private final int barCount;
        private final RunningTotalIndicator pathLength;

        private EfficiencyRatio(Indicator<Num> price, int barCount) {
            super(price);
            this.price = price;
            this.barCount = barCount;
            this.pathLength = new RunningTotalIndicator(NumericIndicator.of(new DifferenceIndicator(price)).abs(),
                    barCount);
        }

        @Override
        protected Num calculate(int index) {
            return signedRatio(index).abs();
        }

        private Num signedRatio(int index) {
            if (index < getBarSeries().getBeginIndex() + getCountOfUnstableBars()) {
                return NaN.NaN;
            }
            Num current = price.getValue(index);
            Num previous = price.getValue(index - barCount);
            Num path = pathLength.getValue(index);
            if (!Num.isFinite(current) || !Num.isFinite(previous) || !Num.isFinite(path) || !path.isPositive()) {
                return NaN.NaN;
            }
            Num ratio = current.minus(previous).dividedBy(path);
            return Num.isFinite(ratio) ? ratio : NaN.NaN;
        }

        @Override
        public int getCountOfUnstableBars() {
            return price.getCountOfUnstableBars() + barCount;
        }
    }

    /**
     * Running maximum of the efficiency ratio over the current trend run, signed by
     * the trend direction so the recurrence carries the direction with the peak
     * instead of re-reading an earlier, possibly no longer computable, ratio.
     */
    private static final class PeakEfficiency extends RecursiveCachedIndicator<Num> {

        private final EfficiencyRatio efficiencyRatio;

        private PeakEfficiency(EfficiencyRatio efficiencyRatio) {
            super(efficiencyRatio);
            this.efficiencyRatio = efficiencyRatio;
        }

        @Override
        protected Num calculate(int index) {
            Num signed = efficiencyRatio.signedRatio(index);
            if (!Num.isFinite(signed) || signed.isZero()) {
                return NaN.NaN;
            }
            int previousIndex = index - 1;
            if (previousIndex < getBarSeries().getBeginIndex()) {
                return signed;
            }
            Num previousPeak = getValue(previousIndex);
            if (!Num.isFinite(previousPeak) || previousPeak.isPositive() != signed.isPositive()) {
                return signed;
            }
            return signed.isPositive() ? previousPeak.max(signed) : previousPeak.min(signed);
        }

        @Override
        public int getCountOfUnstableBars() {
            return efficiencyRatio.getCountOfUnstableBars();
        }
    }
}
