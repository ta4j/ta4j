/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.cycles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;
import static org.ta4j.core.indicators.cycles.SuperSmootherIndicatorTest.addBar;
import static org.ta4j.core.indicators.cycles.SuperSmootherIndicatorTest.cyclePrice;
import static org.ta4j.core.indicators.cycles.SuperSmootherIndicatorTest.seriesOf;
import static org.ta4j.core.indicators.cycles.SuperSmootherIndicatorTest.sourceOf;
import static org.ta4j.core.indicators.cycles.SuperSmootherIndicatorTest.strictDecimalFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntToDoubleFunction;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockIndicator;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class RoofingFilterIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    private BarSeries series;

    public RoofingFilterIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @BeforeEach
    public void setUp() {
        series = seriesOf(numFactory, 120);
    }

    @Override
    protected List<IndicatorSerializationFixture<?>> serializationFixtures() {
        BarSeries fixtureSeries = seriesOf(numFactory, 80);
        return List.of(serializationFixture(fixtureSeries, new RoofingFilterIndicator(fixtureSeries, 48, 10)));
    }

    @Test
    public void matchesIndependentReferenceImplementation() {
        // Expected values come from a separate Python translation of Ehlers'
        // published EasyLanguage code (Code Listing 2), using exact sqrt(2) and pi.
        RoofingFilterIndicator roofing = new RoofingFilterIndicator(series);

        assertNumEquals(-3.468582, roofing.getValue(58));
        assertNumEquals(-1.672490, roofing.getValue(59));
        assertNumEquals(-0.969077, roofing.getValue(70));
        assertNumEquals(-0.422479, roofing.getValue(90));
        assertNumEquals(-2.442350, roofing.getValue(119));
    }

    @Test
    public void warmUpBoundaryFollowsUnstableBarCount() {
        RoofingFilterIndicator roofing = new RoofingFilterIndicator(series, 48, 10);

        assertEquals(58, roofing.getCountOfUnstableBars());
        assertTrue(roofing.getValue(57).isNaN());
        assertFalse(roofing.getValue(58).isNaN());
    }

    @Test
    public void removesALinearTrendExactly() {
        BarSeries trend = build(80, i -> 10 + 2 * i);
        RoofingFilterIndicator roofing = new RoofingFilterIndicator(trend);

        for (int i = roofing.getCountOfUnstableBars(); i < 80; i++) {
            assertNumEquals(0.0, roofing.getValue(i));
        }
    }

    @Test
    public void passesCyclesInsideTheBandAndDampensCyclesOutsideIt() {
        IntToDoubleFunction inBand = i -> 100 + 0.5 * i + 5 * Math.sin(2 * Math.PI * i / 20);
        IntToDoubleFunction tooLong = i -> 100 + 0.5 * i + 5 * Math.sin(2 * Math.PI * i / 100);
        IntToDoubleFunction tooShort = i -> 100 + 5 * Math.sin(2 * Math.PI * i / 4);

        // A 20-bar cycle of amplitude 5 keeps most of its amplitude...
        double inBandPeak = maxAbsolute(new RoofingFilterIndicator(build(240, inBand)), 120, 240);
        assertTrue(inBandPeak > 4 && inBandPeak < 5, "in-band peak " + inBandPeak);
        // ...while 100-bar and 4-bar cycles of the same amplitude are strongly reduced.
        assertTrue(maxAbsolute(new RoofingFilterIndicator(build(400, tooLong)), 200, 400) < 2);
        assertTrue(maxAbsolute(new RoofingFilterIndicator(build(240, tooShort)), 120, 240) < 1);
    }

    @Test
    public void recoversAfterNonFiniteSourceValue() {
        List<Num> values = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            values.add(i == 80 ? NaN.NaN : numFactory.numOf(50));
        }
        RoofingFilterIndicator roofing = new RoofingFilterIndicator(new MockIndicator(series, values), 48, 10);

        assertNumEquals(0.0, roofing.getValue(79));
        assertTrue(roofing.getValue(80).isNaN());
        assertNumEquals(0.0, roofing.getValue(81));
        assertNumEquals(0.0, roofing.getValue(119));
    }

    @Test
    public void arithmeticFailureYieldsNaNAndRecovers() {
        // The impulse needs rounding that RoundingMode.UNNECESSARY refuses.
        NumFactory strict = strictDecimalFactory();
        RoofingFilterIndicator impulse = new RoofingFilterIndicator(sourceOf(strict, 80, i -> i == 58 ? 99 : 0), 48,
                10);
        RoofingFilterIndicator control = new RoofingFilterIndicator(sourceOf(strict, 80, i -> 0), 48, 10);

        assertTrue(impulse.getValue(57).isNaN());
        assertTrue(impulse.getValue(58).isNaN());
        for (int i = 59; i < 80; i++) {
            assertTrue(impulse.getValue(i).isZero(), "index " + i);
        }
        assertTrue(control.getValue(58).isZero());
    }

    @Test
    public void extremeFiniteInputDoesNotOverflow() {
        RoofingFilterIndicator roofing = new RoofingFilterIndicator(
                sourceOf(DoubleNumFactory.getInstance(), 80, i -> Double.MAX_VALUE), 48, 10);

        // A constant has no cycles, so the high-pass stage removes it entirely.
        for (int i = roofing.getCountOfUnstableBars(); i < 80; i++) {
            assertNumEquals(0.0, roofing.getValue(i));
        }
    }

    @Test
    public void warmUpBoundaryDoesNotWrapForExtremePeriods() {
        // Integer.MAX_VALUE + 10 would wrap negative in int arithmetic and
        // publish a seeded zero at index 0.
        RoofingFilterIndicator roofing = new RoofingFilterIndicator(series, Integer.MAX_VALUE, 10);

        assertEquals(Integer.MAX_VALUE, roofing.getCountOfUnstableBars());
        for (int i = 0; i <= series.getEndIndex(); i++) {
            assertTrue(roofing.getValue(i).isNaN(), "index " + i);
        }
    }

    @Test
    public void boundedSeriesContinuesTheUnboundedChain() {
        RoofingFilterIndicator full = new RoofingFilterIndicator(series);
        BarSeries bounded = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        bounded.setMaximumBarCount(30);
        RoofingFilterIndicator moving = new RoofingFilterIndicator(bounded);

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
    public void exposesPeriods() {
        RoofingFilterIndicator roofing = new RoofingFilterIndicator(series, 40, 8);

        assertEquals(40, roofing.getHighPassPeriod());
        assertEquals(8, roofing.getLowPassPeriod());
        assertEquals("RoofingFilterIndicator highPassPeriod: 40 lowPassPeriod: 8", roofing.toString());
        assertEquals(RoofingFilterIndicator.DEFAULT_HIGH_PASS_PERIOD,
                new RoofingFilterIndicator(series).getHighPassPeriod());
        assertEquals(RoofingFilterIndicator.DEFAULT_LOW_PASS_PERIOD,
                new RoofingFilterIndicator(series).getLowPassPeriod());
    }

    @Test
    public void rejectsInvalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> new RoofingFilterIndicator(series, 2, 2));
        assertThrows(IllegalArgumentException.class, () -> new RoofingFilterIndicator(series, 48, 1));
        assertThrows(IllegalArgumentException.class, () -> new RoofingFilterIndicator(series, 10, 10));
        assertThrows(NullPointerException.class, () -> new RoofingFilterIndicator((BarSeries) null));
        assertThrows(NullPointerException.class, () -> new RoofingFilterIndicator((Indicator<Num>) null, 48, 10));
    }

    private BarSeries build(int barCount, IntToDoubleFunction price) {
        BarSeries built = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        for (int i = 0; i < barCount; i++) {
            addBar(built, price.applyAsDouble(i));
        }
        return built;
    }

    private static double maxAbsolute(Indicator<Num> indicator, int fromIndex, int toIndex) {
        double max = 0;
        for (int i = fromIndex; i < toIndex; i++) {
            max = Math.max(max, Math.abs(indicator.getValue(i).doubleValue()));
        }
        return max;
    }
}
