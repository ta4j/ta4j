/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.num;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.Serial;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.ta4j.core.num.NaN.NaN;

/**
 * Representation of arbitrary precision {@link BigDecimal}. A {@code Num}
 * consists of a {@code BigDecimal} with arbitrary {@link MathContext}
 * (precision and rounding mode).
 *
 * <p>
 * It uses a precision of up to {@value #DEFAULT_PRECISION} decimal places.
 *
 * @see BigDecimal
 * @see MathContext
 * @see RoundingMode
 * @see Num
 */
public final class DecimalNum implements Num {

    static final int DEFAULT_PRECISION = 16;
    private static final long serialVersionUID = 1L;
    private static final Logger log = LoggerFactory.getLogger(DecimalNum.class);
    private static final RoundingMode DEFAULT_ROUNDING_MODE = RoundingMode.HALF_UP;
    /**
     * Extra digits {@link #pow(Num)} carries so its whole-number power rounds like
     * an exact one.
     */
    private static final int POW_GUARD_DIGITS = 10;
    /**
     * Largest exact power, in decimal digits, computed for a number with unlimited
     * precision. An exact power grows by about {@code digits(x) * n} digits, so a
     * compact exponent could otherwise allocate gigabytes.
     */
    static final long MAX_EXACT_POWER_DIGITS = 100_000L;
    /**
     * Extra digits {@link #log()} and {@link #exp()} carry at first; they carry
     * more when the result lies too close to a rounding boundary of the context.
     */
    private static final int TRANSCENDENTAL_GUARD_DIGITS = 10;
    /**
     * Digits of slack, on top of the number of digits of the working precision, in
     * the error bound that {@link #log()} and {@link #exp()} assume for their
     * working approximation: the approximation is taken to be within
     * {@code 10^(3 + digits(W))} units in the last place of the working precision
     * {@code W}, far more than the rounding errors of the series can add up to.
     */
    private static final int TRANSCENDENTAL_ERROR_SLACK_DIGITS = 3;
    /**
     * Distance from one below which {@link #log()} sums its series without taking
     * further square roots.
     */
    private static final BigDecimal LOG_SERIES_DISTANCE = new BigDecimal("0.01");
    private static final BigDecimal THREE = BigDecimal.valueOf(3);
    /**
     * {@code ln(10)} at the highest precision computed so far; {@link #log()} and
     * {@link #exp()} round it to the precision they need.
     */
    private static volatile BigDecimal lnTenCache = BigDecimal.ZERO;
    private static final AtomicReference<MathContext> DEFAULT_MATH_CONTEXT = new AtomicReference<>(
            new MathContext(DEFAULT_PRECISION, DEFAULT_ROUNDING_MODE));

    private final MathContext mathContext;
    private final BigDecimal delegate;

    /**
     * Constructor.
     *
     * <p>
     * Constructs the most precise {@code Num}, because it converts a {@code String}
     * to a {@code Num} with a precision of at least {@link #DEFAULT_PRECISION};
     * only a string parameter can accurately represent a value.
     *
     * @param val the string representation of the Num value
     * @deprecated This constructor leaks higher precisions into overall
     *             calculations. Use {@link DecimalNum(String, MathContext)}
     *             instead. {@link DecimalNumFactory#numOf(String)} does.
     */
    @Deprecated(since = "0.18", forRemoval = true)
    private DecimalNum(final String val) {
        this.delegate = new BigDecimal(val);
        final var defaultContext = getDefaultMathContext();
        final int defaultPrecision = defaultContext.getPrecision();
        final int precision = Math.max(this.delegate.precision(), defaultPrecision);
        this.mathContext = precision == defaultPrecision ? defaultContext
                : new MathContext(precision, defaultContext.getRoundingMode());
    }

    /**
     * Constructor.
     *
     * <p>
     * Constructs a more precise {@code Num} than from {@code double}, because it
     * converts a {@code String} to a {@code Num} with a precision of
     * {@code precision}; only a string parameter can accurately represent a value.
     *
     * @param val         the string representation of the Num value
     * @param mathContext the precision of the Num value
     */
    private DecimalNum(final String val, final MathContext mathContext) {
        this.mathContext = mathContext;
        this.delegate = new BigDecimal(val, mathContext);
    }

    private DecimalNum(final int val, final MathContext mathContext) {
        this.mathContext = mathContext;
        this.delegate = BigDecimal.valueOf(val);
    }

    private DecimalNum(final long val, final MathContext mathContext) {
        this.mathContext = mathContext;
        this.delegate = BigDecimal.valueOf(val);
    }

    private DecimalNum(final short val, final MathContext mathContext) {
        this.mathContext = mathContext;
        this.delegate = new BigDecimal(val, mathContext);
    }

    private DecimalNum(final float val, final MathContext mathContext) {
        this.mathContext = mathContext;
        this.delegate = BigDecimal.valueOf(val);
    }

