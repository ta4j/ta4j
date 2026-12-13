/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.AbstractIndicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.StochasticOscillatorKIndicator;
import org.ta4j.core.indicators.WilliamsRIndicator;
import org.ta4j.core.indicators.averages.EMAIndicator;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.FixedIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

class IndicatorRedundancyTest {

    private static final NumFactory NUM = DoubleNumFactory.getInstance();
    private static final int BARS = 241;

    @Test
    void dropsAnIndicatorThatIsAnotherOneShifted() {
        BarSeries series = randomWalk(7);
        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("stochK14", new StochasticOscillatorKIndicator(series, 14))
                .add("willR14", new WilliamsRIndicator(series, 14))
                .analyze();

        assertThat(report.kept()).containsExactly("stochK14");
        assertThat(report.dropped()).containsExactly("willR14");
        IndicatorRedundancy.Verdict verdict = report.explain("willR14");
        assertThat(verdict.explainedBy()).containsExactly("stochK14");
        assertThat(verdict.sharedVariance()).isCloseTo(1d, within(1e-9));
        assertThat(verdict.worstPeriodSharedVariance()).isCloseTo(1d, within(1e-9));
        assertThat(report.uniqueShare("stochK14")).isCloseTo(0d, within(1e-9));
        assertThat(report.pair("willR14", "stochK14").first()).isEqualTo("willR14");
        assertThat(report.pair("willR14", "stochK14").correlation()).isCloseTo(1d, within(1e-9));
        assertThat(report.startIndex()).isEqualTo(14);
        assertThat(report.endIndex()).isEqualTo(BARS - 1);
        assertThat(report.sampleCount()).isEqualTo(BARS - 14);
    }

    @Test
    void keepsTheIndicatorAddedFirst() {
        BarSeries series = randomWalk(7);
        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("willR14", new WilliamsRIndicator(series, 14))
                .add("stochK14", new StochasticOscillatorKIndicator(series, 14))
                .analyze();

        assertThat(report.kept()).containsExactly("willR14");
        assertThat(report.dropped()).containsExactly("stochK14");
    }

    @Test
    void dropsAnIndicatorExplainedOnlyJointly() {
        BarSeries series = randomWalk(11);
        double[] x = noise(1, BARS);
        double[] y = noise(2, BARS);
        double[] sum = new double[BARS];
        for (int i = 0; i < BARS; i++) {
            sum[i] = x[i] + y[i];
        }
        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("x", fixed(series, x), IndicatorRedundancy.View.LEVEL)
                .add("y", fixed(series, y), IndicatorRedundancy.View.LEVEL)
                .add("sum", fixed(series, sum), IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.pair("x", "sum").sharedVariance()).isLessThan(0.75);
        assertThat(report.pair("y", "sum").sharedVariance()).isLessThan(0.75);
        assertThat(report.dropped()).containsExactly("sum");
        assertThat(report.explain("sum").explainedBy()).containsExactlyInAnyOrder("x", "y");
        assertThat(report.explain("sum").sharedVariance()).isCloseTo(1d, within(1e-9));
        assertThat(report.uniqueShare("sum")).isCloseTo(0d, within(1e-9));
        assertThat(report.uniqueShare("x")).isCloseTo(0d, within(1e-9));
        assertThat(report.startIndex()).isZero();
    }

    @Test
    void requiresTheThresholdInEveryPeriod() {
        BarSeries series = randomWalk(13);
        double[] x = noise(3, BARS);
        double[] other = noise(4, BARS);
        double[] partly = x.clone();
        for (int i = BARS * 3 / 4; i < BARS; i++) {
            partly[i] = other[i];
        }
        IndicatorRedundancy blocked = IndicatorRedundancy.of(series)
                .add("x", fixed(series, x), IndicatorRedundancy.View.LEVEL)
                .add("partly", fixed(series, partly), IndicatorRedundancy.View.LEVEL)
                .threshold(0.5);

        IndicatorRedundancy.Report report = blocked.analyze();
        assertThat(report.explain("partly").sharedVariance()).isGreaterThan(0.5);
        assertThat(report.explain("partly").worstPeriodSharedVariance()).isLessThan(0.5);
        assertThat(report.dropped()).isEmpty();
        assertThat(blocked.blocks(1).analyze().dropped()).containsExactly("partly");
    }

