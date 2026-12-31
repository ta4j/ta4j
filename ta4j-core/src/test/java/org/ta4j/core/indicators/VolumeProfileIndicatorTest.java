/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.ta4j.core.TestUtils.assertNumEquals;
import static org.ta4j.core.num.NaN.NaN;

import java.math.MathContext;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeriesBuilder;
import org.ta4j.core.ConcurrentBarSeries;
import org.ta4j.core.ConcurrentBarSeriesBuilder;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.ConstantIndicator;
import org.ta4j.core.indicators.helpers.VolumeIndicator;
import org.ta4j.core.indicators.supportresistance.VolumeProfileIndicator;
import org.ta4j.core.indicators.supportresistance.VolumeProfileIndicator.Bin;
import org.ta4j.core.indicators.supportresistance.VolumeProfileIndicator.Level;
import org.ta4j.core.indicators.supportresistance.VolumeProfileIndicator.Profile;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockIndicator;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class VolumeProfileIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    private static final double[] PRICES = { 102, 100, 104, 101, 103, 102 };
    private static final double[] VOLUMES = { 30, 10, 15, 20, 25, 20 };

    public VolumeProfileIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @Override
    protected List<IndicatorSerializationFixture<?>> serializationFixtures() {
        BarSeries series = buildSeries(PRICES, VOLUMES);
        ClosePriceIndicator price = new ClosePriceIndicator(series);
        VolumeIndicator volume = new VolumeIndicator(series, 1);
        // the whole-number tick size must not come back as a row count
        return List.of(
                serializationFixture(series, new VolumeProfileIndicator(price, volume, 4, 5, Level.VALUE_AREA_HIGH)),
                serializationFixture(series,
                        new VolumeProfileIndicator(price, volume, 4, numOf(2), Level.VALUE_AREA_LOW)),
                serializationFixture(series,
                        new VolumeProfileIndicator(price, volume, 0, numOf(0.25), Level.POINT_OF_CONTROL)),
                serializationFixture(series, new VolumeProfileIndicator(series, 3, Level.POINT_OF_CONTROL)));
    }

    @Test
    public void tickSizeProfileExposesPocVahAndVal() {
        BarSeries series = buildSeries(PRICES, VOLUMES);

        // 50 of 120 at 102; 103 (25) beats 101 (20), then 101 (20) beats 104 (15)
        assertNumEquals(102.5, new VolumeProfileIndicator(series, numOf(1), Level.POINT_OF_CONTROL).getValue(5));
        assertNumEquals(104, new VolumeProfileIndicator(series, numOf(1), Level.VALUE_AREA_HIGH).getValue(5));
        assertNumEquals(101, new VolumeProfileIndicator(series, numOf(1), Level.VALUE_AREA_LOW).getValue(5));
    }

    @Test
    public void rowCountProfileExposesPocVahAndVal() {
        BarSeries series = buildSeries(PRICES, VOLUMES);

        // five rows of 0.8 between 100 and 104
        assertNumEquals(102, new VolumeProfileIndicator(series, 5, Level.POINT_OF_CONTROL).getValue(5));
        assertNumEquals(103.2, new VolumeProfileIndicator(series, 5, Level.VALUE_AREA_HIGH).getValue(5));
        assertNumEquals(100.8, new VolumeProfileIndicator(series, 5, Level.VALUE_AREA_LOW).getValue(5));
    }

    @Test
    public void rowsIncludeLowerBoundAndHighestPrice() {
        Profile profile = rowProfile(2, new double[] { 10, 11.5, 12, 14 }, new double[] { 1, 2, 4, 8 });

        assertBins(profile, new double[][] { { 10, 12, 3 }, { 12, 14, 12 } });
    }

    @Test
    public void rowBoundariesHoldForDecimalPrices() {
        Profile profile = rowProfile(3, new double[] { 10, 10.1, 10.2, 10.3 }, new double[] { 1, 2, 4, 8 });

        assertBins(profile, new double[][] { { 10, 10.1, 1 }, { 10.1, 10.2, 2 }, { 10.2, 10.3, 12 } });
    }

    @Test
    public void emptyRowsAreLeftOut() {
        Profile profile = rowProfile(4, new double[] { 10, 18 }, new double[] { 1, 2 });

        assertBins(profile, new double[][] { { 10, 12, 1 }, { 16, 18, 2 } });
    }

    @Test
    public void tickBinsStartAtMultiplesOfTickSize() {
        BarSeries series = buildSeries(new double[5], new double[5]);
        MockIndicator price = new MockIndicator(series, 0, numOf(-1), numOf(0), numOf(4.9), numOf(5), numOf(13));
        MockIndicator volume = new MockIndicator(series, 0, numOf(1), numOf(2), numOf(4), numOf(8), numOf(16));
        VolumeProfileIndicator indicator = new VolumeProfileIndicator(price, volume, 0, numOf(5),
                Level.POINT_OF_CONTROL);

        assertBins(indicator.getProfile(4), new double[][] { { -5, 0, 1 }, { 0, 5, 6 }, { 5, 10, 8 }, { 10, 15, 16 } });
    }

    @Test
    public void decimalPriceOnTickBoundaryBelongsToBinAbove() {
        // 0.3 / 0.1 is below 3 in double arithmetic
        Profile profile = tickProfile(0.1, new double[] { 0.3, 0.6, 0.7 }, new double[] { 1, 2, 4 });

        assertBins(profile, new double[][] { { 0.3, 0.4, 1 }, { 0.6, 0.7, 2 }, { 0.7, 0.8, 4 } });
        // the tolerance only absorbs rounding
        assertBins(tickProfile(1, new double[] { 9.99999, 10 }, new double[] { 1, 2 }),
                new double[][] { { 9, 10, 1 }, { 10, 11, 2 } });
    }

    @Test
    public void equalPricesFormOneBinWithoutHeight() {
        Profile profile = rowProfile(10, new double[] { 50, 50 }, new double[] { 3, 4 });

        assertBins(profile, new double[][] { { 50, 50, 7 } });
        assertLevels(profile, 50, 50, 50);
    }

    @Test
    public void profileConservesVolume() {
        double[] prices = { 99.95, 100, 100.07, 101.33, 98.2, 100.5, 101.33, 97.61, 100.01 };
        double[] volumes = { 5, 17, 3, 29, 11, 2, 23, 7, 13 };
        for (Profile profile : List.of(rowProfile(1, prices, volumes), rowProfile(7, prices, volumes),
                rowProfile(1000, prices, volumes), tickProfile(0.05, prices, volumes),
                tickProfile(0.3, prices, volumes), tickProfile(1000, prices, volumes))) {
            Num binned = numFactory.zero();
            for (Bin bin : profile.bins()) {
                binned = binned.plus(bin.volume());
            }
            assertNumEquals(110, binned);
            assertNumEquals(110, profile.totalVolume());
        }
    }

    @Test
    public void pointOfControlTiePrefersLowerPrice() {
        assertLevels(tickProfile(1, new double[] { 12, 10, 11 }, new double[] { 40, 40, 20 }), 10.5, 13, 10);
        assertNumEquals(10.5, rowProfile(3, new double[] { 13, 10 }, new double[] { 5, 5 }).pointOfControl());
    }

    @Test
    public void valueAreaTiePrefersLowerBin() {
        // 60 of 100 at 11, then either neighbour reaches 70%
        assertLevels(tickProfile(1, new double[] { 12, 11, 10 }, new double[] { 20, 60, 20 }), 11.5, 12, 10);
    }

    @Test
    public void valueAreaStopsAtSeventyPercent() {
        assertLevels(tickProfile(1, new double[] { 10, 11 }, new double[] { 70, 30 }), 10.5, 11, 10);
        assertLevels(tickProfile(1, new double[] { 10, 11 }, new double[] { 69, 31 }), 10.5, 12, 10);
    }

    @Test
    public void valueAreaGrowsOnOtherSideWhenOneIsExhausted() {
        assertLevels(tickProfile(1, new double[] { 10, 11, 12, 13 }, new double[] { 30, 20, 25, 25 }), 10.5, 13, 10);
        assertLevels(tickProfile(1, new double[] { 13, 12, 11, 10 }, new double[] { 30, 20, 25, 25 }), 13.5, 14, 11);
    }

    @Test
    public void valueAreaStepsOverEmptyBinsOnBothSides() {
        // 12 is two bins above 10 and is reached before 5, five bins below
        assertLevels(tickProfile(1, new double[] { 10, 12, 5 }, new double[] { 60, 15, 25 }), 10.5, 13, 10);
        // both are three bins away, so the volume decides
        assertLevels(tickProfile(1, new double[] { 10, 13, 7 }, new double[] { 60, 15, 25 }), 10.5, 11, 7);
        // after stepping over 9 and 11, 12 and 13 have volume while 8 is empty
        assertLevels(tickProfile(1, new double[] { 10, 12, 13, 7 }, new double[] { 50, 10, 10, 30 }), 10.5, 14, 10);
        // 9 and 11 were stepped over together, so 7 and 14 (or 6 and 13) are then
        // equally far away
        assertLevels(tickProfile(1, new double[] { 10, 12, 14, 7 }, new double[] { 50, 10, 10, 30 }), 10.5, 13, 7);
        assertLevels(tickProfile(1, new double[] { 10, 8, 6, 13 }, new double[] { 50, 10, 10, 30 }), 10.5, 14, 8);
        // an adjacent bin wins over a heavier one further away
        assertLevels(tickProfile(1, new double[] { 100, 101, 50 }, new double[] { 100, 40, 41 }), 100.5, 102, 100);
    }

    @Test
    public void movingWindowDropsOldBars() {
        BarSeries series = buildSeries(new double[] { 10, 20, 21, 20, 30 }, new double[] { 1000, 5, 1, 2, 50 });
        ClosePriceIndicator price = new ClosePriceIndicator(series);
        VolumeIndicator volume = new VolumeIndicator(series, 1);
        VolumeProfileIndicator byTick = new VolumeProfileIndicator(price, volume, 3, numOf(1), Level.POINT_OF_CONTROL);
        VolumeProfileIndicator byRow = new VolumeProfileIndicator(price, volume, 3, 2, Level.VALUE_AREA_LOW);

        assertThat(byTick.getCountOfUnstableBars()).isEqualTo(2);
        assertThat(byTick.getValue(1).isNaN()).isTrue();
        assertUndefined(byTick.getProfile(1));
        assertNumEquals(10.5, byTick.getValue(2));
        assertNumEquals(20.5, byTick.getValue(3));
        assertNumEquals(30.5, byTick.getValue(4));
        assertBins(byTick.getProfile(3), new double[][] { { 20, 21, 7 }, { 21, 22, 1 } });

        // the rows follow the price range of the window
        assertNumEquals(10, byRow.getValue(2));
        assertNumEquals(20, byRow.getValue(3));
        assertNumEquals(25, byRow.getValue(4));
    }

    @Test
    public void fullHistoryStartsAtFirstRetainedBar() {
        BarSeries series = buildSeries(new double[] { 10, 20, 21 }, new double[] { 1000, 5, 1 });
        VolumeProfileIndicator indicator = new VolumeProfileIndicator(series, numOf(1), Level.POINT_OF_CONTROL);
        assertNumEquals(10.5, indicator.getValue(1));
        assertNumEquals(10.5, indicator.getValue(2));

        series.setMaximumBarCount(2);

        assertNumEquals(20.5, indicator.getValue(1));
        assertNumEquals(20.5, indicator.getValue(2));
        // a removed bar refers to the first retained one
        assertNumEquals(20.5, indicator.getValue(0));
        assertThat(indicator.getProfile(0)).isEqualTo(indicator.getProfile(1));
    }

    @Test
    public void movingWindowWarmsUpAgainAfterBarsAreRemoved() {
        BarSeries series = buildSeries(new double[] { 10, 20, 21, 20, 30 }, new double[] { 1000, 5, 1, 2, 50 });
        series.setMaximumBarCount(4);
        VolumeProfileIndicator indicator = new VolumeProfileIndicator(new ClosePriceIndicator(series),
                new VolumeIndicator(series, 1), 3, numOf(1), Level.POINT_OF_CONTROL);

        // the first retained bar is 1, so the first full window ends at 3
        assertThat(indicator.getValue(2).isNaN()).isTrue();
        assertUndefined(indicator.getProfile(2));
        assertNumEquals(20.5, indicator.getValue(3));
        assertNumEquals(30.5, indicator.getValue(4));
    }

    @Test
    public void unstableBarsIncludeInputWarmupAndLookback() {
        BarSeries series = buildSeries(new double[] { 1, 1, 1, 1, 1 }, new double[] { 1, 1, 1, 1, 1 });
        MockIndicator price = new MockIndicator(series, 2, numOf(1000), numOf(1000), numOf(5), numOf(6), numOf(7));
        MockIndicator volume = new MockIndicator(series, 1, numOf(9), numOf(9), numOf(1), numOf(2), numOf(4));
        VolumeProfileIndicator indicator = new VolumeProfileIndicator(price, volume, 2, numOf(1),
                Level.POINT_OF_CONTROL);

        assertThat(indicator.getCountOfUnstableBars()).isEqualTo(3);
        assertThat(indicator.getValue(2).isNaN()).isTrue();
        assertNumEquals(6.5, indicator.getValue(3));

        // the full history also leaves out the bars before the inputs are stable
        VolumeProfileIndicator fullHistory = new VolumeProfileIndicator(price, volume, 0, numOf(1),
                Level.POINT_OF_CONTROL);
        assertThat(fullHistory.getCountOfUnstableBars()).isEqualTo(2);
        assertThat(fullHistory.getValue(1).isNaN()).isTrue();
        assertBins(fullHistory.getProfile(4), new double[][] { { 5, 6, 1 }, { 6, 7, 2 }, { 7, 8, 4 } });
        assertNumEquals(7.5, fullHistory.getValue(4));
    }

    @Test
    public void unusableBarsAreIgnored() {
        Num infinity = DoubleNumFactory.getInstance().numOf(Double.POSITIVE_INFINITY);
        List<Num> prices = Arrays.asList(numOf(10), NaN, numOf(500), numOf(500), numOf(500), infinity, numOf(12));
        List<Num> volumes = Arrays.asList(numOf(3), numOf(100), NaN, numOf(0), numOf(-100), numOf(100), numOf(1));
        BarSeries series = buildSeries(new double[7], new double[7]);
        VolumeProfileIndicator indicator = new VolumeProfileIndicator(new MockIndicator(series, prices),
                new MockIndicator(series, volumes), 0, 2, Level.POINT_OF_CONTROL);

        assertBins(indicator.getProfile(6), new double[][] { { 10, 11, 3 }, { 11, 12, 1 } });
        assertNumEquals(10.5, indicator.getValue(6));
    }

    @Test
    public void profileWithoutVolumeIsUndefined() {
        assertUndefined(rowProfile(5, new double[] { 10, 11 }, new double[] { 0, 0 }));
        assertUndefined(tickProfile(1, new double[] { 10, 11 }, new double[] { 0, 0 }));

        BarSeries empty = buildSeries(new double[0], new double[0]);
        for (Level level : Level.values()) {
            assertThat(new VolumeProfileIndicator(empty, 5, level).getValue(0).isNaN()).isTrue();
            assertUndefined(new VolumeProfileIndicator(empty, numOf(1), level).getProfile(0));
        }
    }

    @Test
    public void unrepresentableBoundsAreUndefined() {
        NumFactory unlimited = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(unlimited).build();
        addBars(series, new double[] { 0, 0.4, 1 }, new double[] { 1, 2, 1 });

        // a third of the range has no finite decimal form, a half has
        assertThat(new VolumeProfileIndicator(series, 3, Level.POINT_OF_CONTROL).getValue(2).isNaN()).isTrue();
        assertNumEquals(0.25, new VolumeProfileIndicator(series, 2, Level.POINT_OF_CONTROL).getValue(2));
    }

    @Test
    public void tickSizeRequiresDistinctBoundsAndInteriorMidpoint() {
        NumFactory precisionFactory = numFactory instanceof DecimalNumFactory ? DecimalNumFactory.getInstance(34)
                : numFactory;
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(precisionFactory).build();
        addBars(series, new double[] { 1e16, 10000000000000002d }, new double[] { 1, 2 });

        VolumeProfileIndicator collapsed = new VolumeProfileIndicator(series, precisionFactory.one(),
                Level.POINT_OF_CONTROL);
        VolumeProfileIndicator roundedMidpoint = new VolumeProfileIndicator(series, precisionFactory.two(),
                Level.POINT_OF_CONTROL);

        if (precisionFactory instanceof DoubleNumFactory) {
            assertUndefined(collapsed.getProfile(0));
            assertThat(collapsed.getValue(0).isNaN()).isTrue();
            assertUndefined(roundedMidpoint.getProfile(1));
            assertThat(roundedMidpoint.getValue(1).isNaN()).isTrue();
        } else {
            assertThat(collapsed.getValue(0)).isEqualByComparingTo(precisionFactory.numOf("10000000000000000.5"));
            assertThat(roundedMidpoint.getValue(1)).isEqualByComparingTo(precisionFactory.numOf("10000000000000003"));
        }

        // A wider bin at the same scale has a representable midpoint in both number
        // types.
        VolumeProfileIndicator wide = new VolumeProfileIndicator(series, precisionFactory.numOf(4),
                Level.POINT_OF_CONTROL);
        Profile profile = wide.getProfile(1);
        assertThat(profile.bins()).hasSize(1);
        assertThat(profile.bins().getFirst().lowerBound())
                .isEqualByComparingTo(precisionFactory.numOf("10000000000000000"));
        assertThat(profile.bins().getFirst().upperBound())
                .isEqualByComparingTo(precisionFactory.numOf("10000000000000004"));
        assertThat(profile.pointOfControl()).isEqualByComparingTo(precisionFactory.numOf("10000000000000002"));
        assertNumEquals(11, tickProfile(2, new double[] { 10 }, new double[] { 1 }).pointOfControl());
    }

    @Test
    public void rowCountRequiresDistinctBoundsUnlessAllPricesAreEqual() {
        NumFactory precisionFactory = numFactory instanceof DecimalNumFactory ? DecimalNumFactory.getInstance(34)
                : numFactory;
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(precisionFactory).build();
        addBars(series, new double[] { 1e16, 10000000000000002d }, new double[] { 2, 1 });

        VolumeProfileIndicator indicator = new VolumeProfileIndicator(series, 4, Level.POINT_OF_CONTROL);
        Profile flat = indicator.getProfile(0);
        assertThat(flat.bins()).hasSize(1);
        assertThat(flat.pointOfControl()).isEqualByComparingTo(precisionFactory.numOf("10000000000000000"));

        if (precisionFactory instanceof DoubleNumFactory) {
            assertUndefined(indicator.getProfile(1));
            assertThat(indicator.getValue(1).isNaN()).isTrue();
        } else {
            assertThat(indicator.getValue(1)).isEqualByComparingTo(precisionFactory.numOf("10000000000000000.25"));
        }
    }

    @Test
    public void tickSizeFromAnotherNumFactoryIsConverted() {
        BarSeries series = buildSeries(PRICES, VOLUMES);
        for (NumFactory other : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            assertNumEquals(102.5, new VolumeProfileIndicator(series, other.one(), Level.POINT_OF_CONTROL).getValue(5));
        }
    }

    @Test
    public void rejectsInvalidArguments() {
        BarSeries series = buildSeries(PRICES, VOLUMES);
        ClosePriceIndicator price = new ClosePriceIndicator(series);
        VolumeIndicator volume = new VolumeIndicator(series, 1);
        VolumeIndicator otherVolume = new VolumeIndicator(buildSeries(PRICES, VOLUMES), 1);
        Level level = Level.POINT_OF_CONTROL;

        for (int rowCount : new int[] { 0, -1 }) {
            assertThrows(IllegalArgumentException.class, () -> new VolumeProfileIndicator(series, rowCount, level));
        }
        Num infinity = DoubleNumFactory.getInstance().numOf(Double.POSITIVE_INFINITY);
        for (Num tickSize : List.of(numOf(0), numOf(-1), NaN, infinity)) {
            assertThrows(IllegalArgumentException.class, () -> new VolumeProfileIndicator(series, tickSize, level));
        }
        assertThrows(NullPointerException.class, () -> new VolumeProfileIndicator(series, (Num) null, level));
        assertThrows(NullPointerException.class, () -> new VolumeProfileIndicator(series, 5, null));
        assertThrows(NullPointerException.class, () -> new VolumeProfileIndicator(null, volume, 0, 5, level));
        assertThrows(NullPointerException.class, () -> new VolumeProfileIndicator(price, null, 0, numOf(1), level));
        assertThrows(IllegalArgumentException.class, () -> new VolumeProfileIndicator(price, otherVolume, 0, 5, level));
    }

    private Profile rowProfile(int rowCount, double[] prices, double[] volumes) {
        return new VolumeProfileIndicator(buildSeries(prices, volumes), rowCount, Level.POINT_OF_CONTROL)
                .getProfile(prices.length - 1);
    }

    private Profile tickProfile(double tickSize, double[] prices, double[] volumes) {
        return new VolumeProfileIndicator(buildSeries(prices, volumes), numOf(tickSize), Level.POINT_OF_CONTROL)
                .getProfile(prices.length - 1);
    }

    @Test
    public void profileReadDuringHistoricalCorrectionDescribesOneRevision() {
        for (boolean laterBar : new boolean[] { false, true }) {
            Profile during = readDuringCorrection(laterBar, VolumeProfileIndicator::getProfile);
            assertCorrectedProfile(during);
            assertCorrectedProfile(readDuringCorrection(laterBar, (indicator, index) -> {
                indicator.getProfile(index);
                return indicator.getProfile(index);
            }));
        }
    }

    @Test
    public void valueReadDuringHistoricalCorrectionDescribesOneRevision() {
        for (boolean laterBar : new boolean[] { false, true }) {
            assertNumEquals(20.5, readDuringCorrection(laterBar, VolumeProfileIndicator::getValue));
            assertNumEquals(20.5, readDuringCorrection(laterBar, (indicator, index) -> {
                indicator.getValue(index);
                return indicator.getValue(index);
            }));
        }
    }

    /**
     * Replaces bar 0 from another thread after the indicator has read its old close
     * and before it reads its volume, then returns {@code read} at index 1.
     */
    private <T> T readDuringCorrection(boolean laterBar, BiFunction<VolumeProfileIndicator, Integer, T> read) {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withNumFactory(numFactory).build();
        appendTimedBar(series, 0, 10, 5);
        appendTimedBar(series, 1, 30, 7);
        if (laterBar) {
            appendTimedBar(series, 2, 40, 3);
        }
        Bar old = series.getBar(0);
        Bar replacement = series.barBuilder()
                .timePeriod(old.getTimePeriod())
                .endTime(old.getEndTime())
                .openPrice(20)
                .highPrice(120)
                .lowPrice(-80)
                .closePrice(20)
                .volume(9)
                .build();
        ClosePriceIndicator price = new ClosePriceIndicator(series) {
            private boolean first = true;

            @Override
            public Num getValue(int index) {
                Num close = super.getValue(index);
                if (index == 0 && first) {
                    first = false;
                    try {
                        CompletableFuture.runAsync(() -> series.replaceBar(0, replacement)).get(2, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
                return close;
            }
        };
        VolumeProfileIndicator indicator = new VolumeProfileIndicator(price, new VolumeIndicator(series, 1), 0,
                numFactory.one(), Level.POINT_OF_CONTROL);
        return read.apply(indicator, 1);
    }

    private static void assertCorrectedProfile(Profile profile) {
        assertBins(profile, new double[][] { { 20, 21, 9 }, { 30, 31, 7 } });
        assertNumEquals(16, profile.totalVolume());
        assertLevels(profile, 20.5, 31, 20);
    }

    private static void appendTimedBar(BarSeries series, int index, double close, double volume) {
        series.barBuilder()
                .timePeriod(Duration.ofSeconds(1))
                .endTime(Instant.EPOCH.plusSeconds(index + 1L))
                .openPrice(close)
                .highPrice(close + 100)
                .lowPrice(close - 100)
                .closePrice(close)
                .volume(volume)
                .add();
    }

    private static void assertLevels(Profile profile, double pointOfControl, double valueAreaHigh,
            double valueAreaLow) {
        assertNumEquals(pointOfControl, profile.pointOfControl());
        assertNumEquals(valueAreaHigh, profile.valueAreaHigh());
        assertNumEquals(valueAreaLow, profile.valueAreaLow());
    }

    @Test
    public void lastIntIndexIsReadOnce() {
        BarSeries series = buildSeries(new double[] { 10 }, new double[] { 5 });
        BarSeries last = new BaseBarSeriesBuilder().withNumFactory(numFactory)
                .withBars(series.getBarData())
                .withBeginIndex(Integer.MAX_VALUE)
                .build();
        VolumeProfileIndicator indicator = new VolumeProfileIndicator(last, numOf(1), Level.POINT_OF_CONTROL);

        Profile profile = indicator.getProfile(Integer.MAX_VALUE);
        assertBins(profile, new double[][] { { 10, 11, 5 } });
        assertNumEquals(5, profile.totalVolume());
        assertNumEquals(10.5, profile.pointOfControl());
        assertNumEquals(10, profile.valueAreaLow());
        assertNumEquals(11, profile.valueAreaHigh());
        assertNumEquals(10.5, indicator.getValue(Integer.MAX_VALUE));
    }

    @Test
    public void futureIndexIsRejected() {
        BarSeries series = buildSeries(new double[] { 10 }, new double[] { 5 });
        VolumeProfileIndicator constant = new VolumeProfileIndicator(new ConstantIndicator<>(series, numOf(10)),
                new ConstantIndicator<>(series, numOf(5)), 0, numOf(1), Level.POINT_OF_CONTROL);
        VolumeProfileIndicator warmingUp = new VolumeProfileIndicator(new ClosePriceIndicator(series),
                new VolumeIndicator(series, 1), 3, numOf(1), Level.POINT_OF_CONTROL);

        assertThrows(IndexOutOfBoundsException.class, () -> constant.getProfile(1));
        assertThrows(IndexOutOfBoundsException.class, () -> warmingUp.getProfile(1));
        assertNumEquals(5, constant.getProfile(0).totalVolume());
        assertUndefined(warmingUp.getProfile(0));
    }

    @Test
    public void everyNonPositiveLookbackSelectsFullHistory() {
        BarSeries series = buildSeries(new double[] { 10 }, new double[] { 5 });
        Profile expected = null;
        for (int lookback : new int[] { Integer.MIN_VALUE, -1, 0 }) {
            VolumeProfileIndicator full = new VolumeProfileIndicator(new ClosePriceIndicator(series),
                    new VolumeIndicator(series, 1), lookback, numOf(1), Level.POINT_OF_CONTROL);

            assertThat(full.getCountOfUnstableBars()).isZero();
            assertNumEquals(10.5, full.getValue(0));
            Profile profile = full.getProfile(0);
            if (expected == null) {
                expected = profile;
            }
            assertThat(profile).isEqualTo(expected);
        }
    }

    /** Each expected bin is lower bound, upper bound, volume. */
    private static void assertBins(Profile profile, double[][] expected) {
        assertThat(profile.bins()).hasSize(expected.length);
        for (int i = 0; i < expected.length; i++) {
            Bin bin = profile.bins().get(i);
            assertNumEquals(expected[i][0], bin.lowerBound());
            assertNumEquals(expected[i][1], bin.upperBound());
            assertNumEquals(expected[i][2], bin.volume());
        }
    }

    private static void assertUndefined(Profile profile) {
        assertThat(profile.bins()).isEmpty();
        assertThat(profile.totalVolume().isNaN()).isTrue();
        assertThat(profile.pointOfControl().isNaN()).isTrue();
        assertThat(profile.valueAreaHigh().isNaN()).isTrue();
        assertThat(profile.valueAreaLow().isNaN()).isTrue();
    }

    private BarSeries buildSeries(double[] closes, double[] volumes) {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        addBars(series, closes, volumes);
        return series;
    }

    /** Highs and lows are far away: only the close price receives volume. */
    private static void addBars(BarSeries series, double[] closes, double[] volumes) {
        for (int i = 0; i < closes.length; i++) {
            series.barBuilder()
                    .openPrice(closes[i])
                    .highPrice(closes[i] + 100)
                    .lowPrice(closes[i] - 100)
                    .closePrice(closes[i])
                    .volume(volumes[i])
                    .add();
        }
    }
}
