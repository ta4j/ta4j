/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.num;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertIndicatorNotEquals;
import static org.ta4j.core.TestUtils.assertNumEquals;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseBarSeriesBuilder;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.RSIIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Timeout;
import java.util.concurrent.TimeUnit;

public class DecimalNumTest {

    private static final int NUMBARS = 10000;

    // 120 digit precision
    private static final String SUPER_PRECISION_STRING = "1.234567890" + // 10
            "1234567890" + // 20
            "1234567890" + // 30
            "1234567890" + // 40
            "1234567890" + // 50
            "1234567890" + // 60
            "1234567890" + // 70
            "1234567890" + // 80
            "1234567890" + // 90
            "1234567890" + // 100
            "1234567890" + // 110
            "1234567890"; // 120
    // 120 digit precision
    private static final String SUPER_PRECISION_LARGE_STRING = "1234567890" + // 10
            "1234567890" + // 20
            "1234567890" + // 30
            "1234567890" + // 40
            "1234567890" + // 50
            "1234567890" + // 60
            "1234567890" + // 70
            "1234567890" + // 80
            "1234567890" + // 90
            "1234567890" + // 100
            "1234567890" + // 110
            "1234567890"; // 120
    private static final Num FIRST_SUPER_PRECISION_NUM = DecimalNum.valueOf(SUPER_PRECISION_STRING);

    // override the auto-precision based on length of SUPER_PRECISION_STRING by
    // passing a precision to valueOf()
    private final NumFactory superPrecisionFunc = DecimalNumFactory.getInstance(256);
    // auto-set precision based on length of SUPER_PRECISION_STRING (120)
    private final NumFactory precisionFunc = DecimalNumFactory.getInstance(120);
    private final NumFactory precision32Func = DecimalNumFactory.getInstance(32);
    private final NumFactory doubleFunc = DoubleNumFactory.getInstance();
    private final NumFactory lowPrecisionFunc = DecimalNumFactory.getInstance(3);

    private BarSeries superPrecisionSeries;
    private BarSeries precisionSeries;
    private BarSeries precision32Series;
    private BarSeries doubleSeries;
    private BarSeries lowPrecisionSeries;

    private Indicator<Num> superPrecisionIndicator;
    private Indicator<Num> precisionIndicator;
    private Indicator<Num> precision32Indicator;
    private Indicator<Num> doubleIndicator;
    private Indicator<Num> lowPrecisionIndicator;

    @Test
    public void floorAndCeilingPreserveLargeValuesAndContext() {
        MathContext context = new MathContext(50);
        DecimalNum positive = DecimalNum.valueOf(new BigDecimal("123456789012345678901234567890.9"), context);
        DecimalNum negative = DecimalNum.valueOf(new BigDecimal("-123456789012345678901234567890.9"), context);

        DecimalNum positiveFloor = (DecimalNum) positive.floor();
        DecimalNum negativeFloor = (DecimalNum) negative.floor();
        assertEquals(new BigDecimal("123456789012345678901234567890"), positiveFloor.getDelegate());
        assertEquals(new BigDecimal("123456789012345678901234567891"), positive.ceil().bigDecimalValue());
        assertEquals(new BigDecimal("-123456789012345678901234567891"), negativeFloor.getDelegate());
        assertEquals(new BigDecimal("-123456789012345678901234567890"), negative.ceil().bigDecimalValue());
        assertEquals(context, positiveFloor.getMathContext());
        assertEquals(context, negativeFloor.getMathContext());
    }

    @Test
    public void testPowNaNExponentReturnsNaN() {
        final Num x = DecimalNum.valueOf(2);
        assertTrue(x.pow(NaN.NaN).isNaN());
    }

    @Test
    public void testPowNegativeBaseFractionalExponentReturnsNaN() {
        final Num x = DecimalNum.valueOf(-4);
        final Num n = DecimalNum.valueOf(0.5);
        assertTrue(x.pow(n).isNaN());
    }

    @Test
    public void testPowZeroBaseNegativeExponentReturnsNaN() {
        final Num zero = DecimalNum.valueOf(0);
        final Num n = DecimalNum.valueOf(-0.5);
        assertTrue(zero.pow(n).isNaN());
    }

    @Test
    public void testPowPrimitiveNaNOrInfiniteExponentReturnsNaN() {
        final Num x = DecimalNum.valueOf(2);
        assertTrue(x.pow(DoubleNum.valueOf(Double.NaN)).isNaN());
        assertTrue(x.pow(DoubleNum.valueOf(Double.POSITIVE_INFINITY)).isNaN());
    }

    @Test
    public void testPowNegativeBaseNegativeFractionalExponentAtUnlimitedPrecisionReturnsNaN() {
        final Num x = DecimalNum.valueOf(BigDecimal.valueOf(-4), MathContext.UNLIMITED);
        final Num n = DecimalNum.valueOf(BigDecimal.valueOf(-2.5), MathContext.UNLIMITED);
        assertTrue(x.pow(n).isNaN());
    }

