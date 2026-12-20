/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.elliott;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.ATRIndicator;
import org.ta4j.core.indicators.AbstractRecentSwingIndicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.IndicatorUtils;
import org.ta4j.core.indicators.RecentFractalSwingHighIndicator;
import org.ta4j.core.indicators.RecentFractalSwingLowIndicator;
import org.ta4j.core.indicators.RecentSwingIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.HighPriceIndicator;
import org.ta4j.core.indicators.helpers.LowPriceIndicator;
import org.ta4j.core.indicators.zigzag.RecentZigZagSwingHighIndicator;
import org.ta4j.core.indicators.zigzag.RecentZigZagSwingLowIndicator;
import org.ta4j.core.indicators.zigzag.ZigZagStateIndicator;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.Num;

/**
 * Detects Elliott swings (alternating pivots) based on confirmed swing highs
 * and lows.
 *
 * <p>
 * This indicator composes two {@link RecentSwingIndicator} instances: one that
 * reports swing highs and one that reports swing lows. Their confirmed swing
 * point indexes are merged into a single alternating pivot sequence, while
 * consecutive pivots of the same type are compressed by retaining the most
 * extreme pivot (higher highs, lower lows).
 *
 * <p>
 * Each result is a complete immutable historical snapshot. Unchanged swings and
 * their backing storage are shared between snapshots; reading later bars never
 * changes an earlier result.
 *
 * <p>
 * Ascending reads below the end of an unchanged series continue the pivots of
 * the previous read instead of merging every swing point again. This relies on
 * the price of a confirmed swing point staying the same while the series' bar
 * history revision does not change.
 *
 * <p>
 * For classic window-based swings use the fractal constructors (backed by
 * {@link RecentFractalSwingHighIndicator} and
 * {@link RecentFractalSwingLowIndicator}). For ZigZag-style swings share a
 * single {@link ZigZagStateIndicator} between high/low swing indicators or use
 * the {@link #zigZag(BarSeries, ElliottDegree)} helpers to avoid mismatched
 * swing state.
 *
 * <p>
 * Swing points are confirmed using lookforward bars, so results are delayed by
 * the chosen lookforward window. Account for this inherent confirmation delay
 * when using the swings in live or latency-sensitive workflows.
 *
 * <p>
 * Use this indicator as the canonical swing source for Elliott Wave analysis.
 * It powers {@link ElliottWaveFacade}, {@link ElliottPhaseIndicator}, and
 * {@link ElliottScenarioIndicator}.
 *
 * @since 0.22.0
 */
public class ElliottSwingIndicator extends CachedIndicator<List<ElliottSwing>> {

    private final RecentSwingIndicator swingHighIndicator;
    private final RecentSwingIndicator swingLowIndicator;
    private final ElliottDegree degree;
    private transient SwingHistory previousSwings = SwingHistory.EMPTY;
    /** The pivots behind {@link #previousSwings}, or {@code null}. */
    private transient PivotFold previousFold;

    /**
     * Builds a new indicator with identical lookback/forward lengths using
     * {@link HighPriceIndicator}/{@link LowPriceIndicator}.
     *
     * @param series source bar series
     * @param window number of bars to inspect before and after a pivot
     * @param degree swing degree metadata
     * @since 0.22.0
     */
    public ElliottSwingIndicator(final BarSeries series, final int window, final ElliottDegree degree) {
        this(validateInputs(fractalHigh(series, window, window, window), fractalLow(series, window, window, window),
                degree));
    }

    /**
     * Builds a new indicator using dedicated lookback/forward lengths using
     * {@link HighPriceIndicator}/{@link LowPriceIndicator}.
     *
     * @param series            source bar series
     * @param lookbackLength    bars inspected before a pivot candidate
     * @param lookforwardLength bars inspected after a pivot candidate
     * @param degree            swing degree metadata
     * @since 0.22.0
     */
    public ElliottSwingIndicator(final BarSeries series, final int lookbackLength, final int lookforwardLength,
            final ElliottDegree degree) {
        this(validateInputs(
                fractalHigh(series, lookbackLength, lookforwardLength, Math.min(lookbackLength, lookforwardLength)),
                fractalLow(series, lookbackLength, lookforwardLength, Math.min(lookbackLength, lookforwardLength)),
                degree));
    }

