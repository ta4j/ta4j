/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.num;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.ta4j.core.TestUtils.assertNumEquals;

import org.junit.jupiter.api.Test;

public class DoubleNumTest {

    @Test
    public void testEqualsDoubleNumWithDecimalNum() {
        final DecimalNum decimalNum = DecimalNum.valueOf(3.0);
        final DoubleNum doubleNum = DoubleNum.valueOf(3.0);

        assertFalse(doubleNum.equals(decimalNum));
    }

    @Test
    public void testEqualsIsExactAndConsistentWithHashCode() {
        final DoubleNum num1 = DoubleNum.valueOf(1.0);
        final DoubleNum num2 = DoubleNum.valueOf(1.0 + 1e-10);

        assertFalse(num1.equals(num2));
        assertEquals(num1, DoubleNum.valueOf(1.0));
        assertEquals(num1.hashCode(), DoubleNum.valueOf(1.0).hashCode());
    }

    @Test
    public void testZeroEquals() {
        final Num num1 = DoubleNum.valueOf(-0.0);
        final Num num2 = DoubleNum.valueOf(0.0);

        assertTrue(num1.isEqual(num2));
    }

    @Test
    public void compareToTreatsNaNSentinelAsNeutral() {
        assertEquals(0, DoubleNum.valueOf(1).compareTo(NaN.NaN));
    }

    @Test
    public void testRemainder() {
        final Num two = DoubleNum.valueOf(2);

        assertNumEquals(1, DoubleNum.valueOf(5).remainder(two));
        assertNumEquals(-1, DoubleNum.valueOf(-5).remainder(two));
    }

    @Test
    public void testRemainderByNaNReturnsNaN() {
        assertTrue(DoubleNum.valueOf(5).remainder(NaN.NaN).isNaN());
    }

    @Test
    public void testRemainderByZeroReturnsNaN() {
        assertTrue(DoubleNum.valueOf(5).remainder(DoubleNum.valueOf(0)).isNaN());
    }

    @Test
    public void testRemainderByNegativeZeroReturnsNaN() {
        assertTrue(DoubleNum.valueOf(5).remainder(DoubleNum.valueOf(-0.0)).isNaN());
    }

    @Test
    public void testExpZero() {
        final Num zero = DoubleNum.valueOf(0);
        final Num result = zero.exp();
        assertNumEquals(1, result);
        assertNumEquals(Math.exp(0), result);
    }

    @Test
    public void testExpOne() {
        final Num one = DoubleNum.valueOf(1);
        final Num result = one.exp();
        assertNumEquals(Math.exp(1), result);
    }

    @Test
    public void testExpNegativeOne() {
        final Num negOne = DoubleNum.valueOf(-1);
        final Num result = negOne.exp();
        assertNumEquals(Math.exp(-1), result);
    }

    @Test
    public void testExpTwo() {
        final Num two = DoubleNum.valueOf(2);
        final Num result = two.exp();
        assertNumEquals(Math.exp(2), result);
    }

    @Test
    public void testExpSmallValue() {
        final Num small = DoubleNum.valueOf(0.1);
        final Num result = small.exp();
        assertNumEquals(Math.exp(0.1), result);
    }

    @Test
    public void testExpLargeValue() {
        final Num large = DoubleNum.valueOf(10);
        final Num result = large.exp();
        assertNumEquals(Math.exp(10), result);
    }

    @Test
    public void testExpNegativeValue() {
        final Num neg = DoubleNum.valueOf(-5);
        final Num result = neg.exp();
        assertNumEquals(Math.exp(-5), result);
    }
}
