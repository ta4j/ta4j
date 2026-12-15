/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.supportresistance;

import static org.ta4j.core.num.NaN.NaN;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * Base class for support and resistance indicators that tally bounce-offs at
 * turning points.
 *
 * <p>
 * A bounce is recorded whenever the price direction flips (up-to-down or
 * down-to-up). The class groups these turning-point prices into configurable
 * buckets and returns the representative price of the most frequent bucket.
 *
 * @since 0.22.3
 */
public abstract class AbstractBounceCountIndicator extends CachedIndicator<Num> {

    private final Indicator<Num> priceIndicator;
    private final int lookbackCount;
    private final Num bucketSize;
    private transient Map<Integer, Integer> bounceIndexCache;
    private transient int lastPrunedCacheBeginIndex;
    /**
     * Running tally of the full-history mode ({@code lookbackCount <= 0}): every
     * value there tallies the same bars from the first retained bar on, so the next
     * value only has to add the bars after the last one counted. Guarded by
     * {@code this}.
     */
    private transient Tally fullHistoryTally;

    /**
     * Constructor using {@link ClosePriceIndicator}.
     *
     * @param series     the backing bar series
     * @param bucketSize the absolute bucket size for grouping bounce prices
     * @since 0.22.3
     */
    protected AbstractBounceCountIndicator(BarSeries series, Num bucketSize) {
        this(validatedSeriesConfig(series, bucketSize));
    }

    /**
     * Constructor using a custom price indicator.
     *
     * @param priceIndicator the price indicator to analyse
     * @param bucketSize     the absolute bucket size for grouping bounce prices
     * @since 0.22.3
     */
    protected AbstractBounceCountIndicator(Indicator<Num> priceIndicator, Num bucketSize) {
        this(validatedConfig(priceIndicator, 0, bucketSize));
    }

    /**
     * Constructor with full configuration.
     *
     * @param priceIndicator the price indicator to analyse
     * @param lookbackCount  the number of bars to evaluate (non-positive for the
     *                       full history)
     * @param bucketSize     the absolute bucket size for grouping bounce prices
     * @since 0.22.3
     */
    protected AbstractBounceCountIndicator(Indicator<Num> priceIndicator, int lookbackCount, Num bucketSize) {
        this(validatedConfig(priceIndicator, lookbackCount, bucketSize));
    }

    private AbstractBounceCountIndicator(Config config) {
        super(config.priceIndicator());
        this.priceIndicator = config.priceIndicator();
        this.lookbackCount = config.lookbackCount();
        this.bucketSize = config.bucketSize();
        this.bounceIndexCache = new ConcurrentHashMap<>();
        this.lastPrunedCacheBeginIndex = config.series().getBeginIndex() - 1;
    }

    private static Config validatedConfig(Indicator<Num> priceIndicator, int lookbackCount, Num bucketSize) {
        Indicator<Num> validatedPriceIndicator = Objects.requireNonNull(priceIndicator,
                "priceIndicator must not be null");
        Num validatedBucketSize = Objects.requireNonNull(bucketSize, "bucketSize must not be null");
        BarSeries series = Objects.requireNonNull(validatedPriceIndicator.getBarSeries(),
                "indicator must reference a bar series");
        if (!Num.isFinite(validatedBucketSize) || validatedBucketSize.isLessThan(series.numFactory().zero())) {
            throw new IllegalArgumentException("bucketSize must be greater than or equal to zero");
        }
        return new Config(validatedPriceIndicator, lookbackCount, validatedBucketSize, series);
    }

    private static Config validatedSeriesConfig(BarSeries series, Num bucketSize) {
        BarSeries validatedSeries = Objects.requireNonNull(series, "series must not be null");
        return validatedConfig(new ClosePriceIndicator(validatedSeries), 0, bucketSize);
    }

    /**
     * Calculates the indicator value at the requested index.
     */
    @Override
    protected Num calculate(int index) {
        BarSeries series = getBarSeries();
        if (series == null || index < series.getBeginIndex()) {
            bounceIndexCache().put(index, -1);
            return NaN;
        }
        pruneBounceIndexCache(series);
        if (index < series.getBeginIndex() + getCountOfUnstableBars()) {
            bounceIndexCache().put(index, -1);
            return NaN;
        }

        PriceBucket bestBucket;
        if (lookbackCount <= 0 && series.getBarHistoryRevision() >= 0L) {
            bestBucket = bestBucketOfFullHistory(series, index);
            if (bestBucket == null && isResultTransient()) {
                bounceIndexCache().remove(index);
                return NaN;
            }
        } else {
            int startIndex = computeStartIndex(index, series);
            Tally tally = new Tally(startIndex, seedPreviousIndex(startIndex));
            if (tally.previousIndex >= 0) {
                tally.previousValue = priceIndicator.getValue(tally.previousIndex);
            }
            tallyBounces(tally, index);
            bestBucket = selectBestBucket(tally.buckets);
        }

        if (bestBucket == null) {
            bounceIndexCache().put(index, -1);
            return NaN;
        }

        bounceIndexCache().put(index, bestBucket.getLastIndex());
        return bestBucket.getRepresentativePrice();
    }

