/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis;

import java.util.ConcurrentModificationException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import java.util.stream.Stream;

import org.ta4j.core.*;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * A {@link PerformanceIndicator} implementation that computes the cumulative
 * profit and loss (PnL) series of one or more trading positions over a given
 * {@link BarSeries}.
 * <p>
 * The cumulative PnL is calculated incrementally from the start of the
 * {@code BarSeries}, taking into account realized and unrealized gains/losses,
 * trading costs, position size, and position direction (long or short). Each
 * index in the series represents the total PnL up to that bar. The calculation
 * mode can be configured to mark open positions to market or to only realize
 * PnL at exits. Unrepresentable arithmetic yields NaN for the affected values.
 * Interim and terminal marks do not become realized PnL. An undefined realized
 * contribution, by contrast, remains undefined wherever it is carried.
 * </p>
 *
 * @since 0.19
 */
public final class CumulativePnL implements PerformanceIndicator {

    private final BarSeries barSeries;
    private final EquityCurveMode equityCurveMode;
    /** The window captured when the curve was materialized. */
    private final AnalysisPositionSupport.Window window;
    private final OffsetNumBuffer values;

    /**
     * Constructor for a trading record with a specified final index.
     *
     * @param barSeries            the bar series
     * @param tradingRecord        the trading record
     * @param finalIndex           the final index to calculate up to
     * @param equityCurveMode      the calculation mode
     * @param openPositionHandling how to handle open positions
     * @since 0.22.2
     */
    public CumulativePnL(BarSeries barSeries, TradingRecord tradingRecord, int finalIndex,
            EquityCurveMode equityCurveMode, OpenPositionHandling openPositionHandling) {
        this(barSeries, tradingRecord, finalIndex, equityCurveMode, openPositionHandling, false, false);
    }

    private CumulativePnL(BarSeries barSeries, TradingRecord tradingRecord, int requestedFinalIndex,
            EquityCurveMode equityCurveMode, OpenPositionHandling openPositionHandling, boolean useRecordEnd,
            boolean useSeriesEnd) {
        this.barSeries = Objects.requireNonNull(barSeries, "barSeries");
        this.equityCurveMode = Objects.requireNonNull(equityCurveMode);
        TradingRecord record = Objects.requireNonNull(tradingRecord);
        OpenPositionHandling handling = Objects.requireNonNull(openPositionHandling);
        AnalysisPositionSupport.Curve curve = AnalysisPositionSupport.materialize(this, barSeries, record, 0,
                requestedFinalIndex, useRecordEnd, useSeriesEnd, true, handling, (captured, positions, costs) -> {
                    Num zero = this.barSeries.numFactory().zero();
                    OffsetNumBuffer buffer = AnalysisPositionSupport.buffer(captured, zero, zero);
                    for (Position position : positions) {
                        calculatePosition(position, captured.finalIndex(), captured, buffer, costs.get(position));
                    }
                    return new AnalysisPositionSupport.Curve(captured, buffer);
                });
        this.window = curve.window();
        this.values = curve.values();
    }

    /**
     * Constructor for a single closed position.
     *
     * @param barSeries       the bar series
     * @param position        the closed position
     * @param equityCurveMode the calculation mode
     * @since 0.22.2
     */
    public CumulativePnL(BarSeries barSeries, Position position, EquityCurveMode equityCurveMode) {
        this(barSeries, new BaseTradingRecord(position), 0, equityCurveMode, OpenPositionHandling.MARK_TO_MARKET, false,
                true);
    }

    /**
     * Constructor for a trading record with a specified final index.
     *
     * @param barSeries       the bar series
     * @param tradingRecord   the trading record
     * @param finalIndex      the final index to calculate up to
     * @param equityCurveMode the calculation mode
     * @since 0.22.2
     */
    public CumulativePnL(BarSeries barSeries, TradingRecord tradingRecord, int finalIndex,
            EquityCurveMode equityCurveMode) {
        this(barSeries, tradingRecord, finalIndex, equityCurveMode, OpenPositionHandling.MARK_TO_MARKET);
    }

    /**
     * Constructor for a single closed position.
     *
     * @param barSeries the bar series
     * @param position  the closed position
     * @since 0.19
     */
    public CumulativePnL(BarSeries barSeries, Position position) {
        this(barSeries, position, EquityCurveMode.MARK_TO_MARKET);
    }

