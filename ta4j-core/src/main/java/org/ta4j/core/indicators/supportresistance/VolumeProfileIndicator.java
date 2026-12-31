/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.supportresistance;

import static org.ta4j.core.num.NaN.NaN;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.IndicatorUtils;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.VolumeIndicator;
import org.ta4j.core.num.Num;
import org.ta4j.core.num.NumFactory;

/**
 * Volume profile: a histogram of the volume traded per price bin over a
 * look-back window, with its point of control (POC), value area high (VAH) and
 * value area low (VAL).
 *
 * <p>
 * The indicator value is the {@link Level} chosen at construction;
 * {@link #getProfile(int)} returns the whole histogram. For a smoothed density
 * instead of bins see {@link VolumeProfileKDEIndicator}. See <a href=
 * "https://www.investopedia.com/terms/v/volume-profile.asp">Investopedia:
 * Volume Profile</a> for an overview of the trading concept.
 *
 * <p>
 * <strong>Volume assignment.</strong> An OHLCV bar does not record at which
 * prices its volume traded. The whole volume of a bar is assigned to one price,
 * the value of the price indicator at that bar (the close price by default); it
 * is not spread over the range from low to high. The profile is therefore an
 * approximation for aggregated bars and exact for bars that hold a single
 * trade. Bars whose price or volume is not finite, or whose volume is not
 * positive, are ignored and do not widen the price range. So are bars in the
 * warm-up of the price or volume indicator, also with the full history.
 *
 * <p>
 * <strong>Bin boundaries.</strong> A bin contains its lower bound and excludes
 * its upper bound, so a price on a boundary belongs to the bin above it. A
 * price less than a ten-millionth of the bin height below a boundary counts as
 * being on it, so that rounding in the number type does not decide the bin. In
 * double arithmetic this holds while prices are below about a hundred million
 * bin heights.
 * <ul>
 * <li>With a row count, the range from the lowest to the highest price in the
 * window is split into that many bins of equal height. The highest bin also
 * contains its upper bound, the highest price. If all prices are equal, there
 * is one bin whose bounds are both that price.</li>
 * <li>With a tick size, every bin is one tick size high and starts at a
 * multiple of it, so the bins do not move with the window.</li>
 * </ul>
 *
 * <p>
 * <strong>Point of control.</strong> The point of control is the middle of the
 * bin with the most volume. If several bins tie, the one with the lowest price
 * wins.
 *
 * <p>
 * <strong>Value area.</strong> The value area starts with the bin of the point
 * of control and grows one bin at a time until it holds at least 70% of the
 * volume in the window. Each step compares the bin directly below with the bin
 * directly above and adds the one with more volume, or the lower one if they
 * tie. If both are empty, both are stepped over. Once all volume on one side is
 * included, only the other side grows. The value area high is the upper bound
 * of the highest bin with volume that was added, the value area low is the
 * lower bound of the lowest one.
 *
 * <p>
 * Volumes are summed and compared in the number type of the series, without a
 * tolerance. In double arithmetic, sums of fractional volumes such as
 * {@code 0.1 + 0.2} and {@code 0.3} may therefore not tie, and a share of
 * exactly 70% may be missed by a rounding error.
 *
 * <p>
 * Values are {@code NaN} during warm-up, when no bar in the window has usable
 * volume, and when the number type of the series cannot represent the result or
 * a quotient needed to calculate it. In particular, non-flat bins must have
 * distinct bounds and the point of control must lie strictly between its bin's
 * bounds.
 *
 * @since 0.32.1
 */
public class VolumeProfileIndicator extends CachedIndicator<Num> {

    private static final String VALUE_AREA_SHARE = "0.7";

    /**
     * Distance below a boundary that still counts as on it, relative to the bin
     * height. In double arithmetic {@code 0.3 / 0.1} is slightly below 3.
     */
    private static final String BOUNDARY_TOLERANCE = "0.0000001";

    private static final Profile UNDEFINED_PROFILE = new Profile(List.of(), NaN, NaN, NaN, NaN);

    private final Indicator<Num> priceIndicator;
    private final Indicator<Num> volumeIndicator;
    private final int lookbackLength;
    /** Number of bins, or zero when the tick size defines the bins. */
    private final int rowCount;
    /** Height of a bin, or zero when the row count defines the bins. */
    private final Num tickSize;
    private final Level level;