    @Test
    void comparesChangesByDefault() {
        BarSeries series = randomWalk(17);
        double[] trend = new double[BARS];
        double[] wiggle = noise(5, BARS);
        double[] trendWithWiggle = new double[BARS];
        for (int i = 0; i < BARS; i++) {
            trend[i] = i;
            trendWithWiggle[i] = 10d * i + wiggle[i];
        }
        Indicator<Num> first = fixed(series, trend);
        Indicator<Num> second = fixed(series, trendWithWiggle);

        assertThat(IndicatorRedundancy.of(series)
                .add("trend", first, IndicatorRedundancy.View.LEVEL)
                .add("trendWithWiggle", second, IndicatorRedundancy.View.LEVEL)
                .analyze()
                .dropped()).containsExactly("trendWithWiggle");
        IndicatorRedundancy.Report changes = IndicatorRedundancy.of(series)
                .add("trend", first)
                .add("trendWithWiggle", second)
                .analyze();
        assertThat(changes.dropped()).isEmpty();
        assertThat(changes.explain("trend").uniqueShare()).isNaN();
    }

    @Test
    void tooFewSamplesDropNothing() {
        BarSeries series = randomWalk(19);
        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("stochK14", new StochasticOscillatorKIndicator(series, 14))
                .add("willR14", new WilliamsRIndicator(series, 14))
                .blocks(10)
                .analyze();

        assertThat(report.dropped()).isEmpty();
        assertThat(report.explain("willR14").worstPeriodSharedVariance()).isNaN();
        assertThat(report.explain("willR14").sharedVariance()).isCloseTo(1d, within(1e-9));
    }

    @Test
    void retriesWhenRetentionAdvancesDuringTheRead() {
        BarSeries series = randomWalk(23);
        series.setMaximumBarCount(BARS);
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        AtomicBoolean appended = new AtomicBoolean();
        Indicator<Num> appendingOnce = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                if (appended.compareAndSet(false, true)) {
                    series.barBuilder().openPrice(100).highPrice(101).lowPrice(99).closePrice(100).add();
                }
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("a", appendingOnce)
                .add("b", close)
                .analyze();

        assertThat(report.startIndex()).isEqualTo(series.getBeginIndex() + 1);
        assertThat(report.endIndex()).isEqualTo(series.getEndIndex());
        assertThat(report.dropped()).containsExactly("b");
    }

    @Test
    void retriesWhenAReadFailsBecauseTheHistoryChanged() {
        BarSeries series = randomWalk(31);
        series.setMaximumBarCount(BARS);
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        AtomicBoolean failed = new AtomicBoolean();
        Indicator<Num> failingOnce = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                if (failed.compareAndSet(false, true)) {
                    series.barBuilder().openPrice(100).highPrice(101).lowPrice(99).closePrice(100).add();
                    throw new IndexOutOfBoundsException(index);
                }
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("a", failingOnce)
                .add("b", close)
                .analyze();

        assertThat(report.endIndex()).isEqualTo(series.getEndIndex());
        assertThat(report.dropped()).containsExactly("b");
    }

    @Test
    void retriesTransientSourceValues() {
        BarSeries series = randomWalk(43);
        ClosePriceIndicator close = new ClosePriceIndicator(series);

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("flaky", transientAt(series, close, 120, 1))
                .add("close", close)
                .analyze();

        assertThat(report.sampleCount()).isEqualTo(BARS - 1);
        assertThat(report.dropped()).containsExactly("close");
    }

    @Test
    void throwsWhenSourceValuesStayTransient() {
        BarSeries series = randomWalk(47);
        ClosePriceIndicator close = new ClosePriceIndicator(series);

        IndicatorRedundancy analysis = IndicatorRedundancy.of(series)
                .add("flaky", transientAt(series, close, 120, Integer.MAX_VALUE))
                .add("close", close);
        assertThrows(ConcurrentModificationException.class, analysis::analyze);
    }

    @Test
    void propagatesReadFailuresWhileTheHistoryIsUnchanged() {
        BarSeries series = randomWalk(37);
        Indicator<Num> broken = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                throw new IllegalStateException("broken");
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };

