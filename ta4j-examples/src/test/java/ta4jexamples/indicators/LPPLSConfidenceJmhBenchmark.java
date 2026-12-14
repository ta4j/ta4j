/*
 * SPDX-License-Identifier: MIT
 */
package ta4jexamples.indicators;

import java.time.Duration;
import java.time.Instant;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeriesBuilder;
import org.ta4j.core.indicators.lppl.LPPLSConfidence;
import org.ta4j.core.indicators.lppl.LPPLSConfidenceScanIndicator;

/**
 * JMH benchmark of one LPPLS Confidence update for one asset.
 *
 * <p>
 * Each operation builds fresh scan indicators, so nothing is read from the
 * cache, and evaluates the latest bar of a {@value #BAR_COUNT}-bar seeded
 * random walk of daily closes. {@code dailyUpdate} computes both scales, the
 * cost of one new daily close; multiply it by the bars after the 749-bar
 * long-scale warm-up to estimate a historical backfill. Scores are seconds per
 * update, single-threaded.
 *
 * <p>
 * Run it the same way as {@link CachedIndicatorJmhBenchmark}, for example:
 *
 * <pre>
 * java -cp ta4j-core/target/classes:ta4j-examples/target/test-classes:ta4j-examples/target/classes:$(cat ta4j-examples/target/cp.txt) \
 *     org.openjdk.jmh.Main LPPLSConfidenceJmhBenchmark
 * </pre>
 */
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3)
@Measurement(iterations = 10)
@Fork(1)
@State(Scope.Benchmark)
public class LPPLSConfidenceJmhBenchmark {

    static final int BAR_COUNT = 2_000;

    private BarSeries series;

    @Setup(Level.Trial)
    public void setUp() {
        series = randomWalk(BAR_COUNT);
    }

    @Benchmark
    public LPPLSConfidence shortScaleUpdate() {
        return LPPLSConfidenceScanIndicator.shortScale(series).getValue(series.getEndIndex());
    }

    @Benchmark
    public LPPLSConfidence longScaleUpdate() {
        return LPPLSConfidenceScanIndicator.longScale(series).getValue(series.getEndIndex());
    }

    @Benchmark
    public LPPLSConfidence[] dailyUpdate() {
        int index = series.getEndIndex();
        return new LPPLSConfidence[] { LPPLSConfidenceScanIndicator.shortScale(series).getValue(index),
                LPPLSConfidenceScanIndicator.longScale(series).getValue(index) };
    }

    private static BarSeries randomWalk(int bars) {
        BarSeries walk = new BaseBarSeriesBuilder().withName("lppls-benchmark").build();
        SplittableRandom random = new SplittableRandom(1246L);
        double price = 100.0;
        Instant time = Instant.parse("2020-01-01T00:00:00Z");
        for (int i = 0; i < bars; i++) {
            price *= Math.exp(0.0005 + 0.03 * (random.nextDouble() - 0.5) * 3.4);
            time = time.plus(Duration.ofDays(1));
            walk.barBuilder()
                    .timePeriod(Duration.ofDays(1))
                    .endTime(time)
                    .openPrice(price)
                    .highPrice(price)
                    .lowPrice(price)
                    .closePrice(price)
                    .volume(1)
                    .add();
        }
        return walk;
    }
}