    /**
     * Builds a new indicator using dedicated lookback/forward lengths using
     * {@link HighPriceIndicator}/{@link LowPriceIndicator}.
     *
     * @param series            source bar series
     * @param lookbackLength    bars inspected before a pivot candidate
     * @param lookforwardLength bars inspected after a pivot candidate
     * @param allowedEqualBars  maximum additional equal-value bars in a flat
     *                          top/bottom plateau
     * @param degree            swing degree metadata
     * @since 0.22.0
     */
    public ElliottSwingIndicator(final BarSeries series, final int lookbackLength, final int lookforwardLength,
            final int allowedEqualBars, final ElliottDegree degree) {
        this(validateInputs(fractalHigh(series, lookbackLength, lookforwardLength, allowedEqualBars),
                fractalLow(series, lookbackLength, lookforwardLength, allowedEqualBars), degree));
    }

    /**
     * Builds a new indicator with identical lookback/forward lengths using the
     * provided value source.
     *
     * @param indicator indicator providing the values to analyse
     * @param window    number of bars to inspect before and after a pivot
     * @param degree    swing degree metadata
     * @since 0.22.0
     */
    public ElliottSwingIndicator(final Indicator<Num> indicator, final int window, final ElliottDegree degree) {
        this(validateInputs(fractalHigh(indicator, window, window, window),
                fractalLow(indicator, window, window, window), degree));
    }

    /**
     * Builds a new indicator using dedicated lookback/forward lengths and a custom
     * value source.
     *
     * @param indicator         indicator providing the values to analyse
     * @param lookbackLength    bars inspected before a pivot candidate
     * @param lookforwardLength bars inspected after a pivot candidate
     * @param degree            swing degree metadata
     * @since 0.22.0
     */
    public ElliottSwingIndicator(final Indicator<Num> indicator, final int lookbackLength, final int lookforwardLength,
            final ElliottDegree degree) {
        this(validateInputs(
                fractalHigh(indicator, lookbackLength, lookforwardLength, Math.min(lookbackLength, lookforwardLength)),
                fractalLow(indicator, lookbackLength, lookforwardLength, Math.min(lookbackLength, lookforwardLength)),
                degree));
    }

    /**
     * Builds a new indicator using dedicated lookback/forward lengths and a custom
     * value source.
     *
     * @param indicator         indicator providing the values to analyse
     * @param lookbackLength    bars inspected before a pivot candidate
     * @param lookforwardLength bars inspected after a pivot candidate
     * @param allowedEqualBars  maximum additional equal-value bars in a flat
     *                          top/bottom plateau
     * @param degree            swing degree metadata
     * @since 0.22.0
     */
    public ElliottSwingIndicator(final Indicator<Num> indicator, final int lookbackLength, final int lookforwardLength,
            final int allowedEqualBars, final ElliottDegree degree) {
        this(validateInputs(fractalHigh(indicator, lookbackLength, lookforwardLength, allowedEqualBars),
                fractalLow(indicator, lookbackLength, lookforwardLength, allowedEqualBars), degree));
    }

    /**
     * Builds a new indicator from supplied swing high/low detectors.
     *
     * @param swingHighIndicator confirmed swing high detector
     * @param swingLowIndicator  confirmed swing low detector
     * @param degree             swing degree metadata
     * @since 0.22.0
     */
    public ElliottSwingIndicator(final RecentSwingIndicator swingHighIndicator,
            final RecentSwingIndicator swingLowIndicator, final ElliottDegree degree) {
        this(validateInputs(swingHighIndicator, swingLowIndicator, degree));
    }

    private ElliottSwingIndicator(final ValidatedSwingInputs inputs) {
        super(inputs.series(), inputs.swingHighIndicator(), inputs.swingLowIndicator());
        this.swingHighIndicator = inputs.swingHighIndicator();
        this.swingLowIndicator = inputs.swingLowIndicator();
        this.degree = inputs.degree();
    }

    private static BarSeries requireSeries(final RecentSwingIndicator swingHighIndicator,
            final RecentSwingIndicator swingLowIndicator) {
        final BarSeries highSeries = swingHighIndicator.getBarSeries();
        final BarSeries lowSeries = swingLowIndicator.getBarSeries();
        if (!IndicatorUtils.isSameSeries(highSeries, lowSeries)) {
            throw new IllegalArgumentException("Swing indicators must share the same bar series instance");
        }
        return highSeries;
    }