    private DecimalNum(final double val, final MathContext mathContext) {
        this.mathContext = mathContext;
        this.delegate = BigDecimal.valueOf(val);
    }

    private DecimalNum(final BigDecimal val, final MathContext mathContext) {
        this.mathContext = mathContext;
        this.delegate = Objects.requireNonNull(val);
    }

    /**
     * Returns a {@code Num} version of the given {@code String}.
     *
     * <p>
     * Constructs the most precise {@code Num}, because it converts a {@code String}
     * to a {@code Num} with a precision of {@link #DEFAULT_PRECISION}; only a
     * string parameter can accurately represent a value.
     *
     * @param val the number
     * @return the {@code Num} with a precision of {@link #DEFAULT_PRECISION}
     * @throws NumberFormatException if {@code val} is {@code "NaN"}
     */
    public static DecimalNum valueOf(final String val) {
        if (val.equalsIgnoreCase("NAN")) {
            throw new NumberFormatException();
        }
        return new DecimalNum(val);
    }

    /**
     * Returns a {@code Num} version of the given {@code String} with a precision of
     * {@code precision}.
     *
     * @param val         the number
     * @param mathContext with the precision
     * @return the {@code Num} with a precision of {@code precision}
     * @throws NumberFormatException if {@code val} is {@code "NaN"}
     */
    public static DecimalNum valueOf(final String val, final MathContext mathContext) {
        if (val.equalsIgnoreCase("NAN")) {
            throw new NumberFormatException();
        }
        return new DecimalNum(val, mathContext);
    }

    /**
     * Returns a {@code Num} version of the given {@code Number}.
     *
     * <p>
     * Returns the most precise {@code Num}, because it first converts {@code val}
     * to a {@code String} and then to a {@code Num} with a precision of
     * {@link #DEFAULT_PRECISION}; only a string parameter can accurately represent
     * a value.
     *
     * @param val the number
     * @return the {@code Num} with a precision of {@link #DEFAULT_PRECISION}
     * @throws NumberFormatException if {@code val} is {@code "NaN"}
     */
    public static DecimalNum valueOf(final Number val) {
        return valueOf(val.toString());
    }

    /**
     * Returns a {@code DecimalNum} version of the given {@code DoubleNum}.
     *
     * <p>
     * Returns the most precise {@code Num}, because it first converts {@code val}
     * to a {@code String} and then to a {@code Num} with a precision of
     * {@link #DEFAULT_PRECISION}; only a string parameter can accurately represent
     * a value.
     *
     * @param val the number
     * @return the {@code Num} with a precision of {@link #DEFAULT_PRECISION}
     * @throws NumberFormatException if {@code val} is {@code "NaN"}
     */
    public static DecimalNum valueOf(final Num val) {
        return valueOf(val.bigDecimalValue());
    }

    /**
     * Returns the default {@link MathContext} used when no precision is specified.
     *
     * @return default math context
     */
    public static MathContext getDefaultMathContext() {
        return DEFAULT_MATH_CONTEXT.get();
    }

    /**
     * Returns the default precision used when no precision is specified.
     *
     * @return default precision
     */
    public static int getDefaultPrecision() {
        return getDefaultMathContext().getPrecision();
    }

    /**
     * Configures the default {@link MathContext} used by {@link DecimalNum}.
     *
     * @param mathContext new default math context
     * @throws NullPointerException     if {@code mathContext} is {@code null}
     * @throws IllegalArgumentException if {@code mathContext#getPrecision()} is not
     *                                  positive
     * @since 0.19
     */
    public static void configureDefaultMathContext(final MathContext mathContext) {
        Objects.requireNonNull(mathContext, "mathContext");
        if (mathContext.getPrecision() <= 0) {
            throw new IllegalArgumentException("Precision must be greater than zero");
        }
        DEFAULT_MATH_CONTEXT.set(mathContext);
    }

    /**
     * Configures the default precision while preserving the current rounding mode.
     *
     * @param precision new default precision (> 0)
     * @since 0.19
     */
    public static void configureDefaultPrecision(final int precision) {
        final var current = getDefaultMathContext();
        configureDefaultMathContext(new MathContext(precision, current.getRoundingMode()));
    }

    /**
     * Resets the default precision and rounding mode to the library defaults.
     *
     * @since 0.19
     */
    public static void resetDefaultPrecision() {
        DEFAULT_MATH_CONTEXT.set(new MathContext(DEFAULT_PRECISION, DEFAULT_ROUNDING_MODE));
    }

    /**
     * Returns a {@code Num} version of the given {@code int}.
     *
     * @param val the number
     * @return the {@code Num}
     */
    public static DecimalNum valueOf(final int val, final MathContext mathContext) {
        return new DecimalNum(val, mathContext);
    }

    /**
     * Returns a {@code Num} version of the given {@code long}.
     *
     * @param val the number
     * @return the {@code Num}
     */
    public static DecimalNum valueOf(final long val, final MathContext mathContext) {
        return new DecimalNum(val, mathContext);
    }

