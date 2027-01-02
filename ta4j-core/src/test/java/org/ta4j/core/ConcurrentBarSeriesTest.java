/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import java.io.Serial;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.BlockingQueue;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries.BarSeriesChangeSnapshot;
import org.ta4j.core.backtest.BarSeriesManager;
import org.ta4j.core.backtest.TradeOnCurrentCloseModel;
import org.ta4j.core.analysis.EquityCurveMode;
import org.ta4j.core.analysis.Returns;
import org.ta4j.core.criteria.ReturnRepresentation;
import org.ta4j.core.analysis.elliott.swing.FractalSwingDetector;
import org.ta4j.core.bars.TimeBarBuilder;
import org.ta4j.core.bars.TimeBarBuilderFactory;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarBuilderFactory;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;
import org.ta4j.core.rules.FixedRule;
import org.ta4j.core.utils.BarSeriesUtils;

/**
 * Comprehensive unit tests for {@link ConcurrentBarSeries} focusing on the
 * incremental, new logic that provides thread safety through ReadWriteLock.
 *
 * @since 0.22.2
 */
public class ConcurrentBarSeriesTest extends AbstractIndicatorTest<BarSeries, Num> {

    private ExecutorService executorService;
    private List<Bar> testBars;
    private BarBuilderFactory barBuilderFactory;

    public ConcurrentBarSeriesTest(NumFactory numFactory) {
        super(numFactory);
    }

    @BeforeEach
    public void setUp() {
        executorService = Executors.newFixedThreadPool(8);
        barBuilderFactory = new MockBarBuilderFactory();

        // Create test bars
        testBars = new ArrayList<>();
        Instant baseTime = Instant.parse("2024-01-01T00:00:00Z");

        for (int i = 0; i < 5; i++) {
            Bar bar = new TimeBarBuilder(numFactory).timePeriod(Duration.ofDays(1))
                    .endTime(baseTime.plus(Duration.ofDays(i)))
                    .openPrice(numOf(i + 1))
                    .highPrice(numOf(i + 2))
                    .lowPrice(numOf(i))
                    .closePrice(numOf(i + 1.5))
                    .volume(numOf(i * 100))
                    .amount(numOf(i * 1000))
                    .trades(i * 10)
                    .build();
            testBars.add(bar);
        }
    }

    @AfterEach
    public void tearDown() {
        if (executorService != null) {
            executorService.shutdownNow();
        }
    }

    @Test
    public void managerResolvesRollingWindowAfterAcquiringRunLock() {
        AtomicBoolean appendBeforeLock = new AtomicBoolean();
        ConcurrentBarSeries series = new ConcurrentBarSeries("rolling-manager", new ArrayList<>(testBars.subList(0, 2)),
                0, 1, false, numFactory, barBuilderFactory) {
            @Override
            public <T> T withReadLock(Supplier<T> action) {
                if (appendBeforeLock.compareAndSet(true, false)) {
                    addBar(testBars.get(2));
                }
                return super.withReadLock(action);
            }
        };
        series.setMaximumBarCount(2);
        BarSeriesManager manager = new BarSeriesManager(series, new TradeOnCurrentCloseModel());
        appendBeforeLock.set(true);

        TradingRecord record = manager.run(new BaseStrategy(new FixedRule(2), new FixedRule()));

        assertTrue(record.getCurrentPosition().isOpened());
        assertEquals(2, record.getCurrentPosition().getEntry().getIndex());
        assertEquals(testBars.get(2).getClosePrice(), record.getCurrentPosition().getEntry().getPricePerAsset());
    }

    @Test
    public void returnsCaptureRollingWindowAfterAcquiringReadLock() {
        AtomicBoolean appendBeforeLock = new AtomicBoolean();
        ConcurrentBarSeries series = new ConcurrentBarSeries("returns-lock", new ArrayList<>(testBars.subList(0, 2)), 0,
                1, false, numFactory, barBuilderFactory) {
            @Override
            public void withReadLock(Runnable action) {
                appendBeforeLease();
                super.withReadLock(action);
            }

            @Override
            public <T> T withReadLock(Supplier<T> action) {
                appendBeforeLease();
                return super.withReadLock(action);
            }

            private void appendBeforeLease() {
                if (appendBeforeLock.compareAndSet(true, false)) {
                    addBar(testBars.get(2));
                }
            }
        };
        series.setMaximumBarCount(2);
        BaseTradingRecord record = new BaseTradingRecord(Trade.buyAt(0, series));
        appendBeforeLock.set(true);

        Returns returns = new Returns(series, record, ReturnRepresentation.DECIMAL, EquityCurveMode.MARK_TO_MARKET);

        Num expected = testBars.get(2)
                .getClosePrice()
                .dividedBy(testBars.get(1).getClosePrice())
                .minus(numFactory.one());
        TestUtils.assertNumEquals(expected, returns.getValue(2));
        assertTrue(returns.getValue(0).isNaN());
    }

    // ==================== Constructor Tests ====================

    @Test
    public void testConvenienceConstructor() {
        ConcurrentBarSeries series = new ConcurrentBarSeries("TestName", testBars);

        assertEquals("TestName", series.getName());
        assertEquals(5, series.getBarCount());
        assertEquals(0, series.getBeginIndex());
        assertEquals(4, series.getEndIndex());
        assertFalse(series.isEmpty());
    }

    @Test
    public void testConvenienceConstructorWithEmptyBars() {
        ConcurrentBarSeries series = new ConcurrentBarSeries("TestName", Collections.emptyList());

        assertEquals("TestName", series.getName());
        assertEquals(0, series.getBarCount());
        assertEquals(-1, series.getBeginIndex());
        assertEquals(-1, series.getEndIndex());
        assertTrue(series.isEmpty());
    }

    @Test
    public void testFullConstructor() {
        ConcurrentBarSeries series = new ConcurrentBarSeries("TestName", testBars, 1, 3, true, numFactory,
                barBuilderFactory);

        assertEquals("TestName", series.getName());
        assertEquals(3, series.getBarCount());
        assertEquals(1, series.getBeginIndex());
        assertEquals(3, series.getEndIndex());
        assertSame(numFactory, series.numFactory());
        assertFalse(series.isEmpty());
    }

    @Test
    public void testConstructorWithCustomReadWriteLock() {
        ReadWriteLock customLock = new ReentrantReadWriteLock();
        ConcurrentBarSeries series = new ConcurrentBarSeries("TestName", testBars, 0, 4, false, numFactory,
                barBuilderFactory, customLock);

        assertEquals("TestName", series.getName());
        assertEquals(5, series.getBarCount());
        assertSame(numFactory, series.numFactory());
    }

    @Test
    public void testConstructorWithNullReadWriteLock() {
        assertThrows(NullPointerException.class, () -> {
            new ConcurrentBarSeries("TestName", testBars, 0, 4, false, numFactory, barBuilderFactory, null);
        });
    }

    @Test
    public void replaceBarIfChangedAcquiresWriteLockForRestatement() {
        RecordingReadWriteLock lock = new RecordingReadWriteLock();
        ConcurrentBarSeries series = new ConcurrentBarSeries("TestName", new ArrayList<>(testBars), 0, 4, false,
                numFactory, barBuilderFactory, lock);
        Bar previousBar = series.getBar(2);
        Bar replacementBar = replacementBarObservingWriteLock(previousBar, lock);
        int beginIndex = series.getBeginIndex();
        int endIndex = series.getEndIndex();
        int barCount = series.getBarCount();

        Bar returnedBar = BarSeriesUtils.replaceBarIfChanged(series, replacementBar);

        assertSame(previousBar, returnedBar);
        assertSame(replacementBar, series.getBar(2));
        assertEquals(barCount, series.getBarCount());
        assertEquals(beginIndex, series.getBeginIndex());
        assertEquals(endIndex, series.getEndIndex());
        assertTrue(lock.wasWriteLockHeldDuringReplacement(),
                "Concurrent replacement should validate the new bar while holding the write lock");
    }

    // ==================== getName() and numFactory() Tests ====================

    @Test
    public void testGetName() {
        ConcurrentBarSeries series = new ConcurrentBarSeries("MySeries", testBars);
        assertEquals("MySeries", series.getName());
    }

    @Test
    public void testGetNameWithEmptySeries() {
        ConcurrentBarSeries series = new ConcurrentBarSeries("EmptySeries", Collections.emptyList());
        assertEquals("EmptySeries", series.getName());
    }

    @Test
    public void testGetNameConcurrentAccess() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeries("ConcurrentSeries", testBars);

