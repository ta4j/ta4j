/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import static org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport.serializationSeries;
import static org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport.stableIndexes;

import java.util.List;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.MedianPriceIndicator;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class FisherIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    protected BarSeries series;

    public FisherIndicatorTest(NumFactory numFactory) {
        super(null, numFactory);
    }

    @BeforeEach
    public void setUp() {

        series = new MockBarSeriesBuilder().withNumFactory(numFactory).withName("NaN test").build();
        var now = Instant.now();
        int i = 20;
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(44.98)
                .closePrice(45.05)
                .highPrice(45.17)
                .lowPrice(44.96)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.05)
                .closePrice(45.10)
                .highPrice(45.15)
                .lowPrice(44.99)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.11)
                .closePrice(45.19)
                .highPrice(45.32)
                .lowPrice(45.11)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.19)
                .closePrice(45.14)
                .highPrice(45.25)
                .lowPrice(45.04)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.12)
                .closePrice(45.15)
                .highPrice(45.20)
                .lowPrice(45.10)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.15)
                .closePrice(45.14)
                .highPrice(45.20)
                .lowPrice(45.10)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.13)
                .closePrice(45.10)
                .highPrice(45.16)
                .lowPrice(45.07)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.12)
                .closePrice(45.15)
                .highPrice(45.22)
                .lowPrice(45.10)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.15)
                .closePrice(45.22)
                .highPrice(45.27)
                .lowPrice(45.14)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.24)
                .closePrice(45.43)
                .highPrice(45.45)
                .lowPrice(45.20)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.43)
                .closePrice(45.44)
                .highPrice(45.50)
                .lowPrice(45.39)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.43)
                .closePrice(45.55)
                .highPrice(45.60)
                .lowPrice(45.35)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.58)
                .closePrice(45.55)
                .highPrice(45.61)
                .lowPrice(45.39)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.45)
                .closePrice(45.01)
                .highPrice(45.55)
                .lowPrice(44.80)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(45.03)
                .closePrice(44.23)
                .highPrice(45.04)
                .lowPrice(44.17)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(44.23)
                .closePrice(43.95)
                .highPrice(44.29)
                .lowPrice(43.81)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(43.91)
                .closePrice(43.08)
                .highPrice(43.99)
                .lowPrice(43.08)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(43.07)
                .closePrice(43.55)
                .highPrice(43.65)
                .lowPrice(43.06)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i--))
                .openPrice(43.56)
                .closePrice(43.95)
                .highPrice(43.99)
                .lowPrice(43.53)
                .add();
        series.barBuilder()
                .endTime(now.minusSeconds(i))
                .openPrice(43.93)
                .closePrice(44.47)
                .highPrice(44.58)
                .lowPrice(43.93)
                .add();
    }

    @Test
    public void fisher() {
        var fisher = new FisherIndicator(series);

        assertNumEquals(0.6448642008177138, fisher.getValue(10));
        assertNumEquals(0.8361770425706673, fisher.getValue(11));
        assertNumEquals(0.9936697984965788, fisher.getValue(12));
        assertNumEquals(0.8324807235379169, fisher.getValue(13));
        assertNumEquals(0.5026313552592737, fisher.getValue(14));
        assertNumEquals(0.06492516204615063, fisher.getValue(15));
    }

    @Test
    public void flatPricesAreNaNWithoutThrowing() {
        BarSeries flat = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        Instant now = Instant.now();
        for (int i = 12; i > 0; i--) {
            flat.barBuilder().endTime(now.minusSeconds(i)).openPrice(5).closePrice(5).highPrice(5).lowPrice(5).add();
        }
        var fisher = new FisherIndicator(flat);

        for (int i = 1; i <= flat.getEndIndex(); i++) {
            assertTrue(fisher.getValue(i).isNaN());
        }
    }

    @Test
    public void recoversAfterFlatWindow() {
        for (boolean isPriceIndicator : new boolean[] { false, true }) {
            for (boolean initiallyValid : new boolean[] { false, true }) {
                BarSeries prices = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
                int[] values = initiallyValid ? new int[] { 4, 5, 5, 6, 7 } : new int[] { 5, 5, 6, 7 };
                for (int value : values) {
                    prices.barBuilder().openPrice(value).highPrice(value).lowPrice(value).closePrice(value).add();
                }
                int flatIndex = initiallyValid ? 2 : 1;
                FisherIndicator sequential = new FisherIndicator(new ClosePriceIndicator(prices), 2, isPriceIndicator);
                for (int i = 0; i < flatIndex; i++) {
                    assertTrue(Num.isFinite(sequential.getValue(i)));
                }
                assertTrue(sequential.getValue(flatIndex).isNaN());
                assertNumEquals(0.342828254415394, sequential.getValue(flatIndex + 1));
                assertNumEquals(0.791373872129106, sequential.getValue(flatIndex + 2));

                FisherIndicator direct = new FisherIndicator(new ClosePriceIndicator(prices), 2, isPriceIndicator);
                assertNumEquals(0.791373872129106, direct.getValue(flatIndex + 2));
                assertTrue(direct.getValue(flatIndex).isNaN());
            }
        }
    }

    @Override
    protected List<IndicatorSerializationFixture<?>> serializationFixtures() {
        BarSeries series = serializationSeries(numFactory);
        MedianPriceIndicator median = new MedianPriceIndicator(series);

        return List.of(serializationFixture(series, new FisherIndicator(median, 8, 0.33, 0.67, 0.5, 0.5, 1.0, true),
                stableIndexes(series)));
    }

}