    /**
     * Returns a {@code Num} version of the given {@code short}.
     *
     * @param val the number
     * @return the {@code Num}
     */
    public static DecimalNum valueOf(final short val, final MathContext mathContext) {
        return new DecimalNum(val, mathContext);
    }

    /**
     * Returns a {@code Num} version of the given {@code float}.
     *
     * <p>
     * <b>Warning:</b> The {@code Num} returned may have inaccuracies.
     *
     * @param val the number
     * @return the {@code Num} whose value is equal to or approximately equal to the
     *         value of {@code val}.
     * @throws NumberFormatException if {@code val} is {@code Float.NaN}
     */
    public static DecimalNum valueOf(final float val, final MathContext mathContext) {
        if (Float.isNaN(val)) {
            throw new NumberFormatException();
        }
        return new DecimalNum(val, mathContext);
    }

    /**
     * Returns a {@code Num} version of the given {@code double}.
     *
     * <p>
     * <b>Warning:</b> The {@code Num} returned may have inaccuracies.
     *
     * @param val the number
     * @return the {@code Num} whose value is equal to or approximately equal to the
     *         value of {@code val}.
     * @throws NumberFormatException if {@code val} is {@code Double.NaN}
     */
    public static DecimalNum valueOf(final double val, final MathContext mathContext) {
        if (Double.isNaN(val)) {
            throw new NumberFormatException();
        }
        return new DecimalNum(val, mathContext);
    }

    /**
     * Returns a {@code Num} version of the given {@code BigDecimal} with a
     * precision of {@code precision}.
     *
     * @param val         the number
     * @param mathContext the precision
     * @return the {@code Num}
     */
    public static DecimalNum valueOf(final BigDecimal val, final MathContext mathContext) {
        return new DecimalNum(val, mathContext);
    }

    /**
     * If there are operations between constant that have precision 0 and other
     * number we need to preserve bigger precision.
     * <p>
     * If we do not provide math context that sets upper bound, BigDecimal chooses
     * "infinity" precision, that may be too much.
     *
     * @param first  decimal num
     * @param second decimal num
     * @return math context with bigger precision
     */
    private static MathContext chooseMathContextWithGreaterPrecision(final DecimalNum first, final DecimalNum second) {
        final var firstMathContext = first.getMathContext();
        final var secondMathContext = second.getMathContext();
        return firstMathContext.getPrecision() > secondMathContext.getPrecision() ? firstMathContext
                : secondMathContext;
    }

    /**
     * Returns the underlying {@link BigDecimal} delegate.
     *
     * @return BigDecimal delegate instance of this instance
     */
    @Override
    public BigDecimal getDelegate() {
        return this.delegate;
    }

    @Override
    public NumFactory getNumFactory() {
        return DecimalNumFactory.getInstance(this.mathContext.getPrecision());
    }

    @Override
    public String getName() {
        return this.getClass().getSimpleName();
    }

    /**
     * Returns the underlying {@link MathContext} mathContext.
     *
     * @return MathContext of this instance
     */
    public MathContext getMathContext() {
        return this.mathContext;
    }

    @Override
    public BigDecimal bigDecimalValue() {
        return this.delegate;
    }

    @Override
    public Num plus(final Num augend) {
        if (augend.isNaN()) {
            return NaN;
        }
        final var decimalNum = (DecimalNum) augend;
        final var sumContext = chooseMathContextWithGreaterPrecision(decimalNum, this);
        final var result = this.delegate.add(decimalNum.delegate, sumContext);
        return new DecimalNum(result, sumContext);
    }

    /**
     * Returns a {@code Num} whose value is {@code (this - augend)}, with rounding
     * according to the context settings.
     *
     * @see BigDecimal#subtract(java.math.BigDecimal, java.math.MathContext)
     */
    @Override
    public Num minus(final Num subtrahend) {
        if (subtrahend.isNaN()) {
            return NaN;
        }
        final var decimalNum = (DecimalNum) subtrahend;
        final var subContext = chooseMathContextWithGreaterPrecision(decimalNum, this);
        final var result = this.delegate.subtract(decimalNum.delegate, subContext);
        return new DecimalNum(result, subContext);
    }

    /**
     * Returns a {@code Num} whose value is {@code this * multiplicand}, with
     * rounding according to the context settings.
     *
     * @see BigDecimal#multiply(java.math.BigDecimal, java.math.MathContext)
     */
    @Override
    public Num multipliedBy(final Num multiplicand) {
        if (multiplicand.isNaN()) {
            return NaN;
        }
        final var decimalNum = (DecimalNum) multiplicand;
        final var multiplicationContext = chooseMathContextWithGreaterPrecision(decimalNum, this);
        final var result = this.delegate.multiply(decimalNum.delegate, multiplicationContext);
        return new DecimalNum(result, multiplicationContext);
    }

