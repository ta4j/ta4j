/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.rules;

import org.ta4j.core.Indicator;
import org.ta4j.core.TradingRecord;
import org.ta4j.core.num.Num;

/**
 * Satisfied when the values of the {@link Indicator indicator} decrease within
 * the {@code barCount}. With the default strength of 1, all {@code barCount}
 * comparisons must show a strict decrease.
 *
 * <p>
 * This rule does not use the {@code tradingRecord}.
 */
public class IsFallingRule extends AbstractRule {

    /** The actual indicator */
    private final Indicator<Num> ref;

    /** The barCount */
    private final int barCount;

    /** The minimum required strength of the falling */
    private final double minStrength;
    private final transient TrendStrengthIndicator trend;

    /**
     * Constructor.
     *
     * @param ref      the indicator
     * @param barCount the time frame
     */
    public IsFallingRule(Indicator<Num> ref, int barCount) {
        this(ref, barCount, 1.0);
    }

    /**
     * Constructor.
     *
     * @param ref         the indicator
     * @param barCount    the time frame
     * @param minStrenght the minimum required falling strength (between '0' and
     *                    '1', e.g. '1' for strict falling)
     */
    public IsFallingRule(Indicator<Num> ref, int barCount, double minStrenght) {
        this.ref = ref;
        this.barCount = barCount;
        this.minStrength = Math.min(minStrenght, 1.0);
        this.trend = ref == null || ref.getBarSeries() == null ? null
                : new TrendStrengthIndicator(ref, barCount, false);
    }

    /** This rule does not use the {@code tradingRecord}. */
    @Override
    public boolean isSatisfied(int index, TradingRecord tradingRecord) {
        var series = ref.getBarSeries();
        int beginIndex = Math.max(0, series == null ? 0 : series.getBeginIndex());
        int start = Math.max(beginIndex, index - barCount + 1);
        int count;
        if (trend != null && barCount > 1 && start > beginIndex) {
            count = trend.count(index);
        } else {
            count = 0;
            for (int i = start; i <= index; i++) {
                if (ref.getValue(i).isLessThan(ref.getValue(Math.max(beginIndex, i - 1)))) {
                    count += 1;
                }
            }
        }

        double ratio = count / (double) barCount;

        final boolean satisfied = ratio >= minStrength;
        if (isTraceEnabled()) {
            traceIsSatisfied(index, satisfied,
                    traceContext("currentValue", ref.getValue(index), "previousValue",
                            ref.getValue(Math.max(beginIndex, index - 1)), "fallingCount", count, "barCount", barCount,
                            "ratio", ratio, "minStrength", minStrength, "windowStart", start, "windowEnd", index,
                            "reason", satisfied ? "fallingStrengthMet" : "fallingStrengthTooWeak"));
        }
        return satisfied;
    }
}
