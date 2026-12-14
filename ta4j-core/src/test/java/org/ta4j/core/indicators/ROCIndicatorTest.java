/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.ta4j.core.TestUtils.assertNumEquals;
import static org.ta4j.core.num.NaN.NaN;

import java.math.MathContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class ROCIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    private final double[] closePriceValues = new double[] { 11045.27, 11167.32, 11008.61, 11151.83, 10926.77, 10868.12,
            10520.32, 10380.43, 10785.14, 10748.26, 10896.91, 10782.95, 10620.16, 10625.83, 10510.95, 10444.37,
            10068.01, 10193.39, 10066.57, 10043.75 };

    private ClosePriceIndicator closePrice;

    public ROCIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @BeforeEach
    public void setUp() {
        closePrice = new ClosePriceIndicator(
                new MockBarSeriesBuilder().withNumFactory(numFactory).withData(closePriceValues).build());
    }

    @Test
    public void getValueWhenBarCountIs12() {
        var roc = new ROCIndicator(closePrice, 12);
        assertEquals(12, roc.getCountOfUnstableBars());

        // Incomplete time frame
        assertNumEquals(0, roc.getValue(0));
        assertNumEquals(1.105, roc.getValue(1));
        assertNumEquals(-0.3319, roc.getValue(2));
        assertNumEquals(0.9648, roc.getValue(3));

        // Complete time frame
        double[] results13to20 = { -3.8488, -4.8489, -4.5206, -6.3439, -7.8592, -6.2083, -4.3131, -3.2434 };
        for (int i = 0; i < results13to20.length; i++) {
            assertNumEquals(results13to20[i], roc.getValue(i + 12));
        }
    }

    @Test
    public void rejectsNegativeBarCount() {
        assertThrows(IllegalArgumentException.class, () -> new ROCIndicator(closePrice, -1));
        assertThrows(IllegalArgumentException.class, () -> new ROCIndicator(closePrice, -12));
        assertThrows(IllegalArgumentException.class, () -> new ROCIndicator(closePrice, Integer.MIN_VALUE));
    }

    @Test
    public void zeroBarCountComparesValueWithItself() {
        var roc = new ROCIndicator(closePrice, 0);
        assertEquals(0, roc.getCountOfUnstableBars());
        for (int i = 0; i < closePriceValues.length; i++) {
            assertNumEquals(0, roc.getValue(i));
        }
    }

    @Test
    public void oneBarLookback() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100, 110).build();
        var roc = new ROCIndicator(new ClosePriceIndicator(series), 1);
        assertNumEquals(0, roc.getValue(0));
        assertNumEquals(10, roc.getValue(1));
    }

    @Test
    public void nonTerminatingQuotientReturnsNaNAndRecovers() {
        var series = new MockBarSeriesBuilder().withNumFactory(DecimalNumFactory.getInstance(MathContext.UNLIMITED))
                .withData(3, 4, 6)
                .build();
        var roc = new ROCIndicator(new ClosePriceIndicator(series), 1);

        // (4 - 3) / 3 has no exact decimal expansion
        assertSame(NaN, roc.getValue(1));
        assertNumEquals(50, roc.getValue(2));
    }

    @Test
    public void overflowingChangeReturnsNaN() {
        var series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(1e308, -1e308, -5e307)
                .build();
        var roc = new ROCIndicator(new ClosePriceIndicator(series), 1);

        // -1e308 - 1e308 overflows to negative infinity
        assertSame(NaN, roc.getValue(1));
        // (-5e307 - -1e308) / -1e308 is still representable
        assertNumEquals(-50, roc.getValue(2));
    }

    @Test
    public void zeroPastValueReturnsNaN() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(0, 5).build();
        var roc = new ROCIndicator(new ClosePriceIndicator(series), 1);
        assertSame(NaN, roc.getValue(1));
    }

    @Test
    public void neverReadsFutureValues() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(closePriceValues).build();
        var source = new PastOnlyIndicator(new ClosePriceIndicator(series));
        for (int barCount : new int[] { 0, 1, 3, 12, 25 }) {
            var roc = new ROCIndicator(source, barCount);
            for (int i = series.getBeginIndex(); i <= series.getEndIndex(); i++) {
                source.evaluatedIndex = i;
                roc.getValue(i);
            }
        }
    }

    /**
     * Delegates to another indicator and fails if a value later than the bar
     * currently being evaluated is requested.
     */
    private static final class PastOnlyIndicator extends AbstractIndicator<Num> {

        private int evaluatedIndex;

        private final Indicator<Num> delegate;

        private PastOnlyIndicator(Indicator<Num> delegate) {
            super(delegate.getBarSeries());
            this.delegate = delegate;
        }

        @Override
        public Num getValue(int index) {
            if (index > evaluatedIndex) {
                fail("Read index " + index + " while evaluating index " + evaluatedIndex);
            }
            return delegate.getValue(index);
        }

        @Override
        public int getCountOfUnstableBars() {
            return 0;
        }
    }
}