    /**
     * Returns a {@code Num} whose value is {@code (this / divisor)}, with rounding
     * according to the context settings.
     *
     * @see BigDecimal#divide(java.math.BigDecimal, java.math.MathContext)
     */
    @Override
    public Num dividedBy(final Num divisor) {
        if (divisor.isNaN() || divisor.isZero()) {
            return NaN;
        }
        final var decimalNum = (DecimalNum) divisor;
        final var divisionMathContext = chooseMathContextWithGreaterPrecision(decimalNum, this);
        final var result = this.delegate.divide(decimalNum.delegate, divisionMathContext);
        return new DecimalNum(result, divisionMathContext);
    }

    /**
     * Returns a {@code Num} whose value is {@code (this % divisor)}, with rounding
     * according to the context settings.
     *
     * @see BigDecimal#remainder(java.math.BigDecimal, java.math.MathContext)
     */
    @Override
    public Num remainder(final Num divisor) {
        if (divisor.isNaN() || divisor.isZero()) {
            return NaN;
        }
        final var decimalNum = (DecimalNum) divisor;
        final var moduloContext = chooseMathContextWithGreaterPrecision(decimalNum, this);
        final var result = this.delegate.remainder(decimalNum.delegate, moduloContext);
        return new DecimalNum(result, moduloContext);
    }

    @Override
    public Num floor() {
        return new DecimalNum(this.delegate.setScale(0, RoundingMode.FLOOR), this.mathContext);
    }

    @Override
    public Num ceil() {
        return new DecimalNum(this.delegate.setScale(0, RoundingMode.CEILING), this.mathContext);
    }

    /**
     * @see BigDecimal#pow(int, java.math.MathContext)
     */
    @Override
    public Num pow(final int n) {
        if (this.isZero() && n < 0) {
            return NaN;
        }
        try {
            if (this.mathContext.getPrecision() == 0) {
                return new DecimalNum(exactPow(n), this.mathContext);
            }
            return new DecimalNum(this.delegate.pow(n, this.mathContext), this.mathContext);
        } catch (ArithmeticException e) {
            return NaN;
        }
    }

    /**
     * Computes {@code this^n} for unlimited precision: positive powers stay exact
     * up to {@link #MAX_EXACT_POWER_DIGITS} digits, negative powers are rounded to
     * {@link #DEFAULT_PRECISION} because {@code 1/x^k} need not terminate.
     */
    private BigDecimal exactPow(final int n) {
        if (n < 0) {
            return this.delegate.pow(n, new MathContext(DEFAULT_PRECISION, this.mathContext.getRoundingMode()));
        }
        if (n > 1 && (long) this.delegate.precision() * n > MAX_EXACT_POWER_DIGITS) {
            throw new ArithmeticException("Exact power would exceed " + MAX_EXACT_POWER_DIGITS
                    + " digits; use a finite MathContext precision");
        }
        return this.delegate.pow(n);
    }

    /**
     * Returns a {@code Num} whose value is {@code √(this)} with {@code precision} =
     * {@link #DEFAULT_PRECISION}.
     *
     * @see DecimalNum#sqrt(MathContext)
     */
    @Override
    public Num sqrt() {
        return sqrt(this.mathContext);
    }

    @Override
    public Num sqrt(final MathContext precisionContext) {
        log.trace("delegate {}", this.delegate);
        final int comparedToZero = this.delegate.compareTo(BigDecimal.ZERO);
        switch (comparedToZero) {
        case -1:
            return NaN;
        case 0:
            return DecimalNumFactory.getInstance().zero();
        }

        // BigDecimal.sqrt cannot take unlimited precision without proving the root
        // terminates, which is unbounded work for large non-squares; use
        // DEFAULT_PRECISION instead, as before.
        final MathContext workingContext = precisionContext.getPrecision() == 0
                ? new MathContext(DEFAULT_PRECISION, precisionContext.getRoundingMode())
                : precisionContext;
        return DecimalNum.valueOf(this.delegate.sqrt(workingContext), precisionContext);
    }

    /**
     * Returns the natural logarithm, correctly signed for every positive finite
     * value.
     *
     * <p>
     * The value is split into a power of ten and a mantissa near one; square roots
     * bring the mantissa closer to one, and the series of
     * {@code ln(m) = 2 atanh((m - 1) / (m + 1))} sums at the context precision plus
     * guard digits. The result is an adaptive approximation of the logarithm
     * rounded to the context in its rounding mode, including the directed modes:
     * the working precision rises until an assumed error bound of the approximation
     * no longer contains a rounding boundary of the context, up to a precision cap
     * (see {@code roundCorrectly}). It matches the exact logarithm rounded in that
     * mode unless the exact value lies extremely close to a rounding boundary,
     * where the approximation at the cap is rounded as is and can be one unit in
     * the last place off.
     *
     * @return {@code ln(this)}, or {@link NaN#NaN} if this is zero or negative
     * @throws ArithmeticException if the context has unlimited precision or
     *                             {@link RoundingMode#UNNECESSARY} and the result
     *                             is not exactly representable (any value other
     *                             than one)
     */
    @Override
    public Num log() {
        if (isNegativeOrZero()) {
            return NaN;
        }
        if (this.delegate.compareTo(BigDecimal.ONE) == 0) {
            return DecimalNum.valueOf(BigDecimal.ZERO, this.mathContext);
        }
        requireInexactResultSupported("log");
        final BigDecimal x = this.delegate;
        return DecimalNum.valueOf(roundCorrectly(working -> naturalLog(x, working), this.mathContext, x.precision()),
                this.mathContext);
    }