    /**
     * Constructor for a trading record.
     *
     * @param barSeries     the bar series
     * @param tradingRecord the trading record
     * @since 0.19
     */
    public CumulativePnL(BarSeries barSeries, TradingRecord tradingRecord) {
        this(barSeries, tradingRecord, 0, EquityCurveMode.MARK_TO_MARKET, OpenPositionHandling.MARK_TO_MARKET, true,
                false);
    }

    /**
     * Constructor for a trading record.
     *
     * @param barSeries       the bar series
     * @param tradingRecord   the trading record
     * @param equityCurveMode the calculation mode
     * @since 0.22.2
     */
    public CumulativePnL(BarSeries barSeries, TradingRecord tradingRecord, EquityCurveMode equityCurveMode) {
        this(barSeries, tradingRecord, 0, equityCurveMode, OpenPositionHandling.MARK_TO_MARKET, true, false);
    }

    /**
     * Constructor for a trading record.
     *
     * @param barSeries            the bar series
     * @param tradingRecord        the trading record
     * @param equityCurveMode      the calculation mode
     * @param openPositionHandling how to handle open positions
     * @since 0.22.2
     */
    public CumulativePnL(BarSeries barSeries, TradingRecord tradingRecord, EquityCurveMode equityCurveMode,
            OpenPositionHandling openPositionHandling) {
        this(barSeries, tradingRecord, 0, equityCurveMode, openPositionHandling, true, false);
    }

    /**
     * Constructor for a trading record.
     *
     * @param barSeries     the bar series
     * @param tradingRecord the trading record
     * @param finalIndex    the final index to calculate up to
     * @since 0.19
     */
    public CumulativePnL(BarSeries barSeries, TradingRecord tradingRecord, int finalIndex) {
        this(barSeries, tradingRecord, finalIndex, EquityCurveMode.MARK_TO_MARKET, OpenPositionHandling.MARK_TO_MARKET);
    }

    /**
     * Constructor for a trading record.
     *
     * @param barSeries            the bar series
     * @param tradingRecord        the trading record
     * @param openPositionHandling how to handle open positions
     * @since 0.22.2
     */
    public CumulativePnL(BarSeries barSeries, TradingRecord tradingRecord, OpenPositionHandling openPositionHandling) {
        this(barSeries, tradingRecord, 0, EquityCurveMode.MARK_TO_MARKET, openPositionHandling, true, false);
    }

    /**
     * Calculates the cumulative PnL for a single position.
     *
     * @param position   the position
     * @param finalIndex the final index to calculate up to
     * @throws ConcurrentModificationException if a bar this curve was materialized
     *                                         from was evicted, replaced or updated
     *                                         since
     * @since 0.22.2
     */
    @Override
    public void calculatePosition(Position position, int finalIndex) {
        AnalysisPositionSupport.PricedPosition priced = AnalysisPositionSupport.pricePosition(this, barSeries, position,
                finalIndex, window, true);
        if (priced != null) {
            AnalysisPositionSupport.updateCapturedCurve(barSeries, window, priced, values,
                    staged -> calculatePosition(position, finalIndex, window, staged, priced));
        }
    }