        IndicatorRedundancy analysis = IndicatorRedundancy.of(series).add("broken", broken);
        assertThrows(IllegalStateException.class, analysis::analyze);
    }

    @Test
    void warmUpCountsTheChangeLagPerSource() {
        BarSeries series = randomWalk(53);
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        EMAIndicator ema = new EMAIndicator(close, 10);
        int emaWarmUp = ema.getCountOfUnstableBars();

        IndicatorRedundancy.Report mixed = IndicatorRedundancy.of(series)
                .add("ema", ema, IndicatorRedundancy.View.LEVEL)
                .add("close", close, IndicatorRedundancy.View.CHANGE)
                .analyze();
        IndicatorRedundancy.Report changes = IndicatorRedundancy.of(series)
                .add("ema", ema, IndicatorRedundancy.View.CHANGE)
                .add("close", close, IndicatorRedundancy.View.CHANGE)
                .analyze();

        assertThat(mixed.startIndex()).isEqualTo(emaWarmUp);
        assertThat(changes.startIndex()).isEqualTo(emaWarmUp + 1);
    }

    @Test
    void changesKeepDecimalPrecisionBeyondDouble() {
        NumFactory decimals = DecimalNumFactory.getInstance(40);
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(decimals).build();
        Random random = new Random(59);
        Num[] values = new Num[BARS];
        Num base = decimals.numOf("100000000000000000000");
        for (int i = 0; i < BARS; i++) {
            series.barBuilder().openPrice(1).highPrice(1).lowPrice(1).closePrice(1).add();
            values[i] = base.plus(decimals.numOf(random.nextInt(2)));
        }

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("level", new FixedIndicator<>(series, values), IndicatorRedundancy.View.CHANGE)
                .add("copy", new FixedIndicator<>(series, values), IndicatorRedundancy.View.CHANGE)
                .add("logLevel", new FixedIndicator<>(series, values), IndicatorRedundancy.View.LOG_CHANGE)
                .analyze();

        assertThat(report.pair("level", "copy").correlation()).isCloseTo(1d, within(1e-9));
        assertThat(report.dropped()).containsExactly("copy", "logLevel");
    }

    @Test
    void changesSurviveDecimalContextsThatRejectTheArithmetic() {
        assertChangesAnalyzed(DecimalNumFactory.getInstance(new MathContext(2, RoundingMode.UNNECESSARY)), "1E+20",
                "1");
        assertChangesAnalyzed(DecimalNumFactory.getInstance(MathContext.UNLIMITED), "3", "4");
        assertChangesAnalyzed(DecimalNumFactory.getInstance(MathContext.UNLIMITED), "100000000000000000000",
                "100000000000000000001");
    }

    @Test
    void logChangesSurviveDecimalsBeyondDoubleRange() {
        assertChangesAnalyzed(DecimalNumFactory.getInstance(MathContext.UNLIMITED), "1E+310", "1.0000000001E+310");
    }

    @Test
    void logChangesKeepBothDirectionsAcrossExtremeDecimalMagnitudes() {
        String[] levels = { "2E+410", "5E+310", "1E-410" };
        double[] logarithms = { Math.log(2) + 410 * Math.log(10), Math.log(5) + 310 * Math.log(10),
                -410 * Math.log(10) };
        assertLogChanges(MathContext.UNLIMITED, levels, logarithms);
        assertLogChanges(new MathContext(2, RoundingMode.UNNECESSARY), levels, logarithms);
    }

    @Test
    void logChangesSurviveQuotientsBeyondTheDecimalExponentRange() {
        assertLogChanges(MathContext.UNLIMITED, new String[] { "1E-17", "1E+2147483647" },
                new double[] { -17 * Math.log(10), 2147483647 * Math.log(10) });
    }

    @Test
    void logChangesTellLargeLossesApartUnderCoarseContexts() {
        assertLogChanges(new MathContext(2, RoundingMode.DOWN), new String[] { "1", "1E-4", "1", "1E-40" },
                new double[] { 0d, -4 * Math.log(10), 0d, -40 * Math.log(10) });
    }

    private static void assertLogChanges(MathContext context, String[] levelText, double[] logarithms) {
        NumFactory decimals = DecimalNumFactory.getInstance(context);
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(decimals).build();
        Num[] levels = Arrays.stream(levelText).map(decimals::numOf).toArray(Num[]::new);
        int bars = 121;
        Num[] values = new Num[bars];
        double[] expected = new double[bars];
        for (int i = 0; i < bars; i++) {
            series.barBuilder().openPrice(1).highPrice(1).lowPrice(1).closePrice(1).add();
            int level = i % levels.length;
            values[i] = levels[level];
            if (i > 0) {
                expected[i] = logarithms[level] - logarithms[(i - 1) % levels.length];
            }
        }

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("decimalLogChange", new FixedIndicator<>(series, values), IndicatorRedundancy.View.LOG_CHANGE)
                .add("reference", fixed(series, expected), IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.sampleCount()).isEqualTo(bars - 1);
        assertThat(report.pair("decimalLogChange", "reference").correlation()).isCloseTo(1d, within(1e-12));
    }

    private static void assertChangesAnalyzed(NumFactory decimals, String low, String high) {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(decimals).build();
        Random random = new Random(83);
        Num[] values = new Num[BARS];
        for (int i = 0; i < BARS; i++) {
            series.barBuilder().openPrice(1).highPrice(1).lowPrice(1).closePrice(1).add();
            values[i] = decimals.numOf(random.nextBoolean() ? low : high);
        }

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("change", new FixedIndicator<>(series, values), IndicatorRedundancy.View.CHANGE)
                .add("logChange", new FixedIndicator<>(series, values), IndicatorRedundancy.View.LOG_CHANGE)
                .analyze();

        assertThat(report.pair("change", "logChange").correlation()).isCloseTo(1d, within(1e-6));
    }

    @Test
    void explainsADropByTheFitsThatCausedIt() {
        BarSeries series = randomWalk(61);
        Random random = new Random(67);
        double[] driver = new double[BARS];
        double[] flipped = new double[BARS];
        for (int i = 0; i < BARS; i++) {
            driver[i] = random.nextGaussian();
            flipped[i] = i < BARS / 2 ? driver[i] : -driver[i];
        }

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("driver", fixed(series, driver), IndicatorRedundancy.View.LEVEL)
                .add("flipped", fixed(series, flipped), IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.dropped()).containsExactly("flipped");
        assertThat(report.explain("flipped").sharedVariance()).isLessThan(0.5);
        assertThat(report.explain("flipped").explainedBy()).containsExactly("driver");
    }

    @Test
    void dropsADuplicateEvenWhenTheKeptSetSaturatesAPeriod() {
        int bars = 121;
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(NUM)
                .withData(IntStream.rangeClosed(1, bars).mapToDouble(i -> i).toArray())
                .build();
        IndicatorRedundancy redundancy = IndicatorRedundancy.of(series);
        double[] first = noise(83, bars);
        redundancy.add("noise0", fixed(series, first), IndicatorRedundancy.View.LEVEL);
        for (int column = 1; column < (bars - 1) / 4 - 1; column++) {
            redundancy.add("noise" + column, fixed(series, noise(83 + column, bars)), IndicatorRedundancy.View.LEVEL);
        }

        IndicatorRedundancy.Report report = redundancy.add("copy", fixed(series, first), IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.dropped()).containsExactly("copy");
        assertThat(report.explain("copy").worstPeriodSharedVariance()).isGreaterThan(0.99);
        assertThat(report.explain("copy").explainedBy()).containsExactly("noise0");
    }

    @Test
    void retriesWhenADependencySeriesChangesDuringTheRead() {
        BarSeries series = randomWalk(71);
        BarSeries other = randomWalk(73);
        ClosePriceIndicator otherClose = new ClosePriceIndicator(other);
        AtomicBoolean replaced = new AtomicBoolean();
        AtomicInteger firstReads = new AtomicInteger();
        Indicator<Num> borrowed = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                if (index == 0) {
                    firstReads.incrementAndGet();
                }
                if (index == 100 && replaced.compareAndSet(false, true)) {
                    Bar last = other.getLastBar();
                    other.addBar(other.barBuilder()
                            .timePeriod(last.getTimePeriod())
                            .endTime(last.getEndTime())
                            .openPrice(1)
                            .highPrice(1)
                            .lowPrice(1)
                            .closePrice(1)
                            .build(), true);
                }
                return otherClose.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }

            @Override
            public List<Indicator<?>> getDependencies() {
                return List.of(otherClose);
            }
        };

        IndicatorRedundancy.of(series).add("borrowed", borrowed, IndicatorRedundancy.View.LEVEL).analyze();

        assertThat(firstReads).hasValue(2);
    }

    @Test
    void samplesOnlyTheCommonRetainedDependencyInterval() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(NUM).withData(1, 2, 3, 4, 5, 6, 7, 8).build();
        BarSeries other = new MockBarSeriesBuilder().withNumFactory(NUM).withData(1, 2, 3, 4, 5, 6).build();
        other.setMaximumBarCount(4);
        ClosePriceIndicator close = new ClosePriceIndicator(other);
        Indicator<Num> borrowed = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 1;
            }

            @Override
            public List<Indicator<?>> getDependencies() {
                return List.of(close);
            }
        };

        IndicatorRedundancy.Report levels = IndicatorRedundancy.of(series)
                .add("borrowed", borrowed, IndicatorRedundancy.View.LEVEL)
                .analyze();
        assertThat(levels.startIndex()).isEqualTo(3);
        assertThat(levels.endIndex()).isEqualTo(5);
        assertThat(levels.sampleCount()).isEqualTo(3);

        IndicatorRedundancy.SweepReport<Integer> changes = IndicatorRedundancy.of(series)
                .sweep(n -> borrowed, List.of(1))
                .analyze();
        assertThat(changes.startIndex()).isEqualTo(4);
        assertThat(changes.endIndex()).isEqualTo(5);
        assertThat(changes.sampleCount()).isEqualTo(2);
    }

    @Test
    void reportsEmptyBoundsWhenAllSamplesAreDiscarded() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(NUM).withData(1, 2, 3).build();
        Indicator<Num> missing = new FixedIndicator<>(series, NaN.NaN, NaN.NaN, NaN.NaN);
        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("missing", missing, IndicatorRedundancy.View.LEVEL)
                .analyze();
        assertThat(report.sampleCount()).isZero();
        assertThat(report.startIndex()).isEqualTo(-1);
        assertThat(report.endIndex()).isEqualTo(-1);

        IndicatorRedundancy.SweepReport<Integer> sweep = IndicatorRedundancy.of(series)
                .sweep(n -> missing, List.of(1))
                .analyze();
        assertThat(sweep.sampleCount()).isZero();
        assertThat(sweep.startIndex()).isEqualTo(-1);
        assertThat(sweep.endIndex()).isEqualTo(-1);
    }

    @Test
    void propagatesReadFailuresAfterAHarmlessAppend() {
        BarSeries series = randomWalk(79);
        Indicator<Num> broken = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                series.barBuilder().openPrice(100).highPrice(101).lowPrice(99).closePrice(100).add();
                throw new IllegalStateException("broken");
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };

        IndicatorRedundancy analysis = IndicatorRedundancy.of(series).add("broken", broken);
        assertThrows(IllegalStateException.class, analysis::analyze);
    }

    @Test
    void logChangesSurviveRatiosOutsideTheDoubleRange() {
        BarSeries series = randomWalk(43);
        double[] swings = new double[BARS];
        for (int i = 0; i < BARS; i++) {
            swings[i] = i % 2 == 0 ? 1e-200 : 1e200;
        }

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("swings", fixed(series, swings), IndicatorRedundancy.View.LOG_CHANGE)
                .add("copy", fixed(series, swings), IndicatorRedundancy.View.LOG_CHANGE)
                .analyze();

        assertThat(report.dropped()).containsExactly("copy");
    }

    @Test
    void constantIndicatorsAreNeverRedundant() {
        BarSeries series = randomWalk(41);
        double[] tenths = new double[BARS];
        double[] fifths = new double[BARS];
        Arrays.fill(tenths, 0.1);
        Arrays.fill(fifths, 0.2);

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("tenths", fixed(series, tenths), IndicatorRedundancy.View.LEVEL)
                .add("fifths", fixed(series, fifths), IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.dropped()).isEmpty();
        assertThat(report.pair("tenths", "fifths").correlation()).isNaN();
        assertThat(report.explain("tenths").sharedVariance()).isNaN();
        assertThat(report.explain("tenths").worstPeriodSharedVariance()).isNaN();
    }

    @Test
    void exactSignInversionsShareAllVariance() {
        BarSeries series = randomWalk(43);
        double[] alternating = new double[BARS];
        double[] inverted = new double[BARS];
        for (int i = 0; i < BARS; i++) {
            alternating[i] = i % 2 == 0 ? 1d : -1d;
            inverted[i] = -alternating[i];
        }

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("alternating", fixed(series, alternating), IndicatorRedundancy.View.LEVEL)
                .add("inverted", fixed(series, inverted), IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.pair("alternating", "inverted").correlation()).isEqualTo(-1d);
        assertThat(report.dropped()).containsExactly("inverted");
    }

    @Test
    void startIndexIsTheFirstComparedBar() {
        BarSeries series = randomWalk(47);
        double[] values = noise(49, BARS);
        Arrays.fill(values, 0, 5, Double.NaN);

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("late", fixed(series, values), IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.startIndex()).isEqualTo(5);
        assertThat(report.sampleCount()).isEqualTo(BARS - 5);
    }

    @Test
    void changesAcceptMixedNumTypes() {
        BarSeries series = randomWalk(37);
        NumFactory decimals = DecimalNumFactory.getInstance();
        double[] levels = noise(39, BARS);
        Num[] mixed = new Num[BARS];
        double[] expected = new double[BARS];
        for (int i = 0; i < BARS; i++) {
            mixed[i] = i % 2 == 0 ? NUM.numOf(levels[i]) : decimals.numOf(levels[i]);
            expected[i] = i == 0 ? 0d : levels[i] - levels[i - 1];
        }

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("mixed", new FixedIndicator<>(series, mixed), IndicatorRedundancy.View.CHANGE)
                .add("reference", fixed(series, expected), IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.pair("mixed", "reference").correlation()).isCloseTo(1d, within(1e-9));
    }

    @Test
    void warmUpStartsAtEachSourcesOwnHistory() {
        BarSeries series = randomWalk(71);
        BarSeries other = randomWalk(73);
        other.setMaximumBarCount(BARS - 40);
        ClosePriceIndicator otherClose = new ClosePriceIndicator(other);
        Indicator<Num> borrowed = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                return otherClose.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }

            @Override
            public List<Indicator<?>> getDependencies() {
                return List.of(otherClose);
            }
        };

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("sma", new SMAIndicator(new ClosePriceIndicator(series), 11), IndicatorRedundancy.View.LEVEL)
                .add("borrowed", borrowed, IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.startIndex()).isEqualTo(40);
    }

    @Test
    void retriesWhenABarIsAppendedDuringTheRead() {
        BarSeries series = randomWalk(79);
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        AtomicBoolean appended = new AtomicBoolean();
        Indicator<Num> appendingOnce = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                if (appended.compareAndSet(false, true)) {
                    series.barBuilder().openPrice(100).highPrice(101).lowPrice(99).closePrice(100).add();
                }
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series).add("a", appendingOnce).analyze();

        assertThat(report.endIndex()).isEqualTo(BARS);
    }

    @Test
    void manyIndicatorsOnShortPeriodsDoNotExplainNoise() {
        int bars = 121;
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(NUM)
                .withData(IntStream.rangeClosed(1, bars).mapToDouble(i -> i).toArray())
                .build();
        IndicatorRedundancy analysis = IndicatorRedundancy.of(series);
        for (int i = 0; i < 40; i++) {
            analysis.add("noise" + i, fixed(series, noise(100 + i, bars)), IndicatorRedundancy.View.LEVEL);
        }

        IndicatorRedundancy.Report report = analysis.analyze();

        assertThat(report.dropped()).isEmpty();
        assertThat(report.explain("noise39").worstPeriodSharedVariance()).isNaN();
    }

    @Test
    void adjustsPeriodFitsForUsablePredictorsOnly() {
        int bars = 121;
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(NUM)
                .withData(IntStream.rangeClosed(1, bars).mapToDouble(i -> i).toArray())
                .build();
        IndicatorRedundancy analysis = IndicatorRedundancy.of(series);
        double[] flat = new double[bars];
        for (int i = 0; i < 29; i++) {
            Arrays.fill(flat, i);
            analysis.add("flat" + i, fixed(series, flat), IndicatorRedundancy.View.LEVEL);
        }
        double[] signal = noise(53, bars);
        analysis.add("signal", fixed(series, signal), IndicatorRedundancy.View.LEVEL)
                .add("copy", fixed(series, signal), IndicatorRedundancy.View.LEVEL);

        IndicatorRedundancy.Report report = analysis.analyze();

        assertThat(report.dropped()).containsExactly("copy");
        assertThat(report.explain("copy").worstPeriodSharedVariance()).isCloseTo(1d, within(1e-9));
    }

    @Test
    void throwsWhenTheHistoryNeverSettles() {
        BarSeries series = randomWalk(29);
        series.setMaximumBarCount(BARS);
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        Indicator<Num> alwaysAppending = new AbstractIndicator<>(series) {
            @Override
            public Num getValue(int index) {
                if (index == series.getEndIndex()) {
                    series.barBuilder().openPrice(100).highPrice(101).lowPrice(99).closePrice(100).add();
                }
                return close.getValue(index);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };

        IndicatorRedundancy analysis = IndicatorRedundancy.of(series).add("a", alwaysAppending).add("b", close);
        assertThrows(ConcurrentModificationException.class, analysis::analyze);
    }

    @Test
    void sweepCollapsesIdenticalParameterValues() {
        BarSeries series = randomWalk(31);
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        IndicatorRedundancy.SweepReport<Integer> sweep = IndicatorRedundancy.of(series)
                .sweep(n -> new SMAIndicator(close, Math.min(n, 5)), List.of(3, 4, 5, 6, 7))
                .coverage(1d)
                .analyze();

        assertThat(sweep.representatives()).containsExactly(3, 4, 5);
        assertThat(sweep.representativeOf(7)).isEqualTo(5);
        assertThat(sweep.groups().get(2).members()).containsExactly(5, 6, 7);
        assertThat(sweep.sharedVariance(6, 7)).isCloseTo(1d, within(1e-12));
        assertThat(sweep.coverage()).isCloseTo(1d, within(1e-12));
        assertThat(sweep.coverageCurve()).hasSize(3);
    }

    @Test
    void sweepCoverageMeetsItsTargetWithFewerValues() {
        BarSeries series = randomWalk(37);
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        List<Integer> lookbacks = IntStream.rangeClosed(2, 30).boxed().toList();
        IndicatorRedundancy.SweepReport<Integer> sweep = IndicatorRedundancy.of(series)
                .sweep(n -> new SMAIndicator(close, n), lookbacks)
                .analyze();

        assertThat(sweep.coverage()).isGreaterThanOrEqualTo(IndicatorRedundancy.DEFAULT_COVERAGE);
        assertThat(sweep.representatives()).hasSizeLessThan(lookbacks.size());
        assertThat(sweep.representatives()).isSorted();
        assertThat(sweep.coverageCurve()).isSorted();
        assertThat(sweep.coverageCurve().get(sweep.representatives().size() - 1))
                .isGreaterThanOrEqualTo(IndicatorRedundancy.DEFAULT_COVERAGE);
        assertThat(sweep.groups().stream().mapToInt(group -> group.members().size()).sum()).isEqualTo(lookbacks.size());
        assertThat(sweep.startIndex()).isEqualTo(30);
    }

    @Test
    void sweepBandsKeepEveryMemberCloseToItsRepresentative() {
        BarSeries series = randomWalk(41);
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        List<Integer> lookbacks = IntStream.rangeClosed(2, 30).boxed().toList();
        IndicatorRedundancy.SweepReport<Integer> sweep = IndicatorRedundancy.of(series)
                .sweep(n -> new SMAIndicator(close, n), lookbacks)
                .minimumShare(0.7)
                .analyze();

        int expectedFirst = 2;
        for (IndicatorRedundancy.Group<Integer> group : sweep.groups()) {
            assertThat(group.minimumShare()).isGreaterThanOrEqualTo(0.7);
            assertThat(group.members().get(0)).isEqualTo(expectedFirst);
            assertThat(group.members()).contains(group.representative());
            for (int first : group.members()) {
                for (int second : group.members()) {
                    assertThat(sweep.sharedVariance(first, second)).isGreaterThanOrEqualTo(0.7);
                }
            }
            expectedFirst = group.members().get(group.members().size() - 1) + 1;
        }
        assertThat(expectedFirst).isEqualTo(31);
        assertThat(sweep.groups()).hasSizeGreaterThan(1);
    }

    @Test
    void sweepWithTooFewSamplesKeepsEveryValue() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(NUM).withData(1, 2, 3, 4, 5).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        IndicatorRedundancy.SweepReport<Integer> sweep = IndicatorRedundancy.of(series)
                .sweep(n -> new SMAIndicator(close, n), List.of(1, 2))
                .analyze();

        assertThat(sweep.representatives()).containsExactly(1, 2);
        assertThat(sweep.coverage()).isNaN();
        assertThat(sweep.coverageCurve()).isEmpty();
    }

    @Test
    void sweepReportsUndefinedSharedVarianceAsNaN() {
        BarSeries series = randomWalk(59);
        double[] flat = new double[BARS];
        Arrays.fill(flat, 5d);
        Indicator<Num> constant = fixed(series, flat);
        Indicator<Num> varying = fixed(series, noise(61, BARS));
        IndicatorRedundancy.SweepReport<String> sweep = IndicatorRedundancy.of(series)
                .sweep(name -> name.equals("flat") ? constant : varying, List.of("flat", "varying"))
                .view(IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(sweep.sharedVariance("flat", "varying")).isNaN();
        assertThat(sweep.sharedVariance("flat", "flat")).isNaN();
        assertThat(sweep.sharedVariance("varying", "varying")).isEqualTo(1d);
        assertThat(sweep.groups().get(0).minimumShare()).isNaN();
        assertThat(sweep.representatives()).containsExactly("flat", "varying");
    }

    @Test
    void largeFiniteValuesStillCorrelate() {
        BarSeries series = randomWalk(67);
        double[] alternating = new double[BARS];
        for (int i = 0; i < BARS; i++) {
            alternating[i] = i % 2 == 0 ? 1e200 : -1e200;
        }

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("a", fixed(series, alternating), IndicatorRedundancy.View.LEVEL)
                .add("b", fixed(series, alternating.clone()), IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.dropped()).containsExactly("b");
    }

    @Test
    void smallMovesAroundALargeLevelStayExact() {
        BarSeries series = randomWalk(73);
        double level = 1e8;
        double ulp = Math.ulp(level);
        double[] raw = new double[BARS];
        double[] shifted = new double[BARS];
        for (int i = 0; i < BARS; i++) {
            int step = i % 30 == 0 ? 0 : i % 30 >= 28 ? 2 : 1;
            raw[i] = level + step * ulp;
            shifted[i] = step * ulp;
        }

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("raw", fixed(series, raw), IndicatorRedundancy.View.LEVEL)
                .add("shifted", fixed(series, shifted), IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.dropped()).containsExactly("shifted");
    }

    @Test
    void scalingKeepsNearbySamplesDistinct() {
        BarSeries series = randomWalk(79);
        double[] first = { 11, 10, 9, 10 };
        double[] second = { 2, 3, 8, 3 };
        double[] x = new double[BARS];
        double[] y = new double[BARS];
        for (int i = 0; i < BARS; i++) {
            x[i] = 1e17 + 16 * first[i % 4];
            y[i] = 1e17 + 16 * second[i % 4];
        }

        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("x", fixed(series, x), IndicatorRedundancy.View.LEVEL)
                .add("y", fixed(series, y), IndicatorRedundancy.View.LEVEL)
                .analyze();

        assertThat(report.dropped()).isEmpty();
    }

    @Test
    void identicalSweepOutputsShareOneRepresentative() {
        double[] closes = new double[128];
        double[] alternating = new double[128];
        for (int i = 0; i < closes.length; i++) {
            closes[i] = i + 1;
            alternating[i] = i % 2 == 0 ? 1 : -1;
        }
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(NUM).withData(closes).build();
        Indicator<Num> one = fixed(series, alternating);
        Indicator<Num> other = fixed(series, alternating.clone());
        IndicatorRedundancy.SweepReport<String> sweep = IndicatorRedundancy.of(series)
                .sweep(name -> name.equals("one") ? one : other, List.of("one", "other"))
                .view(IndicatorRedundancy.View.LEVEL)
                .coverage(1d)
                .analyze();

        assertThat(sweep.representatives()).containsExactly("one");
    }

    @Test
    void periodsTooShortForTheMinimumAreUndefined() {
        BarSeries series = randomWalk(71);
        IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
                .add("stochK14", new StochasticOscillatorKIndicator(series, 14))
                .add("willR14", new WilliamsRIndicator(series, 14))
                .blocks(IndicatorRedundancy.MAX_BLOCKS)
                .analyze();

        assertThat(report.dropped()).isEmpty();
        assertThat(report.pair("stochK14", "willR14").worstPeriodSharedVariance()).isNaN();
        assertThat(report.blocks()).isEqualTo(IndicatorRedundancy.MAX_BLOCKS);
    }

    @Test
    void rejectsInvalidRequests() {
        BarSeries series = randomWalk(43);
        BarSeries other = randomWalk(44);
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        IndicatorRedundancy analysis = IndicatorRedundancy.of(series).add("close", close);

        assertThrows(IllegalArgumentException.class, () -> analysis.add("close", close));
        assertThrows(IllegalArgumentException.class, () -> analysis.add(" ", close));
        assertThrows(IllegalArgumentException.class, () -> analysis.add("other", new ClosePriceIndicator(other)));
        assertThrows(IllegalArgumentException.class, () -> analysis.threshold(0d));
        assertThrows(IllegalArgumentException.class, () -> analysis.threshold(1.01));
        assertThrows(IllegalArgumentException.class, () -> analysis.blocks(0));
        assertThrows(IllegalArgumentException.class, () -> analysis.blocks(IndicatorRedundancy.MAX_BLOCKS + 1));
        assertThrows(IllegalStateException.class, () -> IndicatorRedundancy.of(series).analyze());
        IndicatorRedundancy.Report report = analysis.analyze();
        assertThrows(IllegalArgumentException.class, () -> report.explain("unknown"));
        assertThrows(IllegalArgumentException.class, () -> report.pair("close", "close"));
        assertThrows(IllegalArgumentException.class, () -> analysis.sweep(n -> close, List.of(1, 1)));
        assertThrows(IllegalArgumentException.class, () -> analysis.sweep(n -> close, List.<Integer>of()));
        assertThrows(NullPointerException.class, () -> analysis.sweep(n -> null, List.of(1)));
        assertThrows(IllegalStateException.class,
                () -> analysis.sweep(n -> close, List.of(1)).coverage(0.8).minimumShare(0.8));
        assertThrows(IllegalStateException.class,
                () -> analysis.sweep(n -> close, List.of(1)).minimumShare(0.8).coverage(0.8));
        IndicatorRedundancy.SweepReport<Integer> sweep = analysis.sweep(n -> close, List.of(1)).analyze();
        assertThrows(IllegalArgumentException.class, () -> sweep.representativeOf(2));
    }

    private static BarSeries randomWalk(long seed) {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(NUM).build();
        Random random = new Random(seed);
        double close = 100d;
        for (int i = 0; i < BARS; i++) {
            double open = close;
            close = Math.max(1d, close + random.nextGaussian());
            double high = Math.max(open, close) + Math.abs(random.nextGaussian());
            double low = Math.min(open, close) - Math.abs(random.nextGaussian());
            series.barBuilder().openPrice(open).highPrice(high).lowPrice(low).closePrice(close).add();
        }
        return series;
    }

    private static Indicator<Num> transientAt(BarSeries series, Indicator<Num> source, int index, int failures) {
        AtomicInteger remaining = new AtomicInteger(failures);
        return new CachedIndicator<>(series) {
            @Override
            protected Num calculate(int i) {
                if (i == index && remaining.getAndDecrement() > 0) {
                    markResultTransient();
                    return NaN.NaN;
                }
                return source.getValue(i);
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        };
    }

    private static double[] noise(long seed, int length) {
        Random random = new Random(seed);
        double[] values = new double[length];
        for (int i = 0; i < length; i++) {
            values[i] = random.nextGaussian();
        }
        return values;
    }

    private static Indicator<Num> fixed(BarSeries series, double[] values) {
        Num[] nums = new Num[values.length];
        for (int i = 0; i < values.length; i++) {
            nums[i] = NUM.numOf(values[i]);
        }
        return new FixedIndicator<>(series, nums);
    }
}
