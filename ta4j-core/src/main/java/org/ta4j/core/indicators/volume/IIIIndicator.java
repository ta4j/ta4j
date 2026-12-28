/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.volume;

import static org.ta4j.core.num.NaN.NaN;

import org.ta4j.core.BarSeries;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.helpers.CloseLocationValueIndicator;
import org.ta4j.core.indicators.helpers.VolumeIndicator;
import org.ta4j.core.num.Num;

/**
 * Intraday Intensity Index.
 *
 * <pre>
 * III = (2 * close - high - low) / (high - low) * volume
 * </pre>
 *
 * The position of the close within the bar's range, from {@code -1} at the low
 * to {@code 1} at the high, is weighted by the volume of the bar. A bar without
 * a range has an intensity of zero.
 *
 * @see <a href=
 *      "https://trendspider.com/learning-center/introduction-to-intraday-intensity-index-iii/">https://trendspider.com/learning-center/introduction-to-intraday-intensity-index-iii/</a>
 */
public class IIIIndicator extends CachedIndicator<Num> {

    private final CloseLocationValueIndicator closeLocationValueIndicator;
    private final VolumeIndicator volumeIndicator;

    /**
     * Constructor.
     *
     * @param series the bar series
     */
    public IIIIndicator(BarSeries series) {
        super(series);
        this.closeLocationValueIndicator = new CloseLocationValueIndicator(series);
        this.volumeIndicator = new VolumeIndicator(series);
    }

    @Override
    protected Num calculate(int index) {
        if (index == getBarSeries().getBeginIndex()) {
            return getBarSeries().numFactory().zero();
        }
        final Num closeLocationValue = closeLocationValueIndicator.getValue(index);
        final Num volume = volumeIndicator.getValue(index);
        if (!Num.isFinite(closeLocationValue) || !Num.isFinite(volume)) {
            return NaN;
        }
        try {
            final Num intensity = closeLocationValue.multipliedBy(volume);
            return Num.isFinite(intensity) ? intensity : NaN;
        } catch (ArithmeticException unrepresentable) {
            return NaN;
        }
    }

    @Override
    public int getCountOfUnstableBars() {
        return 0;
    }
}
