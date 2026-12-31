/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.volume;

import static org.ta4j.core.num.NaN.NaN;

import java.util.concurrent.locks.ReentrantLock;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.helpers.PreviousValueIndicator;
import org.ta4j.core.indicators.helpers.RunningTotalIndicator;
import org.ta4j.core.indicators.helpers.TypicalPriceIndicator;
import org.ta4j.core.indicators.helpers.VolumeIndicator;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.DoubleNum;
import org.ta4j.core.num.Num;

/**
 * Money Flow Index (MFI) indicator.
 * <p>
 * MFI is a volume-weighted version of RSI that shows shifts in buying and
 * selling pressure. It uses both price and volume to measure buying and selling
 * pressure. For more information, @see: <a href=
 * "https://school.stockcharts.com/doku.php?id=technical_indicators:money_flow_index_mfi"></a>
 * </p>
 * <p>
 * MFI is the percentage of total money flow that is positive. The value is 100
 * for positive flow alone, 0 for negative flow alone and 50 when both are zero.
 * With {@link DecimalNum}, each calculation sums the window directly to avoid
 * retaining rounding errors when a large flow leaves the window. This takes
 * linear time in the window size.
 * </p>
 */
public class MoneyFlowIndexIndicator extends CachedIndicator<Num> {

    private final PreviousValueIndicator previousTypicalPrice;
    private final TypicalPriceIndicator typicalPrice;
    private final VolumeIndicator volume;
    private final transient RunningTotalIndicator positiveTotal;
    private final transient RunningTotalIndicator negativeTotal;
    private final transient DoubleMoneyFlowWindow doubleWindow = new DoubleMoneyFlowWindow();
    private final int barCount;

    /**
     * Constructor.
     *
     * @param series   the bar series
     * @param barCount the time frame
     */
    public MoneyFlowIndexIndicator(BarSeries series, int barCount) {
        super(series);

        // Calculating typical price and volume for the series
        this.typicalPrice = new TypicalPriceIndicator(series);
        this.previousTypicalPrice = new PreviousValueIndicator(this.typicalPrice);
        this.volume = new VolumeIndicator(series);
        this.barCount = barCount;
        this.positiveTotal = new RunningTotalIndicator(moneyFlow(series, true), barCount);
        this.negativeTotal = new RunningTotalIndicator(moneyFlow(series, false), barCount);
    }

    @Override
    protected Num calculate(int index) {
        // Return NaN for unstable bars
        if (index < this.getCountOfUnstableBars()) {
            return NaN;
        }

        final var numFactory = getBarSeries().numFactory();
        Num sumOfPositiveMoneyFlowVolume;
        Num sumOfNegativeMoneyFlowVolume;

        // Start from the first bar or the start of the window
        int startIndex = Math.max(0, index - barCount + 1);
        if (barCount > 0 && numFactory.zero() instanceof DoubleNum) {
            DoubleMoneyFlow sums = doubleWindow.sumsAt(index);
            sumOfPositiveMoneyFlowVolume = numFactory.numOf(sums.positive());
            sumOfNegativeMoneyFlowVolume = numFactory.numOf(sums.negative());
        } else if (barCount > 1 && startIndex >= getBarSeries().getBeginIndex()
                && !(numFactory.zero() instanceof DecimalNum)) {
            sumOfPositiveMoneyFlowVolume = positiveTotal.getValue(index);
            sumOfNegativeMoneyFlowVolume = negativeTotal.getValue(index);
        } else {
            // Decimals are rounded too, so a total that subtracts the outgoing flow
            // could keep an error larger than the flows left in the window
            sumOfPositiveMoneyFlowVolume = numFactory.zero();
            sumOfNegativeMoneyFlowVolume = numFactory.zero();
            for (int age = index - startIndex; age >= 0; age--) {
                int i = index - age;
                Num currentTypicalPriceValue = typicalPrice.getValue(i);
                Num previousTypicalPriceValue = previousTypicalPrice.getValue(i);
                Num currentVolume = volume.getValue(i);

                Num rawMoneyFlowValue = currentTypicalPriceValue.multipliedBy(currentVolume);
                if (currentTypicalPriceValue.isGreaterThan(previousTypicalPriceValue)) {
                    sumOfPositiveMoneyFlowVolume = sumOfPositiveMoneyFlowVolume.plus(rawMoneyFlowValue);
                } else if (currentTypicalPriceValue.isLessThan(previousTypicalPriceValue)) {
                    sumOfNegativeMoneyFlowVolume = sumOfNegativeMoneyFlowVolume.plus(rawMoneyFlowValue);
                }
            }
        }

        Num totalMoneyFlowVolume = sumOfPositiveMoneyFlowVolume.plus(sumOfNegativeMoneyFlowVolume);
        if (totalMoneyFlowVolume.isZero()) {
            return numFactory.numOf(50);
        }
        if (!Num.isFinite(totalMoneyFlowVolume)) {
            // Two finite sums can have a total beyond the double range, their halves cannot
            Num half = numFactory.numOf(0.5);
            sumOfPositiveMoneyFlowVolume = sumOfPositiveMoneyFlowVolume.multipliedBy(half);
            totalMoneyFlowVolume = sumOfPositiveMoneyFlowVolume.plus(sumOfNegativeMoneyFlowVolume.multipliedBy(half));
        }

        // Same as 100 - 100 / (1 + positive / negative), but also defined without
        // negative money flow. Dividing first keeps the product in range.
        return sumOfPositiveMoneyFlowVolume.dividedBy(totalMoneyFlowVolume).multipliedBy(numFactory.hundred());
    }