    /**
     * Returns {@code e} raised to this value, positive for every finite value.
     *
     * <p>
     * An exponent beyond one is split into {@code n ln(10) + r} with
     * {@code |r| <= ln(10)/2}, so {@code n} only shifts the decimal point;
     * {@code e^r} comes from its Taylor series (through {@code 1 / e^-r} for a
     * negative {@code r}, so no terms cancel). The result is an adaptive
     * approximation of the exponential rounded to the context in its rounding mode,
     * including the directed modes, with the same assumed error bound and precision
     * cap as {@link #log()} (see {@code roundCorrectly}): it matches the exact
     * exponential rounded in that mode unless the exact value lies extremely close
     * to a rounding boundary, where it can be one unit in the last place off. For
     * an exponent so small that {@code e^x} lies between {@code 1 + x} and
     * {@code 1 + x + x^2}, the side of one decides the rounding directly.
     *
     * @return {@code e^this}, or {@link NaN#NaN} if the result is beyond the
     *         exponent range of {@link BigDecimal}
     * @throws ArithmeticException if the context has unlimited precision or
     *                             {@link RoundingMode#UNNECESSARY} and the result
     *                             is not exactly representable (any exponent other
     *                             than zero)
     */
    @Override
    public Num exp() {
        if (this.delegate.signum() == 0) {
            return DecimalNum.valueOf(BigDecimal.ONE, this.mathContext);
        }
        requireInexactResultSupported("exp");
        final BigDecimal x = this.delegate;
        // |x| >= 10^10 puts e^x beyond the int scale of BigDecimal (10^(+-4.3e9))
        final long integerDigits = (long) x.precision() - x.scale();
        if (integerDigits > 10) {
            return NaN;
        }
        final int precision = this.mathContext.getPrecision();
        if (integerDigits <= -((long) precision + 1)) {
            // 0 < |x| < 10^-(p+1): e^x lies strictly between 1 + x and 1 + x + x^2,
            // and so does 1 + sign(x) 10^-(p+2); no rounding boundary of a p digit
            // context lies between any of them and one's nearest neighbours
            final BigDecimal nearOne = BigDecimal.ONE.add(BigDecimal.valueOf(x.signum(), precision + 2));
            return DecimalNum.valueOf(nearOne.round(this.mathContext), this.mathContext);
        }
        final int n;
        if (x.abs().compareTo(BigDecimal.ONE) <= 0) {
            n = 0;
        } else {
            final BigDecimal quotient = x.divide(lnTen(MathContext.DECIMAL64), MathContext.DECIMAL64)
                    .setScale(0, RoundingMode.HALF_EVEN);
            if (quotient.abs().compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) {
                return NaN;
            }
            n = quotient.intValueExact();
        }
        final BigDecimal multiple = BigDecimal.valueOf(n);
        final Function<MathContext, BigDecimal> expReduced = working -> {
            final BigDecimal r;
            if (n == 0) {
                r = x;
            } else {
                // n ln(10) needs as many more digits of ln(10) as n has, so r keeps
                // the working precision
                final MathContext reduction = new MathContext(working.getPrecision() + (int) integerDigits + 2,
                        RoundingMode.HALF_EVEN);
                r = x.subtract(lnTen(reduction).multiply(multiple, reduction), reduction);
            }
            return r.signum() < 0 ? BigDecimal.ONE.divide(expTaylor(r.negate(), working), working)
                    : expTaylor(r, working);
        };
        try {
            // scaling by a power of ten is exact, so e^r rounds like e^x
            return DecimalNum.valueOf(roundCorrectly(expReduced, this.mathContext, x.precision()).scaleByPowerOfTen(n),
                    this.mathContext);
        } catch (ArithmeticException e) {
            // the decimal exponent of the result overflows the int scale
            return NaN;
        }
    }

    /**
     * Throws if the context cannot hold a rounded transcendental result.
     */
    private void requireInexactResultSupported(final String operation) {
        if (this.mathContext.getPrecision() == 0 || this.mathContext.getRoundingMode() == RoundingMode.UNNECESSARY) {
            throw new ArithmeticException(
                    operation + " of " + this.delegate + " has no exact decimal representation in " + this.mathContext);
        }
    }

