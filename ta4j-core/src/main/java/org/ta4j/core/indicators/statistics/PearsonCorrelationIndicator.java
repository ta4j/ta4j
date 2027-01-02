/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.statistics;

import static org.ta4j.core.num.NaN.NaN;

import java.math.RoundingMode;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.IndicatorUtils;
import org.ta4j.core.indicators.RecursiveCachedIndicator;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.DoubleNum;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * Indicator-Pearson-Correlation
 *
 * Sequential requests reuse rolling sums when both inputs share a series and
 * the state and numeric precision permit; other requests scan the window. When
 * moments lose precision or the variance product overflows or underflows,
 * recovery uses scaled, centered observations. A result outside [-1, 1] also
 * triggers recovery before bounding any residual rounding error. Warm-up
 * includes implicit zero pairs up to the window size. A constant input in a
 * full window or unrepresentable arithmetic yields NaN.
 *
 * @see <a href=
 *      "http://www.statisticshowto.com/probability-and-statistics/correlation-coefficient-formula/">
 *      http://www.statisticshowto.com/probability-and-statistics/correlation-coefficient-formula/</a>
 */
public class PearsonCorrelationIndicator extends RecursiveCachedIndicator<Num> {

    private static final int SIGNIFICANCE_THRESHOLD = 1_000_000_000;
    private static final long EXACT_INTEGER_BOUND = 1L << 49;
    private static final long EXACT_INTEGER_INPUT_BOUND = 1L << 24;

    private final Indicator<Num> indicator1;
    private final Indicator<Num> indicator2;
    private final int barCount;
    private final transient ReentrantLock rollingLock = new ReentrantLock();
    private transient volatile int rollingIndex = -1;
    private transient volatile int rollingStart = -1;
    private transient volatile long rollingRevision = -1;
    private transient int rollingUpdates;
    private transient Num rollingX;
    private transient Num rollingY;
    private transient Num rollingXX;
    private transient Num rollingYY;
    private transient Num rollingXY;
    private transient Num peakXX;
    private transient Num peakYY;
    private transient Num rollingExactIntegerMagnitude;

    /**
     * Constructor.
     *
     * @param indicator1 the first indicator
     * @param indicator2 the second indicator
     * @param barCount   the time frame
     */
    public PearsonCorrelationIndicator(Indicator<Num> indicator1, Indicator<Num> indicator2, int barCount) {
        super(indicator1.getBarSeries(), indicator1, indicator2);
        this.indicator1 = indicator1;
        this.indicator2 = indicator2;
        this.barCount = barCount;
    }

    /**
     * The correlation over a fixed window reads only retained bars, so every cached
     * value stays recomputable from the retained window after a head advance: the
     * unstable-range floor applies instead of keeping every cached value.
     */
    @Override
    protected boolean hasRecursiveDependencies() {
        return false;
    }

    @Override
    protected Num calculate(int index) {
        BarSeries first = indicator1.getBarSeries();
        BarSeries second = indicator2.getBarSeries();
        boolean sameSeries = IndicatorUtils.isSameSeries(first, second);
        long firstRevision = first.getBarHistoryRevision();
        BooleanSupplier dependenciesIntact = captureDependencyCheck(index);
        int beginIndex = Math.max(0, first.getBeginIndex());
        int start = Math.max(beginIndex, index - barCount + 1);
        Num result;
        try {
            result = sameSeries || CorrelationWindowSupport.windowIsAvailable(second, start, index)
                    ? calculateWindow(index, beginIndex, start, sameSeries)
                    : NaN;
        } catch (IndexOutOfBoundsException missingBar) {
            if (inputsIntact(first, firstRevision, start, dependenciesIntact)) {
                throw missingBar;
            }
            markResultTransient();
            return NaN;
        }
        // A correction between passes invalidates the returned value as well as
        // the cache entry. Eviction can advance the head without a revision bump.
        if (!inputsIntact(first, firstRevision, start, dependenciesIntact)) {
            markResultTransient();
            return NaN;
        }
        return result;
    }

    private static boolean inputsIntact(BarSeries first, long revision, int start, BooleanSupplier dependenciesIntact) {
        // A deferred callback can publish its revision as it clears the pending flag.
        return dependenciesIntact.getAsBoolean() && first.getBarHistoryRevision() == revision
                && first.getBeginIndex() <= start;
    }

