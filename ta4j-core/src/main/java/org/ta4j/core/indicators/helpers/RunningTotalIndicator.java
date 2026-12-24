/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.helpers;

import java.util.concurrent.locks.ReentrantLock;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.Num;

/**
 * Running Total aka Cumulative Sum indicator
 *
 * @see <a href=
 *      "https://en.wikipedia.org/wiki/Running_total">https://en.wikipedia.org/wiki/Running_total</a>
 */
public class RunningTotalIndicator extends CachedIndicator<Num> {
    private final Indicator<Num> indicator;
    private final int barCount;
    private final transient ReentrantLock rollingLock = new ReentrantLock();
    private transient volatile int rollingIndex = -1;
    private transient volatile int rollingStart = -1;
    private transient volatile long rollingRevision = -1;
    private transient Num rollingSum;
    private transient int rollingUpdates;

    public RunningTotalIndicator(Indicator<Num> indicator, int barCount) {
        super(indicator);
        this.indicator = indicator;
        this.barCount = barCount;
    }

    @Override
    protected Num calculate(int index) {
        Num zero = getBarSeries().numFactory().zero();
        if (barCount == 1) {
            // A one-bar total is the current value. Adding it to the previous total
            // and subtracting that again lost a small value next to a large one.
            return zero.plus(indicator.getValue(index));
        }
        if (barCount > 1 && (!(zero instanceof DecimalNum decimal) || decimal.getMathContext().getPrecision() == 0
                || decimal.getMathContext().getPrecision() >= 16)) {
            return calculateRolling(index);
        }
        // Below 16 decimal digits a total that adds the incoming value and
        // subtracts the outgoing one keeps the rounding of values that left the
        // window, so the result would depend on earlier reads. Sum the window.
        return windowSum(index);
    }

    @SuppressFBWarnings(value = "AT_STALE_THREAD_WRITE_OF_PRIMITIVE", justification = "Rolling aggregate state is read and written only while holding rollingLock.")
    private Num calculateRolling(int index) {
        var series = getBarSeries();
        int begin = Math.max(0, series.getBeginIndex());
        int start = index < begin ? Math.max(0, index - barCount + 1) : Math.max(begin, index - barCount + 1);
        var snapshot = synchronizeCacheWithSeries(series);
        boolean terminal = index == snapshot.endIndex();
        if (terminal && index > start) {
            getValue(index - 1);
        }
        int checkpoint = rollingIndex;
        int previousStart = rollingStart;
        long revision = rollingRevision;
        if (checkpoint == index - 1 && previousStart >= begin && start >= previousStart && start <= previousStart + 1
                && isCached(checkpoint)) {
            var changes = series.getBarSeriesChangeSnapshot(revision);
            Num current = indicator.getValue(index);
            Num outgoing = start == previousStart ? null : indicator.getValue(previousStart);
            Num result = advance(checkpoint, previousStart, revision, changes, index, start, current, outgoing,
                    terminal);
            if (result != null) {
                return result;
            }
        }
        Num sum = series.numFactory().zero();
        for (int i = start; i <= index; i++) {
            sum = sum.plus(indicator.getValue(i));
            if (i == index) {
                break;
            }
        }
        if (!terminal && snapshot.revision() >= 0 && Num.isFinite(sum) && !isResultTransient()
                && rollingLock.tryLock()) {
            try {
                rollingSum = sum;
                rollingStart = start;
                rollingUpdates = 0;
                rollingIndex = index;
                rollingRevision = snapshot.revision();
            } finally {
                rollingLock.unlock();
            }
        }
        return sum;
    }

    private Num advance(int expected, int previousStart, long expectedRevision,
            BarSeries.BarSeriesChangeSnapshot changes, int target, int start, Num current, Num outgoing,
            boolean terminal) {
        if (expectedRevision < 0 || changes.revision() < 0 || !Num.isFinite(current)
                || (outgoing != null && !Num.isFinite(outgoing)) || !rollingLock.tryLock()) {
            return null;
        }
        try {
            if (rollingIndex != expected || rollingStart != previousStart || rollingRevision != expectedRevision
                    || target != expected + 1 || rollingUpdates >= barCount
                    || (changes.earliestChangedIndex() >= 0 && changes.earliestChangedIndex() <= expected)
                    || changes.removedThroughIndex() >= previousStart) {
                return null;
            }
            Num retained = outgoing == null ? rollingSum : rollingSum.minus(outgoing);
            Num sum = retained.plus(current);
            if (!Num.isFinite(sum)) {
                return null;
            }
            if (outgoing != null && losesPrecision(getBarSeries(), rollingSum, outgoing, retained, current, sum)) {
                return null;
            }
            if (!terminal && !isResultTransient()) {
                rollingSum = sum;
                rollingStart = start;
                rollingUpdates++;
                rollingIndex = target;
            }
            rollingRevision = changes.revision();
            return sum;
        } catch (ArithmeticException e) {
            return null;
        } finally {
            rollingLock.unlock();
        }
    }

    static boolean losesPrecision(BarSeries series, Num previous, Num outgoing, Num retained, Num current, Num sum) {
        Num outgoingMagnitude = outgoing.abs();
        Num previousMagnitude = previous.abs();
        Num retainedMagnitude = retained.abs();
        Num currentMagnitude = current.abs();
        Num removalScale = outgoingMagnitude.isGreaterThan(previousMagnitude) ? outgoingMagnitude : previousMagnitude;
        Num additionScale = currentMagnitude.isGreaterThan(retainedMagnitude) ? currentMagnitude : retainedMagnitude;
        Num divisor = series.numFactory().numOf(100000000);
        return retainedMagnitude.isLessThan(removalScale.dividedBy(divisor))
                || sum.abs().isLessThan(additionScale.dividedBy(divisor));
    }

    private Num windowSum(final int index) {
        final BarSeries series = getBarSeries();
        Num sum = series.numFactory().zero();
        final int beginIndex = series.getBeginIndex();
        // Below beginIndex the series clamps reads to the first remaining bar,
        // so the legacy 0-anchored window is preserved (existing contract).
        // At/above beginIndex the window is anchored at beginIndex so that
        // getValue(beginIndex) equals the front bar's value, not barCount times it.
        final int firstInWindow = index < beginIndex ? Math.max(0, index - barCount + 1)
                : Math.max(Math.max(0, beginIndex), index - barCount + 1);
        for (int i = firstInWindow; i <= index; i++) {
            sum = sum.plus(indicator.getValue(i));
            if (i == index) {
                break;
            }
        }
        return sum;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " barCount: " + barCount;
    }

    @Override
    public int getCountOfUnstableBars() {
        return indicator.getCountOfUnstableBars() + barCount - 1;
    }
}
