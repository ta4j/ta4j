/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis.cost;

import java.util.Objects;
import org.ta4j.core.Position;
import org.ta4j.core.Trade;
import org.ta4j.core.Trade.TradeType;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * With this cost model, the trading costs for borrowing a position accrue
 * linearly on the entry trade value: {@code entry.getValue() * indexDistance
 * * feePerPeriod}. A period is one index step, not a calendar day. Later marks,
 * timestamps, weekends and holidays do not change that calculation. The caller
 * must supply a rate in these units; no annual-rate conversion is performed.
 *
 * <p>
 * A closed position uses its actual exit index. An open position uses the
 * supplied observation index and incurs no cost before its entry. Before entry
 * and for sides outside this model's applicability, a known entry price or
 * amount supplies the numeric zero independently of recorded transaction fees.
 * The price/amount overload returns zero because it cannot determine a holding
 * duration. Calendar/mark-based borrowing requires an explicitly supplied cost
 * model with the relevant historical inputs.
 *
 * <p>
 * By default borrowing costs apply to short positions only, preserving the
 * historical behavior. Use
 * {@link #LinearBorrowingCostModel(double, Applicability)} to apply borrowing
 * costs to long positions, or to both long and short positions.
 */
public class LinearBorrowingCostModel implements CostModel {

    /**
     * Defines which entry sides incur borrowing costs.
     *
     * @since 0.23.1
     */
    public enum Applicability {

        /**
         * Borrowing costs apply to short positions only.
         *
         * @since 0.23.1
         */
        SHORT_ONLY,

        /**
         * Borrowing costs apply to long positions only.
         *
         * @since 0.23.1
         */
        LONG_ONLY,

        /**
         * Borrowing costs apply to long and short positions.
         *
         * @since 0.23.1
         */
        BOTH
    }

    /** The slope of the linear model (fee per period). */
    private final double feePerPeriod;

    /** Which position sides incur borrowing costs. */
    private final Applicability applicability;

    /**
     * Constructor with {@code feePerPeriod * nPeriod}. Borrowing costs apply to
     * short positions only.
     *
     * @param feePerPeriod the coefficient (e.g. 0.0001 for 1bp per period)
     * @throws IllegalArgumentException if {@code feePerPeriod} is not finite
     */
    public LinearBorrowingCostModel(double feePerPeriod) {
        this(feePerPeriod, Applicability.SHORT_ONLY);
    }

    /**
     * Constructor with {@code feePerPeriod * nPeriod}.
     *
     * @param feePerPeriod  the coefficient (e.g. 0.0001 for 1bp per period)
     * @param applicability which position sides incur borrowing costs
     * @throws IllegalArgumentException if {@code feePerPeriod} is not finite
     * @since 0.23.1
     */
    public LinearBorrowingCostModel(double feePerPeriod, Applicability applicability) {
        this(new Config(feePerPeriod, applicability));
    }

    private LinearBorrowingCostModel(Config config) {
        this.feePerPeriod = config.feePerPeriod();
        this.applicability = config.applicability();
    }

    private record Config(double feePerPeriod, Applicability applicability) {

        private Config {
            if (!Double.isFinite(feePerPeriod)) {
                throw new IllegalArgumentException("feePerPeriod must be finite");
            }
            Objects.requireNonNull(applicability, "applicability must not be null");
        }
    }

    /**
     * @return always {@code 0}, as borrowing costs depend on borrowed period
     */
    @Override
    public Num calculate(Num price, Num amount) {
        return price.getNumFactory().zero();
    }

    /**
     * @return the borrowing cost of the closed {@code position}
     * @throws IllegalArgumentException if {@code position} is still open
     */
    @Override
    public Num calculate(Position position) {
        if (position.isOpened()) {
            throw new IllegalArgumentException(
                    "Position is not closed. Final index of observation needs to be provided.");
        }
        return position.isNew() ? NaN.NaN : calculate(position, position.getExit().getIndex());
    }

    /**
     * @return the borrowing cost of the {@code position}
     */
    @Override
    public Num calculate(Position position, int currentIndex) {
        Trade entryTrade = position.getEntry();
        if (entryTrade == null) {
            return NaN.NaN;
        }
        Trade exitTrade = position.getExit();
        Num zeroSource = entryTrade.getPricePerAsset();
        if (Num.isNaNOrNull(zeroSource)) {
            zeroSource = entryTrade.getAmount();
        }
        Num borrowingCost = Num.isNaNOrNull(zeroSource) ? NaN.NaN : zeroSource.getNumFactory().zero();

        if (entryTrade.getAmount() != null && appliesTo(entryTrade.getType())) {
            int tradingPeriods = 0;
            if (position.isClosed()) {
                tradingPeriods = exitTrade.getIndex() - entryTrade.getIndex();
            } else if (position.isOpened()) {
                if (currentIndex < entryTrade.getIndex()) {
                    return borrowingCost;
                }
                tradingPeriods = currentIndex - entryTrade.getIndex();
            }
            borrowingCost = getHoldingCostForPeriods(tradingPeriods, position.getEntry().getValue());
        }
        return borrowingCost;
    }

    private boolean appliesTo(TradeType tradeType) {
        return switch (applicability) {
        case BOTH -> true;
        case LONG_ONLY -> tradeType == TradeType.BUY;
        case SHORT_ONLY -> tradeType == TradeType.SELL;
        };
    }

    /**
     * @param tradingPeriods the number of periods
     * @param tradedValue    the value of the initial trading position of the trade
     * @return the absolute borrowing cost
     */
    private Num getHoldingCostForPeriods(int tradingPeriods, Num tradedValue) {
        return tradedValue.multipliedBy(tradedValue.getNumFactory()
                .numOf(tradingPeriods)
                .multipliedBy(tradedValue.getNumFactory().numOf(feePerPeriod)));
    }

    @Override
    public boolean equals(CostModel otherModel) {
        boolean equality = false;
        if (this.getClass().equals(otherModel.getClass())) {
            LinearBorrowingCostModel other = (LinearBorrowingCostModel) otherModel;
            equality = other.feePerPeriod == this.feePerPeriod && other.applicability == this.applicability;
        }
        return equality;
    }
}