    /**
     * Returns the unstable warmup covering source indicator warmup plus the
     * configured look-back window.
     *
     * @return number of unstable bars
     * @since 0.22.3
     */
    @Override
    public int getCountOfUnstableBars() {
        int componentUnstableBars = priceIndicator.getCountOfUnstableBars();
        return componentUnstableBars + Math.max(0, lookbackCount - 1);
    }

    /**
     * Returns the index of the most recent bounce that belongs to the dominant
     * bucket at the requested bar.
     *
     * @param index the bar index
     * @return the most recent bounce index or {@code -1} when no bounce is
     *         available
     * @since 0.22.3
     */
    public int getBounceIndex(int index) {
        getValue(index);
        return bounceIndexCache().getOrDefault(index, -1);
    }

    /**
     * Computes start index.
     */
    private int computeStartIndex(int index, BarSeries series) {
        if (lookbackCount <= 0) {
            return series.getBeginIndex();
        }
        int desiredStart = index - lookbackCount + 1;
        return Math.max(series.getBeginIndex(), desiredStart);
    }

    /**
     * Returns the best bucket of the full history up to {@code index}, continuing
     * the running tally when it still describes the series. A changed or removed
     * bar at or before the last counted bar, or a query at or before it, restarts
     * the tally at the first retained bar.
     *
     * @return the best bucket, or {@code null} when there is none or a source value
     *         was transient (then nothing is committed to the tally)
     */
    private synchronized PriceBucket bestBucketOfFullHistory(BarSeries series, int index) {
        Tally tally = fullHistoryTally;
        // the revision the bars are read at: a change after it shows in the next
        // snapshot
        BarSeries.BarSeriesChangeSnapshot snapshot = series
                .getBarSeriesChangeSnapshot(tally == null ? -1L : tally.revision);
        long revision = snapshot.revision();
        if (tally != null) {
            boolean changedBeforeEnd = snapshot.earliestChangedIndex() >= 0
                    && snapshot.earliestChangedIndex() <= tally.endIndex;
            if (revision < 0L || changedBeforeEnd || tally.startIndex != series.getBeginIndex()
                    || index <= tally.endIndex) {
                tally = null;
            }
        }
        if (tally == null) {
            tally = new Tally(series.getBeginIndex(), -1);
        }
        // kept only after a complete advance: a source that throws or returns a
        // transient value must not leave a half-advanced tally behind
        fullHistoryTally = null;
        tallyBounces(tally, index);
        if (isResultTransient()) {
            return null;
        }
        tally.revision = revision;
        fullHistoryTally = tally;
        return selectBestBucket(tally.buckets);
    }

    /**
     * Adds the bars after {@code tally.endIndex} through {@code endIndex} to the
     * tally.
     */
    private void tallyBounces(Tally tally, int endIndex) {
        Num zero = getBarSeries().numFactory().zero();
        // the loop runs on locals, written back once
        Num previousValue = tally.previousValue;
        int previousIndex = tally.previousIndex;
        Integer previousDirection = tally.previousDirection;
        int startIndex = tally.startIndex;
        List<PriceBucket> buckets = tally.buckets;
        for (int i = tally.endIndex + 1; i <= endIndex; i++) {
            Num value = priceIndicator.getValue(i);
            if (!Num.isFinite(value)) {
                continue;
            }

            if (!Num.isFinite(previousValue)) {
                previousValue = value;
                previousIndex = i;
                continue;
            }

            Num delta = value.minus(previousValue);
            if (delta.isZero()) {
                previousValue = value;
                previousIndex = i;
                continue;
            }

            int direction = delta.isGreaterThan(zero) ? 1 : -1;
            if (previousDirection == null) {
                previousDirection = direction;
                previousValue = value;
                previousIndex = i;
                continue;
            }

            if (direction != previousDirection && previousIndex >= startIndex
                    && shouldRecordBounce(previousDirection, direction)) {
                registerBounce(buckets, previousValue, previousIndex);
            }

            previousDirection = direction;
            previousValue = value;
            previousIndex = i;
        }
        tally.previousValue = previousValue;
        tally.previousIndex = previousIndex;
        tally.previousDirection = previousDirection;
        tally.endIndex = Math.max(tally.endIndex, endIndex);
    }