    private Num calculateWindow(int index, int beginIndex, int start, boolean singleSeries) {
        NumFactory numFactory = getBarSeries().numFactory();
        // Evicted windows normalize by retained observations. Warm-up keeps the
        // historical barCount normalization.
        int normalizationCount = beginIndex > 0 ? index - start + 1 : barCount;
        boolean fullWindow = normalizationCount == index - start + 1;
        Num result = fromMoments(index, beginIndex, start, singleSeries, normalizationCount, fullWindow);
        if (result != null) {
            if (!Num.isFinite(result)) {
                return NaN;
            }
            if (withinBounds(result, numFactory)) {
                return result;
            }
        }
        // Both rolling and scanned moments can overshoot even for an imperfect fit.
        try {
            IntFunction<Num> xDelta = scaledDeltas(indicator1, start, index, fullWindow);
            IntFunction<Num> yDelta = scaledDeltas(indicator2, start, index, fullWindow);
            if (xDelta == null || yDelta == null) {
                return NaN;
            }
            Num centered = CorrelationWindowSupport.centeredPearson(numFactory, xDelta, yDelta, index - start + 1,
                    normalizationCount, PearsonCorrelationIndicator::markResultTransient);
            return Num.isFinite(centered) ? centered.min(numFactory.one()).max(numFactory.minusOne()) : NaN;
        } catch (ArithmeticException unrepresentable) {
            return NaN;
        }
    }

    private static boolean withinBounds(Num result, NumFactory factory) {
        return result.isLessThanOrEqual(factory.one()) && result.isGreaterThanOrEqual(factory.minusOne());
    }

