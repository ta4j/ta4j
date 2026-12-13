/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.cycles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntToDoubleFunction;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockIndicator;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class SuperSmootherIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    private BarSeries series;

    public SuperSmootherIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    /**
     * A trend plus a 20-bar and a 7-bar cycle:
     * {@code 100 + 0.5*i + 5*sin(2*pi*i/20) + 2*sin(2*pi*i/7)}.
     */
    static double cyclePrice(int i) {
        return 100 + 0.5 * i + 5 * Math.sin(2 * Math.PI * i / 20) + 2 * Math.sin(2 * Math.PI * i / 7);
    }

    static BarSeries seriesOf(NumFactory numFactory, int barCount) {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        for (int i = 0; i < barCount; i++) {
            addBar(series, cyclePrice(i));
        }
        return series;
    }

    static void addBar(BarSeries series, double close) {
        series.barBuilder().openPrice(close).closePrice(close).highPrice(close).lowPrice(close).add();
    }

    /**
     * A source on its own {@code factory} series, independent of the test's
     * parameter.
     */
    static Indicator<Num> sourceOf(NumFactory factory, int barCount, IntToDoubleFunction value) {
        BarSeries sourceSeries = new MockBarSeriesBuilder().withNumFactory(factory).build();
        List<Num> values = new ArrayList<>();
        for (int i = 0; i < barCount; i++) {
            addBar(sourceSeries, 1);
            values.add(factory.numOf(value.applyAsDouble(i)));
        }
        return new MockIndicator(sourceSeries, values);
    }

    static NumFactory strictDecimalFactory() {
        return DecimalNumFactory.getInstance(new MathContext(17, RoundingMode.UNNECESSARY));
    }

    @BeforeEach
    public void setUp() {
        series = seriesOf(numFactory, 120);
    }

    @Override
    protected List<IndicatorSerializationFixture<?>> serializationFixtures() {
        BarSeries fixtureSeries = seriesOf(numFactory, 40);
        return List.of(serializationFixture(fixtureSeries, new SuperSmootherIndicator(fixtureSeries, 10)));
    }

    @Test
    public void matchesIndependentReferenceImplementation() {
        // Expected values come from a separate Python translation of Ehlers'
        // published EasyLanguage code (Code Listing 1), using exact sqrt(2) and pi.
        SuperSmootherIndicator smoother = new SuperSmootherIndicator(series, 10);

        assertNumEquals(107.474007, smoother.getValue(10));
        assertNumEquals(106.761911, smoother.getValue(11));
        assertNumEquals(105.807946, smoother.getValue(20));
        assertNumEquals(111.817919, smoother.getValue(35));
        assertNumEquals(125.422401, smoother.getValue(59));
        assertNumEquals(153.851848, smoother.getValue(119));
    }

    @Test
    public void warmUpBoundaryFollowsUnstableBarCount() {
        SuperSmootherIndicator smoother = new SuperSmootherIndicator(series, 10);

        assertEquals(10, smoother.getCountOfUnstableBars());
        assertTrue(smoother.getValue(9).isNaN());
        assertFalse(smoother.getValue(10).isNaN());
    }

    @Test
    public void unstableBarCountIncludesSourceWarmUp() {
        Indicator<Num> source = new MockIndicator(series, 5, closes(series));

        assertEquals(15, new SuperSmootherIndicator(source, 10).getCountOfUnstableBars());
    }

    @Test
    public void constantSourceIsReturnedUnchanged() {
        BarSeries flat = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        for (int i = 0; i < 40; i++) {
            addBar(flat, 50);
        }
        SuperSmootherIndicator smoother = new SuperSmootherIndicator(flat, 10);

        for (int i = smoother.getCountOfUnstableBars(); i < 40; i++) {
            assertNumEquals(50.0, smoother.getValue(i));
        }
    }

    @Test
    public void smoothsAwayShortCyclesButKeepsTheTrend() {
        BarSeries shortCycles = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        for (int i = 0; i < 120; i++) {
            // A 4-bar zigzag around a rising line.
            addBar(shortCycles, 100 + 0.2 * i + (i % 2 == 0 ? 3 : -3));
        }
        SuperSmootherIndicator smoother = new SuperSmootherIndicator(shortCycles, 10);

        for (int i = 60; i < 120; i++) {
            double trend = 100 + 0.2 * i;
            assertEquals(trend, smoother.getValue(i).doubleValue(), 0.5);
        }
    }

    @Test
    public void recoversAfterNonFiniteSourceValue() {
        List<Num> values = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            values.add(i == 20 ? NaN.NaN : numFactory.numOf(50));
        }
        SuperSmootherIndicator smoother = new SuperSmootherIndicator(new MockIndicator(series, values), 10);

        assertNumEquals(50.0, smoother.getValue(19));
        assertTrue(smoother.getValue(20).isNaN());
        assertNumEquals(50.0, smoother.getValue(21));
        assertNumEquals(50.0, smoother.getValue(39));
    }

    @Test
    public void arithmeticFailureYieldsNaNAndRecovers() {
        // The impulse needs rounding that RoundingMode.UNNECESSARY refuses.
        NumFactory strict = strictDecimalFactory();
        SuperSmootherIndicator impulse = new SuperSmootherIndicator(sourceOf(strict, 30, i -> i == 10 ? 99 : 0), 10);
        SuperSmootherIndicator control = new SuperSmootherIndicator(sourceOf(strict, 30, i -> 0), 10);

        assertTrue(impulse.getValue(9).isNaN());
        assertTrue(impulse.getValue(10).isNaN());
        for (int i = 11; i < 30; i++) {
            assertTrue(impulse.getValue(i).isZero(), "index " + i);
        }
        assertTrue(control.getValue(10).isZero());
    }

    @Test
    public void extremeFiniteInputDoesNotOverflow() {
        SuperSmootherIndicator smoother = new SuperSmootherIndicator(
                sourceOf(DoubleNumFactory.getInstance(), 30, i -> Double.MAX_VALUE), 10);

        for (int i = smoother.getCountOfUnstableBars(); i < 30; i++) {
            assertEquals(Double.MAX_VALUE, smoother.getValue(i).doubleValue(), 0d, "index " + i);
        }
    }

    @Test
    public void warmUpBoundaryDoesNotWrapForExtremePeriods() {
        // One source unstable bar plus Integer.MAX_VALUE would wrap to
        // Integer.MIN_VALUE in int arithmetic and publish warm-up values.
        SuperSmootherIndicator smoother = new SuperSmootherIndicator(new MockIndicator(series, 1, closes(series)),
                Integer.MAX_VALUE);

        assertEquals(Integer.MAX_VALUE, smoother.getCountOfUnstableBars());
        for (int i = 0; i <= series.getEndIndex(); i++) {
            assertTrue(smoother.getValue(i).isNaN(), "index " + i);
        }
    }

    @Test
    public void boundedSeriesContinuesTheUnboundedChain() {
        SuperSmootherIndicator full = new SuperSmootherIndicator(series, 10);
        BarSeries bounded = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        bounded.setMaximumBarCount(30);
        SuperSmootherIndicator moving = new SuperSmootherIndicator(bounded, 10);

        for (int i = 0; i < 120; i++) {
            addBar(bounded, cyclePrice(i));
            int end = bounded.getEndIndex();
            // Read every bar, as a live strategy does.
            Num value = moving.getValue(end);
            if (end >= full.getCountOfUnstableBars()) {
                assertNumEquals(full.getValue(end), value);
            } else {
                assertTrue(value.isNaN());
            }
        }
        assertTrue(bounded.getBeginIndex() > 0);
    }

    @Test
    public void usesClosePriceByDefault() {
        SuperSmootherIndicator fromSeries = new SuperSmootherIndicator(series, 10);
        SuperSmootherIndicator fromClose = new SuperSmootherIndicator(new ClosePriceIndicator(series), 10);

        for (int i = 10; i < 120; i++) {
            assertNumEquals(fromClose.getValue(i), fromSeries.getValue(i));
        }
        assertEquals(10, fromSeries.getPeriod());
        assertEquals("SuperSmootherIndicator period: 10", fromSeries.toString());
    }

    @Test
    public void rejectsInvalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> new SuperSmootherIndicator(series, 1));
        assertThrows(NullPointerException.class, () -> new SuperSmootherIndicator((BarSeries) null, 10));
        assertThrows(NullPointerException.class, () -> new SuperSmootherIndicator((Indicator<Num>) null, 10));
    }

    private static List<Num> closes(BarSeries series) {
        List<Num> closes = new ArrayList<>();
        for (int i = series.getBeginIndex(); i <= series.getEndIndex(); i++) {
            closes.add(series.getBar(i).getClosePrice());
        }
        return closes;
    }
}