    /**
     * Convenience factory for ZigZag-driven Elliott swings using a shared state
     * indicator.
     *
     * @param stateIndicator ZigZag state indicator providing swing indexes
     * @param price          price indicator used for retrieving swing values
     *                       (should typically match the price indicator used inside
     *                       {@code stateIndicator})
     * @param degree         swing degree metadata
     * @return Elliott swing indicator backed by ZigZag swings
     * @since 0.22.0
     */
    public static ElliottSwingIndicator zigZag(final ZigZagStateIndicator stateIndicator, final Indicator<Num> price,
            final ElliottDegree degree) {
        Objects.requireNonNull(stateIndicator, "stateIndicator");
        Objects.requireNonNull(price, "price");
        return new ElliottSwingIndicator(new RecentZigZagSwingHighIndicator(stateIndicator, price),
                new RecentZigZagSwingLowIndicator(stateIndicator, price), degree);
    }

    /**
     * Builds OHLC-aware ZigZag swings from the state's own high/low sources.
     *
     * @param stateIndicator shared ZigZag state and price sources
     * @param degree         swing degree metadata
     * @return OHLC-aware Elliott swing indicator
     * @since 0.22.9
     */
    public static ElliottSwingIndicator zigZag(final ZigZagStateIndicator stateIndicator, final ElliottDegree degree) {
        Objects.requireNonNull(stateIndicator, "stateIndicator");
        return new ElliottSwingIndicator(new RecentZigZagSwingHighIndicator(stateIndicator),
                new RecentZigZagSwingLowIndicator(stateIndicator), degree);
    }

    /**
     * Builds ZigZag-driven Elliott swings with dedicated high/low price sources.
     *
     * @param stateIndicator shared ZigZag state
     * @param highPrice      source used to price swing highs
     * @param lowPrice       source used to price swing lows
     * @param degree         swing degree metadata
     * @return OHLC-aware Elliott swing indicator
     * @since 0.22.9
     */
    public static ElliottSwingIndicator zigZag(final ZigZagStateIndicator stateIndicator,
            final Indicator<Num> highPrice, final Indicator<Num> lowPrice, final ElliottDegree degree) {
        Objects.requireNonNull(stateIndicator, "stateIndicator");
        Objects.requireNonNull(highPrice, "highPrice");
        Objects.requireNonNull(lowPrice, "lowPrice");
        return new ElliottSwingIndicator(new RecentZigZagSwingHighIndicator(stateIndicator, highPrice),
                new RecentZigZagSwingLowIndicator(stateIndicator, lowPrice), degree);
    }

    /**
     * Convenience factory for ZigZag-driven Elliott swings using close prices and
     * an ATR(14) reversal threshold.
     *
     * @param series source bar series
     * @param degree swing degree metadata
     * @return Elliott swing indicator backed by ZigZag swings
     * @since 0.22.0
     */
    public static ElliottSwingIndicator zigZag(final BarSeries series, final ElliottDegree degree) {
        Objects.requireNonNull(series, "series");
        final Indicator<Num> highPrice = new HighPriceIndicator(series);
        final Indicator<Num> lowPrice = new LowPriceIndicator(series);
        final Indicator<Num> reversal = new ATRIndicator(series, 14);
        return zigZag(new ZigZagStateIndicator(highPrice, lowPrice, reversal), highPrice, lowPrice, degree);
    }

    @Override
    public int getCountOfUnstableBars() {
        return Math.max(swingHighIndicator.getCountOfUnstableBars(), swingLowIndicator.getCountOfUnstableBars());
    }

    /**
     * Each value is the complete pivot list up to its index, and that list changes
     * when the swing trackers drop retained history after a head advance.
     *
     * @return {@code true}
     */
    @Override
    protected boolean requiresFullCacheInvalidationAfterHeadAdvance() {
        return true;
    }

