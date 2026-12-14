/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.statistics;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.numeric.BinaryOperationIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Z-score indicator.
 *
 * <p>
 * Calculates the z-score for an observation relative to a reference mean and
 * standard deviation:
 *
 * <pre>
 * z = deviation / standardDeviation
 * </pre>
 *
 * <p>
 * The inputs are supplied as indicators so callers can plug in any deviation
 * definition (for example, {@code price - SMA}) and any standard deviation
 * definition. The z-score is undefined when the standard deviation is zero or
 * when either input is {@code NaN}.
 *
 * @see <a href="https://en.wikipedia.org/wiki/Standard_score">Wikipedia:
 *      Standard score</a>
 * @since 0.22.3
 */
public class ZScoreIndicator extends CachedIndicator<Num> {

    private final Indicator<Num> deviationIndicator;
    private final Indicator<Num> standardDeviationIndicator;

    /**
     * Constructor.
     *
     * @param deviationIndicator         deviation from the reference mean (for
     *                                   example {@code value - mean})
     * @param standardDeviationIndicator standard deviation of the observation set
     * @since 0.22.3
     */
    public ZScoreIndicator(Indicator<Num> deviationIndicator, Indicator<Num> standardDeviationIndicator) {
        super(deviationIndicator, standardDeviationIndicator);
        this.deviationIndicator = deviationIndicator;
        this.standardDeviationIndicator = standardDeviationIndicator;
    }

    /**
     * Creates a causal rolling z-score of an indicator against its own trailing
     * window.
     *
     * <pre>
     * z[i] = (x[i] - mean(x[i - barCount + 1 .. i])) / populationStdev(x[i - barCount + 1 .. i])
     * </pre>
     *
     * <p>
     * The window ends at the evaluated bar, so the z-score uses no future data. It
     * puts indicators with different units on a common scale, for example as inputs
     * to a combiner. Values are {@code NaN} until the source has {@code barCount}
     * stable values and while the window holds an undefined value or has zero
     * deviation. Each bar costs O(1) for sequential reads.
     *
     * @param indicator source indicator
     * @param barCount  trailing window (at least 2)
     * @return rolling z-score of {@code indicator}
     * @since 0.30.2
     */
    public static ZScoreIndicator ofRolling(Indicator<Num> indicator, int barCount) {
        if (indicator == null) {
            throw new NullPointerException("indicator must not be null");
        }
        if (barCount < 2) {
            throw new IllegalArgumentException("barCount must be >= 2");
        }
        return new ZScoreIndicator(
                BinaryOperationIndicator.difference(indicator, new SMAIndicator(indicator, barCount)),
                new StandardDeviationIndicator(indicator, barCount));
    }

    /**
     * Calculates the indicator value at the requested index.
     */
    @Override
    protected Num calculate(int index) {
        BarSeries series = getBarSeries();
        if (series == null || index < series.getBeginIndex()) {
            return NaN.NaN;
        }
        if (index < series.getBeginIndex() + getCountOfUnstableBars()) {
            return NaN.NaN;
        }
        Num deviation = deviationIndicator.getValue(index);
        Num standardDeviation = standardDeviationIndicator.getValue(index);
        if (!Num.isFinite(deviation) || !Num.isFinite(standardDeviation) || standardDeviation.isZero()) {
            return NaN.NaN;
        }
        Num score = deviation.dividedBy(standardDeviation);
        return Num.isFinite(score) ? score : NaN.NaN;
    }

    /**
     * Returns the number of unstable bars required before values become reliable.
     */
    @Override
    public int getCountOfUnstableBars() {
        return Math.max(deviationIndicator.getCountOfUnstableBars(),
                standardDeviationIndicator.getCountOfUnstableBars());
    }

    /**
     * Returns a string representation of this component.
     */
    @Override
    public String toString() {
        return getClass().getSimpleName() + " deviation: " + deviationIndicator + " std: " + standardDeviationIndicator;
    }

}
