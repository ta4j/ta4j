/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis.cost;

import java.util.List;
import org.ta4j.core.Position;
import org.ta4j.core.Trade;
import org.ta4j.core.TradeFill;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;

/**
 * Cost model that uses recorded trade costs (fees) instead of recomputing them.
 *
 * <p>
 * Indexed calculations include only entry and exit fill fees at or before the
 * observation index, using the numeric precision of the visible execution
 * prices, amounts and fees. An unknown fee affects the result only when its
 * fill is visible. Once all fills of a trade are visible, its full cost is
 * preserved. Raw recorded fills establish visibility without allocating modeled
 * fees. A legacy trade exposing only exported fills retains its full-window
 * cost, but its partial-window cost is undefined when recorded fees are
 * unavailable.
 * </p>
 *
 * @since 0.22.2
 */
public final class RecordedTradeCostModel implements CostModel {

    /** Shared instance. */
    public static final RecordedTradeCostModel INSTANCE = new RecordedTradeCostModel();

    private RecordedTradeCostModel() {
    }

    @Override
    public Num calculate(Position position, int finalIndex) {
        Trade entry = position == null ? null : position.getEntry();
        Trade exit = position == null ? null : position.getExit();
        Num zero = zeroFor(entry, exit);
        if (entry == null) {
            return zero;
        }
        Num total = visibleTradeCost(entry, finalIndex);
        if (exit != null && exit.getIndex() <= finalIndex) {
            total = total.plus(visibleTradeCost(exit, finalIndex));
        }
        return total;
    }

    @Override
    public Num calculate(Position position) {
        Trade entry = position == null ? null : position.getEntry();
        Trade exit = position == null ? null : position.getExit();
        Num zero = zeroFor(entry, exit);
        if (entry == null) {
            return zero;
        }
        if (exit == null) {
            return entry.getCost();
        }
        return entry.getCost().plus(exit.getCost());
    }

    @Override
    public Num calculate(Num price, Num amount) {
        return price == null ? DoubleNumFactory.getInstance().zero() : price.getNumFactory().zero();
    }

    @Override
    public boolean equals(CostModel otherModel) {
        return otherModel instanceof RecordedTradeCostModel;
    }

    private static Num visibleTradeCost(Trade trade, int finalIndex) {
        List<TradeFill> recordedFills = trade.getRecordedFills();
        if (trade.getIndex() > finalIndex) {
            return numericZero(trade, recordedFills);
        }
        List<TradeFill> fills = recordedFills;
        if (fills == null) {
            try {
                // Legacy exports establish visibility only; their fees may be modeled.
                fills = trade.getFills();
            } catch (ArithmeticException e) {
                return NaN.NaN;
            }
        }
        if (fills == null) {
            return NaN.NaN;
        }
        int lastFillIndex = trade.getIndex();
        for (TradeFill fill : fills) {
            lastFillIndex = Math.max(lastFillIndex, fill.index());
        }
        if (lastFillIndex <= finalIndex) {
            return trade.getCost();
        }
        if (recordedFills == null) {
            return NaN.NaN;
        }
        Num visible = null;
        for (TradeFill fill : recordedFills) {
            if (fill.index() <= finalIndex) {
                visible = mergeExecutionZero(visible, fill.price());
                visible = mergeExecutionZero(visible, fill.amount());
            }
        }
        for (TradeFill fill : recordedFills) {
            if (fill.index() <= finalIndex && fill.fee() != null) {
                visible = visible == null ? fill.fee() : visible.plus(fill.fee());
            }
        }
        return visible == null ? numericZero(trade, recordedFills) : visible;
    }

    /**
     * Reproduces the numeric factory of a visible prefix's aggregate execution
     * price without computing the weighted average (which may require rounding).
     * Unknown execution values on custom trades do not erase recorded fees.
     */
    private static Num mergeExecutionZero(Num accumulated, Num value) {
        if (!isKnown(value)) {
            return accumulated;
        }
        Num zero = value.getNumFactory().zero();
        return accumulated == null ? zero : accumulated.plus(zero);
    }

    /**
     * Returns a zero that does not depend on unknown values. Uses the recorded
     * cost's factory when the cost is known, otherwise the first known price,
     * amount or fill value. Falls back to the cost's factory when nothing is known.
     */
    private static Num numericZero(Trade trade, List<TradeFill> recordedFills) {
        Num cost = trade.getCost();
        if (isKnown(cost)) {
            return cost.getNumFactory().zero();
        }
        if (isKnown(trade.getPricePerAsset())) {
            return trade.getPricePerAsset().getNumFactory().zero();
        }
        if (isKnown(trade.getAmount())) {
            return trade.getAmount().getNumFactory().zero();
        }
        if (recordedFills != null) {
            for (TradeFill fill : recordedFills) {
                if (isKnown(fill.fee())) {
                    return fill.fee().getNumFactory().zero();
                }
                if (isKnown(fill.price())) {
                    return fill.price().getNumFactory().zero();
                }
            }
        }
        return cost.getNumFactory().zero();
    }

    private static boolean isKnown(Num value) {
        return value != null && !value.isNaN();
    }

    private Num zeroFor(Trade entry, Trade exit) {
        if (entry != null) {
            return entry.getCost().getNumFactory().zero();
        }
        if (exit != null) {
            return exit.getCost().getNumFactory().zero();
        }
        return DoubleNumFactory.getInstance().zero();
    }
}