    private Indicator<Num> moneyFlow(BarSeries series, boolean positive) {
        return new CachedIndicator<Num>(series) {
            @Override
            protected Num calculate(int index) {
                Num current = typicalPrice.getValue(index);
                Num previous = previousTypicalPrice.getValue(index);
                Num raw = current.multipliedBy(volume.getValue(index));
                boolean matches = positive ? current.isGreaterThan(previous) : current.isLessThan(previous);
                return matches ? raw : getBarSeries().numFactory().zero();
            }

            @Override
            public int getCountOfUnstableBars() {
                return previousTypicalPrice.getCountOfUnstableBars();
            }
        };
    }

    @Override
    public int getCountOfUnstableBars() {
        return previousTypicalPrice.getCountOfUnstableBars() + barCount - 1;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " barCount: " + barCount;
    }

    private record DoubleMoneyFlow(double positive, double negative) {
    }

    /**
     * Sums the money flows of a window for {@link DoubleNum}.
     * <p>
     * A rolling total that subtracts the outgoing flow keeps rounding errors that
     * can be larger than the flows left in the window. This class only adds: the
     * flows are the leaves of two balanced binary trees, and the flow of bar
     * {@code i} always has the slot {@code i % barCount}. The sums therefore depend
     * only on the window and not on earlier reads, and the step to the next bar
     * takes O(log barCount) additions.
     */
    private final class DoubleMoneyFlowWindow {

        private final ReentrantLock lock = new ReentrantLock();
        // Node 1 is the root, node n has the children 2n and 2n + 1, and the leaves
        // start at barCount.
        private double[] positive;
        private double[] negative;
        private int storedIndex = -1;
        private long storedRevision = -1;

        DoubleMoneyFlow sumsAt(int index) {
            BarSeries series = getBarSeries();
            // The last bar can still change, so only the window before it is stored
            boolean last = index == series.getEndIndex();
            int stored = last ? index - 1 : index;
            // The first retained bar has lost its previous price, so its flow is not
            // the one that was stored before
            if (index - barCount + 1 > Math.max(0, series.getBeginIndex()) && lock.tryLock()) {
                try {
                    if (store(stored, series)) {
                        int slot = barCount + index % barCount;
                        return last ? sumsWith(positive, negative, slot, flowAt(index))
                                : sumsWith(positive, negative, slot,
                                        new DoubleMoneyFlow(positive[slot], negative[slot]));
                    }
                } finally {
                    lock.unlock();
                }
            }
            double[] positiveOnce = new double[2 * barCount];
            double[] negativeOnce = new double[2 * barCount];
            load(positiveOnce, negativeOnce, index);
            int slot = barCount + index % barCount;
            return sumsWith(positiveOnce, negativeOnce, slot,
                    new DoubleMoneyFlow(positiveOnce[slot], negativeOnce[slot]));
        }