    /**
     * Price level of the profile that an indicator returns as its value.
     *
     * @since 0.32.1
     */
    public enum Level {
        /** Middle of the bin with the most volume. */
        POINT_OF_CONTROL,
        /** Upper bound of the value area. */
        VALUE_AREA_HIGH,
        /** Lower bound of the value area. */
        VALUE_AREA_LOW
    }

    /**
     * One price bin that contains volume.
     *
     * @param lowerBound the lowest price of the bin (inclusive)
     * @param upperBound the upper price limit of the bin (exclusive, except for the
     *                   highest bin of a profile with a row count)
     * @param volume     the volume assigned to the bin
     * @since 0.32.1
     */
    public record Bin(Num lowerBound, Num upperBound, Num volume) {
    }

    /**
     * Volume profile of one window. An undefined profile has no bins, and all its
     * numbers are {@code NaN}.
     *
     * @param bins           the bins that contain volume, by ascending price; empty
     *                       bins are left out, so a small tick size does not
     *                       produce a long list of them
     * @param totalVolume    the volume of all bins
     * @param pointOfControl the middle of the bin with the most volume
     * @param valueAreaHigh  the upper bound of the value area
     * @param valueAreaLow   the lower bound of the value area
     * @since 0.32.1
     */
    public record Profile(List<Bin> bins, Num totalVolume, Num pointOfControl, Num valueAreaHigh, Num valueAreaLow) {

        /**
         * Copies the bins into an unmodifiable list.
         *
         * @since 0.32.1
         */
        public Profile {
            bins = List.copyOf(bins);
        }
    }

    /**
     * Constructor for a fixed number of bins over the full history, using
     * {@link ClosePriceIndicator} and {@link VolumeIndicator} with
     * {@code barCount = 1}.
     *
     * @param series   the backing bar series
     * @param rowCount the number of bins between the lowest and the highest price
     *                 (positive)
     * @param level    the price level to return as indicator value
     * @since 0.32.1
     */
    public VolumeProfileIndicator(BarSeries series, int rowCount, Level level) {
        this(validatedSeriesConfig(series, rowCount, level));
    }

    /**
     * Constructor for bins of a fixed height over the full history, using
     * {@link ClosePriceIndicator} and {@link VolumeIndicator} with
     * {@code barCount = 1}.
     *
     * @param series   the backing bar series
     * @param tickSize the height of a bin (positive)
     * @param level    the price level to return as indicator value
     * @since 0.32.1
     */
    public VolumeProfileIndicator(BarSeries series, Num tickSize, Level level) {
        this(validatedSeriesConfig(series, tickSize, level));
    }

    /**
     * Constructor for a fixed number of bins using custom price and volume
     * indicators.
     *
     * @param priceIndicator  the price that the volume of a bar is assigned to
     * @param volumeIndicator the volume of a bar
     * @param lookbackLength  number of bars to consider (non-positive for the full
     *                        history)
     * @param rowCount        the number of bins between the lowest and the highest
     *                        price in the window (positive)
     * @param level           the price level to return as indicator value
     * @since 0.32.1
     */
    public VolumeProfileIndicator(Indicator<Num> priceIndicator, Indicator<Num> volumeIndicator, int lookbackLength,
            int rowCount, Level level) {
        this(validatedRowConfig(priceIndicator, volumeIndicator, lookbackLength, rowCount, level));
    }

    /**
     * Constructor for bins of a fixed height using custom price and volume
     * indicators.
     *
     * @param priceIndicator  the price that the volume of a bar is assigned to
     * @param volumeIndicator the volume of a bar
     * @param lookbackLength  number of bars to consider (non-positive for the full
     *                        history)
     * @param tickSize        the height of a bin (positive)
     * @param level           the price level to return as indicator value
     * @since 0.32.1
     */
    public VolumeProfileIndicator(Indicator<Num> priceIndicator, Indicator<Num> volumeIndicator, int lookbackLength,
            Num tickSize, Level level) {
        this(validatedTickConfig(priceIndicator, volumeIndicator, lookbackLength, tickSize, level));
    }

    /**
     * Restores a serialized indicator. The descriptor carries both binning
     * parameters, the unused one as zero, because a tick size of {@code 5} alone
     * could also be read as a row count.
     */
    VolumeProfileIndicator(Indicator<Num> priceIndicator, Indicator<Num> volumeIndicator, int lookbackLength,
            int rowCount, Num tickSize, Level level) {
        this(rowCount == 0 ? validatedTickConfig(priceIndicator, volumeIndicator, lookbackLength, tickSize, level)
                : validatedRowConfig(priceIndicator, volumeIndicator, lookbackLength, rowCount, level));
    }