    private void calculatePosition(Position position, int finalIndex, AnalysisPositionSupport.Window captured,
            OffsetNumBuffer buffer, AnalysisPositionSupport.PricedPosition priced) {
        Trade entry = position.getEntry();
        if (entry == null) {
            return;
        }
        int lastCapturedIndex = captured.bufferEndIndex();
        int entryIndex = entry.getIndex();
        if (entryIndex > finalIndex || entryIndex > lastCapturedIndex) {
            return;
        }
        int endIndex = determineEndIndex(position, finalIndex, lastCapturedIndex);
        int seriesBegin = captured.beginIndex();
        boolean isLong = entry.isBuy();
        Trade exit = position.getExit();
        Num amount = entry.getAmount();
        Num zero = amount.getNumFactory().zero();
        if (endIndex < seriesBegin) {
            if (exit == null || !captured.carriesBeforeWindow(position)) {
                return;
            }
            Num deltaExit = realizedPnl(entry, exit, priced.holdingCost(), isLong);
            buffer.addRange(seriesBegin, lastCapturedIndex, deltaExit);
            buffer.addBaseline(deltaExit);
            return;
        }

        if (equityCurveMode == EquityCurveMode.MARK_TO_MARKET) {
            boolean entryInWindow = entryIndex >= seriesBegin;
            Num basisPrice = entryInWindow ? entry.getPricePerAsset() : barSeries.getBar(seriesBegin).getClosePrice();
            Num basisValue = tradeValue(basisPrice, amount);
            Num basisCost = entryInWindow ? zero : priced.holdingCostAt(seriesBegin);
            Num entryCost = entryInWindow ? entry.getCost() : zero;
            long firstMarkIndex = entryInWindow ? entryIndex : (long) seriesBegin + 1L;
            for (long index = firstMarkIndex; index < endIndex; index++) {
                int markIndex = (int) index;
                Num price = barSeries.getBar(markIndex).getClosePrice();
                Num delta = positionPnl(price, amount, basisValue, entryCost, null, priced.holdingCostAt(markIndex),
                        basisCost, isLong);
                buffer.add(markIndex, delta);
            }
            boolean exited = exit != null && exit.getIndex() <= endIndex;
            Num exitPrice = exited ? exit.getPricePerAsset() : barSeries.getBar(endIndex).getClosePrice();
            Num exitAmount = exited ? exit.getAmount() : amount;
            Num exitCost = exited ? exit.getCost() : zero;
            Num terminal = positionPnl(exitPrice, exitAmount, basisValue, entryCost, exitCost, priced.holdingCost(),
                    basisCost, isLong);
            buffer.addRange(endIndex, captured.bufferEndIndex(), terminal);
            return;
        }

        if (exit != null && endIndex >= exit.getIndex()) {
            Num deltaExit = realizedPnl(entry, exit, priced.holdingCost(), isLong);
            buffer.addRange(exit.getIndex(), captured.bufferEndIndex(), deltaExit);
        }
    }

    private static Num realizedPnl(Trade entry, Trade exit, Num holdingCost, boolean isLong) {
        Num basisValue = tradeValue(entry.getPricePerAsset(), entry.getAmount());
        return positionPnl(exit.getPricePerAsset(), exit.getAmount(), basisValue, entry.getCost(), exit.getCost(),
                holdingCost, null, isLong);
    }

    private static Num tradeValue(Num price, Num amount) {
        try {
            return price.multipliedBy(amount);
        } catch (ArithmeticException e) {
            return NaN.NaN;
        }
    }

    private static Num positionPnl(Num price, Num amount, Num basisValue, Num entryCost, Num exitCost, Num holdingCost,
            Num basisCost, boolean isLong) {
        if (!Num.isFinite(basisValue)) {
            return NaN.NaN;
        }
        try {
            // Absent adjustments are omitted to preserve the existing numeric context.
            Num transactionCost = exitCost == null ? entryCost : entryCost.plus(exitCost);
            Num effectiveHoldingCost = basisCost == null ? holdingCost : holdingCost.minus(basisCost);
            Num costs = transactionCost.plus(effectiveHoldingCost);
            Num markValue = price.multipliedBy(amount);
            Num priceChange = isLong ? markValue.minus(basisValue) : basisValue.minus(markValue);
            Num pnl = priceChange.minus(costs);
            return Num.isFinite(pnl) ? pnl : NaN.NaN;
        } catch (ArithmeticException e) {
            return NaN.NaN;
        }
    }

    /**
     * {@inheritDoc}
     * <p>
     * Returns the cumulative PnL at the given absolute bar index. Indices outside
     * the window materialized by the underlying series resolve to the neutral value
     * zero.
     *
     * @since 0.19
     */
    @Override
    public Num getValue(int index) {
        return values.get(index);
    }

    /**
     * @return values over the captured materialized window, independent of later
     *         changes to the borrowed series bounds
     * @since 0.25.1
     */
    @Override
    public Stream<Num> stream() {
        return values.stream();
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.19
     */
    @Override
    public int getCountOfUnstableBars() {
        return 0;
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.19
     */
    @Override
    @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "Returns the borrowed caller series by contract.")
    public BarSeries getBarSeries() {
        return barSeries;
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.25.1
     */
    @Override
    public int getBeginIndex() {
        return window.beginIndex();
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.25.1
     */
    @Override
    public int getEndIndex() {
        return window.endIndex();
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.25.1
     */
    @Override
    public Num getBaselineValue() {
        return values.baseline();
    }

    /**
     * Returns the number of values captured in the materialized window, unaffected
     * by later changes to the borrowed series.
     *
     * @return the materialized value count
     * @since 0.19
     */
    public int getSize() {
        return values.size();
    }

    /**
     * @return the equity curve mode used for this cumulative PnL
     * @since 0.22.2
     */
    @Override
    public EquityCurveMode getEquityCurveMode() {
        return equityCurveMode;
    }

}
