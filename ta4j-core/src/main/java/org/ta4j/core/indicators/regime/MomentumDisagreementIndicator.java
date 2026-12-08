/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.regime;

import java.util.Objects;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.Trade.TradeType;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.LogReturnIndicator;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * Momentum disagreement: how strongly fast momentum runs against the slow
 * trend, after Goulding, Harvey and Mazzoleni ("Momentum Turning Points").
 *
 * <pre>
 * SLOW[i] = sign(ln(price[i] / price[i - slowBarCount]))
 * FAST[i] = ln(price[i] / price[i - fastBarCount]) / (RV_fast[i] * sqrt(fastBarCount))
 * value[i] = max(0, -d * FAST[i])   when SLOW[i] = d
 *          = 0                      otherwise
 * </pre>
 *
 * <p>
 * {@code RV_fast} is the {@link RealizedVolatilityIndicator} over the fast
 * window, so {@code FAST} is a scale-free, volatility-normalized fast return
 * with {@code |FAST| <= sqrt(fastBarCount)}. The direction {@code d} is
 * {@code +1} for a long position and {@code -1} for a short one. The default
 * constructors follow the slow trend ({@code d = SLOW}); the {@link TradeType}
 * overloads fix {@code d} to an open position, so the value is zero while the
 * slow trend disagrees with that position. Positive values mean a "correction"
 * state: the slow trend still agrees with the position, but the fast move
 * opposes it.
 *
 * <p>
 * The defaults are 252 and 21 bars (daily equities). Scale them to the bar
 * size: for continuously traded 1h crypto bars, a 365-day slow and a 21-day
 * fast lookback are 8,760 and 504 bars. Values are {@code NaN} during warm-up
 * ({@code slowBarCount} bars) and when a return or the volatility is undefined
 * or zero. Each bar costs O(1) for sequential reads.
 *
 * @see <a href="https://papers.ssrn.com/sol3/papers.cfm?abstract_id=3489539">
 *      Goulding, Harvey and Mazzoleni, Momentum Turning Points</a>
 * @since 0.30.2
 */
@SuppressFBWarnings(value = "CT_CONSTRUCTOR_THROW", justification = "Fail-fast parameter validation is a documented constructor contract; subclassing remains supported.")
public class MomentumDisagreementIndicator extends CachedIndicator<Num> {

    /** Default slow momentum lookback (one year of daily equity bars). */
    public static final int DEFAULT_SLOW_BAR_COUNT = 252;

    /** Default fast momentum lookback (one month of daily equity bars). */
    public static final int DEFAULT_FAST_BAR_COUNT = 21;

    private final Indicator<Num> priceIndicator;
    private final int slowBarCount;
    private final int fastBarCount;
    private final TradeType positionType;
    private final transient LogReturnIndicator slowReturn;
    private final transient LogReturnIndicator fastReturn;
    private final transient RealizedVolatilityIndicator fastVolatility;

    /**
     * Creates trend-following momentum disagreement of close prices with 252- and
     * 21-bar lookbacks.
     *
     * @param series bar series
     * @since 0.30.2
     */
    public MomentumDisagreementIndicator(BarSeries series) {
        this(new ClosePriceIndicator(series), DEFAULT_SLOW_BAR_COUNT, DEFAULT_FAST_BAR_COUNT);
    }

    /**
     * Creates trend-following momentum disagreement: the direction is the sign of
     * the slow return.
     *
     * @param priceIndicator positive price source
     * @param slowBarCount   slow lookback (greater than {@code fastBarCount})
     * @param fastBarCount   fast lookback (at least 2)
     * @since 0.30.2
     */
    public MomentumDisagreementIndicator(Indicator<Num> priceIndicator, int slowBarCount, int fastBarCount) {
        this(priceIndicator, slowBarCount, fastBarCount, null);
    }

