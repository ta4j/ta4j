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
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.averages.EMAIndicator;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.PercentRankIndicator;
import org.ta4j.core.indicators.numeric.NumericIndicator;
import org.ta4j.core.num.Num;

/**
 * JMH micro-benchmark of {@code CachedIndicator} /
 * {@code RecursiveCachedIndicator} read paths.
 *
 * <p>
 * Each operation walks every index of a {@value #DEFAULT_BAR_COUNT}-bar series
 * once, the access pattern of a backtest. Scores are reported per bar.
 * <ul>
 * <li>{@code emaFill} - a fresh {@link EMAIndicator}: one cache miss per bar,
 * whose {@code calculate()} reads the cached predecessor while holding the
 * write lock.</li>
 * <li>{@code chainFill} - a fresh {@link PercentRankIndicator} over an EMA/SMA
 * {@link NumericIndicator} chain: a mix of misses and nested hits.</li>
 * <li>{@code emaHits} - a warmed EMA: recursive cache hits only.</li>
 * <li>{@code percentRankHits} - a warmed non-recursive cached indicator: plain
 * {@code getOrCompute} hits (control).</li>
 * <li>{@code sharedEmaHits} - one warmed EMA read by all benchmark threads
 * (read-mostly contention on a shared indicator).</li>
 * </ul>
 *
 * <p>
 * {@code Scope.Thread} state gives every benchmark thread its own series and
 * indicators, as in one backtest per thread. Run single-threaded and with
 * {@code -t <cores>}, for example from the repository root:
 *
 * <pre>
 * mvn -pl ta4j-core,ta4j-examples -am install -DskipTests
 * mvn -q -pl ta4j-examples dependency:build-classpath -Dmdep.outputFile=target/cp.txt -Dmdep.includeScope=test
 * java -cp ta4j-core/target/classes:ta4j-examples/target/test-classes:ta4j-examples/target/classes:$(cat ta4j-examples/target/cp.txt) \
 *     org.openjdk.jmh.Main CachedIndicatorJmhBenchmark -t 1
 * </pre>
 *
 * <p>
 * {@code ta4j-core/target/classes} comes first so the benchmark measures the
 * checked-out core, not an older {@code ta4j-core} SNAPSHOT in the local
 * repository; rebuild it ({@code mvn -pl ta4j-core compile}) after switching
 * branches.
 * </pre>
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 6, time = 1)
@Fork(2)
public class CachedIndicatorJmhBenchmark {

    static final int DEFAULT_BAR_COUNT = 5_000;

    /** Per-thread series, as in one backtest per thread. */
    @State(Scope.Thread)
    public static class ThreadSeries {

        final int barCount = DEFAULT_BAR_COUNT;

        BarSeries series;
        ClosePriceIndicator close;
        EMAIndicator warmEma;
        PercentRankIndicator warmPercentRank;

        @Setup(Level.Trial)
        public void setUp() {
            series = CachedIndicatorBenchmark.buildSeries(barCount);
            close = new ClosePriceIndicator(series);
            warmEma = new EMAIndicator(close, 20);
            warmPercentRank = new PercentRankIndicator(close, 50);
            for (int i = 0; i < barCount; i++) {
                warmEma.getValue(i);
                warmPercentRank.getValue(i);
            }
        }
    }

    /** One warmed indicator shared by every benchmark thread. */
    @State(Scope.Benchmark)
    public static class SharedSeries {

        final int barCount = DEFAULT_BAR_COUNT;
        EMAIndicator ema;

        @Setup(Level.Trial)
        public void setUp() {
            BarSeries series = CachedIndicatorBenchmark.buildSeries(barCount);
            ema = new EMAIndicator(new ClosePriceIndicator(series), 20);
            for (int i = 0; i < barCount; i++) {
                ema.getValue(i);
            }
        }
    }

    @Benchmark
    @OperationsPerInvocation(DEFAULT_BAR_COUNT)
    public void emaFill(ThreadSeries state, Blackhole blackhole) {
        readAll(new EMAIndicator(state.close, 20), state.barCount, blackhole);
    }

    @Benchmark
    @OperationsPerInvocation(DEFAULT_BAR_COUNT)
    public void chainFill(ThreadSeries state, Blackhole blackhole) {
        NumericIndicator spread = NumericIndicator.of(new EMAIndicator(state.close, 12))
                .minus(new EMAIndicator(state.close, 26))
                .dividedBy(new SMAIndicator(state.close, 20));
        readAll(new PercentRankIndicator(spread, 100), state.barCount, blackhole);
    }

    @Benchmark
    @OperationsPerInvocation(DEFAULT_BAR_COUNT)
    public void emaHits(ThreadSeries state, Blackhole blackhole) {
        readAll(state.warmEma, state.barCount, blackhole);
    }

    @Benchmark
    @OperationsPerInvocation(DEFAULT_BAR_COUNT)
    public void percentRankHits(ThreadSeries state, Blackhole blackhole) {
        readAll(state.warmPercentRank, state.barCount, blackhole);
    }

    @Benchmark
    @OperationsPerInvocation(DEFAULT_BAR_COUNT)
    public void sharedEmaHits(SharedSeries state, Blackhole blackhole) {
        readAll(state.ema, state.barCount, blackhole);
    }

    private static void readAll(Indicator<Num> indicator, int barCount, Blackhole blackhole) {
        for (int i = 0; i < barCount; i++) {
            blackhole.consume(indicator.getValue(i));
        }
    }
}
