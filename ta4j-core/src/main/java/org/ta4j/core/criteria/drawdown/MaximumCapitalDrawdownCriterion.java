/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.criteria.drawdown;

import java.math.BigDecimal;
import java.util.Objects;

import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseTradingRecord;
import org.ta4j.core.Position;
import org.ta4j.core.TradingRecord;
import org.ta4j.core.analysis.AnalysisContext;
import org.ta4j.core.analysis.AnalysisWindow;
import org.ta4j.core.analysis.CommittedCapitalEquity;
import org.ta4j.core.analysis.EquityCurveMode;
import org.ta4j.core.analysis.OpenPositionHandling;
import org.ta4j.core.criteria.AbstractEquityCurveSettingsCriterion;
import org.ta4j.core.num.Num;

/**
 * The largest peak-to-trough loss relative to a positive peak of committed
 * capital plus net P&amp;L, as a decimal fraction. A decline below zero equity
 * can exceed 1 (100%). Unlike {@link MaximumDrawdownCriterion}, this metric
 * accounts for position size against the supplied capital.
 * <p>
 * An empty window or a record without positions returns zero. Otherwise, a
 * window without a positive peak, or with unrepresentable capital, equity, or
 * drawdown, returns NaN. Equity entering a retained window is its first
 * reference; no discarded peak is assumed.
 *
 * @since 0.30.2
 */
public final class MaximumCapitalDrawdownCriterion extends AbstractEquityCurveSettingsCriterion {

    private final BigDecimal capital;

    /**
     * Configures committed capital and marks open positions to market.
     *
     * @param capital positive, finite committed capital
     * @since 0.30.2
     */
    public MaximumCapitalDrawdownCriterion(Number capital) {
        this(capital, EquityCurveMode.MARK_TO_MARKET, OpenPositionHandling.MARK_TO_MARKET);
    }

    /**
     * Configures committed capital and how positions contribute to the curve.
     *
     * @param capital              positive, finite committed capital
     * @param equityCurveMode      whether to include unrealized P&amp;L
     * @param openPositionHandling how to handle positions still open at the end
     * @since 0.30.2
     */
    public MaximumCapitalDrawdownCriterion(Number capital, EquityCurveMode equityCurveMode,
            OpenPositionHandling openPositionHandling) {
        super(equityCurveMode, openPositionHandling);
        this.capital = new BigDecimal(Objects.requireNonNull(capital, "capital").toString());
        if (this.capital.signum() <= 0) {
            throw new IllegalArgumentException("Capital must be positive and finite");
        }
    }

    /**
     * {@inheritDoc}
     * 
     * @since 0.30.2
     */
    @Override
    public Num calculate(BarSeries series, TradingRecord tradingRecord) {
        // The window projector represents a disjoint window as an empty record at
        // a retained anchor. With no positions there is no drawdown to evaluate.
        if (tradingRecord.getPositions().isEmpty() && tradingRecord.getOpenPositions().isEmpty()) {
            Position current = tradingRecord.getCurrentPosition();
            if (current == null || !current.isOpened()) {
                return series.numFactory().zero();
            }
        }
        CommittedCapitalEquity equity = CommittedCapitalEquity.forAnalysis(series, tradingRecord, capital,
                equityCurveMode, openPositionHandling);
        return Drawdown.amount(series, tradingRecord, equity);
    }

    /**
     * {@inheritDoc}
     * 
     * @since 0.30.2
     */
    @Override
    public Num calculate(BarSeries series, Position position) {
        if (position == null || position.getEntry() == null) {
            return series.numFactory().zero();
        }
        return calculate(series, new BaseTradingRecord(position));
    }

    /**
     * {@inheritDoc}
     * <p>
     * Open positions are only included if the context and criterion both allow it.
     * 
     * @since 0.30.2
     */
    @Override
    public Num calculate(BarSeries series, TradingRecord tradingRecord, AnalysisWindow window,
            AnalysisContext context) {
        AnalysisContext effectiveContext = Objects.requireNonNull(context, "context");
        if (equityCurveMode == EquityCurveMode.REALIZED || openPositionHandling == OpenPositionHandling.IGNORE) {
            effectiveContext = effectiveContext.withOpenPositionHandling(OpenPositionHandling.IGNORE);
        }
        return super.calculate(series, tradingRecord, window, effectiveContext);
    }

    /**
     * {@inheritDoc}
     * 
     * @since 0.30.2
     */
    @Override
    public boolean betterThan(Num first, Num second) {
        return first.isLessThan(second);
    }
}
