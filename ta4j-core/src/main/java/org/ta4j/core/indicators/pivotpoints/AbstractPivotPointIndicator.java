/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.pivotpoints;

import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.List;

import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.RecursiveCachedIndicator;
import org.ta4j.core.num.Num;

/**
 * Abstract base class for pivot point indicators that calculate pivot points
 * based on time periods.
 * <p>
 * This class provides common functionality for determining which bars belong to
 * the previous period (day, week, month, year) based on the configured
 * {@link TimeLevel}.
 *
 * @since 0.20
 */
public abstract class AbstractPivotPointIndicator extends CachedIndicator<Num> {

    /** The time level for pivot calculation. */
    protected final TimeLevel timeLevel;

    /** Index of the first bar of each bar's period. */
    private final transient PeriodStartIndicator periodStart;

    /**
     * Constructor.
     *
     * @param series    the bar series with adequate endTime of each bar for the
     *                  given time level
     * @param timeLevel the corresponding {@link TimeLevel} for pivot calculation
     * @since 0.20
     */
    protected AbstractPivotPointIndicator(BarSeries series, TimeLevel timeLevel) {
        super(series);
        this.timeLevel = timeLevel;
        this.periodStart = new PeriodStartIndicator(series);
    }

    @Override
    protected Num calculate(int index) {
        // all bars of a period share the previous period and therefore the pivot
        int firstIndex = firstIndexOfPeriod(index);
        return firstIndex < index ? getValue(firstIndex) : calcPivotPoint(getBarsOfPreviousPeriod(index));
    }

    /**
     * Returns the index of the first retained bar in the period of the given bar.
     * Every value that depends only on the previous period is the same for all bars
     * from that index on.
     *
     * @param index index of the current bar
     * @return the first index of its period, or {@code index} for bar-based pivots
     */
    final int firstIndexOfPeriod(int index) {
        if (timeLevel == TimeLevel.BARBASED) {
            return index;
        }
        // the start of a period may have been evicted since it was cached
        return Math.max(periodStart.getValue(index), getBarSeries().getBeginIndex());
    }

    @Override
    public int getCountOfUnstableBars() {
        return 0;
    }

    /**
     * Calculates the pivot point value from the bars of the previous period.
     * <p>
     * The result is reused for every bar of the current period, so it must depend
     * only on the given bars.
     *
     * @param barsOfPreviousPeriod list of bar indices from the previous period
     * @return the calculated pivot point value, or NaN if the list is empty
     * @since 0.20
     */
    protected abstract Num calcPivotPoint(List<Integer> barsOfPreviousPeriod);

    /**
     * Calculates the indices of the bars of the previous period.
     *
     * @param index index of the current bar
     * @return list of indices of the bars of the previous period
     * @since 0.20
     */
    public List<Integer> getBarsOfPreviousPeriod(int index) {
        List<Integer> previousBars = new ArrayList<>();

        if (timeLevel == TimeLevel.BARBASED) {
            previousBars.add(Math.max(0, index - 1));
            return previousBars;
        }
        if (index <= getBarSeries().getBeginIndex()) {
            return previousBars;
        }

        final Bar currentBar = getBarSeries().getBar(index);

        int lastIndexBeforePeriod = firstIndexOfPeriod(index) - 1;
        if (lastIndexBeforePeriod < getBarSeries().getBeginIndex()
                || getPeriod(getBarSeries().getBar(lastIndexBeforePeriod)) != getPreviousPeriod(currentBar,
                        lastIndexBeforePeriod)) {
            return previousBars;
        }
        // latest bar first, including the bar at beginIndex if it belongs to the period
        int firstIndexOfPreviousPeriod = firstIndexOfPeriod(lastIndexBeforePeriod);
        for (int i = lastIndexBeforePeriod; i >= firstIndexOfPreviousPeriod; i--) {
            previousBars.add(i);
        }
        return previousBars;
    }

    /**
     * Gets the period identifier for the given bar based on the configured time
     * level.
     *
     * @param bar the bar to get the period for
     * @return the period identifier (day of year, week number, month, or year)
     * @since 0.20
     */
    protected long getPeriod(Bar bar) {
        var zonedEndTime = bar.getZonedEndTime();
        switch (timeLevel) {
        case DAY:
            return zonedEndTime.getDayOfYear();
        case WEEK:
            return zonedEndTime.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        case MONTH:
            return zonedEndTime.getMonthValue();
        default: // YEAR
            return zonedEndTime.getYear();
        }
    }