    // Null requests centered recovery. NaN means the correlation is undefined.
    @SuppressFBWarnings(value = "AT_STALE_THREAD_WRITE_OF_PRIMITIVE", justification = "Rolling aggregate state is read and written only while holding rollingLock.")
    private Num fromMoments(int index, int beginIndex, int start, boolean singleSeries, int normalizationCount,
            boolean fullWindow) {
        NumFactory numFactory = getBarSeries().numFactory();
        boolean supported = barCount > 1 && singleSeries && (!(numFactory.zero() instanceof DecimalNum decimal)
                || decimal.getMathContext().getPrecision() >= 16);
        var snapshot = supported ? synchronizeCacheWithSeries(getBarSeries()) : null;
        boolean terminal = snapshot != null && index == snapshot.endIndex();
        if (snapshot != null) {
            if (terminal && index > start) {
                getValue(index - 1);
            }
            int checkpoint = rollingIndex;
            int previousStart = rollingStart;
            long revision = rollingRevision;
            if (checkpoint == index - 1 && previousStart >= beginIndex && start >= previousStart
                    && start <= previousStart + 1 && isCached(checkpoint)) {
                var changes = getBarSeries().getBarSeriesChangeSnapshot(revision);
                Num x = indicator1.getValue(index);
                Num y = indicator2.getValue(index);
                Num oldX = start == previousStart ? null : indicator1.getValue(previousStart);
                Num oldY = start == previousStart ? null : indicator2.getValue(previousStart);
                Num result = advance(checkpoint, previousStart, revision, changes.revision(),
                        changes.earliestChangedIndex(), changes.removedThroughIndex(), index, start, normalizationCount,
                        x, y, oldX, oldY, terminal);
                if (result != null) {
                    return result;
                }
            }
        }
        Num n = numFactory.numOf(normalizationCount);

        Num zero = numFactory.zero();
        Num Sx = zero;
        Num Sy = zero;
        Num Sxx = zero;
        Num Syy = zero;
        Num Sxy = zero;
        Num firstX = null;
        Num firstY = null;
        boolean constantX = true;
        boolean constantY = true;
        Num exactIntegerMagnitude = snapshot != null && !terminal && snapshot.revision() >= 0
                && (zero instanceof DoubleNum || zero instanceof DecimalNum) ? zero : null;

        for (int i = start; i <= index; i++) {

            Num x = indicator1.getValue(i);
            Num y = indicator2.getValue(i);

            if (i == start) {
                firstX = x;
                firstY = y;
            } else {
                constantX = constantX && x.isEqual(firstX);
                constantY = constantY && y.isEqual(firstY);
            }
            try {
                Sx = Sx.plus(x);
                Sy = Sy.plus(y);
                Sxy = Sxy.plus(x.multipliedBy(y));
                Sxx = Sxx.plus(x.multipliedBy(x));
                Syy = Syy.plus(y.multipliedBy(y));
                if (exactIntegerMagnitude != null) {
                    exactIntegerMagnitude = extendExactIntegerMagnitude(exactIntegerMagnitude, x, y);
                }
            } catch (ArithmeticException unrepresentable) {
                return NaN;
            }
        }

        // Cancellation can leave a positive variance for constant data. Warm-up still
        // includes implicit zeros.
        if (fullWindow && (constantX || constantY)) {
            return NaN;
        }
        Num result;
        try {
            Num xTerm = n.multipliedBy(Sxx);
            Num yTerm = n.multipliedBy(Syy);
            Num xVariance = xTerm.minus(Sx.multipliedBy(Sx));
            Num yVariance = yTerm.minus(Sy.multipliedBy(Sy));
            Num xyTerm = n.multipliedBy(Sxy);
            Num sumProduct = Sx.multipliedBy(Sy);
            Num covariance = xyTerm.minus(sumProduct);
            boolean finiteMoments = Num.isFinite(covariance) && Num.isFinite(xVariance) && Num.isFinite(yVariance);
            Num product = xVariance.multipliedBy(yVariance);
            boolean usableProduct = CorrelationWindowSupport.hasUsableVarianceProduct(product);
            Num threshold = numFactory.numOf(SIGNIFICANCE_THRESHOLD);
            // Separate roots cannot recover digits already lost in the subtraction.
            // Exact decimal arithmetic has no rounding to recover, and scaling may
            // require a non-terminating division.
            boolean exactDecimal = zero instanceof DecimalNum decimal && (decimal.getMathContext().getPrecision() == 0
                    || decimal.getMathContext().getRoundingMode() == RoundingMode.UNNECESSARY);
            if (!exactDecimal && (fullWindow || zero instanceof DoubleNum)
                    && (!finiteMoments || !usableProduct || underflowedSquares(Sxx, Syy)
                            || xVariance.isLessThanOrEqual(xTerm.dividedBy(threshold))
                            || yVariance.isLessThanOrEqual(yTerm.dividedBy(threshold))
                            || losesSignificance(xyTerm, sumProduct, covariance, threshold, true))) {
                return null;
            }
            if (!finiteMoments || !xVariance.isPositive() || !yVariance.isPositive()) {
                return NaN;
            }
            Num denominator = usableProduct ? product.sqrt() : xVariance.sqrt().multipliedBy(yVariance.sqrt());
            result = covariance.dividedBy(denominator);
        } catch (ArithmeticException unrepresentable) {
            return NaN;
        }
        // A later window can inherit a scan's error without overshooting.
        if (snapshot != null && !terminal && snapshot.revision() >= 0 && withinBounds(result, numFactory)
                && Num.isFinite(Sx) && Num.isFinite(Sy) && Num.isFinite(Sxx) && Num.isFinite(Syy) && Num.isFinite(Sxy)
                && !isResultTransient() && rollingLock.tryLock()) {
            try {
                rollingX = Sx;
                rollingY = Sy;
                rollingXX = Sxx;
                rollingYY = Syy;
                rollingXY = Sxy;
                peakXX = Sxx;
                peakYY = Syy;
                rollingExactIntegerMagnitude = exactIntegerMagnitude;
                rollingUpdates = 0;
                rollingStart = start;
                rollingIndex = index;
                rollingRevision = snapshot.revision();
            } finally {
                rollingLock.unlock();
            }
        }
        return result;
    }

    private static boolean underflowedSquares(Num xx, Num yy) {
        // A large second variance can mask a subnormal sum of squares in the product.
        return xx instanceof DoubleNum
                && (xx.doubleValue() < Double.MIN_NORMAL || yy.doubleValue() < Double.MIN_NORMAL);
    }

