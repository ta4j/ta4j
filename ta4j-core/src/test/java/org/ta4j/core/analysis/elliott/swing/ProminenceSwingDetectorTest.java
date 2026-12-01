/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis.elliott.swing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import java.util.ConcurrentModificationException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BarBuilder;
import org.ta4j.core.BaseBarSeries;
import org.ta4j.core.indicators.RecentSwingIndicators;
import org.ta4j.core.indicators.elliott.ElliottDegree;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockBarBuilderFactory;

class ProminenceSwingDetectorTest {

    @Test
    void factoryBuildsConfiguredProminenceDetector() {
        ProminenceSwingConfig config = new ProminenceSwingConfig(3, 1, 0, 1, 0.0);
        SwingDetector detector = SwingDetectors.prominence(config);

        assertThat(detector).isInstanceOf(ProminenceSwingDetector.class);
        assertThat(((ProminenceSwingDetector) detector).getConfig()).isEqualTo(config);
    }

    @Test
    void detectsAlternatingProminentHighsAndLows() {
        BarSeries series = series(10, 20, 10, 20, 10);
        SwingDetector detector = SwingDetectors.prominence(new ProminenceSwingConfig(3, 1, 0, 1, 0.0));

        SwingDetectorResult result = detector.detect(series, series.getEndIndex(), ElliottDegree.MINOR);

        assertThat(result.pivots()).extracting(SwingPivot::index).containsExactly(1, 2, 3);
        assertThat(result.pivots()).extracting(SwingPivot::type)
                .containsExactly(SwingPivotType.HIGH, SwingPivotType.LOW, SwingPivotType.HIGH);
        assertThat(detector.detectPivots(series, series.getEndIndex())).isEqualTo(result.pivots());
    }

    @Test
    void rejectsLocalExtremaBelowTheProminenceThreshold() {
        BarSeries series = series(10, 12, 10);
        SwingDetector detector = SwingDetectors.prominence(new ProminenceSwingConfig(2, 1, 0, 1, 2.0));

        SwingDetectorResult result = detector.detect(series, series.getEndIndex(), ElliottDegree.MINOR);

        assertThat(result.pivots()).isEmpty();
    }

    @Test
    void supportedRevisionDoesNotScanOrCopyRetainedBarsOnRepeatedDetection() {
        double[] closes = new double[80];
        for (int index = 0; index < closes.length; index++) {
            closes[index] = index % 2 == 0 ? 10 : 20;
        }
        CountingSeries series = new CountingSeries(series(closes).getBarData());
        ProminenceSwingConfig config = new ProminenceSwingConfig(3, 1, 0, 1, 0.0);
        ProminenceSwingDetector detector = new ProminenceSwingDetector(config);
        SwingDetectorResult initial = detector.detect(series, series.getEndIndex(), ElliottDegree.MINOR);
        series.barReads = 0;
        series.copiedBars = 0;

        assertThat(detector.detect(series, series.getEndIndex(), ElliottDegree.MINOR)).isEqualTo(initial);

        assertThat(series.barReads).isLessThan(20);
        assertThat(series.copiedBars).isZero();
    }

    @Test
    void rebuildsAfterRetainedValueMutationWithoutRevisionOrIdentityChange() {
        assertRetainedMutationIsRebuilt(false);
    }

    @Test
    void rebuildsAfterRetainedValueMutationFollowedByAppend() {
        assertRetainedMutationIsRebuilt(true);
    }

    @Test
    void giveUpAfterBoundedAttemptsWhenHistoryChangesDuringEveryEvaluation() {
        RevisionlessSeries series = new RevisionlessSeries(series(10, 20, 10, 20, 10, 20, 10).getBarData());
        ProminenceSwingConfig config = new ProminenceSwingConfig(3, 1, 0, 1, 0.0);
        ProminenceSwingDetector detector = new ProminenceSwingDetector(config);
        Bar interior = series.getBar(2);
        series.mutateOnEveryUnlockedRead(4,
                () -> interior.addPrice(series.numFactory().numOf(50 + series.mutationCount)));

        assertThatThrownBy(() -> detector.detect(series, series.getEndIndex(), ElliottDegree.MINOR))
                .isInstanceOf(ConcurrentModificationException.class)
                .hasMessageContaining("swing detection attempts");
        assertThat(series.mutationCount).isEqualTo(SwingHistorySnapshot.MAX_DETECTION_ATTEMPTS);

        series.mutateOnUnlockedRead(-1, null);
        SwingDetectorResult recovered = detector.detect(series, series.getEndIndex(), ElliottDegree.MINOR);
        assertThat(recovered).isEqualTo(
                new ProminenceSwingDetector(config).detect(series, series.getEndIndex(), ElliottDegree.MINOR));
    }

