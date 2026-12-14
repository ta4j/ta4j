/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.statistics;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.IndicatorUtils;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * Rolling mutual information indicator.
 *
 * <p>
 * Mutual information measures how much observing one windowed variable reduces
 * uncertainty about the other. This v1 implementation discretizes both numeric
 * windows into equal-width bins and reports natural-log mutual information in
 * nats. Constant windows have zero mutual information because they contain no
 * uncertainty to reduce.
 * </p>
 *
 * <p>
 * <b>Binning note:</b> Equal-width bins are intentionally fixed for this
 * initial API. Skewed or heavy-tailed financial series can place most samples
 * in only a few bins, so interpret the output as discretized mutual information
 * for the configured bins rather than as a continuous mutual-information
 * estimator.
 * </p>
 *
 * <p>
 * Returns {@code NaN} when the active {@link NumFactory} cannot represent the
 * calculation, for example a non-terminating bin width, probability or
 * logarithm with unlimited {@code DecimalNum} precision.
 * </p>
 *
 * @since 0.22.7
 */
public class MutualInformationIndicator extends CachedIndicator<Num> {

    private final Indicator<Num> first;
    private final Indicator<Num> second;
    private final int barCount;
    private final int binCount;

    /**
     * Constructor.
     *
     * @param first    first numeric indicator
     * @param second   second numeric indicator
     * @param barCount rolling window length, must be at least 2
     * @param binCount number of equal-width bins, must be at least 2; larger values
     *                 increase resolution but can produce sparse bins on small or
     *                 skewed windows
     * @throws IllegalArgumentException if {@code barCount < 2},
     *                                  {@code binCount < 2}, or indicators use
     *                                  different series
     * @throws NullPointerException     if an indicator is null
     * @since 0.22.7
     */
    public MutualInformationIndicator(Indicator<Num> first, Indicator<Num> second, int barCount, int binCount) {
        super(first, second);
        IndicatorUtils.requireSameSeries(first, second);
        this.first = first;
        this.second = second;
        this.barCount = CorrelationWindowSupport.validateBarCount(barCount);
        this.binCount = CorrelationWindowSupport.validateBinCount(binCount);
    }

    @Override
    protected Num calculate(int index) {
        if (index < getCountOfUnstableBars()) {
            return NaN.NaN;
        }
        CorrelationWindowSupport.NumericWindow window = CorrelationWindowSupport.pairedWindow(first, second, index,
                barCount);
        if (window == null) {
            return NaN.NaN;
        }

        try {
            return mutualInformation(window, getBarSeries().numFactory());
        } catch (ArithmeticException unrepresentable) {
            // the active MathContext cannot represent a bin width, bin coordinate,
            // probability or logarithm, e.g. a non-terminating quotient with
            // unlimited precision
            return NaN.NaN;
        }
    }

    private Num mutualInformation(CorrelationWindowSupport.NumericWindow window, NumFactory numFactory) {
        BinMapper firstMapper = BinMapper.from(window.firstValues(), window.sampleCount(), binCount);
        BinMapper secondMapper = BinMapper.from(window.secondValues(), window.sampleCount(), binCount);
        if (firstMapper == null || secondMapper == null) {
            return NaN.NaN;
        }
        if (firstMapper.constant || secondMapper.constant) {
            return numFactory.zero();
        }

        // Only occupied bins are stored, so memory and work follow the sample count
        // rather than binCount^2. Ascending joint keys keep the row-major summation
        // order of a dense histogram.
        Map<Long, Integer> jointCounts = new HashMap<>();
        Map<Integer, Integer> firstCounts = new HashMap<>();
        Map<Integer, Integer> secondCounts = new HashMap<>();
        for (int i = 0; i < window.sampleCount(); i++) {
            int firstBin = firstMapper.bin(window.firstValues()[i]);
            int secondBin = secondMapper.bin(window.secondValues()[i]);
            jointCounts.merge((long) firstBin * binCount + secondBin, 1, Integer::sum);
            firstCounts.merge(firstBin, 1, Integer::sum);
            secondCounts.merge(secondBin, 1, Integer::sum);
        }
        long[] occupiedJointBins = new long[jointCounts.size()];
        int occupiedIndex = 0;
        for (long jointBin : jointCounts.keySet()) {
            occupiedJointBins[occupiedIndex++] = jointBin;
        }
        Arrays.sort(occupiedJointBins);

        Num sampleCount = numFactory.numOf(window.sampleCount());
        Num mutualInformation = numFactory.zero();
        for (long jointBin : occupiedJointBins) {
            int firstBin = (int) (jointBin / binCount);
            int secondBin = (int) (jointBin % binCount);
            Num jointProbability = numFactory.numOf(jointCounts.get(jointBin)).dividedBy(sampleCount);
            Num firstProbability = numFactory.numOf(firstCounts.get(firstBin)).dividedBy(sampleCount);
            Num secondProbability = numFactory.numOf(secondCounts.get(secondBin)).dividedBy(sampleCount);
            Num ratio = jointProbability.dividedBy(firstProbability.multipliedBy(secondProbability));
            mutualInformation = mutualInformation.plus(jointProbability.multipliedBy(ratio.log()));
        }
        return Num.isFinite(mutualInformation) ? mutualInformation : NaN.NaN;
    }

    @Override
    public int getCountOfUnstableBars() {
        return CorrelationWindowSupport.unstableBars(barCount, first, second);
    }

    static final class BinMapper {

        private final Num minimum;
        private final Num maximum;
        private final Num width;
        private final int binCount;
        private final boolean constant;

        private BinMapper(Num minimum, Num maximum, Num width, int binCount, boolean constant) {
            this.minimum = minimum;
            this.maximum = maximum;
            this.width = width;
            this.binCount = binCount;
            this.constant = constant;
        }

        static BinMapper from(Num[] values, int sampleCount, int binCount) {
            Num minimum = values[0];
            Num maximum = values[0];
            for (int i = 1; i < sampleCount; i++) {
                minimum = minimum.min(values[i]);
                maximum = maximum.max(values[i]);
            }
            if (minimum.compareTo(maximum) == 0) {
                return new BinMapper(minimum, maximum, minimum.getNumFactory().zero(), binCount, true);
            }
            Num width = maximum.minus(minimum).dividedBy(minimum.getNumFactory().numOf(binCount));
            return !Num.isFinite(width) || width.isZero() ? null
                    : new BinMapper(minimum, maximum, width, binCount, false);
        }

        int bin(Num value) {
            if (value.isGreaterThanOrEqual(maximum)) {
                return binCount - 1;
            }
            Num coordinate = value.minus(minimum).dividedBy(width);
            if (coordinate.isNegative()) {
                return 0;
            }
            Number delegate = coordinate.getDelegate();
            if (delegate instanceof BigDecimal decimalValue ? decimalValue.compareTo(BigDecimal.valueOf(binCount)) >= 0
                    : delegate != null ? delegate.doubleValue() >= binCount
                            : coordinate.bigDecimalValue().compareTo(BigDecimal.valueOf(binCount)) >= 0) {
                return binCount - 1;
            }
            return coordinate.intValue();
        }
    }
}
