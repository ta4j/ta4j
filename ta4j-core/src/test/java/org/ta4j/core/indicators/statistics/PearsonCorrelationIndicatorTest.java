/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.statistics;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeries;
import org.ta4j.core.ConcurrentBarSeries;
import org.ta4j.core.ConcurrentBarSeriesBuilder;
import org.ta4j.core.Indicator;
import org.ta4j.core.TraceTestLogger;
import org.ta4j.core.indicators.AbstractIndicatorTest;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.FixedIndicator;
import org.ta4j.core.indicators.helpers.VolumeIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockIndicator;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

public class PearsonCorrelationIndicatorTest extends AbstractIndicatorTest<Indicator<Num>, Num> {

    private Indicator<Num> close, volume;

    public PearsonCorrelationIndicatorTest(NumFactory numFactory) {
        super(numFactory);
    }

    @BeforeEach
    public void setUp() {
        int i = 20;
        var now = Instant.now();
        BarSeries data = new MockBarSeriesBuilder().withNumFactory(numFactory).build();

        // close, volume
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(6).volume(100).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(7).volume(105).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(9).volume(130).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(12).volume(160).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(11).volume(150).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(10).volume(130).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(11).volume(95).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(13).volume(120).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(15).volume(180).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(12).volume(160).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(8).volume(150).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(4).volume(200).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(3).volume(150).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(4).volume(85).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(3).volume(70).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(5).volume(90).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(8).volume(100).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(9).volume(95).add();
        data.barBuilder().endTime(now.minusSeconds(i--)).closePrice(11).volume(110).add();
        data.barBuilder().endTime(now.minusSeconds(i)).closePrice(10).volume(95).add();

        close = new ClosePriceIndicator(data);
        volume = new VolumeIndicator(data, 2);
    }

    @Test
    public void test() {
        var coef = new PearsonCorrelationIndicator(close, volume, 5);

        assertNumEquals(0.94947469058476818628408908843839, coef.getValue(1));
        assertNumEquals(0.9640797490298872, coef.getValue(2));
        assertNumEquals(0.9666189661412724, coef.getValue(3));
        assertNumEquals(0.9219, coef.getValue(4));
        assertNumEquals(0.9205, coef.getValue(5));
        assertNumEquals(0.4565, coef.getValue(6));
        assertNumEquals(-0.4622, coef.getValue(7));
        assertNumEquals(0.05747, coef.getValue(8));
        assertNumEquals(0.1442, coef.getValue(9));
        assertNumEquals(-0.1263, coef.getValue(10));
        assertNumEquals(-0.5345, coef.getValue(11));
        assertNumEquals(-0.7275, coef.getValue(12));
        assertNumEquals(0.1676, coef.getValue(13));
        assertNumEquals(0.2506, coef.getValue(14));
        assertNumEquals(-0.2938, coef.getValue(15));
        assertNumEquals(-0.3586, coef.getValue(16));
        assertNumEquals(0.1713, coef.getValue(17));
        assertNumEquals(0.9841, coef.getValue(18));
        assertNumEquals(0.9799, coef.getValue(19));
    }