    @Test
    public void testPowNegativeWholeExponentAtUnlimitedPrecisionReturnsReciprocal() {
        final Num two = DecimalNum.valueOf(BigDecimal.valueOf(2), MathContext.UNLIMITED);
        final Num minusOne = DecimalNum.valueOf(BigDecimal.valueOf(-1), MathContext.UNLIMITED);
        final Num minusTwo = DecimalNum.valueOf(BigDecimal.valueOf(-2), MathContext.UNLIMITED);

        assertEquals(0, new BigDecimal("0.5").compareTo(new BigDecimal(two.pow(minusOne).toString())));
        assertEquals(0, new BigDecimal("0.25").compareTo(new BigDecimal(two.pow(minusTwo).toString())));
        // 1/3 does not terminate; the reciprocal is rounded instead of throwing
        final Num three = DecimalNum.valueOf(BigDecimal.valueOf(3), MathContext.UNLIMITED);
        assertTrue(!three.pow(minusOne).isNaN());
    }

    @Test
    public void testPowOverflowExponentReturnsNaN() {
        final Num two = DecimalNum.valueOf("2");
        assertTrue(two.pow(DecimalNum.valueOf(SUPER_PRECISION_LARGE_STRING)).isNaN());
        assertTrue(two.pow(1_000_000_000).isNaN());
        assertTrue(DecimalNum.valueOf("0").pow(-1).isNaN());
    }

    @Test
    public void testRemainderByZeroReturnsNaN() {
        assertTrue(DecimalNum.valueOf("5").remainder(DecimalNum.valueOf("0")).isNaN());
    }

    @Test
    public void testFactoryNumOfNonFiniteReturnsNaN() {
        NumFactory factory = DecimalNumFactory.getInstance();
        assertTrue(factory.numOf(Double.NaN).isNaN());
        assertTrue(factory.numOf(Double.POSITIVE_INFINITY).isNaN());
        assertTrue(factory.numOf(Float.NEGATIVE_INFINITY).isNaN());
    }

    @Test
    public void testPowLargeBase() {
        final Num x = DecimalNum.valueOf(SUPER_PRECISION_STRING);
        final Num n = DecimalNum.valueOf("512");
        final Num result = x.pow(n);
        assertNumEquals(DecimalNum.valueOf(
                "71724632698264595311439425390811606219342673848.4006139819755840062853530122432564321605895163413448768150879157699962725"),
                result);
        assertEquals(120, ((BigDecimal) result.getDelegate()).precision());
        assertEquals(120, ((DecimalNum) result).getMathContext().getPrecision());
    }

    @Test
    @Timeout(value = 2000, unit = TimeUnit.MILLISECONDS)
    public void testPowLargeFractionalExponentStaysWithinPrecision() {
        // Annualizing a short span raises a return to about 1/years; the whole part of
        // that exponent must be computed at the working precision, not exactly.
        final Num x = precision32Func.numOf("1.01");
        final Num result = x.pow(precision32Func.numOf("262800.5"));
        final BigDecimal power = (BigDecimal) result.getDelegate();
        assertEquals(32, power.precision());
        // log10(1.01^262800.5) = 1135.6..., so the leading digit sits at 10^1135.
        assertEquals(1135, power.precision() - power.scale() - 1);
    }

    @Test
    public void testPowNegativeFractionalExponent() {
        final Num x = precision32Func.numOf("4");
        assertNumEquals(precision32Func.numOf("0.03125"), x.pow(precision32Func.numOf("-2.5")));
    }

    @Test
    public void testPowWholeNumExponentKeepsUnlimitedPrecisionExact() {
        final NumFactory unlimited = DecimalNumFactory.getInstance(MathContext.UNLIMITED);
        final BigDecimal base = new BigDecimal("1.23456789012345678901");
        final Num powered = unlimited.numOf(base).pow(unlimited.numOf(3));

        assertEquals(0, base.pow(3).compareTo((BigDecimal) powered.getDelegate()));
    }

    @Test
    public void decimalNumTest() {
        init();
        test();
    }

