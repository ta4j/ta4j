/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.lppl;

import java.util.Arrays;
import java.util.Objects;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.num.Num;

/**
 * LPPLS Confidence scan: fits the log-periodic power law singularity model to
 * every window ending at the current bar and counts the qualified fits.
 *
 * <p>
 * The model is
 *
 * <pre>
 * ln p(t) = A + B (tc - t)^m + C1 (tc - t)^m cos(omega ln(tc - t)) + C2 (tc - t)^m sin(omega ln(tc - t))
 * </pre>
 *
 * calibrated with the Filimonov-Sornette method: only {@code (tc, m, omega)}
 * are searched, over {@code tc in [t2 - 0.2dt, t2 + 0.2dt]},
 * {@code m in [0, 2]} and {@code omega in [1, 50]}, and {@code A, B, C1, C2}
 * are solved by ordinary least squares for every candidate. A deterministic 15
 * x 8 x 12 grid seeds the search and the best 3 seeds are refined with
 * Nelder-Mead.
 *
 * <p>
 * A fit qualifies (Filter 1) when {@code m in [0.01, 1.2]},
 * {@code omega in [2, 25]}, {@code tc in [t2 - 0.05dt, t2 + 0.1dt]}, it
 * completes at least 2.5 oscillations and its damping {@code m|B| / (omega|C|)}
 * is at least 0.8. {@code B < 0} marks a positive bubble and {@code B > 0} a
 * negative bubble. These bounds are the published values and are intentionally
 * not configurable.
 *
 * <p>
 * At index {@code t2} the scan reads only bars {@code t2 - maxWindow + 1}
 * through {@code t2}, so it has no look-ahead. Each bar costs one calibration
 * per window, so compute it on daily or 4-hour closes and let faster strategies
 * read the latest value; do not run it on intraday bars. Use
 * {@link #shortScale(BarSeries)} or {@link #longScale(BarSeries)} for the
 * standard window ranges, and share one scan between
 * {@link LPPLSConfidenceIndicator} and
 * {@link LPPLSCriticalTimeProximityIndicator} so each bar is calibrated once.
 *
 * <p>
 * Bars before the largest window is available, and windows containing a
 * missing, non-finite or non-positive price, return
 * {@link LPPLSConfidence#undefined()}.
 *
 * @since 0.30.2
 */
public final class LPPLSConfidenceScanIndicator extends CachedIndicator<LPPLSConfidence> {

    /** Smallest short-scale window, in bars. */
    public static final int SHORT_MIN_WINDOW = 40;
    /** Largest short-scale window, in bars. */
    public static final int SHORT_MAX_WINDOW = 120;
    /** Short-scale window step, in bars. */
    public static final int SHORT_WINDOW_STEP = 4;
    /** Smallest long-scale window, in bars. */
    public static final int LONG_MIN_WINDOW = 125;
    /** Largest long-scale window, in bars. */
    public static final int LONG_MAX_WINDOW = 750;
    /** Long-scale window step, in bars. */
    public static final int LONG_WINDOW_STEP = 5;

    static final int MINIMUM_WINDOW = 10;
    static final int MAXIMUM_WINDOW = 5_000;
    static final int MAXIMUM_WINDOW_COUNT = 1_000;

    private final Indicator<Num> priceIndicator;
    private final int minWindow;
    private final int maxWindow;
    private final int windowStep;

    /**
     * Creates a scan over close prices.
     *
     * @param series     underlying bar series
     * @param minWindow  smallest window, in bars
     * @param maxWindow  largest window, in bars
     * @param windowStep window size increment, in bars
     * @since 0.30.2
     */
    public LPPLSConfidenceScanIndicator(BarSeries series, int minWindow, int maxWindow, int windowStep) {
        this(new ClosePriceIndicator(Objects.requireNonNull(series, "series")), minWindow, maxWindow, windowStep);
    }