    private VolumeProfileIndicator(Config config) {
        super(config.priceIndicator(), config.volumeIndicator());
        this.priceIndicator = config.priceIndicator();
        this.volumeIndicator = config.volumeIndicator();
        this.lookbackLength = config.lookbackLength();
        this.rowCount = config.rowCount();
        this.tickSize = config.tickSize();
        this.level = config.level();
    }

    private static Config validatedSeriesConfig(BarSeries series, int rowCount, Level level) {
        return validatedRowConfig(new ClosePriceIndicator(series), new VolumeIndicator(series, 1), 0, rowCount, level);
    }

    private static Config validatedSeriesConfig(BarSeries series, Num tickSize, Level level) {
        return validatedTickConfig(new ClosePriceIndicator(series), new VolumeIndicator(series, 1), 0, tickSize, level);
    }

    private static Config validatedRowConfig(Indicator<Num> priceIndicator, Indicator<Num> volumeIndicator,
            int lookbackLength, int rowCount, Level level) {
        BarSeries series = IndicatorUtils.requireSameSeries(priceIndicator, volumeIndicator);
        Objects.requireNonNull(level, "level must not be null");
        if (rowCount <= 0) {
            throw new IllegalArgumentException("rowCount must be greater than zero");
        }
        return new Config(priceIndicator, volumeIndicator, lookbackLength, rowCount, series.numFactory().zero(), level);
    }

    private static Config validatedTickConfig(Indicator<Num> priceIndicator, Indicator<Num> volumeIndicator,
            int lookbackLength, Num tickSize, Level level) {
        BarSeries series = IndicatorUtils.requireSameSeries(priceIndicator, volumeIndicator);
        Objects.requireNonNull(level, "level must not be null");
        Objects.requireNonNull(tickSize, "tickSize must not be null");
        // The caller's tick size may come from another factory than the series.
        Num seriesTickSize = Num.isFinite(tickSize) ? series.numFactory().numOf(tickSize.getDelegate()) : NaN;
        if (!Num.isFinite(seriesTickSize) || !seriesTickSize.isPositive()) {
            throw new IllegalArgumentException("tickSize must be finite and greater than zero");
        }
        return new Config(priceIndicator, volumeIndicator, lookbackLength, 0, seriesTickSize, level);
    }

    /**
     * Calculates the selected price level at the requested index.
     */
    @Override
    protected Num calculate(int index) {
        Profile profile = getProfile(index);
        return switch (level) {
        case POINT_OF_CONTROL -> profile.pointOfControl();
        case VALUE_AREA_HIGH -> profile.valueAreaHigh();
        case VALUE_AREA_LOW -> profile.valueAreaLow();
        };
    }

    /**
     * Returns the volume profile of the window that ends at the requested bar. It
     * is the same for every {@link Level}.
     *
     * <p>
     * The profile is not cached: each call reads the whole window again. If the
     * series is pruned or a bar is replaced during the read, the read starts over,
     * so a profile always describes one state of the series.
     *
     * @param index the bar index; an index before the first retained bar refers to
     *              that bar
     * @return the profile, undefined (no bins, all numbers {@code NaN}) during
     *         warm-up, when no bar in the window has usable volume, and when the
     *         number type of the series cannot represent the profile; also when the
     *         series kept changing during every retry, or a source value was
     *         transient
     * @throws IndexOutOfBoundsException if the series is not empty and the index is
     *                                   beyond its end index
     * @since 0.32.1
     */
    public Profile getProfile(int index) {
        BarSeries series = getBarSeries();
        for (int attempt = 0;; attempt++) {
            if (seriesChangeRetriesExhausted(attempt)) {
                return UNDEFINED_PROFILE;
            }
            int removedBarsCount = series.getRemovedBarsCount();
            long barHistoryRevision = series.getBarHistoryRevision();
            Profile profile = readProfile(series, index);
            if (series.getRemovedBarsCount() == removedBarsCount
                    && series.getBarHistoryRevision() == barHistoryRevision) {
                return profile;
            }
        }
    }