    private void init() {
        final Duration timePeriod = Duration.ofDays(1);
        Instant endTime = Instant.now();
        final double[] deltas = { 20.8, 30.1, -15.3, 10.2, -16.7, -9.8 };
        Num superPrecisionNum = FIRST_SUPER_PRECISION_NUM;
        this.superPrecisionSeries = new BaseBarSeriesBuilder().withName("superPrecision")
                .withNumFactory(this.superPrecisionFunc)
                .build();
        this.precisionSeries = new BaseBarSeriesBuilder().withName("precision")
                .withNumFactory(this.precisionFunc)
                .build();
        this.precision32Series = new BaseBarSeriesBuilder().withName("precision32")
                .withNumFactory(this.precision32Func)
                .build();
        this.doubleSeries = new BaseBarSeriesBuilder().withName("double").withNumFactory(this.doubleFunc).build();
        this.lowPrecisionSeries = new BaseBarSeriesBuilder().withName("lowPrecision")
                .withNumFactory(this.lowPrecisionFunc)
                .build();

        for (int i = 0; i < NUMBARS; i++) {
            this.superPrecisionSeries.barBuilder()
                    .timePeriod(Duration.ofDays(1))
                    .endTime(endTime)
                    .openPrice(superPrecisionNum.toString())
                    .closePrice(superPrecisionNum.toString())
                    .highPrice(superPrecisionNum.toString())
                    .lowPrice(superPrecisionNum.toString())
                    .volume("0")
                    .amount("0")
                    .trades("0")
                    .add();
            this.precisionSeries.barBuilder()
                    .timePeriod(Duration.ofDays(1))
                    .endTime(endTime)
                    .openPrice(superPrecisionNum.toString())
                    .closePrice(superPrecisionNum.toString())
                    .highPrice(superPrecisionNum.toString())
                    .lowPrice(superPrecisionNum.toString())
                    .amount("0")
                    .volume("0")
                    .trades("0")
                    .add();
            this.precision32Series.barBuilder()
                    .timePeriod(Duration.ofDays(1))
                    .endTime(endTime)
                    .openPrice(superPrecisionNum.toString())
                    .closePrice(superPrecisionNum.toString())
                    .highPrice(superPrecisionNum.toString())
                    .lowPrice(superPrecisionNum.toString())
                    .amount("0")
                    .volume("0")
                    .trades("0")
                    .add();
            this.doubleSeries.barBuilder()
                    .timePeriod(Duration.ofDays(1))
                    .endTime(endTime)
                    .openPrice(superPrecisionNum.toString())
                    .closePrice(superPrecisionNum.toString())
                    .highPrice(superPrecisionNum.toString())
                    .lowPrice(superPrecisionNum.toString())
                    .amount("0")
                    .volume("0")
                    .trades("0")
                    .add();
            this.lowPrecisionSeries.barBuilder()
                    .timePeriod(Duration.ofDays(1))
                    .endTime(endTime)
                    .openPrice(superPrecisionNum.toString())
                    .closePrice(superPrecisionNum.toString())
                    .highPrice(superPrecisionNum.toString())
                    .lowPrice(superPrecisionNum.toString())
                    .amount("0")
                    .volume("0")
                    .trades("0")
                    .add();
            endTime = endTime.plus(timePeriod);
            superPrecisionNum = superPrecisionNum.plus(DecimalNum.valueOf(deltas[i % 6]));
        }

    }