    // Read by index so recovery does not require a pair of window-sized arrays.
    private static IntFunction<Num> scaledDeltas(Indicator<Num> input, int start, int end, boolean fullWindow) {
        Num anchor = input.getValue(start);
        if (!Num.isFinite(anchor)) {
            return null;
        }
        Num maximum = anchor.abs();
        for (int i = start + 1; i <= end; i++) {
            Num value = input.getValue(i);
            if (!Num.isFinite(value)) {
                return null;
            }
            maximum = maximum.max(value.abs());
        }
        if (maximum.isZero()) {
            return null;
        }
        Num scale = maximum;
        if (!fullWindow) {
            // Anchor at zero so missing observations also have zero delta.
            return offset -> input.getValue(start + offset).dividedBy(scale);
        }
        return offset -> CorrelationWindowSupport.scaledDelta(input.getValue(start + offset), anchor, scale);
    }

    private Num advance(int expected, int previousStart, long expectedRevision, long revision, int earliestChange,
            int removedThrough, int target, int start, int count, Num x, Num y, Num oldX, Num oldY, boolean terminal) {
        if (isResultTransient() || expectedRevision < 0 || revision < 0 || !Num.isFinite(x) || !Num.isFinite(y)
                || (oldX != null && (!Num.isFinite(oldX) || !Num.isFinite(oldY))) || !rollingLock.tryLock()) {
            return null;
        }
        try {
            if (rollingIndex != expected || rollingStart != previousStart || rollingRevision != expectedRevision
                    || target != expected + 1 || rollingUpdates >= barCount
                    || (earliestChange >= 0 && earliestChange <= expected) || removedThrough >= previousStart) {
                return null;
            }
            Num sx = rollingX;
            Num sy = rollingY;
            Num sxx = rollingXX;
            Num syy = rollingYY;
            Num sxy = rollingXY;
            NumFactory factory = getBarSeries().numFactory();
            Num threshold = factory.numOf(SIGNIFICANCE_THRESHOLD);
            Num exactIntegerMagnitude = rollingExactIntegerMagnitude == null ? null
                    : extendExactIntegerMagnitude(rollingExactIntegerMagnitude, x, y);
            Num xx = x.multipliedBy(x);
            Num yy = y.multipliedBy(y);
            Num xy = x.multipliedBy(y);
            if (oldX != null) {
                Num oldXX = oldX.multipliedBy(oldX);
                Num oldYY = oldY.multipliedBy(oldY);
                Num oldXY = oldX.multipliedBy(oldY);
                Num remainingX = sx.minus(oldX);
                Num remainingY = sy.minus(oldY);
                Num remainingXX = sxx.minus(oldXX);
                Num remainingYY = syy.minus(oldYY);
                Num remainingXY = sxy.minus(oldXY);
                // Check before adding the new value: it can hide a lost residual.
                if (exactIntegerMagnitude == null && (losesSignificance(sx, oldX, remainingX, threshold, true)
                        || losesSignificance(sy, oldY, remainingY, threshold, true)
                        || losesSignificance(sxx, oldXX, remainingXX, threshold, true)
                        || losesSignificance(syy, oldYY, remainingYY, threshold, true)
                        || losesSignificance(sxy, oldXY, remainingXY, threshold, true))) {
                    return null;
                }
                sx = remainingX;
                sy = remainingY;
                sxx = remainingXX;
                syy = remainingYY;
                sxy = remainingXY;
            }
            Num nextX = sx.plus(x);
            Num nextY = sy.plus(y);
            Num nextXX = sxx.plus(xx);
            Num nextYY = syy.plus(yy);
            Num nextXY = sxy.plus(xy);
            if (exactIntegerMagnitude == null && (losesSignificance(sx, x, nextX, threshold, false)
                    || losesSignificance(sy, y, nextY, threshold, false)
                    || losesSignificance(sxx, xx, nextXX, threshold, false)
                    || losesSignificance(syy, yy, nextYY, threshold, false)
                    || losesSignificance(sxy, xy, nextXY, threshold, false))) {
                return null;
            }
            sx = nextX;
            sy = nextY;
            sxx = nextXX;
            syy = nextYY;
            sxy = nextXY;
            Num n = factory.numOf(count);
            Num xTerm = n.multipliedBy(sxx);
            Num yTerm = n.multipliedBy(syy);
            Num xyTerm = n.multipliedBy(sxy);
            Num xVariance = xTerm.minus(sx.multipliedBy(sx));
            Num yVariance = yTerm.minus(sy.multipliedBy(sy));
            Num covariance = xyTerm.minus(sx.multipliedBy(sy));
            // Rounding from an expired spike can persist for several updates.
            // Only a fresh scan resets the scale of the accumulated error.
            Num nextPeakXX = peakXX.max(sxx);
            Num nextPeakYY = peakYY.max(syy);
            Num xScale = exactIntegerMagnitude == null ? n.multipliedBy(nextPeakXX) : xTerm;
            Num yScale = exactIntegerMagnitude == null ? n.multipliedBy(nextPeakYY) : yTerm;
            if (!Num.isFinite(sx) || !Num.isFinite(sy) || !Num.isFinite(sxx) || !Num.isFinite(syy) || !Num.isFinite(sxy)
                    || !Num.isFinite(xVariance) || !Num.isFinite(yVariance) || !Num.isFinite(covariance)
                    || xVariance.abs().isLessThanOrEqual(xScale.dividedBy(threshold))
                    || yVariance.abs().isLessThanOrEqual(yScale.dividedBy(threshold))
                    || covariance.abs().isLessThanOrEqual(xyTerm.abs().dividedBy(threshold))) {
                return null;
            }
            Num product = xVariance.multipliedBy(yVariance);
            if (underflowedSquares(sxx, syy) || !CorrelationWindowSupport.hasUsableVarianceProduct(product)) {
                return null;
            }
            Num result = xVariance.isPositive() && yVariance.isPositive() ? covariance.dividedBy(product.sqrt()) : NaN;
            if (!terminal && withinBounds(result, factory)) {
                rollingX = sx;
                rollingY = sy;
                rollingXX = sxx;
                rollingYY = syy;
                rollingXY = sxy;
                peakXX = nextPeakXX;
                peakYY = nextPeakYY;
                rollingExactIntegerMagnitude = exactIntegerMagnitude;
                rollingUpdates++;
                rollingStart = start;
                rollingIndex = target;
            }
            rollingRevision = revision;
            return result;
        } catch (ArithmeticException e) {
            return null;
        } finally {
            rollingLock.unlock();
        }
    }