    /**
     * Reading the bars in ascending order continues the pivots of the previous
     * calculation with the swing points confirmed since, instead of merging every
     * confirmed swing point again. The swing sources are then asked only for those
     * points; an {@link AbstractRecentSwingIndicator} finds them by binary search.
     * Every other read, and every read after the series' bar history changed,
     * merges the complete swing point lists.
     *
     * <p>
     * A fold is continued only when both swing sources are
     * {@link AbstractRecentSwingIndicator}s. Their confirmed points never gain an
     * earlier point while a later one stays: an earlier detection drops every later
     * point, which the continuation notices. Other {@link RecentSwingIndicator}
     * implementations give no such guarantee and are always merged completely.
     *
     * <p>
     * When the bar history changes during the calculation, the pivots are merged
     * completely again at the new revision. Only when the retries are exhausted is
     * the result empty and transient, so it is neither cached nor continued.
     */
    @Override
    protected synchronized List<ElliottSwing> calculate(final int index) {
        final BarSeries series = getBarSeries();
        PivotFold previousPivots = previousFold;
        previousFold = null;
        for (int attempt = 0;; attempt++) {
            if (seriesChangeRetriesExhausted(attempt)) {
                previousSwings = SwingHistory.EMPTY;
                return List.of();
            }
            if (series == null || index < series.getBeginIndex() || index > series.getEndIndex()) {
                previousSwings = SwingHistory.EMPTY;
                return List.of();
            }

            final long revision = series.getBarHistoryRevision();
            final int removedBarsCount = series.getRemovedBarsCount();
            final boolean continuable = revision >= 0L && swingHighIndicator instanceof AbstractRecentSwingIndicator
                    && swingLowIndicator instanceof AbstractRecentSwingIndicator;
            PivotFold fold = null;
            int firstChangedPivot = 0;
            if (continuable && previousPivots != null && previousPivots.revision == revision
                    && previousPivots.removedBarsCount == removedBarsCount && index > previousPivots.index) {
                firstChangedPivot = previousPivots.advance(index);
                if (firstChangedPivot >= 0) {
                    fold = previousPivots;
                }
            }
            // advance may have changed the fold, and a retry merges completely
            previousPivots = null;
            if (fold == null) {
                fold = new PivotFold(swingHighIndicator.getSwingPointIndexesUpTo(index),
                        swingLowIndicator.getSwingPointIndexesUpTo(index), index, revision, removedBarsCount);
                firstChangedPivot = 0;
            }
            if (revision >= 0L && (series.getBarHistoryRevision() != revision
                    || series.getRemovedBarsCount() != removedBarsCount)) {
                // The pivots may mix points and prices from before and after the change.
                continue;
            }
            final SwingHistory swings = swings(fold.pivots, firstChangedPivot);
            // The terminal bar may still change without a new revision, and a transient
            // read is no final answer: neither is continued later.
            if (continuable && index < series.getEndIndex() && !isResultTransient()) {
                previousFold = fold;
            }
            previousSwings = swings;
            return swings;
        }
    }

    /**
     * Builds the swings between the pivots, sharing the unchanged swings of the
     * previous result.
     *
     * @param firstChangedPivot pivots before this position are unchanged since the
     *                          previous result
     */
    private SwingHistory swings(final List<Pivot> pivots, final int firstChangedPivot) {
        if (pivots.size() < 2) {
            return SwingHistory.EMPTY;
        }
        final SwingHistory previous = previousSwings == null ? SwingHistory.EMPTY : previousSwings;
        final int swingCount = pivots.size() - 1;
        // A continued fold leaves the pivots before the first changed one, and so the
        // swings between them, as they were.
        int shared = Math.min(Math.max(0, firstChangedPivot - 1), Math.min(previous.size(), swingCount));
        while (shared < Math.min(previous.size(), swingCount)) {
            final ElliottSwing swing = previous.get(shared);
            final Pivot from = pivots.get(shared);
            final Pivot to = pivots.get(shared + 1);
            if (swing.fromIndex() != from.index || swing.toIndex() != to.index
                    || !samePrice(swing.fromPrice(), from.price) || !samePrice(swing.toPrice(), to.price)) {
                break;
            }
            shared++;
        }
        SwingHistory swings = previous.prefix(shared);
        for (int i = shared; i < swingCount; i++) {
            final Pivot from = pivots.get(i);
            final Pivot to = pivots.get(i + 1);
            swings = swings.append(new ElliottSwing(from.index, to.index, from.price, to.price, degree));
        }
        return swings;
    }

    /**
     * Numeric equality alone does not include a decimal price's arithmetic context.
     */
    private static boolean samePrice(final Num previous, final Num current) {
        return previous == current || previous.equals(current)
                && (!(previous instanceof DecimalNum previousDecimal) || current instanceof DecimalNum currentDecimal
                        && previousDecimal.getMathContext().equals(currentDecimal.getMathContext()));
    }

