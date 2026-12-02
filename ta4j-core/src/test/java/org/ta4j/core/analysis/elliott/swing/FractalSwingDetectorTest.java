/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis.elliott.swing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBar;
import org.ta4j.core.BaseBarSeriesBuilder;
import org.ta4j.core.BaseBarSeries;
import org.ta4j.core.ConcurrentBarSeries;
import org.ta4j.core.ConstrainedSeriesSupport;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.indicators.elliott.ElliottDegree;
import org.ta4j.core.indicators.elliott.ElliottSwing;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.DoubleNum;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.NumFactory;

class FractalSwingDetectorTest {

    @Test
    void cachedIndicatorReuseMatchesFreshDetectorResults() {
        final BarSeries series = noisySeries(200, 42L);
        final FractalSwingDetector shared = new FractalSwingDetector(2);

        for (int index = 0; index < series.getBarCount(); index++) {
            assertThat(shared.detectPivots(series, index)).as("cached result at bar " + index)
                    .isEqualTo(new FractalSwingDetector(2).detectPivots(series, index));
        }
    }

    @Test
    void logicalWindowsMatchFreshSeriesAtAndOutsideBounds() {
        final double[] logicalCloses = { 10, 50, 5, 40 };
        final BarSeries logicalOnly = new MockBarSeriesBuilder().withData(logicalCloses).build();
        final NumFactory numFactory = logicalOnly.numFactory();
        final List<BarSeries> windows = List.of(
                ConstrainedSeriesSupport.offsetSeries("constrained", numFactory, 2, 5, 0, 999, 888, 10, 50, 5, 40, 777),
                ConstrainedSeriesSupport.offsetSeries("pruned", numFactory, 2, 5, 2, 10, 50, 5, 40, 777),
                ConstrainedSeriesSupport.offsetSeries("constrained-pruned", numFactory, 3, 6, 2, 999, 10, 50, 5, 40,
                        777),
                ConstrainedSeriesSupport.emptyLogicalSeries("empty", numFactory),
                ConstrainedSeriesSupport.offsetSeries("single", numFactory, 5, 5, 4, 999, 7, 888, 777, 666));

        for (BarSeries window : windows) {
            FractalSwingDetector incremental = new FractalSwingDetector(1);
            int beginIndex = window.getBeginIndex();
            int endIndex = window.getEndIndex();
            if (window.isEmpty()) {
                assertThat(incremental.detectPivots(window, endIndex)).as(window.getName()).isEmpty();
                continue;
            }
            for (int index = beginIndex; index <= endIndex; index++) {
                List<SwingPivot> expected = new FractalSwingDetector(1).detectPivots(logicalOnly, index - beginIndex)
                        .stream()
                        .map(pivot -> new SwingPivot(pivot.index() + beginIndex, pivot.price(), pivot.type()))
                        .toList();
                assertThat(incremental.detectPivots(window, index)).as(window.getName() + " at " + index)
                        .isEqualTo(expected);
                assertThat(new FractalSwingDetector(1).detectPivots(window, index))
                        .as(window.getName() + " fresh replay at " + index)
                        .isEqualTo(expected);
            }
            for (int requestedIndex : new int[] { beginIndex - 1, endIndex + 1 }) {
                int clampedIndex = Math.max(beginIndex, Math.min(requestedIndex, endIndex));
                List<SwingPivot> expected = new FractalSwingDetector(1)
                        .detectPivots(logicalOnly, clampedIndex - beginIndex)
                        .stream()
                        .map(pivot -> new SwingPivot(pivot.index() + beginIndex, pivot.price(), pivot.type()))
                        .toList();
                assertThat(incremental.detectPivots(window, requestedIndex))
                        .as(window.getName() + " outside logical bounds at " + requestedIndex)
                        .isEqualTo(expected);
            }
        }
    }

    @Test
    void repeatedPivotQueriesReuseIncrementalPivotView() {
        final BarSeries series = noisySeries(200, 43L);
        final FractalSwingDetector detector = new FractalSwingDetector(2);
        final List<SwingPivot> first = detector.detectPivots(series, series.getEndIndex());

        assertThat(detector.detectPivots(series, series.getEndIndex())).isSameAs(first);
    }

    @Test
    void singletonPivotViewMatchesFullDetectorView() {
        final BarSeries series = noisySeries(200, 43L);
        final FractalSwingDetector detector = new FractalSwingDetector(2);
        boolean foundSingleton = false;
        for (int index = series.getBeginIndex(); index <= series.getEndIndex(); index++) {
            final List<SwingPivot> pivots = detector.detectPivots(series, index);
            if (pivots.size() == 1) {
                assertThat(detector.detect(series, index, ElliottDegree.MINUETTE).pivots()).isEqualTo(pivots);
                foundSingleton = true;
                break;
            }
        }

        assertThat(foundSingleton).isTrue();
    }

    @Test
    void maximumBarIndexReplayCursorTerminates() {
        final Instant begin = Instant.parse("2024-01-01T00:00:00Z");
        final Num price = DoubleNum.valueOf(10);
        final BaseBar bar = new BaseBar(Duration.ofMinutes(1), begin, begin.plus(Duration.ofMinutes(1)), price, price,
                price, price, DoubleNum.valueOf(1), DoubleNum.valueOf(0), 0L);
        final BarSeries series = new BaseBarSeriesBuilder().withBars(List.of(bar))
                .withBeginIndex(Integer.MAX_VALUE)
                .build();

        assertThat(new FractalSwingDetector(1).detectPivots(series, Integer.MAX_VALUE)).isEmpty();
    }