    private Num extendExactIntegerMagnitude(Num maximum, Num x, Num y) {
        if (!Num.isFinite(x) || !Num.isFinite(y)) {
            return null;
        }
        NumFactory factory = getBarSeries().numFactory();
        Num xMagnitude = x.abs();
        Num yMagnitude = y.abs();
        Num nextMaximum = maximum.max(xMagnitude).max(yMagnitude);
        if (nextMaximum.isGreaterThan(factory.numOf(EXACT_INTEGER_INPUT_BOUND))
                || !isExactInteger(x, xMagnitude, factory.one()) || !isExactInteger(y, yMagnitude, factory.one())) {
            return null;
        }
        // Bound every integer product and its accumulated sum, including an update.
        Num bound = nextMaximum.multipliedBy(nextMaximum).multipliedBy(factory.numOf((long) barCount + 1));
        return bound.isLessThanOrEqual(factory.numOf(EXACT_INTEGER_BOUND)) ? nextMaximum : null;
    }

    private static boolean isExactInteger(Num value, Num magnitude, Num one) {
        return (value instanceof DoubleNum
                || (value instanceof DecimalNum decimal && decimal.getMathContext().getPrecision() >= 16))
                && (magnitude.isZero() || (magnitude.isGreaterThanOrEqual(one) && value.isEqual(value.floor())));
    }

    private static boolean losesSignificance(Num before, Num operand, Num result, Num threshold, boolean subtract) {
        return !before.isZero() && !operand.isZero() && (before.isPositive() == operand.isPositive()) == subtract
                && result.abs().isLessThanOrEqual(before.abs().max(operand.abs()).dividedBy(threshold));
    }

    @Override
    public int getCountOfUnstableBars() {
        int baseUnstableBars = Math.max(indicator1.getCountOfUnstableBars(), indicator2.getCountOfUnstableBars());
        return baseUnstableBars + barCount - 1;
    }
}