    @Test
    void exhaustedDetectionReachesRecentSwingIndicatorsAsUnavailableValues() {
        RevisionlessSeries series = new RevisionlessSeries(series(10, 20, 10, 20, 10, 20, 10).getBarData());
        ProminenceSwingConfig config = new ProminenceSwingConfig(3, 1, 0, 1, 0.0);
        RecentSwingIndicators.Pair pair = RecentSwingIndicators.fromDetector(series,
                new ProminenceSwingDetector(config));
        Bar interior = series.getBar(2);
        int end = series.getEndIndex();
        series.mutateOnEveryUnlockedRead(4,
                () -> interior.addPrice(series.numFactory().numOf(50 + series.mutationCount)));
        assertThat(pair.highs().getValue(end).isNaN()).isTrue();
        assertThat(pair.highs().getPriceIndicator().getValue(3).isNaN()).isTrue();
        assertThat(series.mutationCount).isLessThanOrEqualTo(8 * SwingHistorySnapshot.MAX_DETECTION_ATTEMPTS);

        series.mutateOnUnlockedRead(-1, null);
        RecentSwingIndicators.Pair fresh = RecentSwingIndicators.fromDetector(series,
                new ProminenceSwingDetector(config));
        assertThat(pair.highs().getValue(end)).isEqualTo(fresh.highs().getValue(end));
        assertThat(pair.highs().getLatestSwingIndex(end)).isEqualTo(fresh.highs().getLatestSwingIndex(end));
        assertThat(pair.highs().getPriceIndicator().getValue(3))
                .isEqualTo(fresh.highs().getPriceIndicator().getValue(3));
    }

    @Test
    void revalidatesRetainedValuesAfterUnlockedEvaluation() {
        RevisionlessSeries series = new RevisionlessSeries(series(10, 20, 10, 20, 10, 20, 10).getBarData());
        ProminenceSwingConfig config = new ProminenceSwingConfig(3, 1, 0, 1, 0.0);
        ProminenceSwingDetector warmed = new ProminenceSwingDetector(config);
        warmed.detect(series, 0, ElliottDegree.MINOR);
        SwingDetectorResult before = new ProminenceSwingDetector(config).detect(series, series.getEndIndex(),
                ElliottDegree.MINOR);
        Bar interior = series.getBar(2);
        series.mutateOnUnlockedRead(4, () -> interior.addPrice(series.numFactory().numOf(50)));

        SwingDetectorResult result = warmed.detect(series, series.getEndIndex(), ElliottDegree.MINOR);
        SwingDetectorResult fresh = new ProminenceSwingDetector(config).detect(series, series.getEndIndex(),
                ElliottDegree.MINOR);

        assertThat(series.mutationTriggered).isTrue();
        assertThat(fresh).isNotEqualTo(before);
        assertThat(result).isEqualTo(fresh);
    }