    /**
     * Rounds the value of a transcendental function to the context.
     *
     * <p>
     * The approximation at a working precision {@code W} is assumed to lie within
     * {@code 10^(3 + digits(W))} units in its last place of the exact value
     * ({@link #TRANSCENDENTAL_ERROR_SLACK_DIGITS}). If both ends of that interval
     * round to the same value in the context's rounding mode, so does the exact
     * value, because rounding is monotonic, provided the assumed bound holds (it is
     * a conservative estimate, not a proven bound); otherwise the exact value lies
     * close to a rounding boundary and the guard digits are doubled. The exact
     * logarithm or exponential of a decimal other than one or zero is irrational,
     * so it is never a boundary itself, but it can lie arbitrarily close to one;
     * the working precision stops at {@code 2 (p + a) + 64} digits for a context
     * precision {@code p} and an argument of {@code a} digits, where the
     * approximation is rounded as is, so a result off by one unit in the last place
     * needs an exact value within about {@code 10^-(2 (p + a) + 50)} relative of a
     * boundary.
     *
     * @param approximation     the function value at a working precision
     * @param context           the context to round to, with a limited precision
     *                          and a rounding mode other than
     *                          {@link RoundingMode#UNNECESSARY}
     * @param argumentPrecision the number of digits of the argument
     * @return the function value rounded to {@code context}
     */
    private static BigDecimal roundCorrectly(final Function<MathContext, BigDecimal> approximation,
            final MathContext context, final int argumentPrecision) {
        final int precision = context.getPrecision();
        final long maximumWorkingPrecision = 2L * precision + 2L * argumentPrecision + 64L;
        int guardDigits = TRANSCENDENTAL_GUARD_DIGITS;
        while (true) {
            final int workingPrecision = Math.addExact(precision, guardDigits);
            final BigDecimal value = approximation.apply(new MathContext(workingPrecision, RoundingMode.HALF_EVEN));
            if (workingPrecision >= maximumWorkingPrecision) {
                return value.round(context);
            }
            // units in the last place of the working precision times the slack
            final long exponent = (long) value.precision() - value.scale() - 1;
            final int slack = TRANSCENDENTAL_ERROR_SLACK_DIGITS + Integer.toString(workingPrecision).length();
            final BigDecimal error = BigDecimal.ONE
                    .scaleByPowerOfTen(Math.toIntExact(exponent - workingPrecision + 1 + slack));
            final BigDecimal low = value.subtract(error).round(context);
            final BigDecimal high = value.add(error).round(context);
            if (low.compareTo(high) == 0) {
                return value.round(context);
            }
            guardDigits = Math.multiplyExact(guardDigits, 2);
        }
    }

    /**
     * {@code ln(x)} for a positive {@code x} other than one, at the working
     * precision.
     */
    private static BigDecimal naturalLog(final BigDecimal x, final MathContext working) {
        // x = m * 10^exponent with 0.3 <= m < 3, so |ln(m)| < 1.21 never cancels
        // against exponent * ln(10), whose magnitude is at least 2.3
        long exponent = (long) x.precision() - x.scale() - 1;
        BigDecimal mantissa = new BigDecimal(x.unscaledValue(), x.precision() - 1);
        if (mantissa.compareTo(THREE) >= 0) {
            mantissa = mantissa.movePointLeft(1);
            exponent++;
        }
        BigDecimal result = mantissa.compareTo(BigDecimal.ONE) == 0 ? BigDecimal.ZERO
                : naturalLogNearOne(mantissa, working);
        if (exponent != 0) {
            final BigDecimal exponentValue = BigDecimal.valueOf(exponent);
            final MathContext scaled = new MathContext(working.getPrecision() + exponentValue.precision(),
                    RoundingMode.HALF_EVEN);
            final BigDecimal lnTen = lnTen(scaled);
            result = result.add(lnTen.multiply(exponentValue, scaled), working);
        }
        return result;
    }

    /**
     * {@code ln(10)} rounded to the given context, computed once per precision
     * increase.
     */
    private static BigDecimal lnTen(final MathContext context) {
        BigDecimal cached = lnTenCache;
        if (cached.precision() < context.getPrecision() + 2) {
            cached = naturalLogNearOne(BigDecimal.TEN,
                    new MathContext(context.getPrecision() + 2, RoundingMode.HALF_EVEN));
            lnTenCache = cached;
        }
        return cached.round(context);
    }

    /**
     * {@code ln(m)} for a moderate positive {@code m} other than one: square roots
     * bring {@code m} within {@link #LOG_SERIES_DISTANCE} of one, then
     * {@code ln(m) = 2 atanh(z)} with {@code z = (m - 1) / (m + 1)} converges by at
     * least four digits per term.
     */
    private static BigDecimal naturalLogNearOne(BigDecimal m, final MathContext working) {
        // each square root doubles the error of the final sum, so carry digits for
        // the roots taken (at most about 10 for m in [0.3, 10])
        final MathContext inner = new MathContext(working.getPrecision() + 4, RoundingMode.HALF_EVEN);
        int roots = 0;
        while (m.subtract(BigDecimal.ONE).abs().compareTo(LOG_SERIES_DISTANCE) > 0) {
            m = m.sqrt(inner);
            roots++;
        }
        final BigDecimal z = m.subtract(BigDecimal.ONE).divide(m.add(BigDecimal.ONE), inner);
        final BigDecimal zSquared = z.multiply(z, inner);
        BigDecimal power = z;
        BigDecimal sum = z;
        for (int k = 3;; k += 2) {
            power = power.multiply(zSquared, inner);
            final BigDecimal next = sum.add(power.divide(BigDecimal.valueOf(k), inner), inner);
            if (next.compareTo(sum) == 0) {
                break;
            }
            sum = next;
        }
        return sum.multiply(BigDecimal.TWO.pow(roots + 1), working);
    }