    /**
     * Creates a scan over a positive price source.
     *
     * @param priceIndicator positive price source
     * @param minWindow      smallest window, in bars (at least 10)
     * @param maxWindow      largest window, in bars (at most 5,000)
     * @param windowStep     window size increment, in bars
     * @throws IllegalArgumentException when the windows are out of range or would
     *                                  scan more than 1,000 windows
     * @since 0.30.2
     */
    public LPPLSConfidenceScanIndicator(Indicator<Num> priceIndicator, int minWindow, int maxWindow, int windowStep) {
        super(requirePriceIndicator(priceIndicator));
        if (minWindow < MINIMUM_WINDOW || maxWindow < minWindow || maxWindow > MAXIMUM_WINDOW) {
            throw new IllegalArgumentException(
                    "windows must satisfy " + MINIMUM_WINDOW + " <= minWindow <= maxWindow <= " + MAXIMUM_WINDOW);
        }
        if (windowStep < 1) {
            throw new IllegalArgumentException("windowStep must be positive");
        }
        if ((maxWindow - minWindow) / windowStep + 1 > MAXIMUM_WINDOW_COUNT) {
            throw new IllegalArgumentException("a scan may cover at most " + MAXIMUM_WINDOW_COUNT + " windows");
        }
        this.priceIndicator = priceIndicator;
        this.minWindow = minWindow;
        this.maxWindow = maxWindow;
        this.windowStep = windowStep;
    }

    /**
     * @param series underlying bar series
     * @return the short-scale scan: windows of 40 to 120 bars, step 4
     * @since 0.30.2
     */
    public static LPPLSConfidenceScanIndicator shortScale(BarSeries series) {
        return new LPPLSConfidenceScanIndicator(series, SHORT_MIN_WINDOW, SHORT_MAX_WINDOW, SHORT_WINDOW_STEP);
    }

    /**
     * @param series underlying bar series
     * @return the long-scale scan: windows of 125 to 750 bars, step 5
     * @since 0.30.2
     */
    public static LPPLSConfidenceScanIndicator longScale(BarSeries series) {
        return new LPPLSConfidenceScanIndicator(series, LONG_MIN_WINDOW, LONG_MAX_WINDOW, LONG_WINDOW_STEP);
    }

    private static Indicator<Num> requirePriceIndicator(Indicator<Num> priceIndicator) {
        Indicator<Num> source = Objects.requireNonNull(priceIndicator, "priceIndicator");
        if (source.getBarSeries() == null) {
            throw new IllegalArgumentException("priceIndicator must expose a backing BarSeries");
        }
        return source;
    }

    @Override
    protected LPPLSConfidence calculate(int index) {
        int startIndex = index - maxWindow + 1;
        if (startIndex < priceIndicator.getCountOfUnstableBars()) {
            return LPPLSConfidence.undefined();
        }
        double[] logPrices = readLogPrices(startIndex, index);
        if (logPrices == null) {
            return LPPLSConfidence.undefined();
        }
        int windowCount = windowCount();
        int positive = 0;
        int negative = 0;
        double[] positiveOffsets = new double[windowCount];
        double[] negativeOffsets = new double[windowCount];
        for (int ordinal = 0; ordinal < windowCount; ordinal++) {
            // Derived from the ordinal so a large step cannot overflow the loop.
            int window = minWindow + ordinal * windowStep;
            double[] windowPrices = Arrays.copyOfRange(logPrices, logPrices.length - window, logPrices.length);
            LPPLSCalibrator.Fit fit = LPPLSCalibrator.fit(windowPrices);
            if (fit == null) {
                continue;
            }
            LPPLSBubble bubble = fit.qualify();
            if (bubble == LPPLSBubble.POSITIVE) {
                positiveOffsets[positive++] = fit.criticalTimeOffset();
            } else if (bubble == LPPLSBubble.NEGATIVE) {
                negativeOffsets[negative++] = fit.criticalTimeOffset();
            }
        }
        return new LPPLSConfidence(windowCount, positive, negative, proximity(positiveOffsets, positive),
                proximity(negativeOffsets, negative));
    }