    /**
     * Seeds previous index.
     */
    private int seedPreviousIndex(int startIndex) {
        for (int i = startIndex - 1; i >= getBarSeries().getBeginIndex(); i--) {
            Num value = priceIndicator.getValue(i);
            if (Num.isFinite(value)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Registers bounce.
     */
    private void registerBounce(List<PriceBucket> buckets, Num bouncePrice, int bounceIndex) {
        for (PriceBucket bucket : buckets) {
            if (bucket.tryInclude(bouncePrice, bounceIndex, bucketSize)) {
                return;
            }
        }
        buckets.add(new PriceBucket(bouncePrice, bounceIndex, getBarSeries().numFactory()));
    }

    /**
     * Selects best bucket.
     */
    private PriceBucket selectBestBucket(List<PriceBucket> buckets) {
        PriceBucket best = null;
        for (PriceBucket bucket : buckets) {
            if (best == null || bucket.getCount() > best.getCount()) {
                best = bucket;
                continue;
            }
            if (bucket.getCount() == best.getCount()) {
                Num bucketPrice = bucket.getRepresentativePrice();
                Num bestPrice = best.getRepresentativePrice();
                if (preferLowerPriceOnTie()) {
                    if (bucketPrice.isLessThan(bestPrice)) {
                        best = bucket;
                        continue;
                    }
                } else {
                    if (bucketPrice.isGreaterThan(bestPrice)) {
                        best = bucket;
                        continue;
                    }
                }
                if (bucketPrice.isEqual(bestPrice) && bucket.getLastIndex() > best.getLastIndex()) {
                    best = bucket;
                }
            }
        }
        return best;
    }

    /**
     * Indicates whether tied buckets should favour the lower price.
     *
     * @return {@code true} to prefer lower prices, {@code false} to prefer higher
     *         prices
     * @since 0.22.3
     */
    protected abstract boolean preferLowerPriceOnTie();

    /**
     * Indicates whether a direction change should be tallied as a bounce for this
     * indicator.
     *
     * @param previousDirection the direction before the flip ({@code 1} for up,
     *                          {@code -1} for down)
     * @param newDirection      the direction after the flip ({@code 1} for up,
     *                          {@code -1} for down)
     * @return {@code true} when the flip counts as a bounce, {@code false}
     *         otherwise
     * @since 0.22.3
     */
    protected abstract boolean shouldRecordBounce(int previousDirection, int newDirection);

    /**
     * Bounce tally from {@code startIndex} through {@code endIndex}: the buckets so
     * far and the last finite price with its direction.
     */
    private static final class Tally {
        private final int startIndex;
        private final List<PriceBucket> buckets = new ArrayList<>();
        private int endIndex;
        private Num previousValue;
        private int previousIndex;
        private Integer previousDirection;
        private long revision;

        private Tally(int startIndex, int seededIndex) {
            this.startIndex = startIndex;
            this.endIndex = startIndex - 1;
            this.previousIndex = seededIndex;
        }
    }

    private static final class PriceBucket {
        private final Num anchorPrice;
        private Num representativePrice;
        private int count;
        private int lastIndex;
        private final NumFactory numFactory;

        /**
         * Implements price bucket.
         */
        private PriceBucket(Num initialPrice, int initialIndex, NumFactory numFactory) {
            this.anchorPrice = initialPrice;
            this.representativePrice = initialPrice;
            this.count = 1;
            this.lastIndex = initialIndex;
            this.numFactory = numFactory;
        }

        /**
         * Implements try include.
         */
        private boolean tryInclude(Num value, int index, Num bucketSize) {
            if (value.minus(anchorPrice).abs().isLessThanOrEqual(bucketSize)) {
                Num scaledCurrent = representativePrice.multipliedBy(numFactory.numOf(count));
                representativePrice = scaledCurrent.plus(value).dividedBy(numFactory.numOf(count + 1));
                count++;
                lastIndex = index;
                return true;
            }
            return false;
        }

        /**
         * Returns the count.
         */
        private int getCount() {
            return count;
        }

        /**
         * Returns the representative price.
         */
        private Num getRepresentativePrice() {
            return representativePrice;
        }

        /**
         * Returns the last index.
         */
        private int getLastIndex() {
            return lastIndex;
        }
    }

    /**
     * Implements bounce index cache.
     */
    private Map<Integer, Integer> bounceIndexCache() {
        if (bounceIndexCache == null) {
            bounceIndexCache = new ConcurrentHashMap<>();
        }
        return bounceIndexCache;
    }

    /**
     * Prunes bounce index cache.
     */
    private void pruneBounceIndexCache(BarSeries series) {
        int beginIndex = series.getBeginIndex();
        if (beginIndex <= lastPrunedCacheBeginIndex) {
            return;
        }
        bounceIndexCache().keySet().removeIf(cacheIndex -> cacheIndex < beginIndex);
        lastPrunedCacheBeginIndex = beginIndex;
    }

    private record Config(Indicator<Num> priceIndicator, int lookbackCount, Num bucketSize, BarSeries series) {
    }
}