    @Test
    void indicatorCacheSeparatesSeriesWithoutCrossTalk() {
        final BarSeries first = noisySeries(120, 1L);
        final BarSeries second = noisySeries(150, 2L);
        final FractalSwingDetector shared = new FractalSwingDetector(2);

        for (int index = 0; index <= seriesEnd(first); index++) {
            assertThat(shared.detectPivots(first, index))
                    .isEqualTo(new FractalSwingDetector(2).detectPivots(first, index));
        }
        for (int index = 0; index <= seriesEnd(second); index++) {
            assertThat(shared.detectPivots(second, index))
                    .isEqualTo(new FractalSwingDetector(2).detectPivots(second, index));
        }
    }

    @Test
    void boundedCacheEvictionKeepsResultsCorrect() {
        // More distinct series than MAX_CACHED_SERIES; evicted entries must not
        // corrupt later evaluations of re-touched or fresh series.
        final List<BarSeries> seriesList = new ArrayList<>();
        for (long seed = 10; seed < 22; seed++) {
            seriesList.add(noisySeries(90, seed));
        }
        final FractalSwingDetector shared = new FractalSwingDetector(2);
        for (int pass = 0; pass < 2; pass++) {
            for (final BarSeries series : seriesList) {
                assertThat(shared.detectPivots(series, series.getEndIndex()))
                        .isEqualTo(new FractalSwingDetector(2).detectPivots(series, series.getEndIndex()));
            }
        }
    }

    @Test
    void descendingAndRepeatedQueriesMatchFreshDetectorResults() {
        final BarSeries series = noisySeries(160, 7L);
        final FractalSwingDetector shared = new FractalSwingDetector(2);
        final int end = seriesEnd(series);

        // Ascend past the target indices first so the later queries exercise
        // the non-ascending and repeated-query paths of the replay state.
        for (int index = 0; index <= end; index++) {
            shared.detectPivots(series, index);
        }
        for (int index = end; index >= 0; index--) {
            assertThat(shared.detectPivots(series, index)).as("descending result at bar " + index)
                    .isEqualTo(new FractalSwingDetector(2).detectPivots(series, index));
        }
        for (int index = 0; index <= end; index++) {
            assertThat(shared.detectPivots(series, index)).as("re-ascending result at bar " + index)
                    .isEqualTo(new FractalSwingDetector(2).detectPivots(series, index));
        }
    }

    @Test
    void inPlaceLastBarMutationInvalidatesSameIndexReplayResult() {
        // HIGH@2 is confirmed by the final bar's high (7 < 10). Raising the
        // retained last bar's prices in place withdraws that confirmation while
        // leaving the series revision, bar identity, and end index untouched,
        // so only a last-bar value snapshot can detect the change.
        final BarSeries series = seriesWithHighsAndLows(new double[] { 5, 6, 10, 7 }, new double[] { 4, 5, 9, 6 });
        final FractalSwingDetector shared = new FractalSwingDetector(1);

        assertThat(shared.detectPivots(series, series.getEndIndex())).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(2, SwingPivotType.HIGH));

        series.getLastBar().addPrice(series.numFactory().numOf(20));