    public void test() {
        final Num num = this.superPrecisionFunc.numOf(new BigDecimal(SUPER_PRECISION_STRING));
        // get the max precision from the MathContext
        assertEquals(256, ((DecimalNum) num).getMathContext().getPrecision());
        // get the auto precision from the delegate
        assertEquals(120, ((BigDecimal) num.getDelegate()).precision());

        assertEquals(120, ((BigDecimal) FIRST_SUPER_PRECISION_NUM.getDelegate()).precision());
        assertEquals(120, (((DecimalNum) FIRST_SUPER_PRECISION_NUM).getMathContext().getPrecision()));
        assertEquals(120, ((BigDecimal) this.superPrecisionSeries.getBar(0).getClosePrice().getDelegate()).precision());
        assertEquals(120, ((BigDecimal) this.precisionSeries.getBar(0).getClosePrice().getDelegate()).precision());
        assertEquals(17, (new BigDecimal(this.doubleSeries.getBar(0).getClosePrice().toString())).precision());
        assertEquals(3, (new BigDecimal(this.lowPrecisionSeries.getBar(0).getClosePrice().toString())).precision());

        assertNumEquals(DecimalNum.valueOf(
                "1.23456789012345678901234567890123456789012345678901234567890123456789012345678901234567890123456789012345678901234567890"),
                this.superPrecisionSeries.getBar(0).getClosePrice());
        assertNumEquals(DecimalNum.valueOf(
                "1.23456789012345678901234567890123456789012345678901234567890123456789012345678901234567890123456789012345678901234567890"),
                this.precisionSeries.getBar(0).getClosePrice());
        assertNumEquals(DecimalNum.valueOf("1.2345678901234567890123456789012"),
                this.precision32Series.getBar(0).getClosePrice());
        assertNumEquals(DecimalNum.valueOf("1.2345678901234567"),
                DecimalNum.valueOf(this.doubleSeries.getBar(0).getClosePrice().toString()));
        assertNumEquals(DecimalNum.valueOf("1.23"), this.lowPrecisionSeries.getBar(0).getClosePrice());

        final Indicator<Num> superPrecisionClose = new ClosePriceIndicator(this.superPrecisionSeries);
        final Indicator<Num> precisionClose = new ClosePriceIndicator(this.precisionSeries);
        final Indicator<Num> precision32Close = new ClosePriceIndicator(this.precision32Series);
        final Indicator<Num> doubleClose = new ClosePriceIndicator(this.doubleSeries);
        final Indicator<Num> lowPrecisionClose = new ClosePriceIndicator(this.lowPrecisionSeries);

        this.superPrecisionIndicator = new RSIIndicator(superPrecisionClose, 200);
        this.precisionIndicator = new RSIIndicator(precisionClose, 200);
        this.precision32Indicator = new RSIIndicator(precision32Close, 200);
        this.doubleIndicator = new RSIIndicator(doubleClose, 200);
        this.lowPrecisionIndicator = new RSIIndicator(lowPrecisionClose, 200);

        calculateSuperPrecision();
        calculatePrecision();
        calculatePrecision32();
        calculateDouble();
        calculateLowPrecision();

        // accuracies relative to SuperPrecision
        assertIndicatorEqualsAfterUnstablePeriod(this.superPrecisionIndicator, this.precisionIndicator,
                DecimalNum.valueOf(
                        "0.00000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000001"));
        assertIndicatorNotEquals(this.superPrecisionIndicator, this.precisionIndicator, DecimalNum.valueOf(
                "0.000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000001"));
        assertIndicatorEqualsAfterUnstablePeriod(this.superPrecisionIndicator, this.precision32Indicator,
                DecimalNum.valueOf("0.0000000000000000000000000001"));
        assertIndicatorNotEquals(this.superPrecisionIndicator, this.precision32Indicator,
                DecimalNum.valueOf("0.00000000000000000000000000001"));
        assertIndicatorEqualsAfterUnstablePeriod(this.superPrecisionIndicator, this.doubleIndicator,
                DecimalNum.valueOf("0.000000000001"));
        assertIndicatorNotEquals(this.superPrecisionIndicator, this.doubleIndicator,
                DecimalNum.valueOf("0.0000000000001"));
        assertIndicatorEqualsAfterUnstablePeriod(this.superPrecisionIndicator, this.lowPrecisionIndicator,
                DecimalNum.valueOf("4"));
        assertIndicatorNotEquals(this.superPrecisionIndicator, this.lowPrecisionIndicator, DecimalNum.valueOf("3.6"));
        // accuracies relative to Precision
        assertIndicatorEqualsAfterUnstablePeriod(this.precisionIndicator, this.precision32Indicator,
                DecimalNum.valueOf("0.0000000000000000000000000001"));
        assertIndicatorNotEquals(this.precisionIndicator, this.precision32Indicator,
                DecimalNum.valueOf("0.00000000000000000000000000001"));
        assertIndicatorEqualsAfterUnstablePeriod(this.precisionIndicator, this.doubleIndicator,
                DecimalNum.valueOf("0.000000000001"));
        assertIndicatorNotEquals(this.precisionIndicator, this.doubleIndicator, DecimalNum.valueOf("0.0000000000001"));
        assertIndicatorEqualsAfterUnstablePeriod(this.precisionIndicator, this.lowPrecisionIndicator,
                DecimalNum.valueOf("4"));
        assertIndicatorNotEquals(this.precisionIndicator, this.lowPrecisionIndicator, DecimalNum.valueOf("3.6"));
        // accuracies relative to Precision32
        assertIndicatorEqualsAfterUnstablePeriod(this.precision32Indicator, this.doubleIndicator,
                DecimalNum.valueOf("0.000000000001"));
        assertIndicatorNotEquals(this.precision32Indicator, this.doubleIndicator,
                DecimalNum.valueOf("0.0000000000001"));
        assertIndicatorEqualsAfterUnstablePeriod(this.precision32Indicator, this.lowPrecisionIndicator,
                DecimalNum.valueOf("4"));
        assertIndicatorNotEquals(this.precision32Indicator, this.lowPrecisionIndicator, DecimalNum.valueOf("3.6"));
        // accuracies relative to Double
        assertIndicatorEqualsAfterUnstablePeriod(this.doubleIndicator, this.lowPrecisionIndicator,
                DecimalNum.valueOf("4"));
        assertIndicatorNotEquals(this.doubleIndicator, this.lowPrecisionIndicator, DecimalNum.valueOf("3.6"));

        // This helps for doing a memory snapshot
        // Thread.sleep(1000000);
    }

    // use separate methods for each of these for memory/CPU profiling

    private void calculateSuperPrecision() {
        final Indicator<Num> indicator = this.superPrecisionIndicator;
        for (int i = indicator.getBarSeries().getBeginIndex(); i < indicator.getBarSeries().getEndIndex(); i++) {
            indicator.getValue(i);
        }
    }

    private void calculatePrecision() {
        final Indicator<Num> indicator = this.precisionIndicator;
        for (int i = indicator.getBarSeries().getBeginIndex(); i < indicator.getBarSeries().getEndIndex(); i++) {
            indicator.getValue(i);
        }
    }

    private void calculatePrecision32() {
        final Indicator<Num> indicator = this.precision32Indicator;
        for (int i = indicator.getBarSeries().getBeginIndex(); i < indicator.getBarSeries().getEndIndex(); i++) {
            indicator.getValue(i);
        }
    }

    private void calculateDouble() {
        final Indicator<Num> indicator = this.doubleIndicator;
        for (int i = indicator.getBarSeries().getBeginIndex(); i < indicator.getBarSeries().getEndIndex(); i++) {
            indicator.getValue(i);
        }
    }

    private void calculateLowPrecision() {
        final Indicator<Num> indicator = this.lowPrecisionIndicator;
        for (int i = indicator.getBarSeries().getBeginIndex(); i < indicator.getBarSeries().getEndIndex(); i++) {
            indicator.getValue(i);
        }
    }

