/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.num.Num;

import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.ta4j.core.num.NaN.NaN;

/**
 * Indicator that returns the price at swing points that are already confirmed
 * at their own bar, and NaN elsewhere.
 * <p>
 * {@link #getValue(int)} is causal: the value at an index uses only the swing
 * points confirmed by that index. Most swing points are confirmed on a later
 * bar: a fractal needs its following bars, a ZigZag swing usually needs a later
 * reversal. Such a swing point is never marked, neither at its own index, where
 * the value stays NaN after the confirmation, nor at the bar that confirms it.
 * <p>
 * To highlight all swing points of a series on a chart, without lines between
 * them, use {@link #getSwingPointIndexes()} with {@link #getPriceIndicator()}.
 * The charts in ta4j-examples draw their swing markers this way. These indexes
 * are known only in retrospect, so do not use them as trading signals at the
 * swing bar.
 *
 * @see RecentSwingIndicator
 * @see <a href=
 *      "https://www.investopedia.com/terms/s/swinghigh.asp">Investopedia: Swing
 *      High</a>
 * @see <a href=
 *      "https://www.investopedia.com/terms/s/swinglow.asp">Investopedia: Swing
 *      Low</a>
 * @since 0.20
 */
public class SwingPointMarkerIndicator extends CachedIndicator<Num> {

    private final RecentSwingIndicator swingIndicator;
    private final Indicator<Num> priceIndicator;
    private final int unstableBars;

    /**
     * Constructs a SwingPointMarkerIndicator from a swing indicator.
     * <p>
     * The price indicator is automatically derived from the swing indicator to
     * ensure consistency.
     * <p>
     * As new bars confirm further swing points, {@link #getSwingPointIndexes()}
     * includes them. The values of earlier bars do not change.
     *
     * @param series         the bar series (must match the series used by the swing
     *                       indicator)
     * @param swingIndicator the swing indicator to use for identifying swing points
     *                       (can be a swing high or swing low indicator)
     * @throws IllegalArgumentException if the series does not match the swing
     *                                  indicator's series
     * @since 0.20
     */
    public SwingPointMarkerIndicator(BarSeries series, RecentSwingIndicator swingIndicator) {
        this(validatedConfig(series, swingIndicator));
    }

    private SwingPointMarkerIndicator(Config config) {
        super(config.priceIndicator());
        this.swingIndicator = config.swingIndicator();
        this.priceIndicator = config.priceIndicator();
        this.unstableBars = config.unstableBars();
    }

    private static Config validatedConfig(BarSeries series, RecentSwingIndicator swingIndicator) {
        BarSeries validatedSeries = Objects.requireNonNull(series, "Series cannot be null");
        RecentSwingIndicator validatedSwingIndicator = Objects.requireNonNull(swingIndicator,
                "Swing indicator cannot be null");
        Indicator<Num> priceIndicator = Objects.requireNonNull(validatedSwingIndicator.getPriceIndicator(),
                "Swing indicator must provide a price indicator");
        BarSeries swingSeries = validatedSwingIndicator.getBarSeries();
        if (swingSeries == null || !swingSeries.equals(validatedSeries)) {
            throw new IllegalArgumentException("The swing indicator's series must match the provided series");
        }
        return new Config(validatedSwingIndicator, priceIndicator, validatedSwingIndicator.getCountOfUnstableBars());
    }

    @Override
    protected Num calculate(int index) {
        // Check if the current index is a swing point confirmed by index. A swing
        // confirmed on a later bar stays unmarked, so that the value is causal.
        // getLatestSwingIndex(index) is not enough: it returns the most recent swing
        // point at or before the index, not whether the index itself is a swing point.
        final List<Integer> swingPointIndexes = swingIndicator.getSwingPointIndexesBetween(index, index);
        if (swingPointIndexes.contains(index)) {
            return priceIndicator.getValue(index);
        }
        return NaN;
    }

    @Override
    public int getCountOfUnstableBars() {
        return unstableBars;
    }

    /**
     * Returns the set of swing point indexes identified by this indicator.
     * <p>
     * This method dynamically queries the swing indicator to get all currently
     * confirmed swing points up to the end of the series, including those confirmed
     * after their own bar, for which {@link #getValue(int)} returns NaN.
     *
     * @return an unmodifiable set containing the swing point indexes
     * @since 0.20
     */
    public Set<Integer> getSwingPointIndexes() {
        return Set.copyOf(swingIndicator.getSwingPointIndexes());
    }

    /**
     * Returns the swing indicator that supplies the swing point indexes.
     *
     * @return the underlying swing indicator
     * @since 0.20
     */
    public RecentSwingIndicator getSwingIndicator() {
        return swingIndicator;
    }

    /**
     * Returns the price indicator used to fetch values at swing point indexes.
     *
     * @return the price indicator associated with the swing indicator
     * @since 0.20
     */
    public Indicator<Num> getPriceIndicator() {
        return priceIndicator;
    }

    private record Config(RecentSwingIndicator swingIndicator, Indicator<Num> priceIndicator, int unstableBars) {
    }
}
