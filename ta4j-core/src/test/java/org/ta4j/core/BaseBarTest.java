/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

class BaseBarTest {

    private final NumFactory numFactory = DoubleNumFactory.getInstance();
    private final Instant beginTime = Instant.parse("2014-06-25T00:00:00Z");
    private final Instant endTime = Instant.parse("2014-06-25T01:00:00Z");

    private static List<NumFactory> numFactories() {
        return List.of(DoubleNumFactory.getInstance(), DecimalNumFactory.getInstance());
    }

    @ParameterizedTest
    @MethodSource("numFactories")
    public void testSerializedValidBarRoundTrips(NumFactory numFactory) throws Exception {
        final BaseBar original = new BaseBar(Duration.ofHours(1), beginTime, endTime, numFactory.numOf(10),
                numFactory.numOf(20), numFactory.numOf(5), numFactory.numOf(15), numFactory.numOf(25),
                numFactory.numOf(30), 2);
        final BaseBar restored = (BaseBar) deserialize(serialize(original));
        assertEquals(original.getOpenPrice(), restored.getOpenPrice());
        assertEquals(original.getHighPrice(), restored.getHighPrice());
        assertEquals(original.getLowPrice(), restored.getLowPrice());
        assertEquals(original.getClosePrice(), restored.getClosePrice());
        assertEquals(original.getBeginTime(), restored.getBeginTime());
        assertEquals(original.getEndTime(), restored.getEndTime());
        assertEquals(original.getVolume(), restored.getVolume());
        assertEquals(original.getAmount(), restored.getAmount());
        assertEquals(original.getTrades(), restored.getTrades());
    }

    @Test
    public void testSerializedBarWithInconsistentTimePeriodIsRejected() throws Exception {
        final BaseBar bar = new BaseBar(Duration.ofSeconds(123456789L), endTime.minusSeconds(123456789L), endTime,
                numFactory.numOf(10), numFactory.numOf(20), numFactory.numOf(5), numFactory.numOf(15),
                numFactory.zero(), numFactory.zero(), 0);
        final byte[] serialized = serialize(bar);
        final int periodOffset = indexOfLong(serialized, 123456789L);
        assertTrue(periodOffset >= 0, "serialized stream must contain the period");
        writeLong(serialized, periodOffset, 123456788L);
        assertThrows(InvalidObjectException.class, () -> deserialize(serialized));
    }

    @Test
    public void testSerializedBarViolatingOhlcInvariantIsRejected() throws Exception {
        // Use a DoubleNum-backed bar so the serialized stream contains raw double
        // fields that can be patched deterministically.
        final DoubleNumFactory doubleFactory = DoubleNumFactory.getInstance();
        final BaseBar bar = new BaseBar(Duration.ofHours(1), beginTime, endTime, doubleFactory.numOf(10),
                doubleFactory.numOf(987654.321d), doubleFactory.numOf(5), doubleFactory.numOf(15), doubleFactory.zero(),
                doubleFactory.zero(), 0);
        final byte[] serialized = serialize(bar);
        final int highOffset = indexOfDouble(serialized, 987654.321d);
        assertTrue(highOffset >= 0, "serialized stream must contain the high price");
        writeDouble(serialized, highOffset, 1.0d);
        assertThrows(InvalidObjectException.class, () -> deserialize(serialized));
    }

