/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.backtest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BarSeries.BarSeriesChangeSnapshot;
import org.ta4j.core.ConcurrentBarSeries;
import org.ta4j.core.ConstrainedSeriesSupport;
import org.ta4j.core.Position;
import org.ta4j.core.Trade;
import org.ta4j.core.analysis.cost.BorrowingCostModel;
import org.ta4j.core.analysis.cost.LinearBorrowingCostModel.Applicability;
import org.ta4j.core.analysis.cost.ZeroCostModel;
import org.ta4j.core.indicators.ParabolicSarIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class RunWindowBarSeriesTest {

    private final NumFactory numFactory = DoubleNumFactory.getInstance();

    @Test
    public void getBarDataCutsBarsAndRemovalCountFromOneSnapshot() {
        InterleavingLock lock = new InterleavingLock();
        BarSeries source = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 11, 12, 13, 14).build();
        ConcurrentBarSeries delegate = ConstrainedSeriesSupport.seriesWithReadWriteLock(source, lock);
        List<Bar> windowBars = delegate.getBarData();
        Bar appended = delegate.barBuilder().timePeriod(Duration.ofDays(1)).closePrice(15).build();
        lock.writer = () -> delegate.addBar(appended);
        RunWindowBarSeries window = new RunWindowBarSeries(delegate, 4);

        lock.armed = true;
        List<Bar> bars = window.getBarData();
        lock.armed = false;

        // Bars and removal count come from one snapshot, so a concurrent append
        // that evicts the first bar cannot shift the cut off the run window's end.
        assertEquals(windowBars, bars);
    }

    @Test
    public void changeSnapshotDelegatesToTheSourceAndCapsItsEndAtTheWindow() {
        BarSeries delegate = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 11, 12, 13, 14).build();
        long revision = delegate.getBarHistoryRevision();
        delegate.getBar(1).addPrice(numFactory.numOf(15));
        RunWindowBarSeries window = new RunWindowBarSeries(delegate, 3);

        BarSeriesChangeSnapshot snapshot = window.getBarSeriesChangeSnapshot(revision);
        BarSeriesChangeSnapshot source = delegate.getBarSeriesChangeSnapshot(revision);

        // The source knows exactly which bar changed, where a coarse default would
        // report the whole history as changed from index 0.
        assertEquals(new BarSeriesChangeSnapshot(source.revision(), 1, source.removedThroughIndex(),
                source.maximumBarCount(), 3), snapshot);
    }

    @Test
    public void hidesBarsBeforeTheLogicalBegin() {
        BarSeries delegate = ConstrainedSeriesSupport.offsetSeries("run_window_begin", numFactory, 2, 3, 0, 10d, 11d,
                12d, 13d);
        RunWindowBarSeries window = new RunWindowBarSeries(delegate, 3);
        ParabolicSarIndicator parabolicSar = new ParabolicSarIndicator(window);
        parabolicSar.getValue(window.getBeginIndex());
        ClosePriceIndicator closePrice = new ClosePriceIndicator(window);
        for (int index = window.getBeginIndex(); index <= window.getEndIndex(); index++) {
            assertEquals(window.getBar(index).getClosePrice(), closePrice.getValue(index));
        }
        assertEquals(2, window.getRemovedBarsCount());
        assertEquals(1, window.getBarSeriesChangeSnapshot(-1).removedThroughIndex());

        assertEquals(2, window.getBeginIndex());
        assertEquals(3, window.getEndIndex());
        assertEquals(2, window.getBarCount());
        assertThrows(IndexOutOfBoundsException.class, () -> window.getBar(1));
        List<Bar> visibleBars = List.of(delegate.getBar(2), delegate.getBar(3));
        assertEquals(visibleBars, window.getBarData());
        assertEquals(visibleBars, window.getSubSeries(0, 4).getBarData());
        assertThrows(UnsupportedOperationException.class, () -> window.getBarData().clear());
    }

    @Test
    public void accessorsAndIndicatorsAgreeAcrossConstrainedAndPrunedWindowShapes() {
        BarSeries full = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(10d, 20d, 30d, 40d, 50d)
                .build();
        BarSeries constrained = ConstrainedSeriesSupport.offsetSeries("constrained", numFactory, 2, 4, 0, 10d, 20d, 30d,
                40d, 50d);
        BarSeries pruned = new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(10d, 20d, 30d, 40d, 50d)
                .build();
        pruned.setMaximumBarCount(3);
        BarSeries constrainedAndPruned = ConstrainedSeriesSupport.offsetSeries("constrained_pruned", numFactory, 4, 5,
                2, 10d, 20d, 30d, 40d, 50d, 60d);
        RunWindowCase[] cases = {
                new RunWindowCase("full", full, 3, 0, 3, List.copyOf(full.getBarData().subList(0, 4))),
                new RunWindowCase("constrained", constrained, 3, 2, 3,
                        List.of(constrained.getBar(2), constrained.getBar(3))),
                new RunWindowCase("pruned", pruned, 3, 2, 3, List.of(pruned.getBar(2), pruned.getBar(3))),
                new RunWindowCase("constrained and pruned", constrainedAndPruned, 4, 4, 4,
                        List.of(constrainedAndPruned.getBar(4))) };

        for (RunWindowCase scenario : cases) {
            RunWindowBarSeries window = new RunWindowBarSeries(scenario.delegate(), scenario.windowEnd());
            String name = scenario.name();
            List<Bar> expectedBars = scenario.expectedBars();

            assertEquals(scenario.beginIndex(), window.getBeginIndex(), name + " logical begin");
            assertEquals(scenario.beginIndex(), window.getRemovedBarsCount(), name + " removal prefix");
            assertEquals(scenario.endIndex(), window.getEndIndex(), name + " logical end");
            assertEquals(expectedBars.size(), window.getBarCount(), name + " visible count");
            assertEquals(expectedBars.isEmpty(), window.isEmpty(), name + " empty state");
            assertEquals(expectedBars, window.getBarData(), name + " data");
            assertEquals(expectedBars.getFirst(), window.getFirstBar(), name + " first bar");
            assertEquals(expectedBars.getLast(), window.getLastBar(), name + " last bar");
            assertEquals(expectedBars, window.getSubSeries(0, scenario.windowEnd() + 1).getBarData(),
                    name + " subseries");
            BarSeriesChangeSnapshot snapshot = window.getBarSeriesChangeSnapshot(-1);
            assertEquals(scenario.beginIndex() - 1, snapshot.removedThroughIndex(), name + " virtual removal boundary");
            assertEquals(scenario.endIndex(), snapshot.endIndex(), name + " snapshot end");

            ClosePriceIndicator closePrice = new ClosePriceIndicator(window);
            for (int offset = 0; offset < expectedBars.size(); offset++) {
                int index = scenario.beginIndex() + offset;
                assertEquals(expectedBars.get(offset), window.getBar(index), name + " index " + index);
                assertEquals(expectedBars.get(offset).getClosePrice(), closePrice.getValue(index),
                        name + " close " + index);
            }
            new ParabolicSarIndicator(window).getValue(window.getBeginIndex());
        }
    }

    @Test
    public void borrowingCostOfAnEntryBeforeTheWindowIsUndefined() {
        BarSeries delegate = ConstrainedSeriesSupport.offsetSeries("run_window_borrowing", numFactory, 2, 3, 0, 10d,
                11d, 12d, 13d);
        BorrowingCostModel model = new BorrowingCostModel(new RunWindowBarSeries(delegate, 3), 0.001,
                (after, through) -> 1, Applicability.BOTH);
        Position position = new Position(Trade.buyAt(1, numFactory.numOf(11), numFactory.one()),
                Trade.sellAt(3, numFactory.numOf(13), numFactory.one()), new ZeroCostModel(), model);

        assertTrue(model.calculate(position).isNaN());
        Num[] costs = model.calculate(position, 1, 3);
        assertTrue(costs[0].isZero());
        assertTrue(costs[1].isNaN());
        assertTrue(costs[2].isNaN());
    }

    @Test
    public void borrowingCostOfAnEntryEvictedDuringTheCalculationIsUndefined() {
        BarSeries source = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(10, 11, 12, 13, 14).build();
        InterleavingLock lock = new InterleavingLock();
        ConcurrentBarSeries delegate = ConstrainedSeriesSupport.seriesWithReadWriteLock(source, lock);
        BorrowingCostModel model = new BorrowingCostModel(new RunWindowBarSeries(delegate, 4), 0.001,
                (after, through) -> 1, Applicability.BOTH);
        Position position = new Position(Trade.buyAt(1, numFactory.numOf(11), numFactory.one()),
                Trade.sellAt(3, numFactory.numOf(13), numFactory.one()), new ZeroCostModel(), model);
        lock.writer = () -> delegate.setMaximumBarCount(3);

        lock.armed = true;

        assertTrue(model.calculate(position).isNaN());
        assertEquals(2, delegate.getBeginIndex());
    }

    // Lets a writer slip in before the second outermost read lease of an armed
    // call, i.e. between two reads that were not taken under one lease.
    private static final class InterleavingLock extends ReentrantReadWriteLock {

        private final ReadLock readLock = new ReadLock(this) {
            @Override
            public void lock() {
                if (armed && getReadHoldCount() == 0 && ++outermostLeases == 2) {
                    armed = false;
                    writer.run();
                }
                super.lock();
            }
        };
        private boolean armed;
        private int outermostLeases;
        private Runnable writer;

        @Override
        public ReadLock readLock() {
            return readLock;
        }
    }

    private record RunWindowCase(String name, BarSeries delegate, int windowEnd, int beginIndex, int endIndex,
            List<Bar> expectedBars) {
    }

}