    /**
     * Returns the alternating pivot indexes used to build the swing list at the
     * requested index.
     *
     * @param index bar index
     * @return immutable pivot index list (alternating highs and lows)
     * @since 0.22.0
     */
    public List<Integer> getPivotIndexes(final int index) {
        final List<Pivot> pivots = new PivotFold(swingHighIndicator.getSwingPointIndexesUpTo(index),
                swingLowIndicator.getSwingPointIndexesUpTo(index), index, -1L, 0).pivots;
        if (pivots.isEmpty()) {
            return List.of();
        }
        final List<Integer> indexes = new ArrayList<>(pivots.size());
        for (Pivot pivot : pivots) {
            indexes.add(pivot.index);
        }
        return List.copyOf(indexes);
    }

    /**
     * @return swing high detector used for pivot collection
     * @since 0.22.0
     */
    public RecentSwingIndicator getSwingHighIndicator() {
        return swingHighIndicator;
    }

    /**
     * @return swing low detector used for pivot collection
     * @since 0.22.0
     */
    public RecentSwingIndicator getSwingLowIndicator() {
        return swingLowIndicator;
    }

    /**
     * @return degree metadata applied to generated swings
     * @since 0.22.0
     */
    public ElliottDegree getDegree() {
        return degree;
    }

    ElliottSwingIndicator copy() {
        return new ElliottSwingIndicator(swingHighIndicator, swingLowIndicator, degree);
    }

    /**
     * The alternating pivots of the swing points confirmed up to {@link #index}:
     * both point lists merged in index order, consecutive pivots of one type
     * compressed to the most extreme. The merge is a left fold, so a fold over
     * swing points that all lie after the consumed ones continues where it ended.
     */
    private final class PivotFold {

        private final List<Pivot> pivots;
        private final long revision;
        private final int removedBarsCount;
        private int index;
        /** The last consumed swing point index of each side, or -1. */
        private int lastHigh = -1;
        private int lastLow = -1;

        private PivotFold(final List<Integer> highs, final List<Integer> lows, final int index, final long revision,
                final int removedBarsCount) {
            this.pivots = new ArrayList<>(highs.size() + lows.size());
            this.index = index;
            this.revision = revision;
            this.removedBarsCount = removedBarsCount;
            merge(highs, 0, lows, 0);
        }

        /**
         * Folds in the swing points confirmed after {@link #index} up to
         * {@code newIndex}.
         *
         * @return the position of the first changed pivot, or {@code -1} when the
         *         points no longer continue the consumed ones (a consumed point was
         *         dropped, or a new point lies before a consumed one): the pivots must
         *         then be merged again from the complete lists
         */
        private int advance(final int newIndex) {
            final List<Integer> highs = swingHighIndicator.getSwingPointIndexesBetween(Math.max(lastHigh, 0), newIndex);
            final List<Integer> lows = swingLowIndicator.getSwingPointIndexesBetween(Math.max(lastLow, 0), newIndex);
            final int firstHigh = lastHigh < 0 ? 0 : 1;
            final int firstLow = lastLow < 0 ? 0 : 1;
            if (lastHigh >= 0 && (highs.isEmpty() || highs.get(0) != lastHigh)
                    || lastLow >= 0 && (lows.isEmpty() || lows.get(0) != lastLow)) {
                return -1;
            }
            // A consumed point that was dropped and confirmed again later carries a new
            // confirmation index, and the points dropped with it are gone.
            if (!stillConfirmed(swingHighIndicator, lastHigh) || !stillConfirmed(swingLowIndicator, lastLow)) {
                return -1;
            }
            final int consumed = Math.max(lastHigh, lastLow);
            if (firstHigh < highs.size() && highs.get(firstHigh) <= consumed
                    || firstLow < lows.size() && lows.get(firstLow) <= consumed) {
                return -1;
            }
            final int firstChanged = Math.max(0, pivots.size() - 1);
            merge(highs, firstHigh, lows, firstLow);
            index = newIndex;
            return firstChanged;
        }

        /**
         * Whether a consumed swing point is still confirmed as of {@link #index}, the
         * index it was consumed at.
         */
        private boolean stillConfirmed(final RecentSwingIndicator source, final int consumedPoint) {
            if (consumedPoint < 0) {
                return true;
            }
            final List<Integer> confirmed = source.getSwingPointIndexesBetween(consumedPoint, index);
            return !confirmed.isEmpty() && confirmed.get(0) == consumedPoint;
        }