    private Profile readProfile(BarSeries series, int index) {
        if (series.isEmpty()) {
            return UNDEFINED_PROFILE;
        }
        if (index > series.getEndIndex()) {
            throw new IndexOutOfBoundsException(
                    "Index " + index + " is beyond the series end index " + series.getEndIndex());
        }
        int beginIndex = series.getBeginIndex();
        int endIndex = Math.max(index, beginIndex);
        if (endIndex < (long) beginIndex + getCountOfUnstableBars()) {
            return UNDEFINED_PROFILE;
        }
        // The check above keeps a look-back window clear of the inputs' warm-up.
        int startIndex = lookbackLength <= 0 ? beginIndex + inputUnstableBars()
                : Math.max(beginIndex, endIndex - lookbackLength + 1);
        List<Sample> samples;
        try {
            samples = collectSamples(startIndex, endIndex);
        } catch (TransientValueException transientRead) {
            return UNDEFINED_PROFILE;
        }
        if (samples.isEmpty()) {
            return UNDEFINED_PROFILE;
        }
        try {
            return createProfile(samples);
        } catch (ArithmeticException e) {
            // An unlimited-precision series cannot represent, for example, a third.
            return UNDEFINED_PROFILE;
        }
    }

    private List<Sample> collectSamples(int startIndex, int endIndex) {
        List<Sample> samples = new ArrayList<>();
        for (long l = startIndex; l <= endIndex; l++) {
            int i = (int) l;
            Num price = readNonTransient(priceIndicator::getValue, i);
            Num volume = readNonTransient(volumeIndicator::getValue, i);
            if (Num.isFinite(price) && Num.isFinite(volume) && volume.isPositive()) {
                samples.add(new Sample(price, volume));
            }
        }
        return samples;
    }

    private Profile createProfile(List<Sample> samples) {
        NumFactory factory = getBarSeries().numFactory();
        Grid grid = rowCount > 0 ? Grid.ofRows(samples, rowCount, factory) : Grid.ofTicks(tickSize, factory);
        boolean flat = rowCount > 0 && grid.height().isZero();
        TreeMap<Num, Num> volumeByRow = new TreeMap<>();
        for (Sample sample : samples) {
            Num row = grid.rowOf(sample.price());
            if (!Num.isFinite(row)) {
                return UNDEFINED_PROFILE;
            }
            volumeByRow.merge(row, sample.volume(), Num::plus);
        }

        List<Num> rows = new ArrayList<>(volumeByRow.keySet());
        List<Bin> bins = new ArrayList<>(rows.size());
        Num totalVolume = factory.zero();
        int pocPosition = 0;
        for (Map.Entry<Num, Num> entry : volumeByRow.entrySet()) {
            Num volume = entry.getValue();
            Bin bin = new Bin(grid.lowerBoundOf(entry.getKey()), grid.upperBoundOf(entry.getKey()), volume);
            // Only a row-count profile of equal prices may have a zero-width bin.
            if (!Num.isFinite(bin.lowerBound()) || !Num.isFinite(bin.upperBound())
                    || (!flat && (!bin.upperBound().isGreaterThan(bin.lowerBound())
                            || bin.upperBound().isEqual(bin.lowerBound())))) {
                return UNDEFINED_PROFILE;
            }
            bins.add(bin);
            totalVolume = totalVolume.plus(volume);
            if (volume.isGreaterThan(bins.get(pocPosition).volume())) {
                pocPosition = bins.size() - 1;
            }
        }
        if (!Num.isFinite(totalVolume)) {
            return UNDEFINED_PROFILE;
        }

        Bin pocBin = bins.get(pocPosition);
        Num halfHeight = pocBin.upperBound().minus(pocBin.lowerBound()).dividedBy(factory.two());
        Num pointOfControl = pocBin.lowerBound().plus(halfHeight);
        // Rounding may collapse the midpoint onto either boundary even when
        // the bin's bounds are distinct.
        if (!Num.isFinite(pointOfControl) || (!flat && (!pointOfControl.isGreaterThan(pocBin.lowerBound())
                || pointOfControl.isEqual(pocBin.lowerBound()) || !pointOfControl.isLessThan(pocBin.upperBound())
                || pointOfControl.isEqual(pocBin.upperBound())))) {
            return UNDEFINED_PROFILE;
        }
        Num targetVolume = totalVolume.multipliedBy(factory.numOf(VALUE_AREA_SHARE));
        ValueArea valueArea = growValueArea(rows, bins, pocPosition, targetVolume, factory.one());
        return new Profile(bins, totalVolume, pointOfControl, bins.get(valueArea.highPosition()).upperBound(),
                bins.get(valueArea.lowPosition()).lowerBound());
    }