        assertThat(series.getBarHistoryRevision()).isGreaterThanOrEqualTo(0L);
        assertThat(shared.detectPivots(series, series.getEndIndex()))
                .isEqualTo(new FractalSwingDetector(1).detectPivots(series, series.getEndIndex()));
        assertThat(shared.detectPivots(series, series.getEndIndex())).isEmpty();
        assertThat(shared.detect(series, series.getEndIndex(), ElliottDegree.MINUETTE).pivots()).isEmpty();
    }

    @Test
    void headEvictionBetweenSnapshotReadsInvalidatesSameIndexReplay() {
        final AtomicBoolean armEviction = new AtomicBoolean();
        final AtomicBoolean shrinkAfterBeginRead = new AtomicBoolean();
        final BarSeries input = seriesWithHighsAndLows(new double[] { 5, 6, 10, 7 }, new double[] { 4, 5, 9, 6 });
        final BaseBarSeries series = new BaseBarSeries("head-eviction", new ArrayList<>(input.getBarData())) {
            @Override
            public synchronized BarSeriesChangeSnapshot getBarSeriesChangeSnapshot(final long sinceRevision) {
                final BarSeriesChangeSnapshot snapshot = super.getBarSeriesChangeSnapshot(sinceRevision);
                if (armEviction.compareAndSet(true, false)) {
                    shrinkAfterBeginRead.set(true);
                }
                return snapshot;
            }

            @Override
            public int getBeginIndex() {
                final int beginIndex = super.getBeginIndex();
                if (shrinkAfterBeginRead.compareAndSet(true, false)) {
                    setMaximumBarCount(1);
                }
                return beginIndex;
            }
        };
        final FractalSwingDetector detector = new FractalSwingDetector(1);
        final int endIndex = series.getEndIndex();
        assertThat(detector.detectPivots(series, endIndex)).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(2, SwingPivotType.HIGH));

        armEviction.set(true);
        assertThat(detector.detectPivots(series, endIndex)).isEmpty();
        assertThat(series.getBeginIndex()).isEqualTo(endIndex);
    }

    @Test
    void clearBetweenLastBarPresenceAndCaptureRetriesAsEmpty() {
        final AtomicBoolean armClear = new AtomicBoolean();
        final AtomicInteger emptyChecks = new AtomicInteger();
        final BarSeries input = seriesWithHighsAndLows(new double[] { 5, 6, 10, 7 }, new double[] { 4, 5, 9, 6 });
        final BaseBarSeries series = new BaseBarSeries("last-bar-clear", new ArrayList<>(input.getBarData())) {
            @Override
            public boolean isEmpty() {
                final boolean empty = super.isEmpty();
                if (armClear.get() && !empty && emptyChecks.incrementAndGet() == 2) {
                    clear();
                }
                return empty;
            }
        };
        final FractalSwingDetector detector = new FractalSwingDetector(1);
        final int endIndex = series.getEndIndex();
        assertThat(detector.detectPivots(series, endIndex)).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(2, SwingPivotType.HIGH));

        emptyChecks.set(0);
        armClear.set(true);
        assertThat(detector.detectPivots(series, endIndex)).isEmpty();
    }

    @Test
    void earlierBarMutationDuringUnlockedReplayOnRevisionlessSeriesRetriesTheReplay() {
        // The replay confirms HIGH@1 at price 6, then bar 1's high is raised to 20 when
        // it
        // first reads bar 4. Without a series revision only value snapshots can notice;
        // the
        // replay must be re-verified against every retained bar, not just the last one.
        final RevisionlessSeries series = new RevisionlessSeries(
                seriesWithHighsAndLows(new double[] { 5, 6, 5, 7, 5, 6 }, new double[] { 4, 5, 3, 6, 4, 5 })
                        .getBarData());
        final FractalSwingDetector detector = new FractalSwingDetector(1);
        assertThat(detector.detectPivots(series, 0)).isEmpty();

        series.mutateOnFirstRead(4, () -> series.getBar(1).addPrice(series.numFactory().numOf(20)));
        final List<SwingPivot> replayed = detector.detectPivots(series, series.getEndIndex());

        assertThat(series.getBar(1).getHighPrice()).isEqualTo(series.numFactory().numOf(20));
        assertThat(replayed).isEqualTo(new FractalSwingDetector(1).detectPivots(series, series.getEndIndex()));
        assertThat(replayed).contains(new SwingPivot(1, series.numFactory().numOf(20), SwingPivotType.HIGH));
    }

    @Test
    void earlierBarMutationBetweenAscendingQueriesOnRevisionlessSeriesRebuildsTheReplay() {
        final RevisionlessSeries series = new RevisionlessSeries(
                seriesWithHighsAndLows(new double[] { 5, 6, 5, 7, 5, 6 }, new double[] { 4, 5, 3, 6, 4, 5 })
                        .getBarData());
        final FractalSwingDetector detector = new FractalSwingDetector(1);
        assertThat(detector.detectPivots(series, 3))
                .contains(new SwingPivot(1, series.numFactory().numOf(6), SwingPivotType.HIGH));

        series.getBar(1).addPrice(series.numFactory().numOf(20));
        final List<SwingPivot> ascending = detector.detectPivots(series, series.getEndIndex());

        assertThat(ascending).isEqualTo(new FractalSwingDetector(1).detectPivots(series, series.getEndIndex()));
        assertThat(ascending).contains(new SwingPivot(1, series.numFactory().numOf(20), SwingPivotType.HIGH));
    }

    @Test
    void descendingQueryAfterRetractionRebuildsIndicatorScanState() {
        // The equal-high plateau [2..3] truncates differently as later bars
        // arrive: HIGH@2 confirms at bar 4, purges at bar 5 when the plateau
        // grows to [2..4] with no canonical candidate, and re-confirms at bar
        // 6. After ascending past those retractions, a descending query must
        // rebuild the swing indicators instead of replaying through trackers
        // whose confirmed swings were mutated by the later scans.
        final BarSeries series = seriesWithHighsAndLows(new double[] { 5, 9, 10, 10, 8, 10, 11, 7 },
                new double[] { 1, 2, 3, 3, 4, 5, 6, 6 });
        final FractalSwingDetector shared = new FractalSwingDetector(1, 1, 1);

        for (int index = series.getBeginIndex(); index <= series.getEndIndex(); index++) {
            shared.detectPivots(series, index);
        }
        assertThat(shared.detectPivots(series, series.getEndIndex())).as("ascending tail before descending")
                .isEqualTo(new FractalSwingDetector(1, 1, 1).detectPivots(series, series.getEndIndex()));

        assertThat(shared.detectPivots(series, 4)).as("descending result at bar 4")
                .isEqualTo(new FractalSwingDetector(1, 1, 1).detectPivots(series, 4));
        assertThat(shared.detectPivots(series, 4)).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(2, SwingPivotType.HIGH));
        for (int index = 0; index <= series.getEndIndex(); index++) {
            assertThat(shared.detectPivots(series, index)).as("post-descending result at bar " + index)
                    .isEqualTo(new FractalSwingDetector(1, 1, 1).detectPivots(series, index));
        }
    }

    @Test
    void inPlaceEarlierBarMutationInvalidatesAscendingReplayResult() {
        // HIGH@2 is confirmed while bar 1's high (6) stays below it. Replaying
        // through bar 2, raising that earlier retained bar in place, and then
        // restoring its original close leaves its close unchanged, but the
        // BaseBarSeries mutation epoch advances and moves the fractal pivot to
        // HIGH@1. O(1) revision invalidation must stop the ascending query at
        // bar 3 from returning stale HIGH@2.
        final BarSeries series = seriesWithHighsAndLows(new double[] { 5, 6, 10, 7 }, new double[] { 4, 5, 9, 6 });
        final FractalSwingDetector shared = new FractalSwingDetector(1);

        assertThat(shared.detectPivots(series, series.getEndIndex())).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(2, SwingPivotType.HIGH));
        assertThat(shared.detectPivots(series, 2)).isEqualTo(new FractalSwingDetector(1).detectPivots(series, 2));
        final long revisionBeforeMutation = series.getBarHistoryRevision();

        series.getBar(1).addPrice(series.numFactory().numOf(20));
        series.getBar(1).addPrice(series.numFactory().numOf(5.5));

        assertThat(series.getBarHistoryRevision()).isGreaterThan(revisionBeforeMutation);
        assertThat(series.getBar(1).getClosePrice()).isEqualTo(series.numFactory().numOf(5.5));
        assertThat(shared.detectPivots(series, series.getEndIndex()))
                .isEqualTo(new FractalSwingDetector(1).detectPivots(series, series.getEndIndex()));
        assertThat(shared.detectPivots(series, series.getEndIndex())).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(1, SwingPivotType.HIGH));
        assertThat(shared.detect(series, series.getEndIndex(), ElliottDegree.MINUETTE))
                .isEqualTo(new FractalSwingDetector(1).detect(series, series.getEndIndex(), ElliottDegree.MINUETTE));

    }

    @Test
    void inPlaceEarlierCustomBarMutationInvalidatesRevisionAwareReplayResult() {
        assertUntrackedMutationReplaysCorrectly(UntrackedBar::new);
    }

    @Test
    public void ascendingReplayRevalidatesUntrackableBars() {
        final BaseBarSeries series = revisionAwareSeriesWithCustomBar(UntrackedBar::new,
                new double[] { 5, 6, 10, 7, 8 }, new double[] { 4, 5, 9, 6, 5 });
        final FractalSwingDetector detector = new FractalSwingDetector(1);

        assertThat(detector.detectPivots(series, 3)).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(2, SwingPivotType.HIGH));
        final long revisionBeforeMutation = series.getBarHistoryRevision();
        series.getBar(1).addPrice(DecimalNum.valueOf(20));

        assertThat(series.getBarHistoryRevision()).isEqualTo(revisionBeforeMutation);
        assertThat(detector.detectPivots(series, 4)).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(1, SwingPivotType.HIGH));
    }

    @Test
    void nonpublishingBaseBarSubclassInvalidatesRevisionAwareReplayResult() {
        assertUntrackedMutationReplaysCorrectly(UntrackedBaseBar::new);
    }

    private static void assertUntrackedMutationReplaysCorrectly(final Function<BaseBar, Bar> customBar) {
        final BaseBarSeries series = revisionAwareSeriesWithCustomBar(customBar);
        final FractalSwingDetector shared = new FractalSwingDetector(1);

        assertThat(shared.detectPivots(series, series.getEndIndex())).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(2, SwingPivotType.HIGH));
        final long revisionBeforeMutation = series.getBarHistoryRevision();

        series.getBar(1).addPrice(DecimalNum.valueOf(20));
        series.getBar(1).addPrice(DecimalNum.valueOf(5.5));

        assertThat(series.getBarHistoryRevision()).isEqualTo(revisionBeforeMutation);
        assertThat(shared.detectPivots(series, series.getEndIndex()))
                .isEqualTo(new FractalSwingDetector(1).detectPivots(series, series.getEndIndex()));
        assertThat(shared.detectPivots(series, series.getEndIndex())).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(1, SwingPivotType.HIGH));
    }

    @Test
    void inPlaceMutationOfObservedLastBarIsDetectedAfterAppend() {
        // HIGH@2 is confirmed by the final bar's high (7 < 10). Raising that
        // bar's high to 11 withdraws the confirmation, and appending a further
        // bar leaves the append operation itself revision-neutral while the
        // retained-bar mutation epoch already invalidated the prior result.
        // Because no later scan re-evaluates an already-confirmed fractal and
        // the appended bar confirms no new pivot, the O(1) revision signal must
        // stop the replay from extending over stale HIGH@2.
        final BarSeries series = seriesWithHighsAndLows(new double[] { 5, 6, 10, 7 }, new double[] { 4, 5, 9, 6 });
        final FractalSwingDetector shared = new FractalSwingDetector(1);

        assertThat(shared.detectPivots(series, series.getEndIndex())).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(2, SwingPivotType.HIGH));
        final long revisionBeforeMutation = series.getBarHistoryRevision();

        series.getLastBar().addPrice(series.numFactory().numOf(11));
        series.barBuilder().openPrice(8.5).highPrice(12).lowPrice(5).closePrice(8.5).volume(1).add();

        assertThat(series.getBarHistoryRevision()).isGreaterThan(revisionBeforeMutation);
        final int end = series.getEndIndex();
        // Fresh detection sees highs {5, 6, 10, 11, 12} and lows
        // {4, 5, 9, 6, 5}: no fractal survives the mutation.
        assertThat(shared.detectPivots(series, end)).isEmpty();
        assertThat(shared.detectPivots(series, end)).isEqualTo(new FractalSwingDetector(1).detectPivots(series, end));
        assertThat(shared.detect(series, end, ElliottDegree.MINUETTE).pivots())
                .isEqualTo(new FractalSwingDetector(1).detect(series, end, ElliottDegree.MINUETTE).pivots());
    }

    @Test
    void seriesGrowthKeepsReplayResultsConsistentWithFreshDetection() {
        final SplittableRandom random = new SplittableRandom(11L);
        final BarSeries series = new MockBarSeriesBuilder().build();
        final FractalSwingDetector shared = new FractalSwingDetector(2);
        double price = 100;

        for (int stage = 0; stage < 3; stage++) {
            for (int bars = 0; bars < 60; bars++) {
                price *= 1 + random.nextDouble(-0.02, 0.02);
                final double close = price;
                series.barBuilder().openPrice(close).highPrice(close).lowPrice(close).closePrice(close).volume(1).add();
            }
            for (int index = 0; index <= seriesEnd(series); index++) {
                assertThat(shared.detectPivots(series, index))
                        .as("grown-series result at bar " + index + " in stage " + stage)
                        .isEqualTo(new FractalSwingDetector(2).detectPivots(series, index));
            }
        }
    }

    @Test
    void earlyCustomBarEditFarBehindTheQueryIsDetected() {
        final BarSeries series = new CountedZigZagSeries(300, UntrackedBar::new, true).series();
        assertEarlyHighEditIsDetected(series);
    }

    @Test
    void earlyBarEditFarBehindTheQueryOnRevisionlessSeriesIsDetected() {
        final RevisionlessSeries series = new RevisionlessSeries(new CountedZigZagSeries(300).series().getBarData());
        assertEarlyHighEditIsDetected(series);
    }

    private static void assertEarlyHighEditIsDetected(final BarSeries series) {
        final int queryIndex = 299;
        final FractalSwingDetector reused = new FractalSwingDetector(2);
        final List<SwingPivot> original = reused.detectPivots(series, queryIndex);
        final SwingPivot earlyHigh = original.stream()
                .filter(pivot -> pivot.type() == SwingPivotType.HIGH && pivot.index() < 44)
                .findFirst()
                .orElseThrow();
        final long revisionBefore = series.getBarHistoryRevision();
        final Bar bar = series.getBar(earlyHigh.index());
        final Num close = bar.getClosePrice();

        bar.addPrice(series.numFactory().numOf(120));
        bar.addPrice(close);

        assertThat(series.getBarHistoryRevision()).isEqualTo(revisionBefore);
        final List<SwingPivot> fresh = new FractalSwingDetector(2).detectPivots(series, queryIndex);
        assertThat(fresh).isNotEqualTo(original);
        assertThat(reused.detectPivots(series, queryIndex)).isEqualTo(fresh);
    }

    @Test
    void ascendingReplayDoesNotRebuildTheFullPivotPrefixPerIndex() {
        final CountedZigZagSeries small = new CountedZigZagSeries(1_200);
        final FractalSwingDetector smallDetector = new FractalSwingDetector(2);
        final long smallReads = replayAscending(smallDetector, small);
        assertThat(smallReads).isPositive();
        assertThat(smallDetector.detectPivots(small.series(), small.seriesEnd()))
                .isEqualTo(new FractalSwingDetector(2).detectPivots(small.series(), small.seriesEnd()));

        final CountedZigZagSeries large = new CountedZigZagSeries(2_400);
        final FractalSwingDetector largeDetector = new FractalSwingDetector(2);
        final long largeReads = replayAscending(largeDetector, large);

        // Incremental replay work doubles with the series length. Rebuilding
        // the cumulative pivot prefix at every as-of index would re-price all
        // known pivots per index and roughly quadruple the counted reads.
        assertThat(largeReads).isLessThan(3 * smallReads);
    }

    @Test
    void ascendingReplayStaysLinearForUnchangedNonpublishingBaseBarSubclass() {
        final CountedZigZagSeries small = new CountedZigZagSeries(1_200, UntrackedBaseBar::new);
        final FractalSwingDetector smallDetector = new FractalSwingDetector(2);
        final long smallReads = replayAscending(smallDetector, small);
        assertThat(smallReads).isPositive();
        assertThat(smallDetector.detectPivots(small.series(), small.seriesEnd()))
                .isEqualTo(new FractalSwingDetector(2).detectPivots(small.series(), small.seriesEnd()));

        final CountedZigZagSeries large = new CountedZigZagSeries(2_400, UntrackedBaseBar::new);
        final FractalSwingDetector largeDetector = new FractalSwingDetector(2);
        final long largeReads = replayAscending(largeDetector, large);

        assertThat(largeReads).isLessThan(3 * smallReads);
    }

    @Test
    void staggeredSameIndexSidesReconcileInsteadOfAppendingZeroLengthSwings() {
        // With window 1 the LOW@1 (price 0) confirms at bar 2 while the HIGH
        // plateau [1..2] only completes at bar 3, so the opposite-type side
        // reaches pivot index 1 one bar later than the low side did.
        final BarSeries series = seriesWithHighsAndLows(new double[] { 5, 10, 10, 5, 4, 6, 8, 3 },
                new double[] { 5, 0, 5, 5, 2, 3, 4, 2 });
        final FractalSwingDetector shared = new FractalSwingDetector(1);

        for (int index = 0; index <= series.getEndIndex(); index++) {
            assertThat(shared.detectPivots(series, index)).as("staggered result at bar " + index)
                    .isEqualTo(new FractalSwingDetector(1).detectPivots(series, index));
        }

        assertThat(shared.detectPivots(series, series.getEndIndex())).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(1, SwingPivotType.HIGH), tuple(4, SwingPivotType.LOW),
                        tuple(6, SwingPivotType.HIGH));
    }

    @Test
    void lateCrossSideConfirmationBehindMergedTailStaysChronological() {
        // With windows (1, 1) and three allowed equal bars the HIGH@5 spike
        // confirms at bar 6, while the four-bar LOW plateau [3..6] only
        // completes at bar 7 and reports LOW@4 behind the already merged
        // HIGH@5. The fallback rebuild triggered by that late confirmation
        // must re-merge chronologically instead of appending the low after
        // the high.
        final BarSeries series = seriesWithHighsAndLows(new double[] { 7, 8, 9, 10, 11, 16, 10, 9, 8 },
                new double[] { 6, 5, 4, 2, 2, 2, 2, 5, 4 });
        final FractalSwingDetector shared = new FractalSwingDetector(1, 1, 3);

        for (int index = 0; index <= series.getEndIndex(); index++) {
            assertThat(shared.detectPivots(series, index)).as("staggered cross-side result at bar " + index)
                    .isEqualTo(new FractalSwingDetector(1, 1, 3).detectPivots(series, index));
        }

        assertThat(shared.detectPivots(series, 6)).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(5, SwingPivotType.HIGH));
        assertThat(shared.detectPivots(series, series.getEndIndex())).extracting(SwingPivot::index, SwingPivot::type)
                .containsExactly(tuple(4, SwingPivotType.LOW), tuple(5, SwingPivotType.HIGH));
        assertThat(shared.detect(series, series.getEndIndex(), ElliottDegree.MINUETTE).swings())
                .extracting(ElliottSwing::fromIndex, ElliottSwing::toIndex)
                .containsExactly(tuple(4, 5));
    }

    @Test
    void repeatedQueriesReuseTheCachedDetectionResultWithoutRematerializing() {
        final BarSeries series = noisySeries(120, 5L);
        final FractalSwingDetector shared = new FractalSwingDetector(2);
        final int end = seriesEnd(series);

        for (int index = 0; index <= end; index++) {
            shared.detectPivots(series, index);
        }
        final List<SwingPivot> tail = shared.detectPivots(series, end);
        // Unchanged replay state must not rebuild the cumulative swing chain:
        // rebuilding would allocate an ElliottSwing for every accumulated pivot
        // on every query, keeping causal replay quadratic in transient
        // allocations. Instance identity proves the cached snapshot is reused.
        assertThat(shared.detectPivots(series, end)).isSameAs(tail);
        assertThat(shared.detectPivots(series, end)).isSameAs(tail);

        final List<SwingPivot> middle = shared.detectPivots(series, end / 2);
        assertThat(shared.detectPivots(series, end / 2)).isSameAs(middle);
    }

    private static BaseBarSeries revisionAwareSeriesWithCustomBar(final Function<BaseBar, Bar> customBar) {
        return revisionAwareSeriesWithCustomBar(customBar, new double[] { 5, 6, 10, 7 }, new double[] { 4, 5, 9, 6 });
    }

    private static BaseBarSeries revisionAwareSeriesWithCustomBar(final Function<BaseBar, Bar> customBar,
            final double[] highs, final double[] lows) {
        final List<Bar> bars = new ArrayList<>();
        for (int index = 0; index < highs.length; index++) {
            final Num close = DecimalNum.valueOf((highs[index] + lows[index]) / 2);
            final BaseBar bar = new BaseBar(Duration.ofMinutes(1), Instant.EPOCH.plus(Duration.ofMinutes(index)),
                    Instant.EPOCH.plus(Duration.ofMinutes(index + 1)), close, DecimalNum.valueOf(highs[index]),
                    DecimalNum.valueOf(lows[index]), close, DecimalNum.valueOf(1), DecimalNum.valueOf(0), 0L);
            bars.add(index == 1 ? customBar.apply(bar) : bar);
        }
        return new BaseBarSeries("custom-bars", bars);
    }

    private static final class UntrackedBar implements Bar {

        private static final long serialVersionUID = 1L;
        private final BaseBar delegate;

        private UntrackedBar(final BaseBar delegate) {
            this.delegate = delegate;
        }

        @Override
        public Duration getTimePeriod() {
            return delegate.getTimePeriod();
        }

        @Override
        public Instant getBeginTime() {
            return delegate.getBeginTime();
        }

        @Override
        public Instant getEndTime() {
            return delegate.getEndTime();
        }

        @Override
        public Num getOpenPrice() {
            return delegate.getOpenPrice();
        }

        @Override
        public Num getHighPrice() {
            return delegate.getHighPrice();
        }

        @Override
        public Num getLowPrice() {
            return delegate.getLowPrice();
        }

        @Override
        public Num getClosePrice() {
            return delegate.getClosePrice();
        }

        @Override
        public Num getVolume() {
            return delegate.getVolume();
        }

        @Override
        public Num getAmount() {
            return delegate.getAmount();
        }

        @Override
        public long getTrades() {
            return delegate.getTrades();
        }

        @Override
        public void addTrade(final Num tradeVolume, final Num tradePrice) {
            delegate.addTrade(tradeVolume, tradePrice);
        }

        @Override
        public void addPrice(final Num price) {
            delegate.addPrice(price);
        }
    }

    @Test
    void detectionDoesNotHoldSeriesLockWhileEvaluatingSwingIndicators() throws Exception {
        final BarSeries source = noisySeries(40, 44L);
        final int endIndex = source.getEndIndex();
        final PausedBarRead pause = new PausedBarRead(5);
        final ReentrantReadWriteLock seriesLock = new ReentrantReadWriteLock();
        final ConcurrentBarSeries series = ConstrainedSeriesSupport.seriesWithReadWriteLock(source, seriesLock,
                pause::beforeBarRead);
        series.setMaximumBarCount(Integer.MAX_VALUE);
        final FractalSwingDetector detector = new FractalSwingDetector(2);
        // Creates the replay state first, so the paused read below comes from the
        // swing indicators evaluating the ascending replay.
        detector.detectPivots(series, series.getBeginIndex());
        final Bar last = series.getLastBar();
        final Bar appended = new BaseBar(last.getTimePeriod(), last.getEndTime(),
                last.getEndTime().plus(last.getTimePeriod()), last.getClosePrice(), last.getClosePrice(),
                last.getClosePrice(), last.getClosePrice(), last.getVolume(), last.getAmount(), 1L);
        final ExecutorService threads = daemonThreads();
        try {
            final Future<List<SwingPivot>> detection = threads
                    .submit(() -> pause.run(() -> detector.detectPivots(series, endIndex)));
            awaitLatch(pause.paused);

            // A feed writer must not wait for the detection's indicator work; its bound
            // stays below the paused read's, so a held series lock surfaces here.
            threads.submit(() -> series.addBar(appended)).get(2, TimeUnit.SECONDS);
            final List<SwingPivot> expected = new FractalSwingDetector(2).detectPivots(source, endIndex);
            // Nor does another query wait for the busy replay state.
            assertThat(threads.submit(() -> detector.detectPivots(series, endIndex)).get(2, TimeUnit.SECONDS))
                    .isEqualTo(expected);
            pause.release.countDown();

            assertThat(detection.get(5, TimeUnit.SECONDS)).isEqualTo(expected);
            assertThat(seriesLock.getReadLockCount()).isZero();
        } finally {
            pause.release.countDown();
            threads.shutdownNow();
        }
    }

    @Test
    void detectionReplaysAgainWhenHistoryChangesDuringEvaluation() throws Exception {
        final BarSeries source = noisySeries(40, 45L);
        final int endIndex = source.getEndIndex();
        final PausedBarRead pause = new PausedBarRead(endIndex - 1);
        final ConcurrentBarSeries series = ConstrainedSeriesSupport.seriesWithReadWriteLock(source,
                new ReentrantReadWriteLock(), pause::beforeBarRead);
        final FractalSwingDetector detector = new FractalSwingDetector(2);
        detector.detectPivots(series, series.getBeginIndex());
        final List<SwingPivot> before = new FractalSwingDetector(2).detectPivots(source, endIndex);
        // Raises a pivot high the paused replay has already merged: its index stays
        // a confirmed swing, so only a re-verified replay can report the new price.
        final int replacedIndex = before.stream()
                .filter(pivot -> pivot.type() == SwingPivotType.HIGH && pivot.index() <= endIndex - 5)
                .reduce((earlier, later) -> later)
                .orElseThrow()
                .index();
        final Bar original = series.getBar(replacedIndex);
        final Num spike = original.getHighPrice().multipliedBy(series.numFactory().numOf(2));
        final Bar replacement = new BaseBar(original.getTimePeriod(), original.getBeginTime(), original.getEndTime(),
                original.getOpenPrice(), spike, original.getLowPrice(), original.getClosePrice(), original.getVolume(),
                original.getAmount(), original.getTrades());
        final ExecutorService threads = daemonThreads();
        try {
            final Future<List<SwingPivot>> detection = threads
                    .submit(() -> pause.run(() -> detector.detectPivots(series, endIndex)));
            awaitLatch(pause.paused);

            threads.submit(() -> series.replaceBar(replacedIndex, replacement)).get(2, TimeUnit.SECONDS);
            pause.release.countDown();

            final List<SwingPivot> after = new FractalSwingDetector(2).detectPivots(series, endIndex);
            assertThat(after).isNotEqualTo(before);
            assertThat(detection.get(5, TimeUnit.SECONDS)).isEqualTo(after);
        } finally {
            pause.release.countDown();
            threads.shutdownNow();
        }
    }

    private static ExecutorService daemonThreads() {
        return Executors.newFixedThreadPool(2, runnable -> {
            final Thread thread = new Thread(runnable, "fractal-detector-lock-order");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static void awaitLatch(final CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).as("latch was not released").isTrue();
        } catch (InterruptedException interruption) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interruption);
        }
    }

    /**
     * Pauses the first read of one bar index made by the thread inside
     * {@link #run(Supplier)} until released.
     */
    private static final class PausedBarRead {
        private final int pausedIndex;
        private final AtomicReference<Thread> pausedThread = new AtomicReference<>();
        private final CountDownLatch paused = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        private PausedBarRead(final int pausedIndex) {
            this.pausedIndex = pausedIndex;
        }

        private <T> T run(final Supplier<T> action) {
            pausedThread.set(Thread.currentThread());
            return action.get();
        }

        private void beforeBarRead(final int index) {
            if (index == pausedIndex && Thread.currentThread() == pausedThread.get() && paused.getCount() > 0) {
                paused.countDown();
                awaitLatch(release);
            }
        }
    }

    /**
     * Legacy series that publishes no bar-history revision and can run one action
     * when a chosen bar index is first read.
     */
    private static final class RevisionlessSeries extends BaseBarSeries {
        private static final long serialVersionUID = 1L;
        private transient int triggerIndex = -1;
        private transient Runnable trigger;

        private RevisionlessSeries(final List<Bar> bars) {
            super("revisionless", new ArrayList<>(bars));
        }

        private void mutateOnFirstRead(final int index, final Runnable action) {
            triggerIndex = index;
            trigger = action;
        }

        @Override
        public synchronized long getBarHistoryRevision() {
            return -1L;
        }

        @Override
        public synchronized BarSeriesChangeSnapshot getBarSeriesChangeSnapshot(final long sinceRevision) {
            return new BarSeriesChangeSnapshot(-1L, -1, getRemovedBarsCount() - 1, getMaximumBarCount(), getEndIndex());
        }

        @Override
        public Bar getBar(final int index) {
            if (index == triggerIndex && trigger != null) {
                final Runnable action = trigger;
                trigger = null;
                action.run();
            }
            return super.getBar(index);
        }
    }

    private static final class UntrackedBaseBar extends BaseBar {
        private static final long serialVersionUID = 1L;
        private Num high;
        private Num close;

        private UntrackedBaseBar(final BaseBar source) {
            super(source.getTimePeriod(), source.getBeginTime(), source.getEndTime(), source.getOpenPrice(),
                    source.getHighPrice(), source.getLowPrice(), source.getClosePrice(), source.getVolume(),
                    source.getAmount(), source.getTrades());
            high = source.getHighPrice();
            close = source.getClosePrice();
        }

        @Override
        public void addPrice(final Num price) {
            high = high.max(price);
            close = price;
        }

        @Override
        public Num getHighPrice() {
            return high;
        }

        @Override
        public Num getClosePrice() {
            return close;
        }
    }

    private static long replayAscending(final FractalSwingDetector detector, final CountedZigZagSeries fixture) {
        final long readsBefore = fixture.barReads.sum();
        for (int index = 0; index <= fixture.seriesEnd(); index++) {
            detector.detectPivots(fixture.series(), index);
        }
        return fixture.barReads.sum() - readsBefore;
    }

    /** Zigzag fixture counting series reads with an optional untrackable bar. */
    private static final class CountedZigZagSeries {

        private final LongAdder barReads = new LongAdder();
        private final BarSeries series = new BaseBarSeries("counted-zigzag", new ArrayList<>()) {
            private static final long serialVersionUID = 1L;

            @Override
            public Bar getBar(final int index) {
                barReads.increment();
                return super.getBar(index);
            }
        };

        private CountedZigZagSeries(final int barCount) {
            this(barCount, null);
        }

        private CountedZigZagSeries(final int barCount, final Function<BaseBar, Bar> customBar) {
            this(barCount, customBar, false);
        }

        private CountedZigZagSeries(final int barCount, final Function<BaseBar, Bar> customBar,
                final boolean everyBarCustom) {
            final NumFactory factory = series.numFactory();
            double price = 100;
            int direction = 1;
            for (int index = 0; index < barCount; index++) {
                price += 2 * direction;
                if ((index + 1) % 4 == 0) {
                    direction = -direction;
                }
                final Instant beginTime = Instant.EPOCH.plus(Duration.ofMinutes(index));
                final Num value = factory.numOf(price);
                final BaseBar baseBar = new BaseBar(Duration.ofMinutes(1), beginTime,
                        beginTime.plus(Duration.ofMinutes(1)), value, value, value, value, factory.one(),
                        factory.zero(), 0L);
                final boolean custom = customBar != null && (everyBarCustom || index == 1);
                series.addBar(custom ? customBar.apply(baseBar) : baseBar);
            }
        }

        private BarSeries series() {
            return series;
        }

        private int seriesEnd() {
            return series.getEndIndex();
        }
    }

    private static int seriesEnd(final BarSeries series) {
        return series.getEndIndex() - series.getBeginIndex();
    }

    private static BarSeries noisySeries(final int barCount, final long seed) {
        final SplittableRandom random = new SplittableRandom(seed);
        final BarSeries series = new MockBarSeriesBuilder().build();
        double price = 100;
        for (int index = 0; index < barCount; index++) {
            price *= 1 + random.nextDouble(-0.02, 0.02);
            final double close = price;
            series.barBuilder().openPrice(close).highPrice(close).lowPrice(close).closePrice(close).volume(1).add();
        }
        return series;
    }

    private static BarSeries seriesWithHighsAndLows(final double[] highs, final double[] lows) {
        final BarSeries series = new MockBarSeriesBuilder().build();
        for (int index = 0; index < highs.length; index++) {
            final double close = (highs[index] + lows[index]) / 2;
            series.barBuilder()
                    .openPrice(close)
                    .highPrice(highs[index])
                    .lowPrice(lows[index])
                    .closePrice(close)
                    .volume(1)
                    .add();
        }
        return series;
    }
}