    /**
     * Creates momentum disagreement for a fixed position direction.
     *
     * @param priceIndicator positive price source
     * @param slowBarCount   slow lookback (greater than {@code fastBarCount})
     * @param fastBarCount   fast lookback (at least 2)
     * @param positionType   {@link TradeType#BUY} for a long position,
     *                       {@link TradeType#SELL} for a short one, or {@code null}
     *                       to follow the slow trend
     * @since 0.30.2
     */
    public MomentumDisagreementIndicator(Indicator<Num> priceIndicator, int slowBarCount, int fastBarCount,
            TradeType positionType) {
        super(Objects.requireNonNull(priceIndicator, "priceIndicator must not be null"));
        if (fastBarCount < 2) {
            throw new IllegalArgumentException("fastBarCount must be >= 2");
        }
        if (slowBarCount <= fastBarCount) {
            throw new IllegalArgumentException("slowBarCount must be > fastBarCount");
        }
        this.priceIndicator = priceIndicator;
        this.slowBarCount = slowBarCount;
        this.fastBarCount = fastBarCount;
        this.positionType = positionType;
        this.slowReturn = new LogReturnIndicator(priceIndicator, slowBarCount);
        this.fastReturn = new LogReturnIndicator(priceIndicator, fastBarCount);
        this.fastVolatility = new RealizedVolatilityIndicator(priceIndicator, fastBarCount);
    }

    @Override
    protected Num calculate(int index) {
        if (index < getBarSeries().getBeginIndex() + getCountOfUnstableBars()) {
            return NaN.NaN;
        }
        Num slow = slowReturn.getValue(index);
        Num fast = fastMomentum(index);
        if (!Num.isFinite(slow) || !Num.isFinite(fast)) {
            return NaN.NaN;
        }
        NumFactory numFactory = getBarSeries().numFactory();
        int slowSign = slow.isPositive() ? 1 : slow.isNegative() ? -1 : 0;
        int direction = positionType == null ? slowSign : positionType == TradeType.BUY ? 1 : -1;
        if (slowSign == 0 || slowSign != direction) {
            return numFactory.zero();
        }
        Num opposing = direction > 0 ? fast.negate() : fast;
        return opposing.isPositive() ? opposing : numFactory.zero();
    }

    /**
     * Returns the volatility-normalized fast momentum {@code FAST} at an index.
     *
     * @param index bar index
     * @return fast return divided by {@code RV_fast * sqrt(fastBarCount)}, or
     *         {@code NaN} when undefined
     * @since 0.30.2
     */
    public Num fastMomentum(int index) {
        if (index < getBarSeries().getBeginIndex() + fastVolatility.getCountOfUnstableBars()) {
            return NaN.NaN;
        }
        Num fast = fastReturn.getValue(index);
        Num volatility = fastVolatility.getValue(index);
        if (!Num.isFinite(fast) || !Num.isFinite(volatility) || !volatility.isPositive()) {
            return NaN.NaN;
        }
        Num scale = volatility.multipliedBy(getBarSeries().numFactory().numOf(fastBarCount).sqrt());
        Num normalized = fast.dividedBy(scale);
        return Num.isFinite(normalized) ? normalized : NaN.NaN;
    }

    /**
     * {@inheritDoc}
     *
     * @since 0.30.2
     */
    @Override
    public int getCountOfUnstableBars() {
        return Math.max(slowReturn.getCountOfUnstableBars(), fastVolatility.getCountOfUnstableBars());
    }

    /**
     * @return the price source
     * @since 0.30.2
     */
    public Indicator<Num> getPriceIndicator() {
        return priceIndicator;
    }

    /**
     * @return the slow lookback
     * @since 0.30.2
     */
    public int getSlowBarCount() {
        return slowBarCount;
    }

    /**
     * @return the fast lookback
     * @since 0.30.2
     */
    public int getFastBarCount() {
        return fastBarCount;
    }

    /**
     * @return the fixed position direction, or {@code null} when the indicator
     *         follows the slow trend
     * @since 0.30.2
     */
    public TradeType getPositionType() {
        return positionType;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " slowBarCount: " + slowBarCount + " fastBarCount: " + fastBarCount
                + " positionType: " + positionType;
    }
}
