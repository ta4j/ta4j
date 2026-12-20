/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.ta4j.core.num.DoubleNumFactory;

/**
 * Checks with the real garbage collector that a bar shared with a dropped
 * sub-series returns to its single-owner registration without being used again.
 * Tagged {@code integration}: it requests garbage collection, which a JVM may
 * ignore ({@code -XX:+DisableExplicitGC}).
 */
@Tag("integration")
class BaseBarReclaimerIntegrationTest {

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void droppedSubSeriesIsReclaimedWithoutFurtherUse() throws InterruptedException {
        BarSeries parent = new BaseBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withName("parent")
                .build();
        Instant begin = Instant.parse("2014-06-25T00:00:00Z");
        for (int i = 0; i < 40; i++) {
            parent.barBuilder()
                    .timePeriod(Duration.ofHours(1))
                    .endTime(begin.plus(Duration.ofHours(i + 1L)))
                    .openPrice(100)
                    .highPrice(101)
                    .lowPrice(99)
                    .closePrice(100)
                    .volume(1)
                    .add();
        }
        BaseBar shared = (BaseBar) parent.getBar(20);
        BarSeries window = parent.getSubSeries(10, 30);
        assertTrue(shared.isRetainedBySeveralSeries());
        assertFalse(window.isEmpty());
        window = null;

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (shared.isRetainedBySeveralSeries()) {
            assertTrue(System.nanoTime() < deadline, "the dropped sub-series was not reclaimed within 30 s");
            System.gc();
            Thread.sleep(10);
        }
    }
}
