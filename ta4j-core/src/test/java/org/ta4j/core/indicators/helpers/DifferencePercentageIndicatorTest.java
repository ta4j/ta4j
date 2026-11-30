/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;
import org.ta4j.core.num.NaN;
import org.ta4j.core.indicators.CachedIndicator;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.StochasticIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

@SuppressWarnings("deprecation")
public class DifferencePercentageIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    public DifferencePercentageIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @Test
    public void retainedHeadAdvanceReanchorsThresholdState() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(0d, 50d, 50d, 50d, 50d)
                .build();
        StochasticIndicator source = new StochasticIndicator(new ClosePriceIndicator(series), 3);
        DifferencePercentageIndicator existing = new DifferencePercentageIndicator(source, numOf(10));

        assertThat(Num.isFinite(existing.getValue(series.getEndIndex()))).isTrue();
        series.setMaximumBarCount(3);
        series.barBuilder().openPrice(60).closePrice(60).highPrice(60).lowPrice(60).volume(0).add();

        StochasticIndicator freshSource = new StochasticIndicator(new ClosePriceIndicator(series), 3);
        DifferencePercentageIndicator fresh = new DifferencePercentageIndicator(freshSource, numOf(10));
        int endIndex = series.getEndIndex();

        assertThat(fresh.getValue(endIndex).isNaN()).isTrue();
        assertThat(existing.getValue(endIndex).isNaN()).isTrue();
    }

    @Test
    public void transientHistoricalReadDoesNotAdvanceTheNotificationState() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100, 115, 120, 105, 110)
                .build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        AtomicBoolean sourceFailing = new AtomicBoolean(true);
        CachedIndicator<Num> flaky = new CachedIndicator<>(series) {
            @Override
            protected Num calculate(int index) {
                if (index == 1 && sourceFailing.get()) {
                    markResultTransient();
                    return NaN.NaN;
                }
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        DifferencePercentageIndicator indicator = new DifferencePercentageIndicator(flaky, numOf(10));

        assertThat(indicator.getValue(4).isNaN()).isTrue();
        sourceFailing.set(false);

        assertThat(indicator.getValue(4).doubleValue()).isCloseTo(-4.3478, within(1e-3));
    }

    @Test
    public void replayResultDoesNotEraseAConcurrentNotificationUpdate() throws Exception {
        ConcurrentReplay run = replayAcrossConcurrentSetter(true);

        assertThat(run.replayResult().isNaN()).isTrue();
        assertThat(run.indicator().getValue(4).doubleValue()).isCloseTo(0.9709, within(1e-3));
    }

    @Test
    public void staleReplayIsRetriedInsteadOfCached() throws Exception {
        ConcurrentReplay run = replayAcrossConcurrentSetter(false);

        assertThat(run.replayResult().doubleValue()).isCloseTo(0.9709, within(1e-3));
        assertThat(run.indicator().getValue(4).doubleValue()).isCloseTo(0.9709, within(1e-3));
    }

    private record ConcurrentReplay(DifferencePercentageIndicator indicator, Num replayResult) {
    }

    // Pauses the replay of index 4 at bar 0 while setLastNotification(3) commits
    // 103 from the test thread, then releases bar 0 as a transient or real read.
    private ConcurrentReplay replayAcrossConcurrentSetter(boolean transientRead) throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(100, 101, 102, 103, 104)
                .build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        CountDownLatch replayPaused = new CountDownLatch(1);
        CountDownLatch setterDone = new CountDownLatch(1);
        AtomicReference<Thread> replayThread = new AtomicReference<>();
        CachedIndicator<Num> pausingFirstBar = new CachedIndicator<>(series) {
            @Override
            protected Num calculate(int index) {
                if (Thread.currentThread() == replayThread.get()) {
                    replayPaused.countDown();
                    try {
                        setterDone.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    if (transientRead) {
                        markResultTransient();
                        return NaN.NaN;
                    }
                }
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        // Only bar 0 goes through the paused cache, so the setter's read is not
        // blocked behind it.
        Indicator<Num> source = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                return index == 0 ? pausingFirstBar.getValue(index) : close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        DifferencePercentageIndicator indicator = new DifferencePercentageIndicator(source, numOf(10));
        AtomicReference<Num> replayResult = new AtomicReference<>();
        Thread replay = new Thread(() -> replayResult.set(indicator.getValue(4)));
        replayThread.set(replay);

        replay.start();
        assertThat(replayPaused.await(10, TimeUnit.SECONDS)).isTrue();
        indicator.setLastNotification(3);
        setterDone.countDown();
        replay.join(10_000);
        replayThread.set(null);

        return new ConcurrentReplay(indicator, replayResult.get());
    }

    @Test
    public void incrementalReplayMatchesFullReplayForAnyAccessOrder() {
        java.util.Random random = new java.util.Random(42);
        double[] closes = new double[300];
        double price = 100;
        for (int i = 0; i < closes.length; i++) {
            price = Math.max(1, price * (1 + (random.nextDouble() - 0.5) * 0.12));
            closes[i] = i % 37 == 5 ? 0 : price;
        }
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(closes).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        for (double threshold : new double[] { 0, 3, 7, 15 }) {
            DifferencePercentageIndicator actual = new DifferencePercentageIndicator(close, numOf(threshold));
            FullReplay expected = new FullReplay(close, numOf(threshold));
            for (int step = 0; step < 600; step++) {
                int index = step < 300 ? step : random.nextInt(closes.length);
                if (step % 53 == 0) {
                    actual.setLastNotification(index);
                    expected.setLastNotification(index);
                }
                Num want = expected.getValue(index);
                Num got = actual.getValue(index);
                assertThat(got.isNaN()).as("threshold %s index %s", threshold, index).isEqualTo(want.isNaN());
                if (!want.isNaN()) {
                    assertThat(got.isEqual(want)).as("threshold %s index %s", threshold, index).isTrue();
                }
            }
        }
    }

    @Test
    public void forwardPassReadsEachSourceBarABoundedNumberOfTimes() {
        int barCount = 5_000;
        double[] closes = new double[barCount];
        for (int i = 0; i < barCount; i++) {
            closes[i] = 100 + 20 * Math.sin(i / 25.0);
        }
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(closes).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        java.util.concurrent.atomic.AtomicLong reads = new java.util.concurrent.atomic.AtomicLong();
        Indicator<Num> counting = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                reads.incrementAndGet();
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        DifferencePercentageIndicator indicator = new DifferencePercentageIndicator(counting, numOf(5));

        for (int i = 0; i < barCount; i++) {
            indicator.getValue(i);
        }

        // A full rescan per bar would read about barCount^2 / 2 = 12.5M values.
        assertThat(reads.get()).isLessThan(50L * barCount);
    }

    @Test
    public void replayDoesNotRejoinAnEqualValueWithDifferentPrecision() {
        MathContext lowContext = new MathContext(2, RoundingMode.HALF_UP);
        MathContext highContext = new MathContext(16, RoundingMode.HALF_UP);
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DecimalNumFactory.getInstance(highContext))
                .withData(1, 2, 3, 4, 5)
                .build();
        Num[] values = { DecimalNum.valueOf(90, lowContext), DecimalNum.valueOf(95, lowContext),
                DecimalNum.valueOf(90, lowContext), DecimalNum.valueOf(60, highContext),
                DecimalNum.valueOf(90, highContext) };
        Indicator<Num> source = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                return values[index];
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        Num threshold = DecimalNum.valueOf(8, highContext);
        DifferencePercentageIndicator actual = new DifferencePercentageIndicator(source, threshold);
        FullReplay expected = new FullReplay(source, threshold);
        actual.getValue(2);
        expected.getValue(2);
        actual.setLastNotification(3);
        expected.setLastNotification(3);
        actual.setLastNotification(4);
        expected.setLastNotification(4);

        Num want = expected.getValue(3);
        assertThat(want.doubleValue()).isCloseTo(-33.33333333333333, within(1e-12));
        assertThat(actual.getValue(3).isEqual(want)).as("value %s", actual.getValue(3)).isTrue();
    }

    // The replay semantics before the incremental trajectory: every calculation
    // rescans the retained prefix from the carried notification.
    private static final class FullReplay extends CachedIndicator<Num> {
        private final Indicator<Num> indicator;
        private final Num threshold;
        private Num lastNotification;

        private FullReplay(Indicator<Num> indicator, Num threshold) {
            super(indicator);
            this.indicator = indicator;
            this.threshold = threshold;
        }

        @Override
        protected Num calculate(int index) {
            Num value = indicator.getValue(index);
            if (value.isNaN() || value.isZero()) {
                return NaN.NaN;
            }
            for (int i = getBarSeries().getBeginIndex(); i < index; i++) {
                setLastNotification(i);
            }
            if (lastNotification == null) {
                return NaN.NaN;
            }
            Num hundred = getBarSeries().numFactory().hundred();
            return value.dividedBy(lastNotification).multipliedBy(hundred).minus(hundred);
        }

        void setLastNotification(int index) {
            Num value = indicator.getValue(index);
            if (value.isNaN() || value.isZero()) {
                return;
            }
            if (lastNotification == null) {
                lastNotification = value;
            }
            Num hundred = getBarSeries().numFactory().hundred();
            Num change = value.dividedBy(lastNotification).multipliedBy(hundred).minus(hundred);
            if (change.abs().isGreaterThanOrEqual(threshold)) {
                lastNotification = value;
            }
        }

        @Override
        public int getCountOfUnstableBars() {
            return 0;
        }
    }

    @Test
    public void historicalEditInADependencySeriesIsReplayed() {
        BarSeries backing = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100d, 100d, 100d).build();
        BarSeries dependency = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100d, 100d, 100d).build();
        ClosePriceIndicator dependencyClose = new ClosePriceIndicator(dependency);
        Indicator<Num> source = new CachedIndicator<>(backing, dependencyClose) {
            @Override
            protected Num calculate(int index) {
                return dependencyClose.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        DifferencePercentageIndicator indicator = new DifferencePercentageIndicator(source, numOf(1));

        assertThat(indicator.getValue(2).isZero()).isTrue();

        org.ta4j.core.Bar original = dependency.getBar(1);
        ((org.ta4j.core.BaseBarSeries) dependency).replaceBar(1,
                new org.ta4j.core.bars.TimeBarBuilder(numFactory).timePeriod(original.getTimePeriod())
                        .endTime(original.getEndTime())
                        .openPrice(200)
                        .highPrice(200)
                        .lowPrice(200)
                        .closePrice(200)
                        .volume(0)
                        .build());

        assertThat(backing.getBarHistoryRevision()).isEqualTo(0L);
        assertThat(indicator.getValue(2).isEqual(numOf(-50))).as("value %s", indicator.getValue(2)).isTrue();
    }

    @Test
    public void prunedDependencySeriesIsReplayed() {
        BarSeries backing = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100d, 100d, 100d).build();
        BarSeries dependency = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100d, 200d, 100d).build();
        ClosePriceIndicator dependencyClose = new ClosePriceIndicator(dependency);
        Indicator<Num> source = new CachedIndicator<>(backing, dependencyClose) {
            @Override
            protected Num calculate(int index) {
                return dependencyClose.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        DifferencePercentageIndicator indicator = new DifferencePercentageIndicator(source, numOf(1));
        Num before = indicator.getValue(2);

        dependency.setMaximumBarCount(1);

        assertThat(before.isEqual(numOf(-50))).as("value %s", before).isTrue();
        assertThat(indicator.getValue(2).isZero()).as("value %s", indicator.getValue(2)).isTrue();
    }
}
