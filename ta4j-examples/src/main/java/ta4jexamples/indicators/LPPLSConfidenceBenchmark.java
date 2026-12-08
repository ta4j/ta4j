/*
 * SPDX-License-Identifier: MIT
 */
package ta4jexamples.indicators;

import java.time.Duration;
import java.time.Instant;
import java.util.SplittableRandom;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeriesBuilder;
import org.ta4j.core.indicators.lppl.LPPLSBubble;
import org.ta4j.core.indicators.lppl.LPPLSConfidence;
import org.ta4j.core.indicators.lppl.LPPLSConfidenceScanIndicator;

/**
 * Measures the single-threaded cost of the LPPLS Confidence scan.
 *
 * <p>
 * A daily update computes the short-scale (40 to 120 bars) and long-scale (125
 * to 750 bars) scans for one new close of one asset. A historical backfill
 * computes the same pair for every bar after the long-scale warm-up. The price
 * path is a seeded random walk, so runs are comparable across machines and
 * branches.
 *
 * <p>
 * Usage: {@code LPPLSConfidenceBenchmark [bars] [measuredUpdates]}, defaults
 * {@code 2000 20}.
 *
 * @since 0.30.2
 */
public class LPPLSConfidenceBenchmark {

    private static final Logger LOG = LogManager.getLogger(LPPLSConfidenceBenchmark.class);

    /**
     * Runs the benchmark.
     *
     * @param args optional bar count and number of measured updates
     */
    public static void main(String[] args) {
        int bars = args.length > 0 ? parsePositive(args[0], "bars") : 2000;
        int updates = args.length > 1 ? parsePositive(args[1], "measuredUpdates") : 20;
        int warmUp = LPPLSConfidenceScanIndicator.LONG_MAX_WINDOW - 1;
        long minimumBars = (long) warmUp + 3 + updates;
        if (bars < minimumBars) {
            throw new IllegalArgumentException(
                    "bars must be at least " + minimumBars + " to warm up and measure " + updates + " updates");
        }
        BarSeries series = randomWalk(bars);
        int lastIndex = series.getEndIndex();

        // JIT warm-up on bars that are not measured.
        for (int i = 0; i < 3; i++) {
            update(series, warmUp + i);
        }

        long totalNanos = 0;
        LPPLSConfidence[] latest = new LPPLSConfidence[0];
        for (int i = updates - 1; i >= 0; i--) {
            long start = System.nanoTime();
            latest = update(series, lastIndex - i);
            totalNanos += System.nanoTime() - start;
        }
        double secondsPerUpdate = totalNanos / 1e9 / updates;
        int backfillBars = lastIndex - warmUp + 1;
        LOG.info("LPPLS daily update (short + long scale, one asset, single thread): {} s", round(secondsPerUpdate));
        LOG.info("Historical backfill for {} bars after the {}-bar warm-up: about {} s per asset", backfillBars, warmUp,
                round(secondsPerUpdate * backfillBars));
        LOG.info("Latest short scale: positive {}, negative {}; long scale: positive {}, negative {}",
                latest[0].confidence(LPPLSBubble.POSITIVE), latest[0].confidence(LPPLSBubble.NEGATIVE),
                latest[1].confidence(LPPLSBubble.POSITIVE), latest[1].confidence(LPPLSBubble.NEGATIVE));
    }

    private static int parsePositive(String text, String name) {
        try {
            int value = Integer.parseInt(text);
            if (value < 1) {
                throw new IllegalArgumentException(name + " must be positive: " + text);
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be an integer: " + text, e);
        }
    }

    private static LPPLSConfidence[] update(BarSeries series, int index) {
        // Fresh indicators so every measured update recalibrates instead of
        // reading the cache.
        return new LPPLSConfidence[] { LPPLSConfidenceScanIndicator.shortScale(series).getValue(index),
                LPPLSConfidenceScanIndicator.longScale(series).getValue(index) };
    }

    private static BarSeries randomWalk(int bars) {
        BarSeries series = new BaseBarSeriesBuilder().withName("lppls-benchmark").build();
        SplittableRandom random = new SplittableRandom(1246L);
        double price = 100.0;
        Instant time = Instant.parse("2020-01-01T00:00:00Z");
        for (int i = 0; i < bars; i++) {
            price *= Math.exp(0.0005 + 0.03 * (random.nextDouble() - 0.5) * 3.4);
            time = time.plus(Duration.ofDays(1));
            series.barBuilder()
                    .timePeriod(Duration.ofDays(1))
                    .endTime(time)
                    .openPrice(price)
                    .highPrice(price)
                    .lowPrice(price)
                    .closePrice(price)
                    .volume(1)
                    .add();
        }
        return series;
    }

    private static double round(double seconds) {
        return Math.round(seconds * 1000.0) / 1000.0;
    }
}