        private void merge(final List<Integer> highs, final int firstHigh, final List<Integer> lows,
                final int firstLow) {
            int highPointer = firstHigh;
            int lowPointer = firstLow;

            while (highPointer < highs.size() || lowPointer < lows.size()) {
                final int highIndex = highPointer < highs.size() ? highs.get(highPointer) : Integer.MAX_VALUE;
                final int lowIndex = lowPointer < lows.size() ? lows.get(lowPointer) : Integer.MAX_VALUE;

                if (highIndex == lowIndex) {
                    final Num highPrice = swingHighIndicator.getPriceIndicator().getValue(highIndex);
                    final Num lowPrice = swingLowIndicator.getPriceIndicator().getValue(lowIndex);

                    final PivotType chosen;
                    if (pivots.isEmpty()) {
                        if (Num.isNaNOrNull(highPrice)) {
                            chosen = PivotType.LOW;
                        } else if (Num.isNaNOrNull(lowPrice)) {
                            chosen = PivotType.HIGH;
                        } else {
                            chosen = !highPrice.isLessThan(lowPrice) ? PivotType.HIGH : PivotType.LOW;
                        }
                    } else {
                        chosen = pivots.get(pivots.size() - 1).type.opposite();
                    }

                    if (chosen == PivotType.HIGH) {
                        absorbPivot(new Pivot(highIndex, highPrice, PivotType.HIGH));
                    } else {
                        absorbPivot(new Pivot(lowIndex, lowPrice, PivotType.LOW));
                    }
                    lastHigh = highIndex;
                    lastLow = lowIndex;
                    highPointer++;
                    lowPointer++;
                    continue;
                }

                if (highIndex < lowIndex) {
                    absorbPivot(new Pivot(highIndex, swingHighIndicator.getPriceIndicator().getValue(highIndex),
                            PivotType.HIGH));
                    lastHigh = highIndex;
                    highPointer++;
                } else {
                    absorbPivot(new Pivot(lowIndex, swingLowIndicator.getPriceIndicator().getValue(lowIndex),
                            PivotType.LOW));
                    lastLow = lowIndex;
                    lowPointer++;
                }
            }
        }

        private void absorbPivot(final Pivot pivot) {
            if (pivot == null || Num.isNaNOrNull(pivot.price)) {
                return;
            }
            if (pivots.isEmpty()) {
                pivots.add(pivot);
                return;
            }
            final Pivot last = pivots.get(pivots.size() - 1);
            if (last.type == pivot.type) {
                if (pivot.type == PivotType.HIGH && !pivot.price.isLessThan(last.price)) {
                    pivots.set(pivots.size() - 1, pivot);
                } else if (pivot.type == PivotType.LOW && !pivot.price.isGreaterThan(last.price)) {
                    pivots.set(pivots.size() - 1, pivot);
                }
                return;
            }
            pivots.add(pivot);
        }
    }

    private static RecentSwingIndicator fractalHigh(final BarSeries series, final int lookbackLength,
            final int lookforwardLength, final int allowedEqualBars) {
        Objects.requireNonNull(series, "series");
        return fractalHigh(new HighPriceIndicator(series), lookbackLength, lookforwardLength, allowedEqualBars);
    }

    private static RecentSwingIndicator fractalLow(final BarSeries series, final int lookbackLength,
            final int lookforwardLength, final int allowedEqualBars) {
        Objects.requireNonNull(series, "series");
        return fractalLow(new LowPriceIndicator(series), lookbackLength, lookforwardLength, allowedEqualBars);
    }

    private static RecentSwingIndicator fractalHigh(final Indicator<Num> indicator, final int lookbackLength,
            final int lookforwardLength, final int allowedEqualBars) {
        Objects.requireNonNull(indicator, "indicator");
        if (lookbackLength < 1 || lookforwardLength < 1) {
            throw new IllegalArgumentException("Window lengths must be positive");
        }
        if (allowedEqualBars < 0) {
            throw new IllegalArgumentException("allowedEqualBars must be non-negative");
        }
        return new RecentFractalSwingHighIndicator(indicator, lookbackLength, lookforwardLength, allowedEqualBars);
    }

    private static RecentSwingIndicator fractalLow(final Indicator<Num> indicator, final int lookbackLength,
            final int lookforwardLength, final int allowedEqualBars) {
        Objects.requireNonNull(indicator, "indicator");
        if (lookbackLength < 1 || lookforwardLength < 1) {
            throw new IllegalArgumentException("Window lengths must be positive");
        }
        if (allowedEqualBars < 0) {
            throw new IllegalArgumentException("allowedEqualBars must be non-negative");
        }
        return new RecentFractalSwingLowIndicator(indicator, lookbackLength, lookforwardLength, allowedEqualBars);
    }

