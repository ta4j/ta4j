/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.helpers;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.DoubleNum;
import org.ta4j.core.num.Num;

class NotificationReplayTest {

    @Test
    void rejoinsOnlyStatesThatComputeIdentically() {
        MathContext halfUp = new MathContext(16, RoundingMode.HALF_UP);
        Num decimal = DecimalNum.valueOf(90, halfUp);

        assertThat(NotificationReplay.sameState(decimal, decimal)).isTrue();
        assertThat(NotificationReplay.sameState(null, null)).isTrue();
        assertThat(NotificationReplay.sameState(decimal, null)).isFalse();
        assertThat(NotificationReplay.sameState(decimal, DecimalNum.valueOf(90, halfUp))).isTrue();
        assertThat(
                NotificationReplay.sameState(decimal, DecimalNum.valueOf(90, new MathContext(2, RoundingMode.HALF_UP))))
                .isFalse();
        assertThat(
                NotificationReplay.sameState(decimal, DecimalNum.valueOf(90, new MathContext(16, RoundingMode.DOWN))))
                .isFalse();
        assertThat(NotificationReplay.sameState(decimal, DoubleNum.valueOf(90))).isFalse();
        assertThat(NotificationReplay.sameState(DoubleNum.valueOf(90), DoubleNum.valueOf(90))).isTrue();
    }

    @Test
    void customTerminalBarMutationInADependencySeriesIsReplayed() {
        assertTerminalMutationReplayed(source -> new DifferencePercentageIndicator(source, DecimalNum.valueOf(1)));
        assertTerminalMutationReplayed(source -> new PercentageChangeIndicator(source, DecimalNum.valueOf(1)));
    }

    private static void assertTerminalMutationReplayed(Function<Indicator<Num>, Indicator<Num>> percentage) {
        BarSeries backing = new BaseBarSeries("backing",
                List.of(new MutableBar(0, 100), new MutableBar(1, 100), new MutableBar(2, 100)));
        MutableBar terminal = new MutableBar(1, 200);
        BarSeries dependency = new BaseBarSeries("dependency", List.of(new MutableBar(0, 100), terminal));
        ClosePriceIndicator dependencyClose = new ClosePriceIndicator(dependency);
        Indicator<Num> source = new CachedIndicator<>(backing, dependencyClose) {
            @Override
            protected Num calculate(int index) {
                return index <= dependency.getEndIndex() ? dependencyClose.getValue(index)
                        : backing.getBar(index).getClosePrice();
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
        Indicator<Num> indicator = percentage.apply(source);
        assertThat(indicator.getValue(2).isEqual(DecimalNum.valueOf(-50))).as("value %s", indicator.getValue(2))
                .isTrue();

        terminal.close = DecimalNum.valueOf(300);

        assertThat(dependency.getBarHistoryRevision()).isZero();
        Num expected = DecimalNum.valueOf(-200).dividedBy(DecimalNum.valueOf(3));
        assertThat(indicator.getValue(2).minus(expected).abs().isLessThan(DecimalNum.valueOf(1e-9)))
                .as("value %s", indicator.getValue(2))
                .isTrue();
    }

    // A bar mutated without going through its series, so no revision is published.
    private static final class MutableBar implements Bar {

        private static final long serialVersionUID = 1L;
        private final Instant begin;
        private Num close;

        private MutableBar(int minute, double close) {
            this.begin = Instant.EPOCH.plus(Duration.ofMinutes(minute));
            this.close = DecimalNum.valueOf(close);
        }

        @Override
        public Duration getTimePeriod() {
            return Duration.ofMinutes(1);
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
            return DecimalNum.valueOf(1);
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
}
