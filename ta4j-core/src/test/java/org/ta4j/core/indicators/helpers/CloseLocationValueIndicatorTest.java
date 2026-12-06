/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBar;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class CloseLocationValueIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    private BarSeries series;

    public CloseLocationValueIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @BeforeEach
    public void setUp() {
        series = new MockBarSeriesBuilder().build();
        series.barBuilder().openPrice(10).closePrice(18).highPrice(20).lowPrice(10).add();
        series.barBuilder().openPrice(17).closePrice(20).highPrice(21).lowPrice(17).add();
        series.barBuilder().openPrice(15).closePrice(15).highPrice(16).lowPrice(14).add();
        series.barBuilder().openPrice(15).closePrice(11).highPrice(15).lowPrice(8).add();
        series.barBuilder().openPrice(11).closePrice(12).highPrice(12).lowPrice(10).add();
        series.barBuilder().openPrice(10).closePrice(10).highPrice(10).lowPrice(10).add();
        series.barBuilder().openPrice(11).closePrice(12).highPrice(12).lowPrice(10).add();
        series.barBuilder().openPrice(120).closePrice(120).highPrice(140).lowPrice(100).add();
    }

    @Test
    public void getValue() {
        CloseLocationValueIndicator clv = new CloseLocationValueIndicator(series);
        assertNumEquals(0.6, clv.getValue(0));
        assertNumEquals(0.5, clv.getValue(1));
        assertNumEquals(0, clv.getValue(2));
        assertNumEquals(-1d / 7, clv.getValue(3));
        assertNumEquals(1, clv.getValue(4));
    }

    @Test
    public void returnZeroIfHighEqualsLow() {
        CloseLocationValueIndicator clv = new CloseLocationValueIndicator(series);
        assertNumEquals(0, clv.getValue(5));
        assertNumEquals(1, clv.getValue(6));
        assertNumEquals(0, clv.getValue(7));
    }

    @Test
    public void returnsNaNWhenHighIsUndefined() {
        series.barBuilder().openPrice(10).closePrice(10).highPrice(NaN.NaN).lowPrice(10).add();
        CloseLocationValueIndicator clv = new CloseLocationValueIndicator(series);

        assertNumEquals(NaN.NaN, clv.getValue(8));
    }

    @Test
    public void returnsNaNWhenCloseIsUndefinedOnBarWithoutRange() {
        series.barBuilder().openPrice(10).closePrice(NaN.NaN).highPrice(10).lowPrice(10).add();
        CloseLocationValueIndicator clv = new CloseLocationValueIndicator(series);

        assertNumEquals(NaN.NaN, clv.getValue(8));
    }

    @Test
    public void returnsNaNForRawDoubleNaNOrInfinitePrices() {
        final NumFactory doubles = DoubleNumFactory.getInstance();
        for (double raw : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY }) {
            for (RawPriceBar.Field field : RawPriceBar.Field.values()) {
                final BarSeries rawSeries = new MockBarSeriesBuilder().withNumFactory(doubles).build();
                rawSeries.addBar(new RawPriceBar(doubles.numOf(10), doubles.numOf(raw), field, doubles.zero()));
                final CloseLocationValueIndicator clv = new CloseLocationValueIndicator(rawSeries);

                assertSame(NaN.NaN, clv.getValue(0), field + " = " + raw);
            }
            final BarSeries rangedSeries = new MockBarSeriesBuilder().withNumFactory(doubles).build();
            rangedSeries.addBar(new RawPriceBar(doubles.numOf(8), doubles.numOf(12), doubles.numOf(10),
                    doubles.numOf(raw), RawPriceBar.Field.CLOSE, doubles.zero()));

            assertSame(NaN.NaN, new CloseLocationValueIndicator(rangedSeries).getValue(0), "ranged CLOSE = " + raw);
        }
        final BarSeries overflowSeries = new MockBarSeriesBuilder().withNumFactory(doubles).build();
        overflowSeries.addBar(new RawPriceBar(doubles.numOf(0), doubles.numOf(1), doubles.numOf(0.5),
                doubles.numOf(Double.MAX_VALUE), RawPriceBar.Field.CLOSE, doubles.zero()));

        assertSame(NaN.NaN, new CloseLocationValueIndicator(overflowSeries).getValue(0), "overflowing quotient");

        final BarSeries finiteSeries = new MockBarSeriesBuilder().withNumFactory(doubles).build();
        finiteSeries
                .addBar(new RawPriceBar(doubles.numOf(10), doubles.numOf(10), RawPriceBar.Field.CLOSE, doubles.zero()));

        assertNumEquals(0, new CloseLocationValueIndicator(finiteSeries).getValue(0));
    }

    @Test
    public void returnsNaNWhenTheQuotientIsNotRepresentableWithUnlimitedPrecision() {
        final BarSeries unlimited = new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(MathContext.UNLIMITED))
                .build();
        unlimited.barBuilder().openPrice(2).lowPrice(1).highPrice(4).closePrice(3).volume(100).add();
        unlimited.barBuilder().openPrice(2).lowPrice(1).highPrice(5).closePrice(4).volume(100).add();
        unlimited.barBuilder().openPrice(2).lowPrice(1).highPrice(4).closePrice(4).volume(100).add();
        unlimited.barBuilder().openPrice(3).lowPrice(3).highPrice(3).closePrice(3).volume(100).add();
        final CloseLocationValueIndicator clv = new CloseLocationValueIndicator(unlimited);

        assertSame(NaN.NaN, clv.getValue(0));
        assertThat(clv.getValue(1).bigDecimalValue()).isEqualByComparingTo("0.5");
        assertThat(clv.getValue(2).bigDecimalValue()).isEqualByComparingTo("1");
        assertNumEquals(0, clv.getValue(3));
    }

    @Test
    public void returnsNaNWhenTheRangeIsNotRepresentableWithoutRounding() {
        final BarSeries strict = new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(new MathContext(1, RoundingMode.UNNECESSARY)))
                .build();
        strict.barBuilder().openPrice(1).lowPrice(1).highPrice(1000).closePrice(1000).volume(1).add();
        strict.barBuilder().openPrice(1).lowPrice(1).highPrice(2).closePrice(2).volume(1).add();
        strict.barBuilder().openPrice(1).lowPrice(1).highPrice(1).closePrice(1).volume(1).add();
        final CloseLocationValueIndicator clv = new CloseLocationValueIndicator(strict);

        assertSame(NaN.NaN, clv.getValue(0)); // 1000 - 1 = 999 needs rounding
        assertThat(clv.getValue(1).bigDecimalValue()).isEqualByComparingTo("1");
        assertNumEquals(0, clv.getValue(2));
    }

    /**
     * An immutable bar that reports one raw primitive-backed price, which
     * {@code BaseBar} itself would reject.
     */
    private static final class RawPriceBar extends BaseBar {

        private static final long serialVersionUID = 1L;

        private enum Field {
            HIGH, LOW, CLOSE
        }

        private final Num rawPrice;
        private final Field field;

        /** A flat bar: {@code high == low == close == price}. */
        private RawPriceBar(final Num price, final Num rawPrice, final Field field, final Num zero) {
            this(price, price, price, rawPrice, field, zero);
        }

        private RawPriceBar(final Num low, final Num high, final Num close, final Num rawPrice, final Field field,
                final Num zero) {
            super(Duration.ofDays(1), Instant.EPOCH, Instant.EPOCH.plus(Duration.ofDays(1)), close, high, low, close,
                    close.getNumFactory().numOf(100), zero, 0);
            this.rawPrice = rawPrice;
            this.field = field;
        }

        @Override
        public Num getHighPrice() {
            return field == Field.HIGH ? rawPrice : super.getHighPrice();
        }

        @Override
        public Num getLowPrice() {
            return field == Field.LOW ? rawPrice : super.getLowPrice();
        }

        @Override
        public Num getClosePrice() {
            return field == Field.CLOSE ? rawPrice : super.getClosePrice();
        }
    }
}