    /**
     * {@code e^r} for {@code 0 <= r <= 1.2}, by its Taylor series; every term is
     * positive.
     */
    private static BigDecimal expTaylor(final BigDecimal r, final MathContext working) {
        BigDecimal term = BigDecimal.ONE;
        BigDecimal sum = BigDecimal.ONE;
        for (int i = 1;; i++) {
            term = term.multiply(r, working).divide(BigDecimal.valueOf(i), working);
            final BigDecimal next = sum.add(term, working);
            if (next.compareTo(sum) == 0) {
                return sum;
            }
            sum = next;
        }
    }

    @Override
    public Num abs() {
        return new DecimalNum(this.delegate.abs(), this.mathContext);
    }

    @Override
    public Num negate() {
        return new DecimalNum(this.delegate.negate(), this.mathContext);
    }

    @Override
    public boolean isZero() {
        return this.delegate.signum() == 0;
    }

    @Override
    public boolean isPositive() {
        return this.delegate.signum() > 0;
    }

    @Override
    public boolean isPositiveOrZero() {
        return this.delegate.signum() >= 0;
    }

    @Override
    public boolean isNegative() {
        return this.delegate.signum() < 0;
    }

    @Override
    public boolean isNegativeOrZero() {
        return this.delegate.signum() <= 0;
    }

    @Override
    public boolean isEqual(final Num other) {
        return !other.isNaN() && compareTo(other) == 0;
    }

    /**
     * Checks if this value matches another to a precision.
     *
     * @param other     the other value, not null
     * @param precision the int precision
     * @return true if this matches the specified value to a precision, false
     *         otherwise
     */
    public boolean matches(final Num other, final int precision) {
        final Num otherNum = DecimalNum.valueOf(other.toString(), this.mathContext);
        final Num thisNum = DecimalNum.valueOf(this.toString(), this.mathContext);
        if (thisNum.toString().equals(otherNum.toString())) {
            return true;
        }
        if (log.isDebugEnabled()) {
            log.debug("{} from {} does not match", thisNum, this);
            log.debug("{} from {} to precision {}", otherNum, other, precision);
        }
        return false;
    }

    /**
     * Checks if this value matches another within an offset.
     *
     * @param other the other value, not null
     * @param delta the {@link Num} offset
     * @return true if this matches the specified value within an offset, false
     *         otherwise
     */
    public boolean matches(final Num other, final Num delta) {
        final Num result = this.minus(other);
        if (!result.isGreaterThan(delta)) {
            return true;
        }
        if (log.isDebugEnabled()) {
            log.debug("{} does not match", this);
            log.debug("{} within offset {}", other, delta);
        }
        return false;
    }

    @Override
    public boolean isGreaterThan(final Num other) {
        return !other.isNaN() && compareTo(other) > 0;
    }

    @Override
    public boolean isGreaterThanOrEqual(final Num other) {
        return !other.isNaN() && compareTo(other) > -1;
    }

    @Override
    public boolean isLessThan(final Num other) {
        return !other.isNaN() && compareTo(other) < 0;
    }

    @Override
    public boolean isLessThanOrEqual(final Num other) {
        return !other.isNaN() && this.delegate.compareTo(((DecimalNum) other).delegate) < 1;
    }

    /**
     * @return the {@code Num} whose value is the smaller of this {@code Num} and
     *         {@code other}. If they are equal, as defined by the
     *         {@link #compareTo(Num) compareTo} method, {@code this} is returned.
     */
    @Override
    public Num min(final Num other) {
        return other.isNaN() ? NaN : (compareTo(other) <= 0 ? this : other);
    }

    /**
     * @return the {@code Num} whose value is the greater of this {@code Num} and
     *         {@code other}. If they are equal, as defined by the
     *         {@link #compareTo(Num) compareTo} method, {@code this} is returned.
     */
    @Override
    public Num max(final Num other) {
        return other.isNaN() ? NaN : (compareTo(other) >= 0 ? this : other);
    }

    @Override
    public int hashCode() {
        try {
            return this.delegate.stripTrailingZeros().hashCode();
        } catch (ArithmeticException scaleOverflow) {
            // The stripped scale would fall below Integer.MIN_VALUE, so no equal value
            // has a representable stripped form either; hash the normalized parts.
            final BigDecimal strippedUnscaled = new BigDecimal(this.delegate.unscaledValue()).stripTrailingZeros();
            final long scale = (long) this.delegate.scale() + strippedUnscaled.scale();
            return 31 * strippedUnscaled.unscaledValue().hashCode() + Long.hashCode(scale);
        }
    }

