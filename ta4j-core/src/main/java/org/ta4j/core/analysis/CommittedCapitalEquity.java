/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.stream.Stream;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Position;
import org.ta4j.core.TradingRecord;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * Committed capital plus the net P&amp;L of a trading record in the same
 * monetary unit. Captures the bounds and carried results of
 * {@link CumulativePnL}. This is a fixed-capital performance curve, not a
 * margin or liquidation model. Equity values that cannot be represented by the
 * series' numeric arithmetic are returned as {@link NaN#NaN}.
 *
 * @since 0.30.2
 */
public final class CommittedCapitalEquity implements PerformanceIndicator {

    private final CumulativePnL pnl;
    private final Num capital;

    /**
     * Captures the equity curve using the record's analysis window.
     *
     * @param series               the pricing series
     * @param tradingRecord        the positions and their costs
     * @param capital              the finite, positive committed capital, in the
     *                             same monetary unit as the series' P&amp;L
     * @param equityCurveMode      whether to include unrealized P&amp;L
     * @param openPositionHandling how to handle positions still open at the end
     * @throws IllegalArgumentException if capital is not positive and finite
     * @since 0.30.2
     */
    public CommittedCapitalEquity(BarSeries series, TradingRecord tradingRecord, Number capital,
            EquityCurveMode equityCurveMode, OpenPositionHandling openPositionHandling) {
        this(series, tradingRecord, requireRepresentableCapital(series.numFactory(), capital), equityCurveMode,
                openPositionHandling);
    }

    /**
     * Captures a curve for a criterion that receives its series at evaluation time.
     * A positive capital that the series cannot represent yields undefined equity
     * without changing the series precision or rounding policy.
     *
     * @param series               the pricing series
     * @param tradingRecord        the positions and their costs
     * @param capital              positive committed capital, before series
     *                             conversion
     * @param equityCurveMode      whether to include unrealized P&amp;L
     * @param openPositionHandling how to handle positions still open at the end
     * @return the captured curve, retaining its bounds even when equity is
     *         undefined
     * @throws IllegalArgumentException if the configured capital is not positive
     * @since 0.30.2
     */
    public static CommittedCapitalEquity forAnalysis(BarSeries series, TradingRecord tradingRecord, BigDecimal capital,
            EquityCurveMode equityCurveMode, OpenPositionHandling openPositionHandling) {
        if (Objects.requireNonNull(capital, "capital").signum() <= 0) {
            throw new IllegalArgumentException("Capital must be positive and finite");
        }
        NumFactory factory = series.numFactory();
        Num initial;
        try {
            initial = factory.numOf(capital);
        } catch (ArithmeticException e) {
            initial = NaN.NaN;
        }
        if (!isPositiveFinite(initial)) {
            initial = NaN.NaN;
        }
        return new CommittedCapitalEquity(series, tradingRecord, initial, equityCurveMode, openPositionHandling);
    }

    private CommittedCapitalEquity(BarSeries series, TradingRecord tradingRecord, Num capital,
            EquityCurveMode equityCurveMode, OpenPositionHandling openPositionHandling) {
        this.capital = capital;
        this.pnl = new CumulativePnL(series, tradingRecord, equityCurveMode, openPositionHandling);
    }

    private static Num requireRepresentableCapital(NumFactory factory, Number capital) {
        Num initial = factory.numOf(Objects.requireNonNull(capital, "capital"));
        if (!isPositiveFinite(initial)) {
            throw new IllegalArgumentException("Capital must be positive and finite");
        }
        return initial;
    }

    private static boolean isPositiveFinite(Num value) {
        return Num.isFinite(value) && value.isPositive();
    }

    /**
     * {@inheritDoc}
     * <p>
     * Nonnegative indices before a nonempty captured window read its first retained
     * equity value. This does not change the entering baseline.
     *
     * @since 0.30.2
     */
    @Override
    public Num getValue(int index) {
        int begin = pnl.getBeginIndex();
        int effectiveIndex = index >= 0 && index < begin && begin <= pnl.getEndIndex() ? begin : index;
        return withCapital(pnl.getValue(effectiveIndex));
    }

    /**
     * {@inheritDoc}
     * 
     * @since 0.30.2
     */
    @Override
    public Stream<Num> stream() {
        return pnl.stream().map(this::withCapital);
    }

    /**
     * {@inheritDoc}
     * 
     * @since 0.30.2
     */
    @Override
    public Num getBaselineValue() {
        return withCapital(pnl.getBaselineValue());
    }

    private Num withCapital(Num value) {
        if (capital.isNaN()) {
            return NaN.NaN;
        }
        Num equity;
        try {
            equity = value.plus(capital);
        } catch (ArithmeticException e) {
            return NaN.NaN;
        }
        return Num.isFinite(equity) ? equity : NaN.NaN;
    }

    /**
     * {@inheritDoc}
     * 
     * @since 0.30.2
     */
    @Override
    public BarSeries getBarSeries() {
        return pnl.getBarSeries();
    }

    /**
     * {@inheritDoc}
     * 
     * @since 0.30.2
     */
    @Override
    public int getCountOfUnstableBars() {
        return pnl.getCountOfUnstableBars();
    }

    /**
     * {@inheritDoc}
     * 
     * @since 0.30.2
     */
    @Override
    public EquityCurveMode getEquityCurveMode() {
        return pnl.getEquityCurveMode();
    }

    /**
     * {@inheritDoc}
     * 
     * @since 0.30.2
     */
    @Override
    public int getBeginIndex() {
        return pnl.getBeginIndex();
    }

    /**
     * {@inheritDoc}
     * 
     * @since 0.30.2
     */
    @Override
    public int getEndIndex() {
        return pnl.getEndIndex();
    }

    /**
     * {@inheritDoc}
     * 
     * @since 0.30.2
     */
    @Override
    public void calculatePosition(Position position, int finalIndex) {
        pnl.calculatePosition(position, finalIndex);
    }
}