    private void assertRetainedMutationIsRebuilt(final boolean append) {
        BarSeries series = new RevisionlessSeries(series(10, 20, 10, 20, 10, 20, 10).getBarData());
        ProminenceSwingConfig config = new ProminenceSwingConfig(3, 1, 0, 1, 0.0);
        ProminenceSwingDetector warmed = new ProminenceSwingDetector(config);
        SwingDetectorResult before = warmed.detect(series, series.getEndIndex(), ElliottDegree.MINOR);
        Bar interior = series.getBar(3);
        Bar terminal = series.getLastBar();
        int begin = series.getBeginIndex();
        int end = series.getEndIndex();

        interior.addPrice(series.numFactory().numOf(40));

        assertThat(series.getBar(3)).isSameAs(interior);
        assertThat(series.getLastBar()).isSameAs(terminal);
        assertThat(series.getBeginIndex()).isEqualTo(begin);
        assertThat(series.getEndIndex()).isEqualTo(end);
        assertThat(series.getBarHistoryRevision()).isEqualTo(-1L);
        if (append) {
            series.barBuilder().openPrice(20).highPrice(20).lowPrice(20).closePrice(20).volume(1).add();
        }
        SwingDetectorResult fresh = new ProminenceSwingDetector(config).detect(series, series.getEndIndex(),
                ElliottDegree.MINOR);
        assertThat(fresh).isNotEqualTo(before);
        assertThat(warmed.detect(series, series.getEndIndex(), ElliottDegree.MINOR)).isEqualTo(fresh);
    }

    private static final class CountingSeries extends BaseBarSeries {

        private int barReads;
        private int copiedBars;

        private CountingSeries(final List<Bar> bars) {
            super("counted-prominence", new ArrayList<>(bars));
        }

        @Override
        public Bar getBar(final int index) {
            barReads++;
            return super.getBar(index);
        }

        @Override
        public List<Bar> getBarData() {
            copiedBars += getBarCount();
            return super.getBarData();
        }
    }

    private static final class RevisionlessSeries extends BaseBarSeries {

        private int readScopeDepth;
        private int triggerIndex = -1;
        private Runnable mutation;
        private boolean mutationTriggered;
        private boolean persistentMutation;
        private int mutationCount;
        private boolean armed = true;

        private void mutateOnUnlockedRead(final int index, final Runnable action) {
            triggerIndex = index;
            mutation = action;
            persistentMutation = false;
        }

        private void armDetectorScope() {
            // Only the detector's own observation scopes re-arm a persistent
            // mutation (through any series view), so each detection attempt sees exactly
            // one change while
            // the indicator graph's internal reads stay stable.
            if (StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                    .walk(frames -> frames
                            .dropWhile(frame -> BarSeries.class.isAssignableFrom(frame.getDeclaringClass()))
                            .findFirst())
                    .map(frame -> frame.getDeclaringClass() == ProminenceSwingDetector.class)
                    .orElse(false)) {
                armed = true;
            }
        }

        private void mutateOnEveryUnlockedRead(final int index, final Runnable action) {
            mutateOnUnlockedRead(index, action);
            persistentMutation = true;
        }

        @Override
        public Bar getBar(final int index) {
            if (index == triggerIndex && mutation != null && armed && readScopeDepth == 0) {
                Runnable action = mutation;
                if (persistentMutation) {
                    // Re-armed by the next read scope: one mutation per attempt.
                    armed = false;
                } else {
                    mutation = null;
                }
                mutationTriggered = true;
                mutationCount++;
                action.run();
            }
            return super.getBar(index);
        }

        @Override
        public void withReadLock(final Runnable action) {
            armDetectorScope();
            readScopeDepth++;
            try {
                action.run();
            } finally {
                readScopeDepth--;
            }
        }

        @Override
        public <T> T withReadLock(final Supplier<T> action) {
            armDetectorScope();
            readScopeDepth++;
            try {
                return action.get();
            } finally {
                readScopeDepth--;
            }
        }

        private RevisionlessSeries(final List<Bar> bars) {
            super("revisionless-prominence", new ArrayList<>(bars));
        }

        @Override
        public BarBuilder barBuilder() {
            return new MockBarBuilderFactory().createBarBuilder(this);
        }

        @Override
        public synchronized long getBarHistoryRevision() {
            return -1L;
        }

        @Override
        public synchronized BarSeriesChangeSnapshot getBarSeriesChangeSnapshot(final long sinceRevision) {
            return new BarSeriesChangeSnapshot(-1L, -1, getRemovedBarsCount() - 1, getMaximumBarCount(), getEndIndex());
        }

    }

    private BarSeries series(final double... closes) {
        BarSeries series = new MockBarSeriesBuilder().build();
        for (double close : closes) {
            series.barBuilder().openPrice(close).highPrice(close).lowPrice(close).closePrice(close).volume(1).add();
        }
        return series;
    }
}
