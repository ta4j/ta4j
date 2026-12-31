/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.statistics;

import java.util.List;
import java.math.MathContext;
import java.math.RoundingMode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import static org.ta4j.core.TestUtils.assertNumEquals;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.FixedIndicator;
import org.ta4j.core.indicators.helpers.VolumeIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.NumFactory;

public class CovarianceIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    private Indicator<Num> close, volume;

    public CovarianceIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @BeforeEach
    public void setUp() {
        int i = 20;
        var now = Instant.now();
        BarSeries data = new MockBarSeriesBuilder().withNumFactory(numFactory).build();

        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(6).volume(100).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(7).volume(105).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(9).volume(130).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(12).volume(160).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(11).volume(150).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(10).volume(130).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(11).volume(95).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(13).volume(120).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(15).volume(180).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(12).volume(160).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(8).volume(150).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(4).volume(200).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(3).volume(150).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(4).volume(85).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(3).volume(70).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(5).volume(90).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(8).volume(100).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(9).volume(95).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(11).volume(110).add();
        data.barBuilder().endTime(now.minusSeconds(i)).closePrice(10).volume(95).add();
        close = new ClosePriceIndicator(data);
        volume = new VolumeIndicator(data, 2);
    }

    @Test
    public void usingBarCount5UsingClosePriceAndVolume() {
        var covar = new CovarianceIndicator(close, volume, 5);

        assertNumEquals(0, covar.getValue(0));
        assertNumEquals(26.25, covar.getValue(1));
        assertNumEquals(63.3333, covar.getValue(2));
        assertNumEquals(143.75, covar.getValue(3));
        assertNumEquals(156, covar.getValue(4));
        assertNumEquals(60.8, covar.getValue(5));
        assertNumEquals(15.2, covar.getValue(6));
        assertNumEquals(-17.6, covar.getValue(7));
        assertNumEquals(4, covar.getValue(8));
        assertNumEquals(11.6, covar.getValue(9));
        assertNumEquals(-14.4, covar.getValue(10));
        assertNumEquals(-100.2, covar.getValue(11));
        assertNumEquals(-70.0, covar.getValue(12));
        assertNumEquals(24.6, covar.getValue(13));
        assertNumEquals(35.0, covar.getValue(14));
        assertNumEquals(-19.0, covar.getValue(15));
        assertNumEquals(-47.8, covar.getValue(16));
        assertNumEquals(11.4, covar.getValue(17));
        assertNumEquals(55.8, covar.getValue(18));
        assertNumEquals(33.4, covar.getValue(19));
    }

    @Test
    public void constantSourceHasZeroCovariance() {
        Indicator<Num> constant = new FixedIndicator<>(close.getBarSeries(), numFactory.numOf(0.1),
                numFactory.numOf(0.1), numFactory.numOf(0.1), numFactory.numOf(0.1));
        var covar = new CovarianceIndicator(constant, volume, 4);

        assertNumEquals(0, covar.getValue(3));
    }

    @Test
    public void firstValueShouldBeZero() {
        var covar = new CovarianceIndicator(close, volume, 5);
        assertNumEquals(0, covar.getValue(0));
    }

    @Test
    public void shouldBeZeroWhenBarCountIs1() {
        var covar = new CovarianceIndicator(close, volume, 1);
        assertNumEquals(0, covar.getValue(3));
        assertNumEquals(0, covar.getValue(8));
    }

    @Test
    public void preservesFiniteCovarianceWhenAnchorDifferencesOverflow() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        Indicator<Num> large = new FixedIndicator<>(series, numFactory.numOf(-1e308), numFactory.numOf(1e308));
        Indicator<Num> small = new FixedIndicator<>(series, numFactory.numOf(-1e-308), numFactory.numOf(1e-308));

        Num expected = numFactory.numOf(1e308).multipliedBy(numFactory.numOf(1e-308));
        assertNumEquals(expected, new CovarianceIndicator(large, small, 2).getValue(1));
        assertNumEquals(expected, new CovarianceIndicator(small, large, 2).getValue(1));

        small = new FixedIndicator<>(series, numFactory.numOf(-Double.MIN_VALUE), numFactory.numOf(Double.MIN_VALUE));
        Num expectedTiny = numFactory.numOf(1e308).multipliedBy(numFactory.numOf(Double.MIN_VALUE));
        assertNumEquals(1, new CovarianceIndicator(large, small, 2).getValue(1).dividedBy(expectedTiny));
        assertNumEquals(1, new CovarianceIndicator(small, large, 2).getValue(1).dividedBy(expectedTiny));

        BarSeries threeBars = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3).build();
        large = new FixedIndicator<>(threeBars, numFactory.numOf(-1e308), numFactory.zero(), numFactory.numOf(1e308));
        small = new FixedIndicator<>(threeBars, numFactory.numOf(-1e-308), numFactory.zero(), numFactory.numOf(1e-308));
        Num expectedThree = expected.multipliedBy(numFactory.two()).dividedBy(numFactory.numOf(3));
        assertNumEquals(expectedThree, new CovarianceIndicator(large, small, 3).getValue(2), 1e-14);
        assertNumEquals(expectedThree, new CovarianceIndicator(small, large, 3).getValue(2), 1e-14);
    }

    @Test
    public void missingSingletonAtRetainedIndexIsUnavailable() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        series.setMaximumBarCount(1);
        Indicator<Num> missing = new FixedIndicator<>(series, NaN.NaN, NaN.NaN);
        Indicator<Num> valid = new FixedIndicator<>(series, numFactory.one(), numFactory.two());

        assertThat(new CovarianceIndicator(missing, valid, 1).getValue(1).isNaN()).isTrue();
        assertThat(new CovarianceIndicator(valid, missing, 1).getValue(1).isNaN()).isTrue();
    }

    @Test
    public void missingSingletonDuringZeroOriginWarmupIsUnavailable() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1).build();
        Indicator<Num> missing = new FixedIndicator<>(series, NaN.NaN);
        Indicator<Num> valid = new FixedIndicator<>(series, numFactory.one());

        assertThat(new CovarianceIndicator(missing, valid, 2).getValue(0).isNaN()).isTrue();
        assertThat(new CovarianceIndicator(valid, missing, 2).getValue(0).isNaN()).isTrue();
    }

    @Test
    public void largeOffsetsKeepExactCovariance() {
        for (NumFactory factory : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance(34))) {
            BarSeries series = new MockBarSeriesBuilder().withNumFactory(factory).withData(1, 2).build();
            Num low = factory.numOf("10000000000000000");
            Num high = factory.numOf("10000000000000002");
            Indicator<Num> up = new FixedIndicator<>(series, low, high);
            Indicator<Num> down = new FixedIndicator<>(series, high, low);

            assertNumEquals(1, new CovarianceIndicator(up, up, 2).getValue(1));
            assertNumEquals(-1, new CovarianceIndicator(up, down, 2).getValue(1));
        }
    }

    @Test
    public void anchorsWindowAtBeginIndexAfterRemoval() {
        // Evict the first four bars so beginIndex = 4; the retained (close, volume)
        // pairs sit at absolute indices 4..9: (5,10) (6,5) (7,14) (8,7) (9,18) (10,9).
        int i = 10;
        var now = Instant.now();
        BarSeries pruned = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        double[] closes = { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 };
        double[] volumes = { 4, 1, 6, 3, 10, 5, 14, 7, 18, 9 };
        for (int j = 0; j < closes.length; j++) {
            pruned.barBuilder().endTime(now.minusSeconds(i--)).closePrice(closes[j]).volume(volumes[j]).add();
        }
        pruned.setMaximumBarCount(6);

        var covar = new CovarianceIndicator(new ClosePriceIndicator(pruned), new VolumeIndicator(pruned, 1), 6);

        assertThat(covar.getValue(7).isNaN()).isTrue();
        assertThat(covar.getValue(8).isNaN()).isTrue();
        assertThat(covar.getCountOfUnstableBars()).isEqualTo(5);
        // Window [4..9]: sum of products = 13.5 over 6 observations
        assertNumEquals(2.25, covar.getValue(9));
    }

    @Test
    public void historicalReplacementAndExpirationUpdateCovariance() {
        BaseBarSeries series = (BaseBarSeries) new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        for (int value = 1; value <= 6; value++) {
            series.barBuilder().openPrice(value).highPrice(value).lowPrice(value).closePrice(value).volume(value).add();
        }
        CovarianceIndicator covariance = new CovarianceIndicator(new ClosePriceIndicator(series),
                new VolumeIndicator(series, 1), 3);
        for (int index = 0; index <= 3; index++) {
            covariance.getValue(index);
        }
        Bar old = series.getBar(1);
        series.replaceBar(1,
                series.barBuilder()
                        .timePeriod(old.getTimePeriod())
                        .endTime(old.getEndTime())
                        .openPrice(20)
                        .highPrice(20)
                        .lowPrice(20)
                        .closePrice(20)
                        .volume(old.getVolume())
                        .build());

        assertNumEquals(-16.0 / 3, covariance.getValue(3));
        assertNumEquals(2.0 / 3, covariance.getValue(4));
    }

    @Test
    public void acceptsAlignedInputsFromSeparateSeries() {
        BarSeries xSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        BarSeries ySeries = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        var now = Instant.now();
        for (int j = 0; j < 5; j++) {
            xSeries.barBuilder().endTime(now.minusSeconds(2L * (4 - j))).closePrice(2 * (j + 1)).add();
            ySeries.barBuilder().endTime(now.minusSeconds(2L * (4 - j))).closePrice(5 * (j + 1)).add();
        }

        var covar = new CovarianceIndicator(new ClosePriceIndicator(xSeries), new ClosePriceIndicator(ySeries), 5);

        // Perfectly linear pairs (2,5), (4,10), (6,15), (8,20), (10,25):
        // population covariance = sum((x - 6)(y - 15)) / 5 = 100 / 5
        assertNumEquals(20, covar.getValue(4));
    }

    @Test
    public void retainedWindowBoundaryRequiresFullStableHistory() {
        BarSeries retained = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5, 6).build();
        retained.setMaximumBarCount(4);
        ClosePriceIndicator source = new ClosePriceIndicator(retained);
        CovarianceIndicator metric = new CovarianceIndicator(source, source, 3);
        assertThat(metric.getCountOfUnstableBars()).isEqualTo(2);
        assertThat(metric.getValue(3).isNaN()).isTrue();
        assertNumEquals(2.0 / 3, metric.getValue(4));
        assertThat(metric.isStable()).isTrue();
        assertThat(new CorrelationCoefficientIndicator(source, source, 3).isStable()).isTrue();
    }

    @Test
    public void retainedHistoryShorterThanTheWindowIsNotStable() {
        BarSeries retained = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5, 6).build();
        retained.setMaximumBarCount(2);
        ClosePriceIndicator source = new ClosePriceIndicator(retained);

        assertThat(new CovarianceIndicator(source, source, 3).isStable()).isFalse();
        assertThat(new CorrelationCoefficientIndicator(source, source, 3).isStable()).isFalse();
    }

    @Test
    public void terminalIndexWindowVisitsSourceExactlyOnce() {
        BarSeries fixture = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1).build();
        BarSeries terminalSeries = new org.ta4j.core.BaseBarSeries("terminal", List.of()) {
            @Override
            public org.ta4j.core.Bar getBar(int index) {
                assertThat(index).isEqualTo(Integer.MAX_VALUE);
                return fixture.getBar(0);
            }

            @Override
            public NumFactory numFactory() {
                return numFactory;
            }

            @Override
            public int getBeginIndex() {
                return Integer.MAX_VALUE;
            }

            @Override
            public int getEndIndex() {
                return Integer.MAX_VALUE;
            }

            @Override
            public int getBarCount() {
                return 1;
            }

            @Override
            public boolean isEmpty() {
                return false;
            }

            @Override
            public int getMaximumBarCount() {
                return 1;
            }

            @Override
            public synchronized BarSeriesChangeSnapshot getBarSeriesChangeSnapshot(long revision) {
                return new BarSeriesChangeSnapshot(0, Integer.MAX_VALUE, Integer.MAX_VALUE - 1, 1, Integer.MAX_VALUE);
            }
        };
        Indicator<Num> source = new org.ta4j.core.indicators.helpers.ConstantIndicator<>(terminalSeries,
                numFactory.one()) {
            @Override
            public Num getValue(int index) {
                assertThat(index).isEqualTo(Integer.MAX_VALUE);
                return numFactory.one();
            }
        };
        CovarianceIndicator metric = new CovarianceIndicator(source, source, 1);
        assertNumEquals(0, metric.calculate(Integer.MAX_VALUE));
    }

    @Test
    public void strictDecimalWindowEndingAtTheLastIndexStaysInsideIt() {
        NumFactory strict = DecimalNumFactory.getInstance(new MathContext(10, RoundingMode.UNNECESSARY));
        int first = Integer.MAX_VALUE - 3;
        BarSeries fixture = new MockBarSeriesBuilder().withNumFactory(strict).withData(1).build();
        BarSeries terminalSeries = new BaseBarSeries("terminal", List.of()) {
            @Override
            public org.ta4j.core.Bar getBar(int index) {
                assertThat(index).isGreaterThanOrEqualTo(first);
                return fixture.getBar(0);
            }

            @Override
            public NumFactory numFactory() {
                return strict;
            }

            @Override
            public int getBeginIndex() {
                return first;
            }

            @Override
            public int getEndIndex() {
                return Integer.MAX_VALUE;
            }

            @Override
            public int getBarCount() {
                return 4;
            }

            @Override
            public boolean isEmpty() {
                return false;
            }

            @Override
            public int getMaximumBarCount() {
                return 4;
            }

            @Override
            public synchronized BarSeriesChangeSnapshot getBarSeriesChangeSnapshot(long revision) {
                return new BarSeriesChangeSnapshot(0, Integer.MAX_VALUE, first - 1, 4, Integer.MAX_VALUE);
            }
        };
        Num[] values = { strict.zero(), strict.zero(), strict.one(), strict.numOf(3) };
        Indicator<Num> source = new org.ta4j.core.indicators.helpers.ConstantIndicator<>(terminalSeries,
                strict.zero()) {
            @Override
            public Num getValue(int index) {
                assertThat(index).isGreaterThanOrEqualTo(first);
                return values[index - first];
            }
        };
        assertThat(new CovarianceIndicator(source, source, 4).calculate(Integer.MAX_VALUE))
                .isEqualByComparingTo(strict.numOf("1.5"));
    }

    @Test
    public void retainedBoundaryAlsoHonorsSourceWarmup() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
                .build();
        series.setMaximumBarCount(8);
        Indicator<Num> source = new ClosePriceIndicator(series) {
            @Override
            public int getCountOfUnstableBars() {
                return 4;
            }
        };
        CovarianceIndicator metric = new CovarianceIndicator(source, source, 3);
        assertThat(metric.getCountOfUnstableBars()).isEqualTo(6);
        assertThat(metric.getValue(7).isNaN()).isTrue();
        assertNumEquals(2.0 / 3, metric.getValue(8));
    }

    @Test
    public void unlimitedPrecisionCovarianceUsesExactCenteredSums() {
        NumFactory unlimited = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(unlimited).withData(1, 2, 3).build();
        Indicator<Num> first = new FixedIndicator<>(series, unlimited.zero(), unlimited.one(), unlimited.one());
        Indicator<Num> second = new FixedIndicator<>(series, unlimited.zero(), unlimited.zero(),
                unlimited.numOf("13.5"));

        assertThat(new CovarianceIndicator(first, second, 3).getValue(2)).isEqualByComparingTo(unlimited.numOf("1.5"));
        assertThat(new CovarianceIndicator(second, first, 3).getValue(2)).isEqualByComparingTo(unlimited.numOf("1.5"));
        assertThat(new CovarianceIndicator(first, first, 3).getValue(2).isNaN()).isTrue();

        Indicator<Num> beyondScale = new FixedIndicator<>(series, unlimited.zero(), unlimited.numOf("1E-2000000000"),
                unlimited.zero());
        assertThat(new CovarianceIndicator(beyondScale, beyondScale, 2).getValue(1).isNaN()).isTrue();

        Num tiny = unlimited.numOf("1E-2147483647");
        Indicator<Num> constant = new FixedIndicator<>(series, tiny, tiny, tiny);
        assertThat(new CovarianceIndicator(constant, constant, 3).getValue(2)).isEqualByComparingTo(unlimited.zero());
    }

    @Test
    public void strictRoundingCovarianceFallsBackToExactSums() {
        NumFactory strict = DecimalNumFactory.getInstance(new MathContext(10, RoundingMode.UNNECESSARY));
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(strict).withData(1, 2, 3, 4).build();
        Indicator<Num> values = new FixedIndicator<>(series, strict.zero(), strict.zero(), strict.one(),
                strict.numOf(3));
        Indicator<Num> thirds = new FixedIndicator<>(series, strict.zero(), strict.zero(), strict.one(), strict.one());

        assertThat(new CovarianceIndicator(values, values, 4).getValue(3)).isEqualByComparingTo(strict.numOf("1.5"));
        assertThat(new CovarianceIndicator(thirds, thirds, 3).getValue(3).isNaN()).isTrue();

        NumFactory twoDigits = DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.UNNECESSARY));
        BarSeries coarse = new MockBarSeriesBuilder().withNumFactory(twoDigits).withData(1, 2, 3, 4).build();
        Indicator<Num> jump = new FixedIndicator<>(coarse, twoDigits.zero(), twoDigits.zero(), twoDigits.zero(),
                twoDigits.numOf(20));
        assertThat(new CovarianceIndicator(jump, jump, 4).getValue(3)).isEqualByComparingTo(twoDigits.numOf(75));
    }

    @Test
    public void extremeFiniteInputsKeepAFiniteCovariance() {
        NumFactory doubles = DoubleNumFactory.getInstance();
        BarSeries firstSeries = new MockBarSeriesBuilder().withNumFactory(doubles).withData(1, 2, 3).build();
        BarSeries secondSeries = new MockBarSeriesBuilder().withNumFactory(doubles).withData(1, 2, 3).build();
        Indicator<Num> huge = new FixedIndicator<>(firstSeries, doubles.zero(), doubles.numOf(1.7e308),
                doubles.numOf(-1.7e308));
        Indicator<Num> tiny = new FixedIndicator<>(secondSeries, doubles.zero(), doubles.numOf(1e-308),
                doubles.numOf(-1e-308));
        assertThat(new CovarianceIndicator(huge, tiny, 3).getValue(2).doubleValue()).isCloseTo(3.4 / 3, within(1e-12));

        Indicator<Num> wide = new FixedIndicator<>(firstSeries, doubles.numOf(-8e307), doubles.numOf(1e308),
                doubles.zero());
        Indicator<Num> narrow = new FixedIndicator<>(secondSeries, doubles.numOf(2), doubles.numOf(5.5),
                doubles.zero());
        assertThat(new CovarianceIndicator(wide, narrow, 2).getValue(1).doubleValue()).isCloseTo(1.575e308,
                within(1e295));

        Indicator<Num> large = new FixedIndicator<>(firstSeries, doubles.zero(), doubles.numOf(1e300), doubles.zero());
        Indicator<Num> minimal = new FixedIndicator<>(secondSeries, doubles.zero(), doubles.numOf(Double.MIN_VALUE),
                doubles.zero());
        assertThat(new CovarianceIndicator(large, minimal, 2).getValue(1).doubleValue())
                .isCloseTo(1.2351641146031164e-24, within(1e-36));
        assertThat(new CovarianceIndicator(minimal, large, 2).getValue(1).doubleValue())
                .isCloseTo(1.2351641146031164e-24, within(1e-36));

        double m = Double.MIN_VALUE;
        Indicator<Num> swing = new FixedIndicator<>(firstSeries, doubles.numOf(-1e300), doubles.numOf(-1e300),
                doubles.numOf(1e300));
        Indicator<Num> subnormal = new FixedIndicator<>(secondSeries, doubles.numOf(3 * m), doubles.numOf(4 * m),
                doubles.numOf(2 * m));
        assertThat(new CovarianceIndicator(swing, subnormal, 3).getValue(2).doubleValue())
                .isCloseTo(-3.293770972274977e-24, within(1e-36));

        Indicator<Num> threeMinimal = new FixedIndicator<>(secondSeries, doubles.zero(), doubles.numOf(3 * m),
                doubles.zero());
        Indicator<Num> fourMinimal = new FixedIndicator<>(secondSeries, doubles.zero(), doubles.numOf(4 * m),
                doubles.zero());
        assertThat(new CovarianceIndicator(large, threeMinimal, 2).getValue(1).doubleValue())
                .isCloseTo(3.705492343809349e-24, within(1e-36));
        assertThat(new CovarianceIndicator(large, fourMinimal, 2).getValue(1).doubleValue())
                .isCloseTo(4.940656458412465e-24, within(1e-36));

        double a = 1e300;
        double u = Math.ulp(a);
        BarSeries fourBars = new MockBarSeriesBuilder().withNumFactory(doubles).withData(1, 2, 3, 4).build();
        BarSeries otherFourBars = new MockBarSeriesBuilder().withNumFactory(doubles).withData(1, 2, 3, 4).build();
        Indicator<Num> ulps = new FixedIndicator<>(fourBars, doubles.numOf(a), doubles.numOf(a + u),
                doubles.numOf(a + 2 * u), doubles.numOf(a + u));
        Indicator<Num> minimalSteps = new FixedIndicator<>(otherFourBars, doubles.zero(), doubles.numOf(4 * m),
                doubles.numOf(8 * m), doubles.numOf(7 * m));
        assertThat(new CovarianceIndicator(ulps, minimalSteps, 4).getValue(3).doubleValue())
                .isCloseTo(1.4693679385278594e-39, within(1e-52));
        Indicator<Num> roundedAway = new FixedIndicator<>(otherFourBars, doubles.zero(), doubles.numOf(4 * m),
                doubles.numOf(8 * m), doubles.numOf(6 * m));
        assertThat(new CovarianceIndicator(ulps, roundedAway, 4).getValue(3).doubleValue())
                .isCloseTo(1.4693679385278594e-39, within(1e-52));

        Indicator<Num> small = new FixedIndicator<>(firstSeries, doubles.zero(), doubles.numOf(1e-200), doubles.zero());
        Indicator<Num> smaller = new FixedIndicator<>(secondSeries, doubles.zero(), doubles.numOf(1e-123),
                doubles.zero());
        assertThat(new CovarianceIndicator(small, smaller, 2).getValue(1).doubleValue()).isEqualTo(Double.MIN_VALUE);

        Indicator<Num> thirteen = new FixedIndicator<>(firstSeries, doubles.zero(), doubles.numOf(13 * 0x1.0p-537),
                doubles.zero());
        Indicator<Num> power = new FixedIndicator<>(secondSeries, doubles.zero(), doubles.numOf(0x1.0p-536),
                doubles.zero());
        assertThat(new CovarianceIndicator(thirteen, power, 2).getValue(1).doubleValue()).isEqualTo(6 * m);

        Indicator<Num> opposite = new FixedIndicator<>(firstSeries, doubles.numOf(-1.7e308), doubles.numOf(1.7e308),
                doubles.zero());
        Indicator<Num> onceMinimal = new FixedIndicator<>(secondSeries, doubles.zero(), doubles.numOf(m),
                doubles.zero());
        assertThat(new CovarianceIndicator(opposite, onceMinimal, 3).getValue(2).doubleValue())
                .isCloseTo(1.7e308 * m / 3, within(1e-28));
    }
}