    @Test
    public void testSerializedBarWithMixedNumericPricesIsRejected() throws Exception {
        final Num highPrice = numFactory.numOf(20);
        final BaseBar bar = new BaseBar(Duration.ofHours(1), beginTime, endTime, numFactory.numOf(10), highPrice,
                numFactory.numOf(5), numFactory.numOf(15), numFactory.zero(), numFactory.zero(), 0);
        final byte[] serialized;
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                ObjectOutputStream out = new ObjectOutputStream(bytes) {
                    {
                        enableReplaceObject(true);
                    }

                    @Override
                    protected Object replaceObject(Object value) {
                        return value == highPrice ? DecimalNumFactory.getInstance().numOf(20) : value;
                    }
                }) {
            out.writeObject(bar);
            out.flush();
            serialized = bytes.toByteArray();
        }
        final InvalidObjectException exception = assertThrows(InvalidObjectException.class,
                () -> deserialize(serialized));
        assertInstanceOf(ClassCastException.class, exception.getCause());
    }

    @Test
    public void testSerializedBarWithNegativeVolumeIsRejected() throws Exception {
        final DoubleNumFactory doubleFactory = DoubleNumFactory.getInstance();
        final BaseBar bar = new BaseBar(Duration.ofHours(1), beginTime, endTime, doubleFactory.numOf(10),
                doubleFactory.numOf(20), doubleFactory.numOf(5), doubleFactory.numOf(15),
                doubleFactory.numOf(123456.789d), doubleFactory.zero(), 0);
        final byte[] serialized = serialize(bar);
        final int volumeOffset = indexOfDouble(serialized, 123456.789d);
        assertTrue(volumeOffset >= 0, "serialized stream must contain volume");
        writeDouble(serialized, volumeOffset, -1.0d);
        assertThrows(InvalidObjectException.class, () -> deserialize(serialized));
    }

    @Test
    public void testSerializedBarWithNegativeAmountIsRejected() throws Exception {
        final BaseBar bar = new BaseBar(Duration.ofHours(1), beginTime, endTime, numFactory.numOf(10),
                numFactory.numOf(20), numFactory.numOf(5), numFactory.numOf(15), numFactory.zero(),
                numFactory.numOf(123456.789d), 0);
        final byte[] serialized = serialize(bar);
        final int amountOffset = indexOfDouble(serialized, 123456.789d);
        assertTrue(amountOffset >= 0, "serialized stream must contain amount");
        writeDouble(serialized, amountOffset, -1.0d);
        assertThrows(InvalidObjectException.class, () -> deserialize(serialized));
    }

    @Test
    public void testSerializedBarWithNegativeTradesIsRejected() throws Exception {
        final DoubleNumFactory doubleFactory = DoubleNumFactory.getInstance();
        final long testTrades = 9876543210L;
        final BaseBar bar = new BaseBar(Duration.ofHours(1), beginTime, endTime, doubleFactory.numOf(10),
                doubleFactory.numOf(20), doubleFactory.numOf(5), doubleFactory.numOf(15), doubleFactory.zero(),
                doubleFactory.zero(), testTrades);
        final byte[] serialized = serialize(bar);
        final int tradesOffset = indexOfLong(serialized, testTrades);
        assertTrue(tradesOffset >= 0, "serialized stream must contain trades");
        writeLong(serialized, tradesOffset, -1L);
        assertThrows(InvalidObjectException.class, () -> deserialize(serialized));
    }

    @Test
    public void barOfOneSeriesKeepsTheSingleOwnerRegistration() {
        BarSeries parent = hourlySeries(10);

        for (int i = 0; i < 10; i++) {
            assertFalse(bar(parent, i).isRetainedBySeveralSeries(), "bar " + i);
        }
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    public void overlappingTemporarySubSeriesAreReclaimedAfterTheLastIsDropped() {
        BarSeries parent = hourlySeries(40);
        List<BarSeries> temporary = new ArrayList<>();
        temporary.add(parent.getSubSeries(0, 25));
        temporary.add(parent.getSubSeries(15, 40));
        assertEquals(3, bar(parent, 20).sharedRetainingSeriesRegistrations().size());

        // the first one is collected: bars 15..24 stay shared with the second
        temporary.remove(0);
        awaitCollected(() -> !bar(parent, 0).isRetainedBySeveralSeries()
                && bar(parent, 20).sharedRetainingSeriesRegistrations().size() == 2);
        assertTrue(bar(parent, 39).isRetainedBySeveralSeries());

        // after the last one, no bar of the parent stays shared, though none is used
        // again
        temporary.clear();
        awaitCollected(() -> noBarShared(parent));
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    public void survivingSharedOwnersKeepReceivingBarMutations() {
        BarSeries parent = hourlySeries(30);
        List<Bar> shared = new ArrayList<>(parent.getBarData());
        ConcurrentBarSeries coOwner = new ConcurrentBarSeriesBuilder().withNumFactory(numFactory)
                .withName("co-owner")
                .withBars(shared)
                .build();
        BarSeries temporary = parent.getSubSeries(5, 25);
        SMAIndicator parentSma = new SMAIndicator(new ClosePriceIndicator(parent), 5);
        SMAIndicator coOwnerSma = new SMAIndicator(new ClosePriceIndicator(coOwner), 5);
        double before = parentSma.getValue(12).doubleValue();
        assertEquals(before, coOwnerSma.getValue(12).doubleValue(), 0.0);

        enqueueRegistrationsOf(temporary, parent);
        awaitCollected(() -> bar(parent, 10).sharedRetainingSeriesRegistrations().size() == 2);

        bar(parent, 10).addPrice(numFactory.numOf(500));
        double expected = new SMAIndicator(new ClosePriceIndicator(parent), 5).getValue(12).doubleValue();
        assertTrue(expected > before);
        assertEquals(expected, parentSma.getValue(12).doubleValue(), 0.0);
        assertEquals(expected, coOwnerSma.getValue(12).doubleValue(), 0.0);
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    public void cachedIndicatorOfTheRemainingOwnerIsInvalidatedAfterReclamation() {
        BarSeries parent = hourlySeries(30);
        BarSeries temporary = parent.getSubSeries(0, 30);
        SMAIndicator sma = new SMAIndicator(new ClosePriceIndicator(parent), 5);
        double before = sma.getValue(20).doubleValue();

        enqueueRegistrationsOf(temporary, parent);
        awaitCollected(() -> noBarShared(parent));

        bar(parent, 18).addPrice(numFactory.numOf(500));
        double expected = new SMAIndicator(new ClosePriceIndicator(parent), 5).getValue(20).doubleValue();
        assertTrue(expected > before);
        assertEquals(expected, sma.getValue(20).doubleValue(), 0.0);
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    public void lateQueueEntriesChangeNothing() {
        BarSeries parent = hourlySeries(10);
        BaseBar shared = bar(parent, 4);
        BarSeries first = parent.getSubSeries(0, 10);
        Reference<BaseBarSeries> firstRegistration = registrationOf(first, shared);

        // collected without a queue entry yet; the bar drops it itself when it is
        // shared again, now with a new series
        firstRegistration.clear();
        BarSeries second = parent.getSubSeries(0, 10);
        assertEquals(2, shared.sharedRetainingSeriesRegistrations().size());

        // the late entry of the first registration must not touch the new ones
        shared.reclaimRetainingSeries(firstRegistration);
        assertEquals(2, shared.sharedRetainingSeriesRegistrations().size());
        assertTrue(
                shared.sharedRetainingSeriesRegistrations().stream().anyMatch(r -> r.refersTo((BaseBarSeries) second)));

        // after the bar is back to a single owner, a late entry still changes nothing
        enqueueRegistrationsOf(second, parent);
        awaitCollected(() -> !shared.isRetainedBySeveralSeries());
        shared.reclaimRetainingSeries(firstRegistration);
        assertFalse(shared.isRetainedBySeveralSeries());
        SMAIndicator sma = new SMAIndicator(new ClosePriceIndicator(parent), 2);
        double before = sma.getValue(5).doubleValue();
        shared.addPrice(numFactory.numOf(500));
        assertTrue(sma.getValue(5).doubleValue() > before, "the parent still receives the mutation");
    }

    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    public void concurrentTemporarySubSeriesAreReclaimed() throws Exception {
        BarSeries parent = hourlySeries(400);
        SMAIndicator parentSma = new SMAIndicator(new ClosePriceIndicator(parent), 10);
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                final int offset = t * 50;
                futures.add(executor.submit(() -> {
                    for (int round = 0; round < 200; round++) {
                        int start = (offset + round * 7) % 300;
                        BarSeries window = parent.getSubSeries(start, start + 100);
                        new SMAIndicator(new ClosePriceIndicator(window), 10).getValue(window.getEndIndex());
                        parentSma.getValue(start + 99);
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        awaitCollected(() -> noBarShared(parent));
        bar(parent, 250).addPrice(numFactory.numOf(500));
        double expected = new SMAIndicator(new ClosePriceIndicator(parent), 10).getValue(255).doubleValue();
        assertEquals(expected, parentSma.getValue(255).doubleValue(), 0.0);
    }

    private BarSeries hourlySeries(int bars) {
        BarSeries series = new BaseBarSeriesBuilder().withNumFactory(numFactory).withName("parent").build();
        for (int i = 0; i < bars; i++) {
            double price = 100 + i % 7;
            series.barBuilder()
                    .timePeriod(Duration.ofHours(1))
                    .endTime(beginTime.plus(Duration.ofHours(i + 1L)))
                    .openPrice(price)
                    .highPrice(price + 1)
                    .lowPrice(price - 1)
                    .closePrice(price)
                    .volume(1)
                    .add();
        }
        return series;
    }

    private static BaseBar bar(BarSeries series, int index) {
        return (BaseBar) series.getBar(index);
    }

    private static boolean noBarShared(BarSeries series) {
        for (int i = series.getBeginIndex(); i <= series.getEndIndex(); i++) {
            if (bar(series, i).isRetainedBySeveralSeries()) {
                return false;
            }
        }
        return true;
    }

    private static Reference<BaseBarSeries> registrationOf(BarSeries owner, BaseBar bar) {
        return bar.sharedRetainingSeriesRegistrations()
                .stream()
                .filter(registration -> registration.refersTo((BaseBarSeries) owner))
                .findFirst()
                .orElseThrow();
    }

    /**
     * Simulates the collection of {@code owner}: its registrations at the bars of
     * {@code parent} are cleared and queued for the reclaimer.
     */
    private static void enqueueRegistrationsOf(BarSeries owner, BarSeries parent) {
        for (int i = parent.getBeginIndex(); i <= parent.getEndIndex(); i++) {
            for (Reference<BaseBarSeries> registration : bar(parent, i).sharedRetainingSeriesRegistrations()) {
                if (registration.refersTo((BaseBarSeries) owner)) {
                    registration.enqueue();
                }
            }
        }
    }

    /**
     * Waits until the reclaimer thread has compacted the bars, running the garbage
     * collector so dropped series are actually collected; fails after 30 s.
     */
    private static void awaitCollected(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "registrations were not reclaimed within 30 s");
            System.gc();
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    private static byte[] serialize(Object value) throws IOException {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
            out.flush();
            return bytes.toByteArray();
        }
    }

    private static Object deserialize(byte[] bytes) throws IOException, ClassNotFoundException {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            return in.readObject();
        }
    }

    private static int indexOfDouble(byte[] bytes, double value) {
        final byte[] needle = doubleBytes(value);
        outer: for (int i = 0; i <= bytes.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (bytes[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static void writeDouble(byte[] bytes, int offset, double value) {
        System.arraycopy(doubleBytes(value), 0, bytes, offset, Double.BYTES);
    }

    private static byte[] doubleBytes(double value) {
        return ByteBuffer.allocate(Double.BYTES).putDouble(value).array();
    }

    private static int indexOfLong(byte[] bytes, long value) {
        final byte[] needle = ByteBuffer.allocate(Long.BYTES).putLong(value).array();
        outer: for (int i = 0; i <= bytes.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (bytes[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static void writeLong(byte[] bytes, int offset, long value) {
        System.arraycopy(ByteBuffer.allocate(Long.BYTES).putLong(value).array(), 0, bytes, offset, Long.BYTES);
    }
}
