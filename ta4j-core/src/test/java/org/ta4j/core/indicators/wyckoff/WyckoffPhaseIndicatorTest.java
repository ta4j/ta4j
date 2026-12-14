/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.wyckoff;

import static org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport.serializationSeries;
import static org.ta4j.core.indicators.IndicatorSerializationRoundTripTestSupport.stableIndexes;

import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class WyckoffPhaseIndicatorTest extends AbstractIndicatorTest<BarSeries, Num> {

    private BarSeries accumulationSeries;
    private BarSeries distributionSeries;

    /**
     * Creates a new WyckoffPhaseIndicatorTest instance.
     */
    public WyckoffPhaseIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    /**
     * Initializes the test fixtures used by these scenarios.
     */
    @BeforeEach
    public void setUp() {
        accumulationSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        addBar(accumulationSeries, 101, 102, 100, 101, 800);
        addBar(accumulationSeries, 103, 104, 101, 103, 900);
        addBar(accumulationSeries, 100, 101, 99, 100, 900);
        addBar(accumulationSeries, 82, 83, 79, 80, 5000);
        addBar(accumulationSeries, 92, 93, 85, 91, 1500);
        addBar(accumulationSeries, 84, 85, 80, 82, 500);
        addBar(accumulationSeries, 95, 96, 90, 93, 1500);
        addBar(accumulationSeries, 108, 111, 105, 110, 2600);
        addBar(accumulationSeries, 112, 115, 109, 114, 1800);

        distributionSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        addBar(distributionSeries, 80, 83, 79, 82, 800);
        addBar(distributionSeries, 82, 85, 81, 84, 900);
        addBar(distributionSeries, 81, 83, 80, 81, 850);
        addBar(distributionSeries, 86, 88, 85, 87, 1100);
        addBar(distributionSeries, 93, 96, 92, 95, 3200);
        addBar(distributionSeries, 94, 95.5, 93, 95.5, 1200);
        addBar(distributionSeries, 94, 95, 93, 94.8, 500);
        addBar(distributionSeries, 89, 90, 78, 79, 2800);
        addBar(distributionSeries, 82, 83, 80, 81, 1500);
    }

    /**
     * Verifies that progress through accumulation lifecycle.
     */
    @Test
    public void shouldProgressThroughAccumulationLifecycle() {
        var indicator = WyckoffPhaseIndicator.builder(accumulationSeries)
                .withSwingConfiguration(1, 1, 0)
                .withVolumeWindows(1, 4)
                .withTolerances(numOf(0.02), numOf(0.05))
                .withVolumeThresholds(numOf(1.4), numOf(0.6))
                .build();

        var phaseA = indicator.getValue(3);
        assertThat(phaseA.cycleType()).isEqualTo(WyckoffCycleType.ACCUMULATION);
        assertThat(phaseA.phaseType()).isEqualTo(WyckoffPhaseType.PHASE_A);
        assertThat(phaseA.confidence()).isGreaterThanOrEqualTo(0.4);
        assertThat(phaseA.latestEventIndex()).isEqualTo(3);

        var phaseB = indicator.getValue(4);
        assertThat(phaseB.phaseType()).isEqualTo(WyckoffPhaseType.PHASE_B);
        assertThat(phaseB.confidence()).isGreaterThanOrEqualTo(0.55);

        var phaseC = indicator.getValue(5);
        assertThat(phaseC.phaseType()).isEqualTo(WyckoffPhaseType.PHASE_C);
        assertThat(phaseC.confidence()).isGreaterThan(0.69);
        assertThat(indicator.getTradingRangeLow(5)).isEqualByComparingTo(numOf(79));
        assertThat(indicator.getTradingRangeHigh(5)).isEqualByComparingTo(numOf(104));

        // The synthetic sequence transitions directly from Phase C to a breakout.
        var phaseE = indicator.getValue(7);
        assertThat(phaseE.phaseType()).isEqualTo(WyckoffPhaseType.PHASE_E);
        assertThat(phaseE.confidence()).isGreaterThanOrEqualTo(0.95);
        assertThat(indicator.getLastPhaseTransitionIndex(7)).isEqualTo(7);
    }

    /**
     * Verifies that progress through distribution lifecycle.
     */
    @Test
    public void shouldProgressThroughDistributionLifecycle() {
        var indicator = WyckoffPhaseIndicator.builder(distributionSeries)
                .withSwingConfiguration(1, 1, 0)
                .withVolumeWindows(1, 4)
                .withTolerances(numOf(0.02), numOf(0.05))
                .withVolumeThresholds(numOf(1.4), numOf(0.6))
                .build();

        var phaseA = indicator.getValue(4);
        assertThat(phaseA.cycleType()).isEqualTo(WyckoffCycleType.DISTRIBUTION);
        assertThat(phaseA.phaseType()).isEqualTo(WyckoffPhaseType.PHASE_A);
        assertThat(phaseA.latestEventIndex()).isEqualTo(4);

        var phaseB = indicator.getValue(5);
        assertThat(phaseB.phaseType()).isEqualTo(WyckoffPhaseType.PHASE_B);
        assertThat(phaseB.confidence()).isGreaterThanOrEqualTo(0.55);

        var phaseC = indicator.getValue(6);
        assertThat(phaseC.phaseType()).isEqualTo(WyckoffPhaseType.PHASE_C);
        assertThat(phaseC.confidence()).isGreaterThanOrEqualTo(0.7);

        var phaseE = indicator.getValue(7);
        assertThat(phaseE.phaseType()).isEqualTo(WyckoffPhaseType.PHASE_E);
        assertThat(phaseE.confidence()).isGreaterThanOrEqualTo(0.95);
        assertThat(indicator.getLastPhaseTransitionIndex(7)).isEqualTo(7);
    }

    /**
     * Verifies that expose unstable bar count from configuration.
     */
    @Test
    public void shouldExposeUnstableBarCountFromConfiguration() {
        var indicator = WyckoffPhaseIndicator.builder(accumulationSeries)
                .withSwingConfiguration(2, 3, 0)
                .withVolumeWindows(3, 12)
                .withTolerances(numOf(0.02), numOf(0.05))
                .withVolumeThresholds(numOf(1.4), numOf(0.6))
                .build();

        assertThat(indicator.getCountOfUnstableBars()).isEqualTo(11);
    }

    /**
     * Verifies that return unknown when no events detected.
     */
    @Test
    public void shouldReturnUnknownWhenNoEventsDetected() {
        var quietSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        addBar(quietSeries, 10, 10.2, 9.9, 10.1, 100);
        addBar(quietSeries, 10.3, 10.4, 10.0, 10.2, 120);

        var indicator = WyckoffPhaseIndicator.builder(quietSeries)
                .withSwingConfiguration(3, 3, 0)
                .withVolumeWindows(2, 4)
                .withTolerances(numOf(0.02), numOf(0.05))
                .withVolumeThresholds(numOf(10.0), numOf(0.1))
                .build();

        var phase = indicator.getValue(quietSeries.getEndIndex());
        assertThat(phase).isEqualTo(WyckoffPhase.UNKNOWN);
        assertThat(indicator.getLastPhaseTransitionIndex(quietSeries.getEndIndex())).isEqualTo(-1);
    }

    /**
     * Verifies that reject invalid builder configuration.
     */
    @Test
    public void shouldRejectInvalidBuilderConfiguration() {
        assertThrows(IllegalArgumentException.class,
                () -> WyckoffPhaseIndicator.builder(accumulationSeries).withSwingConfiguration(0, 1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> WyckoffPhaseIndicator.builder(accumulationSeries).withVolumeWindows(0, 2));
        assertThrows(IllegalArgumentException.class,
                () -> WyckoffPhaseIndicator.builder(accumulationSeries).withVolumeWindows(2, 1));
        assertThrows(IllegalArgumentException.class,
                () -> WyckoffPhaseIndicator.builder(accumulationSeries).withTolerances(numOf(-0.01), numOf(0.05)));
        assertThrows(IllegalArgumentException.class,
                () -> WyckoffPhaseIndicator.builder(accumulationSeries).withVolumeThresholds(numOf(1.4), numOf(-0.1)));
    }

    /**
     * Verifies that reject invalid constructor configuration.
     */
    @Test
    public void shouldRejectInvalidConstructorConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new WyckoffPhaseIndicator(accumulationSeries, 0, 1, 0, 1, 4,
                numOf(0.02), numOf(0.05), numOf(1.4), numOf(0.6)));
        assertThrows(IllegalArgumentException.class, () -> new WyckoffPhaseIndicator(accumulationSeries, 1, 1, 0, 2, 1,
                numOf(0.02), numOf(0.05), numOf(1.4), numOf(0.6)));
        assertThrows(IllegalArgumentException.class, () -> new WyckoffPhaseIndicator(accumulationSeries, 1, 1, 0, 1, 4,
                numOf(-0.02), numOf(0.05), numOf(1.4), numOf(0.6)));
    }

    /**
     * Verifies that resolve transition lookup without recursive overflow.
     */
    @Test
    public void shouldResolveTransitionLookupWithoutRecursiveOverflow() {
        BarSeries longSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        for (int i = 0; i < 15000; i++) {
            longSeries.barBuilder().openPrice(100).highPrice(100.5).lowPrice(99.5).closePrice(100).volume(100).add();
        }
        WyckoffPhaseIndicator indicator = WyckoffPhaseIndicator.builder(longSeries).build();

        assertThat(indicator.getLastPhaseTransitionIndex(longSeries.getEndIndex())).isEqualTo(-1);
    }

    /**
     * Verifies that a first query far into the series fills the earlier bars
     * iteratively and gives the phases of a sequential evaluation.
     */
    @Test
    public void shouldAnswerLateFirstQueryWithoutStackOverflow() throws InterruptedException {
        BarSeries longSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        while (longSeries.getBarCount() < 3000) {
            for (Bar bar : accumulationSeries.getBarData()) {
                addBar(longSeries, bar.getOpenPrice().doubleValue(), bar.getHighPrice().doubleValue(),
                        bar.getLowPrice().doubleValue(), bar.getClosePrice().doubleValue(),
                        bar.getVolume().doubleValue());
            }
        }
        WyckoffPhaseIndicator late = singleBarSwingIndicator(longSeries);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(null, () -> late.getValue(longSeries.getEndIndex()), "late-query", 512 * 1024);
        thread.setDaemon(true);
        thread.setUncaughtExceptionHandler((source, thrown) -> failure.set(thrown));
        thread.start();
        assertThat(thread.join(Duration.ofSeconds(60))).isTrue();
        assertThat(failure.get()).isNull();

        WyckoffPhaseIndicator sequential = singleBarSwingIndicator(longSeries);
        Set<WyckoffCycleType> cycles = EnumSet.noneOf(WyckoffCycleType.class);
        for (int i = longSeries.getBeginIndex(); i <= longSeries.getEndIndex(); i++) {
            WyckoffPhase expected = sequential.getValue(i);
            cycles.add(expected.cycleType());
            assertThat(late.getValue(i)).isEqualTo(expected);
            assertThat(late.getLastPhaseTransitionIndex(i)).isEqualTo(sequential.getLastPhaseTransitionIndex(i));
        }
        assertThat(cycles).contains(WyckoffCycleType.ACCUMULATION);
    }

    private WyckoffPhaseIndicator singleBarSwingIndicator(BarSeries series) {
        return WyckoffPhaseIndicator.builder(series)
                .withSwingConfiguration(1, 1, 0)
                .withVolumeWindows(1, 4)
                .withTolerances(numOf(0.02), numOf(0.05))
                .withVolumeThresholds(numOf(1.4), numOf(0.6))
                .build();
    }

    /**
     * Verifies that cached structures and transitions refresh after the forming bar
     * is replaced.
     */
    @Test
    public void shouldMatchFreshIndicatorAfterFormingBarReplacement() {
        var indicator = WyckoffPhaseIndicator.builder(accumulationSeries)
                .withSwingConfiguration(1, 1, 0)
                .withVolumeWindows(1, 4)
                .withTolerances(numOf(0.02), numOf(0.05))
                .withVolumeThresholds(numOf(1.4), numOf(0.6))
                .build();
        int lastIndex = accumulationSeries.getEndIndex();

        indicator.getValue(lastIndex);
        indicator.getLastPhaseTransitionIndex(lastIndex);

        accumulationSeries.addBar(accumulationSeries.barBuilder()
                .openPrice(130)
                .highPrice(132)
                .lowPrice(128)
                .closePrice(131)
                .volume(2600)
                .build(), true);

        var fresh = WyckoffPhaseIndicator.builder(accumulationSeries)
                .withSwingConfiguration(1, 1, 0)
                .withVolumeWindows(1, 4)
                .withTolerances(numOf(0.02), numOf(0.05))
                .withVolumeThresholds(numOf(1.4), numOf(0.6))
                .build();
        var cached = indicator.getValue(lastIndex);
        var expected = fresh.getValue(lastIndex);
        assertThat(cached.cycleType()).isEqualTo(expected.cycleType());
        assertThat(cached.phaseType()).isEqualTo(expected.phaseType());
        assertThat(indicator.getTradingRangeHigh(lastIndex)).isEqualByComparingTo(fresh.getTradingRangeHigh(lastIndex));
        assertThat(indicator.getLastPhaseTransitionIndex(lastIndex))
                .isEqualTo(fresh.getLastPhaseTransitionIndex(lastIndex));
    }

    /**
     * Verifies that a phase transition index survives the head advance that follows
     * it on a moving series read every bar, together with the phase it describes.
     */
    @Test
    public void shouldKeepTransitionIndexAcrossHeadAdvances() {
        BarSeries moving = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        var indicator = WyckoffPhaseIndicator.builder(moving)
                .withSwingConfiguration(1, 1, 0)
                .withVolumeWindows(1, 4)
                .withTolerances(numOf(0.02), numOf(0.05))
                .withVolumeThresholds(numOf(1.4), numOf(0.6))
                .build();
        moving.setMaximumBarCount(indicator.getCountOfUnstableBars() + 2);

        WyckoffPhase previous = WyckoffPhase.UNKNOWN;
        int expectedTransition = -1;
        int transitionsBeforeHeadAdvance = 0;
        for (int i = 0; i <= accumulationSeries.getEndIndex(); i++) {
            var bar = accumulationSeries.getBar(i);
            moving.barBuilder()
                    .openPrice(bar.getOpenPrice())
                    .highPrice(bar.getHighPrice())
                    .lowPrice(bar.getLowPrice())
                    .closePrice(bar.getClosePrice())
                    .volume(bar.getVolume())
                    .add();
            if (moving.getBeginIndex() > 0 && expectedTransition == i - 1) {
                transitionsBeforeHeadAdvance++;
            }
            WyckoffPhase phase = indicator.getValue(i);
            if (phase.cycleType() != previous.cycleType() || phase.phaseType() != previous.phaseType()) {
                expectedTransition = i;
            }
            assertThat(indicator.getLastPhaseTransitionIndex(i)).isEqualTo(expectedTransition);
            previous = phase;
        }
        assertThat(transitionsBeforeHeadAdvance).isPositive();
    }

    /**
     * Adds bar.
     */
    private void addBar(BarSeries series, double open, double high, double low, double close, double volume) {
        series.barBuilder().openPrice(open).highPrice(high).lowPrice(low).closePrice(close).volume(volume).add();
    }

    @Override
    protected List<IndicatorSerializationFixture<?>> serializationFixtures() {
        BarSeries series = serializationSeries(numFactory);
        return List.of(serializationFixture(series,
                new WyckoffPhaseIndicator(series, 3, 2, 1, 5, 12, numOf(0.02), numOf(0.05), numOf(1.6), numOf(0.7)),
                stableIndexes(series)));
    }

}
