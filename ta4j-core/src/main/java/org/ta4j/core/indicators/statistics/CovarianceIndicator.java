/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.statistics;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.IndicatorUtils;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.helpers.RunningTotalIndicator;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.DoubleNum;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Covariance indicator.
 * <p>
 * Returns {@link NaN#NaN} for incomplete retained windows and undefined source
 * values.
 * </p>
 */
public class CovarianceIndicator extends CachedIndicator<Num> {

    private static final MathContext MIDPOINT_DIGITS = new MathContext(800, RoundingMode.DOWN);

    private final Indicator<Num> indicator1;
    private final Indicator<Num> indicator2;
    private final int barCount;
    private final transient SMAIndicator sma1;
    private final transient SMAIndicator sma2;
    private final transient RunningTotalIndicator productTotal;

    /**
     * Constructor for indicators backed by a shared bar series.
     *
     * @param series     the bar series underlying both indicators
     * @param indicator1 the first indicator
     * @param indicator2 the second indicator
     * @param barCount   the time frame
     * @since 0.24.3
     */
    public CovarianceIndicator(BarSeries series, Indicator<Num> indicator1, Indicator<Num> indicator2, int barCount) {
        super(series, indicator1, indicator2);
        this.indicator1 = indicator1;
        this.indicator2 = indicator2;
        this.barCount = Math.max(1, barCount);
        this.sma1 = new SMAIndicator(indicator1, this.barCount);
        this.sma2 = new SMAIndicator(indicator2, this.barCount);
        this.productTotal = new RunningTotalIndicator(new CachedIndicator<Num>(series, indicator1, indicator2) {
            @Override
            protected Num calculate(int index) {
                return indicator1.getValue(index).multipliedBy(indicator2.getValue(index));
            }

            @Override
            public int getCountOfUnstableBars() {
                return Math.max(indicator1.getCountOfUnstableBars(), indicator2.getCountOfUnstableBars());
            }
        }, this.barCount);
    }

    /**
     * Constructor. The underlying series is the first indicator's series.
     *
     * @param indicator1 the first indicator
     * @param indicator2 the second indicator
     * @param barCount   the time frame
     */
    public CovarianceIndicator(Indicator<Num> indicator1, Indicator<Num> indicator2, int barCount) {
        this(indicator1.getBarSeries(), indicator1, indicator2, barCount);
    }

    @Override
    protected Num calculate(int index) {
        int retainedBegin = retainedBegin();
        if (retainedBegin > 0 && index < stableBoundary()) {
            return NaN.NaN;
        }
        final int startIndex = (int) Math.max(Math.max(0L, retainedBegin), (long) index - barCount + 1L);
        final int numberOfObservations = index - startIndex + 1;
        Num runningResult = calculateFromRunningSums(index, numberOfObservations);
        if (runningResult != null) {
            return runningResult;
        }
        Num firstAnchor = indicator1.getValue(startIndex);
        Num secondAnchor = indicator2.getValue(startIndex);
        if (!Num.isFinite(firstAnchor) || !Num.isFinite(secondAnchor)) {
            return NaN.NaN;
        }
        if (getBarSeries().numFactory().zero() instanceof DecimalNum decimal
                && decimal.getMathContext().getPrecision() == 0) {
            return exactCovariance(startIndex, index);
        }
        try {
            return onlineCovariance(startIndex, index, firstAnchor, secondAnchor, numberOfObservations);
        } catch (ArithmeticException roundingNecessary) {
            // Contexts such as RoundingMode.UNNECESSARY reject intermediate means
            // whose final result is still exact.
            return exactCovariance(startIndex, index);
        }
    }

    private Num onlineCovariance(int startIndex, int index, Num firstAnchor, Num secondAnchor,
            int numberOfObservations) {
        Num firstAverageOffset = getBarSeries().numFactory().zero();
        Num secondAverageOffset = getBarSeries().numFactory().zero();
        Num coDeviationTotal = getBarSeries().numFactory().zero();
        int observations = 1;
        boolean firstConstant = true;
        boolean secondConstant = true;
        for (long i = (long) startIndex + 1L; i <= (long) index; i++) {
            Num firstValue = indicator1.getValue((int) i);
            Num secondValue = indicator2.getValue((int) i);
            if (!Num.isFinite(firstValue) || !Num.isFinite(secondValue)) {
                return NaN.NaN;
            }
            Num firstOffset = firstValue.minus(firstAnchor);
            Num secondOffset = secondValue.minus(secondAnchor);
            if (!Num.isFinite(firstOffset) || !Num.isFinite(secondOffset)) {
                return calculateWithoutAnchors(startIndex, index);
            }
            firstConstant &= firstOffset.isZero();
            secondConstant &= secondOffset.isZero();
            observations++;
            Num firstDifference = firstOffset.minus(firstAverageOffset);
            Num secondDifference = secondOffset.minus(secondAverageOffset);
            if (!Num.isFinite(firstDifference) || !Num.isFinite(secondDifference)) {
                return calculateWithoutAnchors(startIndex, index);
            }
            Num count = getBarSeries().numFactory().numOf(observations);
            Num firstIncrement = firstDifference.dividedBy(count);
            Num secondIncrement = secondDifference.dividedBy(count);
            if (firstIncrement instanceof DoubleNum && (lostPrecision(firstIncrement, firstDifference, count)
                    || lostPrecision(secondIncrement, secondDifference, count))) {
                return exactBinaryCovariance(startIndex, index);
            }
            if (lostPrecision(firstIncrement, firstDifference, count)
                    || lostPrecision(secondIncrement, secondDifference, count)) {
                return calculateWithoutAnchors(startIndex, index);
            }
            firstAverageOffset = firstAverageOffset.plus(firstIncrement);
            secondAverageOffset = secondAverageOffset.plus(secondIncrement);
            coDeviationTotal = coDeviationTotal
                    .plus(firstDifference.multipliedBy(secondOffset.minus(secondAverageOffset)));
        }
        Num covariance = coDeviationTotal.dividedBy(getBarSeries().numFactory().numOf(numberOfObservations));
        if (firstConstant || secondConstant) {
            return getBarSeries().numFactory().zero();
        }
        if (covariance instanceof DoubleNum && Math.abs(covariance.doubleValue()) < Double.MIN_NORMAL) {
            // Products and the final division can underflow into the subnormal range or to
            // zero.
            return exactBinaryCovariance(startIndex, index);
        }
        return Num.isFinite(covariance) ? covariance : calculateWithoutAnchors(startIndex, index);
    }

    private static boolean lostPrecision(Num increment, Num difference, Num count) {
        return increment.isZero() && !difference.isZero() || lostSubnormal(increment, difference, count);
    }

    private static boolean lostSubnormal(Num increment, Num difference, Num count) {
        return increment instanceof DoubleNum && !increment.isZero() && Num.isFinite(difference)
                && Math.abs(increment.doubleValue()) < Double.MIN_NORMAL
                && !increment.multipliedBy(count).isEqual(difference);
    }

    // Doubles are exact binary fractions, so BigDecimal sums and products of them
    // are exact.
    private Num exactBinaryCovariance(int startIndex, int index) {
        BigDecimal firstSum = BigDecimal.ZERO;
        BigDecimal secondSum = BigDecimal.ZERO;
        BigDecimal productSum = BigDecimal.ZERO;
        for (long i = startIndex; i <= index; i++) {
            Num firstValue = indicator1.getValue((int) i);
            Num secondValue = indicator2.getValue((int) i);
            if (!Num.isFinite(firstValue) || !Num.isFinite(secondValue)) {
                return NaN.NaN;
            }
            BigDecimal first = new BigDecimal(firstValue.doubleValue());
            BigDecimal second = new BigDecimal(secondValue.doubleValue());
            firstSum = firstSum.add(first);
            secondSum = secondSum.add(second);
            productSum = productSum.add(first.multiply(second));
        }
        BigDecimal n = BigDecimal.valueOf((long) index - startIndex + 1L);
        double covariance = nearestDouble(n.multiply(productSum).subtract(firstSum.multiply(secondSum)), n.multiply(n));
        return Double.isFinite(covariance) ? getBarSeries().numFactory().numOf(covariance) : NaN.NaN;
    }

    // A decimal quotient rounded first could land on a binary midpoint. Enough
    // digits to hold any double midpoint, plus a sticky digit for an inexact
    // remainder, keep the final binary rounding exact.
    private static double nearestDouble(BigDecimal numerator, BigDecimal denominator) {
        BigDecimal quotient = numerator.divide(denominator, MIDPOINT_DIGITS);
        if (quotient.multiply(denominator).compareTo(numerator) != 0) {
            quotient = quotient.add(quotient.ulp().movePointLeft(1).multiply(BigDecimal.valueOf(numerator.signum())));
        }
        return quotient.doubleValue();
    }

    // Only the final division applies the series context: strict contexts reject
    // intermediates of results they can represent.
    private Num exactCovariance(int startIndex, int index) {
        try {
            return exactCovarianceOrThrow(startIndex, index);
        } catch (ArithmeticException notRepresentable) {
            return NaN.NaN;
        }
    }

    private Num exactCovarianceOrThrow(int startIndex, int index) {
        BigDecimal firstSum = BigDecimal.ZERO;
        BigDecimal secondSum = BigDecimal.ZERO;
        BigDecimal productSum = BigDecimal.ZERO;
        BigDecimal firstAnchor = null;
        BigDecimal secondAnchor = null;
        for (long i = startIndex; i <= index; i++) {
            Num firstValue = indicator1.getValue((int) i);
            Num secondValue = indicator2.getValue((int) i);
            if (!Num.isFinite(firstValue) || !Num.isFinite(secondValue)) {
                return NaN.NaN;
            }
            if (firstAnchor == null) {
                firstAnchor = firstValue.bigDecimalValue();
                secondAnchor = secondValue.bigDecimalValue();
            }
            BigDecimal first = offset(firstValue.bigDecimalValue(), firstAnchor);
            BigDecimal second = offset(secondValue.bigDecimalValue(), secondAnchor);
            firstSum = firstSum.add(first);
            secondSum = secondSum.add(second);
            productSum = productSum.add(first.multiply(second));
        }
        BigDecimal n = BigDecimal.valueOf((long) index - startIndex + 1L);
        MathContext context = getBarSeries().numFactory().zero() instanceof DecimalNum decimal
                ? decimal.getMathContext()
                : MathContext.DECIMAL64;
        return getBarSeries().numFactory()
                .numOf(n.multiply(productSum).subtract(firstSum.multiply(secondSum)).divide(n.multiply(n), context));
    }

    // Anchoring keeps constant windows at zero even when squaring raw values would
    // overflow the scale.
    private static BigDecimal offset(BigDecimal value, BigDecimal anchor) {
        BigDecimal offset = value.subtract(anchor);
        return offset.signum() == 0 ? BigDecimal.ZERO : offset;
    }

    private Num calculateFromRunningSums(int index, int numberOfObservations) {
        Num zero = getBarSeries().numFactory().zero();
        if (barCount <= 1 || !IndicatorUtils.isSameSeries(indicator1.getBarSeries(), getBarSeries())
                || !IndicatorUtils.isSameSeries(indicator2.getBarSeries(), getBarSeries())
                || (zero instanceof DecimalNum decimal && decimal.getMathContext().getPrecision() < 16)) {
            return null;
        }
        try {
            Num meanProduct = productTotal.getValue(index)
                    .dividedBy(getBarSeries().numFactory().numOf(numberOfObservations));
            Num productMeans = sma1.getValue(index).multipliedBy(sma2.getValue(index));
            Num result = meanProduct.minus(productMeans);
            Num scale = meanProduct.abs().max(productMeans.abs());
            if (Num.isFinite(result) && Num.isFinite(scale)
                    && result.abs().isGreaterThan(scale.dividedBy(getBarSeries().numFactory().numOf(100000000)))) {
                return result;
            }
        } catch (ArithmeticException ignored) {
        }
        return null;
    }

    private Num calculateWithoutAnchors(int startIndex, int index) {
        Num firstMean = indicator1.getValue(startIndex);
        Num secondMean = indicator2.getValue(startIndex);
        Num covariance = getBarSeries().numFactory().zero();
        int observations = 1;
        for (long i = (long) startIndex + 1L; i <= (long) index; i++) {
            Num firstValue = indicator1.getValue((int) i);
            Num secondValue = indicator2.getValue((int) i);
            if (!Num.isFinite(firstValue) || !Num.isFinite(secondValue)) {
                return NaN.NaN;
            }
            observations++;
            Num count = getBarSeries().numFactory().numOf(observations);
            // Divide first: the difference of opposite extremes can overflow.
            Num firstDifference = firstValue.minus(firstMean);
            Num secondDifference = secondValue.minus(secondMean);
            boolean firstFinite = Num.isFinite(firstDifference);
            boolean secondFinite = Num.isFinite(secondDifference);
            Num firstMeanChange = firstFinite ? firstDifference.dividedBy(count)
                    : firstValue.dividedBy(count).minus(firstMean.dividedBy(count));
            Num secondMeanChange = secondFinite ? secondDifference.dividedBy(count)
                    : secondValue.dividedBy(count).minus(secondMean.dividedBy(count));
            // A lost mean change only matters once a later observation reuses that mean.
            if (i < index && (lostPrecision(firstMeanChange, firstDifference, count)
                    || lostPrecision(secondMeanChange, secondDifference, count))) {
                return firstMeanChange instanceof DoubleNum ? exactBinaryCovariance(startIndex, index) : NaN.NaN;
            }
            Num previousWeight = getBarSeries().numFactory().numOf(observations - 1).dividedBy(count);
            Num contribution;
            // Scale the larger difference first to avoid underflow.
            if (secondFinite && (!firstFinite || firstDifference.abs().isGreaterThanOrEqual(secondDifference.abs()))) {
                contribution = firstMeanChange.multipliedBy(previousWeight).multipliedBy(secondDifference);
            } else if (firstFinite) {
                contribution = secondMeanChange.multipliedBy(previousWeight).multipliedBy(firstDifference);
            } else {
                contribution = firstMeanChange.multipliedBy(secondMeanChange)
                        .multipliedBy(getBarSeries().numFactory().numOf(observations - 1));
            }
            firstMean = firstMean.plus(firstMeanChange);
            secondMean = secondMean.plus(secondMeanChange);
            covariance = covariance.multipliedBy(previousWeight).plus(contribution);
        }
        return Num.isFinite(covariance) ? covariance : NaN.NaN;
    }

    @Override
    public boolean isStable() {
        return super.isStable() && (retainedBegin() <= 0 || getBarSeries().getEndIndex() >= stableBoundary());
    }

    private int retainedBegin() {
        return Math.max(getBarSeries().getBeginIndex(),
                Math.max(indicator1.getBarSeries().getBeginIndex(), indicator2.getBarSeries().getBeginIndex()));
    }

    @Override
    public int getCountOfUnstableBars() {
        return CorrelationWindowSupport.unstableBars(barCount, indicator1, indicator2);
    }

    private long stableBoundary() {
        long firstStart = Math.max(0L, indicator1.getBarSeries().getBeginIndex()) + indicator1.getCountOfUnstableBars();
        long secondStart = Math.max(0L, indicator2.getBarSeries().getBeginIndex())
                + indicator2.getCountOfUnstableBars();
        long retainedStart = Math.max(Math.max(firstStart, secondStart), getBarSeries().getBeginIndex());
        return retainedStart + (long) barCount - 1L;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " barCount: " + barCount;
    }
}
