/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.forecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BaseBar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeries;
import org.ta4j.core.bars.TimeBarBuilder;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport;
import org.ta4j.core.indicators.StochasticIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.FixedNumIndicator;
import org.ta4j.core.indicators.regime.StandardizedReturnIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;

public class ChangePointProbabilityIndicatorTest {

    private static final int BAR_COUNT = 600;

    private static double[] gaussian(long seed, int count, double mean, double sigma) {
        Random random = new Random(seed);
        double[] values = new double[count];
        for (int i = 0; i < count; i++) {
            values[i] = mean + sigma * random.nextGaussian();
        }
        return values;
    }

    private static double[] withMeanShift(int count, int shiftIndex, double shift) {
        double[] values = gaussian(23L, count, 0, 1);
        for (int i = shiftIndex; i < count; i++) {
            values[i] += shift;
        }
        return values;
    }

    /**
     * Random-walk closes whose per-bar volatility jumps from 1% to 4% at
     * {@code stepIndex}.
     */
    private static BarSeries volatilityStepSeries(int count, int stepIndex) {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        Random random = new Random(29L);
        double logPrice = Math.log(100);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                logPrice += (i < stepIndex ? 0.01 : 0.04) * random.nextGaussian();
            }
            series.barBuilder().closePrice(Math.exp(logPrice)).add();
        }
        return series;
    }

    private static ChangePointProbabilityIndicator probabilityOf(double[] observations) {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(new double[observations.length])
                .build();
        return new ChangePointProbabilityIndicator(new FixedNumIndicator(series, observations));
    }

    @Test
    public void stableRandomWalkRarelySignalsAndAVolatilityStepDoes() {
        BarSeries series = volatilityStepSeries(BAR_COUNT, 400);
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(series);

        int unstableBars = probability.getCountOfUnstableBars();
        assertThat(unstableBars).isEqualTo(61 + 19);
        assertThat(probability.getValue(unstableBars - 1).isNaN()).isTrue();
        assertThat(probability.getValue(unstableBars).isNaN()).isFalse();

        double stableMean = 0;
        for (int i = 150; i < 400; i++) {
            stableMean += probability.getValue(i).doubleValue();
        }
        stableMean /= 250;
        double stepMaximum = 0;
        for (int i = 400; i < 420; i++) {
            stepMaximum = Math.max(stepMaximum, probability.getValue(i).doubleValue());
        }
        assertThat(stableMean).isLessThan(0.25);
        assertThat(stepMaximum).isGreaterThan(0.5);
    }

    @Test
    public void meanShiftInStandardizedObservationsIsDetected() {
        ChangePointProbabilityIndicator probability = probabilityOf(withMeanShift(300, 200, 3));

        assertThat(probability.getCountOfUnstableBars()).isEqualTo(19);
        assertThat(probability.getValue(18).isNaN()).isTrue();
        assertThat(probability.getValue(199).doubleValue()).isLessThan(0.5);
        double afterShift = 0;
        for (int i = 200; i < 210; i++) {
            afterShift = Math.max(afterShift, probability.getValue(i).doubleValue());
        }
        assertThat(afterShift).isGreaterThan(0.9);
        // Once the new regime is established, the recent-change probability fades.
        assertThat(probability.getValue(290).doubleValue()).isLessThan(0.5);
    }

    @Test
    public void undefinedObservationRestartsTheWarmUp() {
        double[] observations = gaussian(31L, 80, 0, 1);
        observations[40] = Double.NaN;
        ChangePointProbabilityIndicator probability = probabilityOf(observations);

        assertThat(probability.getValue(39).isNaN()).isFalse();
        assertThat(probability.getValue(40).isNaN()).isTrue();
        assertThat(probability.getValue(59).isNaN()).isTrue();
        assertThat(probability.getValue(60).isNaN()).isFalse();
    }

    @Test
    public void randomAccessReplaysFromCheckpointsToTheSameValues() {
        BarSeries series = volatilityStepSeries(BAR_COUNT, 400);
        ChangePointProbabilityIndicator sequential = new ChangePointProbabilityIndicator(series);
        Num[] expected = new Num[BAR_COUNT];
        for (int i = 0; i < BAR_COUNT; i++) {
            expected[i] = sequential.getValue(i);
        }

        ChangePointProbabilityIndicator random = new ChangePointProbabilityIndicator(series);
        for (int index : new int[] { 599, 300, 257, 90, 513, 598 }) {
            assertSameValue(index, expected[index], random.getValue(index));
        }
    }

    @Test
    public void appendingBarsNeverChangesPastValues() {
        BarSeries full = volatilityStepSeries(BAR_COUNT, 400);
        ChangePointProbabilityIndicator onFull = new ChangePointProbabilityIndicator(full);

        BarSeries growing = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        ChangePointProbabilityIndicator onGrowing = new ChangePointProbabilityIndicator(growing);
        BarSeries bounded = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        bounded.setMaximumBarCount(150);
        ChangePointProbabilityIndicator onBounded = new ChangePointProbabilityIndicator(bounded);
        for (int i = 0; i < BAR_COUNT; i++) {
            Num close = full.getBar(i).getClosePrice();
            growing.barBuilder().closePrice(close).add();
            bounded.barBuilder().closePrice(close).add();
            Num expected = onFull.getValue(i);
            assertSameValue(i, expected, onGrowing.getValue(i));
            // A bounded series that is read on every bar carries the filter forward.
            assertSameValue(i, expected, onBounded.getValue(i));
        }
    }

    @Test
    public void rejectsInvalidConfiguration() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(1, 2)
                .build();
        Indicator<Num> observations = new StandardizedReturnIndicator(series);
        assertThrows(IllegalArgumentException.class,
                () -> new ChangePointProbabilityIndicator(observations, 1, 500, 10));
        assertThrows(IllegalArgumentException.class,
                () -> new ChangePointProbabilityIndicator(observations, 100, 500, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new ChangePointProbabilityIndicator(observations, 100, 5, 10));
        assertThrows(IllegalArgumentException.class,
                () -> new ChangePointProbabilityIndicator(observations, 100, 10_001, 10));
        assertThrows(NullPointerException.class, () -> new ChangePointProbabilityIndicator((Indicator<Num>) null));
        WarmUpClose endless = new WarmUpClose(series, Integer.MAX_VALUE);
        assertThrows(IllegalArgumentException.class, () -> new ChangePointProbabilityIndicator(endless));
    }

    @Test
    public void roundTripsThroughSerialization() {
        BarSeries series = IndicatorSerializationRoundTripTestSupport
                .serializationSeries(DoubleNumFactory.getInstance());
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(
                new StandardizedReturnIndicator(series), 50, 200, 5);
        IndicatorSerializationRoundTripTestSupport.assertIndicatorRoundTrips(series, probability, 150, 159);
        assertThat(probability.getExpectedRunLength()).isEqualTo(50d);
        assertThat(probability.getMaximumRunLength()).isEqualTo(200);
        assertThat(probability.getRecentRunLength()).isEqualTo(5);
    }

    /**
     * Close prices {@code 100 + observation}, so observations can be edited in
     * place.
     */
    private static BarSeries closesOf(double[] observations) {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        for (double observation : observations) {
            series.barBuilder().closePrice(100 + observation).add();
        }
        return series;
    }

    /** Close prices that report a fixed warm-up and record every index read. */
    private static final class WarmUpClose extends ClosePriceIndicator {

        private final int unstableBars;
        private final transient List<Integer> reads = new ArrayList<>();

        private WarmUpClose(BarSeries series, int unstableBars) {
            super(series);
            this.unstableBars = unstableBars;
        }

        @Override
        public Num getValue(int index) {
            reads.add(index);
            return super.getValue(index);
        }

        @Override
        public int getCountOfUnstableBars() {
            return unstableBars;
        }
    }

    @Test
    public void replayDoesNotReadTheSourceBeforeItsWarmUpEnds() {
        BarSeries series = closesOf(gaussian(37L, 80, 0, 1));
        WarmUpClose source = new WarmUpClose(series, 30);
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(source);

        assertThat(probability.getValue(48).isNaN()).isTrue();
        assertThat(probability.getValue(49).isNaN()).isFalse();
        assertThat(probability.getValue(79).isNaN()).isFalse();
        assertThat(source.reads).isNotEmpty().allSatisfy(index -> assertThat(index).isGreaterThanOrEqualTo(30));
    }

    @Test
    public void editingAConsumedBarRebuildsThePosteriorFromThatBar() {
        double[] observations = gaussian(41L, BAR_COUNT, 0, 1);
        BarSeries series = closesOf(observations);
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(
                new ClosePriceIndicator(series), 50d, 100, 5);
        for (int i = 0; i < BAR_COUNT; i++) {
            probability.getValue(i);
        }

        // Bar 300 lies between the checkpoints at 256 and 512 and was consumed by
        // both the cursor and the checkpoint at 512.
        series.getBar(300).addPrice(series.numFactory().numOf(130));
        series.barBuilder().closePrice(100.5).add();

        ChangePointProbabilityIndicator fresh = new ChangePointProbabilityIndicator(new ClosePriceIndicator(series),
                50d, 100, 5);
        for (int index : new int[] { BAR_COUNT, 299, 300, 301, 400, 512, 513, BAR_COUNT - 1 }) {
            assertSameValue(index, fresh.getValue(index), probability.getValue(index));
        }
    }

    @Test
    public void historicalReadKeepsTheNewerContinuationPosterior() {
        double[] observations = gaussian(43L, 31, 0, 1);
        BarSeries series = closesOf(Arrays.copyOf(observations, 30));
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(
                new ClosePriceIndicator(series));
        assertThat(probability.getValue(29).isNaN()).isFalse();

        series.setMaximumBarCount(10);
        probability.getValue(23);
        series.barBuilder().closePrice(100 + observations[30]).add();

        ChangePointProbabilityIndicator unbounded = probabilityOf(observationsPlus100(observations));
        assertSameValue(30, unbounded.getValue(30), probability.getValue(30));
    }

    @Test
    public void smallCapacityContinuesThePosteriorAcrossHeadAdvances() {
        double[] observations = gaussian(47L, 60, 0, 1);
        ChangePointProbabilityIndicator unbounded = new ChangePointProbabilityIndicator(
                new WarmUpClose(closesOf(observations), 2));

        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        ChangePointProbabilityIndicator bounded = new ChangePointProbabilityIndicator(new WarmUpClose(series, 2));
        for (int i = 0; i < observations.length; i++) {
            series.barBuilder().closePrice(100 + observations[i]).add();
            if (i == 25) {
                series.setMaximumBarCount(2);
            }
            assertSameValue(i, unbounded.getValue(i), bounded.getValue(i));
        }
        assertThat(bounded.getValue(observations.length - 1).isNaN()).isFalse();
    }

    @Test
    public void prunedIndexReadsTheFirstRetainedBar() {
        double[] observations = gaussian(53L, 60, 0, 1);
        ChangePointProbabilityIndicator unbounded = new ChangePointProbabilityIndicator(
                new ClosePriceIndicator(closesOf(observations)));
        BarSeries series = closesOf(observations);
        ChangePointProbabilityIndicator bounded = new ChangePointProbabilityIndicator(new ClosePriceIndicator(series));

        bounded.getValue(29);
        series.setMaximumBarCount(30);

        assertThat(bounded.getValue(0).isNaN()).isFalse();
        assertSameValue(30, unbounded.getValue(30), bounded.getValue(0));
        assertSameValue(30, unbounded.getValue(30), bounded.getValue(30));
    }

    @Test
    public void reanchoringSourceRestartsThePosteriorAfterAHeadAdvance() {
        double[] closes = new double[26];
        for (int i = 0; i < closes.length; i++) {
            closes[i] = i % 2 == 0 ? 1 : 2;
        }
        BarSeries series = closesOf(closes);
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(
                new StochasticIndicator(new ClosePriceIndicator(series), 2));

        assertThat(probability.getValue(23).isNaN()).isFalse();
        series.setMaximumBarCount(21);

        ChangePointProbabilityIndicator fresh = new ChangePointProbabilityIndicator(
                new StochasticIndicator(new ClosePriceIndicator(series), 2));
        assertSameValue(24, fresh.getValue(24), probability.getValue(24));
        assertThat(probability.getValue(24).isNaN()).isTrue();
    }

    @Test
    public void reanchoringSourceOnADependencySeriesRestartsThePosterior() {
        double[] closes = new double[26];
        for (int i = 0; i < closes.length; i++) {
            closes[i] = i % 2 == 0 ? 1 : 2;
        }
        BarSeries series = closesOf(closes);
        BarSeries dependency = closesOf(closes);
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(
                stochasticOf(series, dependency));

        assertThat(probability.getValue(23).isNaN()).isFalse();
        dependency.setMaximumBarCount(21);

        ChangePointProbabilityIndicator fresh = new ChangePointProbabilityIndicator(stochasticOf(series, dependency));
        assertSameValue(24, fresh.getValue(24), probability.getValue(24));
    }

    @Test
    public void reanchoringSourceOnAnUnchangedSeriesKeepsThePosterior() {
        double[] observations = gaussian(61L, 50, 0, 1);
        BarSeries dependency = closesOf(observations);
        ChangePointProbabilityIndicator unbounded = new ChangePointProbabilityIndicator(
                stochasticOf(closesOf(observations), dependency));

        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance()).build();
        ChangePointProbabilityIndicator bounded = new ChangePointProbabilityIndicator(stochasticOf(series, dependency));
        for (int i = 0; i < observations.length; i++) {
            series.barBuilder().closePrice(100 + observations[i]).add();
            if (i == 25) {
                series.setMaximumBarCount(2);
            }
            assertSameValue(i, unbounded.getValue(i), bounded.getValue(i));
        }
        assertThat(bounded.getValue(observations.length - 1).isNaN()).isFalse();
    }

    @Test
    public void readAtACheckpointReusesIt() {
        double[] observations = gaussian(67L, 600, 0, 1);
        ChangePointProbabilityIndicator unbounded = new ChangePointProbabilityIndicator(
                new ClosePriceIndicator(closesOf(observations)));
        BarSeries series = closesOf(observations);
        ChangePointProbabilityIndicator bounded = new ChangePointProbabilityIndicator(new ClosePriceIndicator(series));

        bounded.getValue(599);
        series.setMaximumBarCount(350);

        assertSameValue(256, unbounded.getValue(256), bounded.getValue(256));
        assertSameValue(257, unbounded.getValue(257), bounded.getValue(257));
        assertThat(bounded.getValue(257).isNaN()).isFalse();
    }

    @Test
    public void coldReplayStartsAtRetainedDependencyHead() {
        double[] observations = gaussian(69L, 120, 0, 1);
        BarSeries series = closesOf(observations);
        BarSeries dependency = closesOf(Arrays.copyOf(observations, 100));
        dependency.setMaximumBarCount(10);
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(
                closesIndexedOn(series, dependency));

        assertThat(probability.getValue(99).isNaN()).isTrue();
        for (int i = 100; i < 109; i++) {
            dependency.barBuilder().closePrice(100 + observations[i]).add();
            assertThat(probability.getValue(i).isNaN()).isTrue();
        }
        dependency.barBuilder().closePrice(100 + observations[109]).add();
        assertThat(probability.getValue(108).isNaN()).isTrue();
        assertThat(probability.getValue(109).isNaN()).isFalse();
    }

    @Test
    public void mutatedDependencyTerminalBarIsReplayed() {
        double[] observations = gaussian(71L, 22, 0, 1);
        BarSeries series = closesOf(observations);
        BarSeries dependency = closesOf(Arrays.copyOf(observations, 20));
        SilentCloseBar terminal = new SilentCloseBar(
                dependency.barBuilder().closePrice(100 + observations[20]).build());
        dependency.addBar(terminal);
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(
                closesIndexedOn(series, dependency));

        assertThat(probability.getValue(20).isNaN()).isFalse();
        terminal.close = dependency.numFactory().numOf(1000);

        ChangePointProbabilityIndicator fresh = new ChangePointProbabilityIndicator(
                closesIndexedOn(series, dependency));
        assertSameValue(20, fresh.getValue(20), probability.getValue(20));
    }

    @Test
    public void editBelowTheSourceFloorRestartsThePosterior() {
        assertEditBelowTheSourceFloorRestartsThePosterior(398);
    }

    @Test
    public void editAboveRetainedStateBelowTheSourceFloorRestartsThePosterior() {
        assertEditBelowTheSourceFloorRestartsThePosterior(256);
    }

    private static void assertEditBelowTheSourceFloorRestartsThePosterior(int readBeforeEdit) {
        double[] observations = gaussian(73L, 400, 0, 1);
        BarSeries series = closesOf(observations);
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(
                new SMAIndicator(new ClosePriceIndicator(series), 30));
        probability.getValue(readBeforeEdit);
        series.setMaximumBarCount(150);

        Bar original = series.getBar(270);
        ((BaseBarSeries) series).replaceBar(270,
                new TimeBarBuilder(series.numFactory()).timePeriod(original.getTimePeriod())
                        .endTime(original.getEndTime())
                        .openPrice(150)
                        .highPrice(150)
                        .lowPrice(150)
                        .closePrice(150)
                        .volume(0)
                        .build());

        ChangePointProbabilityIndicator fresh = new ChangePointProbabilityIndicator(
                new SMAIndicator(new ClosePriceIndicator(series), 30));
        assertThat(fresh.getValue(399).isNaN()).isFalse();
        assertSameValue(399, fresh.getValue(399), probability.getValue(399));
    }

    /** The {@code dependency} closes, indexed on {@code series}. */
    private static Indicator<Num> closesIndexedOn(BarSeries series, BarSeries dependency) {
        ClosePriceIndicator closes = new ClosePriceIndicator(dependency);
        return new CachedIndicator<>(series, closes) {
            @Override
            protected Num calculate(int index) {
                return closes.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
    }

    /** A bar whose close changes without publishing the mutation. */
    private static final class SilentCloseBar extends BaseBar {

        private static final long serialVersionUID = 1L;
        private volatile Num close;

        private SilentCloseBar(Bar source) {
            super(source.getTimePeriod(), source.getBeginTime(), source.getEndTime(), source.getOpenPrice(),
                    source.getHighPrice(), source.getLowPrice(), source.getClosePrice(), source.getVolume(),
                    source.getAmount(), source.getTrades());
            close = source.getClosePrice();
        }

        @Override
        public Num getClosePrice() {
            return close;
        }
    }

    /** A stochastic of {@code dependency} closes, indexed on {@code series}. */
    private static Indicator<Num> stochasticOf(BarSeries series, BarSeries dependency) {
        StochasticIndicator stochastic = new StochasticIndicator(new ClosePriceIndicator(dependency), 2);
        return new CachedIndicator<>(series, stochastic) {
            @Override
            protected Num calculate(int index) {
                return stochastic.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return stochastic.getCountOfUnstableBars();
            }
        };
    }

    @Test
    public void headAdvanceDuringReplayIsTransient() {
        double[] observations = gaussian(59L, 100, 0, 1);
        BarSeries series = closesOf(observations);
        series.setMaximumBarCount(100);
        boolean[] appended = new boolean[1];
        ClosePriceIndicator close = new ClosePriceIndicator(series) {
            @Override
            public Num getValue(int index) {
                Num value = super.getValue(index);
                if (index == 0 && !appended[0]) {
                    appended[0] = true;
                    series.barBuilder().closePrice(100).add();
                    series.barBuilder().closePrice(100).add();
                }
                return value;
            }
        };
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(close);

        assertThat(probability.getValue(98).isNaN()).isTrue();
        ChangePointProbabilityIndicator fresh = new ChangePointProbabilityIndicator(new ClosePriceIndicator(series));
        assertSameValue(98, fresh.getValue(98), probability.getValue(98));
        assertThat(probability.getValue(98).isNaN()).isFalse();
    }

    @Test
    public void unrepresentableProbabilityIsUndefined() {
        BarSeries series = new MockBarSeriesBuilder()
                .withNumFactory(DecimalNumFactory.getInstance(new MathContext(1, RoundingMode.UNNECESSARY)))
                .withData(new double[30])
                .build();
        double[] ones = new double[30];
        Arrays.fill(ones, 1d);
        ChangePointProbabilityIndicator probability = new ChangePointProbabilityIndicator(
                new FixedNumIndicator(series, ones), 3d, 10, 1);

        assertThat(probability.getValue(29).isNaN()).isTrue();
    }

    private static double[] observationsPlus100(double[] observations) {
        double[] shifted = new double[observations.length];
        for (int i = 0; i < observations.length; i++) {
            shifted[i] = 100 + observations[i];
        }
        return shifted;
    }

    private static void assertSameValue(int index, Num expected, Num actual) {
        if (expected.isNaN()) {
            assertThat(actual.isNaN()).as("NaN at index %s", index).isTrue();
        } else {
            assertThat(actual.doubleValue()).as("value at index %s", index)
                    .isCloseTo(expected.doubleValue(), within(1e-12));
        }
    }
}
