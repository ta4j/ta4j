/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.regime;

import java.util.Objects;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.statistics.SimpleLinearRegressionIndicator;
import org.ta4j.core.indicators.statistics.SimpleLinearRegressionIndicator.SimpleLinearRegressionType;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Trend deceleration: the slope of the rolling regression slope of log price,
 * signed so that a trend losing steepness is positive.
 *
 * <pre>
 * slope[i]        = OLS slope of ln(price) over bars i - n + 1 .. i
 * acceleration[i] = OLS slope of slope over bars i - n + 1 .. i
 * value[i]        = -sign(slope[i]) * acceleration[i]
 * </pre>
 *
 * <p>
 * Positive values mean the current trend, up or down, is flattening; negative
 * values mean it is steepening. Log prices keep the value comparable across
 * assets and price levels (units: log return per bar, per bar). The default
 * window is 20 bars. Values are {@code NaN} during warm-up ({@code 2 * (n - 1)}
 * bars), on a flat slope and on non-positive prices. Sequential reads cost O(1)
 * per bar where {@link SimpleLinearRegressionIndicator} can use its rolling
 * path (typical windows and precisions); otherwise a bar costs O(n).
 *
 * @since 0.30.2
 */
@SuppressFBWarnings(value = "CT_CONSTRUCTOR_THROW", justification = "Fail-fast parameter validation is a documented constructor contract; subclassing remains supported.")
public class TrendDecelerationIndicator extends CachedIndicator<Num> {

    /** Default regression window. */
    public static final int DEFAULT_BAR_COUNT = 20;

    private final Indicator<Num> priceIndicator;
    private final int barCount;
    private final transient SimpleLinearRegressionIndicator slope;
    private final transient SimpleLinearRegressionIndicator acceleration;

    /**
     * Creates trend deceleration of close prices with a 20-bar window.
     *
     * @param series bar series
     * @since 0.30.2
     */
    public TrendDecelerationIndicator(BarSeries series) {
        this(new ClosePriceIndicator(series), DEFAULT_BAR_COUNT);
    }

    /**
     * Creates trend deceleration of a price indicator.
     *
     * @param priceIndicator positive price source
     * @param barCount       regression window for both slopes (at least 2)
     * @since 0.30.2
     */
    public TrendDecelerationIndicator(Indicator<Num> priceIndicator, int barCount) {
        super(Objects.requireNonNull(priceIndicator, "priceIndicator must not be null"));
        if (barCount < 2) {
            throw new IllegalArgumentException("barCount must be >= 2");
        }
        this.priceIndicator = priceIndicator;
        this.barCount = barCount;
        this.slope = new SimpleLinearRegressionIndicator(new LogPrice(priceIndicator), barCount,
                SimpleLinearRegressionType.SLOPE);
        this.acceleration = new SimpleLinearRegressionIndicator(slope, barCount, SimpleLinearRegressionType.SLOPE);
    }

    @Override
    protected Num calculate(int index) {
        if (index < getBarSeries().getBeginIndex() + getCountOfUnstableBars()) {
            return NaN.NaN;
        }
        Num currentSlope = slope.getValue(index);
        Num currentAcceleration = acceleration.getValue(index);
        if (!Num.isFinite(currentSlope) || !Num.isFinite(currentAcceleration) || currentSlope.isZero()) {
            return NaN.NaN;
        }
        return currentSlope.isPositive() ? currentAcceleration.negate() : currentAcceleration;
    }

    /**
     * Returns the regression slope of log price at an index.
     *
     * @param index bar index
     * @return slope in log return per bar, or {@code NaN} during warm-up
     * @since 0.30.2
     */
    public Num slope(int index) {
        if (index < getBarSeries().getBeginIndex() + slope.getCountOfUnstableBars()) {
            return NaN.NaN;
        }
        return slope.getValue(index);
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.30.2
     */
    @Override
    public int getCountOfUnstableBars() {
        return acceleration.getCountOfUnstableBars();
    }

    /**
     * @return the price source
     * @since 0.30.2
     */
    public Indicator<Num> getPriceIndicator() {
        return priceIndicator;
    }

    /**
     * @return the regression window
     * @since 0.30.2
     */
    public int getBarCount() {
        return barCount;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " barCount: " + barCount;
    }

    /** Natural log of a positive price; {@code NaN} otherwise. */
    private static final class LogPrice extends CachedIndicator<Num> {

        private final Indicator<Num> price;

        private LogPrice(Indicator<Num> price) {
            super(price);
            this.price = price;
        }

        @Override
        protected Num calculate(int index) {
            Num value = price.getValue(index);
            if (!Num.isFinite(value) || !value.isPositive()) {
                return NaN.NaN;
            }
            Num logValue = value.log();
            return Num.isFinite(logValue) ? logValue : NaN.NaN;
        }

        @Override
        public int getCountOfUnstableBars() {
            return price.getCountOfUnstableBars();
        }
    }
}