    /**
     * Grows the value area from the point of control. Only bins with volume are
     * listed, so the rows tell how many empty bins lie between the area and the
     * next bin with volume.
     */
    private static ValueArea growValueArea(List<Num> rows, List<Bin> bins, int pocPosition, Num targetVolume, Num one) {
        int low = pocPosition;
        int high = pocPosition;
        // The outermost rows visited so far, including empty ones stepped over.
        Num lowRow = rows.get(pocPosition);
        Num highRow = lowRow;
        Num volume = bins.get(pocPosition).volume();
        while (volume.isLessThan(targetVolume) && (low > 0 || high < bins.size() - 1)) {
            boolean growsDown;
            if (low == 0) {
                growsDown = false;
            } else if (high == bins.size() - 1) {
                growsDown = true;
            } else {
                Num distanceDown = lowRow.minus(rows.get(low - 1));
                Num distanceUp = rows.get(high + 1).minus(highRow);
                Num emptyOnBothSides = distanceDown.min(distanceUp).minus(one);
                lowRow = lowRow.minus(emptyOnBothSides);
                highRow = highRow.plus(emptyOnBothSides);
                growsDown = distanceDown.isEqual(distanceUp)
                        ? bins.get(low - 1).volume().isGreaterThanOrEqual(bins.get(high + 1).volume())
                        : distanceDown.isLessThan(distanceUp);
            }
            if (growsDown) {
                low--;
                lowRow = rows.get(low);
                volume = volume.plus(bins.get(low).volume());
            } else {
                high++;
                highRow = rows.get(high);
                volume = volume.plus(bins.get(high).volume());
            }
        }
        return new ValueArea(low, high);
    }

    /**
     * Returns the unstable warmup covering source indicator warmup plus the
     * configured look-back window.
     *
     * @return number of unstable bars
     * @since 0.32.1
     */
    @Override
    public int getCountOfUnstableBars() {
        return (int) Math.min(Integer.MAX_VALUE,
                (long) inputUnstableBars() + (lookbackLength <= 0 ? 0 : lookbackLength - 1));
    }

    private int inputUnstableBars() {
        return Math.max(priceIndicator.getCountOfUnstableBars(), volumeIndicator.getCountOfUnstableBars());
    }

    /**
     * A full-history profile starts at the first retained bar, so every value
     * changes when that bar is removed.
     *
     * @return {@code true} without a look-back window
     */
    @Override
    protected boolean requiresFullCacheInvalidationAfterHeadAdvance() {
        return lookbackLength <= 0;
    }

    private record Config(Indicator<Num> priceIndicator, Indicator<Num> volumeIndicator, int lookbackLength,
            int rowCount, Num tickSize, Level level) {
    }

    private record Sample(Num price, Num volume) {
    }

    private record ValueArea(int lowPosition, int highPosition) {
    }

    /**
     * Numbers the bins by row. Row {@code r} starts at
     * {@code origin + r * height / divisions}.
     *
     * @param origin    the lower bound of row zero
     * @param height    the height of {@code divisions} rows
     * @param divisions the number of rows that share the height
     * @param lastRow   the highest row, or {@code null} without a limit
     * @param topPrice  the upper bound of the highest row, or {@code null} without
     *                  a limit
     * @param one       the distance between two rows
     * @param tolerance the distance below a boundary that counts as on it, in rows
     */
    private record Grid(Num origin, Num height, Num divisions, Num lastRow, Num topPrice, Num one, Num tolerance) {

        private static Grid ofRows(List<Sample> samples, int rowCount, NumFactory factory) {
            Num lowest = samples.getFirst().price();
            Num highest = lowest;
            for (Sample sample : samples) {
                lowest = lowest.min(sample.price());
                highest = highest.max(sample.price());
            }
            Num range = highest.minus(lowest);
            Num lastRow = range.isZero() ? factory.zero() : factory.numOf(rowCount - 1);
            return new Grid(lowest, range, factory.numOf(rowCount), lastRow, highest, factory.one(),
                    factory.numOf(BOUNDARY_TOLERANCE));
        }

        private static Grid ofTicks(Num tickSize, NumFactory factory) {
            return new Grid(factory.zero(), tickSize, factory.one(), null, null, factory.one(),
                    factory.numOf(BOUNDARY_TOLERANCE));
        }

        private Num rowOf(Num price) {
            if (height.isZero()) {
                return lastRow;
            }
            Num row = price.minus(origin).multipliedBy(divisions).dividedBy(height).plus(tolerance).floor();
            return lastRow == null ? row : row.min(lastRow);
        }

        private Num lowerBoundOf(Num row) {
            return origin.plus(height.multipliedBy(row).dividedBy(divisions));
        }

        private Num upperBoundOf(Num row) {
            return lastRow != null && row.isEqual(lastRow) ? topPrice : lowerBoundOf(row.plus(one));
        }
    }
}