    private void assertIndicatorEqualsAfterUnstablePeriod(Indicator<Num> expected, Indicator<Num> actual, Num delta) {
        int startIndex = Math.max(expected.getBarSeries().getBeginIndex(),
                Math.max(actual.getBarSeries().getBeginIndex(),
                        Math.max(expected.getCountOfUnstableBars(), actual.getCountOfUnstableBars())));
        int endIndex = Math.min(expected.getBarSeries().getEndIndex(), actual.getBarSeries().getEndIndex());

        for (int i = startIndex; i <= endIndex; i++) {
            Num expectedValue = expected.getValue(i);
            Num actualValue = actual.getValue(i);

            if (expectedValue.isNaN() || actualValue.isNaN()) {
                if (!(expectedValue.isNaN() && actualValue.isNaN())) {
                    throw new AssertionError(String.format("Failed at index %s: expected %s but actual was %s", i,
                            expectedValue, actualValue));
                }
                continue;
            }

            Num exp = DecimalNum.valueOf(expectedValue.toString());
            Num act = DecimalNum.valueOf(actualValue.toString());
            Num difference = exp.minus(act).abs();
            if (difference.isGreaterThan(delta)) {
                throw new AssertionError(
                        String.format("Failed at index %s: expected %s but actual was %s", i, exp, act));
            }
        }
    }

    @Test
    public void testValueOfForFloatNaNShouldThrowNumberFormatException() {
        assertThrows(NumberFormatException.class, () -> {
            DecimalNum.valueOf(Float.NaN);
        });
    }

    @Test
    public void testValueOfForDoubleNaNShouldThrowNumberFormatException() {
        assertThrows(NumberFormatException.class, () -> {
            DecimalNum.valueOf(Double.NaN);
        });
    }

    @Test
    public void testEqualsDecimalNumWithDoubleNum() {
        final DoubleNum doubleNum = DoubleNum.valueOf(3.0);
        final DecimalNum decimalNum = DecimalNum.valueOf(3.0);

        assertNotEquals(decimalNum, doubleNum);
    }

    @Test
    public void testEqualsHashCodeContractAcrossScales() {
        final DecimalNum num1 = DecimalNum.valueOf("1.0");
        final DecimalNum num2 = DecimalNum.valueOf("1.00");

        assertEquals(num1, num2);
        assertEquals(num1.hashCode(), num2.hashCode());
    }

    @Test
    public void testHashSetLookupAcrossScales() {
        final HashSet<DecimalNum> nums = new HashSet<>();
        nums.add(DecimalNum.valueOf("1.0"));

        assertTrue(nums.contains(DecimalNum.valueOf("1.00")));
    }

    @Test
    public void testZeroEquals() {
        final Num num1 = DecimalNum.valueOf(-0.0);
        final Num num2 = DecimalNum.valueOf(0.0);

        assertTrue(num1.isEqual(num2));
    }

    @Test
    public void testExpZero() {
        final Num zero = DecimalNum.valueOf(0);
        final Num result = zero.exp();
        assertNumEquals(1, result);
    }

    @Test
    public void testExpOne() {
        final Num one = DecimalNum.valueOf(1);
        final Num result = one.exp();
        // e = 2.718281828459045 (correctly rounded to 16 digits)
        assertNumEquals("2.718281828459045", result);
    }

    @Test
    public void testExpNegativeOne() {
        final Num negOne = DecimalNum.valueOf(-1);
        final Num result = negOne.exp();
        // e^-1 = 0.3678794411714423 (correctly rounded to 16 digits)
        assertNumEquals("0.3678794411714423", result);
    }

    @Test
    public void testExpTwo() {
        final Num two = DecimalNum.valueOf(2);
        final Num result = two.exp();
        // e^2 = 7.389056098930650 (correctly rounded to 16 digits)
        assertNumEquals("7.389056098930650", result);
    }

    @Test
    public void testExpHighPrecision() {
        final NumFactory highPrecisionFactory = DecimalNumFactory.getInstance(40);
        final Num one = highPrecisionFactory.one();
        final Num result = one.exp();
        // e with 40 digits precision
        assertNumEquals("2.718281828459045235360287471352662497757", result);
    }

    @Test
    public void testExpSmallValue() {
        final Num small = DecimalNum.valueOf("0.1");
        final Num result = small.exp();
        // e^0.1 ≈ 1.1051709180756477
        assertNumEquals("1.1051709180756477", result);
    }

    @Test
    public void testSqrtSubnormalAndExactContexts() {
        // Subnormal number 4E-324 with RoundingMode.UNNECESSARY
        MathContext mcUnnecessary = new MathContext(16, java.math.RoundingMode.UNNECESSARY);
        Num subnormalNum = DecimalNum.valueOf("4E-324", mcUnnecessary);
        assertNumEquals(DecimalNum.valueOf("2E-162", mcUnnecessary), subnormalNum.sqrt());

        // Subnormal number 4E-324 with MathContext.UNLIMITED
        Num subnormalUnlimited = DecimalNum.valueOf("4E-324", MathContext.UNLIMITED);
        assertNumEquals(DecimalNum.valueOf("2E-162", MathContext.UNLIMITED), subnormalUnlimited.sqrt());

        // Non-exact square root with MathContext.UNLIMITED falls back to default
        // precision
        Num twoUnlimited = DecimalNum.valueOf("2", MathContext.UNLIMITED);
        assertNumEquals(DecimalNum.valueOf("1.414213562373095"), twoUnlimited.sqrt());

        // Exact square root with MathContext.UNLIMITED
        Num fourUnlimited = DecimalNum.valueOf("4", MathContext.UNLIMITED);
        assertNumEquals(DecimalNum.valueOf("2", MathContext.UNLIMITED), fourUnlimited.sqrt());
    }