    /**
     * Gets the previous period identifier for the given bar based on the configured
     * time level.
     *
     * @param bar                the current bar
     * @param indexOfPreviousBar the index of the previous bar to check
     * @return the previous period identifier
     * @since 0.20
     */
    protected long getPreviousPeriod(Bar bar, int indexOfPreviousBar) {
        var zonedEndTime = bar.getZonedEndTime();
        switch (timeLevel) {
        case DAY: // return previous day
            if (indexOfPreviousBar >= getBarSeries().getBeginIndex()) {
                // the previous bar's day skips weekends and holidays, also across a year
                // boundary, where the day of year restarts
                return getPeriod(getBarSeries().getBar(indexOfPreviousBar));
            }
            return zonedEndTime.minusDays(1).getDayOfYear();
        case WEEK: // return previous week
            return zonedEndTime.minusWeeks(1).get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        case MONTH: // return previous month
            return zonedEndTime.minusMonths(1).getMonthValue();
        default: // return previous year
            return zonedEndTime.minusYears(1).getYear();
        }
    }

    /**
     * A head advance can truncate the first retained calendar period and thereby
     * change pivot values in both that period and the following period. The second
     * following period reads only the intact following period, so its cached values
     * remain valid. Bar-based pivots only read the preceding bar.
     *
     * @param firstRetainedIndex the first series index that remains available
     * @return the first cache index independent of evicted bars
     */
    @Override
    protected int minimumCacheableIndexAfterHeadAdvance(int firstRetainedIndex) {
        if (timeLevel == TimeLevel.BARBASED) {
            return firstRetainedIndex == Integer.MAX_VALUE ? Integer.MAX_VALUE : firstRetainedIndex + 1;
        }
        return firstIndexAfterAffectedCalendarPeriods(firstRetainedIndex);
    }

    /**
     * When the period following the truncated one contains the latest bar, the
     * pivot values still being appended are rebaselined against the truncated
     * period. Declaring that as an explicit full invalidation resets recursive
     * consumers, which cannot continue a chain across the changed values; earlier
     * affected periods only re-evaluate values a consumer already read.
     *
     * @return {@code true} when the affected calendar periods reach the latest bar
     */
    @Override
    protected boolean requiresFullCacheInvalidationAfterHeadAdvance() {
        int firstRetainedIndex = getBarSeries().getBeginIndex();
        if (timeLevel == TimeLevel.BARBASED || firstRetainedIndex < 0) {
            return false;
        }
        return firstIndexAfterAffectedCalendarPeriods(firstRetainedIndex) == Integer.MAX_VALUE;
    }

    private int firstIndexAfterAffectedCalendarPeriods(int firstRetainedIndex) {
        int endIndex = getBarSeries().getEndIndex();
        if (firstRetainedIndex >= endIndex) {
            return Integer.MAX_VALUE;
        }
        int index = firstRetainedIndex;
        long firstPeriod = getPeriod(getBarSeries().getBar(index));
        while (index < endIndex && getPeriod(getBarSeries().getBar(index + 1)) == firstPeriod) {
            index++;
        }
        if (index == endIndex) {
            return Integer.MAX_VALUE;
        }
        index++;
        long followingPeriod = getPeriod(getBarSeries().getBar(index));
        while (index < endIndex && getPeriod(getBarSeries().getBar(index + 1)) == followingPeriod) {
            index++;
        }
        return index == endIndex ? Integer.MAX_VALUE : index + 1;
    }

    /**
     * Carries the first index of a period from bar to bar, so that finding it does
     * not walk back over the period for every bar.
     */
    private final class PeriodStartIndicator extends RecursiveCachedIndicator<Integer> {

        private PeriodStartIndicator(BarSeries series) {
            super(series);
        }

        @Override
        protected Integer calculate(int index) {
            BarSeries series = getBarSeries();
            if (index <= series.getBeginIndex()
                    || getPeriod(series.getBar(index - 1)) != getPeriod(series.getBar(index))) {
                return index;
            }
            return getValue(index - 1);
        }

        @Override
        public int getCountOfUnstableBars() {
            return 0;
        }
    }
}
