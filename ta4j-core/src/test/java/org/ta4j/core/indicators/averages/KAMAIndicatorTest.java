/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.averages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.FixedIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * The Class KAMAIndicatorTest.
 *
 * @see <a
 *      href="http://stockcharts.com/school/data/media/chart_school/technical_indicators_and_overlays/kaufman_s_adaptive_moving_average/cs-kama.xls>
 *      http://stockcharts.com/school/data/media/chart_school/technical_indicators_and_overlays/kaufman_s_adaptive_moving_average/cs-kama.xls</a>
 */
public class KAMAIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    private BarSeries data;

    public KAMAIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @BeforeEach
    public void setUp() {

        data = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(110.46, 109.80, 110.17, 109.82, 110.15, 109.31, 109.05, 107.94, 107.76, 109.24, 109.40,
                        108.50, 107.96, 108.55, 108.85, 110.44, 109.89, 110.70, 110.79, 110.22, 110.00, 109.27, 106.69,
                        107.07, 107.92, 107.95, 107.70, 107.97, 106.09, 106.03, 107.65, 109.54, 110.26, 110.38, 111.94,
                        113.59, 113.98, 113.91, 112.62, 112.20, 111.10, 110.18, 111.13, 111.55, 112.08, 111.95, 111.60,
                        111.39, 112.25)
                .build();
    }

    @Test
    public void kama() {
        var closePrice = new ClosePriceIndicator(data);
        var kama = new KAMAIndicator(closePrice, 10, 2, 30);

        assertNumEquals(109.2400, kama.getValue(9));
        assertNumEquals(109.2449, kama.getValue(10));
        assertNumEquals(109.2165, kama.getValue(11));
        assertNumEquals(109.1173, kama.getValue(12));
        assertNumEquals(109.0981, kama.getValue(13));
        assertNumEquals(109.0894, kama.getValue(14));
        assertNumEquals(109.1240, kama.getValue(15));
        assertNumEquals(109.1376, kama.getValue(16));
        assertNumEquals(109.2769, kama.getValue(17));
        assertNumEquals(109.4365, kama.getValue(18));
        assertNumEquals(109.4569, kama.getValue(19));
        assertNumEquals(109.4651, kama.getValue(20));
        assertNumEquals(109.4612, kama.getValue(21));
        assertNumEquals(109.3904, kama.getValue(22));
        assertNumEquals(109.3165, kama.getValue(23));
        assertNumEquals(109.2924, kama.getValue(24));
        assertNumEquals(109.1836, kama.getValue(25));
        assertNumEquals(109.0778, kama.getValue(26));
        assertNumEquals(108.9498, kama.getValue(27));
        assertNumEquals(108.4230, kama.getValue(28));
        assertNumEquals(108.0157, kama.getValue(29));
        assertNumEquals(107.9967, kama.getValue(30));
        assertNumEquals(108.0069, kama.getValue(31));
        assertNumEquals(108.2596, kama.getValue(32));
        assertNumEquals(108.4818, kama.getValue(33));
        assertNumEquals(108.9119, kama.getValue(34));
        assertNumEquals(109.6734, kama.getValue(35));
        assertNumEquals(110.4947, kama.getValue(36));
        assertNumEquals(111.1077, kama.getValue(37));
        assertNumEquals(111.4622, kama.getValue(38));
        assertNumEquals(111.6092, kama.getValue(39));
        assertNumEquals(111.5663, kama.getValue(40));
        assertNumEquals(111.5491, kama.getValue(41));
        assertNumEquals(111.5425, kama.getValue(42));
        assertNumEquals(111.5426, kama.getValue(43));
        assertNumEquals(111.5457, kama.getValue(44));
        assertNumEquals(111.5658, kama.getValue(45));
        assertNumEquals(111.5688, kama.getValue(46));
        assertNumEquals(111.5522, kama.getValue(47));
        assertNumEquals(111.5595, kama.getValue(48));
    }

    @Test
    public void flatWindowDoesNotTurnLaterValuesIntoNaN() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 11, 12, 12, 12, 13).build();
        var kama = new KAMAIndicator(new ClosePriceIndicator(series), 2, 2, 30);

        assertNumEquals(11.6914, kama.getValue(3));
        // the closes of bars 2 to 4 are equal
        assertNumEquals(11.8285, kama.getValue(4));
        assertNumEquals(12.3492, kama.getValue(5));
    }

    @Test
    public void getValueOnDeepIndicesShouldNotCauseStackOverflow() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withDefaultData().build();
        series.setMaximumBarCount(5000);
        assertEquals(5000, series.getBarCount());

        var kama = new KAMAIndicator(new ClosePriceIndicator(series), 10, 2, 30);
        try {
            assertNumEquals("2999.75", kama.getValue(3000));
        } catch (Throwable t) {
            fail(t.getMessage());
        }
    }

    @Test
    public void leadingNaNsDoNotStickForever() {
        var close = new ClosePriceIndicator(data);
        var expected = new KAMAIndicator(close, 10, 2, 30);
        for (int gap : new int[] { 1, 15 }) {
            var values = new ArrayList<Num>(Collections.nCopies(gap, NaN.NaN));
            for (int i = 0; i + gap <= data.getEndIndex(); i++) {
                values.add(close.getValue(i));
            }
            var kama = new KAMAIndicator(new FixedIndicator<>(data, values.toArray(Num[]::new)), 10, 2, 30);

            assertTrue(Num.isNaNOrNull(kama.getValue(gap + 9)));
            for (int i = gap + 10; i <= data.getEndIndex(); i++) {
                assertNumEquals(expected.getValue(i - gap), kama.getValue(i));
            }
        }
    }

    @Test
    public void restartsAfterANaNGap() {
        var close = new ClosePriceIndicator(data);
        var values = new Num[data.getBarCount()];
        for (int i = 0; i < values.length; i++) {
            values[i] = i == 20 ? NaN.NaN : close.getValue(i);
        }
        var kama = new KAMAIndicator(new FixedIndicator<>(data, values), 10, 2, 30);
        var restarted = new KAMAIndicator(new FixedIndicator<>(data, Arrays.copyOfRange(values, 21, values.length)), 10,
                2, 30);

        assertTrue(Num.isNaNOrNull(kama.getValue(30)));
        for (int i = 31; i < values.length; i++) {
            assertNumEquals(restarted.getValue(i - 21), kama.getValue(i));
        }
    }

    @Test
    public void restartsAfterANaNGapOnABoundedSeries() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        series.setMaximumBarCount(11);
        var kama = new KAMAIndicator(new ClosePriceIndicator(series), 10, 2, 30);
        for (int i = 0; i < 40; i++) {
            series.barBuilder().closePrice(i == 20 ? NaN.NaN : numFactory.numOf(i + 1)).add();
            kama.getValue(i);
        }

        assertTrue(Num.isValid(kama.getValue(39)));
    }
}