    /**
     * <b>Warning:</b> This method returns {@code true} if {@code this} and
     * {@code obj} are both {@link NaN#NaN}.
     *
     * @return true if {@code this} object is the same as the {@code obj} argument,
     *         as defined by the {@link #compareTo(Num) compareTo} method; false
     *         otherwise.
     */
    @Override
    public boolean equals(final Object obj) {
        if (!(obj instanceof DecimalNum)) {
            return false;
        }
        return this.delegate.compareTo(((DecimalNum) obj).delegate) == 0;
    }

    @Override
    public int compareTo(final Num other) {
        return other.isNaN() ? 0 : this.delegate.compareTo(((DecimalNum) other).delegate);
    }

    @Override
    public String toString() {
        return this.delegate.toString();
    }

    /**
     * Returns a {@code Num} whose value is <code>(this<sup>n</sup>)</code>.
     *
     * <p>
     * If {@code n} is {@link NaN} or infinite (including primitive-backed values),
     * or if calculating the power produces an undefined or infinite value (such as
     * taking a fractional power of a negative number or dividing by zero),
     * {@link NaN#NaN} is returned.
     *
     * @param n power to raise this {@code Num} to
     * @return <code>this<sup>n</sup></code>, or {@link NaN#NaN} if invalid,
     *         infinite or beyond {@link BigDecimal#pow(int, MathContext)}
     */
    @Override
    public Num pow(final Num n) {
        if (!Num.isFinite(n)) {
            return NaN;
        }
        if (this.isZero() && n.isNegative()) {
            return NaN;
        }

        try {
            return powFinite(n instanceof DecimalNum dn ? dn : DecimalNum.valueOf(n));
        } catch (ArithmeticException e) {
            return NaN;
        }
    }

    private Num powFinite(final DecimalNum decimalN) {

        // There is no BigDecimal.pow(BigDecimal). We could do:
        // double Math.pow(double delegate.doubleValue(), double n)
        // But that could overflow any of the three doubles.
        // Instead perform:
        // x^(a+b) = x^a * x^b
        // Where:
        // n = a+b
        // a is a whole number (make sure it doesn't overflow int)
        // remainder 0 <= b < 1
        // So:
        // x^a uses DecimalNum ((DecimalNum) x).pow(int a) cannot overflow Num
        // x^b uses double Math.pow(double x, double b) cannot overflow double because b
        // < 1.
        // As suggested: https://stackoverflow.com/a/3590314

        // get n = a+b, same precision as n
        final BigDecimal aplusb = decimalN.delegate;
        // get the remainder 0 <= b < 1, looses precision as double
        final BigDecimal b = aplusb.remainder(BigDecimal.ONE);
        // bDouble looses precision
        final double bDouble = b.doubleValue();
        // get the whole number a
        final BigDecimal a = aplusb.subtract(b);
        // convert a to an int, fails on overflow
        final int aInt = a.intValueExact();
        // a fractional power of a negative base is undefined; detect it before x^a,
        // which BigDecimal rejects for negative whole parts at unlimited precision
        if (this.delegate.signum() < 0 && b.signum() != 0) {
            return NaN;
        }
        // x^a at the working precision plus guard digits: an exact power grows by
        // digits(x) * a digits, which stalls large exponents, and the result is
        // rounded to mathContext anyway.
        final int precision = this.mathContext.getPrecision();
        final BigDecimal xpowa;
        if (precision == 0) {
            // Unlimited precision: exact positive powers are size-capped and negative
            // powers round to DEFAULT_PRECISION (1/x^k need not terminate).
            xpowa = exactPow(aInt);
        } else {
            xpowa = this.delegate.pow(aInt,
                    new MathContext(precision + POW_GUARD_DIGITS, this.mathContext.getRoundingMode()));
        }
        // use double pow(double, double)
        final double xpowb = Math.pow(this.delegate.doubleValue(), bDouble);
        if (!Double.isFinite(xpowb)) {
            return NaN;
        }
        // use PrecisionNum.multiply(PrecisionNum)
        final BigDecimal result = xpowa.multiply(BigDecimal.valueOf(xpowb));
        return new DecimalNum(result.toString(), this.mathContext);
    }

    @Serial
    private void readObject(final ObjectInputStream stream) throws IOException, ClassNotFoundException {
        stream.defaultReadObject();
        if (this.delegate == null) {
            throw new InvalidObjectException("Delegate BigDecimal must not be null");
        }
        if (this.mathContext == null) {
            throw new InvalidObjectException("MathContext must not be null");
        }
    }

    @Serial
    private void readObjectNoData() throws InvalidObjectException {
        throw new InvalidObjectException("DecimalNum class data is required");
    }

}