    @Test
    public void testExpLargeValue() {
        final Num large = DecimalNum.valueOf(10);
        final Num result = large.exp();
        // e^10 = 22026.46579480672 (correctly rounded to 16 digits)
        assertNumEquals("22026.46579480672", result);
    }

    /**
     * Correctly rounded references (HALF_UP) from an independent decimal
     * implementation (Python {@code decimal}, {@code Context.ln}/{@code exp}).
     */
    @ParameterizedTest(name = "{1}({2}) at {0} digits")
    @CsvSource({ "16, log, 1000000, 13.81551055796427", "16, log, 1E-8, -18.42068074395237",
            "16, log, 1.0000001, 9.999999500000033E-8", "16, log, 0.9999999, -1.000000050000003E-7",
            "16, log, 1E+300, 690.7755278982137", "16, log, 1E-300, -690.7755278982137",
            "16, log, 0.5, -0.6931471805599453", "16, exp, -20, 2.061153622438558E-9",
            "16, exp, -40, 4.248354255291589E-18", "16, exp, -1, 0.3678794411714423", "16, exp, 20, 485165195.4097903",
            "16, exp, 700, 1.014232054735005E+304", "16, exp, -700, 9.859676543759771E-305",
            "16, exp, -1E-12, 0.9999999999990000", "40, log, 1000000, 13.81551055796427410410794872810618524561",
            "40, log, 1E-8, -18.42068074395236547214393163747491366081",
            "40, log, 1.0000001, 9.999999500000033333330833333533333316667E-8",
            "40, log, 0.9999999, -1.000000050000003333333583333353333335000E-7",
            "40, log, 1E+300, 690.7755278982137052053974364053092622803",
            "40, log, 1E-300, -690.7755278982137052053974364053092622803",
            "40, log, 0.5, -0.6931471805599453094172321214581765680755",
            "40, exp, -20, 2.061153622438557827965940380155820976376E-9",
            "40, exp, -40, 4.248354255291588995329234782858658017880E-18",
            "40, exp, -1, 0.3678794411714423215955237701614608674458",
            "40, exp, 20, 485165195.4097902779691068305415405586846",
            "40, exp, 700, 1.014232054735004509455329595231267615205E+304",
            "40, exp, -700, 9.859676543759770856705372947849465105116E-305",
            "40, exp, -1E-12, 0.9999999999990000000000004999999999998333" })
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    public void logAndExpAreCorrectlyRounded(int precision, String function, String argument, String expected) {
        final MathContext context = new MathContext(precision, RoundingMode.HALF_UP);
        final DecimalNum x = DecimalNum.valueOf(new BigDecimal(argument), context);

        final Num result = function.equals("log") ? x.log() : x.exp();

        assertEquals(0, new BigDecimal(expected).compareTo(((DecimalNum) result).getDelegate()),
                () -> function + "(" + argument + ") = " + result + ", expected " + expected);
        assertEquals(context, ((DecimalNum) result).getMathContext());
    }

