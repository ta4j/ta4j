/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.criteria;

import org.ta4j.core.*;
import org.ta4j.core.num.DoubleNum;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

import java.math.BigDecimal;
import java.util.ConcurrentModificationException;
import java.util.List;

/**
 * Analysis criterion that returns the cost basis of the open position.
 *
 * <p>
 * This returns the current open position's entry value plus entry transaction
 * cost. Returns zero when no open position exists.
 * </p>
 *
 * <p>
 * For aggregate entries composed of multiple fills, only fills at or before the
 * evaluated index contribute to the cost basis. When all fills are visible, the
 * configured transaction-cost model's total is used; for a partial window, the
 * recorded fees of the visible fills are summed.
 * </p>
 *
 * @since 0.22.2
 */
public class OpenPositionCostBasisCriterion extends AbstractAnalysisCriterion {

    private static final int MAX_ATTEMPTS = 8;

    @Override
    public Num calculate(BarSeries series, Position position) {
        return calculateAt(series, position, series.getEndIndex());
    }

    @Override
    public Num calculate(BarSeries series, TradingRecord tradingRecord) {
        int finalIndex = Math.min(series.getEndIndex(), tradingRecord.getEndIndex(series));
        Num totalCostBasis = series.numFactory().zero();
        for (Position position : tradingRecord.getPositions()) {
            if (isOpenAt(position, finalIndex)) {
                totalCostBasis = totalCostBasis.plus(calculateAt(series, position, finalIndex));
            }
        }
        for (Position openLot : OpenPositionUnrealizedProfitCriterion.openLots(tradingRecord)) {
            if (isOpenAt(openLot, finalIndex)) {
                totalCostBasis = totalCostBasis.plus(calculateAt(series, openLot, finalIndex));
            }
        }
        return totalCostBasis;
    }

    private Num calculateAt(BarSeries series, Position position, int finalIndex) {
        NumFactory factory = series.numFactory();
        int initialBeginIndex = series.getBeginIndex();
        if (finalIndex < series.getBeginIndex() || !isOpenAt(position, finalIndex)) {
            return factory.zero();
        }
        Trade entry = position.getEntry();

        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            try {
                return series.withReadLock(() -> {
                    int currentBeginIndex = series.getBeginIndex();
                    if (finalIndex < currentBeginIndex) {
                        if (currentBeginIndex != initialBeginIndex) {
                            throw new ConcurrentModificationException(
                                    "Bar series '" + series.getName() + "' changed during calculation");
                        }
                        return factory.zero();
                    }

                    List<TradeFill> recordedFills;
                    try {
                        recordedFills = entry.getRecordedFills();
                    } catch (ConcurrentModificationException e) {
                        throw e;
                    } catch (RuntimeException e) {
                        recordedFills = null;
                    }

                    if (recordedFills == null) {
                        List<TradeFill> exportedFills = entry.getFills();
                        if (exportedFills == null
                                || exportedFills.stream().allMatch(f -> f.index() < 0 || f.index() <= finalIndex)) {
                            return fullWindowCostBasis(series, entry, factory);
                        }
                        return NaN.NaN;
                    }

                    boolean allFillsDeferred = recordedFills.stream().allMatch(f -> f.index() < 0);
                    if (recordedFills.isEmpty() || allFillsDeferred) {
                        return fullWindowCostBasis(series, entry, factory);
                    }

                    List<TradeFill> visibleFills = recordedFills.stream()
                            .filter(f -> f.index() < 0 || f.index() <= finalIndex)
                            .toList();
                    if (visibleFills.isEmpty()) {
                        return factory.zero();
                    }

                    if (visibleFills.size() == recordedFills.size()) {
                        return fullWindowCostBasis(series, entry, factory);
                    }

                    BigDecimal entryCost = BigDecimal.ZERO;
                    try {
                        for (TradeFill fill : visibleFills) {
                            Num priceValue = Num.isNaNOrNull(fill.price()) && fill.index() <= series.getEndIndex()
                                    ? series.getBar(Math.max(fill.index(), series.getBeginIndex())).getClosePrice()
                                    : fill.price();

                            BigDecimal price = new BigDecimal(priceValue.getDelegate().toString());
                            BigDecimal amount = new BigDecimal(fill.amount().getDelegate().toString());
                            BigDecimal fee = new BigDecimal(fill.fee().getDelegate().toString());
                            entryCost = entryCost.add(price.multiply(amount).add(fee));
                        }
                    } catch (ConcurrentModificationException e) {
                        throw e;
                    } catch (RuntimeException e) {
                        return NaN.NaN;
                    }

                    try {
                        Num converted = factory.numOf(entryCost);
                        if (Num.isNaNOrNull(converted)) {
                            return NaN.NaN;
                        }
                        if (converted instanceof DoubleNum doubleNum) {
                            double value = doubleNum.doubleValue();
                            if (!Double.isFinite(value) || (value == 0.0 && entryCost.signum() != 0)) {
                                return NaN.NaN;
                            }
                        }
                        return converted;
                    } catch (ArithmeticException e) {
                        return NaN.NaN;
                    }
                });
            } catch (ConcurrentModificationException e) {
                if (attempt == MAX_ATTEMPTS - 1) {
                    throw e;
                }
            }
        }
        throw new ConcurrentModificationException("Bar series '" + series.getName()
                + "' evicted or changed the analysis window during each of " + MAX_ATTEMPTS + " attempts");
    }

    private boolean isOpenAt(Position position, int finalIndex) {
        if (position == null || position.getEntry() == null || position.getEntry().getIndex() > finalIndex) {
            return false;
        }
        return position.getExit() == null || position.getExit().getIndex() > finalIndex;
    }

    @Override
    public boolean betterThan(Num v1, Num v2) {
        return v1.isLessThan(v2);
    }

    private Num toSeriesNum(NumFactory factory, Num value) {
        if (value == null) {
            return factory.zero();
        }
        if (value.isNaN()) {
            return NaN.NaN;
        }
        return factory.numOf(value.getDelegate());
    }

    private Num fullWindowCostBasis(BarSeries series, Trade entry, NumFactory factory) {
        Num entryPrice = entry.getPricePerAsset(series);
        Num entryCost = entryPrice.multipliedBy(entry.getAmount()).plus(entry.getCost());
        return toSeriesNum(factory, entryCost);
    }
}
