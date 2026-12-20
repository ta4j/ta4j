/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.ta4j.core.num.NaN.NaN;

import java.time.Duration;
import java.time.Instant;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.supportresistance.BounceCountResistanceIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockIndicator;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class BounceCountResistanceIndicatorTest extends AbstractIndicatorTest<BounceCountResistanceIndicator, Num> {

    /**
     * Creates a new BounceCountResistanceIndicatorTest instance.
     */
    public BounceCountResistanceIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    /**
     * Verifies that prefer higher resistance when bounce counts tie.
     */
    @Test
    public void shouldPreferHigherResistanceWhenBounceCountsTie() {
        BarSeries series = buildSeries(5.0, 6.0, 5.0, 7.0, 5.0);
        var indicator = new BounceCountResistanceIndicator(series, numOf(0));

        assertThat(indicator.getValue(4)).as("ties should favour higher resistance bucket")
                .isEqualByComparingTo(numOf(7));
        assertThat(indicator.getBounceIndex(4)).isEqualTo(3);
    }

    /**
     * Verifies that group resistance bounces within bucket size.
     */
    @Test
    public void shouldGroupResistanceBouncesWithinBucketSize() {
        BarSeries series = buildSeries(10.0, 10.6, 10.9, 10.4, 10.8, 10.2, 10.6);
        var indicator = new BounceCountResistanceIndicator(series, numOf(0.5));

        assertThat(indicator.getValue(6).doubleValue()).as("resistance average within bucket")
                .isCloseTo(10.85, within(1e-6));
        assertThat(indicator.getBounceIndex(6)).isEqualTo(4);
    }

    /**
     * Verifies that count bounce when window starts after trend.
     */
    @Test
    public void shouldCountBounceWhenWindowStartsAfterTrend() {
        BarSeries series = buildSeries(3.0, 4.0, 5.0, 4.0);
        var indicator = new BounceCountResistanceIndicator(new ClosePriceIndicator(series), 2, numOf(0));

        assertThat(indicator.getValue(3)).as("bounce within truncated window").isEqualByComparingTo(numOf(5));
        assertThat(indicator.getBounceIndex(3)).isEqualTo(2);
    }

    /**
     * Verifies that ignore bounces outside window.
     */
    @Test
    public void shouldIgnoreBouncesOutsideWindow() {
        BarSeries series = buildSeries(3.0, 4.0, 3.0, 2.0);
        var indicator = new BounceCountResistanceIndicator(new ClosePriceIndicator(series), 2, numOf(0.1));

        assertThat(indicator.getValue(3)).isEqualByComparingTo(NaN);
        assertThat(indicator.getBounceIndex(3)).isEqualTo(-1);
    }

    /**
     * Verifies that return na nwhen no bounce exists.
     */
    @Test
    public void shouldReturnNaNWhenNoBounceExists() {
        BarSeries series = buildSeries(4.0, 3.5, 3.0, 2.5);
        var indicator = new BounceCountResistanceIndicator(series, numOf(0.2));

        assertThat(indicator.getValue(3)).isEqualByComparingTo(NaN);
        assertThat(indicator.getBounceIndex(3)).isEqualTo(-1);
    }

    /**
     * Verifies that round trip serialize and deserialize.
     */
    @Test
    public void shouldRoundTripSerializeAndDeserialize() {
        BarSeries series = buildSeries(5.0, 6.0, 5.0, 7.0, 5.0);
        var indicator = new BounceCountResistanceIndicator(series, numOf(0.1));

        String json = indicator.toJson();
        Indicator<?> restored = Indicator.fromJson(series, json);

        assertThat(restored).isInstanceOf(BounceCountResistanceIndicator.class);
        var restoredIndicator = (BounceCountResistanceIndicator) restored;
        assertThat(restoredIndicator.toDescriptor()).isEqualTo(indicator.toDescriptor());
        int index = series.getEndIndex();
        assertThat(restoredIndicator.getValue(index)).isEqualByComparingTo(indicator.getValue(index));
        assertThat(restoredIndicator.getBounceIndex(index)).isEqualTo(indicator.getBounceIndex(index));
        assertThat(restoredIndicator.getCountOfUnstableBars()).isEqualTo(indicator.getCountOfUnstableBars());
    }

    /**
     * Verifies that unstable bars include input warmup and lookback.
     */
    @Test
    public void unstableBarsIncludeInputWarmupAndLookback() {
        BarSeries series = buildSeries(2.0, 3.0, 2.0, 3.0, 2.0, 3.0, 2.0);
        MockIndicator price = new MockIndicator(series, 3, numOf(2), numOf(3), numOf(2), numOf(3), numOf(2), numOf(3),
                numOf(2));
        BounceCountResistanceIndicator indicator = new BounceCountResistanceIndicator(price, 2, numOf(0.1));

        assertThat(indicator.getCountOfUnstableBars()).isEqualTo(4);
        assertThat(indicator.getValue(3).isNaN()).isTrue();
        assertThat(indicator.getValue(4).isNaN()).isFalse();
    }

    /**
     * The full-history mode continues one running tally; every value must equal a
     * count from the first bar, which a fresh instance makes for the queried bar
     * only.
     */
    @Test
    public void fullHistoryValuesEqualACountFromTheFirstBar() {
        BarSeries series = buildSeries(randomWalk(300));
        var indicator = new BounceCountResistanceIndicator(series, numOf(0.5));

        assertSameAsFreshCount(series, indicator, series.getBeginIndex());
    }

    @Test
    public void fullHistoryContinuesAfterALateFirstQuery() {
        BarSeries series = buildSeries(randomWalk(200));
        var indicator = new BounceCountResistanceIndicator(series, numOf(0.5));

        assertThat(indicator.getValue(199)).isEqualByComparingTo(freshValue(series, 199));
        assertSameAsFreshCount(series, indicator, series.getBeginIndex());
    }

    @Test
    public void fullHistoryRecountsAfterAChangedBar() {
        BarSeries series = buildSeries(randomWalk(200));
        var indicator = new BounceCountResistanceIndicator(series, numOf(0.5));
        indicator.getValue(199);

        // a changed last bar, then the next bar
        series.getBar(199).addPrice(numOf(200));
        assertThat(indicator.getValue(199)).isEqualByComparingTo(freshValue(series, 199));
        series.barBuilder().closePrice(95).openPrice(95).highPrice(95).lowPrice(95).volume(1).add();
        assertThat(indicator.getValue(200)).isEqualByComparingTo(freshValue(series, 200));

        // a changed bar in the middle of the counted history
        series.getBar(100).addPrice(numOf(150));
        assertThat(indicator.getValue(200)).isEqualByComparingTo(freshValue(series, 200));
        assertThat(indicator.getBounceIndex(200)).isEqualTo(freshCount(series).getBounceIndex(200));
    }

    @Test
    public void fullHistoryRecountsWhenOnlyALaterBarIsQueriedAfterAChange() {
        BarSeries series = buildSeries(5.0, 6.0, 5.0, 6.0, 5.0, 7.0, 5.0);
        var indicator = new BounceCountResistanceIndicator(series, numOf(0));
        assertThat(indicator.getValue(6)).isEqualByComparingTo(numOf(6));

        // the second bounce at 6 moves to 7, then a bar is appended and only that bar
        // is queried
        series.getBar(3).addPrice(numOf(7));
        series.barBuilder().closePrice(6).openPrice(6).highPrice(6).lowPrice(6).volume(1).add();

        assertThat(indicator.getValue(7)).isEqualByComparingTo(numOf(7));
        assertThat(indicator.getBounceIndex(7)).isEqualTo(5);
    }

    @Test
    public void fullHistoryRestartsAtTheFirstRetainedBarOfAMovingSeries() {
        double[] closes = randomWalk(250);
        BarSeries series = buildSeries();
        series.setMaximumBarCount(60);
        var indicator = new BounceCountResistanceIndicator(series, numOf(0.5));
        for (int i = 0; i < closes.length; i++) {
            series.barBuilder()
                    .closePrice(closes[i])
                    .openPrice(closes[i])
                    .highPrice(closes[i])
                    .lowPrice(closes[i])
                    .volume(1)
                    .add();
            assertThat(indicator.getValue(i)).as("bar %d", i).isEqualByComparingTo(freshValue(series, i));
        }
        assertThat(series.getBeginIndex()).isPositive();
    }

    @Test
    public void transientSourceValueIsNotCommittedToTheFullHistoryTally() {
        BarSeries series = buildSeries(randomWalk(200));
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        AtomicInteger transientReads = new AtomicInteger(1);
        CachedIndicator<Num> flaky = new CachedIndicator<>(series) {
            @Override
            protected Num calculate(int index) {
                if (index == 120 && transientReads.getAndDecrement() > 0) {
                    markResultTransient();
                    return NaN;
                }
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        var indicator = new BounceCountResistanceIndicator(flaky, numOf(0.5));
        var clean = new BounceCountResistanceIndicator(close, numOf(0.5));

        // like the windowed mode, the calculation that read the transient value returns
        // what it counted, with bar 120 skipped
        CachedIndicator<Num> gap = new CachedIndicator<>(series) {
            @Override
            protected Num calculate(int index) {
                return index == 120 ? NaN : close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        assertThat(indicator.getValue(150))
                .isEqualByComparingTo(new BounceCountResistanceIndicator(gap, numOf(0.5)).getValue(150));
        assertThat(indicator.getValue(199)).isEqualByComparingTo(clean.getValue(199));
        assertThat(indicator.getValue(150)).isEqualByComparingTo(clean.getValue(150));
    }

    @Test
    public void sourceFailureDoesNotLeaveAHalfAdvancedTally() {
        // resistance bounces: 7 at bars 1 and 3, 6 at bars 5 and 7; the tie goes to 7
        BarSeries series = buildSeries(5.0, 7.0, 5.0, 7.0, 5.0, 6.0, 5.0, 6.0, 5.0, 5.0, 4.0, 3.0);
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        AtomicInteger failures = new AtomicInteger(1);
        CachedIndicator<Num> failing = new CachedIndicator<>(series) {
            @Override
            protected Num calculate(int index) {
                if (index == 9 && failures.getAndDecrement() > 0) {
                    throw new IllegalStateException("source failure at bar 9");
                }
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        var indicator = new BounceCountResistanceIndicator(failing, numOf(0));

        indicator.getValue(4);
        // the failure comes after both bounces at 6 were counted
        assertThatThrownBy(() -> indicator.getValue(10)).isInstanceOf(IllegalStateException.class);

        assertThat(indicator.getValue(11)).isEqualByComparingTo(numOf(7));
        assertThat(indicator.getBounceIndex(11)).isEqualTo(3);
    }

    /**
     * The still-forming last bar is never committed to the tally: a custom bar that
     * changes in place without publishing the change while it is last must not
     * leave its former close in later values.
     */
    @Test
    public void fullHistoryDoesNotCommitTheStillFormingLastBar() {
        BarSeries series = buildSeries();
        double[] closes = { 5.0, 6.0, 5.0, 7.0 };
        UnpublishedBar[] bars = new UnpublishedBar[closes.length];
        for (int i = 0; i < closes.length; i++) {
            bars[i] = new UnpublishedBar(i, numOf(closes[i]));
            series.addBar(bars[i]);
        }
        var indicator = new BounceCountResistanceIndicator(series, numOf(0));
        indicator.getValue(3);

        bars[3].addPrice(numOf(4));
        series.addBar(new UnpublishedBar(4, numOf(3)));

        assertThat(indicator.getValue(4)).isEqualByComparingTo(numOf(6));
        assertThat(indicator.getValue(4))
                .isEqualByComparingTo(new BounceCountResistanceIndicator(series, numOf(0)).getValue(4));
    }

    /**
     * A change of a dependency on another series invalidates cached values without
     * a change of the indicator's own series; the tally must not continue from the
     * former values.
     */
    @Test
    public void fullHistoryRecountsAfterAChangeOfAnotherSeries() {
        BarSeries own = buildSeries(0, 0, 0, 0, 0, 0, 0, 0);
        BarSeries other = buildSeries(5.0, 6.0, 5.0, 6.0, 5.0, 7.0, 5.0, 6.0);
        ClosePriceIndicator ownClose = new ClosePriceIndicator(own);
        ClosePriceIndicator otherClose = new ClosePriceIndicator(other);
        CachedIndicator<Num> sum = new CachedIndicator<>(own, otherClose) {
            @Override
            protected Num calculate(int index) {
                return ownClose.getValue(index).plus(otherClose.getValue(index));
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        var indicator = new BounceCountResistanceIndicator(sum, numOf(0));
        for (int i = 0; i <= 5; i++) {
            indicator.getValue(i);
        }

        // the bounce at bar 3 moves from 6 to 7
        other.getBar(3).addPrice(numOf(7));

        assertThat(indicator.getValue(6)).isEqualByComparingTo(numOf(7));
        assertThat(indicator.getBounceIndex(6)).isEqualTo(5);
    }

    /**
     * Guards the cost: an ascending walk reads every source value once.
     */
    @Test
    public void fullHistoryWalkReadsEachSourceValueOnce() {
        BarSeries series = buildSeries(randomWalk(500));
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        AtomicInteger reads = new AtomicInteger();
        Indicator<Num> counting = new Indicator<>() {
            @Override
            public Num getValue(int index) {
                reads.incrementAndGet();
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }

            @Override
            public BarSeries getBarSeries() {
                return series;
            }
        };
        var indicator = new BounceCountResistanceIndicator(counting, numOf(0.5));

        for (int i = series.getBeginIndex(); i <= series.getEndIndex(); i++) {
            indicator.getValue(i);
        }

        assertThat(reads.get()).isEqualTo(series.getBarCount());
    }

    /**
     * Builds series.
     */
    private BarSeries buildSeries(double... closes) {
        MockBarSeriesBuilder builder = new MockBarSeriesBuilder().withNumFactory(numFactory);
        BarSeries series = builder.build();
        for (double close : closes) {
            series.barBuilder().closePrice(close).openPrice(close).highPrice(close).lowPrice(close).volume(1).add();
        }
        return series;
    }

    private void assertSameAsFreshCount(BarSeries series, BounceCountResistanceIndicator indicator, int from) {
        for (int i = from; i <= series.getEndIndex(); i++) {
            BounceCountResistanceIndicator fresh = freshCount(series);
            Num expected = fresh.getValue(i);
            if (expected.isNaN()) {
                assertThat(indicator.getValue(i).isNaN()).as("bar %d", i).isTrue();
            } else {
                assertThat(indicator.getValue(i)).as("bar %d", i).isEqualByComparingTo(expected);
            }
            assertThat(indicator.getBounceIndex(i)).as("bounce index at bar %d", i).isEqualTo(fresh.getBounceIndex(i));
        }
    }

    private Num freshValue(BarSeries series, int index) {
        return freshCount(series).getValue(index);
    }

    private BounceCountResistanceIndicator freshCount(BarSeries series) {
        return new BounceCountResistanceIndicator(series, numOf(0.5));
    }

    /**
     * A bar whose close changes in place without notifying its series.
     */
    private static final class UnpublishedBar implements Bar {

        private static final long serialVersionUID = 1L;
        private final Instant begin;
        private Num close;

        private UnpublishedBar(int day, Num close) {
            this.begin = Instant.EPOCH.plus(Duration.ofDays(day));
            this.close = close;
        }

        @Override
        public Duration getTimePeriod() {
            return Duration.ofDays(1);
        }

        @Override
        public Instant getBeginTime() {
            return begin;
        }

        @Override
        public Instant getEndTime() {
            return begin.plus(getTimePeriod());
        }

        @Override
        public Num getOpenPrice() {
            return close;
        }

        @Override
        public Num getHighPrice() {
            return close;
        }

        @Override
        public Num getLowPrice() {
            return close;
        }

        @Override
        public Num getClosePrice() {
            return close;
        }

        @Override
        public Num getVolume() {
            return close.getNumFactory().one();
        }

        @Override
        public Num getAmount() {
            return close;
        }

        @Override
        public long getTrades() {
            return 0;
        }

        @Override
        public void addTrade(Num tradeVolume, Num tradePrice) {
            close = tradePrice;
        }

        @Override
        public void addPrice(Num price) {
            close = price;
        }
    }

    /**
     * Deterministic random walk around 100 with steps of up to one.
     */
    private static double[] randomWalk(int bars) {
        Random random = new Random(7);
        double[] closes = new double[bars];
        double close = 100;
        for (int i = 0; i < bars; i++) {
            close += Math.round((random.nextDouble() * 2 - 1) * 10) / 10.0;
            closes[i] = close;
        }
        return closes;
    }
}