    /**
     * The exact value rounded in the context's rounding mode, at 16 digits; the
     * references come from Python {@code decimal} at 416 digits, rounded in the
     * same mode. Tiny exponents keep the side of one their exact value lies on, and
     * values just beyond a representable one ({@code exp(1E-15)} is
     * {@code 1.000000000000001000000000000000500...}) round past it in the directed
     * modes.
     */
    @ParameterizedTest(name = "{1}({2}) rounded {0}")
    @CsvSource({ "CEILING, exp, 1E-100, 1.000000000000001", "FLOOR, exp, 1E-100, 1.000000000000000",
            "UP, exp, 1E-100, 1.000000000000001", "DOWN, exp, 1E-100, 1.000000000000000",
            "HALF_UP, exp, 1E-100, 1.000000000000000", "CEILING, exp, -1E-100, 1.000000000000000",
            "FLOOR, exp, -1E-100, 0.9999999999999999", "UP, exp, -1E-100, 1.000000000000000",
            "DOWN, exp, -1E-100, 0.9999999999999999", "HALF_UP, exp, -1E-100, 1.000000000000000",
            "CEILING, exp, 1E-15, 1.000000000000002", "FLOOR, exp, 1E-15, 1.000000000000001",
            "UP, exp, 1E-15, 1.000000000000002", "DOWN, exp, 1E-15, 1.000000000000001",
            "CEILING, exp, -1E-15, 0.9999999999999991", "FLOOR, exp, -1E-15, 0.9999999999999990",
            "UP, exp, -1E-15, 0.9999999999999991", "DOWN, exp, -1E-15, 0.9999999999999990",
            "CEILING, log, 1000000, 13.81551055796428", "FLOOR, log, 1000000, 13.81551055796427",
            "CEILING, log, 1E-8, -18.42068074395236", "FLOOR, log, 1E-8, -18.42068074395237",
            "CEILING, log, 1.0000001, 9.999999500000034E-8", "FLOOR, log, 1.0000001, 9.999999500000033E-8",
            "CEILING, log, 0.9999999, -1.000000050000003E-7", "FLOOR, log, 0.9999999, -1.000000050000004E-7",
            "CEILING, log, 1E+300, 690.7755278982138", "FLOOR, log, 1E+300, 690.7755278982137",
            "CEILING, log, 1E-300, -690.7755278982137", "FLOOR, log, 1E-300, -690.7755278982138",
            "CEILING, log, 0.5, -0.6931471805599453", "FLOOR, log, 0.5, -0.6931471805599454",
            "CEILING, exp, -20, 2.061153622438558E-9", "FLOOR, exp, -20, 2.061153622438557E-9",
            "CEILING, exp, -40, 4.248354255291589E-18", "FLOOR, exp, -40, 4.248354255291588E-18",
            "CEILING, exp, -1, 0.3678794411714424", "FLOOR, exp, -1, 0.3678794411714423",
            "CEILING, exp, 20, 485165195.4097903", "FLOOR, exp, 20, 485165195.4097902",
            "CEILING, exp, 700, 1.014232054735005E+304", "FLOOR, exp, 700, 1.014232054735004E+304",
            "CEILING, exp, -700, 9.859676543759771E-305", "FLOOR, exp, -700, 9.859676543759770E-305",
            "CEILING, exp, -1E-12, 0.9999999999990001", "FLOOR, exp, -1E-12, 0.9999999999990000" })
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    public void logAndExpRoundInTheContextRoundingMode(RoundingMode mode, String function, String argument,
            String expected) {
        final MathContext context = new MathContext(16, mode);
        final DecimalNum x = DecimalNum.valueOf(new BigDecimal(argument), context);

        final Num result = function.equals("log") ? x.log() : x.exp();

        assertEquals(0, new BigDecimal(expected).compareTo(((DecimalNum) result).getDelegate()),
                () -> function + "(" + argument + ") = " + result + ", expected " + expected);
        assertEquals(context, ((DecimalNum) result).getMathContext());
    }

    /**
     * {@code ln(1 + d)} lies just below {@code d}, so the directed modes see which
     * side of {@code d} it is on (references as above).
     */
    @ParameterizedTest(name = "log(1 + {1}) rounded {0}")
    @CsvSource({ "CEILING, 1E-100, 1.000000000000000E-100", "FLOOR, 1E-100, 9.999999999999999E-101",
            "UP, 1E-100, 1.000000000000000E-100", "DOWN, 1E-100, 9.999999999999999E-101",
            "HALF_UP, 1E-100, 1.000000000000000E-100", "CEILING, -1E-100, -1.000000000000000E-100",
            "FLOOR, -1E-100, -1.000000000000001E-100", "UP, -1E-100, -1.000000000000001E-100",
            "DOWN, -1E-100, -1.000000000000000E-100", "HALF_UP, -1E-100, -1.000000000000000E-100",
            "CEILING, 1E-15, 9.999999999999996E-16", "FLOOR, 1E-15, 9.999999999999995E-16",
            "UP, 1E-15, 9.999999999999996E-16", "DOWN, 1E-15, 9.999999999999995E-16",
            "CEILING, -1E-15, -1.000000000000000E-15", "FLOOR, -1E-15, -1.000000000000001E-15",
            "UP, -1E-15, -1.000000000000001E-15", "DOWN, -1E-15, -1.000000000000000E-15" })
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    public void logNearOneRoundsInTheContextRoundingMode(RoundingMode mode, String distance, String expected) {
        final MathContext context = new MathContext(16, mode);
        final BigDecimal argument = BigDecimal.ONE.add(new BigDecimal(distance));

        final Num result = DecimalNum.valueOf(argument, context).log();

        assertEquals(0, new BigDecimal(expected).compareTo(((DecimalNum) result).getDelegate()),
                () -> "log(1 + " + distance + ") = " + result + ", expected " + expected);
    }

    @Test
    public void expOfANegativeExponentIsPositive() {
        for (int exponent = -1; exponent >= -1000; exponent -= 7) {
            final Num result = DecimalNum.valueOf(exponent).exp();
            assertTrue(result.isPositive(), () -> "exp(" + result + ")");
        }
    }

    @Test
    public void logAndExpOfExactSpecialValues() {
        for (MathContext context : new MathContext[] { MathContext.UNLIMITED,
                new MathContext(16, RoundingMode.UNNECESSARY), new MathContext(16, RoundingMode.HALF_UP) }) {
            final Num one = DecimalNum.valueOf(BigDecimal.ONE, context);
            final Num zero = DecimalNum.valueOf(BigDecimal.ZERO, context);
            assertTrue(one.log().isZero());
            assertNumEquals(1, zero.exp());
            assertEquals(context, ((DecimalNum) one.log()).getMathContext());
            assertEquals(context, ((DecimalNum) zero.exp()).getMathContext());
        }
        assertTrue(DecimalNum.valueOf(0).log().isNaN());
        assertTrue(DecimalNum.valueOf(-1).log().isNaN());
    }