    /**
     * Reads the largest window from one consistent snapshot of the series. When
     * bars are pruned or history is revised during the read, the read is retried a
     * bounded number of times; after that, or when a source value is transient, the
     * result is marked transient so it is not cached.
     *
     * @return centered log prices, or {@code null} when no defined window exists
     */
    private double[] readLogPrices(int startIndex, int index) {
        BarSeries series = getBarSeries();
        for (int attempt = 0;; attempt++) {
            if (seriesChangeRetriesExhausted(attempt)) {
                return null;
            }
            int removedBarsCount = series.getRemovedBarsCount();
            long barHistoryRevision = series.getBarHistoryRevision();
            if (startIndex < series.getBeginIndex()) {
                return null;
            }
            double[] logPrices;
            try {
                logPrices = centeredLogPrices(startIndex, index);
            } catch (TransientValueException transientRead) {
                markResultTransient();
                return null;
            }
            if (series.getRemovedBarsCount() == removedBarsCount
                    && series.getBarHistoryRevision() == barHistoryRevision) {
                return logPrices;
            }
        }
    }

    /**
     * Reads the largest window as log prices centered on the current bar. The
     * centering keeps the least-squares system well conditioned for any price
     * level; it shifts only {@code A}. Prices convert to {@code double} after the
     * logarithm because the calibration is primitive-only.
     */
    private double[] centeredLogPrices(int startIndex, int index) {
        Num reference = readNonTransient(priceIndicator::getValue, index);
        if (!Num.isFinite(reference) || !reference.isPositive()) {
            return null;
        }
        double[] logPrices = new double[index - startIndex + 1];
        for (int i = startIndex; i <= index; i++) {
            Num value = readNonTransient(priceIndicator::getValue, i);
            if (!Num.isFinite(value) || !value.isPositive()) {
                return null;
            }
            double logRatio = logRatio(value, reference);
            if (!Double.isFinite(logRatio)) {
                return null;
            }
            logPrices[i - startIndex] = logRatio;
        }
        return logPrices;
    }

    /**
     * @return {@code ln(value / reference)}, or {@code NaN} when the active decimal
     *         context cannot represent the ratio or its logarithm
     */
    private static double logRatio(Num value, Num reference) {
        try {
            Num ratio = value.dividedBy(reference);
            if (Num.isFinite(ratio) && ratio.isPositive()) {
                return ratio.log().doubleValue();
            }
        } catch (ArithmeticException unrepresentableRatio) {
            // Fall through to the difference of logarithms.
        }
        try {
            return value.log().minus(reference.log()).doubleValue();
        } catch (ArithmeticException unrepresentableLog) {
            return Double.NaN;
        }
    }

    private static double proximity(double[] offsets, int count) {
        if (count == 0) {
            return Double.NaN;
        }
        double[] sorted = Arrays.copyOf(offsets, count);
        Arrays.sort(sorted);
        double median = (count & 1) == 1 ? sorted[count / 2] : (sorted[count / 2 - 1] + sorted[count / 2]) * 0.5;
        return 1.0 - Math.max(0.0, Math.min(1.0, median));
    }

    /**
     * @return number of windows scanned per bar
     * @since 0.30.2
     */
    public int windowCount() {
        return (maxWindow - minWindow) / windowStep + 1;
    }

    /**
     * @return source unstable bars plus the bars before the largest window fills,
     *         capped at {@link Integer#MAX_VALUE}
     * @since 0.30.2
     */
    @Override
    public int getCountOfUnstableBars() {
        return (int) Math.min(Integer.MAX_VALUE, (long) priceIndicator.getCountOfUnstableBars() + maxWindow - 1);
    }

    /**
     * @return source price indicator
     * @since 0.30.2
     */
    public Indicator<Num> getPriceIndicator() {
        return priceIndicator;
    }

    /**
     * @return smallest window, in bars
     * @since 0.30.2
     */
    public int getMinWindow() {
        return minWindow;
    }

    /**
     * @return largest window, in bars
     * @since 0.30.2
     */
    public int getMaxWindow() {
        return maxWindow;
    }

    /**
     * @return window size increment, in bars
     * @since 0.30.2
     */
    public int getWindowStep() {
        return windowStep;
    }
}
