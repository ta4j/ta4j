/*
 * SPDX-License-Identifier: MIT
 */
package ta4jexamples.indicators;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBar;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;

/**
 * JMH micro-benchmark of the bar registrations that track which series retain a
 * bar.
 *
 * <ul>
 * <li>{@code singleOwnerAppend} - builds a {@value #BAR_COUNT}-bar series:
 * every bar has one owner (the ordinary case). Scored per bar.</li>
 * <li>{@code temporarySubSeries} - cuts {@value #WINDOWS} overlapping
 * {@value #WINDOW}-bar windows from a shared parent with {@code getSubSeries},
 * reads an SMA on each and drops it, as in a walk-forward analysis: the
 * parent's bars are shared and later compacted. Scored per window.</li>
 * <li>{@code singleOwnerMutation} and {@code sharedBarMutation} - change the
 * close price of one bar per operation, on a series that owns its bars alone
 * and on one whose bars a live {@code getSubSeries} window also retains. A
 * mutation notifies every retaining series. Scored per mutation.</li>
 * </ul>
 *
 * <p>
 * The heap of a single-owner bar is not measurable with JMH: compare the
 * retained heap of a large single-owner series after garbage collection
 * instead.
 *
 * <p>
 * Indicator reads on a single-owner or shared series are covered by
 * {@link CachedIndicatorJmhBenchmark}. Run single-threaded and with
 * {@code -t <cores>} as described there, for example
 * {@code org.openjdk.jmh.Main SharedBarJmhBenchmark -t 1}.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 6, time = 1)
@Fork(2)
public class SharedBarJmhBenchmark {

    static final int BAR_COUNT = 5_000;
    static final int WINDOW = 500;
    static final int WINDOWS = 20;

    /** One parent series shared by every benchmark thread. */
    @State(Scope.Benchmark)
    public static class Parent {

        BarSeries series;

        @Setup(Level.Trial)
        public void setUp() {
            series = CachedIndicatorBenchmark.buildSeries(BAR_COUNT);
        }
    }

    /** A series whose bars are retained by nothing else. */
    @State(Scope.Thread)
    public static class SingleOwner {

        BarSeries series;
        int next;

        @Setup(Level.Trial)
        public void setUp() {
            series = CachedIndicatorBenchmark.buildSeries(BAR_COUNT);
        }
    }

    /** A series whose bars a live window also retains. */
    @State(Scope.Thread)
    public static class SharedOwners {

        BarSeries series;
        BarSeries window;
        int next;

        @Setup(Level.Trial)
        public void setUp() {
            series = CachedIndicatorBenchmark.buildSeries(BAR_COUNT);
            window = series.getSubSeries(0, BAR_COUNT);
        }
    }

    @Benchmark
    public void singleOwnerMutation(SingleOwner state, Blackhole blackhole) {
        blackhole.consume(mutate(state.series, state.next++));
    }

    @Benchmark
    public void sharedBarMutation(SharedOwners state, Blackhole blackhole) {
        blackhole.consume(mutate(state.series, state.next++));
        blackhole.consume(state.window);
    }

    private static long mutate(BarSeries series, int counter) {
        BaseBar bar = (BaseBar) series.getBar(Math.floorMod(counter, BAR_COUNT));
        bar.addPrice(bar.getClosePrice());
        return series.getBarHistoryRevision();
    }

    @Benchmark
    @OperationsPerInvocation(BAR_COUNT)
    public void singleOwnerAppend(Blackhole blackhole) {
        blackhole.consume(CachedIndicatorBenchmark.buildSeries(BAR_COUNT));
    }

    @Benchmark
    @OperationsPerInvocation(WINDOWS)
    public void temporarySubSeries(Parent parent, Blackhole blackhole) {
        int step = (BAR_COUNT - WINDOW) / WINDOWS;
        for (int window = 0; window < WINDOWS; window++) {
            int start = window * step;
            BarSeries subSeries = parent.series.getSubSeries(start, start + WINDOW);
            blackhole.consume(
                    new SMAIndicator(new ClosePriceIndicator(subSeries), 20).getValue(subSeries.getEndIndex()));
        }
    }
}
