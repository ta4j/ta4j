/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.helpers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.assertj.core.api.Assertions.assertThat;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.MathContext;
import java.math.RoundingMode;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.TraceTestLogger;
import org.ta4j.core.criteria.ReturnRepresentation;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.averages.EMAIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.helpers.FixedIndicator;

public class LogReturnIndicatorTest extends AbstractIndicatorTest<LogReturnIndicator, Num> {

    public LogReturnIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @Test
    public void startsRecursiveSourceBeforeReturnWarmUpEnds() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        series.setMaximumBarCount(2);
        LogReturnIndicator returns = new LogReturnIndicator(new EMAIndicator(new ClosePriceIndicator(series), 3));
        TraceTestLogger capture = new TraceTestLogger();
        capture.open();
        try {
            for (int index = 0; index < 20; index++) {
                series.barBuilder().closePrice(10).add();
                Num value = returns.getValue(index);
                if (index < 4) {
                    assertTrue(value.isNaN());
                } else {
                    assertNumEquals(0, value);
                }
            }
        } finally {
            capture.close();
        }
    }

    @Test
    public void matchesKnownPrices() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100, 110, 121).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        LogReturnIndicator oneBar = new LogReturnIndicator(close);
        LogReturnIndicator twoBar = new LogReturnIndicator(close, 2);

        assertEquals(ReturnRepresentation.LOG, oneBar.getReturnRepresentation());
        assertSame(close, oneBar.getSourceIndicator());
        assertEquals(1, oneBar.getCountOfUnstableBars());
        assertTrue(oneBar.getValue(0).isNaN());
        assertNumEquals(Math.log(1.1), oneBar.getValue(1));
        assertNumEquals(Math.log(1.1), oneBar.getValue(2));
        assertNumEquals(Math.log(1.21), twoBar.getValue(2));
    }

    @Test
    public void decimalLogReturnsOfWideRatios() {
        NumFactory decimalFactory = DecimalNumFactory.getInstance();
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(decimalFactory).withData(1, 1_000_000, 1).build();
        LogReturnIndicator returns = new LogReturnIndicator(new ClosePriceIndicator(series));

        // ln(10^6), correctly rounded to 16 digits; DecimalNum.log gave
        // 13.15415037038787 before it reduced its argument (#1791)
        assertNumEquals("13.81551055796427", returns.getValue(1));
        assertNumEquals("-13.81551055796427", returns.getValue(2));
    }

    @Test
    public void rejectsInvalidAndNonPositiveInputs() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100, 0, -1, 110).build();
        LogReturnIndicator returns = new LogReturnIndicator(series);

        assertTrue(returns.getValue(1).isNaN());
        assertTrue(returns.getValue(2).isNaN());
        assertTrue(returns.getValue(3).isNaN());
        assertThrows(IllegalArgumentException.class, () -> new LogReturnIndicator(new ClosePriceIndicator(series), 0));
    }

    @Test
    public void extremeRangePriceRatioKeepsFiniteLogReturn() {
        // The extreme range only bites in binary64: DoubleNum loses the ratio to
        // overflow,
        // underflow and subnormal spacing, so the parameterized factory of this class
        // would
        // blur the case the assertions pin.
        NumFactory doubles = DoubleNumFactory.getInstance();
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(doubles).withData(1, 2).build();
        Indicator<Num> up = new FixedIndicator<>(series, doubles.numOf(1e-200), doubles.numOf(1e200));
        LogReturnIndicator upReturns = new LogReturnIndicator(up, 1);
        assertNumEquals(doubles.numOf(921.0340371976183), upReturns.getValue(1), 1e-9);

        Indicator<Num> down = new FixedIndicator<>(series, doubles.numOf(1e200), doubles.numOf(1e-200));
        LogReturnIndicator downReturns = new LogReturnIndicator(down, 1);
        assertNumEquals(doubles.numOf(-921.0340371976183), downReturns.getValue(1), 1e-9);
    }

    @Test
    public void nearUnityPriceRatioKeepsTheReturnBelowTheContextResolution() {
        // Five decimal digits round 99999/99998 to exactly one, so the ratio form
        // answers zero
        // although the difference of the prices carries 1.0000E-5. Only the decimal
        // context
        // rounds the ratio away this way, which is why this regression leaves the
        // parameterized
        // factory of this class unused.
        NumFactory fiveDigits = DecimalNumFactory.getInstance(new MathContext(5, RoundingMode.HALF_UP));
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(fiveDigits).withData(1, 2).build();
        Indicator<Num> up = new FixedIndicator<>(series, fiveDigits.numOf("99998"), fiveDigits.numOf("99999"));
        LogReturnIndicator upReturns = new LogReturnIndicator(up, 1);
        assertThat(upReturns.getValue(1)).isEqualByComparingTo(fiveDigits.numOf("0.00001"));

        Indicator<Num> down = new FixedIndicator<>(series, fiveDigits.numOf("99999"), fiveDigits.numOf("99998"));
        LogReturnIndicator downReturns = new LogReturnIndicator(down, 1);
        assertThat(downReturns.getValue(1)).isEqualByComparingTo(fiveDigits.numOf("-0.00001"));
    }

    @Test
    public void subnormalPriceRatioFallsBackToThePriceLogarithms() {
        // The ratio of 1e-160 and 1e160 underflows to a subnormal whose digits are
        // gone, and
        // the ratio form then answers -736.8272408909739 where the price logarithms
        // answer
        // -736.8272297580946. The collapse needs binary64 subnormals, which is why this
        // regression pins DoubleNum directly.
        NumFactory doubles = DoubleNumFactory.getInstance();
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(doubles).withData(1, 2).build();
        Indicator<Num> collapse = new FixedIndicator<>(series, doubles.numOf(1e160), doubles.numOf(1e-160));
        LogReturnIndicator collapseReturns = new LogReturnIndicator(collapse, 1);
        assertNumEquals(doubles.numOf(-736.8272297580946), collapseReturns.getValue(1), 1e-9);
    }
}