    @Test
    public void aConstantWindowIsUndefinedEvenWhenTheVarianceRoundsUp() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3).build();
        Num value = numOf(3e-100);
        var constant = new MockIndicator(series, 0, value, value, value);

        assertTrue(new PearsonCorrelationIndicator(constant, constant, 3).getValue(2).isNaN());
    }

    @Test
    public void inexactArithmeticIsUndefinedWhenRoundingIsForbidden() {
        NumFactory strict = DecimalNumFactory.getInstance(new MathContext(10, RoundingMode.UNNECESSARY));
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(strict).withData(1, 2, 3).build();
        var x = new FixedIndicator<>(series, strict.zero(), strict.one(), strict.two());
        var y = new FixedIndicator<>(series, strict.zero(), strict.one(), strict.one());

        assertTrue(new PearsonCorrelationIndicator(x, y, 3).getValue(2).isNaN());

        Num large = strict.numOf(123456);
        var constant = new FixedIndicator<>(series, large, large, large);
        assertTrue(new PearsonCorrelationIndicator(constant, constant, 3).getValue(2).isNaN());
    }

    @Test
    public void aSpikeLeavingAConstantWindowDoesNotLeaveResidualVariance() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3).build();
        var values = new FixedIndicator<>(series, numOf(37000), numOf(3.7), numOf(3.7));
        var correlation = new PearsonCorrelationIndicator(values, values, 2);

        assertNumEquals(numFactory.one(), correlation.getValue(1), 1e-12);
        assertTrue(correlation.getValue(2).isNaN());
    }

    @Test
    public void spikeRoundingCannotLeakIntoLaterWindows() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5).build();
        var values = new FixedIndicator<>(series, numOf(100000), numOf(10), numOf(3.7), numOf(3.7), numOf(3.7));
        var correlation = new PearsonCorrelationIndicator(values, values, 3);

        assertNumEquals(numFactory.one(), correlation.getValue(2), 1e-12);
        assertNumEquals(numFactory.one(), correlation.getValue(3), 1e-12);
        assertTrue(correlation.getValue(4).isNaN());
    }

    @Test
    public void exactDecimalProductsDoNotRequireRescaling() {
        for (MathContext context : new MathContext[] { MathContext.UNLIMITED,
                new MathContext(16, RoundingMode.UNNECESSARY) }) {
            NumFactory exact = DecimalNumFactory.getInstance(context);
            BarSeries series = new MockBarSeriesBuilder().withNumFactory(exact).withData(1, 2).build();
            var values = new FixedIndicator<>(series, exact.numOf(100000), exact.numOf(100001));
            assertNumEquals(exact.one(), new PearsonCorrelationIndicator(values, values, 2).getValue(1));
        }
    }

    @Test
    public void overflowingRawMomentsDoNotHideFiniteCorrelation() {
        NumFactory doubles = DoubleNumFactory.getInstance();
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(doubles).withData(1, 2).build();
        var x = new FixedIndicator<>(series, doubles.numOf(1e155), doubles.numOf(Math.nextUp(1e155)));
        var y = new FixedIndicator<>(series, doubles.one(), doubles.two());
        assertNumEquals(doubles.one(), new PearsonCorrelationIndicator(x, y, 2).getValue(1), 1e-12);

        Num limit = doubles.numOf(Double.MAX_VALUE);
        var wide = new FixedIndicator<>(series, limit.negate(), limit);
        assertNumEquals(doubles.one(), new PearsonCorrelationIndicator(wide, y, 2).getValue(1), 1e-12);
    }

    @Test
    public void scanRecoversWhenRawCorrelationExceedsOne() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        BarSeries other = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        var x = new FixedIndicator<>(series, numOf(1), numOf(1.0001));
        var y = new FixedIndicator<>(other, numOf(10_000_000), numOf(10_001_000));
        Num result = new PearsonCorrelationIndicator(x, y, 2).getValue(1);
        assertNumEquals(numFactory.one(), result, 1e-12);
        assertTrue(result.isLessThanOrEqual(numFactory.one()));
    }

    @Test
    public void firstScanOutsideBoundsDoesNotSeedTheNextWindow() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4).build();
        BarSeries other = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4).build();
        var x = new FixedIndicator<>(series, numOf(1.00002), numOf(1.00015), numOf(1.00028), numOf(1.00005));
        Num[] values = { numOf(-10_000), numOf(-11_000.1), numOf(-12_000), numOf(-10_230.95) };
        var rolling = new PearsonCorrelationIndicator(x, new FixedIndicator<>(series, values), 3);
        var scan = new PearsonCorrelationIndicator(x, new FixedIndicator<>(other, values), 3);
        assertNumEquals(scan.getValue(2), rolling.getValue(2), 1e-12);
        assertNumEquals(scan.getValue(3), rolling.getValue(3), 1e-12);
    }

    @Test
    public void centeredRecoveryBoundsResidualRounding() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        var x = new FixedIndicator<>(series, numOf(1e100), numOf(4e100));
        for (int sign : new int[] { 1, -1 }) {
            var y = new FixedIndicator<>(series, numOf(sign * 1e100), numOf(sign * 19e100));
            Num result = new PearsonCorrelationIndicator(x, y, 2).getValue(1);
            assertNumEquals(numOf(sign), result, 1e-12);
            assertTrue(result.abs().isLessThanOrEqual(numFactory.one()));
        }
    }

    @Test
    public void rollingCorrelationBelowMinusOneRecoversTheImperfectFit() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(0, 1, 2, 3, 4).build();
        BarSeries other = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(0, 1, 2, 3, 4).build();
        var x = new FixedIndicator<>(series, numOf(3.75), numOf(1), numOf(1.0002), numOf(1.0004), numOf(1.00017));
        Num[] values = { numOf(-1000), numOf(-10_000), numOf(-11_000.1), numOf(-12_000), numOf(-10_850.12) };
        var y = new FixedIndicator<>(series, values);
        var correlation = new PearsonCorrelationIndicator(x, y, 3);
        correlation.getValue(2);
        // The middle observation is 0.1 off the line. Clipping to -1 would hide this.
        assertNumEquals(numOf(-1 / Math.sqrt(1 + 0.1 * 0.1 / 3_000_000)), correlation.getValue(3), 1e-12);
        // The next window must not inherit the rounding error from that update.
        var scan = new PearsonCorrelationIndicator(x, new FixedIndicator<>(other, values), 3);
        assertNumEquals(scan.getValue(4), correlation.getValue(4), 1e-12);
    }

    @Test
    public void centeringPreservesEqualSpacingBetweenAdjacentDoubles() {
        NumFactory doubles = DoubleNumFactory.getInstance();
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(doubles).withData(1, 2, 3).build();
        BarSeries other = new MockBarSeriesBuilder().withNumFactory(doubles).withData(1, 2, 3).build();
        double gap = Math.ulp(3.0);
        var x = new FixedIndicator<>(series, doubles.numOf(3 + 3 * gap), doubles.numOf(3 + 4 * gap),
                doubles.numOf(3 + 5 * gap));
        var y = new FixedIndicator<>(other, doubles.zero(), doubles.one(), doubles.zero());

        assertNumEquals(doubles.zero(), new PearsonCorrelationIndicator(x, y, 3).getValue(2), 1e-12);
    }

    @Test
    public void covarianceCancellationDoesNotCorrelateOrthogonalInputs() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3).build();
        BarSeries other = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3).build();
        // Centered inputs are proportional to [-1, 0, 1] and [1, -2, 1].
        var x = new FixedIndicator<>(series, numOf(99_996_001), numOf(100_000_001), numOf(100_004_001));
        var y = new FixedIndicator<>(other, numOf(100_004_001), numOf(99_992_001), numOf(100_004_001));

        assertNumEquals(numFactory.zero(), new PearsonCorrelationIndicator(x, y, 3).getValue(2), 1e-12);
    }

    @Test
    public void warmUpKeepsImplicitZerosWhenSquaredInputsUnderflow() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        var x = new FixedIndicator<>(series, numOf(1e-162), numOf(2e-162));
        for (double scale : new double[] { 1e-162, 1e100 }) {
            var y = new FixedIndicator<>(series, numOf(2 * scale), numOf(scale));
            // [1, 2, 0] and [2, 1, 0] have correlation 1/2 at any positive scale.
            assertNumEquals(numOf(0.5), new PearsonCorrelationIndicator(x, y, 3).getValue(1), 1e-12);
        }
    }

    @Test
    public void closelySpacedValuesRemainCorrelatedWhenTheVarianceProductUnderflows() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        BarSeries other = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        double scale = 1e-80;
        var x = new FixedIndicator<>(series, numOf(scale), numOf(scale * (1 + 5e-8)));
        var y = new FixedIndicator<>(other, numOf(scale), numOf(scale * (1 + 2.5e-8)));

        assertNumEquals(numFactory.one(), new PearsonCorrelationIndicator(x, y, 2).getValue(1), 1e-12);
    }

    @Test
    public void expiringALargeValueDoesNotAmplifyRoundingInTinyWindows() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3).build();
        double scale = 1e-100;
        Num large = numOf(10000 * scale);
        Num low = numOf(scale);
        Num high = numOf(3 * scale);
        var flat = new FixedIndicator<>(series, large, low, low);
        var constant = new PearsonCorrelationIndicator(flat, flat, 2);
        assertNumEquals(numFactory.one(), constant.getValue(1), 1e-12);
        assertTrue(constant.getValue(2).isNaN());

        var x = new FixedIndicator<>(series, large, low, high);
        var y = new FixedIndicator<>(series, large, high, low);
        var reversed = new PearsonCorrelationIndicator(x, y, 2);
        assertNumEquals(numFactory.one(), reversed.getValue(1), 1e-12);
        assertNumEquals(numFactory.minusOne(), reversed.getValue(2), 1e-12);
    }

    @Test
    public void correlationSurvivesOverflowAndUnderflowOfTheVarianceProduct() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3).build();
        BarSeries other = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3).build();
        for (double scale : new double[] { 1, 1e100, 1e-100, 1.4e-81 }) {
            Num low = numOf(scale);
            Num high = numOf(3 * scale);
            var x = new MockIndicator(series, 0, low, high, low);
            var y = new MockIndicator(series, 0, high, low, high);
            var rolling = new PearsonCorrelationIndicator(x, y, 2);
            var scanned = new PearsonCorrelationIndicator(x, new MockIndicator(other, 0, low, high, low), 2);

            for (int index = 1; index <= 2; index++) {
                assertNumEquals(numFactory.minusOne(), rolling.getValue(index), 1e-12);
                assertNumEquals(numFactory.one(), scanned.getValue(index), 1e-12);
            }
            var constant = new MockIndicator(series, 0, low, low, low);
            assertTrue(new PearsonCorrelationIndicator(x, constant, 2).getValue(1).isNaN());
        }
    }

    @Test
    public void expirationOfLargeValuesRebuildsAllRollingSums() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5, 6).build();
        for (int sign : new int[] { 1, -1 }) {
            Indicator<Num> large = new FixedIndicator<>(series, numOf(sign * 1e100), numOf(sign * 1e100), numOf(sign),
                    numOf(sign * 2), numOf(sign * 3), numOf(sign * 4));
            Indicator<Num> small = new FixedIndicator<>(series, numOf(1), numOf(1), numOf(1), numOf(2), numOf(3),
                    numOf(4));
            for (boolean swapped : new boolean[] { false, true }) {
                PearsonCorrelationIndicator correlation = swapped ? new PearsonCorrelationIndicator(small, large, 3)
                        : new PearsonCorrelationIndicator(large, small, 3);
                assertTrue(correlation.getValue(2).isNaN());
                assertNumEquals(numOf(-0.5 * sign), correlation.getValue(3), 1e-12);
                assertNumEquals(numOf(sign), correlation.getValue(4), 1e-12);
                assertNumEquals(numOf(sign), correlation.getValue(5), 1e-12);
            }
        }
    }

    @Test
    public void expirationWithNonzeroRoundedResidualRebuildsTheWindow() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5, 6).build();
        Indicator<Num> x = new FixedIndicator<>(series, numOf(1e8), numOf(1e8), numOf(6), numOf(5), numOf(4), numOf(3));
        Indicator<Num> y = new FixedIndicator<>(series, numOf(1), numOf(1), numOf(6), numOf(5), numOf(4), numOf(3));
        PearsonCorrelationIndicator correlation = new PearsonCorrelationIndicator(x, y, 3);

        correlation.getValue(2);
        correlation.getValue(3);
        assertNumEquals(numFactory.one(), correlation.getValue(4), 1e-12);
        assertNumEquals(numFactory.one(), correlation.getValue(5), 1e-12);
    }

    @Test
    public void signedAdditionCancellationRebuildsTheWindow() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5).build();
        Indicator<Num> x = new FixedIndicator<>(series, numOf(1), numOf(1e20), numOf(-1e20), numOf(1), numOf(2));
        Indicator<Num> y = new FixedIndicator<>(series, numOf(1), numOf(1), numOf(1), numOf(2), numOf(3));
        PearsonCorrelationIndicator correlation = new PearsonCorrelationIndicator(x, y, 3);

        assertTrue(correlation.getValue(2).isNaN());
        Num scaled = correlation.getValue(3).multipliedBy(numOf(1e20));
        assertNumEquals(numFactory.one().dividedBy(numOf(3).sqrt()), scaled, 1e-12);
    }

    @Test
    public void signedProductCancellationRebuildsTheWindow() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3, 4, 5, 6).build();
        Indicator<Num> x = new FixedIndicator<>(series, numOf(1), numOf(1e20), numOf(-1e20), numOf(100), numOf(99),
                numOf(100));
        Indicator<Num> y = new FixedIndicator<>(series, numOf(1), numOf(1), numOf(1), numOf(1), numOf(-1), numOf(0));
        PearsonCorrelationIndicator correlation = new PearsonCorrelationIndicator(x, y, 4);

        assertTrue(correlation.getValue(3).isNaN());
        Num scaled = correlation.getValue(4).multipliedBy(numOf(1e20));
        assertNumEquals(numOf(-394).dividedBy(numOf(96).sqrt()), scaled, 1e-12);
    }

    @Test
    public void exactIntegerCancellationRetainsTheSequentialFastPath() {
        int barCount = 19;
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(new double[21]).build();
        Num[] values = new Num[21];
        for (int i = 0; i < values.length; i++) {
            values[i] = numOf(i % 2 == 0 ? 1 : -1);
        }
        CountingIndicator source = new CountingIndicator(series, values);
        PearsonCorrelationIndicator correlation = new PearsonCorrelationIndicator(source, source, barCount);

        correlation.getValue(18);
        source.resetReadCount();
        assertNumEquals(numFactory.one(), correlation.getValue(19), 1e-12);
        assertTrue(source.readCount() <= 4, "An exact sequential update rescanned the window");
    }

    @Test
    public void historicalReplacementAndExpirationUpdateCorrelation() {
        var series = (BaseBarSeries) new MockBarSeriesBuilder().withNumFactory(numFactory)
                .withData(1, 2, 3, 4, 5, 6)
                .build();
        var x = new ClosePriceIndicator(series);
        var y = new FixedIndicator<Num>(series, numOf(1), numOf(2), numOf(3), numOf(4), numOf(5), numOf(6));
        var correlation = new PearsonCorrelationIndicator(x, y, 3);
        for (int i = 0; i <= 3; i++) {
            correlation.getValue(i);
        }
        var old = series.getBar(1);
        series.replaceBar(1,
                series.barBuilder()
                        .timePeriod(old.getTimePeriod())
                        .endTime(old.getEndTime())
                        .openPrice(20)
                        .highPrice(20)
                        .lowPrice(20)
                        .closePrice(20)
                        .volume(old.getVolume())
                        .build());

        assertNumEquals(-16 / Math.sqrt(364), correlation.getValue(3));
        assertNumEquals(1, correlation.getValue(4));
    }

    /**
     * Verifies that the correlation normalizes by the number of values actually
     * iterated when bar eviction leaves fewer retained bars than the requested
     * window. The four retained pairs (1,1), (2,2), (3,1), (4,2) have the known
     * exact correlation 1/&radic;5 &asymp; 0.447214.
     */
    @Test
    public void normalizesByRetainedWindowSizeAfterEviction() {
        TraceTestLogger capture = new TraceTestLogger();
        capture.open();
        try {
            BarSeries pruned = new MockBarSeriesBuilder().withNumFactory(numFactory)
                    .withData(9, 9, 9, 9, 9, 9, 1, 2, 3, 4)
                    .withMaxBarCount(4)
                    .build();
            var x = new ClosePriceIndicator(pruned);
            var y = new FixedIndicator<Num>(pruned, numOf(7), numOf(7), numOf(7), numOf(7), numOf(7), numOf(7),
                    numOf(1), numOf(2), numOf(1), numOf(2));

            var coef = new PearsonCorrelationIndicator(x, y, 6);

            // Retained pairs at indices 6..9: (1,1), (2,2), (3,1), (4,2) -> r = 1/sqrt(5)
            assertNumEquals(numFactory.numOf(1).dividedBy(numFactory.numOf(5).sqrt()), coef.getValue(9));
        } finally {
            capture.close();
        }
    }

    @Test
    public void changingAnInputDuringRecoveryMakesTheResultTransient() {
        assertTransientUpdate(-1, false, false);
        assertTransientUpdate(0, false, false);
        assertTransientUpdate(0, true, false);
        assertTransientUpdate(1, false, false);
        assertTransientUpdate(1, true, false);
        assertTransientUpdate(1, false, true);
    }

    private void assertTransientUpdate(int sharedIndex, boolean swapInputs, boolean sameSeries) {
        BarSeries first = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        BarSeries second = new ConcurrentBarSeriesBuilder().withNumFactory(numFactory).build();
        for (int value = 1; value <= 2; value++) {
            second.barBuilder()
                    .timePeriod(Duration.ofSeconds(1))
                    .endTime(Instant.ofEpochSecond(value))
                    .openPrice(value)
                    .highPrice(value)
                    .lowPrice(value)
                    .closePrice(value)
                    .volume(1)
                    .add();
        }
        ConcurrentBarSeries writer = new ConcurrentBarSeriesBuilder().withNumFactory(numFactory).build();
        boolean deferPublication = sharedIndex >= 0;
        if (deferPublication) {
            writer.addBar(second.getBar(sharedIndex));
        }
        var x = new FixedIndicator<>(sameSeries ? second : first, numOf(1e-80), numOf(1e-80 * (1 + 5e-8)));
        var y = new ClosePriceIndicator(second) {
            private int lastBarReads;

            @Override
            public Num getValue(int index) {
                Num close = super.getValue(index);
                // Change the close between the two centered passes. A same-series
                // read also tries the rolling update before falling back.
                if (index == 1 && ++lastBarReads == (sameSeries ? 4 : 3)) {
                    if (deferPublication) {
                        writer.addPrice(sharedIndex == 0 ? numFactory.numOf("2e31") : numFactory.three());
                    } else {
                        second.addPrice(numFactory.three());
                    }
                }
                return close;
            }
        };
        PearsonCorrelationIndicator correlation = swapInputs ? new PearsonCorrelationIndicator(y, x, 2)
                : new PearsonCorrelationIndicator(x, y, 2);

        if (deferPublication) {
            // The writer notifies the other series only after releasing its lease.
            writer.withWriteLock(() -> assertTrue(correlation.getValue(1).isNaN()));
        } else {
            assertTrue(correlation.getValue(1).isNaN());
        }
        assertNumEquals(numOf(sharedIndex == 0 ? -1 : 1), correlation.getValue(1), 1e-12);
    }

    @Test
    public void sharedHistoricalEditCanLeaveTheSumOfPriceChangesUnchanged() {
        ConcurrentBarSeries first = new ConcurrentBarSeriesBuilder().withNumFactory(numFactory).build();
        ConcurrentBarSeries second = new ConcurrentBarSeriesBuilder().withNumFactory(numFactory).build();
        ConcurrentBarSeries writer = new ConcurrentBarSeriesBuilder().withNumFactory(numFactory).build();
        for (int value : new int[] { 1, 2, 4 }) {
            first.barBuilder()
                    .timePeriod(Duration.ofSeconds(1))
                    .endTime(Instant.ofEpochSecond(value))
                    .closePrice(value)
                    .add();
            second.addBar(first.getLastBar());
        }
        writer.addBar(first.getBar(0));
        var prices = new ClosePriceIndicator(first) {
            @Override
            public Num getValue(int index) {
                return super.getValue(index).plus(numOf(100_000_000));
            }
        };
        var changes = new ClosePriceIndicator(second) {
            private int firstBarReads;

            @Override
            public Num getValue(int index) {
                // The covariance pass has read the old price. Changing it here
                // moves the differences from [1, 1, 2] to [3, -1, 2].
                if (index == 0 && ++firstBarReads == 4) {
                    writer.addPrice(numFactory.three());
                }
                return index == 0 ? super.getValue(0) : super.getValue(index).minus(super.getValue(index - 1));
            }
        };
        var correlation = new PearsonCorrelationIndicator(prices, changes, 3);
        writer.withWriteLock(() -> assertThrows(CachedIndicator.TransientValueException.class,
                () -> CachedIndicator.readNonTransient(correlation::getValue, 2)));
        assertNumEquals(numOf(9).dividedBy(numOf(156).sqrt()), correlation.getValue(2), 1e-12);
    }

    @Test
    public void detectsChangesToAnIndirectSeriesInBothScanPaths() {
        for (boolean recovery : new boolean[] { false, true }) {
            BarSeries first = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
            BarSeries other = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
            var source = new ClosePriceIndicator(other);
            var dependent = new ClosePriceIndicator(first) {
                private int lastBarReads;

                @Override
                public List<Indicator<?>> getDependencies() {
                    return List.of(source);
                }

                @Override
                public Num getValue(int index) {
                    Num value = source.getValue(index);
                    if (index == 1 && ++lastBarReads == (recovery ? 3 : 1)) {
                        other.addPrice(numFactory.three());
                    }
                    return value;
                }
            };
            Num high = recovery ? numOf(1 + 5e-8) : numFactory.two();
            var values = new FixedIndicator<>(first, numFactory.one(), high);
            var coefficient = new PearsonCorrelationIndicator(values, dependent, 2);

            assertTrue(coefficient.getValue(1).isNaN());
            assertNumEquals(numFactory.one(), coefficient.getValue(1), 1e-12);
        }
    }

    @Test
    public void appendingBeyondTheHistoricalWindowKeepsItsResult() {
        BarSeries first = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3).build();
        BarSeries second = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2, 3).build();
        var source = new ClosePriceIndicator(second) {
            @Override
            public Num getValue(int index) {
                if (index == 1 && second.getEndIndex() == 2) {
                    second.barBuilder()
                            .timePeriod(Duration.ofSeconds(1))
                            .endTime(second.getLastBar().getEndTime().plusSeconds(1))
                            .closePrice(4)
                            .add();
                }
                return super.getValue(index);
            }
        };
        var correlation = new PearsonCorrelationIndicator(new ClosePriceIndicator(first), source, 2);

        assertNumEquals(numFactory.one(), correlation.getValue(1), 1e-12);
    }

    @Test
    public void clearBetweenTheDependencySnapshotAndLastBarReadIsTransient() {
        NumFactory decimals = DecimalNumFactory.getInstance();
        BarSeries first = new MockBarSeriesBuilder().withNumFactory(decimals).withData(1, 2).build();
        AtomicBoolean clearOnCapture = new AtomicBoolean();
        BarSeries second = new BaseBarSeries("cleared", first.getBarData()) {
            @Override
            public Bar getBar(int index) {
                if (clearOnCapture.getAndSet(false)) {
                    clear();
                }
                return super.getBar(index);
            }
        };
        var source = new ClosePriceIndicator(second) {
            private boolean armed;

            @Override
            public Num getValue(int index) {
                Num value = super.getValue(index);
                if (index == 1 && !armed) {
                    armed = true;
                    clearOnCapture.set(true);
                }
                return value;
            }
        };
        var correlation = new PearsonCorrelationIndicator(new ClosePriceIndicator(first), source, 2);

        assertTrue(correlation.getValue(1).isNaN());
        assertTrue(second.isEmpty());
        first.getBarData().forEach(second::addBar);
        assertNumEquals(decimals.one(), correlation.getValue(1), 1e-12);
    }

    @Test
    public void missingInputOnUnchangedSeriesStillThrows() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1, 2).build();
        var incomplete = new FixedIndicator<>(series, numFactory.one());
        var correlation = new PearsonCorrelationIndicator(new ClosePriceIndicator(series), incomplete, 2);

        assertThrows(IndexOutOfBoundsException.class, () -> correlation.getValue(1));
    }

    @Test
    public void aMissingPairedObservationCannotBeReplacedByTheFirstRetainedBar() {
        BarSeries first = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1e100, 2e100, 3e100).build();
        BarSeries second = new MockBarSeriesBuilder().withNumFactory(numFactory).withData(1e100, 2e100, 3e100).build();
        second.setMaximumBarCount(2);
        var coefficient = new PearsonCorrelationIndicator(new ClosePriceIndicator(first),
                new ClosePriceIndicator(second), 3);

        assertTrue(coefficient.getValue(2).isNaN());
    }

    @Test
    public void acceptsAlignedInputsFromSeparateSeries() {
        BarSeries xSeries = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        BarSeries ySeries = new MockBarSeriesBuilder().withNumFactory(numFactory).build();
        var now = Instant.now();
        for (int j = 0; j < 5; j++) {
            xSeries.barBuilder().endTime(now.minusSeconds(2L * (4 - j))).closePrice(2 * (j + 1)).add();
            ySeries.barBuilder().endTime(now.minusSeconds(2L * (4 - j))).closePrice(5 * (j + 1)).add();
        }

        var coef = new PearsonCorrelationIndicator(new ClosePriceIndicator(xSeries), new ClosePriceIndicator(ySeries),
                5);

        // Perfectly linear pairs (2,5), (4,10), (6,15), (8,20), (10,25) -> r = 1
        assertNumEquals(1, coef.getValue(4));
    }

    private static final class CountingIndicator extends FixedIndicator<Num> {

        private int readCount;

        private CountingIndicator(BarSeries series, Num... values) {
            super(series, values);
        }

        @Override
        public Num getValue(int index) {
            readCount++;
            return super.getValue(index);
        }

        private int readCount() {
            return readCount;
        }

        private void resetReadCount() {
            readCount = 0;
        }
    }
}
