/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.elliott;

import static org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport.assertIndicatorRoundTrips;

import static org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport.serializationSeries;
import static org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport.stableIndexes;

import org.ta4j.core.indicators.elliott.ElliottDegree;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.HighPriceIndicator;
import org.ta4j.core.indicators.helpers.LowPriceIndicator;
import org.ta4j.core.indicators.zigzag.ZigZagStateIndicator;
import org.ta4j.core.indicators.helpers.FixedIndicator;
import org.ta4j.core.indicators.AbstractRecentSwingIndicator;
import org.ta4j.core.indicators.RecentSwingIndicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;
import org.ta4j.core.Indicator;
import org.ta4j.core.BarSeries;

class ElliottSwingIndicatorTest {

    @Test
    void preservesCompleteSnapshotsAcrossStorageBoundariesAndOutOfOrderReads() {
        BarSeries series = new MockBarSeriesBuilder().build();
        for (int index = 0; index < 1029; index++) {
            double price = index % 2 == 0 ? 10 : 20;
            series.barBuilder().openPrice(price).highPrice(price).lowPrice(price).closePrice(price).volume(0).add();
        }
        ElliottSwingIndicator indicator = new ElliottSwingIndicator(series, 1, 1, 0, ElliottDegree.MINOR);
        List<List<ElliottSwing>> snapshots = new ArrayList<>();
        List<List<ElliottSwing>> expectedSnapshots = new ArrayList<>();
        for (int index : new int[] { 34, 35, 1026, 1027, 12, 33, 1028 }) {
            List<ElliottSwing> expected = new ArrayList<>();
            for (int pivot = 1; pivot < index - 1; pivot++) {
                expected.add(new ElliottSwing(pivot, pivot + 1, series.getBar(pivot).getClosePrice(),
                        series.getBar(pivot + 1).getClosePrice(), ElliottDegree.MINOR));
            }
            List<ElliottSwing> snapshot = indicator.getValue(index);
            assertThat(snapshot).containsExactlyElementsOf(expected);
            snapshots.add(snapshot);
            expectedSnapshots.add(List.copyOf(expected));
        }
        for (int index = 0; index < snapshots.size(); index++) {
            assertThat(snapshots.get(index)).containsExactlyElementsOf(expectedSnapshots.get(index));
        }
        List<ElliottSwing> snapshot = snapshots.get(0);
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add(snapshot.get(0)));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.set(0, snapshot.get(0)));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.remove(0));
    }

    @Test
    void sharesUnchangedSwingsWithoutChangingReplacedPivotSnapshots() {
        BarSeries series = new MockBarSeriesBuilder().withData(2, 10, 4, 12, 8, 14, 3).build();
        ClosePriceIndicator price = new ClosePriceIndicator(series);
        ElliottSwingIndicator indicator = new ElliottSwingIndicator(
                new FixedRecentSwingIndicator(series, price, List.of(1, 3, 5)),
                new FixedRecentSwingIndicator(series, price, List.of(0, 2, 6)), ElliottDegree.MINOR);

        List<ElliottSwing> original = indicator.getValue(3);
        List<ElliottSwing> replacement = indicator.getValue(5);
        List<ElliottSwing> extended = indicator.getValue(6);

        assertThat(original).hasSize(3);
        assertThat(replacement).hasSize(3);
        assertThat(replacement.get(0)).isSameAs(original.get(0));
        assertThat(replacement.get(1)).isSameAs(original.get(1));
        assertThat(original.get(2).toIndex()).isEqualTo(3);
        assertThat(replacement.get(2).toIndex()).isEqualTo(5);
        assertThat(extended).hasSize(4);
        assertThat(extended.subList(0, 3)).containsExactlyElementsOf(replacement);
        assertThat(original.get(2).toPrice()).isEqualByComparingTo(series.numFactory().numOf(12));
    }

    @Test
    void correctionsAndTerminalUpdatesLeavePublishedSnapshotsUnchanged() {
        for (NumFactory factory : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            BarSeries series = new MockBarSeriesBuilder().withNumFactory(factory).build();
            for (double price : new double[] { 10, 12, 9, 13, 8, 14, 7, 15, 6, 16, 5 }) {
                series.barBuilder().openPrice(price).highPrice(price).lowPrice(price).closePrice(price).volume(0).add();
            }
            ElliottSwingIndicator indicator = new ElliottSwingIndicator(series, 1, 1, 0, ElliottDegree.MINOR);
            List<ElliottSwing> original = indicator.getValue(8);
            List<ElliottSwing> expectedOriginal = List.copyOf(original);
            series.getBar(3).addPrice(factory.numOf(30));
            List<ElliottSwing> corrected = indicator.getValue(8);
            assertThat(corrected)
                    .isEqualTo(new ElliottSwingIndicator(series, 1, 1, 0, ElliottDegree.MINOR).getValue(8));
            assertThat(corrected).isNotEqualTo(original);
            assertThat(original).containsExactlyElementsOf(expectedOriginal);

            List<ElliottSwing> terminal = indicator.getValue(series.getEndIndex());
            List<ElliottSwing> expectedTerminal = List.copyOf(terminal);
            series.getLastBar().addPrice(factory.numOf(40));
            assertThat(indicator.getValue(series.getEndIndex())).isEqualTo(
                    new ElliottSwingIndicator(series, 1, 1, 0, ElliottDegree.MINOR).getValue(series.getEndIndex()));
            series.barBuilder().openPrice(4).highPrice(4).lowPrice(4).closePrice(4).volume(0).add();
            assertThat(indicator.getValue(series.getEndIndex())).isEqualTo(
                    new ElliottSwingIndicator(series, 1, 1, 0, ElliottDegree.MINOR).getValue(series.getEndIndex()));
            assertThat(terminal).containsExactlyElementsOf(expectedTerminal);
            assertThat(original).containsExactlyElementsOf(expectedOriginal);
        }
    }

    @Test
    void equalPriceCorrectionsPreserveArithmeticContexts() {
        MathContext initialContext = new MathContext(3, RoundingMode.HALF_UP);
        for (MathContext correctedContext : List.of(new MathContext(6, RoundingMode.HALF_UP),
                new MathContext(3, RoundingMode.DOWN))) {
            for (int correctedIndex : new int[] { 0, 1 }) {
                BarSeries series = new MockBarSeriesBuilder().withNumFactory(DecimalNumFactory.getInstance(3))
                        .withData(0.001, 1000)
                        .build();
                ClosePriceIndicator price = new ClosePriceIndicator(series);
                ElliottSwingIndicator indicator = new ElliottSwingIndicator(
                        new FixedRecentSwingIndicator(series, price, List.of(1)),
                        new FixedRecentSwingIndicator(series, price, List.of(0)), ElliottDegree.MINOR);
                ElliottSwing original = indicator.getValue(1).get(0);
                String correctedPrice = correctedIndex == 0 ? "0.001" : "1000";
                series.getBar(correctedIndex).addPrice(DecimalNum.valueOf(correctedPrice, initialContext));
                assertThat(indicator.getValue(1).get(0)).isSameAs(original);

                series.getBar(correctedIndex).addPrice(DecimalNum.valueOf(correctedPrice, correctedContext));
                ElliottSwing corrected = indicator.getValue(1).get(0);
                Num correctedEndpoint = correctedIndex == 0 ? corrected.fromPrice() : corrected.toPrice();
                assertThat(((DecimalNum) correctedEndpoint).getMathContext()).isEqualTo(correctedContext);
                String expectedAmplitude = correctedContext.getPrecision() == 6 ? "999.999"
                        : correctedIndex == 1 ? "999" : "1000";
                assertThat(corrected.amplitude())
                        .isEqualByComparingTo(DecimalNum.valueOf(expectedAmplitude, new MathContext(6)));
                assertThat(original.amplitude()).isEqualByComparingTo(series.numFactory().numOf(1000));
            }
        }
    }

    @Test
    void retainedSwingListsAndCachedConsumersRebuildAfterPruning() {
        for (NumFactory factory : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            BarSeries series = new MockBarSeriesBuilder().withNumFactory(factory).build();
            for (double close : new double[] { 1, 3, 1, 4, 1, 5, 1 }) {
                series.barBuilder().openPrice(close).highPrice(close).lowPrice(close).closePrice(close).volume(0).add();
            }
            series.setMaximumBarCount(7);
            ElliottSwingIndicator indicator = new ElliottSwingIndicator(series, 1, 1, 0, ElliottDegree.MINOR);
            CachedIndicator<List<ElliottSwing>> consumer = new CachedIndicator<>(indicator) {
                @Override
                protected List<ElliottSwing> calculate(int index) {
                    return indicator.getValue(index);
                }

                @Override
                public int getCountOfUnstableBars() {
                    return indicator.getCountOfUnstableBars();
                }
            };
            assertThat(consumer.getValue(5)).hasSize(3);
            series.barBuilder().openPrice(2).highPrice(2).lowPrice(2).closePrice(2).volume(0).add();
            List<ElliottSwing> fresh = new ElliottSwingIndicator(indicator.getSwingHighIndicator(),
                    indicator.getSwingLowIndicator(), ElliottDegree.MINOR).getValue(5);
            assertThat(fresh).hasSize(2);
            assertThat(indicator.getPivotIndexes(5)).containsExactly(2, 3, 4);
            assertThat(indicator.getValue(5)).isEqualTo(fresh);
            assertThat(consumer.getValue(5)).isEqualTo(fresh);
        }
    }

    @Test
    void detectsSwingsWithoutLookahead() {
        var series = new MockBarSeriesBuilder().build();
        double[] closes = { 10, 12, 9, 13, 8, 14, 7, 15, 6 };
        for (double close : closes) {
            series.barBuilder().openPrice(close).highPrice(close).lowPrice(close).closePrice(close).volume(0).add();
        }

        var indicator = new ElliottSwingIndicator(series, 1, ElliottDegree.MINOR);

        assertThat(indicator.getValue(2)).isEmpty();
        assertThat(indicator.getValue(3)).hasSize(1);

        var swings = indicator.getValue(series.getEndIndex());
        assertThat(swings).hasSize(6);

        var first = swings.get(0);
        assertThat(first.fromIndex()).isEqualTo(1);
        assertThat(first.toIndex()).isEqualTo(2);
        assertThat(first.fromPrice()).isEqualByComparingTo(series.getBar(1).getClosePrice());
        assertThat(first.toPrice()).isEqualByComparingTo(series.getBar(2).getClosePrice());
        assertThat(first.degree()).isEqualTo(ElliottDegree.MINOR);

        var last = swings.get(swings.size() - 1);
        assertThat(last.fromIndex()).isEqualTo(6);
        assertThat(last.toIndex()).isEqualTo(7);
        assertThat(last.isRising()).isTrue();
    }

    @Test
    void skipsNanBars() {
        var series = new MockBarSeriesBuilder().build();
        series.barBuilder().openPrice(10).highPrice(10).lowPrice(10).closePrice(10).volume(0).add();
        series.barBuilder().openPrice(NaN.NaN).highPrice(NaN.NaN).lowPrice(NaN.NaN).closePrice(NaN.NaN).volume(0).add();
        series.barBuilder().openPrice(12).highPrice(12).lowPrice(12).closePrice(12).volume(0).add();
        series.barBuilder().openPrice(8).highPrice(8).lowPrice(8).closePrice(8).volume(0).add();
        series.barBuilder().openPrice(14).highPrice(14).lowPrice(14).closePrice(14).volume(0).add();
        series.barBuilder().openPrice(7).highPrice(7).lowPrice(7).closePrice(7).volume(0).add();

        var indicator = new ElliottSwingIndicator(series, 1, ElliottDegree.MINOR);
        var swings = indicator.getValue(series.getEndIndex());

        assertThat(swings).hasSize(1);
        var swing = swings.get(0);
        assertThat(swing.fromIndex()).isEqualTo(3);
        assertThat(swing.toIndex()).isEqualTo(4);
        assertThat(swing.amplitude()).isEqualByComparingTo(series.numFactory().numOf(6));
    }

    @Test
    void skipsDoubleNaNBarsFromDoubleFactory() {
        var series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        series.barBuilder().openPrice(10).highPrice(10).lowPrice(10).closePrice(10).volume(0).add();
        series.barBuilder()
                .openPrice(Double.NaN)
                .highPrice(Double.NaN)
                .lowPrice(Double.NaN)
                .closePrice(Double.NaN)
                .volume(0)
                .add();
        series.barBuilder().openPrice(12).highPrice(12).lowPrice(12).closePrice(12).volume(0).add();
        series.barBuilder().openPrice(8).highPrice(8).lowPrice(8).closePrice(8).volume(0).add();
        series.barBuilder().openPrice(14).highPrice(14).lowPrice(14).closePrice(14).volume(0).add();
        series.barBuilder().openPrice(7).highPrice(7).lowPrice(7).closePrice(7).volume(0).add();

        var indicator = new ElliottSwingIndicator(series, 1, ElliottDegree.MINOR);
        var swings = indicator.getValue(series.getEndIndex());

        assertThat(swings).hasSize(1);
        var swing = swings.get(0);
        assertThat(swing.fromIndex()).isEqualTo(3);
        assertThat(swing.toIndex()).isEqualTo(4);
        assertThat(swing.amplitude()).isEqualByComparingTo(series.numFactory().numOf(6));
    }

    @Test
    void respectsSuppliedIndicatorValues() {
        var series = new MockBarSeriesBuilder().build();
        for (int i = 0; i < 6; i++) {
            series.barBuilder().openPrice(0).highPrice(0).lowPrice(0).closePrice(0).volume(0).add();
        }

        var numFactory = series.numFactory();
        var source = new FixedIndicator<>(series, numFactory.numOf(1), numFactory.numOf(3), numFactory.numOf(1),
                numFactory.numOf(4), numFactory.numOf(1), numFactory.numOf(5));
        var indicator = new ElliottSwingIndicator(source, 1, ElliottDegree.MINOR);

        var swings = indicator.getValue(series.getEndIndex());

        assertThat(swings).hasSize(3);
        assertThat(swings.get(0).fromPrice()).isEqualByComparingTo(numFactory.numOf(3));
        assertThat(swings.get(0).toPrice()).isEqualByComparingTo(numFactory.numOf(1));
        assertThat(swings.get(2).toPrice()).isEqualByComparingTo(numFactory.numOf(1));
        assertThat(swings).allMatch(s -> s.degree() == ElliottDegree.MINOR);
    }

    @Test
    void handlesPlateausSymmetrically() {
        var series = new MockBarSeriesBuilder().build();
        double[] closes = { 10, 12, 12, 9, 9, 13, 13, 8, 8, 14 };
        for (double close : closes) {
            series.barBuilder().openPrice(close).highPrice(close).lowPrice(close).closePrice(close).volume(0).add();
        }

        var indicator = new ElliottSwingIndicator(series, 1, ElliottDegree.MINOR);
        var swings = indicator.getValue(series.getEndIndex());

        assertThat(swings).hasSize(3);
        assertThat(swings.get(0).fromIndex()).isEqualTo(1);
        assertThat(swings.get(0).toIndex()).isEqualTo(3);
        assertThat(swings.get(1).fromIndex()).isEqualTo(3);
        assertThat(swings.get(1).toIndex()).isEqualTo(5);
        assertThat(swings.get(2).toIndex()).isEqualTo(7);
    }

    @Test
    void supportsZigZagSwingSources() {
        var series = new MockBarSeriesBuilder().build();
        double[] closes = { 10, 12, 9, 13, 8, 14, 7, 15, 6 };
        for (double close : closes) {
            series.barBuilder().openPrice(close).highPrice(close).lowPrice(close).closePrice(close).volume(0).add();
        }

        var price = new ClosePriceIndicator(series);
        var stateIndicator = new ZigZagStateIndicator(price, 1);
        var indicator = ElliottSwingIndicator.zigZag(stateIndicator, price, ElliottDegree.MINOR);

        assertThat(indicator.getValue(series.getEndIndex())).hasSize(7);
        assertThat(indicator.getPivotIndexes(series.getEndIndex())).containsExactly(0, 1, 2, 3, 4, 5, 6, 7);
    }

    @Test
    void derivesZigZagPriceSourcesFromState() {
        for (NumFactory numFactory : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
            double[] closes = { 10, 12, 9, 13, 8, 14, 7, 15, 6 };
            for (double close : closes) {
                series.barBuilder()
                        .openPrice(close)
                        .highPrice(close + 1)
                        .lowPrice(close - 1)
                        .closePrice(close)
                        .volume(0)
                        .add();
            }
            Indicator<Num> high = new HighPriceIndicator(series);
            Indicator<Num> low = new LowPriceIndicator(series);
            ZigZagStateIndicator state = new ZigZagStateIndicator(high, low, 1);

            ElliottSwingIndicator derived = ElliottSwingIndicator.zigZag(state, ElliottDegree.MINOR);
            ElliottSwingIndicator explicit = ElliottSwingIndicator.zigZag(state, high, low, ElliottDegree.MINOR);

            assertThat(derived.getValue(series.getEndIndex())).isEqualTo(explicit.getValue(series.getEndIndex()));
            assertThat(derived.getPivotIndexes(series.getEndIndex()))
                    .isEqualTo(explicit.getPivotIndexes(series.getEndIndex()));
        }
    }

    @Test
    void selectsPivotWhenHighAndLowIndexesCoincideInitially() {
        var series = new MockBarSeriesBuilder().build();
        for (int i = 0; i < 5; i++) {
            series.barBuilder().openPrice(0).highPrice(0).lowPrice(0).closePrice(0).volume(0).add();
        }

        var factory = series.numFactory();
        var highPrice = new FixedIndicator<>(series, factory.zero(), factory.zero(), factory.numOf(12), factory.zero(),
                factory.zero());
        var lowPrice = new FixedIndicator<>(series, factory.zero(), factory.zero(), factory.numOf(10), factory.zero(),
                factory.numOf(8));

        var swingHigh = new FixedRecentSwingIndicator(series, highPrice, List.of(2));
        var swingLow = new FixedRecentSwingIndicator(series, lowPrice, List.of(2, 4));
        var indicator = new ElliottSwingIndicator(swingHigh, swingLow, ElliottDegree.MINOR);

        assertThat(indicator.getPivotIndexes(series.getEndIndex())).containsExactly(2, 4);

        var swings = indicator.getValue(series.getEndIndex());
        assertThat(swings).hasSize(1);
        assertThat(swings.get(0).fromIndex()).isEqualTo(2);
        assertThat(swings.get(0).toIndex()).isEqualTo(4);
        assertThat(swings.get(0).fromPrice()).isEqualByComparingTo(factory.numOf(12));
        assertThat(swings.get(0).toPrice()).isEqualByComparingTo(factory.numOf(8));
    }

    @Test
    void rejectsNullSwingSourceAndMismatchedSeries() {
        var highSeries = new MockBarSeriesBuilder().build();
        var lowSeries = new MockBarSeriesBuilder().build();
        var highPrice = new FixedIndicator<>(highSeries, highSeries.numFactory().one());
        var lowPrice = new FixedIndicator<>(lowSeries, lowSeries.numFactory().one());
        var swingLow = new FixedRecentSwingIndicator(lowSeries, lowPrice, List.of());

        assertThrows(NullPointerException.class,
                () -> new ElliottSwingIndicator((RecentSwingIndicator) null, swingLow, ElliottDegree.MINOR));
        assertThrows(IllegalArgumentException.class,
                () -> new ElliottSwingIndicator(new FixedRecentSwingIndicator(highSeries, highPrice, List.of()),
                        swingLow, ElliottDegree.MINOR));
    }

    /**
     * Swing points as (swing index, confirmation index) pairs, by default confirmed
     * on their own bar.
     */
    private static final class FixedRecentSwingIndicator implements RecentSwingIndicator {

        private final BarSeries series;
        private final Indicator<Num> priceIndicator;
        private final List<int[]> points = new ArrayList<>();

        private FixedRecentSwingIndicator(final BarSeries series, final Indicator<Num> priceIndicator,
                final List<Integer> swingIndexes) {
            this.series = series;
            this.priceIndicator = priceIndicator;
            for (int swingIndex : swingIndexes) {
                points.add(new int[] { swingIndex, swingIndex });
            }
        }

        private FixedRecentSwingIndicator(final BarSeries series, final Indicator<Num> priceIndicator,
                final int[][] points) {
            this.series = series;
            this.priceIndicator = priceIndicator;
            this.points.addAll(List.of(points));
        }

        @Override
        public int getLatestSwingIndex(final int index) {
            final List<Integer> confirmed = getSwingPointIndexesUpTo(index);
            return confirmed.isEmpty() ? -1 : confirmed.get(confirmed.size() - 1);
        }

        @Override
        public List<Integer> getSwingPointIndexesUpTo(final int index) {
            final List<Integer> confirmed = new ArrayList<>(points.size());
            for (int[] point : points) {
                if (point[1] <= index) {
                    confirmed.add(point[0]);
                }
            }
            return List.copyOf(confirmed);
        }

        @Override
        public Indicator<Num> getPriceIndicator() {
            return priceIndicator;
        }

        @Override
        public Num getValue(final int index) {
            final int swingIndex = getLatestSwingIndex(index);
            return swingIndex < 0 ? NaN.NaN : priceIndicator.getValue(swingIndex);
        }

        @Override
        public int getCountOfUnstableBars() {
            return 0;
        }

        @Override
        public BarSeries getBarSeries() {
            return series;
        }
    }

    @Test
    void ascendingReadsMatchCompleteMerges() {
        for (NumFactory factory : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            BarSeries series = new MockBarSeriesBuilder().withNumFactory(factory).build();
            Random random = new Random(7);
            double price = 100;
            for (int index = 0; index < 600; index++) {
                // whole prices leave plateaus, which delay confirmations by varying amounts
                double close = Math.max(1, Math.round(price += random.nextGaussian() * 2));
                double high = close + random.nextInt(3);
                double low = close - random.nextInt(3);
                series.barBuilder().openPrice(close).highPrice(high).lowPrice(low).closePrice(close).volume(0).add();
            }
            List<ElliottSwingIndicator> continued = List.of(new ElliottSwingIndicator(series, 2, ElliottDegree.MINOR),
                    new ElliottSwingIndicator(series, 3, 2, 1, ElliottDegree.MINOR),
                    ElliottSwingIndicator.zigZag(series, ElliottDegree.MINOR));
            for (ElliottSwingIndicator indicator : continued) {
                for (int index = 0; index <= series.getEndIndex(); index += 1 + random.nextInt(4)) {
                    assertThat(indicator.getValue(index)).as("index %s", index)
                            .isEqualTo(complete(indicator).getValue(index));
                }
                // an earlier read, then the reads continue from it
                for (int index = 100; index < 140; index++) {
                    assertThat(indicator.getValue(index)).isEqualTo(complete(indicator).getValue(index));
                }
            }
        }
    }

    @Test
    void readsAfterAnEarlierBarChangedMergeAgain() {
        BarSeries series = new MockBarSeriesBuilder().build();
        for (int index = 0; index < 60; index++) {
            double close = index % 6 < 3 ? 10 + index % 6 : 16 - index % 6;
            series.barBuilder().openPrice(close).highPrice(close).lowPrice(close).closePrice(close).volume(0).add();
        }
        ElliottSwingIndicator indicator = new ElliottSwingIndicator(series, 1, 1, 0, ElliottDegree.MINOR);
        for (int index = 0; index < 40; index++) {
            indicator.getValue(index);
        }
        // a new extreme in the already consumed history replaces its pivots
        series.getBar(20).addPrice(series.numFactory().numOf(30));
        for (int index = 40; index < 50; index++) {
            assertThat(indicator.getValue(index)).as("index %s", index).isEqualTo(complete(indicator).getValue(index));
        }
        assertThat(indicator.getPivotIndexes(49)).contains(20);
    }

    @Test
    void swingPointsBeforeConsumedOnesMergeAgain() {
        BarSeries series = new MockBarSeriesBuilder().withData(5, 9, 4, 12, 3, 8, 2, 14, 1, 10).build();
        ClosePriceIndicator price = new ClosePriceIndicator(series);
        // the high at 7 is dropped again at 9, when the detector reports the high at 3
        DetectedSwingIndicator highs = new DetectedSwingIndicator(price, -1, 1, 1, 3, 3, 3, 3, 7, 7, 3);
        // the low at 2 is confirmed only at 5, after the high at 3
        DetectedSwingIndicator lows = new DetectedSwingIndicator(price, 0, 0, 0, 0, 0, 2, 4, 6, 8, 8);
        ElliottSwingIndicator indicator = new ElliottSwingIndicator(highs, lows, ElliottDegree.MINOR);
        for (int index = 0; index <= series.getEndIndex(); index++) {
            assertThat(indicator.getValue(index)).as("index %s", index)
                    .isEqualTo(new ElliottSwingIndicator(highs, lows, ElliottDegree.MINOR).getValue(index));
        }
        assertThat(indicator.getPivotIndexes(series.getEndIndex())).containsExactly(0, 1, 2, 3, 8);
    }

    /** Reports the given latest swing index for each bar. */
    private static final class DetectedSwingIndicator extends AbstractRecentSwingIndicator {

        private final int[] latestSwingIndexes;

        private DetectedSwingIndicator(final Indicator<Num> priceIndicator, final int... latestSwingIndexes) {
            super(priceIndicator, 0);
            this.latestSwingIndexes = latestSwingIndexes;
        }

        @Override
        protected int detectLatestSwingIndex(final int index) {
            return latestSwingIndexes[Math.min(index, latestSwingIndexes.length - 1)];
        }
    }

    @Test
    void historyChangedDuringTheCalculationIsRetried() {
        BarSeries series = new MockBarSeriesBuilder().withData(5, 9, 4, 3, 8, 12, 6, 2, 7, 11).build();
        MutatingPriceIndicator price = new MutatingPriceIndicator(new ClosePriceIndicator(series));
        // detection reads no prices, so only the pivot prices see the change
        DetectedSwingIndicator highs = new DetectedSwingIndicator(price, -1, 1, 1, 1, 1, 5, 5, 5, 5, 5);
        DetectedSwingIndicator lows = new DetectedSwingIndicator(price, 0, 0, 0, 3, 3, 3, 3, 7, 7, 7);
        ElliottSwingIndicator indicator = new ElliottSwingIndicator(highs, lows, ElliottDegree.MINOR);
        for (int index = 0; index < 7; index++) {
            indicator.getValue(index);
        }
        // reading the price of the new pivot at 7 gives the consumed bar 1 a new high
        price.mutateOnRead(7, 1, 20);

        List<ElliottSwing> swings = indicator.getValue(7);
        assertThat(swings).isNotEmpty()
                .isEqualTo(new ElliottSwingIndicator(highs, lows, ElliottDegree.MINOR).getValue(7));
        assertThat(swings.get(0).toPrice()).isEqualByComparingTo(series.numFactory().numOf(20));
    }

    @Test
    void skippedReadAfterADroppedConsumedPointMergesAgain() {
        BarSeries series = new MockBarSeriesBuilder().withData(5, 9, 4, 12, 3, 8, 2, 14, 10, 11, 12, 13).build();
        ClosePriceIndicator price = new ClosePriceIndicator(series);
        // at 8 the detector reports the high at 3 again (drops 5 and 7); at 9 it
        // reports 7 again
        DetectedSwingIndicator highs = new DetectedSwingIndicator(price, -1, 1, 1, 3, 3, 5, 5, 7, 3, 7, 7, 7);
        DetectedSwingIndicator lows = new DetectedSwingIndicator(price, 0, 0, 2, 2, 4, 4, 6, 6, 6, 6, 6, 6);
        ElliottSwingIndicator indicator = new ElliottSwingIndicator(highs, lows, ElliottDegree.MINOR);
        indicator.getValue(7);

        // index 8 skipped
        assertThat(indicator.getValue(9))
                .isEqualTo(new ElliottSwingIndicator(highs, lows, ElliottDegree.MINOR).getValue(9));
    }

    @Test
    void barsAppendedWhileAFoldIsKeptContinueCorrectly() {
        BarSeries series = randomSeries(new Random(11), 300);
        ElliottSwingIndicator indicator = new ElliottSwingIndicator(series, 2, ElliottDegree.MINOR);
        Random random = new Random(12);
        for (int index = 0; index < 200; index++) {
            assertThat(indicator.getValue(index)).as("index %s", index).isEqualTo(complete(indicator).getValue(index));
        }
        double price = series.getLastBar().getClosePrice().doubleValue();
        for (int bar = 0; bar < 100; bar++) {
            price = addRandomBar(series, random, price);
        }
        for (int index = 200; index <= series.getEndIndex(); index++) {
            assertThat(indicator.getValue(index)).as("index %s", index).isEqualTo(complete(indicator).getValue(index));
        }
    }

    @Test
    void repeatedAppendsOnAFullSeriesMatchCompleteMerges() {
        BarSeries series = randomSeries(new Random(21), 120);
        series.setMaximumBarCount(120);
        ElliottSwingIndicator indicator = new ElliottSwingIndicator(series, 2, ElliottDegree.MINOR);
        Random random = new Random(22);
        double price = series.getLastBar().getClosePrice().doubleValue();
        for (int round = 0; round < 60; round++) {
            price = addRandomBar(series, random, price);
            for (int index = series.getEndIndex() - 5; index <= series.getEndIndex(); index++) {
                assertThat(indicator.getValue(index)).as("round %s, index %s", round, index)
                        .isEqualTo(complete(indicator).getValue(index));
            }
        }
    }

    @Test
    void descendingAndRandomReadOrdersMatchCompleteMerges() {
        BarSeries series = randomSeries(new Random(31), 400);
        ElliottSwingIndicator descending = new ElliottSwingIndicator(series, 2, ElliottDegree.MINOR);
        for (int index = series.getEndIndex(); index >= 0; index--) {
            assertThat(descending.getValue(index)).as("index %s", index)
                    .isEqualTo(complete(descending).getValue(index));
        }
        ElliottSwingIndicator randomOrder = ElliottSwingIndicator.zigZag(series, ElliottDegree.MINOR);
        Random random = new Random(32);
        for (int read = 0; read < 800; read++) {
            int index = random.nextInt(series.getBarCount());
            assertThat(randomOrder.getValue(index)).as("read %s, index %s", read, index)
                    .isEqualTo(complete(randomOrder).getValue(index));
        }
    }

    private static BarSeries randomSeries(final Random random, final int barCount) {
        BarSeries series = new MockBarSeriesBuilder().build();
        double price = 100;
        for (int index = 0; index < barCount; index++) {
            price = addRandomBar(series, random, price);
        }
        return series;
    }

    private static double addRandomBar(final BarSeries series, final Random random, final double previousClose) {
        double close = Math.max(1, Math.round(previousClose + random.nextGaussian() * 2));
        double high = close + random.nextInt(3);
        double low = close - random.nextInt(3);
        series.barBuilder().openPrice(close).highPrice(high).lowPrice(low).closePrice(close).volume(0).add();
        return close;
    }

    /** Adds a price to an earlier bar once, while a given bar is read. */
    private static final class MutatingPriceIndicator implements Indicator<Num> {

        private final Indicator<Num> delegate;
        private int readIndex = -1;
        private int barIndex;
        private double addedPrice;

        private MutatingPriceIndicator(final Indicator<Num> delegate) {
            this.delegate = delegate;
        }

        private void mutateOnRead(final int readIndex, final int barIndex, final double addedPrice) {
            this.readIndex = readIndex;
            this.barIndex = barIndex;
            this.addedPrice = addedPrice;
        }

        @Override
        public Num getValue(final int index) {
            if (index == readIndex) {
                readIndex = -1;
                getBarSeries().getBar(barIndex).addPrice(getBarSeries().numFactory().numOf(addedPrice));
            }
            return delegate.getValue(index);
        }

        @Override
        public int getCountOfUnstableBars() {
            return delegate.getCountOfUnstableBars();
        }

        @Override
        public BarSeries getBarSeries() {
            return delegate.getBarSeries();
        }
    }

    @Test
    void customSwingSourcesMergeCompletely() {
        BarSeries series = new MockBarSeriesBuilder().withData(5, 7, 12, 3, 8, 14, 2, 9, 1, 10).build();
        ClosePriceIndicator price = new ClosePriceIndicator(series);
        // the high at 2 is confirmed only at 7, after the high at 5, which stays
        FixedRecentSwingIndicator highs = new FixedRecentSwingIndicator(series, price,
                new int[][] { { 2, 7 }, { 5, 5 } });
        FixedRecentSwingIndicator lows = new FixedRecentSwingIndicator(series, price,
                new int[][] { { 3, 3 }, { 6, 6 }, { 8, 8 } });
        ElliottSwingIndicator indicator = new ElliottSwingIndicator(highs, lows, ElliottDegree.MINOR);
        for (int index = 0; index <= series.getEndIndex(); index++) {
            assertThat(indicator.getValue(index)).as("index %s", index)
                    .isEqualTo(new ElliottSwingIndicator(highs, lows, ElliottDegree.MINOR).getValue(index));
        }
        assertThat(indicator.getPivotIndexes(series.getEndIndex())).containsExactly(2, 3, 5, 8);
    }

    private static ElliottSwingIndicator complete(ElliottSwingIndicator indicator) {
        return new ElliottSwingIndicator(indicator.getSwingHighIndicator(), indicator.getSwingLowIndicator(),
                indicator.getDegree());
    }

    @Test
    void serializationRoundTrips() {
        for (NumFactory numFactory : List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance())) {
            BarSeries series = serializationSeries(numFactory);
            assertIndicatorRoundTrips(series, new ElliottSwingIndicator(series, 3, ElliottDegree.MINOR),
                    stableIndexes(series));
        }
    }

}