    @Test
    public void inexactLogAndExpAreUnsupportedInExactContexts() {
        for (MathContext context : new MathContext[] { MathContext.UNLIMITED,
                new MathContext(16, RoundingMode.UNNECESSARY) }) {
            final Num two = DecimalNum.valueOf(BigDecimal.TWO, context);
            assertThrows(ArithmeticException.class, two::log);
            assertThrows(ArithmeticException.class, two::exp);
        }
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    public void expBeyondTheDecimalExponentRangeIsNaN() {
        assertTrue(DecimalNum.valueOf(new BigDecimal("1E+11")).exp().isNaN());
        assertTrue(DecimalNum.valueOf(new BigDecimal("-1E+11")).exp().isNaN());
        assertNumEquals("8.002981770660973E+434294481", DecimalNum.valueOf(new BigDecimal("1E+9")).exp());
        assertNumEquals("1.249534271921013E-434294482", DecimalNum.valueOf(new BigDecimal("-1E+9")).exp());
        assertNumEquals("-2302585.092994046", DecimalNum.valueOf(new BigDecimal("1E-1000000")).log());
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    public void unlimitedPrecisionPowersAreBoundedInSize() {
        final DecimalNum two = DecimalNum.valueOf(BigDecimal.valueOf(2), MathContext.UNLIMITED);

        assertTrue(two.pow(999_999_999).isNaN());
        assertTrue(two.pow(DecimalNum.valueOf(BigDecimal.valueOf(999_999_999), MathContext.UNLIMITED)).isNaN());
        assertNumEquals("1024", two.pow(10));
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    public void unlimitedPrecisionNegativePowersRoundInsteadOfExpanding() {
        final DecimalNum two = DecimalNum.valueOf(BigDecimal.valueOf(2), MathContext.UNLIMITED);

        final Num tiny = two.pow(-999_999_999);
        final Num viaNum = two.pow(DecimalNum.valueOf(BigDecimal.valueOf(-999_999_999), MathContext.UNLIMITED));

        assertTrue(tiny.isPositive());
        assertEquals(tiny, viaNum);
        assertNumEquals("0.25", two.pow(-2));
    }

    @Test
    public void hashCodeHandlesScalesWhoseStrippedFormOverflows() {
        final DecimalNum huge = DecimalNum.valueOf(new BigDecimal(java.math.BigInteger.TEN, Integer.MIN_VALUE),
                MathContext.UNLIMITED);
        final DecimalNum same = DecimalNum.valueOf(new BigDecimal(java.math.BigInteger.valueOf(100), Integer.MIN_VALUE),
                MathContext.UNLIMITED);
        final DecimalNum sameShifted = DecimalNum.valueOf(
                new BigDecimal(java.math.BigInteger.valueOf(1000), Integer.MIN_VALUE + 1), MathContext.UNLIMITED);

        assertNotEquals(huge.hashCode(), same.hashCode());
        assertEquals(same, sameShifted);
        assertEquals(same.hashCode(), sameShifted.hashCode());
    }

    @Test
    public void testSerializationRoundTrip() throws Exception {
        final DecimalNum original = DecimalNum.valueOf("123.456789");
        final DecimalNum restored = (DecimalNum) deserialize(serialize(original));
        assertEquals(original, restored);
        assertEquals(original.getMathContext(), restored.getMathContext());
        assertEquals(original.getDelegate(), restored.getDelegate());
    }

    @Test
    public void testDeserializationRejectsNullDelegate() {
        final SerializedDecimalNumState state = new SerializedDecimalNumState(null, MathContext.DECIMAL64);
        assertThrows(InvalidObjectException.class, () -> restoreState(state));
    }

    @Test
    public void testDeserializationRejectsNullMathContext() {
        final SerializedDecimalNumState state = new SerializedDecimalNumState(BigDecimal.TEN, null);
        assertThrows(InvalidObjectException.class, () -> restoreState(state));
    }

    private static byte[] serialize(final Object value) throws IOException {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
            out.flush();
            return bytes.toByteArray();
        }
    }

    private static Object deserialize(final byte[] bytes) throws IOException, ClassNotFoundException {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            return in.readObject();
        }
    }

    private static Object restoreState(final SerializedDecimalNumState state) throws Exception {
        final byte[] bytes = serialize(state);
        try (ObjectInputStream input = new ObjectInputStream(new ByteArrayInputStream(bytes)) {
            @Override
            protected ObjectStreamClass readClassDescriptor() throws IOException, ClassNotFoundException {
                ObjectStreamClass descriptor = super.readClassDescriptor();
                return descriptor.getName().equals(SerializedDecimalNumState.class.getName())
                        ? ObjectStreamClass.lookup(DecimalNum.class)
                        : descriptor;
            }
        }) {
            return input.readObject();
        }
    }

    private static final class SerializedDecimalNumState implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
        private final BigDecimal delegate;
        private final MathContext mathContext;

        private SerializedDecimalNumState(final BigDecimal delegate, final MathContext mathContext) {
            this.delegate = delegate;
            this.mathContext = mathContext;
        }
    }

}
