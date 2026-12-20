/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.pivotpoints;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.Num;

@Tag("benchmark")
class StandardReversalIndicatorBenchmarkTest {

    private static final Logger LOG = LogManager.getLogger(StandardReversalIndicatorBenchmarkTest.class);
    private static final int BARS = 20_000;
    private static final int ITERATIONS = 10;
    private static final int INTRADAY_BARS = 10_000;
    private static final int INTRADAY_MINUTES = 15;
    private static final ZonedDateTime START = ZonedDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);

    @Test
    public void benchmarkStandardReversalIndicator() {
        BarSeries series = createSeries(BARS, 5);
        PivotPointIndicator pivotPointIndicator = new PivotPointIndicator(series, TimeLevel.DAY);

        StandardReversalIndicator r3 = new StandardReversalIndicator(pivotPointIndicator, PivotLevel.RESISTANCE_3);
        StandardReversalIndicator r2 = new StandardReversalIndicator(pivotPointIndicator, PivotLevel.RESISTANCE_2);
        StandardReversalIndicator r1 = new StandardReversalIndicator(pivotPointIndicator, PivotLevel.RESISTANCE_1);
        StandardReversalIndicator s1 = new StandardReversalIndicator(pivotPointIndicator, PivotLevel.SUPPORT_1);
        StandardReversalIndicator s2 = new StandardReversalIndicator(pivotPointIndicator, PivotLevel.SUPPORT_2);
        StandardReversalIndicator s3 = new StandardReversalIndicator(pivotPointIndicator, PivotLevel.SUPPORT_3);

        // Warmup
        for (int i = 0; i < series.getBarCount(); i++) {
            r3.getValue(i);
            r2.getValue(i);
            r1.getValue(i);
            s1.getValue(i);
            s2.getValue(i);
            s3.getValue(i);
        }

        long totalNano = 0;
        Num checksum = series.numFactory().zero();

        for (int iter = 0; iter < ITERATIONS; iter++) {
            PivotPointIndicator pp = new PivotPointIndicator(series, TimeLevel.DAY);
            StandardReversalIndicator[] indicators = new StandardReversalIndicator[] {
                    new StandardReversalIndicator(pp, PivotLevel.RESISTANCE_3),
                    new StandardReversalIndicator(pp, PivotLevel.RESISTANCE_2),
                    new StandardReversalIndicator(pp, PivotLevel.RESISTANCE_1),
                    new StandardReversalIndicator(pp, PivotLevel.SUPPORT_1),
                    new StandardReversalIndicator(pp, PivotLevel.SUPPORT_2),
                    new StandardReversalIndicator(pp, PivotLevel.SUPPORT_3) };

            long start = System.nanoTime();
            for (int i = 0; i < series.getBarCount(); i++) {
                for (StandardReversalIndicator ind : indicators) {
                    Num val = ind.getValue(i);
                    if (!val.isNaN()) {
                        checksum = checksum.plus(val);
                    }
                }
            }
            long elapsed = System.nanoTime() - start;
            totalNano += elapsed;
        }

        long avgMs = (totalNano / ITERATIONS) / 1_000_000;
        LOG.debug("StandardReversalIndicator benchmark over {} bars ({} iterations avg): {} ms, checksum: {}", BARS,
                ITERATIONS, avgMs, checksum);
        assertNotNull(checksum);
    }

    /**
     * Weekly and monthly levels on 15-minute bars, where a period spans hundreds or
     * thousands of bars: the pivot and R1 read at every bar, and a single R1 read
     * at the last bar of fresh indicators.
     */
    @Test
    public void benchmarkWeeklyAndMonthlyLevelsOnIntradayBars() {
        BarSeries series = createSeries(INTRADAY_BARS, INTRADAY_MINUTES);
        for (TimeLevel timeLevel : new TimeLevel[] { TimeLevel.WEEK, TimeLevel.MONTH }) {
            // warmup
            readEveryBar(series, timeLevel);
            readLastBar(series, timeLevel);

            long everyBarNanos = 0;
            long lastBarNanos = 0;
            Num checksum = series.numFactory().zero();
            for (int iter = 0; iter < ITERATIONS; iter++) {
                long start = System.nanoTime();
                checksum = checksum.plus(readEveryBar(series, timeLevel));
                everyBarNanos += System.nanoTime() - start;

                start = System.nanoTime();
                checksum = checksum.plus(readLastBar(series, timeLevel));
                lastBarNanos += System.nanoTime() - start;
            }
            LOG.debug(
                    "{} pivot and R1 over {} bars of {} minutes ({} iterations avg): every bar {} ms, one late R1 read {} ms, checksum: {}",
                    timeLevel, INTRADAY_BARS, INTRADAY_MINUTES, ITERATIONS, everyBarNanos / ITERATIONS / 1_000_000,
                    lastBarNanos / ITERATIONS / 1_000_000, checksum);
            assertNotNull(checksum);
        }
    }

    private static Num readEveryBar(BarSeries series, TimeLevel timeLevel) {
        PivotPointIndicator pivotPoint = new PivotPointIndicator(series, timeLevel);
        StandardReversalIndicator resistance1 = new StandardReversalIndicator(pivotPoint, PivotLevel.RESISTANCE_1);
        Num sum = series.numFactory().zero();
        for (int i = series.getBeginIndex(); i <= series.getEndIndex(); i++) {
            Num pivot = pivotPoint.getValue(i);
            Num level = resistance1.getValue(i);
            if (!pivot.isNaN() && !level.isNaN()) {
                sum = sum.plus(pivot).plus(level);
            }
        }
        return sum;
    }

    private static Num readLastBar(BarSeries series, TimeLevel timeLevel) {
        PivotPointIndicator pivotPoint = new PivotPointIndicator(series, timeLevel);
        Num level = new StandardReversalIndicator(pivotPoint, PivotLevel.RESISTANCE_1).getValue(series.getEndIndex());
        return level.isNaN() ? series.numFactory().zero() : level;
    }

    private BarSeries createSeries(int count, int minutesPerBar) {
        BarSeries series = new MockBarSeriesBuilder().build();
        for (int i = 0; i < count; i++) {
            double open = 100 + (i % 10);
            double high = open + 5;
            double low = open - 5;
            double close = open + 1;
            series.barBuilder()
                    .endTime(START.plusMinutes((long) i * minutesPerBar).toInstant())
                    .openPrice(open)
                    .highPrice(high)
                    .lowPrice(low)
                    .closePrice(close)
                    .volume(1000)
                    .add();
        }
        return series;
    }
}
