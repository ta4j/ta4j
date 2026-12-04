/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.MathContext;
import java.math.RoundingMode;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseTradingRecord;
import org.ta4j.core.Trade;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;

class CommittedCapitalEquityTest {

    @Test
    void unrepresentableEquityIsUndefinedForDirectAndStreamReads() {
        BarSeries series = exactSeries(10, 19);
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series));
        CommittedCapitalEquity equity = equity(series, record, 99);

        assertNumEquals(9, new CumulativePnL(series, record).getValue(1));
        assertNumEquals(99, equity.getValue(0));
        assertTrue(equity.getValue(1).isNaN());
        assertTrue(equity.stream().toList().get(1).isNaN());
        assertNumEquals(99, equity(series, record, 90).getValue(1));
    }

    @Test
    void unrepresentableCarriedEquityIsUndefinedBeforeTheRetainedWindow() {
        BarSeries series = exactSeries(10, 19, 19);
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series));
        series.setMaximumBarCount(1);
        CommittedCapitalEquity equity = equity(series, record, 99);

        assertNumEquals(9, new CumulativePnL(series, record).getBaselineValue());
        assertTrue(equity.getBaselineValue().isNaN());
        assertTrue(equity.getValue(series.getBeginIndex()).isNaN());
        assertNumEquals(99, equity(series, record, 90).getBaselineValue());
    }

    private static BarSeries exactSeries(double... prices) {
        return new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.UNNECESSARY)))
                .withData(prices)
                .build();
    }

    private static CommittedCapitalEquity equity(BarSeries series, BaseTradingRecord record, int capital) {
        return new CommittedCapitalEquity(series, record, capital, EquityCurveMode.MARK_TO_MARKET,
                OpenPositionHandling.MARK_TO_MARKET);
    }
}
