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
    public void overlappingTemporarySubSeriesAreCompactedAfterTheLastIsCollected() {
        BarSeries parent = hourlySeries(40);
        BarSeries first = parent.getSubSeries(0, 25);
        BarSeries second = parent.getSubSeries(15, 40);
        assertEquals(3, bar(parent, 20).sharedRetainingSeriesRegistrations().size());

        // the first one is collected: bars 15..24 stay shared with the second
        reclaimRegistrationsOf(first, parent);
        assertFalse(bar(parent, 0).isRetainedBySeveralSeries());
        assertEquals(2, bar(parent, 20).sharedRetainingSeriesRegistrations().size());
        assertTrue(bar(parent, 39).isRetainedBySeveralSeries());

        // after the last one, no bar of the parent stays shared
        reclaimRegistrationsOf(second, parent);
        assertTrue(noBarShared(parent));
    }

    @Test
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

        reclaimRegistrationsOf(temporary, parent);
        assertEquals(2, bar(parent, 10).sharedRetainingSeriesRegistrations().size());

        bar(parent, 10).addPrice(numFactory.numOf(500));
        double expected = new SMAIndicator(new ClosePriceIndicator(parent), 5).getValue(12).doubleValue();
        assertTrue(expected > before);
        assertEquals(expected, parentSma.getValue(12).doubleValue(), 0.0);
        assertEquals(expected, coOwnerSma.getValue(12).doubleValue(), 0.0);
    }

    @Test
    public void cachedIndicatorOfTheRemainingOwnerIsInvalidatedAfterReclamation() {
        BarSeries parent = hourlySeries(30);
        BarSeries temporary = parent.getSubSeries(0, 30);
        SMAIndicator sma = new SMAIndicator(new ClosePriceIndicator(parent), 5);
        double before = sma.getValue(20).doubleValue();

        reclaimRegistrationsOf(temporary, parent);
        assertTrue(noBarShared(parent));

        bar(parent, 18).addPrice(numFactory.numOf(500));
        double expected = new SMAIndicator(new ClosePriceIndicator(parent), 5).getValue(20).doubleValue();
        assertTrue(expected > before);
        assertEquals(expected, sma.getValue(20).doubleValue(), 0.0);
    }

    @Test
    public void windowKeepsReceivingMutationsAfterTheOriginalOwnerIsCollected() {
        BarSeries parent = hourlySeries(30);
        BarSeries window = parent.getSubSeries(10, 30);
        SMAIndicator windowSma = new SMAIndicator(new ClosePriceIndicator(window), 5);
        long revision = window.getBarHistoryRevision();
        double before = windowSma.getValue(8).doubleValue();

        reclaimRegistrationsOf(parent, window);
        assertTrue(noBarShared(window));

        bar(window, 6).addPrice(numFactory.numOf(500));
        assertTrue(window.getBarHistoryRevision() > revision);
        double expected = new SMAIndicator(new ClosePriceIndicator(window), 5).getValue(8).doubleValue();
        assertTrue(expected > before);
        assertEquals(expected, windowSma.getValue(8).doubleValue(), 0.0);
    }

    @Test
    public void barOfTwoCollectedOwnersDropsEveryRegistration() {
        BarSeries parent = hourlySeries(10);
        BaseBar shared = bar(parent, 4);
        BarSeries window = parent.getSubSeries(0, 10);
        List<Reference<BaseBarSeries>> registrations = shared.sharedRetainingSeriesRegistrations();
        assertEquals(2, registrations.size());

        // both are collected before the reclaimer reaches either entry
        registrations.forEach(Reference::clear);
        registrations.forEach(shared::reclaimRetainingSeries);

        assertFalse(shared.isRetainedBySeveralSeries());
        assertTrue(shared.sharedRetainingSeriesRegistrations().isEmpty());
        // a mutation without any live series publishes nothing and does not fail
        shared.addPrice(numFactory.numOf(500));
        assertEquals(500, shared.getClosePrice().doubleValue(), 0.0);
        assertEquals(10, window.getBarCount());
    }

    @Test
    public void ownerRetainingABarAtTwoIndexesKeepsBothAfterReclamation() {
        BaseBar repeated = new BaseBar(Duration.ofHours(1), beginTime, endTime, numFactory.numOf(100),
                numFactory.numOf(101), numFactory.numOf(99), numFactory.numOf(100), numFactory.numOf(1),
                numFactory.numOf(100), 1);
        BarSeries owner = new BaseBarSeriesBuilder().withNumFactory(numFactory)
                .withName("owner")
                .withBars(new ArrayList<>(List.of(repeated, repeated)))
                .build();
        BarSeries window = owner.getSubSeries(0, 2);
        assertTrue(repeated.isRetainedBySeveralSeries());

        reclaimRegistrationsOf(window, owner);
        assertFalse(repeated.isRetainedBySeveralSeries());

        // the owner is notified once per index it retains the bar at
        SMAIndicator first = new SMAIndicator(new ClosePriceIndicator(owner), 1);
        double before = first.getValue(0).doubleValue();
        assertEquals(before, first.getValue(1).doubleValue(), 0.0);
        long revision = owner.getBarHistoryRevision();
        repeated.addPrice(numFactory.numOf(500));
        assertTrue(owner.getBarHistoryRevision() > revision);
        assertEquals(500, first.getValue(0).doubleValue(), 0.0);
        assertEquals(500, first.getValue(1).doubleValue(), 0.0);
    }

    @Test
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
        reclaimRegistrationsOf(second, parent);
        assertFalse(shared.isRetainedBySeveralSeries());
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
                        // the window is collected while other threads share and compact the same bars
                        reclaimRegistrationsOf(window, parent);
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        assertTrue(noBarShared(parent));
        bar(parent, 250).addPrice(numFactory.numOf(500));
        double expected = new SMAIndicator(new ClosePriceIndicator(parent), 10).getValue(255).doubleValue();
        assertEquals(expected, parentSma.getValue(255).doubleValue(), 0.0);
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    public void reclaimerThreadCompactsAQueuedRegistration() throws InterruptedException {
        BarSeries parent = hourlySeries(10);
        BaseBar shared = bar(parent, 4);
        BarSeries window = parent.getSubSeries(0, 10);

        // what the garbage collector does for a collected series: clear and enqueue
        assertTrue(registrationOf(window, shared).enqueue(), "the reclaimer queue is registered");

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (shared.isRetainedBySeveralSeries()) {
            assertTrue(System.nanoTime() < deadline, "the reclaimer did not compact the bar within 20 s");
            Thread.sleep(5);
        }
        assertFalse(bar(parent, 3).sharedRetainingSeriesRegistrations().isEmpty(), "only the queued bar compacts");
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
     * Simulates the collection of {@code owner} without the garbage collector or
     * the reclaimer thread: its registrations at the bars of {@code other} are
     * cleared and handed to the bar as the reclaimer would.
     */
    private static void reclaimRegistrationsOf(BarSeries owner, BarSeries other) {
        for (int i = other.getBeginIndex(); i <= other.getEndIndex(); i++) {
            BaseBar bar = bar(other, i);
            for (Reference<BaseBarSeries> registration : bar.sharedRetainingSeriesRegistrations()) {
                if (registration.refersTo((BaseBarSeries) owner)) {
                    registration.clear();
                    bar.reclaimRetainingSeries(registration);
                }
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