        /**
         * Makes the trees hold the window that ends at {@code index}.
         *
         * @return {@code false} if the series does not report its changes
         */
        private boolean store(int index, BarSeries series) {
            BarSeries.BarSeriesChangeSnapshot changes = series.getBarSeriesChangeSnapshot(storedRevision);
            if (changes.revision() < 0) {
                return false;
            }
            int previousIndex = storedIndex;
            boolean valid = previousIndex >= 0
                    && (changes.earliestChangedIndex() < 0 || changes.earliestChangedIndex() > previousIndex);
            // Nothing is stored until all reads below have succeeded
            storedIndex = -1;
            if (positive == null) {
                positive = new double[2 * barCount];
                negative = new double[2 * barCount];
            }
            if (valid && index == previousIndex + 1) {
                DoubleMoneyFlow flow = flowAt(index);
                int node = barCount + index % barCount;
                positive[node] = flow.positive();
                negative[node] = flow.negative();
                for (node >>= 1; node > 0; node >>= 1) {
                    positive[node] = positive[2 * node] + positive[2 * node + 1];
                    negative[node] = negative[2 * node] + negative[2 * node + 1];
                }
            } else if (!valid || index != previousIndex) {
                load(positive, negative, index);
            }
            if (!isResultTransient()) {
                storedIndex = index;
                storedRevision = changes.revision();
            }
            return true;
        }

        private void load(double[] positiveTree, double[] negativeTree, int index) {
            for (int age = Math.min(barCount - 1, index); age >= 0; age--) {
                int i = index - age;
                DoubleMoneyFlow flow = flowAt(i);
                positiveTree[barCount + i % barCount] = flow.positive();
                negativeTree[barCount + i % barCount] = flow.negative();
            }
            for (int node = barCount - 1; node > 0; node--) {
                positiveTree[node] = positiveTree[2 * node] + positiveTree[2 * node + 1];
                negativeTree[node] = negativeTree[2 * node] + negativeTree[2 * node + 1];
            }
        }

        private DoubleMoneyFlow flowAt(int index) {
            Num current = typicalPrice.getValue(index);
            Num previous = previousTypicalPrice.getValue(index);
            double raw = current.multipliedBy(volume.getValue(index)).doubleValue();
            return new DoubleMoneyFlow(current.isGreaterThan(previous) ? raw : 0,
                    current.isLessThan(previous) ? raw : 0);
        }
    }

    /** The sums of both trees with {@code leaf} at {@code slot}. */
    private static DoubleMoneyFlow sumsWith(double[] positive, double[] negative, int slot, DoubleMoneyFlow leaf) {
        double positiveSum = leaf.positive();
        double negativeSum = leaf.negative();
        for (int node = slot; node > 1; node >>= 1) {
            positiveSum += positive[node ^ 1];
            negativeSum += negative[node ^ 1];
        }
        if (Double.isFinite(positiveSum) && Double.isFinite(negativeSum)) {
            return new DoubleMoneyFlow(positiveSum, negativeSum);
        }
        // The index needs only the ratio of the sums. Scaled like this, fewer than
        // 2^31 finite flows cannot overflow.
        double scale = 0x1p-32;
        positiveSum = leaf.positive() * scale;
        negativeSum = leaf.negative() * scale;
        for (int node = positive.length / 2; node < positive.length; node++) {
            if (node != slot) {
                positiveSum += positive[node] * scale;
                negativeSum += negative[node] * scale;
            }
        }
        if (Double.isInfinite(positiveSum) || Double.isInfinite(negativeSum)) {
            // A single flow is beyond the range
            return new DoubleMoneyFlow(Double.NaN, Double.NaN);
        }
        return new DoubleMoneyFlow(positiveSum, negativeSum);
    }
}