    private static ValidatedSwingInputs validateInputs(final RecentSwingIndicator swingHighIndicator,
            final RecentSwingIndicator swingLowIndicator, final ElliottDegree degree) {
        final RecentSwingIndicator validatedSwingHighIndicator = Objects.requireNonNull(swingHighIndicator,
                "swingHighIndicator");
        final RecentSwingIndicator validatedSwingLowIndicator = Objects.requireNonNull(swingLowIndicator,
                "swingLowIndicator");
        final ElliottDegree validatedDegree = Objects.requireNonNull(degree, "degree");
        final BarSeries series = requireSeries(validatedSwingHighIndicator, validatedSwingLowIndicator);
        return new ValidatedSwingInputs(validatedSwingHighIndicator, validatedSwingLowIndicator, validatedDegree,
                series);
    }

    /**
     * Persistent radix tree: each changed swing copies only its path, not the
     * complete history. Prefixes prune their discarded suffix so out-of-order reads
     * and corrections do not retain obsolete future swings.
     */
    private static final class SwingHistory extends AbstractList<ElliottSwing> implements RandomAccess {

        private static final int BITS = 5;
        private static final int WIDTH = 1 << BITS;
        private static final int MASK = WIDTH - 1;
        private static final SwingHistory EMPTY = new SwingHistory(0, 0, new Object[WIDTH]);

        private final int size;
        private final int shift;
        private final Object[] root;

        private SwingHistory(final int size, final int shift, final Object[] root) {
            this.size = size;
            this.shift = shift;
            this.root = root;
        }

        @Override
        public ElliottSwing get(final int index) {
            Objects.checkIndex(index, size);
            Object[] node = root;
            for (int level = shift; level > 0; level -= BITS) {
                node = (Object[]) node[(index >>> level) & MASK];
            }
            return (ElliottSwing) node[index & MASK];
        }

        @Override
        public int size() {
            return size;
        }

        private SwingHistory append(final ElliottSwing swing) {
            if (size == 1L << (shift + BITS)) {
                final Object[] expanded = new Object[WIDTH];
                expanded[0] = root;
                expanded[1] = updated(null, shift, size, swing);
                return new SwingHistory(size + 1, shift + BITS, expanded);
            }
            return new SwingHistory(size + 1, shift, updated(root, shift, size, swing));
        }

        private SwingHistory prefix(final int length) {
            if (length == size) {
                return this;
            }
            if (length == 0) {
                return EMPTY;
            }
            Object[] prefixRoot = root;
            int prefixShift = shift;
            while (prefixShift > 0 && length <= 1L << prefixShift) {
                prefixRoot = (Object[]) prefixRoot[0];
                prefixShift -= BITS;
            }
            return new SwingHistory(length, prefixShift, pruned(prefixRoot, prefixShift, length - 1));
        }

        private static Object[] updated(final Object[] node, final int level, final int index,
                final ElliottSwing swing) {
            final Object[] copy = node == null ? new Object[WIDTH] : node.clone();
            final int slot = (index >>> level) & MASK;
            copy[slot] = level == 0 ? swing : updated((Object[]) copy[slot], level - BITS, index, swing);
            return copy;
        }

        private static Object[] pruned(final Object[] node, final int level, final int lastIndex) {
            final long capacity = 1L << (level + BITS);
            if ((lastIndex + 1L) % capacity == 0) {
                return node;
            }
            final Object[] copy = node.clone();
            final int slot = (lastIndex >>> level) & MASK;
            Arrays.fill(copy, slot + 1, WIDTH, null);
            if (level > 0) {
                copy[slot] = pruned((Object[]) copy[slot], level - BITS, lastIndex);
            }
            return copy;
        }
    }

    private enum PivotType {
        HIGH, LOW;

        private PivotType opposite() {
            return this == HIGH ? LOW : HIGH;
        }
    }

    private record Pivot(int index, Num price, PivotType type) {
    }

    private record ValidatedSwingInputs(RecentSwingIndicator swingHighIndicator, RecentSwingIndicator swingLowIndicator,
            ElliottDegree degree, BarSeries series) {
    }
}
