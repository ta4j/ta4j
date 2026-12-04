/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.criteria.drawdown;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.MathContext;
import java.math.RoundingMode;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.ta4j.core.AnalysisCriterion;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseTradingRecord;
import org.ta4j.core.ConstrainedSeriesSupport;
import org.ta4j.core.Position;
import org.ta4j.core.Trade;
import org.ta4j.core.analysis.AnalysisContext;
import org.ta4j.core.analysis.AnalysisWindow;
import org.ta4j.core.analysis.CommittedCapitalEquity;
import org.ta4j.core.analysis.CumulativePnL;
import org.ta4j.core.analysis.EquityCurveMode;
import org.ta4j.core.analysis.OpenPositionHandling;
import org.ta4j.core.criteria.AbstractCriterionTest;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NumFactory;

public class MaximumDrawdownCriterionTest extends AbstractCriterionTest {

    public MaximumDrawdownCriterionTest(NumFactory numFactory) {
        super(params -> new MaximumDrawdownCriterion(), numFactory);
    }

    @Test
    public void calculateWithNoTrades() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 6, 5, 20, 3).build();
        var mdd = getCriterion();

        assertNumEquals(0d, mdd.calculate(series, new BaseTradingRecord()));
    }

    @Test
    public void calculateWithOnlyGains() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 6, 8, 20, 3).build();
        var mdd = getCriterion();
        var tradingRecord = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series),
                Trade.buyAt(2, series), Trade.sellAt(5, series));

        assertNumEquals(0d, mdd.calculate(series, tradingRecord));
    }

    @Test
    public void calculateWithGainsAndLosses() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 6, 5, 20, 3).build();
        var mdd = getCriterion();
        var tradingRecord = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series),
                Trade.buyAt(3, series), Trade.sellAt(4, series), Trade.buyAt(5, series), Trade.sellAt(6, series));

        assertNumEquals(.875d, mdd.calculate(series, tradingRecord));
    }

    @Test
    public void calculateWithRealizedEquityCurveIgnoresInterimDrawdown() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100, 80, 120).build();
        var tradingRecord = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(2, series));

        var markToMarket = new MaximumDrawdownCriterion(EquityCurveMode.MARK_TO_MARKET);
        var realized = new MaximumDrawdownCriterion(EquityCurveMode.REALIZED);

        assertNumEquals(0.2d, markToMarket.calculate(series, tradingRecord));
        assertNumEquals(0d, realized.calculate(series, tradingRecord));
    }

    @Test
    public void calculateWithNullSeriesSizeShouldReturn0() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(new double[] {}).build();
        var mdd = getCriterion();
        assertNumEquals(0d, mdd.calculate(series, new BaseTradingRecord()));
    }

    @Test
    public void withTradesThatSellBeforeBuying() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(2, 1, 3, 5, 6, 3, 20).build();
        var mdd = getCriterion();
        var tradingRecord = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series),
                Trade.buyAt(3, series), Trade.sellAt(4, series), Trade.sellAt(5, series), Trade.buyAt(6, series));
        assertNumEquals(3.8d, mdd.calculate(series, tradingRecord));
    }

    @Test
    public void withSimpleTrades() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 10, 5, 6, 1).build();
        var mdd = getCriterion();
        var tradingRecord = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series),
                Trade.buyAt(1, series), Trade.sellAt(2, series), Trade.buyAt(2, series), Trade.sellAt(3, series),
                Trade.buyAt(3, series), Trade.sellAt(4, series));
        assertNumEquals(.9d, mdd.calculate(series, tradingRecord));
    }

    @Test
    public void calculateWithRealizedModeIgnoresOpenPosition() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100, 110, 90).build();
        var tradingRecord = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series),
                Trade.buyAt(1, series));

        var markToMarket = new MaximumDrawdownCriterion(EquityCurveMode.MARK_TO_MARKET);
        var realized = new MaximumDrawdownCriterion(EquityCurveMode.REALIZED);

        assertNumEquals(0.181818d, markToMarket.calculate(series, tradingRecord));
        assertNumEquals(0d, realized.calculate(series, tradingRecord));
    }

    @Test
    public void calculateWithOpenPositionHandlingChangesDrawdown() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100, 120, 80).build();
        var tradingRecord = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series),
                Trade.buyAt(1, series));

        var markToMarket = new MaximumDrawdownCriterion(EquityCurveMode.MARK_TO_MARKET,
                OpenPositionHandling.MARK_TO_MARKET);
        var ignoreOpen = new MaximumDrawdownCriterion(EquityCurveMode.MARK_TO_MARKET, OpenPositionHandling.IGNORE);

        var markToMarketValue = markToMarket.calculate(series, tradingRecord);
        var ignoreValue = ignoreOpen.calculate(series, tradingRecord);

        assertTrue(markToMarketValue.isGreaterThan(ignoreValue));
        assertNumEquals(0d, ignoreValue);
    }

    @Test
    public void calculateWithRealizedModeIgnoresOpenHandlingChoice() {
        var series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100, 120, 80).build();
        var tradingRecord = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series),
                Trade.buyAt(1, series));

        var realizedMarkToMarket = new MaximumDrawdownCriterion(EquityCurveMode.REALIZED,
                OpenPositionHandling.MARK_TO_MARKET);
        var realizedIgnore = new MaximumDrawdownCriterion(EquityCurveMode.REALIZED, OpenPositionHandling.IGNORE);

        assertNumEquals(0d, realizedMarkToMarket.calculate(series, tradingRecord));
        assertNumEquals(0d, realizedIgnore.calculate(series, tradingRecord));
    }

    @Test
    public void lossRealizedAtTheConstrainedBeginIsADrawdownFromTheWindowStart() {
        var series = ConstrainedSeriesSupport.offsetSeries("mdd-seeded-begin", numFactory, 1, 3, 0, 100d, 100d, 100d,
                110d);
        var record = new BaseTradingRecord();
        record.enter(0, numFactory.hundred(), numFactory.one());
        record.exit(1, numFactory.numOf(95), numFactory.one());

        // The first slot already holds the 0.95 realized at the window start; the
        // equity fell from the neutral 1 that entered the window.
        assertNumEquals(0.05, getCriterion().calculate(series, record));
    }

    @Test
    public void betterThan() {
        var criterion = getCriterion();
        assertTrue(criterion.betterThan(numOf(0.9), numOf(1.5)));
        assertFalse(criterion.betterThan(numOf(1.2), numOf(0.4)));
    }

    @Test
    public void matchesFreshSeriesAcrossWindowShapesAndPositionBoundaries() {
        for (ConstrainedSeriesSupport.CriterionWindowFixture fixture : ConstrainedSeriesSupport
                .criterionWindowFixtures(numFactory)) {
            for (EquityCurveMode mode : EquityCurveMode.values()) {
                for (OpenPositionHandling handling : OpenPositionHandling.values()) {
                    var criterion = new MaximumDrawdownCriterion(mode, handling);
                    var actual = criterion.calculate(fixture.series(), fixture.tradingRecord());
                    var expected = criterion.calculate(fixture.equivalentSeries(), fixture.equivalentRecord(mode));
                    assertNumEquals(expected, actual, 1e-10);
                    Position expectedPosition = fixture.equivalentPosition(mode);
                    if (fixture.position() != null && expectedPosition != null) {
                        var expectedPositionValue = !fixture.position().isOpened() && expectedPosition.isOpened()
                                ? criterion.calculate(fixture.equivalentSeries(), fixture.equivalentRecord(mode))
                                : criterion.calculate(fixture.equivalentSeries(), expectedPosition);
                        assertNumEquals(expectedPositionValue,
                                criterion.calculate(fixture.series(), fixture.position()), 1e-10);
                    }
                }
            }
        }
    }

    @Test
    void sizeChangesCapitalDrawdownButNotPriceDrawdown() {
        BarSeries series = series(100, 80);
        BaseTradingRecord unlevered = closed(series, 1);
        BaseTradingRecord levered = closed(series, 10);
        MaximumDrawdownCriterion price = new MaximumDrawdownCriterion();

        assertNumEquals(0.20, price.calculate(series, unlevered));
        assertNumEquals(0.20, price.calculate(series, levered));
        assertNumEquals(0.20, capitalCriterion().calculate(series, unlevered));
        assertNumEquals(2.00, capitalCriterion().calculate(series, levered));
    }

    @Test
    void drawdownStartsAtTheCarriedEquityBeforeTheFirstRetainedBar() {
        BarSeries series = series(100, 80, 100, 95, 95);
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series),
                Trade.buyAt(3, numFactory.hundred(), numFactory.one()), Trade.sellAt(4, series));
        series.setMaximumBarCount(2);

        assertNumEquals(0.0625, capitalCriterion().calculate(series, record));
    }

    @Test
    void drawdownIsUndefinedWithoutAPositiveRetainedReference() {
        BarSeries series = series(100, 80, 100, 90);
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series, numOf(6)),
                Trade.sellAt(1, series, numOf(6)), Trade.buyAt(2, series), Trade.sellAt(3, series));

        assertNumEquals(1.30, capitalCriterion().calculate(series, record));
        series.setMaximumBarCount(2);
        assertTrue(capitalCriterion().calculate(series, record).isNaN());
        CommittedCapitalEquity equity = new CommittedCapitalEquity(series, record, 100, EquityCurveMode.MARK_TO_MARKET,
                OpenPositionHandling.MARK_TO_MARKET);
        assertNumEquals(10, Drawdown.amount(series, record, equity, false));
    }

    @Test
    void recordedFundingIsIncludedOnceAndOnlyWhenAccrued() {
        BarSeries series = series(100, 100, 100);
        BaseTradingRecord record = new BaseTradingRecord();
        record.operate(Trade.buyAt(0, series));
        record.recordHoldingCost(1, numOf(5));
        record.recordHoldingCost(2, numOf(-2));
        record.operate(Trade.sellAt(2, series));
        CommittedCapitalEquity equity = new CommittedCapitalEquity(series, record, 100, EquityCurveMode.MARK_TO_MARKET,
                OpenPositionHandling.MARK_TO_MARKET);

        assertNumEquals(100, equity.getValue(0));
        assertNumEquals(95, equity.getValue(1));
        assertNumEquals(97, equity.getValue(2));
        assertNumEquals(0.05, capitalCriterion().calculate(series, record));
    }

    @Test
    void boundedAnalysisHonorsOpenSettingsAndDoesNotReadTheLaterExit() {
        BarSeries series = series(100, 80, 110);
        BaseTradingRecord record = closed(series, 1);
        AnalysisWindow window = new AnalysisWindow.BarRange(0, 1);
        AnalysisContext mark = AnalysisContext.defaults().withOpenPositionHandling(OpenPositionHandling.MARK_TO_MARKET);
        MaximumCapitalDrawdownCriterion ignore = new MaximumCapitalDrawdownCriterion(100,
                EquityCurveMode.MARK_TO_MARKET, OpenPositionHandling.IGNORE);
        MaximumCapitalDrawdownCriterion realized = new MaximumCapitalDrawdownCriterion(100, EquityCurveMode.REALIZED,
                OpenPositionHandling.MARK_TO_MARKET);

        assertNumEquals(0.20, capitalCriterion().calculate(series, record, window, mark));
        assertNumEquals(0, capitalCriterion().calculate(series, record, window, AnalysisContext.defaults()));
        assertNumEquals(0, ignore.calculate(series, record, window, mark));
        assertNumEquals(0, realized.calculate(series, record, window, mark));
    }

    @Test
    void serializesCapitalAndEquitySettings() {
        BarSeries series = series(100, 80);
        BaseTradingRecord record = closed(series, 1);
        AnalysisCriterion original = new MaximumCapitalDrawdownCriterion(200, EquityCurveMode.REALIZED,
                OpenPositionHandling.IGNORE);

        assertNumEquals(0.10, AnalysisCriterion.fromJson(original.toJson()).calculate(series, record));
    }

    @Test
    void validatesCapitalAndReturnsZeroOnAnEmptySeries() {
        assertThrows(IllegalArgumentException.class, () -> new MaximumCapitalDrawdownCriterion(0));
        assertThrows(IllegalArgumentException.class,
                () -> new MaximumCapitalDrawdownCriterion(Double.POSITIVE_INFINITY));
        assertNumEquals(0, capitalCriterion().calculate(series(), new BaseTradingRecord()));
    }

    @Test
    void unlimitedDecimalContextRetainsExactRatiosAndReturnsNaNForRepeatingRatios() {
        NumFactory exact = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(exact).withData(100, 99).build();
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series));

        assertNumEquals(0.5, new MaximumCapitalDrawdownCriterion(2).calculate(series, record));
        assertTrue(new MaximumCapitalDrawdownCriterion(3).calculate(series, record).isNaN());
    }

    @Test
    void capitalCurveReanchorsPrunedReadsWithoutChangingRawPnL() {
        BarSeries series = series(100, 110, 100, 100);
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series));
        series.setMaximumBarCount(2);
        CumulativePnL pnl = new CumulativePnL(series, record);
        CommittedCapitalEquity equity = new CommittedCapitalEquity(series, record, 100, EquityCurveMode.MARK_TO_MARKET,
                OpenPositionHandling.MARK_TO_MARKET);

        assertNumEquals(0, pnl.getValue(0));
        assertNumEquals(110, equity.getValue(2));
        assertNumEquals(110, equity.getValue(0));
        assertNumEquals(100, equity.getValue(-1));
    }

    @Test
    void nonFiniteCapitalEquityInvalidatesBothDrawdownModes() {
        NumFactory doubles = DoubleNumFactory.getInstance();
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(doubles).withData(1, 1).build();
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series),
                Trade.sellAt(1, doubles.numOf(Double.MAX_VALUE), doubles.one()));
        CommittedCapitalEquity equity = new CommittedCapitalEquity(series, record, Double.MAX_VALUE,
                EquityCurveMode.MARK_TO_MARKET, OpenPositionHandling.MARK_TO_MARKET);

        assertTrue(equity.getValue(1).isNaN());
        assertTrue(Drawdown.amount(series, record, equity).isNaN());
        assertTrue(Drawdown.amount(series, record, equity, false).isNaN());
    }

    @Test
    void unrepresentableEquityInvalidatesBothDrawdownModes() {
        NumFactory exact = DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.UNNECESSARY));
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(exact).withData(10, 19).build();
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series), Trade.sellAt(1, series));
        CommittedCapitalEquity equity = new CommittedCapitalEquity(series, record, 99, EquityCurveMode.MARK_TO_MARKET,
                OpenPositionHandling.MARK_TO_MARKET);

        assertTrue(new MaximumCapitalDrawdownCriterion(99).calculate(series, record).isNaN());
        assertTrue(Drawdown.amount(series, record, equity, false).isNaN());
        assertNumEquals(0, new MaximumCapitalDrawdownCriterion(90).calculate(series, record));
    }

    private BarSeries series(double... closes) {
        return new MockBarSeriesBuilder().withNumFactory(numFactory).withData(closes).build();
    }

    private BaseTradingRecord closed(BarSeries series, int amount) {
        return new BaseTradingRecord(Trade.buyAt(0, series, numOf(amount)),
                Trade.sellAt(series.getEndIndex(), series, numOf(amount)));
    }

    private MaximumCapitalDrawdownCriterion capitalCriterion() {
        return new MaximumCapitalDrawdownCriterion(100);
    }
}
