/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.criteria;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.ta4j.core.TestUtils.assertNumEquals;

import org.junit.jupiter.api.Test;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

public class ReturnRepresentationTest {

    @Test
    public void toRepresentationFromTotalReturn_Multiplicative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(1.12); // +12% gain

        Num result = ReturnRepresentation.MULTIPLICATIVE.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(1.12, result);
    }

    @Test
    public void toRepresentationFromTotalReturn_Decimal() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(1.12); // +12% gain

        Num result = ReturnRepresentation.DECIMAL.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(0.12, result);
    }

    @Test
    public void toRepresentationFromRateOfReturn_Multiplicative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num rateOfReturn = factory.numOf(0.12); // +12% gain

        Num result = ReturnRepresentation.MULTIPLICATIVE.toRepresentationFromRateOfReturn(rateOfReturn);
        assertNumEquals(1.12, result);
    }

    @Test
    public void toRepresentationFromRateOfReturn_Decimal() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num rateOfReturn = factory.numOf(0.12); // +12% gain

        Num result = ReturnRepresentation.DECIMAL.toRepresentationFromRateOfReturn(rateOfReturn);
        assertNumEquals(0.12, result);
    }

    @Test
    public void toRepresentationFromLogReturn_Multiplicative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num logReturn = factory.numOf(Math.log(1.12)); // log of +12% gain

        Num result = ReturnRepresentation.MULTIPLICATIVE.toRepresentationFromLogReturn(logReturn);
        assertNumEquals(1.12, result);
    }

    @Test
    public void toRepresentationFromLogReturn_Decimal() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num logReturn = factory.numOf(Math.log(1.12)); // log of +12% gain

        Num result = ReturnRepresentation.DECIMAL.toRepresentationFromLogReturn(logReturn);
        assertNumEquals(0.12, result);
    }

    @Test
    public void toTotalReturn_Multiplicative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num representedReturn = factory.numOf(1.12);

        Num result = ReturnRepresentation.MULTIPLICATIVE.toTotalReturn(representedReturn);
        assertNumEquals(1.12, result);
    }

    @Test
    public void toTotalReturn_Decimal() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num representedReturn = factory.numOf(0.12);

        Num result = ReturnRepresentation.DECIMAL.toTotalReturn(representedReturn);
        assertNumEquals(1.12, result);
    }

    @Test
    public void toRateOfReturn_Multiplicative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num representedReturn = factory.numOf(1.12);

        Num result = ReturnRepresentation.MULTIPLICATIVE.toRateOfReturn(representedReturn);
        assertNumEquals(0.12, result);
    }

    @Test
    public void toRateOfReturn_Decimal() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num representedReturn = factory.numOf(0.12);

        Num result = ReturnRepresentation.DECIMAL.toRateOfReturn(representedReturn);
        assertNumEquals(0.12, result);
    }

    @Test
    public void toTotalReturnFromLogReturn() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num logReturn = factory.numOf(Math.log(1.12));

        Num result = ReturnRepresentation.MULTIPLICATIVE.toTotalReturnFromLogReturn(logReturn);
        assertNumEquals(1.12, result);
    }

    @Test
    public void roundTripConversion_Multiplicative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num original = factory.numOf(1.12);

        // Convert to decimal and back
        Num rateOfReturn = ReturnRepresentation.MULTIPLICATIVE.toRateOfReturn(original);
        Num backToMultiplicative = ReturnRepresentation.DECIMAL.toTotalReturn(rateOfReturn);

        assertNumEquals(original, backToMultiplicative);
    }

    @Test
    public void roundTripConversion_Decimal() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num original = factory.numOf(0.1200000000000001);

        // Convert to multiplicative and back
        Num totalReturn = ReturnRepresentation.DECIMAL.toTotalReturn(original);
        Num backToDecimal = ReturnRepresentation.MULTIPLICATIVE.toRateOfReturn(totalReturn);

        assertNumEquals(original, backToDecimal);
    }

    @Test
    public void worksWithDecimalNumFactory() {
        NumFactory factory = DecimalNumFactory.getInstance();
        Num totalReturn = factory.numOf(1.12);

        Num result = ReturnRepresentation.DECIMAL.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(0.12, result);

        // Verify it uses the same factory
        assertEquals(factory.getClass(), result.getNumFactory().getClass());
    }

    @Test
    public void decimalLogConversionsOfLargeMagnitudes() {
        NumFactory factory = DecimalNumFactory.getInstance();

        // e^-20 and ln(1e-8), correctly rounded to 16 digits; DecimalNum gave
        // -3.243799543052390E-9 and -13.58462070106833 before #1791
        assertNumEquals("2.061153622438558E-9", ReturnRepresentation.LOG.toTotalReturn(factory.numOf(-20)));
        assertNumEquals("-18.42068074395237",
                ReturnRepresentation.LOG.toRepresentationFromTotalReturn(factory.numOf(new BigDecimal("1E-8"))));
        assertNumEquals("-0.9999999979388464", ReturnRepresentation.LOG.toRateOfReturn(factory.numOf(-20)));
    }

    @Test
    public void negativeReturns() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(0.85); // -15% loss

        Num decimalResult = ReturnRepresentation.DECIMAL.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(-0.15, decimalResult);

        Num backToTotal = ReturnRepresentation.DECIMAL.toTotalReturn(decimalResult);
        assertNumEquals(0.85, backToTotal);
    }

    @Test
    public void zeroReturn() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(1.0); // 0% change

        Num decimalResult = ReturnRepresentation.DECIMAL.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(0.0, decimalResult);

        Num backToTotal = ReturnRepresentation.DECIMAL.toTotalReturn(decimalResult);
        assertNumEquals(1.0, backToTotal);
    }

    @Test
    public void toRepresentationFromTotalReturn_Percentage() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(1.05); // +5% gain

        Num result = ReturnRepresentation.PERCENTAGE.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(5.0, result);
    }

    @Test
    public void toRepresentationFromTotalReturn_Percentage_100PercentGain() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(2.0); // +100% gain

        Num result = ReturnRepresentation.PERCENTAGE.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(100.0, result);
    }

    @Test
    public void toRepresentationFromTotalReturn_Percentage_Negative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(0.85); // -15% loss

        Num result = ReturnRepresentation.PERCENTAGE.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(-15.0, result);
    }

    @Test
    public void toRepresentationFromRateOfReturn_Percentage() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num rateOfReturn = factory.numOf(0.05); // +5% gain

        Num result = ReturnRepresentation.PERCENTAGE.toRepresentationFromRateOfReturn(rateOfReturn);
        assertNumEquals(5.0, result);
    }

    @Test
    public void toRepresentationFromRateOfReturn_Percentage_Negative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num rateOfReturn = factory.numOf(-0.15); // -15% loss

        Num result = ReturnRepresentation.PERCENTAGE.toRepresentationFromRateOfReturn(rateOfReturn);
        assertNumEquals(-15.0, result);
    }

    @Test
    public void toRepresentationFromLogReturn_Percentage() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num logReturn = factory.numOf(Math.log(1.12)); // log of +12% gain

        Num result = ReturnRepresentation.PERCENTAGE.toRepresentationFromLogReturn(logReturn);
        assertNumEquals(12.0, result);
    }

    @Test
    public void toTotalReturn_Percentage() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num representedReturn = factory.numOf(5.0); // 5% gain

        Num result = ReturnRepresentation.PERCENTAGE.toTotalReturn(representedReturn);
        assertNumEquals(1.05, result);
    }

    @Test
    public void toTotalReturn_Percentage_100PercentGain() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num representedReturn = factory.numOf(100.0); // 100% gain

        Num result = ReturnRepresentation.PERCENTAGE.toTotalReturn(representedReturn);
        assertNumEquals(2.0, result);
    }

    @Test
    public void toTotalReturn_Percentage_Negative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num representedReturn = factory.numOf(-15.0); // -15% loss

        Num result = ReturnRepresentation.PERCENTAGE.toTotalReturn(representedReturn);
        assertNumEquals(0.85, result);
    }

    @Test
    public void toRateOfReturn_Percentage() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num representedReturn = factory.numOf(5.0); // 5% gain

        Num result = ReturnRepresentation.PERCENTAGE.toRateOfReturn(representedReturn);
        assertNumEquals(0.05, result);
    }

    @Test
    public void toRateOfReturn_Percentage_Negative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num representedReturn = factory.numOf(-15.0); // -15% loss

        Num result = ReturnRepresentation.PERCENTAGE.toRateOfReturn(representedReturn);
        assertNumEquals(-0.15, result);
    }

    @Test
    public void roundTripConversion_Percentage() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num original = factory.numOf(5.000000000000004); // 5% gain

        // Convert to total return and back
        Num totalReturn = ReturnRepresentation.PERCENTAGE.toTotalReturn(original);
        Num backToPercentage = ReturnRepresentation.PERCENTAGE.toRepresentationFromTotalReturn(totalReturn);

        assertNumEquals(original, backToPercentage);
    }

    @Test
    public void roundTripConversion_Percentage_FromTotalReturn() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num original = factory.numOf(1.05); // +5% gain as total return

        // Convert to percentage and back
        Num percentage = ReturnRepresentation.PERCENTAGE.toRepresentationFromTotalReturn(original);
        Num backToTotal = ReturnRepresentation.PERCENTAGE.toTotalReturn(percentage);

        assertNumEquals(original, backToTotal);
    }

    @Test
    public void roundTripConversion_Percentage_FromRateOfReturn() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num original = factory.numOf(0.05); // +5% gain as rate of return

        // Convert to percentage and back
        Num percentage = ReturnRepresentation.PERCENTAGE.toRepresentationFromRateOfReturn(original);
        Num backToRate = ReturnRepresentation.PERCENTAGE.toRateOfReturn(percentage);

        assertNumEquals(original, backToRate);
    }

    @Test
    public void percentageWorksWithDecimalNumFactory() {
        NumFactory factory = DecimalNumFactory.getInstance();
        Num totalReturn = factory.numOf(1.05); // +5% gain

        Num result = ReturnRepresentation.PERCENTAGE.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(5.0, result);

        // Verify it uses the same factory
        assertEquals(factory.getClass(), result.getNumFactory().getClass());
    }

    @Test
    public void percentageNegativeReturns() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(0.85); // -15% loss

        Num percentageResult = ReturnRepresentation.PERCENTAGE.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(-15.0, percentageResult);

        Num backToTotal = ReturnRepresentation.PERCENTAGE.toTotalReturn(percentageResult);
        assertNumEquals(0.85, backToTotal);
    }

    @Test
    public void percentageZeroReturn() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(1.0); // 0% change

        Num percentageResult = ReturnRepresentation.PERCENTAGE.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(0.0, percentageResult);

        Num backToTotal = ReturnRepresentation.PERCENTAGE.toTotalReturn(percentageResult);
        assertNumEquals(1.0, backToTotal);
    }

    @Test
    public void toRepresentationFromTotalReturn_Log() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(1.12); // +12% gain

        Num result = ReturnRepresentation.LOG.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(Math.log(1.12), result);
    }

    @Test
    public void toRepresentationFromTotalReturn_Log_100PercentGain() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(2.0); // +100% gain

        Num result = ReturnRepresentation.LOG.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(Math.log(2.0), result);
    }

    @Test
    public void toRepresentationFromTotalReturn_Log_Negative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(0.85); // -15% loss

        Num result = ReturnRepresentation.LOG.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(Math.log(0.85), result);
    }

    @Test
    public void toRepresentationFromRateOfReturn_Log() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num rateOfReturn = factory.numOf(0.12); // +12% gain

        Num result = ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(rateOfReturn);
        assertNumEquals(Math.log(1.12), result);
    }

    @Test
    public void toRepresentationFromRateOfReturn_Log_Negative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num rateOfReturn = factory.numOf(-0.15); // -15% loss

        Num result = ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(rateOfReturn);
        assertNumEquals(Math.log(0.85), result);
    }

    @Test
    public void toRepresentationFromLogReturn_Log() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num logReturn = factory.numOf(Math.log(1.12)); // log of +12% gain

        Num result = ReturnRepresentation.LOG.toRepresentationFromLogReturn(logReturn);
        assertNumEquals(Math.log(1.12), result);
    }

    @Test
    public void toTotalReturn_Log() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num logReturn = factory.numOf(Math.log(1.12)); // log of +12% gain

        Num result = ReturnRepresentation.LOG.toTotalReturn(logReturn);
        assertNumEquals(1.12, result);
    }

    @Test
    public void toTotalReturn_Log_100PercentGain() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num logReturn = factory.numOf(Math.log(2.0)); // log of +100% gain

        Num result = ReturnRepresentation.LOG.toTotalReturn(logReturn);
        assertNumEquals(2.0, result);
    }

    @Test
    public void toTotalReturn_Log_Negative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num logReturn = factory.numOf(Math.log(0.85)); // log of -15% loss

        Num result = ReturnRepresentation.LOG.toTotalReturn(logReturn);
        assertNumEquals(0.85, result);
    }

    @Test
    public void toRateOfReturn_Log() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num logReturn = factory.numOf(Math.log(1.12)); // log of +12% gain

        Num result = ReturnRepresentation.LOG.toRateOfReturn(logReturn);
        assertNumEquals(0.12, result);
    }

    @Test
    public void toRateOfReturn_Log_Negative() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num logReturn = factory.numOf(Math.log(0.85)); // log of -15% loss

        Num result = ReturnRepresentation.LOG.toRateOfReturn(logReturn);
        assertNumEquals(-0.15, result);
    }

    @Test
    public void roundTripConversion_Log() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num original = factory.numOf(Math.log(1.12)); // log of +12% gain

        // Convert to total return and back
        Num totalReturn = ReturnRepresentation.LOG.toTotalReturn(original);
        Num backToLog = ReturnRepresentation.LOG.toRepresentationFromTotalReturn(totalReturn);

        assertNumEquals(original, backToLog);
    }

    @Test
    public void roundTripConversion_Log_FromTotalReturn() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num original = factory.numOf(1.12); // +12% gain as total return

        // Convert to log and back
        Num logReturn = ReturnRepresentation.LOG.toRepresentationFromTotalReturn(original);
        Num backToTotal = ReturnRepresentation.LOG.toTotalReturn(logReturn);

        assertNumEquals(original, backToTotal);
    }

    @Test
    public void roundTripConversion_Log_FromRateOfReturn() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num original = factory.numOf(0.1200000000000001); // +12% gain as rate of return

        // Convert to log and back
        Num logReturn = ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(original);
        Num backToRate = ReturnRepresentation.LOG.toRateOfReturn(logReturn);

        assertNumEquals(original, backToRate);
    }

    @Test
    public void logWorksWithDecimalNumFactory() {
        NumFactory factory = DecimalNumFactory.getInstance();
        Num totalReturn = factory.numOf(1.12); // +12% gain

        Num result = ReturnRepresentation.LOG.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(Math.log(1.12), result);

        // Verify it uses the same factory
        assertEquals(factory.getClass(), result.getNumFactory().getClass());
    }

    @Test
    public void logNegativeReturns() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(0.85); // -15% loss

        Num logResult = ReturnRepresentation.LOG.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(Math.log(0.85), logResult);

        Num backToTotal = ReturnRepresentation.LOG.toTotalReturn(logResult);
        assertNumEquals(0.85, backToTotal);
    }

    @Test
    public void logZeroReturn() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num totalReturn = factory.numOf(1.0); // 0% change

        Num logResult = ReturnRepresentation.LOG.toRepresentationFromTotalReturn(totalReturn);
        assertNumEquals(0.0, logResult);

        Num backToTotal = ReturnRepresentation.LOG.toTotalReturn(logResult);
        assertNumEquals(1.0, backToTotal);
    }

    @Test
    public void smallRateOfReturnSurvivesLogConversion() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num small = factory.numOf(1e-16);

        Num converted = ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(small);
        assertThat(converted.doubleValue()).isEqualTo(1e-16);
        Num inverted = ReturnRepresentation.LOG.toRateOfReturn(converted);
        assertThat(inverted.doubleValue()).isEqualTo(1e-16);
        Num decimalFromLog = ReturnRepresentation.DECIMAL.toRepresentationFromLogReturn(small);
        assertThat(decimalFromLog.doubleValue()).isEqualTo(1e-16);
    }

    @Test
    public void basisPointSurvivesRoundedLogConversion() {
        NumFactory fourDigits = DecimalNumFactory.getInstance(new MathContext(4, RoundingMode.HALF_UP));
        Num basisPoint = fourDigits.numOf("0.0001");

        Num converted = ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(basisPoint);
        assertThat(converted).isEqualByComparingTo(fourDigits.numOf("0.0001"));
        Num inverted = ReturnRepresentation.LOG.toRateOfReturn(basisPoint);
        assertThat(inverted).isEqualByComparingTo(fourDigits.numOf("0.0001"));
        Num decimalFromLog = ReturnRepresentation.DECIMAL.toRepresentationFromLogReturn(basisPoint);
        assertThat(decimalFromLog).isEqualByComparingTo(fourDigits.numOf("0.0001"));
    }

    @Test
    public void tinyDecimalLogReturnSurvivesExponentialConversion() {
        NumFactory decimals = DecimalNumFactory.getInstance();
        Num tiny = decimals.numOf("1e-16");

        Num rateFromLog = ReturnRepresentation.LOG.toRateOfReturn(tiny);
        assertThat(rateFromLog).isEqualByComparingTo(decimals.numOf("1.000000000000000E-16"));
        Num decimalFromLog = ReturnRepresentation.DECIMAL.toRepresentationFromLogReturn(tiny);
        assertThat(decimalFromLog).isEqualByComparingTo(decimals.numOf("1.000000000000000E-16"));
        Num logFromRate = ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(tiny);
        assertThat(logFromRate).isEqualByComparingTo(decimals.numOf("1.000000000000000E-16"));
    }

    @Test
    public void roundedContextLogConversionKeepsSmallReturnDigits() {
        NumFactory wide = DecimalNumFactory.getInstance(new MathContext(24, RoundingMode.HALF_UP));
        Num tiny = wide.numOf("1e-16");

        Num rateFromLog = ReturnRepresentation.LOG.toRateOfReturn(tiny);
        assertThat(rateFromLog).isEqualByComparingTo(wide.numOf("1.00000000000000005000000E-16"));
        Num logFromRate = ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(tiny);
        assertThat(logFromRate).isEqualByComparingTo(wide.numOf("9.99999999999999950000000E-17"));
    }

    @Test
    public void undefinedLogInputsStayUndefined() {
        assertThat(ReturnRepresentation.LOG.toRateOfReturn(NaN.NaN).isNaN()).isTrue();
        assertThat(ReturnRepresentation.DECIMAL.toRepresentationFromLogReturn(NaN.NaN).isNaN()).isTrue();
        assertThat(ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(NaN.NaN).isNaN()).isTrue();
    }

    @Test
    public void smallNegativeReturnKeepsItsSignInEveryForm() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num negativeLog = factory.numOf(-1e-16);

        assertThat(ReturnRepresentation.LOG.toRateOfReturn(negativeLog).doubleValue()).isEqualTo(-1e-16);
        assertThat(ReturnRepresentation.DECIMAL.toRepresentationFromLogReturn(negativeLog).doubleValue())
                .isEqualTo(-1e-16);
        assertThat(ReturnRepresentation.PERCENTAGE.toRepresentationFromLogReturn(negativeLog).doubleValue())
                .isEqualTo(-1e-14);
    }

    @Test
    public void percentageFormFromLogReturnKeepsScaleAndSmallReturns() {
        NumFactory factory = DoubleNumFactory.getInstance();
        Num logOfTwelvePercent = factory.numOf(Math.log(1.12));

        assertThat(ReturnRepresentation.PERCENTAGE.toRepresentationFromLogReturn(logOfTwelvePercent).doubleValue())
                .isCloseTo(12.0, within(1e-9));
        assertThat(ReturnRepresentation.PERCENTAGE.toRepresentationFromLogReturn(factory.numOf(1e-16)).doubleValue())
                .isEqualTo(1e-14);
        NumFactory fourDigits = DecimalNumFactory.getInstance(new MathContext(4, RoundingMode.HALF_UP));
        Num basisPoint = fourDigits.numOf("0.0001");

        assertThat(ReturnRepresentation.PERCENTAGE.toRepresentationFromLogReturn(basisPoint))
                .isEqualByComparingTo(fourDigits.numOf("0.01"));
    }

    @Test
    public void totalReturnOfMinusOneAndBelowIsUndefinedInEveryFactory() {
        assertThat(ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(DoubleNumFactory.getInstance().numOf(-1))
                .isNaN()).isTrue();
        assertThat(ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(DoubleNumFactory.getInstance().numOf(-1.5))
                .isNaN()).isTrue();
        // The decimal total return of r = -1 is zero, whose logarithm is undefined as
        // well.
        assertThat(ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(DecimalNumFactory.getInstance().numOf(-1))
                .isNaN()).isTrue();
        assertThat(
                ReturnRepresentation.LOG.toRepresentationFromRateOfReturn(DecimalNumFactory.getInstance().numOf(-1.5))
                        .isNaN())
                .isTrue();
    }

    @Test
    public void wideContextConversionFromLogReturnShiftsTheLastDigit() {
        NumFactory decimals = DecimalNumFactory.getInstance();

        Num rate = ReturnRepresentation.DECIMAL.toRepresentationFromLogReturn(decimals.numOf("0.1"));

        // The guard-digit exponential answers 0.1051709180756476 where the exp(l) - 1
        // form
        // rounded to 0.105170918075648; the CHANGELOG records the last-digit shift for
        // the
        // consumers that take the differences to the last digit, VaR and expected
        // shortfall.
        assertThat(rate).isEqualByComparingTo(decimals.numOf("0.1051709180756476"));
    }
}