        final int readerCount = 10;
        final int operationsPerReader = 100;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(readerCount);
        final AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < readerCount; i++) {
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < operationsPerReader; j++) {
                        String name = series.getName();
                        assertEquals("ConcurrentSeries", name);
                    }
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("getName() operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All getName() operations should complete within timeout");
        assertEquals(readerCount, successCount.get());
    }

    @Test
    public void testNumFactory() {
        ConcurrentBarSeries series = new ConcurrentBarSeries("TestSeries", testBars, 0, 4, false, numFactory,
                barBuilderFactory);
        assertSame(numFactory, series.numFactory());
    }

    @Test
    public void testNumFactoryWithDifferentFactories() {
        NumFactory decimalFactory = DecimalNumFactory.getInstance();
        NumFactory doubleFactory = DoubleNumFactory.getInstance();

        // Create test bars compatible with each factory
        List<Bar> decimalBars = new ArrayList<>();
        List<Bar> doubleBars = new ArrayList<>();
        Instant baseTime = Instant.parse("2024-01-01T00:00:00Z");

        for (int i = 0; i < 5; i++) {
            Bar decimalBar = new TimeBarBuilder(decimalFactory).timePeriod(Duration.ofDays(1))
                    .endTime(baseTime.plus(Duration.ofDays(i)))
                    .openPrice(decimalFactory.numOf(i + 1))
                    .highPrice(decimalFactory.numOf(i + 2))
                    .lowPrice(decimalFactory.numOf(i))
                    .closePrice(decimalFactory.numOf(i + 1.5))
                    .volume(decimalFactory.numOf(i * 100))
                    .amount(decimalFactory.numOf(i * 1000))
                    .trades(i * 10)
                    .build();
            decimalBars.add(decimalBar);

            Bar doubleBar = new TimeBarBuilder(doubleFactory).timePeriod(Duration.ofDays(1))
                    .endTime(baseTime.plus(Duration.ofDays(i)))
                    .openPrice(doubleFactory.numOf(i + 1))
                    .highPrice(doubleFactory.numOf(i + 2))
                    .lowPrice(doubleFactory.numOf(i))
                    .closePrice(doubleFactory.numOf(i + 1.5))
                    .volume(doubleFactory.numOf(i * 100))
                    .amount(doubleFactory.numOf(i * 1000))
                    .trades(i * 10)
                    .build();
            doubleBars.add(doubleBar);
        }

        ConcurrentBarSeries decimalSeries = new ConcurrentBarSeries("DecimalSeries", decimalBars, 0, 4, false,
                decimalFactory, barBuilderFactory);
        ConcurrentBarSeries doubleSeries = new ConcurrentBarSeries("DoubleSeries", doubleBars, 0, 4, false,
                doubleFactory, barBuilderFactory);

        assertSame(decimalFactory, decimalSeries.numFactory());
        assertSame(doubleFactory, doubleSeries.numFactory());
        assertNotSame(decimalSeries.numFactory(), doubleSeries.numFactory());
    }

    @Test
    public void testNumFactoryConcurrentAccess() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeries("ConcurrentSeries", testBars, 0, 4, false, numFactory,
                barBuilderFactory);

        final int readerCount = 10;
        final int operationsPerReader = 100;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(readerCount);
        final AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < readerCount; i++) {
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < operationsPerReader; j++) {
                        NumFactory factory = series.numFactory();
                        assertSame(numFactory, factory);
                    }
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("numFactory() operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All numFactory() operations should complete within timeout");
        assertEquals(readerCount, successCount.get());
    }

    @Test
    public void testGetNameAndNumFactoryTogether() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeries("TestSeries", testBars, 0, 4, false, numFactory,
                barBuilderFactory);

        final int readerCount = 5;
        final int operationsPerReader = 50;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(readerCount);
        final AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < readerCount; i++) {
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < operationsPerReader; j++) {
                        String name = series.getName();
                        NumFactory factory = series.numFactory();
                        assertEquals("TestSeries", name);
                        assertSame(numFactory, factory);
                    }
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("Combined getName()/numFactory() operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All combined operations should complete within timeout");
        assertEquals(readerCount, successCount.get());
    }

    // ==================== Thread Safety Tests for Read Operations
    // ====================

    @Test
    public void testConcurrentReadOperations() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testConcurrentReadOperationsSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        final int readerCount = 10;
        final int operationsPerReader = 100;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(readerCount);
        final AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < readerCount; i++) {
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < operationsPerReader; j++) {
                        // Test various read operations
                        series.getName();
                        series.numFactory();
                        series.getBarCount();
                        series.getBeginIndex();
                        series.getEndIndex();
                        series.getMaximumBarCount();
                        series.getRemovedBarsCount();
                        series.getSeriesPeriodDescription();
                        series.getSeriesPeriodDescriptionInSystemTimeZone();

                        if (series.getBarCount() > 0) {
                            series.getBar(0);
                            series.getBar(series.getEndIndex());
                        }

                        series.getBarData();
                        series.barBuilder();
                    }
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    // Log the exception but don't fail immediately
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("Read operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All readers should complete within timeout");
        assertEquals(readerCount, successCount.get());
    }

    @Test
    public void testConcurrentWriteOperations() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testConcurrentWriteOperationsSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withMaxBarCount(1000)
                .build();

        // Test concurrent write operations with proper synchronization
        // Since BarSeries requires chronological order, we'll test write operations
        // that don't conflict with each other by using a single writer approach
        final int operationsCount = 10;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(1);
        final AtomicInteger successCount = new AtomicInteger(0);

        executorService.submit(() -> {
            try {
                startLatch.await();
                Instant baseTime = Instant.parse("2025-01-01T00:00:00Z");

                for (int j = 0; j < operationsCount; j++) {
                    Bar newBar = new TimeBarBuilder(numFactory).timePeriod(Duration.ofDays(1))
                            .endTime(baseTime.plus(Duration.ofDays(j)))
                            .openPrice(numOf(100 + j))
                            .highPrice(numOf(110 + j))
                            .lowPrice(numOf(90 + j))
                            .closePrice(numOf(105 + j))
                            .volume(numOf(100))
                            .amount(numOf(1000))
                            .trades(10)
                            .build();

                    series.addBar(newBar);

                    // Add trades and prices to the last bar
                    series.addTrade(numOf(10), numOf(50));
                    series.addPrice(numOf(75));
                    series.setMaximumBarCount(1000); // Should not affect anything
                }
                successCount.incrementAndGet();
            } catch (Exception e) {
                LogManager.getLogger(ConcurrentBarSeriesTest.class).warn("Write operation failed: {}", e.getMessage());
            } finally {
                endLatch.countDown();
            }
        });

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "Writer should complete within timeout");
        assertEquals(1, successCount.get());

        // Verify final state is consistent
        assertTrue(series.getBarCount() > 0, "Series should have bars after writes");
    }

    @Test
    public void testConcurrentReadWriteOperations() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testConcurrentReadWriteOperationsSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        final int readerCount = 3;
        final int operationsPerThread = 20;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(readerCount);
        final AtomicInteger successCount = new AtomicInteger(0);

        // Start readers
        for (int i = 0; i < readerCount; i++) {
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < operationsPerThread; j++) {
                        series.getBarCount();
                        series.getBarData();
                        if (series.getBarCount() > 0) {
                            series.getBar(series.getEndIndex());
                        }
                        Thread.sleep(1); // Small delay to allow interleaving
                    }
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    // Log the exception but don't fail immediately
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("Read operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All readers should complete within timeout");
        assertEquals(readerCount, successCount.get());
    }

    // ==================== Immutability and Snapshot Tests ====================

    @Test
    public void testGetBarDataImmutability() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testGetBarDataImmutabilitySeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        List<Bar> snapshot1 = series.getBarData();
        List<Bar> snapshot2 = series.getBarData();

        // Snapshots should be different instances
        assertNotSame(snapshot1, snapshot2);

        // Snapshots should be immutable
        assertThrows(UnsupportedOperationException.class, () -> {
            snapshot1.add(testBars.get(0));
        });

        assertThrows(UnsupportedOperationException.class, () -> {
            snapshot1.remove(0);
        });

        assertThrows(UnsupportedOperationException.class, () -> {
            snapshot1.clear();
        });
    }

    @Test
    public void testGetBarDataSnapshotConsistency() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testGetBarDataSnapshotConsistencySeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        List<Bar> snapshot = series.getBarData();
        int originalSize = snapshot.size();

        // Add a new bar
        Bar newBar = new TimeBarBuilder(numFactory).timePeriod(Duration.ofDays(1))
                .endTime(Instant.parse("2024-01-06T00:00:00Z"))
                .closePrice(numOf(10.0))
                .build();
        series.addBar(newBar);

        // Snapshot should remain unchanged
        assertEquals(originalSize, snapshot.size(), "Snapshot should remain unchanged after mutation");

        // New snapshot should reflect the change
        List<Bar> newSnapshot = series.getBarData();
        assertEquals(originalSize + 1, newSnapshot.size());
    }

    // ==================== SubSeries Tests ====================

    @Test
    public void testGetSubSeriesReturnsConcurrentBarSeries() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testGetSubSeriesReturnsConcurrentBarSeriesSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        BarSeries subSeries = series.getSubSeries(1, 4);

        assertTrue(subSeries instanceof ConcurrentBarSeries, "SubSeries should be ConcurrentBarSeries");
        assertEquals(3, subSeries.getBarCount());
        assertEquals(0, subSeries.getBeginIndex());
        assertEquals(2, subSeries.getEndIndex());
        assertEquals(series.getName(), subSeries.getName());
    }

    @Test
    public void testGetSubSeriesPreservesMaxBarCountAndBarBuilderFactory() {
        BarBuilderFactory customFactory = new TimeBarBuilderFactory(false);
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testGetSubSeriesPreservesMaxBarCountAndBarBuilderFactorySeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(customFactory)
                .withMaxBarCount(3)
                .withBars(new ArrayList<>(testBars))
                .build();

        int startIndex = series.getBeginIndex();
        int endIndex = series.getEndIndex() + 1;
        BarSeries subSeries = series.getSubSeries(startIndex, endIndex);

        assertEquals(series.getMaximumBarCount(), subSeries.getMaximumBarCount());

        subSeries.barBuilder()
                .timePeriod(Duration.ofMinutes(1))
                .endTime(Instant.parse("2024-01-10T00:00:00Z"))
                .closePrice(numOf(50))
                .add();

        assertFalse(subSeries.getLastBar() instanceof RealtimeBar);
    }

    @Test
    public void testGetSubSeriesWithConcurrentAccess() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testGetSubSeriesWithConcurrentAccessSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(2);
        final AtomicBoolean success = new AtomicBoolean(true);

        // Thread 1: Create subseries and access it
        executorService.submit(() -> {
            try {
                startLatch.await();
                BarSeries subSeries = series.getSubSeries(1, 4);
                for (int i = 0; i < 100; i++) {
                    subSeries.getBarCount();
                    subSeries.getBarData();
                    if (subSeries.getBarCount() > 0) {
                        subSeries.getBar(0);
                    }
                }
            } catch (Exception e) {
                success.set(false);
            } finally {
                endLatch.countDown();
            }
        });

        // Thread 2: Modify parent series
        executorService.submit(() -> {
            try {
                startLatch.await();
                for (int i = 0; i < 50; i++) {
                    Bar newBar = new TimeBarBuilder(numFactory).timePeriod(Duration.ofDays(1))
                            .endTime(Instant.parse("2025-01-01T00:00:00Z").plus(Duration.ofDays(i + 10)))
                            .openPrice(numOf(i + 100))
                            .highPrice(numOf(i + 101))
                            .lowPrice(numOf(i + 99))
                            .closePrice(numOf(i + 100))
                            .volume(numOf(100))
                            .amount(numOf(1000))
                            .trades(10)
                            .build();
                    series.addBar(newBar);
                    Thread.sleep(1);
                }
            } catch (Exception e) {
                success.set(false);
            } finally {
                endLatch.countDown();
            }
        });

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All operations should complete within timeout");
        assertTrue(success.get(), "All operations should succeed");
    }

    // ==================== Lock Contention and Deadlock Prevention Tests
    // ====================

    @Test
    public void testNoDeadlockWithMultipleLocks() throws Exception {
        ConcurrentBarSeries series1 = new ConcurrentBarSeriesBuilder().withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withName("Series1")
                .build();

        ConcurrentBarSeries series2 = new ConcurrentBarSeriesBuilder().withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withName("Series2")
                .build();

        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(2);
        final AtomicBoolean success = new AtomicBoolean(true);

        // Thread 1: Lock series1 then series2
        executorService.submit(() -> {
            try {
                startLatch.await();
                for (int i = 0; i < 10; i++) {
                    series1.getBarData(); // Read lock on series1
                    Thread.sleep(1);
                    series2.getBarData(); // Read lock on series2
                    Thread.sleep(1);
                }
            } catch (Exception e) {
                success.set(false);
            } finally {
                endLatch.countDown();
            }
        });

        // Thread 2: Lock series2 then series1
        executorService.submit(() -> {
            try {
                startLatch.await();
                for (int i = 0; i < 10; i++) {
                    series2.getBarData(); // Read lock on series2
                    Thread.sleep(1);
                    series1.getBarData(); // Read lock on series1
                    Thread.sleep(1);
                }
            } catch (Exception e) {
                success.set(false);
            } finally {
                endLatch.countDown();
            }
        });

        startLatch.countDown();
        assertTrue(endLatch.await(5, TimeUnit.SECONDS), "Operations should complete without deadlock");
        assertTrue(success.get(), "All operations should succeed");
    }

    @Test
    public void sharedTerminalBarMutationsDoNotInvertSeriesWriteLocks() throws Exception {
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final BaseBar sharedBar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10),
                numOf(10), numFactory.zero(), numFactory.zero(), 0);
        final CoordinatedMutationLockPhases phases = new CoordinatedMutationLockPhases();
        final ConcurrentBarSeries first = new ConcurrentBarSeries("first-shared-bar", List.of(sharedBar), 0, 0, false,
                numFactory, barBuilderFactory, new CoordinatedMutationReadWriteLock(phases));
        final ConcurrentBarSeries second = new ConcurrentBarSeries("second-shared-bar", List.of(sharedBar), 0, 0, false,
                numFactory, barBuilderFactory, new CoordinatedMutationReadWriteLock(phases));

        final Future<?> priceMutation = executorService.submit(() -> first.addPrice(numOf(20)));
        final Future<?> tradeMutation = executorService.submit(() -> second.addTrade(numOf(1), numOf(30)));
        try {
            priceMutation.get(5, TimeUnit.SECONDS);
            tradeMutation.get(5, TimeUnit.SECONDS);
        } finally {
            priceMutation.cancel(true);
            tradeMutation.cancel(true);
        }

        assertEquals(1, sharedBar.getTrades());
        assertNumEquals(30, sharedBar.getHighPrice());
        assertNumEquals(1, sharedBar.getVolume());
        assertEquals(2L, first.getBarHistoryRevision());
        assertEquals(2L, second.getBarHistoryRevision());
        assertEquals(0, first.getBarSeriesChangeSnapshot(0).earliestChangedIndex());
        assertEquals(0, second.getBarSeriesChangeSnapshot(0).earliestChangedIndex());
    }

    @Test
    public void explicitWriteLeasesDeferSharedBarCallbacksUntilAfterUnlock() throws Exception {
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-02T00:00:00Z");
        final BaseBar sharedBar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10),
                numOf(10), numFactory.zero(), numFactory.zero(), 0);
        final ConcurrentBarSeries first = new ConcurrentBarSeries("first-explicit-lease", List.of(sharedBar), 0, 0,
                false, numFactory, barBuilderFactory);
        final ConcurrentBarSeries second = new ConcurrentBarSeries("second-explicit-lease", List.of(sharedBar), 0, 0,
                false, numFactory, barBuilderFactory);
        final CyclicBarrier writeLeases = new CyclicBarrier(2);

        final Future<?> firstMutation = executorService.submit(() -> first.withWriteLock(() -> {
            CoordinatedMutationLockPhases.await(writeLeases);
            // Separate series leases do not serialize writes to their shared bar.
            synchronized (sharedBar) {
                sharedBar.addPrice(numOf(20));
            }
            assertTrue(first.hasDeferredBarMutations());
            assertTrue(second.hasDeferredBarMutations());
        }));
        final Future<?> secondMutation = executorService.submit(() -> second.withWriteLock(() -> {
            CoordinatedMutationLockPhases.await(writeLeases);
            synchronized (sharedBar) {
                sharedBar.addPrice(numOf(30));
            }
        }));
        try {
            firstMutation.get(5, TimeUnit.SECONDS);
            secondMutation.get(5, TimeUnit.SECONDS);
        } finally {
            firstMutation.cancel(true);
            secondMutation.cancel(true);
        }

        assertFalse(first.hasDeferredBarMutations());
        assertFalse(second.hasDeferredBarMutations());
        assertNumEquals(30, sharedBar.getHighPrice());
        assertEquals(2L, first.getBarHistoryRevision());
        assertEquals(2L, second.getBarHistoryRevision());
    }

    @Test
    public void nestedCompanionTradeMutationsDoNotBypassDeferral() throws Exception {
        final Bar firstCompanion = testBars.get(1);
        final Bar secondCompanion = testBars.get(2);
        final CompanionForwardingBar firstIntermediate = new CompanionForwardingBar(testBars.get(3), secondCompanion,
                CompanionMutation.PRICE);
        final CompanionForwardingBar secondIntermediate = new CompanionForwardingBar(testBars.get(4), firstCompanion,
                CompanionMutation.PRICE);
        final CompanionForwardingBar firstTerminal = new CompanionForwardingBar(testBars.get(3), firstIntermediate,
                CompanionMutation.TRADE);
        final CompanionForwardingBar secondTerminal = new CompanionForwardingBar(testBars.get(4), secondIntermediate,
                CompanionMutation.TRADE);
        final CoordinatedMutationLockPhases phases = new CoordinatedMutationLockPhases();
        final ConcurrentBarSeries first = new ConcurrentBarSeries("first-nested-companion",
                List.of(firstCompanion, firstTerminal), 0, 1, false, numFactory, barBuilderFactory,
                new CoordinatedMutationReadWriteLock(phases));
        final ConcurrentBarSeries second = new ConcurrentBarSeries("second-nested-companion",
                List.of(secondCompanion, secondTerminal), 0, 1, false, numFactory, barBuilderFactory,
                new CoordinatedMutationReadWriteLock(phases));
        final long firstTrades = firstTerminal.getTrades();
        final long secondTrades = secondTerminal.getTrades();

        final Future<?> firstTrade = executorService.submit(() -> first.addTrade(numOf(1), numOf(20)));
        final Future<?> secondTrade = executorService.submit(() -> second.addTrade(numOf(1), numOf(30)));
        try {
            firstTrade.get(5, TimeUnit.SECONDS);
            secondTrade.get(5, TimeUnit.SECONDS);
        } finally {
            firstTrade.cancel(true);
            secondTrade.cancel(true);
        }

        assertEquals(firstTrades + 1, firstTerminal.getTrades());
        assertEquals(secondTrades + 1, secondTerminal.getTrades());
        assertEquals(2L, first.getBarHistoryRevision());
        assertEquals(2L, second.getBarHistoryRevision());
        assertEquals(0, first.getBarSeriesChangeSnapshot(0).earliestChangedIndex());
        assertEquals(0, second.getBarSeriesChangeSnapshot(0).earliestChangedIndex());
    }

    @Test
    public void directTradesWithCompanionsInEachOthersSeriesDoNotDeadlock() throws Exception {
        final Bar firstCompanion = testBars.get(1);
        final Bar secondCompanion = testBars.get(2);
        final CompanionForwardingBar firstTerminal = new CompanionForwardingBar(testBars.get(3), secondCompanion,
                CompanionMutation.PRICE);
        final CompanionForwardingBar secondTerminal = new CompanionForwardingBar(testBars.get(4), firstCompanion,
                CompanionMutation.PRICE);
        final CoordinatedMutationLockPhases phases = new CoordinatedMutationLockPhases();
        final ConcurrentBarSeries first = new ConcurrentBarSeries("first-direct-companion",
                List.of(firstCompanion, firstTerminal), 0, 1, false, numFactory, barBuilderFactory,
                new CoordinatedMutationReadWriteLock(phases));
        final ConcurrentBarSeries second = new ConcurrentBarSeries("second-direct-companion",
                List.of(secondCompanion, secondTerminal), 0, 1, false, numFactory, barBuilderFactory,
                new CoordinatedMutationReadWriteLock(phases));
        final long firstTrades = firstTerminal.getTrades();
        final long secondTrades = secondTerminal.getTrades();

        // Each direct trade holds its own series' write lock while its price hook
        // changes the companion retained by the other series: the companion's
        // publication must wait until the trade has released its lock.
        final Future<?> firstTrade = executorService.submit(() -> firstTerminal.addTrade(numOf(1), numOf(20)));
        final Future<?> secondTrade = executorService.submit(() -> secondTerminal.addTrade(numOf(1), numOf(30)));
        try {
            firstTrade.get(5, TimeUnit.SECONDS);
            secondTrade.get(5, TimeUnit.SECONDS);
        } finally {
            firstTrade.cancel(true);
            secondTrade.cancel(true);
        }

        assertEquals(firstTrades + 1, firstTerminal.getTrades());
        assertEquals(secondTrades + 1, secondTerminal.getTrades());
        assertEquals(2L, first.getBarHistoryRevision());
        assertEquals(2L, second.getBarHistoryRevision());
        assertEquals(0, first.getBarSeriesChangeSnapshot(0).earliestChangedIndex());
        assertEquals(0, second.getBarSeriesChangeSnapshot(0).earliestChangedIndex());
    }

    @Test
    public void directMutationLocksSeriesThatStartRetainingTheBarWhileItAwaitsItsLocks() {
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final HookedReadWriteLock firstLock = new HookedReadWriteLock();
        final HookedReadWriteLock lateLock = new HookedReadWriteLock();
        final AtomicBoolean lateLockHeldDuringMutation = new AtomicBoolean();
        final BaseBar bar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10), numOf(10),
                numFactory.zero(), numFactory.zero(), 0) {
            @Override
            public void addPrice(final Num price) {
                lateLockHeldDuringMutation.set(lateLock.isWriteLockedByCurrentThread());
                super.addPrice(price);
            }
        };
        final ConcurrentBarSeries first = new ConcurrentBarSeries("first-late-owner", List.of(bar), 0, 0, false,
                numFactory, barBuilderFactory, firstLock);
        final AtomicReference<ConcurrentBarSeries> late = new AtomicReference<>();
        // The late series starts retaining the bar once the mutation holds the lock
        // of the only series it knew about, before any field changes.
        firstLock.runAfterNextWriteLock(() -> late.set(new ConcurrentBarSeries("late-owner", List.of(bar), 0, 0, false,
                numFactory, barBuilderFactory, lateLock)));
        final long revision = first.getBarHistoryRevision();

        bar.addTrade(numOf(2), numOf(20));

        assertNotNull(late.get());
        assertTrue(lateLockHeldDuringMutation.get(), "The mutation should hold the late series' write lock");
        assertEquals(revision + 1, first.getBarHistoryRevision());
        assertEquals(revision + 1, late.get().getBarHistoryRevision());
        assertNumEquals(2, bar.getVolume());
        assertEquals(1, bar.getTrades());
    }

    @Test
    public void directMutationPublishesToSeriesThatStartRetainingTheBarMidMutationOnlyAfterUnlocking() {
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final HookedReadWriteLock firstLock = new HookedReadWriteLock();
        final HookedReadWriteLock lateLock = new HookedReadWriteLock();
        final AtomicReference<ConcurrentBarSeries> late = new AtomicReference<>();
        final AtomicReference<Boolean> firstLockHeldWhenLateSeriesPublished = new AtomicReference<>();
        final BaseBar bar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10), numOf(10),
                numFactory.zero(), numFactory.zero(), 0) {
            @Override
            public void addPrice(final Num price) {
                if (late.get() == null) {
                    late.set(new ConcurrentBarSeries("late-owner", List.of(this), 0, 0, false, numFactory,
                            barBuilderFactory, lateLock));
                    lateLock.runAfterNextWriteLock(
                            () -> firstLockHeldWhenLateSeriesPublished.set(firstLock.isWriteLockedByCurrentThread()));
                }
                super.addPrice(price);
            }
        };
        final ConcurrentBarSeries first = new ConcurrentBarSeries("first-mid-mutation-owner", List.of(bar), 0, 0, false,
                numFactory, barBuilderFactory, firstLock);
        final long revision = first.getBarHistoryRevision();

        bar.addTrade(numOf(2), numOf(20));

        // Waiting for the late series' lock while holding the first series' lock
        // could deadlock with a reader of the late series that reads the first.
        assertEquals(Boolean.FALSE, firstLockHeldWhenLateSeriesPublished.get());
        assertEquals(revision + 1, first.getBarHistoryRevision());
        assertEquals(revision + 1, late.get().getBarHistoryRevision());
    }

    @Test
    public void mutationFailureStillInvalidatesEveryRetainingSeries() {
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final BaseBar bar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10), numOf(10),
                numFactory.zero(), numFactory.zero(), 0) {
            @Override
            public void addPrice(Num price) {
                super.addPrice(price);
                throw new IllegalStateException("Custom mutation failed after updating the bar");
            }
        };
        final ConcurrentBarSeries first = new ConcurrentBarSeries("first-failed-mutation", List.of(bar), 0, 0, false,
                numFactory, barBuilderFactory);
        final ConcurrentBarSeries second = new ConcurrentBarSeries("second-failed-mutation", List.of(bar), 0, 0, false,
                numFactory, barBuilderFactory);

        assertThrows(IllegalStateException.class, () -> first.addPrice(numOf(20)));

        assertNumEquals(20, bar.getClosePrice());
        assertEquals(1L, first.getBarHistoryRevision());
        assertEquals(1L, second.getBarHistoryRevision());

        assertThrows(IllegalStateException.class, () -> first.addTrade(numOf(2), numOf(30)));
        assertNumEquals(30, bar.getClosePrice());
        assertEquals(2L, first.getBarHistoryRevision());
        assertEquals(2L, second.getBarHistoryRevision());

        assertThrows(IllegalStateException.class, () -> bar.addTrade(numOf(2), numOf(40)));
        assertNumEquals(40, bar.getClosePrice());
        assertEquals(3L, first.getBarHistoryRevision());
        assertEquals(3L, second.getBarHistoryRevision());
    }

    @Test
    public void failedIncompatiblePriceInvalidatesHistoricalPeer() {
        final NumFactory decimalFactory = DecimalNumFactory.getInstance();
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final Num decimalPrice = decimalFactory.numOf(10);
        final BaseBar sharedBar = new BaseBar(period, start, start.plus(period), decimalPrice, decimalPrice,
                decimalPrice, decimalPrice, decimalFactory.zero(), decimalFactory.zero(), 0);
        final BaseBar historicalBar = new BaseBar(period, start.minus(period), start, decimalPrice, decimalPrice,
                decimalPrice, decimalPrice, decimalFactory.zero(), decimalFactory.zero(), 0);
        final ConcurrentBarSeries terminalA = new ConcurrentBarSeries("incompatible-terminal", List.of(sharedBar), 0, 0,
                false, decimalFactory, barBuilderFactory);
        final ConcurrentBarSeries historicalB = new ConcurrentBarSeries("incompatible-historical",
                List.of(historicalBar, sharedBar), 0, 1, false, decimalFactory, barBuilderFactory);
        final Num incompatiblePrice = DoubleNumFactory.getInstance().numOf(20);
        final long terminalRevision = terminalA.getBarHistoryRevision();
        final long historicalRevision = historicalB.getBarHistoryRevision();

        final ClassCastException failure = assertThrows(ClassCastException.class,
                () -> terminalA.addPrice(incompatiblePrice));

        assertSame(incompatiblePrice, sharedBar.getClosePrice());
        assertEquals(terminalRevision + 1, terminalA.getBarHistoryRevision());
        assertEquals(historicalRevision + 1, historicalB.getBarHistoryRevision());
        assertEquals(0, terminalA.getBarSeriesChangeSnapshot(terminalRevision).earliestChangedIndex());
        assertEquals(1, historicalB.getBarSeriesChangeSnapshot(historicalRevision).earliestChangedIndex());
        assertEquals(0, failure.getSuppressed().length);
    }

    @Test
    public void directFailedIncompatiblePriceInvalidatesEveryRetainingSeries() {
        final NumFactory decimalFactory = DecimalNumFactory.getInstance();
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final Num decimalPrice = decimalFactory.numOf(10);
        final BaseBar sharedBar = new BaseBar(period, start, start.plus(period), decimalPrice, decimalPrice,
                decimalPrice, decimalPrice, decimalFactory.zero(), decimalFactory.zero(), 0);
        final BaseBar historicalBar = new BaseBar(period, start.minus(period), start, decimalPrice, decimalPrice,
                decimalPrice, decimalPrice, decimalFactory.zero(), decimalFactory.zero(), 0);
        final ConcurrentBarSeries terminal = new ConcurrentBarSeries("direct-incompatible-terminal", List.of(sharedBar),
                0, 0, false, decimalFactory, barBuilderFactory);
        final ConcurrentBarSeries historical = new ConcurrentBarSeries("direct-incompatible-historical",
                List.of(historicalBar, sharedBar), 0, 1, false, decimalFactory, barBuilderFactory);
        final Num incompatiblePrice = DoubleNumFactory.getInstance().numOf(20);
        final long terminalRevision = terminal.getBarHistoryRevision();
        final long historicalRevision = historical.getBarHistoryRevision();

        assertThrows(ClassCastException.class, () -> sharedBar.addPrice(incompatiblePrice));

        assertSame(incompatiblePrice, sharedBar.getClosePrice());
        assertEquals(terminalRevision + 1, terminal.getBarHistoryRevision());
        assertEquals(historicalRevision + 1, historical.getBarHistoryRevision());
        assertEquals(0, terminal.getBarSeriesChangeSnapshot(terminalRevision).earliestChangedIndex());
        assertEquals(1, historical.getBarSeriesChangeSnapshot(historicalRevision).earliestChangedIndex());
    }

    @Test
    public void nestedMutationFailurePublishesCompanionAndRestoresDeferralScope() {
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final AtomicBoolean failFirstCompanionMutation = new AtomicBoolean(true);
        final BaseBar companion = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10),
                numOf(10), numFactory.zero(), numFactory.zero(), 0) {
            @Override
            public void addPrice(final Num price) {
                super.addPrice(price);
                if (failFirstCompanionMutation.getAndSet(false)) {
                    throw new IllegalStateException("Custom companion mutation failed after updating the bar");
                }
            }
        };
        final Instant terminalStart = start.plus(period);
        final BaseBar terminal = new BaseBar(period, terminalStart, terminalStart.plus(period), numOf(10), numOf(10),
                numOf(10), numOf(10), numFactory.zero(), numFactory.zero(), 0) {
            @Override
            public void addTrade(final Num tradeVolume, final Num tradePrice) {
                companion.addPrice(tradePrice);
                super.addTrade(tradeVolume, tradePrice);
            }
        };
        final ConcurrentBarSeries first = new ConcurrentBarSeries("first-nested-failed-mutation", List.of(terminal), 0,
                0, false, numFactory, barBuilderFactory);
        final ConcurrentBarSeries second = new ConcurrentBarSeries("second-nested-failed-mutation", List.of(companion),
                0, 0, false, numFactory, barBuilderFactory);

        assertThrows(IllegalStateException.class, () -> first.addTrade(numOf(1), numOf(20)));

        assertNumEquals(20, companion.getClosePrice());
        assertEquals(1L, first.getBarHistoryRevision());
        assertEquals(1L, second.getBarHistoryRevision());

        companion.addPrice(numOf(30));

        assertEquals(2L, second.getBarHistoryRevision());
    }

    @Test
    public void originRevisionIsVisibleBeforeMutationUnlock() {
        final AtomicReference<ConcurrentBarSeries> origin = new AtomicReference<>();
        final AtomicBoolean checking = new AtomicBoolean();
        final AtomicBoolean observed = new AtomicBoolean();
        final ReentrantReadWriteLock lock = new ReentrantReadWriteLock() {
            private final WriteLock observingWriteLock = new WriteLock(this) {
                @Override
                public void unlock() {
                    try {
                        if (checking.get() && getWriteHoldCount() == 1) {
                            observed.set(true);
                            assertEquals(1L, origin.get().getBarHistoryRevision());
                            assertNumEquals(20, origin.get().getLastBar().getClosePrice());
                        }
                    } finally {
                        super.unlock();
                    }
                }
            };

            @Override
            public WriteLock writeLock() {
                return observingWriteLock;
            }
        };
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final BaseBar bar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10), numOf(10),
                numFactory.zero(), numFactory.zero(), 0);
        origin.set(new ConcurrentBarSeries("origin-revision", List.of(bar), 0, 0, false, numFactory, barBuilderFactory,
                lock));
        checking.set(true);

        origin.get().addPrice(numOf(20));
        assertTrue(observed.get(), "write-lock observer was not invoked");
    }

    @Test
    public void localRetainedMutationInvalidationPrecedesWriteUnlock() {
        final AtomicReference<ConcurrentBarSeries> origin = new AtomicReference<>();
        final AtomicReference<CachedIndicator<Num>> cachedClose = new AtomicReference<>();
        final AtomicReference<Num> observedClose = new AtomicReference<>();
        final AtomicReference<Long> observedRevision = new AtomicReference<>();
        final AtomicBoolean outerUnlockObserved = new AtomicBoolean();
        final AtomicBoolean checking = new AtomicBoolean();
        final ReentrantReadWriteLock lock = new ReentrantReadWriteLock() {
            private final WriteLock observingWriteLock = new WriteLock(this) {
                @Override
                public void unlock() {
                    if (checking.get() && getWriteHoldCount() == 1 && outerUnlockObserved.compareAndSet(false, true)) {
                        observedRevision.set(origin.get().getBarHistoryRevision());
                        observedClose.set(cachedClose.get().getValue(0));
                    }
                    super.unlock();
                }
            };

            @Override
            public WriteLock writeLock() {
                return observingWriteLock;
            }
        };
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final BaseBar bar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10), numOf(10),
                numFactory.zero(), numFactory.zero(), 0);
        final BaseBar secondBar = new BaseBar(period, start.plus(period), start.plus(period).plus(period), numOf(30),
                numOf(30), numOf(30), numOf(30), numFactory.zero(), numFactory.zero(), 0);
        origin.set(new ConcurrentBarSeries("local-invalidation", List.of(bar, secondBar), 0, 1, false, numFactory,
                barBuilderFactory, lock));
        cachedClose.set(new CachedIndicator<Num>(origin.get()) {
            @Override
            protected Num calculate(final int index) {
                return getBarSeries().getBar(index).getClosePrice();
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        });

        assertNumEquals(10, cachedClose.get().getValue(0));
        checking.set(true);
        origin.get().withWriteLock(() -> ((BaseBar) origin.get().getBar(0)).addPrice(numOf(20)));
        assertEquals(Long.valueOf(1L), observedRevision.get());
        assertNumEquals(20, observedClose.get());
    }

    @Test
    public void detectorDoesNotInvertSeriesAndReplayLocks() throws Exception {
        final CountDownLatch readerReadAttempted = new CountDownLatch(1);
        final CountDownLatch writerHolding = new CountDownLatch(1);
        final AtomicBoolean armed = new AtomicBoolean();
        final AtomicInteger readerReadCount = new AtomicInteger();
        final AtomicReference<Thread> reader = new AtomicReference<>();
        final ReentrantReadWriteLock lock = new ReentrantReadWriteLock() {
            private final ReadLock coordinatingReadLock = new ReadLock(this) {
                @Override
                public void lock() {
                    final boolean readerAttempt = armed.get() && Thread.currentThread() == reader.get()
                            && readerReadCount.incrementAndGet() == 4;
                    if (!readerAttempt) {
                        super.lock();
                        return;
                    }
                    readerReadAttempted.countDown();
                    try {
                        if (!writerHolding.await(2, TimeUnit.SECONDS)) {
                            throw new AssertionError("writer did not acquire the series lock");
                        }
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError("reader lock coordination interrupted", exception);
                    }
                    final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                    while (!super.tryLock()) {
                        if (System.nanoTime() >= deadline) {
                            throw new AssertionError("writer waited on the detector replay held by this reader");
                        }
                        Thread.yield();
                    }
                }
            };
            private final WriteLock coordinatingWriteLock = new WriteLock(this) {
                @Override
                public void lock() {
                    super.lock();
                    writerHolding.countDown();
                }
            };

            @Override
            public ReadLock readLock() {
                return coordinatingReadLock;
            }

            @Override
            public WriteLock writeLock() {
                return coordinatingWriteLock;
            }
        };
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final BaseBar bar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10), numOf(10),
                numFactory.zero(), numFactory.zero(), 0);
        final ConcurrentBarSeries series = new ConcurrentBarSeries("detector-lock-order", List.of(bar), 0, 0, false,
                numFactory, barBuilderFactory, lock);
        final FractalSwingDetector detector = new FractalSwingDetector(1);
        armed.set(true);

        final Future<?> readerFuture = executorService.submit(() -> {
            reader.set(Thread.currentThread());
            detector.detectPivots(series, 0);
        });
        assertTrue(readerReadAttempted.await(2, TimeUnit.SECONDS), "reader did not reach detector history read");
        final Future<?> writerFuture = executorService
                .submit(() -> series.withWriteLock(() -> detector.detectPivots(series, 0)));

        writerFuture.get(4, TimeUnit.SECONDS);
        readerFuture.get(4, TimeUnit.SECONDS);
    }

    @Test
    public void nestedSeriesCallbacksPublishBeforeOwnUnlock() {
        final ReentrantReadWriteLock outerLock = new ReentrantReadWriteLock();
        final AtomicReference<ConcurrentBarSeries> nestedSeries = new AtomicReference<>();
        final AtomicReference<CachedIndicator<Num>> nestedClose = new AtomicReference<>();
        final AtomicReference<Num> currentClose = new AtomicReference<>(numOf(10));
        final AtomicReference<Long> observedRevision = new AtomicReference<>();
        final AtomicReference<Num> observedClose = new AtomicReference<>();
        final AtomicBoolean armed = new AtomicBoolean();
        final ReentrantReadWriteLock nestedLock = new ReentrantReadWriteLock() {
            private final WriteLock observingWriteLock = new WriteLock(this) {
                @Override
                public void unlock() {
                    final boolean shouldObserve = armed.get();
                    super.unlock();
                    if (shouldObserve) {
                        final long revision = nestedSeries.get().getBarHistoryRevision();
                        if (observedRevision.compareAndSet(null, revision)) {
                            observedClose.set(nestedClose.get().getValue(0));
                        }
                    }
                }
            };

            @Override
            public WriteLock writeLock() {
                return observingWriteLock;
            }
        };
        final ConcurrentBarSeries outer = new ConcurrentBarSeries("nested-callback-outer",
                new ArrayList<>(testBars.subList(0, 2)), 0, 1, false, numFactory, barBuilderFactory, outerLock);
        final ConcurrentBarSeries nested = new ConcurrentBarSeries("nested-callback-nested",
                new ArrayList<>(testBars.subList(0, 2)), 0, 1, false, numFactory, barBuilderFactory, nestedLock);
        nestedSeries.set(nested);
        nestedClose.set(new CachedIndicator<Num>(nested) {
            @Override
            protected Num calculate(final int index) {
                return currentClose.get();
            }

            @Override
            public int getCountOfUnstableBars() {
                return 0;
            }
        });
        assertNumEquals(10, nestedClose.get().getValue(0));
        armed.set(true);

        outer.withWriteLock((java.util.function.Supplier<Void>) () -> {
            nested.withWriteLock((java.util.function.Supplier<Void>) () -> {
                currentClose.set(numOf(20));
                nested.retainedBarMutated((BaseBar) nested.getBar(0), 0);
                return null;
            });
            return null;
        });

        assertEquals(Long.valueOf(1L), observedRevision.get());
        assertNumEquals(20, observedClose.get());
    }

    @Test
    public void testReadWriteLockUpgrade() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testReadWriteLockUpgradeSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(3);
        final AtomicBoolean success = new AtomicBoolean(true);

        // Thread 1: Multiple read operations
        executorService.submit(() -> {
            try {
                startLatch.await();
                for (int i = 0; i < 20; i++) {
                    series.getBarCount();
                    series.getBarData();
                    Thread.sleep(1);
                }
            } catch (Exception e) {
                success.set(false);
            } finally {
                endLatch.countDown();
            }
        });

        // Thread 2: Write operations
        executorService.submit(() -> {
            try {
                startLatch.await();
                for (int i = 0; i < 10; i++) {
                    Bar newBar = new TimeBarBuilder(numFactory).timePeriod(Duration.ofDays(1))
                            .endTime(Instant.parse("2025-01-01T00:00:00Z").plus(Duration.ofDays(i + 10)))
                            .openPrice(numOf(i + 100))
                            .highPrice(numOf(i + 101))
                            .lowPrice(numOf(i + 99))
                            .closePrice(numOf(i + 100))
                            .volume(numOf(100))
                            .amount(numOf(1000))
                            .trades(10)
                            .build();
                    series.addBar(newBar);
                    Thread.sleep(2);
                }
            } catch (Exception e) {
                success.set(false);
            } finally {
                endLatch.countDown();
            }
        });

        // Thread 3: Mixed operations
        executorService.submit(() -> {
            try {
                startLatch.await();
                for (int i = 0; i < 15; i++) {
                    if (i % 2 == 0) {
                        series.getBarCount();
                    } else {
                        // Only add trade if there are bars
                        if (series.getBarCount() > 0) {
                            series.addTrade(numOf(10), numOf(50));
                        }
                    }
                    Thread.sleep(1);
                }
            } catch (Exception e) {
                success.set(false);
            } finally {
                endLatch.countDown();
            }
        });

        startLatch.countDown();
        assertTrue(endLatch.await(20, TimeUnit.SECONDS), "All operations should complete within timeout");
        assertTrue(success.get(), "All operations should succeed");
    }

    @Test
    public void withReadLockSupportsRunnableAndSupplier() {
        var series = new ConcurrentBarSeriesBuilder().withName("withReadLockSupportsRunnableAndSupplierSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        series.withReadLock(() -> assertEquals(0, series.getBarCount()));
        int count = series.withReadLock(series::getBarCount);
        assertEquals(0, count);
    }

    @Test
    public void revisionQueriesWorkInsideReadLock() {
        var series = new ConcurrentBarSeriesBuilder().withName("revisionQueriesWorkInsideReadLockSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();
        series.addBar(streamingBar(Duration.ofMinutes(1), Instant.parse("2024-01-01T00:00:00Z"), 100, 110, 90, 105, 5));
        long initialRevision = series.getBarHistoryRevision();
        series.getBar(0).addPrice(numOf(106));

        series.withReadLock(() -> assertEquals(initialRevision + 1, series.getBarHistoryRevision()));
        BarSeriesChangeSnapshot snapshot = series
                .withReadLock(() -> series.getBarSeriesChangeSnapshot(initialRevision));
        assertEquals(initialRevision + 1, snapshot.revision());
        assertEquals(0, snapshot.earliestChangedIndex());
    }

    @Test
    public void readScopeKeepsWindowAndSnapshotStableAgainstWaitingWriter() throws Exception {
        BarSeries source = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(100).build();
        ReentrantReadWriteLock seriesLock = new ReentrantReadWriteLock();
        ConcurrentBarSeries series = ConstrainedSeriesSupport.seriesWithReadWriteLock(source, seriesLock);
        BarSeriesChangeSnapshot before = series.getBarSeriesChangeSnapshot(-1L);
        CountDownLatch writerStarted = new CountDownLatch(1);
        Future<?>[] writer = new Future<?>[1];
        Bar appended = streamingBar(Duration.ofMinutes(1), Instant.parse("2024-01-01T00:01:00Z"), 101, 101, 101, 101,
                1);

        series.withReadLock(() -> {
            boolean writeLockAcquired = seriesLock.writeLock().tryLock();
            if (writeLockAcquired) {
                seriesLock.writeLock().unlock();
            }
            assertFalse(writeLockAcquired, "read scope must hold the series read lock");
            assertEquals(0, series.getBeginIndex());
            assertEquals(0, series.getEndIndex());
            assertEquals(1, series.getBarCount());
            assertEquals(before, series.getBarSeriesChangeSnapshot(-1L));

            writer[0] = executorService.submit(() -> {
                writerStarted.countDown();
                series.addBar(appended);
            });
            try {
                assertTrue(writerStarted.await(2, TimeUnit.SECONDS), "writer did not start");
            } catch (InterruptedException interruption) {
                Thread.currentThread().interrupt();
                throw new AssertionError("writer did not start", interruption);
            }
            assertEquals(before, series.getBarSeriesChangeSnapshot(-1L));
        });

        writer[0].get(2, TimeUnit.SECONDS);
        assertEquals(1, series.getEndIndex());
        assertEquals(1, series.getBarCount());
    }

    @Test
    public void addTradeJournalsConcurrentRetainedBarMutations() {
        Bar companionBar = testBars.get(1);
        List<Bar> bars = new ArrayList<>(testBars.subList(0, 4));
        bars.add(new CompanionMutatingTradeBar(testBars.get(3), companionBar));

        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("addTradeJournalsConcurrentRetainedBarMutationsSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(bars)
                .build();
        long baselineRevision = series.getBarHistoryRevision();

        // The injected last bar mutates the retained companion at index 1 while
        // addTrade runs, simulating another thread mutating an earlier retained
        // bar between this operation's initial epoch reconciliation and its
        // publication step. That advance must be journaled, not consumed.
        series.addTrade(numOf(1), numOf(100));

        BarSeriesChangeSnapshot snapshot = series.getBarSeriesChangeSnapshot(baselineRevision);
        assertTrue(snapshot.earliestChangedIndex() <= 1,
                "Concurrently mutated retained bar must be journaled, but earliest changed index was "
                        + snapshot.earliestChangedIndex());
    }

    @Test
    public void defaultIngestionProgressesWhileUnrelatedWriteLeaseIsHeld() throws Exception {
        final ConcurrentBarSeries first = new ConcurrentBarSeriesBuilder().withName("held-default-lease")
                .withNumFactory(numFactory)
                .withBars(List.of(testBars.get(0)))
                .build();
        final ConcurrentBarSeries second = new ConcurrentBarSeriesBuilder().withName("independent-default-ingestion")
                .withNumFactory(numFactory)
                .build();
        second.tradeBarBuilder().timePeriod(Duration.ofMinutes(1));
        final CountDownLatch leaseEntered = new CountDownLatch(1);
        final CountDownLatch releaseLease = new CountDownLatch(1);
        final Future<?> heldLease = executorService.submit(() -> first.withWriteLock(() -> {
            leaseEntered.countDown();
            try {
                assertTrue(releaseLease.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failure);
            }
        }));
        Future<?> ingestion = null;
        try {
            assertTrue(leaseEntered.await(10, TimeUnit.SECONDS));
            ingestion = executorService.submit(() -> {
                final Instant time = Instant.parse("2024-05-01T00:00:00Z");
                second.ingestTrade(time, numFactory.one(), numOf(10), RealtimeBar.Side.BUY,
                        RealtimeBar.Liquidity.TAKER);
                second.ingestTrade(time.plusSeconds(1), numFactory.two(), numOf(20), RealtimeBar.Side.BUY,
                        RealtimeBar.Liquidity.TAKER);
            });
            ingestion.get(5, TimeUnit.SECONDS);
            assertFalse(heldLease.isDone());
            assertEquals(1, second.getBarCount());
            assertEquals(BaseRealtimeBar.class, second.getBar(0).getClass());
            final BaseRealtimeBar bar = (BaseRealtimeBar) second.getBar(0);
            assertNumEquals(20, bar.getClosePrice());
            assertNumEquals(3, bar.getVolume());
            assertNumEquals(50, bar.getAmount());
            assertEquals(2, bar.getTrades());
            assertNumEquals(3, bar.getBuyVolume());
            assertNumEquals(3, bar.getTakerVolume());
            assertEquals(1L, second.getBarHistoryRevision());
        } finally {
            releaseLease.countDown();
            heldLease.get(10, TimeUnit.SECONDS);
            if (ingestion != null) {
                ingestion.get(10, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    public void crossSeriesMutationInsideWriteLeaseDoesNotDeadlockNestedPeerRead() throws Exception {
        final CountDownLatch originLocked = new CountDownLatch(1);
        final CountDownLatch peerReadEntered = new CountDownLatch(1);
        final CountDownLatch originReadAttempted = new CountDownLatch(1);
        final AtomicReference<Thread> readerThread = new AtomicReference<>();
        final ReentrantReadWriteLock originLock = new ReentrantReadWriteLock() {
            private final ReadLock observingReadLock = new ReadLock(this) {
                @Override
                public void lock() {
                    if (Thread.currentThread() != readerThread.get()) {
                        super.lock();
                        return;
                    }
                    originReadAttempted.countDown();
                    try {
                        assertTrue(super.tryLock(5, TimeUnit.SECONDS),
                                "Origin writer must release its lease without waiting for the peer reader");
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(failure);
                    }
                }
            };

            @Override
            public ReadLock readLock() {
                return observingReadLock;
            }
        };
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final BaseBar originBar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10),
                numOf(10), numFactory.zero(), numFactory.zero(), 0);
        final BaseBar peerBar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10),
                numOf(10), numFactory.zero(), numFactory.zero(), 0);
        final ConcurrentBarSeries origin = new ConcurrentBarSeries("cross-read-origin", List.of(originBar), 0, 0, false,
                numFactory, barBuilderFactory, originLock);
        final ConcurrentBarSeries peer = new ConcurrentBarSeries("cross-read-peer", List.of(peerBar), 0, 0, false,
                numFactory, barBuilderFactory);
        final Future<?> writer = executorService.submit(() -> origin.withWriteLock(() -> {
            originLocked.countDown();
            try {
                assertTrue(peerReadEntered.await(5, TimeUnit.SECONDS));
                assertTrue(originReadAttempted.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failure);
            }
            peerBar.addPrice(numOf(20));
        }));
        Future<?> reader = null;
        try {
            assertTrue(originLocked.await(5, TimeUnit.SECONDS));
            reader = executorService.submit(() -> {
                readerThread.set(Thread.currentThread());
                peer.withReadLock(() -> {
                    assertNumEquals(10, peerBar.getClosePrice());
                    peerReadEntered.countDown();
                    assertNumEquals(10, origin.getBar(0).getClosePrice());
                });
            });
            writer.get(10, TimeUnit.SECONDS);
            reader.get(10, TimeUnit.SECONDS);
            assertNumEquals(20, peerBar.getClosePrice());
            assertEquals(1L, peer.getBarHistoryRevision());
            assertEquals(0L, origin.getBarHistoryRevision());
        } finally {
            writer.cancel(true);
            if (reader != null) {
                reader.cancel(true);
            }
        }
    }

    @Test
    public void unrelatedSeriesReadAndWriteProgressWhileWriteLeaseIsHeld() throws Exception {
        final ConcurrentBarSeries first = new ConcurrentBarSeries("held-unrelated-lease", List.of(testBars.get(0)), 0,
                0, false, numFactory, barBuilderFactory);
        final ConcurrentBarSeries second = new ConcurrentBarSeries("independent-progress", List.of(testBars.get(1)), 0,
                0, false, numFactory, barBuilderFactory);
        final CountDownLatch leaseEntered = new CountDownLatch(1);
        final CountDownLatch releaseLease = new CountDownLatch(1);
        final Future<?> heldLease = executorService.submit(() -> first.withWriteLock(() -> {
            leaseEntered.countDown();
            try {
                assertTrue(releaseLease.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failure);
            }
        }));
        Future<Num> unrelatedRead = null;
        Future<?> unrelatedWrite = null;
        try {
            assertTrue(leaseEntered.await(10, TimeUnit.SECONDS));
            unrelatedRead = executorService.submit(() -> second.withReadLock(() -> second.getBar(0).getClosePrice()));
            assertNumEquals(2.5, unrelatedRead.get(5, TimeUnit.SECONDS));
            unrelatedWrite = executorService.submit(() -> second.addPrice(numOf(20)));
            unrelatedWrite.get(5, TimeUnit.SECONDS);
            assertFalse(heldLease.isDone(), "The unrelated operations must complete before releasing the first lease");
            assertNumEquals(20, second.getBar(0).getClosePrice());
            assertEquals(1L, second.getBarHistoryRevision());
        } finally {
            releaseLease.countDown();
            heldLease.get(10, TimeUnit.SECONDS);
            if (unrelatedRead != null) {
                unrelatedRead.get(10, TimeUnit.SECONDS);
            }
            if (unrelatedWrite != null) {
                unrelatedWrite.get(10, TimeUnit.SECONDS);
            }
        }
        assertEquals(0L, first.getBarHistoryRevision());
    }

    @Test
    public void directHistoricalPriceMutationWaitsForReadLeaseBeforeChangingValues() throws Exception {
        final BlockingQueue<RetainedMutationEvent> events = new LinkedBlockingQueue<>();
        final AtomicReference<Thread> mutationThread = new AtomicReference<>();
        final MutationEventReadWriteLock lock = new MutationEventReadWriteLock(events, mutationThread);
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final BaseBar bar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10), numOf(10),
                numFactory.zero(), numFactory.zero(), 0);
        final ConcurrentBarSeries series = new ConcurrentBarSeries("historical-price-read-lease",
                List.of(bar, streamingBar(period, start.plus(period), 10, 10, 10, 10, 0)), 0, 1, false, numFactory,
                barBuilderFactory, lock);
        final long revision = series.getBarHistoryRevision();
        final AtomicReference<Future<?>> mutation = new AtomicReference<>();
        try {
            series.withReadLock(() -> {
                mutation.set(executorService.submit(() -> {
                    mutationThread.set(Thread.currentThread());
                    bar.addPrice(numOf(20));
                }));
                try {
                    assertEquals(RetainedMutationEvent.WRITE_LOCK_ATTEMPT, events.poll(10, TimeUnit.SECONDS));
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                }
                assertEquals(revision, series.getBarHistoryRevision());
                assertNumEquals(10, bar.getClosePrice());
                assertNumEquals(10, bar.getHighPrice());
                assertFalse(mutation.get().isDone());
            });
        } finally {
            if (mutation.get() != null) {
                mutation.get().get(10, TimeUnit.SECONDS);
            }
        }
        assertNumEquals(20, bar.getClosePrice());
        assertEquals(revision + 1, series.getBarHistoryRevision());
        assertEquals(0, series.getBarSeriesChangeSnapshot(revision).earliestChangedIndex());
    }

    @Test
    public void directHistoricalTradeMutationCannotExposePartialValuesUnderReadLease() throws Exception {
        record ObservedBar(long revision, Num closePrice, Num volume, Num amount, long trades) {
        }
        final BlockingQueue<RetainedMutationEvent> events = new LinkedBlockingQueue<>();
        final AtomicReference<Thread> mutationThread = new AtomicReference<>();
        final MutationEventReadWriteLock lock = new MutationEventReadWriteLock(events, mutationThread);
        final CountDownLatch finishTrade = new CountDownLatch(1);
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final BaseBar bar = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10), numOf(10),
                numFactory.zero(), numFactory.zero(), 0) {
            @Override
            public void addPrice(final Num price) {
                super.addPrice(price);
                events.add(RetainedMutationEvent.PRICE_APPLIED);
                try {
                    assertTrue(finishTrade.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                }
            }
        };
        final ConcurrentBarSeries series = new ConcurrentBarSeries("historical-trade-read-lease",
                List.of(bar, streamingBar(period, start.plus(period), 10, 10, 10, 10, 0)), 0, 1, false, numFactory,
                barBuilderFactory, lock);
        final long revision = series.getBarHistoryRevision();
        final AtomicReference<Future<?>> mutation = new AtomicReference<>();
        final AtomicReference<Future<?>> reader = new AtomicReference<>();
        final AtomicReference<ObservedBar> observed = new AtomicReference<>();
        try {
            series.withReadLock(() -> {
                mutation.set(executorService.submit(() -> {
                    mutationThread.set(Thread.currentThread());
                    bar.addTrade(numOf(2), numOf(20));
                }));
                final RetainedMutationEvent firstEvent;
                try {
                    firstEvent = events.poll(10, TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                }
                assertNotNull(firstEvent);
                assertEquals(revision, series.getBarHistoryRevision());
                assertNumEquals(0, bar.getVolume());
                assertNumEquals(0, bar.getAmount());
                assertEquals(0, bar.getTrades());
                assertNumEquals(10, bar.getClosePrice());
                assertEquals(RetainedMutationEvent.WRITE_LOCK_ATTEMPT, firstEvent);
            });
            // The mutation now holds the write lock with only the price applied. A
            // reader that arrives at this checkpoint must queue behind it and see the
            // complete trade under the new revision.
            assertEquals(RetainedMutationEvent.PRICE_APPLIED, events.poll(10, TimeUnit.SECONDS));
            reader.set(executorService
                    .submit(() -> series.withReadLock(() -> observed.set(new ObservedBar(series.getBarHistoryRevision(),
                            bar.getClosePrice(), bar.getVolume(), bar.getAmount(), bar.getTrades())))));
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!lock.hasQueuedThreads()) {
                assertTrue(System.nanoTime() < deadline, "The reader should wait for the mutation's write lock");
                Thread.sleep(1);
            }
            assertFalse(reader.get().isDone());
        } finally {
            finishTrade.countDown();
            if (mutation.get() != null) {
                mutation.get().get(10, TimeUnit.SECONDS);
            }
            if (reader.get() != null) {
                reader.get().get(10, TimeUnit.SECONDS);
            }
        }
        final ObservedBar seen = observed.get();
        assertEquals(revision + 1, seen.revision());
        assertNumEquals(20, seen.closePrice());
        assertNumEquals(2, seen.volume());
        assertNumEquals(40, seen.amount());
        assertEquals(1, seen.trades());
        assertNumEquals(20, bar.getClosePrice());
        assertNumEquals(2, bar.getVolume());
        assertNumEquals(40, bar.getAmount());
        assertEquals(1, bar.getTrades());
        assertEquals(revision + 1, series.getBarHistoryRevision());
        assertEquals(0, series.getBarSeriesChangeSnapshot(revision).earliestChangedIndex());
    }

    @Test
    public void directSharedBarMutationNeverWaitsWhileHoldingAnotherSeriesWriteLock() throws Exception {
        final Duration period = Duration.ofMinutes(1);
        final Instant start = Instant.parse("2024-05-01T00:00:00Z");
        final BaseBar shared = new BaseBar(period, start, start.plus(period), numOf(10), numOf(10), numOf(10),
                numOf(10), numFactory.zero(), numFactory.zero(), 0);
        final ConcurrentBarSeries first = new ConcurrentBarSeries("shared-direct-first", List.of(shared), 0, 0, false,
                numFactory, barBuilderFactory);
        final ConcurrentBarSeries second = new ConcurrentBarSeries("shared-direct-second", List.of(shared), 0, 0, false,
                numFactory, barBuilderFactory);
        // The retaining series are locked in creation order, so contend on each of
        // them in turn: the mutation must wait for the contended series without
        // keeping the other one locked.
        final List<List<ConcurrentBarSeries>> contentionRounds = List.of(List.of(first, second),
                List.of(second, first));
        int priorPrice = 10;
        for (int round = 0; round < contentionRounds.size(); round++) {
            final ConcurrentBarSeries contended = contentionRounds.get(round).get(0);
            final ConcurrentBarSeries uncontended = contentionRounds.get(round).get(1);
            final int expectedPrice = 20 + round;
            final long firstRevision = first.getBarHistoryRevision();
            final long secondRevision = second.getBarHistoryRevision();
            final CountDownLatch leaseEntered = new CountDownLatch(1);
            final CountDownLatch releaseLease = new CountDownLatch(1);
            final AtomicReference<Thread> mutationThread = new AtomicReference<>();
            final Future<?> lease = executorService.submit(() -> contended.withWriteLock(() -> {
                leaseEntered.countDown();
                try {
                    assertTrue(releaseLease.await(30, TimeUnit.SECONDS));
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                }
            }));
            Future<?> mutation = null;
            try {
                assertTrue(leaseEntered.await(10, TimeUnit.SECONDS));
                mutation = executorService.submit(() -> {
                    mutationThread.set(Thread.currentThread());
                    shared.addPrice(numOf(expectedPrice));
                });
                final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (mutationThread.get() == null || mutationThread.get().getState() != Thread.State.WAITING) {
                    assertTrue(System.nanoTime() < deadline,
                            "Mutation should wait for the contended series within the timeout");
                    Thread.sleep(1);
                }
                executorService.submit(() -> uncontended.withWriteLock(() -> {
                })).get(5, TimeUnit.SECONDS);
                assertFalse(mutation.isDone());
                assertNumEquals(priorPrice, shared.getClosePrice());
            } finally {
                releaseLease.countDown();
                lease.get(10, TimeUnit.SECONDS);
                if (mutation != null) {
                    mutation.get(10, TimeUnit.SECONDS);
                }
            }
            assertNumEquals(expectedPrice, shared.getClosePrice());
            assertEquals(firstRevision + 1, first.getBarHistoryRevision());
            assertEquals(secondRevision + 1, second.getBarHistoryRevision());
            priorPrice = expectedPrice;
        }
    }

    @Test
    public void directRetainedMutationWaitsForConcurrentHeadEviction() throws Exception {
        final BlockingQueue<RetainedMutationEvent> events = new LinkedBlockingQueue<>();
        final AtomicReference<Thread> mutationThread = new AtomicReference<>();
        final MutationEventReadWriteLock lock = new MutationEventReadWriteLock(events, mutationThread);
        final RetainedMutationEventBar retainedBar = new RetainedMutationEventBar(testBars.get(1), events,
                mutationThread);
        // Register the same bar twice. The append below evicts its first alias
        // while the callback waits, so publication must revalidate the survivor.
        final List<Bar> bars = new ArrayList<>(List.of(retainedBar, retainedBar));
        final ConcurrentBarSeries series = new ConcurrentBarSeries(
                "directRetainedMutationWaitsForConcurrentHeadEviction", bars, 0, 1, false, numFactory,
                barBuilderFactory, lock);
        series.setMaximumBarCount(2);
        final long revisionBeforeMutation = series.getBarHistoryRevision();
        final CountDownLatch writerLocked = new CountDownLatch(1);
        final CountDownLatch evictHead = new CountDownLatch(1);
        final CountDownLatch evictionComplete = new CountDownLatch(1);
        final CountDownLatch releaseWriter = new CountDownLatch(1);
        final Bar appendedBar = streamingBar(Duration.ofDays(1), retainedBar.getEndTime(), 10, 10, 10, 10, 1);

        final Future<?> eviction = executorService.submit(() -> {
            lock.writeLock().lock();
            try {
                writerLocked.countDown();
                try {
                    evictHead.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                series.addBar(appendedBar, false);
                evictionComplete.countDown();
                try {
                    releaseWriter.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            } finally {
                lock.writeLock().unlock();
            }
        });
        assertTrue(writerLocked.await(10, TimeUnit.SECONDS), "Writer should acquire the lock within the timeout");
        final Future<?> mutation = executorService.submit(() -> retainedBar.addPrice(numOf(20)));
        try {
            assertEquals(RetainedMutationEvent.WRITE_LOCK_ATTEMPT, events.poll(10, TimeUnit.SECONDS),
                    "Mutation should attempt the series write lock within the timeout");
            evictHead.countDown();
            assertTrue(evictionComplete.await(10, TimeUnit.SECONDS), "Eviction should complete within the timeout");
        } finally {
            evictHead.countDown();
            releaseWriter.countDown();
        }
        mutation.get(10, TimeUnit.SECONDS);
        eviction.get(10, TimeUnit.SECONDS);

        assertEquals(1, series.getBeginIndex());
        assertEquals(2, series.getEndIndex());
        assertEquals(2, series.getBarCount());
        assertEquals(revisionBeforeMutation + 1, series.getBarHistoryRevision());
        assertEquals(1, series.getBarSeriesChangeSnapshot(revisionBeforeMutation).earliestChangedIndex());
    }

    @Test
    public void withWriteLockSupportsRunnableAndSupplier() {
        var series = new ConcurrentBarSeriesBuilder().withName("withWriteLockSupportsRunnableAndSupplierSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        series.withWriteLock(() -> series.addBar(streamingBar(period, start, 100, 110, 90, 105, 5)));

        int count = series.withWriteLock(series::getBarCount);
        assertEquals(1, count);
        assertEquals(1, series.getBarCount());
    }

    // ==================== Edge Cases and Error Conditions ====================

    @Test
    public void testConcurrentExceptionHandling() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testConcurrentExceptionHandlingSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(2);
        final AtomicInteger exceptionCount = new AtomicInteger(0);

        // Thread 1: Valid operations
        executorService.submit(() -> {
            try {
                startLatch.await();
                for (int i = 0; i < 10; i++) {
                    series.getBarCount();
                    series.getBarData();
                }
            } catch (Exception e) {
                exceptionCount.incrementAndGet();
            } finally {
                endLatch.countDown();
            }
        });

        // Thread 2: Operations that may throw exceptions
        executorService.submit(() -> {
            try {
                startLatch.await();
                for (int i = 0; i < 10; i++) {
                    try {
                        // This should throw IndexOutOfBoundsException
                        series.getBar(1000);
                    } catch (IndexOutOfBoundsException e) {
                        // Expected exception
                    }

                    try {
                        // This should throw IllegalArgumentException
                        series.getSubSeries(-1, 5);
                    } catch (IllegalArgumentException e) {
                        // Expected exception
                    }
                }
            } catch (Exception e) {
                exceptionCount.incrementAndGet();
            } finally {
                endLatch.countDown();
            }
        });

        startLatch.countDown();
        assertTrue(endLatch.await(5, TimeUnit.SECONDS), "All operations should complete within timeout");

        // Should have no unexpected exceptions
        assertEquals(0, exceptionCount.get());
    }

    @Test
    public void testConcurrentBarDataConsistency() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testConcurrentBarDataConsistencySeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        final int writerCount = 3;
        final int barsPerWriter = 10;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(writerCount);
        final AtomicInteger totalBarsAdded = new AtomicInteger(0);

        for (int i = 0; i < writerCount; i++) {
            final int writerId = i;
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    // Use a fixed base time plus writer offset to ensure chronological order
                    Instant baseTime = Instant.parse("2025-01-01T00:00:00Z").plus(Duration.ofMinutes(writerId * 100L));

                    for (int j = 0; j < barsPerWriter; j++) {
                        Bar newBar = new TimeBarBuilder(numFactory).timePeriod(Duration.ofMinutes(1))
                                .endTime(baseTime.plus(Duration.ofMinutes(j)))
                                .openPrice(numOf(writerId * 1000 + j))
                                .highPrice(numOf(writerId * 1000 + j + 1))
                                .lowPrice(numOf(writerId * 1000 + j - 1))
                                .closePrice(numOf(writerId * 1000 + j))
                                .volume(numOf(100))
                                .amount(numOf(1000))
                                .trades(10)
                                .build();

                        series.addBar(newBar);
                        totalBarsAdded.incrementAndGet();

                        // Verify consistency after each addition
                        List<Bar> snapshot = series.getBarData();
                        assertNotNull(snapshot, "Snapshot should not be null");
                        assertTrue(snapshot.size() <= totalBarsAdded.get(), "Snapshot size should be reasonable");
                    }
                } catch (Exception e) {
                    fail("Writer failed: " + e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(20, TimeUnit.SECONDS), "All writers should complete within timeout");

        // Final verification
        assertEquals(totalBarsAdded.get(), series.getBarCount());
        List<Bar> finalSnapshot = series.getBarData();
        assertEquals(totalBarsAdded.get(), finalSnapshot.size());
    }

    // ==================== Performance and Stress Tests ====================

    @Test
    public void testHighFrequencyReadWriteOperations() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testHighFrequencyReadWriteOperationsSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        final int operationCount = 1000;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(2);
        final AtomicInteger readCount = new AtomicInteger(0);
        final AtomicInteger writeCount = new AtomicInteger(0);

        // Reader thread
        executorService.submit(() -> {
            try {
                startLatch.await();
                for (int i = 0; i < operationCount; i++) {
                    series.getBarCount();
                    series.getBarData();
                    readCount.incrementAndGet();
                }
            } catch (Exception e) {
                fail("Reader failed: " + e.getMessage());
            } finally {
                endLatch.countDown();
            }
        });

        // Writer thread
        executorService.submit(() -> {
            try {
                startLatch.await();
                Instant baseTime = Instant.now();
                for (int i = 0; i < operationCount; i++) {
                    Bar newBar = new TimeBarBuilder(numFactory).timePeriod(Duration.ofMinutes(1))
                            .endTime(baseTime.plus(Duration.ofMinutes(i)))
                            .openPrice(numOf(i))
                            .highPrice(numOf(i + 1))
                            .lowPrice(numOf(i - 1))
                            .closePrice(numOf(i))
                            .volume(numOf(100))
                            .amount(numOf(1000))
                            .trades(10)
                            .build();

                    series.addBar(newBar);
                    writeCount.incrementAndGet();
                }
            } catch (Exception e) {
                fail("Writer failed: " + e.getMessage());
            } finally {
                endLatch.countDown();
            }
        });

        startLatch.countDown();
        assertTrue(endLatch.await(30, TimeUnit.SECONDS), "High frequency operations should complete within timeout");

        assertEquals(operationCount, readCount.get());
        assertEquals(operationCount, writeCount.get());
        assertEquals(operationCount, series.getBarCount());
    }

    // ==================== Streaming Bar Integration Tests ====================

    @Test
    public void ingestStreamingBarAppendsBar() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestStreamingBarAppendsBarSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        var result = series.ingestStreamingBar(streamingBar(period, start, 100, 110, 90, 105, 5));

        assertEquals(1, series.getBarCount());
        assertEquals(ConcurrentBarSeries.StreamingBarIngestAction.APPENDED, result.action());
        assertEquals(0, result.index());
        var bar = series.getLastBar();
        assertEquals(start.plus(period), bar.getEndTime());
        assertEquals(numOf(105), bar.getClosePrice());
        assertEquals(numOf(90), bar.getLowPrice());
        assertEquals(numOf(5), bar.getVolume());
    }

    @Test
    public void ingestStreamingBarReplacesLatestInterval() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestStreamingBarReplacesLatestIntervalSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        series.ingestStreamingBar(streamingBar(period, start, 100, 110, 90, 105, 5));
        var result = series.ingestStreamingBar(streamingBar(period, start, 105, 120, 95, 115, 8));

        assertEquals(1, series.getBarCount());
        assertEquals(ConcurrentBarSeries.StreamingBarIngestAction.REPLACED_LAST, result.action());
        assertEquals(0, result.index());
        var bar = series.getLastBar();
        assertEquals(numOf(115), bar.getClosePrice());
        assertEquals(numOf(8), bar.getVolume());
    }

    @Test
    public void ingestStreamingBarUpdatesOlderInterval() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestStreamingBarUpdatesOlderIntervalSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:00Z");
        var second = start.plus(period);

        series.ingestStreamingBar(streamingBar(period, start, 100, 110, 90, 105, 5));
        series.ingestStreamingBar(streamingBar(period, second, 105, 120, 95, 115, 8));

        var result = series.ingestStreamingBar(streamingBar(period, start, 200, 210, 190, 205, 15));

        assertEquals(2, series.getBarCount());
        assertEquals(ConcurrentBarSeries.StreamingBarIngestAction.REPLACED_HISTORICAL, result.action());
        assertEquals(0, result.index());
        assertEquals(numOf(205), series.getBar(0).getClosePrice());
        assertEquals(numOf(115), series.getBar(1).getClosePrice());
    }

    @Test
    public void ingestStreamingBarsSortNewestFirstPayloads() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestStreamingBarsSortNewestFirstPayloadsSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();
        var period = Duration.ofSeconds(60);
        var first = Instant.parse("2024-01-01T00:00:00Z");
        var second = first.plus(period);

        var newestFirst = List.of(streamingBar(period, second, 105, 115, 95, 110, 8),
                streamingBar(period, first, 100, 110, 90, 105, 5));

        var results = series.ingestStreamingBars(newestFirst);

        assertEquals(2, series.getBarCount());
        assertEquals(2, results.size());
        assertEquals(ConcurrentBarSeries.StreamingBarIngestAction.APPENDED, results.get(0).action());
        assertEquals(0, results.get(0).index());
        assertEquals(ConcurrentBarSeries.StreamingBarIngestAction.APPENDED, results.get(1).action());
        assertEquals(1, results.get(1).index());
        assertEquals(first.plus(period), series.getBar(0).getEndTime());
        assertEquals(second.plus(period), series.getBar(1).getEndTime());
    }

    @Test
    public void ingestStreamingBarReportsSeriesIndexAfterEviction() {
        var series = new ConcurrentBarSeriesBuilder()
                .withName("ingestStreamingBarReportsSeriesIndexAfterEvictionSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withMaxBarCount(2)
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        series.ingestStreamingBar(streamingBar(period, start, 100, 110, 90, 105, 5));
        series.ingestStreamingBar(streamingBar(period, start.plus(period), 105, 115, 95, 110, 6));
        series.ingestStreamingBar(streamingBar(period, start.plus(period).plus(period), 110, 120, 100, 115, 7));

        var result = series.ingestStreamingBar(streamingBar(period, start.plus(period), 200, 210, 190, 205, 8));

        assertEquals(2, series.getBarCount());
        assertEquals(ConcurrentBarSeries.StreamingBarIngestAction.REPLACED_HISTORICAL, result.action());
        assertEquals(1, result.index());
        assertEquals(numOf(205), series.getBar(1).getClosePrice());
    }

    @Test
    public void ingestStreamingBarRejectsMismatchedNumFactory() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestStreamingBarRejectsMismatchedNumFactorySeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        var foreignFactory = numFactory instanceof DoubleNumFactory ? DecimalNumFactory.getInstance()
                : DoubleNumFactory.getInstance();
        var foreignBar = new TimeBarBuilder(foreignFactory).timePeriod(period)
                .beginTime(start)
                .endTime(start.plus(period))
                .openPrice(1)
                .highPrice(2)
                .lowPrice(0)
                .closePrice(1)
                .volume(1)
                .build();

        assertThrows(IllegalArgumentException.class, () -> series.ingestStreamingBar(foreignBar));
    }

    // ==================== Streaming Trade Integration Tests ====================

    @Test
    public void ingestTradeBuildsTimeBarFromTrades() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestTradeBuildsTimeBarFromTradesSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory())
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:30Z");
        var alignedStart = Instant.parse("2024-01-01T00:00:00Z");

        series.tradeBarBuilder().timePeriod(period);

        series.ingestTrade(start, 1, 100);
        series.ingestTrade(start.plusSeconds(10), 2, 105);
        series.ingestTrade(start.plusSeconds(20), 1, 95);

        assertEquals(1, series.getBarCount());
        var bar = series.getLastBar();
        assertEquals(alignedStart, bar.getBeginTime());
        assertEquals(alignedStart.plus(period), bar.getEndTime());
        assertEquals(numOf(100), bar.getOpenPrice());
        assertEquals(numOf(105), bar.getHighPrice());
        assertEquals(numOf(95), bar.getLowPrice());
        assertEquals(numOf(95), bar.getClosePrice());
        assertEquals(numOf(4), bar.getVolume());
        assertEquals(numOf(405), bar.getAmount());
        assertEquals(3, bar.getTrades());
    }

    @Test
    public void tradeBarBuilderFacadeSharesInternalTradeState() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("tradeBarBuilderReturnsFacadeSharingInternalTradeStateSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory())
                .build();
        Duration period = Duration.ofSeconds(60);
        Instant start = Instant.parse("2024-01-01T00:00:30Z");

        BarBuilder first = series.tradeBarBuilder();
        BarBuilder second = series.tradeBarBuilder();

        assertNotSame(first, second);
        first.timePeriod(period);
        second.addTrade(start, numOf(1), numOf(100));

        assertEquals(1, series.getBarCount());
        assertEquals(Instant.parse("2024-01-01T00:00:00Z"), series.getLastBar().getBeginTime());
        assertEquals(numOf(100), series.getLastBar().getClosePrice());
    }

    @Test
    public void ingestTradeRollsOverTimePeriods() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestTradeRollsOverTimePeriodsSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory())
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        series.tradeBarBuilder().timePeriod(period);

        series.ingestTrade(start, 1, 100);
        series.ingestTrade(start.plusSeconds(70), 2, 110);

        assertEquals(2, series.getBarCount());
        var first = series.getBar(0);
        assertEquals(start, first.getBeginTime());
        assertEquals(start.plus(period), first.getEndTime());
        var second = series.getBar(1);
        assertEquals(start.plus(period), second.getBeginTime());
        assertEquals(start.plus(period.multipliedBy(2)), second.getEndTime());
        assertEquals(numOf(110), second.getClosePrice());
        assertEquals(numOf(2), second.getVolume());
    }

    @Test
    public void ingestTradeCapturesSideAndLiquidity() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestTradeCapturesSideAndLiquiditySeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory(true))
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:30Z");
        var alignedStart = Instant.parse("2024-01-01T00:00:00Z");

        series.tradeBarBuilder().timePeriod(period);

        series.ingestTrade(start, 1, 100, RealtimeBar.Side.BUY, RealtimeBar.Liquidity.MAKER);
        series.ingestTrade(start.plusSeconds(10), 2, 110, RealtimeBar.Side.SELL, RealtimeBar.Liquidity.TAKER);

        assertEquals(1, series.getBarCount());
        var bar = series.getLastBar();
        assertTrue(bar instanceof RealtimeBar);
        var realtimeBar = (RealtimeBar) bar;
        assertEquals(alignedStart, realtimeBar.getBeginTime());
        assertEquals(alignedStart.plus(period), realtimeBar.getEndTime());
        assertTrue(realtimeBar.hasSideData());
        assertTrue(realtimeBar.hasLiquidityData());
        assertEquals(numOf(1), realtimeBar.getBuyVolume());
        assertEquals(numOf(2), realtimeBar.getSellVolume());
        assertEquals(numOf(100), realtimeBar.getBuyAmount());
        assertEquals(numOf(220), realtimeBar.getSellAmount());
        assertEquals(1, realtimeBar.getBuyTrades());
        assertEquals(1, realtimeBar.getSellTrades());
        assertEquals(numOf(1), realtimeBar.getMakerVolume());
        assertEquals(numOf(2), realtimeBar.getTakerVolume());
        assertEquals(numOf(100), realtimeBar.getMakerAmount());
        assertEquals(numOf(220), realtimeBar.getTakerAmount());
        assertEquals(1, realtimeBar.getMakerTrades());
        assertEquals(1, realtimeBar.getTakerTrades());
    }

    @Test
    public void ingestTradeSupportsOptionalSideAndLiquidity() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestTradeSupportsOptionalSideAndLiquiditySeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory(true))
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        series.tradeBarBuilder().timePeriod(period);

        series.ingestTrade(start, 1, 100, null, RealtimeBar.Liquidity.MAKER);
        series.ingestTrade(start.plusSeconds(10), 2, 110, RealtimeBar.Side.BUY, null);

        var bar = (RealtimeBar) series.getLastBar();
        assertTrue(bar.hasSideData());
        assertTrue(bar.hasLiquidityData());
        assertEquals(numOf(2), bar.getBuyVolume());
        assertEquals(numOf(0), bar.getSellVolume());
        assertEquals(numOf(220), bar.getBuyAmount());
        assertEquals(numOf(0), bar.getSellAmount());
        assertEquals(1, bar.getBuyTrades());
        assertEquals(0, bar.getSellTrades());
        assertEquals(numOf(1), bar.getMakerVolume());
        assertEquals(numOf(0), bar.getTakerVolume());
        assertEquals(numOf(100), bar.getMakerAmount());
        assertEquals(numOf(0), bar.getTakerAmount());
        assertEquals(1, bar.getMakerTrades());
        assertEquals(0, bar.getTakerTrades());
    }

    @Test
    public void ingestTradeResetsSideAndLiquidityAcrossBars() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestTradeResetsSideAndLiquidityAcrossBarsSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory(true))
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        series.tradeBarBuilder().timePeriod(period);

        series.ingestTrade(start, 1, 100, RealtimeBar.Side.BUY, RealtimeBar.Liquidity.MAKER);
        series.ingestTrade(start.plusSeconds(70), 2, 110, null, null);

        assertEquals(2, series.getBarCount());
        var first = (RealtimeBar) series.getBar(0);
        assertTrue(first.hasSideData());
        assertTrue(first.hasLiquidityData());

        var second = (RealtimeBar) series.getBar(1);
        assertFalse(second.hasSideData());
        assertFalse(second.hasLiquidityData());
        assertEquals(numOf(0), second.getBuyVolume());
        assertEquals(numOf(0), second.getMakerVolume());
        assertEquals(numOf(2), second.getVolume());
        assertEquals(numOf(220), second.getAmount());
        assertEquals(1, second.getTrades());
    }

    @Test
    public void ingestTradeRequiresTimePeriod() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestTradeRequiresTimePeriodSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory())
                .build();
        var start = Instant.parse("2024-01-01T00:00:00Z");

        assertThrows(IllegalStateException.class, () -> series.ingestTrade(start, 1, 100));
    }

    @Test
    public void ingestTradeRejectsMismatchedNumFactoryWithSide() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestTradeRejectsMismatchedNumFactoryWithSideSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory(true))
                .build();
        var start = Instant.parse("2024-01-01T00:00:00Z");

        var foreignFactory = numFactory instanceof DoubleNumFactory ? DecimalNumFactory.getInstance()
                : DoubleNumFactory.getInstance();
        var foreignVolume = foreignFactory.numOf(1);
        var foreignPrice = foreignFactory.numOf(100);

        assertThrows(IllegalArgumentException.class, () -> series.ingestTrade(start, foreignVolume, foreignPrice,
                RealtimeBar.Side.BUY, RealtimeBar.Liquidity.MAKER));
    }

    @Test
    public void ingestTradeRejectsNullArgumentsWithSide() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestTradeRejectsNullArgumentsWithSideSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory(true))
                .build();
        var start = Instant.parse("2024-01-01T00:00:00Z");

        assertThrows(NullPointerException.class,
                () -> series.ingestTrade(null, 1, 100, RealtimeBar.Side.BUY, RealtimeBar.Liquidity.MAKER));
        assertThrows(NullPointerException.class,
                () -> series.ingestTrade(start, (Number) null, 100, RealtimeBar.Side.BUY, null));
        assertThrows(NullPointerException.class,
                () -> series.ingestTrade(start, 1, (Number) null, null, RealtimeBar.Liquidity.MAKER));
    }

    @Test
    public void ingestTradeRejectsOutOfOrderTimestamp() {
        var series = new ConcurrentBarSeriesBuilder().withName("ingestTradeRejectsOutOfOrderTimestampSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory(true))
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:01:30Z");

        series.tradeBarBuilder().timePeriod(period);

        series.ingestTrade(start, 1, 100);

        assertThrows(IllegalArgumentException.class, () -> series.ingestTrade(start.minusSeconds(120), 1, 100));
    }

    // ==================== Serialization Tests ====================

    @Test
    public void serializeAndDeserializeReinitializesLocksAndBuilders() throws Exception {
        var series = new ConcurrentBarSeriesBuilder()
                .withName("serializeAndDeserializeReinitializesLocksAndBuildersSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory(true))
                .build();
        var period = Duration.ofMinutes(1);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        series.tradeBarBuilder().timePeriod(period);
        series.ingestTrade(start, 1, 100);

        ConcurrentBarSeries restored = serializeRoundTrip(series);

        assertNotSame(series, restored);
        assertEquals(series.getBarCount(), restored.getBarCount());
        assertEquals(series.getEndIndex(), restored.getEndIndex());

        restored.tradeBarBuilder().timePeriod(period);
        restored.ingestTrade(start.plusSeconds(60), 1, 110);

        assertEquals(series.getBarCount() + 1, restored.getBarCount());
    }

    @Test
    public void serializeAndDeserializeReattachesRetainedMutationTracking() throws Exception {
        var series = new ConcurrentBarSeriesBuilder()
                .withName("serializeAndDeserializeReattachesRetainedMutationTrackingSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        ConcurrentBarSeries restored = serializeRoundTrip(series);
        long initialRevision = restored.getBarHistoryRevision();
        restored.getBar(0).addPrice(numOf(999));

        assertEquals(initialRevision + 1, restored.getBarHistoryRevision());
    }

    @Test
    public void serializeAndDeserializePreservesMaxBarCount() throws Exception {
        var series = new ConcurrentBarSeriesBuilder().withName("serializeAndDeserializePreservesMaxBarCountSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withMaxBarCount(10)
                .withBars(new ArrayList<>(testBars))
                .build();

        ConcurrentBarSeries restored = serializeRoundTrip(series);

        assertEquals(series.getMaximumBarCount(), restored.getMaximumBarCount());
        assertEquals(10, restored.getMaximumBarCount());
    }

    @Test
    public void serializeAndDeserializeEmptySeries() throws Exception {
        var series = new ConcurrentBarSeriesBuilder().withName("serializeAndDeserializeEmptySeriesSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        ConcurrentBarSeries restored = serializeRoundTrip(series);

        assertEquals(0, restored.getBarCount());
        assertEquals(-1, restored.getBeginIndex());
        assertEquals(-1, restored.getEndIndex());
        assertTrue(restored.isEmpty());
    }

    @Test
    public void serializeAndDeserializeRollingSeriesRestoresTransientLogger() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("serializeAndDeserializeRollingSeriesRestoresTransientLoggerSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withMaxBarCount(2)
                .withBars(new ArrayList<>(testBars))
                .build();
        assertEquals(3, series.getRemovedBarsCount());

        ConcurrentBarSeries restored = serializeRoundTrip(series);

        assertEquals(3, restored.getRemovedBarsCount());
        // Index 1 precedes the removed-bars window, forcing getBar(int) through
        // the trace-logging branch that dereferenced a null transient logger
        // before readObject reinitialized it.
        assertEquals(restored.getBar(3).getEndTime(), restored.getBar(1).getEndTime());
    }

    @Test
    public void deserializationRejectsMissingClassData() {
        InvalidObjectException failure = assertThrows(InvalidObjectException.class, () -> {
            final byte[] payload;
            try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(new LegacyConcurrentBarSeriesSubclass());
                payload = bytes.toByteArray();
            }
            try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(payload)) {
                @Override
                protected ObjectStreamClass readClassDescriptor() throws IOException, ClassNotFoundException {
                    ObjectStreamClass descriptor = super.readClassDescriptor();
                    if (descriptor.getName().equals(LegacyConcurrentBarSeriesSubclass.class.getName())) {
                        return ObjectStreamClass.lookup(ConcurrentBarSeriesSubclass.class);
                    }
                    return descriptor;
                }
            }) {
                in.readObject();
            }
        });
        assertEquals("ConcurrentBarSeries class data is required", failure.getMessage());
    }

    private static final class LegacyConcurrentBarSeriesSubclass implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    private static final class ConcurrentBarSeriesSubclass extends ConcurrentBarSeries {
        @Serial
        private static final long serialVersionUID = 1L;

        private ConcurrentBarSeriesSubclass() {
            super("test", Collections.emptyList());
        }
    }

    // ==================== getFirstBar() and getLastBar() Tests
    // ====================

    @Test
    public void testGetFirstBar() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testGetFirstBarSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        Bar firstBar = series.getFirstBar();
        assertNotNull(firstBar);
        assertEquals(testBars.get(0), firstBar);
        assertEquals(series.getBar(series.getBeginIndex()), firstBar);
    }

    @Test
    public void testGetLastBar() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testGetLastBarSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        Bar lastBar = series.getLastBar();
        assertNotNull(lastBar);
        assertEquals(testBars.get(testBars.size() - 1), lastBar);
        assertEquals(series.getBar(series.getEndIndex()), lastBar);
    }

    @Test
    public void testGetFirstBarWithEmptySeries() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testGetFirstBarWithEmptySeriesSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        assertThrows(IndexOutOfBoundsException.class, () -> series.getFirstBar());
    }

    @Test
    public void testGetLastBarWithEmptySeries() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testGetLastBarWithEmptySeriesSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        assertThrows(IndexOutOfBoundsException.class, () -> series.getLastBar());
    }

    @Test
    public void testGetFirstBarConcurrentAccess() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testGetFirstBarConcurrentAccessSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        final int readerCount = 10;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(readerCount);
        final AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < readerCount; i++) {
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < 50; j++) {
                        Bar firstBar = series.getFirstBar();
                        assertNotNull(firstBar);
                        assertEquals(testBars.get(0), firstBar);
                    }
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("Read operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All getFirstBar() operations should complete");
        assertEquals(readerCount, successCount.get());
    }

    // ==================== getSeriesPeriodDescription() Tests ====================

    @Test
    public void testGetSeriesPeriodDescription() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testGetSeriesPeriodDescriptionSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        String description = series.getSeriesPeriodDescription();
        assertNotNull(description);
        assertFalse(description.isEmpty());
    }

    @Test
    public void testGetSeriesPeriodDescriptionWithEmptySeries() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testGetSeriesPeriodDescriptionWithEmptySeriesSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        String description = series.getSeriesPeriodDescription();
        assertNotNull(description);
    }

    @Test
    public void testGetSeriesPeriodDescriptionInSystemTimeZone() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testGetSeriesPeriodDescriptionInSystemTimeZoneSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        String description = series.getSeriesPeriodDescriptionInSystemTimeZone();
        assertNotNull(description);
        assertFalse(description.isEmpty());
    }

    @Test
    public void testGetSeriesPeriodDescriptionInSystemTimeZoneWithEmptySeries() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testGetSeriesPeriodDescriptionInSystemTimeZoneWithEmptySeriesSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        String description = series.getSeriesPeriodDescriptionInSystemTimeZone();
        assertNotNull(description);
    }

    @Test
    public void testGetSeriesPeriodDescriptionConcurrentAccess() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testGetSeriesPeriodDescriptionConcurrentAccessSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        final int readerCount = 10;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(readerCount);
        final AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < readerCount; i++) {
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < 50; j++) {
                        String desc1 = series.getSeriesPeriodDescription();
                        String desc2 = series.getSeriesPeriodDescriptionInSystemTimeZone();
                        assertNotNull(desc1);
                        assertNotNull(desc2);
                    }
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("Read operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All period description operations should complete");
        assertEquals(readerCount, successCount.get());
    }

    // ==================== addPrice() Tests ====================

    @Test
    public void testAddPrice() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testAddPriceSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        Instant now = Instant.now();
        series.barBuilder().endTime(now).closePrice(numOf(100)).add();

        series.addPrice(numOf(105));
        Bar lastBar = series.getLastBar();
        assertEquals(numOf(105), lastBar.getClosePrice());
    }

    @Test
    public void testAddPriceWithEmptySeries() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testAddPriceWithEmptySeriesSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        assertThrows(IndexOutOfBoundsException.class, () -> series.addPrice(numOf(100)));
    }

    @Test
    public void testAddPriceConcurrentAccess() throws Exception {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testAddPriceConcurrentAccessSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        Instant now = Instant.now();
        series.barBuilder().endTime(now).closePrice(numOf(100)).add();

        final int writerCount = 5;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(writerCount);
        final AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < writerCount; i++) {
            final int priceOffset = i;
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < 10; j++) {
                        series.addPrice(numOf(100 + priceOffset + j));
                        Thread.sleep(1);
                    }
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("Write operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All addPrice() operations should complete");
        assertEquals(writerCount, successCount.get());
    }

    // ==================== addBar() with replace flag Tests ====================

    @Test
    public void testAddBarWithReplace() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testAddBarWithReplaceSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        Instant now = Instant.parse("2024-01-01T00:00:00Z");
        Bar firstBar = new TimeBarBuilder(numFactory).timePeriod(Duration.ofMinutes(1))
                .endTime(now)
                .closePrice(numOf(100))
                .build();

        series.addBar(firstBar, false);
        assertEquals(1, series.getBarCount());
        assertEquals(numOf(100), series.getBar(0).getClosePrice());

        Bar replacementBar = new TimeBarBuilder(numFactory).timePeriod(Duration.ofMinutes(1))
                .endTime(now)
                .closePrice(numOf(200))
                .build();

        series.addBar(replacementBar, true);
        assertEquals(1, series.getBarCount());
        assertEquals(numOf(200), series.getBar(0).getClosePrice());
    }

    @Test
    public void testAddBarWithoutReplace() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testAddBarWithoutReplaceSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        Instant now = Instant.parse("2024-01-01T00:00:00Z");
        Bar firstBar = new TimeBarBuilder(numFactory).timePeriod(Duration.ofMinutes(1))
                .endTime(now)
                .closePrice(numOf(100))
                .build();

        series.addBar(firstBar, false);
        assertEquals(1, series.getBarCount());

        Bar secondBar = new TimeBarBuilder(numFactory).timePeriod(Duration.ofMinutes(1))
                .endTime(now.plus(Duration.ofMinutes(1)))
                .closePrice(numOf(200))
                .build();

        series.addBar(secondBar, false);
        assertEquals(2, series.getBarCount());
        assertEquals(numOf(100), series.getBar(0).getClosePrice());
        assertEquals(numOf(200), series.getBar(1).getClosePrice());
    }

    // ==================== StreamingBarIngestResult Validation Tests
    // ====================

    @Test
    public void testStreamingBarIngestResultRejectsNegativeIndex() {
        assertThrows(IllegalArgumentException.class, () -> {
            new ConcurrentBarSeries.StreamingBarIngestResult(ConcurrentBarSeries.StreamingBarIngestAction.APPENDED, -1);
        });
    }

    @Test
    public void testStreamingBarIngestResultRejectsNullAction() {
        assertThrows(NullPointerException.class, () -> {
            new ConcurrentBarSeries.StreamingBarIngestResult(null, 0);
        });
    }

    @Test
    public void testStreamingBarIngestResultAcceptsZeroIndex() {
        var result = new ConcurrentBarSeries.StreamingBarIngestResult(
                ConcurrentBarSeries.StreamingBarIngestAction.APPENDED, 0);
        assertEquals(0, result.index());
        assertEquals(ConcurrentBarSeries.StreamingBarIngestAction.APPENDED, result.action());
    }

    // ==================== ingestStreamingBars() Edge Cases ====================

    @Test
    public void testIngestStreamingBarsWithNullCollection() {
        var series = new ConcurrentBarSeriesBuilder().withName("testIngestStreamingBarsWithNullCollectionSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        List<ConcurrentBarSeries.StreamingBarIngestResult> results = series.ingestStreamingBars(null);
        assertTrue(results.isEmpty());
    }

    @Test
    public void testIngestStreamingBarsWithEmptyCollection() {
        var series = new ConcurrentBarSeriesBuilder().withName("testIngestStreamingBarsWithEmptyCollectionSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        List<ConcurrentBarSeries.StreamingBarIngestResult> results = series
                .ingestStreamingBars(Collections.emptyList());
        assertTrue(results.isEmpty());
    }

    @Test
    public void testIngestStreamingBarsFiltersNullBars() {
        var series = new ConcurrentBarSeriesBuilder().withName("testIngestStreamingBarsFiltersNullBarsSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();
        var period = Duration.ofSeconds(60);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        var barsWithNulls = new ArrayList<Bar>();
        barsWithNulls.add(null);
        barsWithNulls.add(streamingBar(period, start, 100, 110, 90, 105, 5));
        barsWithNulls.add(null);
        barsWithNulls.add(streamingBar(period, start.plus(period), 105, 115, 95, 110, 6));

        var results = series.ingestStreamingBars(barsWithNulls);

        assertEquals(2, series.getBarCount());
        assertEquals(2, results.size());
    }

    // ==================== getSubSeries() Edge Cases ====================

    @Test
    public void testGetSubSeriesWithEmptySeries() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("testGetSubSeriesWithEmptySeriesSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        BarSeries subSeries = series.getSubSeries(0, 1);
        assertTrue(subSeries instanceof ConcurrentBarSeries);
        assertEquals(0, subSeries.getBarCount());
        assertEquals(-1, subSeries.getBeginIndex());
        assertEquals(-1, subSeries.getEndIndex());
    }

    @Test
    public void testGetSubSeriesWithStartIndexEqualsEndIndex() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testGetSubSeriesWithStartIndexEqualsEndIndexSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        assertThrows(IllegalArgumentException.class, () -> series.getSubSeries(2, 2));
    }

    @Test
    public void testGetSubSeriesWithStartIndexGreaterThanEndIndex() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testGetSubSeriesWithStartIndexGreaterThanEndIndexSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        assertThrows(IllegalArgumentException.class, () -> series.getSubSeries(3, 2));
    }

    @Test
    public void testGetSubSeriesWithNegativeStartIndex() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder()
                .withName("testGetSubSeriesWithNegativeStartIndexSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        assertThrows(IllegalArgumentException.class, () -> series.getSubSeries(-1, 3));
    }

    @Test
    public void testGetSubSeriesInheritsConstrainedBehavior() {
        var bars = new ArrayList<>(testBars.subList(0, 2));
        var series = new ConcurrentBarSeriesBuilder().withName("testGetSubSeriesInheritsConstrainedBehaviorSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(bars)
                .build();

        BarSeries subSeries = series.getSubSeries(0, 2);
        assertThrows(IllegalStateException.class, () -> subSeries.setMaximumBarCount(10));
    }

    @Test
    public void testGetSubSeriesInheritsMaxBarCountConfiguration() {
        var bars = new ArrayList<>(testBars.subList(0, 2));
        var series = new ConcurrentBarSeriesBuilder().withName("testGetSubSeriesInheritsMaxBarCountConfigurationSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(bars)
                .withMaxBarCount(10)
                .build();

        BarSeries subSeries = series.getSubSeries(0, 2);
        subSeries.setMaximumBarCount(5);
        assertEquals(5, subSeries.getMaximumBarCount());
    }

    // ==================== tradeBarBuilder() Lazy Initialization Tests
    // ====================

    @Test
    public void testTradeBarBuilderLazyInitialization() {
        var series = new ConcurrentBarSeriesBuilder().withName("testTradeBarBuilderLazyInitializationSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory())
                .build();
        Duration period = Duration.ofSeconds(60);
        Instant start = Instant.parse("2024-01-01T00:00:30Z");

        BarBuilder builder1 = series.tradeBarBuilder();
        assertNotNull(builder1);
        BarBuilder builder2 = series.tradeBarBuilder();

        assertNotSame(builder1, builder2);
        builder1.timePeriod(period);
        builder2.addTrade(start, numOf(1), numOf(100));
        assertEquals(1, series.getBarCount());
    }

    @Test
    public void testTradeBarBuilderConcurrentInitialization() throws Exception {
        var series = new ConcurrentBarSeriesBuilder().withName("testTradeBarBuilderConcurrentInitializationSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        final int threadCount = 10;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(threadCount);
        final List<BarBuilder> builders = Collections.synchronizedList(new ArrayList<>());

        for (int i = 0; i < threadCount; i++) {
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    BarBuilder builder = series.tradeBarBuilder();
                    builders.add(builder);
                } catch (Exception e) {
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("Write operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All tradeBarBuilder() calls should complete");
        assertEquals(threadCount, builders.size());

        for (BarBuilder builder : builders) {
            assertNotNull(builder);
        }
    }

    // ==================== withReadLock() and withWriteLock() Null Handling
    // ====================

    @Test
    public void testWithReadLockRejectsNullRunnable() {
        var series = new ConcurrentBarSeriesBuilder().withName("testWithReadLockRejectsNullRunnableSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        assertThrows(NullPointerException.class, () -> series.withReadLock((Runnable) null));
    }

    @Test
    public void testWithReadLockRejectsNullSupplier() {
        var series = new ConcurrentBarSeriesBuilder().withName("testWithReadLockRejectsNullSupplierSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        Supplier<Integer> nullSupplier = null;
        assertThrows(NullPointerException.class, () -> series.withReadLock(nullSupplier));
    }

    @Test
    public void testWithWriteLockRejectsNullRunnable() {
        var series = new ConcurrentBarSeriesBuilder().withName("testWithWriteLockRejectsNullRunnableSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        assertThrows(NullPointerException.class, () -> series.withWriteLock((Runnable) null));
    }

    @Test
    public void testWithWriteLockRejectsNullSupplier() {
        var series = new ConcurrentBarSeriesBuilder().withName("testWithWriteLockRejectsNullSupplierSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .build();

        Supplier<Integer> nullSupplier = null;
        assertThrows(NullPointerException.class, () -> series.withWriteLock(nullSupplier));
    }

    // ==================== setMaximumBarCount() Concurrent Access
    // ====================

    @Test
    public void testSetMaximumBarCountConcurrentAccess() throws Exception {
        var series = new ConcurrentBarSeriesBuilder().withName("testSetMaximumBarCountConcurrentAccessSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .withMaxBarCount(1000)
                .build();

        final int writerCount = 5;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(writerCount);
        final AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < writerCount; i++) {
            final int maxCount = 100 + i;
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < 10; j++) {
                        series.setMaximumBarCount(maxCount + j);
                        int currentMax = series.getMaximumBarCount();
                        assertTrue(currentMax > 0, "Max bar count should be set");
                    }
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("Read operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All setMaximumBarCount() operations should complete");
        assertEquals(writerCount, successCount.get());
    }

    @Test
    public void testChangeSnapshotReportsDelegatedRevisionAndWindowState() {
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("changeSnapshot")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .withMaxBarCount(1000)
                .build();
        long initialRevision = series.getBarHistoryRevision();

        series.replaceBar(2, testBars.get(2));
        series.setMaximumBarCount(3);

        BarSeriesChangeSnapshot snapshot = series.getBarSeriesChangeSnapshot(initialRevision);
        assertEquals(initialRevision + 1, snapshot.revision());
        assertEquals(2, snapshot.earliestChangedIndex());
        assertEquals(1, snapshot.removedThroughIndex());
        assertEquals(3, snapshot.maximumBarCount());
        assertEquals(4, snapshot.endIndex());
    }

    @Test
    public void snapshotReadWaitsForTheWriterAndSeesItsCompletedState() throws Exception {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        ConcurrentBarSeries series = new ConcurrentBarSeries("waitingSnapshot", new ArrayList<>(testBars), 0, 4, false,
                numFactory, barBuilderFactory, lock);
        SMAIndicator cached = new SMAIndicator(new ClosePriceIndicator(series), 1);
        assertNumEquals(3.5, cached.getValue(2));
        long revision = series.getBarHistoryRevision();
        List<Future<BarSeriesChangeSnapshot>> snapshots = new ArrayList<>();
        Future<Num> cachedRead = series.withWriteLock(() -> {
            series.replaceBar(2, streamingBar(Duration.ofDays(1), testBars.get(2).getBeginTime(), 50, 50, 50, 50, 1));
            // the previous, the new and an unknown revision, requested in mid-write
            for (long sinceRevision : new long[] { revision, revision + 1, -1L }) {
                snapshots.add(executorService.submit(() -> series.getBarSeriesChangeSnapshot(sinceRevision)));
            }
            Future<Num> read = executorService.submit(() -> cached.getValue(2));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (lock.getQueueLength() < 4 && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            assertEquals(4, lock.getQueueLength(), "every reader must wait for the writer");
            series.addBar(streamingBar(Duration.ofDays(1), testBars.get(4).getEndTime(), 60, 60, 60, 60, 1));
            series.setMaximumBarCount(4);
            return read;
        });

        assertEquals(new BarSeriesChangeSnapshot(revision + 1, 2, 1, 4, 5), snapshots.get(0).get(10, TimeUnit.SECONDS));
        assertEquals(new BarSeriesChangeSnapshot(revision + 1, -1, 1, 4, 5),
                snapshots.get(1).get(10, TimeUnit.SECONDS));
        assertEquals(new BarSeriesChangeSnapshot(revision + 1, 0, 1, 4, 5), snapshots.get(2).get(10, TimeUnit.SECONDS));
        assertNumEquals(50, cachedRead.get(10, TimeUnit.SECONDS));
    }

    @Test
    public void concurrentSnapshotsDescribeOneCoherentState() throws Exception {
        final int steps = 300;
        final int capacity = 3;
        ConcurrentBarSeries series = new ConcurrentBarSeriesBuilder().withName("coherentSnapshots")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars.subList(0, capacity)))
                .withMaxBarCount(capacity)
                .build();
        SMAIndicator cached = new SMAIndicator(new ClosePriceIndicator(series), 1);
        final int readers = 3;
        CyclicBarrier start = new CyclicBarrier(readers + 1);
        AtomicInteger completedSteps = new AtomicInteger();
        List<Future<?>> reads = new ArrayList<>();
        for (int reader = 0; reader < readers; reader++) {
            reads.add(executorService.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                long revision = 0;
                while (revision < steps) {
                    final int completedBefore = completedSteps.get();
                    BarSeriesChangeSnapshot snapshot = series.getBarSeriesChangeSnapshot(revision);
                    assertTrue(snapshot.revision() >= Math.max(revision, completedBefore));
                    assertEquals(snapshot.revision() == revision, snapshot.earliestChangedIndex() == -1);
                    // one step appends one bar, evicts one and publishes one revision
                    assertEquals(capacity - 1 + snapshot.revision(), snapshot.endIndex());
                    assertEquals(snapshot.endIndex() - capacity, snapshot.removedThroughIndex());
                    revision = snapshot.revision();
                    // a correction that is complete before the read is visible in it
                    if (completedBefore > 0) {
                        series.withReadLock(() -> {
                            int endIndex = series.getEndIndex();
                            assertNumEquals(1000 + endIndex, cached.getValue(endIndex));
                        });
                    }
                }
                return null;
            }));
        }
        start.await(10, TimeUnit.SECONDS);
        Instant begin = series.getLastBar().getEndTime();
        for (int step = 1; step <= steps; step++) {
            final Instant barBegin = begin;
            final int index = capacity - 1 + step;
            series.withWriteLock(() -> {
                series.addBar(streamingBar(Duration.ofDays(1), barBegin, 1, 1, 1, 1, 1));
                series.replaceBar(index, streamingBar(Duration.ofDays(1), barBegin, 1000 + index, 1000 + index,
                        1000 + index, 1000 + index, 1));
            });
            completedSteps.set(step);
            begin = begin.plus(Duration.ofDays(1));
        }
        for (Future<?> read : reads) {
            read.get(30, TimeUnit.SECONDS);
        }
    }

    // ==================== barBuilder() Concurrent Access ====================

    @Test
    public void testBarBuilderConcurrentAccess() throws Exception {
        var series = new ConcurrentBarSeriesBuilder().withName("testBarBuilderConcurrentAccessSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .build();

        final int readerCount = 10;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(readerCount);
        final AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < readerCount; i++) {
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < 50; j++) {
                        BarBuilder builder = series.barBuilder();
                        assertNotNull(builder);
                    }
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("Read operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All barBuilder() operations should complete");
        assertEquals(readerCount, successCount.get());
    }

    // ==================== getRemovedBarsCount() Concurrent Access
    // ====================

    @Test
    public void testGetRemovedBarsCountConcurrentAccess() throws Exception {
        var series = new ConcurrentBarSeriesBuilder().withName("testGetRemovedBarsCountConcurrentAccessSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(barBuilderFactory)
                .withBars(new ArrayList<>(testBars))
                .withMaxBarCount(3)
                .build();

        // Add more bars to trigger removal
        Instant now = Instant.parse("2025-01-01T00:00:00Z");
        for (int i = 0; i < 5; i++) {
            series.barBuilder().endTime(now.plus(Duration.ofDays(i))).closePrice(numOf(i)).add();
        }

        final int readerCount = 10;
        final CountDownLatch startLatch = new CountDownLatch(1);
        final CountDownLatch endLatch = new CountDownLatch(readerCount);
        final AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < readerCount; i++) {
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < 50; j++) {
                        int removedCount = series.getRemovedBarsCount();
                        assertTrue(removedCount >= 0, "Removed count should be non-negative");
                    }
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    LogManager.getLogger(ConcurrentBarSeriesTest.class)
                            .warn("Read operation failed: {}", e.getMessage());
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertTrue(endLatch.await(10, TimeUnit.SECONDS), "All getRemovedBarsCount() operations should complete");
        assertEquals(readerCount, successCount.get());
    }

    // ==================== Trade Ingestion Gap Handling Tests ====================

    @Test
    public void testIngestTradeOmitsGaps() {
        var series = new ConcurrentBarSeriesBuilder().withName("testIngestTradeOmitsGapsSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory())
                .build();
        var period = Duration.ofMinutes(1);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        series.tradeBarBuilder().timePeriod(period);

        // First trade at 00:00:30
        series.ingestTrade(start.plusSeconds(30), 1, 100);
        assertEquals(1, series.getBarCount());

        // Second trade at 00:02:30 (skips 00:01:00 bar)
        series.ingestTrade(start.plusSeconds(150), 2, 110);
        assertEquals(2, series.getBarCount());

        // Verify no empty bar was inserted
        Bar firstBar = series.getBar(0);
        assertEquals(start, firstBar.getBeginTime());
        assertEquals(start.plus(period), firstBar.getEndTime());

        Bar secondBar = series.getBar(1);
        assertEquals(start.plus(period.multipliedBy(2)), secondBar.getBeginTime());
        assertEquals(start.plus(period.multipliedBy(3)), secondBar.getEndTime());
    }

    @Test
    public void testIngestTradeHandlesLargeGaps() {
        var series = new ConcurrentBarSeriesBuilder().withName("testIngestTradeHandlesLargeGapsSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new TimeBarBuilderFactory())
                .build();
        var period = Duration.ofMinutes(1);
        var start = Instant.parse("2024-01-01T00:00:00Z");

        series.tradeBarBuilder().timePeriod(period);

        // First trade at 00:00:30
        series.ingestTrade(start.plusSeconds(30), 1, 100);
        assertEquals(1, series.getBarCount());

        // Second trade at 00:10:30 (skips 9 bars)
        series.ingestTrade(start.plusSeconds(630), 2, 110);
        assertEquals(2, series.getBarCount());

        // Verify only 2 bars exist, no empty bars inserted
        assertEquals(2, series.getBarCount());
        Bar secondBar = series.getBar(1);
        assertEquals(start.plus(period.multipliedBy(10)), secondBar.getBeginTime());
    }

    // ==================== Legacy Tests (from original implementation)
    // ====================

    @Test
    public void getBarDataProvidesSnapshot() {
        var series = new ConcurrentBarSeriesBuilder().withName("getBarDataProvidesSnapshotSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new MockBarBuilderFactory())
                .build();
        var now = Instant.now();
        series.barBuilder().endTime(now).closePrice(1).add();
        series.barBuilder().endTime(now.plus(Duration.ofMinutes(1))).closePrice(2).add();

        List<Bar> snapshot = series.getBarData();
        assertEquals(2, snapshot.size());
        assertNotSame(snapshot, series.getBarData());
        series.barBuilder().endTime(now.plus(Duration.ofMinutes(2))).closePrice(3).add();
        assertEquals(2, snapshot.size(), "snapshot must remain unchanged after concurrent mutation");
        try {
            snapshot.add(snapshot.get(0));
            fail("snapshot list must be immutable");
        } catch (UnsupportedOperationException expected) {
            // expected path
        }
    }

    @Test
    public void getSubSeriesReturnsConcurrentBarSeries() {
        var series = new ConcurrentBarSeriesBuilder().withName("getSubSeriesReturnsConcurrentBarSeriesSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new MockBarBuilderFactory())
                .build();
        var now = Instant.now();
        for (int i = 0; i < 5; i++) {
            series.barBuilder().endTime(now.plus(Duration.ofMinutes(i))).closePrice(i + 1).add();
        }

        ConcurrentBarSeries subSeries = series.getSubSeries(1, 4);
        assertEquals(3, subSeries.getBarCount());
        assertEquals(series.getBar(1).getEndTime(), subSeries.getFirstBar().getEndTime());

        subSeries.barBuilder()
                .timePeriod(Duration.ofMinutes(1))
                .endTime(now.plus(Duration.ofMinutes(10)))
                .closePrice(42)
                .add();
        assertEquals(4, subSeries.getBarCount());
        assertEquals(5, series.getBarCount());
    }

    @Test
    public void supportsConcurrentReadsAndWrites() throws Exception {
        var series = new ConcurrentBarSeriesBuilder().withName("supportsConcurrentReadsAndWritesSeries")
                .withNumFactory(numFactory)
                .withBarBuilderFactory(new MockBarBuilderFactory())
                .build();

        final int barsToProduce = 128;
        final var startSignal = new CountDownLatch(1);
        final var writerRunning = new AtomicBoolean(true);

        Future<?> writer = executorService.submit(() -> {
            try {
                startSignal.await();
                var now = Instant.now();
                for (int i = 0; i < barsToProduce; i++) {
                    series.barBuilder()
                            .timePeriod(Duration.ofSeconds(1))
                            .endTime(now.plusSeconds(i + 1))
                            .closePrice(i + 1)
                            .add();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                writerRunning.set(false);
            }
        });

        Future<?> reader = executorService.submit(() -> {
            try {
                startSignal.await();
                while (writerRunning.get() || series.getBarCount() < barsToProduce) {
                    int count = series.getBarCount();
                    if (count > 0) {
                        Bar last = series.getBar(series.getEndIndex());
                        assertNotNull(last);
                        List<Bar> snapshot = series.getBarData();
                        if (!snapshot.isEmpty()) {
                            snapshot.get(snapshot.size() - 1);
                        }
                    }
                    TimeUnit.MILLISECONDS.sleep(2);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });

        startSignal.countDown();
        writer.get(30, TimeUnit.SECONDS);
        reader.get(30, TimeUnit.SECONDS);

        assertEquals(barsToProduce, series.getBarCount());
        assertEquals(series.getBarCount() - 1, series.getEndIndex());
    }

    private static ConcurrentBarSeries serializeRoundTrip(final ConcurrentBarSeries series) throws Exception {
        final byte[] payload;
        try (final var outputStream = new ByteArrayOutputStream()) {
            try (final var objectOutputStream = new ObjectOutputStream(outputStream)) {
                objectOutputStream.writeObject(series);
                payload = outputStream.toByteArray();
            }
        }
        try (final var inputStream = new ByteArrayInputStream(payload)) {
            try (final var objectInputStream = new ObjectInputStream(inputStream)) {
                return (ConcurrentBarSeries) objectInputStream.readObject();
            }
        }
    }

    private Bar streamingBar(final Duration period, final Instant start, final double open, final double high,
            final double low, final double close, final double volume) {
        return new TimeBarBuilder(numFactory).timePeriod(period)
                .beginTime(start)
                .endTime(start.plus(period))
                .openPrice(open)
                .highPrice(high)
                .lowPrice(low)
                .closePrice(close)
                .volume(volume)
                .build();
    }

    private Bar replacementBarObservingWriteLock(final Bar sourceBar, final RecordingReadWriteLock lock) {
        Bar replacementBar = new TimeBarBuilder(numFactory).timePeriod(sourceBar.getTimePeriod())
                .endTime(sourceBar.getEndTime())
                .openPrice(numOf(100))
                .highPrice(numOf(101))
                .lowPrice(numOf(99))
                .closePrice(numOf(100))
                .volume(numOf(10))
                .amount(numOf(1000))
                .trades(1)
                .build();
        return new WriteLockObservingBar(replacementBar, lock);
    }

    private enum RetainedMutationEvent {
        WRITE_LOCK_ATTEMPT, MUTATION_COMPLETE, PRICE_APPLIED
    }

    private static final class MutationEventReadWriteLock implements ReadWriteLock {

        private final ReentrantReadWriteLock delegate = new ReentrantReadWriteLock();
        private final BlockingQueue<RetainedMutationEvent> events;
        private final AtomicReference<Thread> mutationThread;
        private final Lock writeLock = new Lock() {

            @Override
            public void lock() {
                recordMutationWriteLockAttempt();
                delegate.writeLock().lock();
            }

            @Override
            public void lockInterruptibly() throws InterruptedException {
                recordMutationWriteLockAttempt();
                delegate.writeLock().lockInterruptibly();
            }

            @Override
            public boolean tryLock() {
                recordMutationWriteLockAttempt();
                return delegate.writeLock().tryLock();
            }

            @Override
            public boolean tryLock(final long time, final TimeUnit unit) throws InterruptedException {
                recordMutationWriteLockAttempt();
                return delegate.writeLock().tryLock(time, unit);
            }

            @Override
            public void unlock() {
                delegate.writeLock().unlock();
            }

            @Override
            public Condition newCondition() {
                return delegate.writeLock().newCondition();
            }
        };

        private MutationEventReadWriteLock(final BlockingQueue<RetainedMutationEvent> events,
                final AtomicReference<Thread> mutationThread) {
            this.events = events;
            this.mutationThread = mutationThread;
        }

        @Override
        public Lock readLock() {
            return delegate.readLock();
        }

        @Override
        public Lock writeLock() {
            return writeLock;
        }

        private boolean hasQueuedThreads() {
            return delegate.hasQueuedThreads();
        }

        private void recordMutationWriteLockAttempt() {
            if (Thread.currentThread() == mutationThread.get()) {
                events.add(RetainedMutationEvent.WRITE_LOCK_ATTEMPT);
            }
        }
    }

    private static final class RetainedMutationEventBar extends BaseBar {

        private static final long serialVersionUID = 2567835443283232270L;

        private final BlockingQueue<RetainedMutationEvent> events;
        private final AtomicReference<Thread> mutationThread;

        private RetainedMutationEventBar(final Bar source, final BlockingQueue<RetainedMutationEvent> events,
                final AtomicReference<Thread> mutationThread) {
            super(source.getTimePeriod(), source.getBeginTime(), source.getEndTime(), source.getOpenPrice(),
                    source.getHighPrice(), source.getLowPrice(), source.getClosePrice(), source.getVolume(),
                    source.getAmount(), source.getTrades());
            this.events = events;
            this.mutationThread = mutationThread;
        }

        @Override
        public void addPrice(final Num price) {
            mutationThread.set(Thread.currentThread());
            super.addPrice(price);
            events.add(RetainedMutationEvent.MUTATION_COMPLETE);
        }
    }

    private static final class RecordingReadWriteLock implements ReadWriteLock {

        private final ReentrantReadWriteLock delegate = new ReentrantReadWriteLock();
        private final AtomicBoolean writeLockHeldDuringReplacement = new AtomicBoolean();

        @Override
        public Lock readLock() {
            return delegate.readLock();
        }

        @Override
        public Lock writeLock() {
            return delegate.writeLock();
        }

        private void recordReplacementValidation() {
            writeLockHeldDuringReplacement.set(delegate.isWriteLockedByCurrentThread());
        }

        private boolean wasWriteLockHeldDuringReplacement() {
            return writeLockHeldDuringReplacement.get();
        }
    }

    private static final class WriteLockObservingBar extends BaseBar {

        private static final long serialVersionUID = 750820333207416582L;

        private final RecordingReadWriteLock lock;

        private WriteLockObservingBar(final Bar source, final RecordingReadWriteLock lock) {
            super(source.getTimePeriod(), source.getBeginTime(), source.getEndTime(), source.getOpenPrice(),
                    source.getHighPrice(), source.getLowPrice(), source.getClosePrice(), source.getVolume(),
                    source.getAmount(), source.getTrades());
            this.lock = lock;
        }

        @Override
        public Num getClosePrice() {
            lock.recordReplacementValidation();
            return super.getClosePrice();
        }
    }

    private enum CompanionMutation {
        PRICE, TRADE
    }

    private static final class CompanionMutatingTradeBar extends BaseBar {

        private static final long serialVersionUID = 6157293408821547093L;

        private final Bar companionBar;

        private CompanionMutatingTradeBar(final Bar source, final Bar companionBar) {
            super(source.getTimePeriod(), source.getBeginTime().plus(Duration.ofDays(7)),
                    source.getEndTime().plus(Duration.ofDays(7)), source.getOpenPrice(), source.getHighPrice(),
                    source.getLowPrice(), source.getClosePrice(), source.getVolume(), source.getAmount(),
                    source.getTrades());
            this.companionBar = Objects.requireNonNull(companionBar, "companionBar");
        }

        @Override
        public void addTrade(final Num tradeVolume, final Num tradePrice) {
            companionBar.addPrice(tradePrice);
            super.addTrade(tradeVolume, tradePrice);
        }
    }

    private static final class CompanionForwardingBar extends BaseBar {

        private static final long serialVersionUID = -8504376430039869077L;

        private final Bar companionBar;
        private final CompanionMutation companionMutation;

        private CompanionForwardingBar(final Bar source, final Bar companionBar,
                final CompanionMutation companionMutation) {
            super(source.getTimePeriod(), source.getBeginTime().plus(Duration.ofDays(7)),
                    source.getEndTime().plus(Duration.ofDays(7)), source.getOpenPrice(), source.getHighPrice(),
                    source.getLowPrice(), source.getClosePrice(), source.getVolume(), source.getAmount(),
                    source.getTrades());
            this.companionBar = Objects.requireNonNull(companionBar, "companionBar");
            this.companionMutation = Objects.requireNonNull(companionMutation, "companionMutation");
        }

        @Override
        public void addTrade(final Num tradeVolume, final Num tradePrice) {
            if (companionMutation == CompanionMutation.TRADE) {
                companionBar.addTrade(tradeVolume, tradePrice);
            }
            super.addTrade(tradeVolume, tradePrice);
        }

        @Override
        public void addPrice(final Num price) {
            if (companionMutation == CompanionMutation.PRICE) {
                companionBar.addPrice(price);
            }
            super.addPrice(price);
        }
    }

    private static final class CoordinatedMutationLockPhases {

        private final CyclicBarrier originLocks = new CyclicBarrier(2);
        private final CyclicBarrier mutationCallbacks = new CyclicBarrier(2);
        private final AtomicInteger nonReentrantAcquisitions = new AtomicInteger();

        private int beforeWriteLock(final boolean reentrant) {
            if (reentrant) {
                return 0;
            }
            final int acquisition = nonReentrantAcquisitions.incrementAndGet();
            if (acquisition <= 2) {
                await(originLocks);
            } else if (acquisition <= 4) {
                await(mutationCallbacks);
            }
            return acquisition;
        }

        private static void await(final CyclicBarrier barrier) {
            try {
                barrier.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Mutation lock coordination was interrupted", e);
            } catch (Exception e) {
                throw new AssertionError("Mutation lock coordination did not complete", e);
            }
        }
    }

    private static final class CoordinatedMutationReadWriteLock implements ReadWriteLock {

        private final CoordinatedMutationLockPhases phases;
        private final ReentrantReadWriteLock delegate = new ReentrantReadWriteLock();
        private final Lock writeLock = new Lock() {

            @Override
            public void lock() {
                final int acquisition = phases.beforeWriteLock(delegate.isWriteLockedByCurrentThread());
                if (acquisition > 2 && acquisition <= 4) {
                    try {
                        if (!delegate.writeLock().tryLock(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("Mutation callback could not acquire the target series lock");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError("Mutation callback lock acquisition was interrupted", e);
                    }
                } else {
                    delegate.writeLock().lock();
                }
            }

            @Override
            public void lockInterruptibly() throws InterruptedException {
                delegate.writeLock().lockInterruptibly();
            }

            @Override
            public boolean tryLock() {
                return delegate.writeLock().tryLock();
            }

            @Override
            public boolean tryLock(final long time, final TimeUnit unit) throws InterruptedException {
                return delegate.writeLock().tryLock(time, unit);
            }

            @Override
            public void unlock() {
                delegate.writeLock().unlock();
            }

            @Override
            public Condition newCondition() {
                return delegate.writeLock().newCondition();
            }
        };

        private CoordinatedMutationReadWriteLock(final CoordinatedMutationLockPhases phases) {
            this.phases = phases;
        }

        @Override
        public Lock readLock() {
            return delegate.readLock();
        }

        @Override
        public Lock writeLock() {
            return writeLock;
        }
    }

    /**
     * Write lock that runs a hook once, right after its next acquisition, to change
     * the world while a mutation holds the lock.
     */
    private static final class HookedReadWriteLock implements ReadWriteLock {

        private final ReentrantReadWriteLock delegate = new ReentrantReadWriteLock();
        private final AtomicReference<Runnable> afterNextWriteLock = new AtomicReference<>();
        private final Lock writeLock = new Lock() {

            @Override
            public void lock() {
                delegate.writeLock().lock();
                final Runnable hook = afterNextWriteLock.getAndSet(null);
                if (hook != null) {
                    hook.run();
                }
            }

            @Override
            public void lockInterruptibly() throws InterruptedException {
                delegate.writeLock().lockInterruptibly();
            }

            @Override
            public boolean tryLock() {
                return delegate.writeLock().tryLock();
            }

            @Override
            public boolean tryLock(final long time, final TimeUnit unit) throws InterruptedException {
                return delegate.writeLock().tryLock(time, unit);
            }

            @Override
            public void unlock() {
                delegate.writeLock().unlock();
            }

            @Override
            public Condition newCondition() {
                return delegate.writeLock().newCondition();
            }
        };

        private void runAfterNextWriteLock(final Runnable hook) {
            afterNextWriteLock.set(hook);
        }

        private boolean isWriteLockedByCurrentThread() {
            return delegate.isWriteLockedByCurrentThread();
        }

        @Override
        public Lock readLock() {
            return delegate.readLock();
        }

        @Override
        public Lock writeLock() {
            return writeLock;
        }
    }

}
