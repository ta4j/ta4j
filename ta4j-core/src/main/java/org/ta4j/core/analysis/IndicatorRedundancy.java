/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.analysis;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.CachedIndicator;
import org.ta4j.core.indicators.CachedIndicator.TransientValueException;
import org.ta4j.core.indicators.IndicatorUtils;
import org.ta4j.core.num.DecimalNum;
import org.ta4j.core.num.Num;

/**
 * Finds which indicators on one bar series carry the same information, and a
 * small set of parameter values that stand in for a parameter sweep.
 *
 * <p>
 * Indicators are compared on a {@link View} of their values, by default
 * bar-to-bar changes: price-following indicators trend with price, so their
 * levels correlate near 1 whatever they measure. Shared variance is the squared
 * Pearson correlation (R²) of two views; joint shared variance is the R² of a
 * least-squares fit of one view on several others.
 *
 * <pre>{@code
 * IndicatorRedundancy.Report report = IndicatorRedundancy.of(series)
 *         .add("sma20", new SMAIndicator(close, 20))
 *         .add("stochK14", new StochasticOscillatorKIndicator(series, 14))
 *         .add("willR14", new WilliamsRIndicator(series, 14))
 *         .analyze();
 * report.dropped(); // [willR14]
 *
 * IndicatorRedundancy.SweepReport<Integer> sweep = IndicatorRedundancy.of(series)
 *         .sweep(n -> new SMAIndicator(close, n), IntStream.rangeClosed(2, 100).boxed().toList())
 *         .analyze();
 * sweep.representatives();
 * }</pre>
 *
 * <p>
 * Each run reads every indicator once over one retained range of the series,
 * from the first bar at which all of them are stable, and drops bars where any
 * view is undefined. Values are converted to {@code double} once: the results
 * are statistical estimates, and the fits run on primitive arrays. If the
 * history of the series, or of another series an indicator depends on, changes
 * while values are read, the run retries {@value #MAX_READ_ATTEMPTS} times,
 * then throws {@link ConcurrentModificationException}. A series that does not
 * track history revisions ({@link BarSeries#getBarHistoryRevision()} returns
 * {@code -1}) can only be checked for appends and evictions, so it must not
 * replace bars while a run reads it. Editing a bar in place (for example
 * {@code Bar#addPrice}) is not seen until the series publishes a new revision,
 * so such edits during a run are outside this guarantee.
 *
 * <p>
 * Instances are single-use builders and are not thread-safe; reports are
 * immutable.
 *
 * @since 0.30.2
 */
public final class IndicatorRedundancy {

    /** Largest number of indicators one {@link #analyze()} accepts. */
    public static final int MAX_INDICATORS = 128;

    /** Largest number of parameter values one sweep accepts. */
    public static final int MAX_SWEEP_VALUES = 512;

    /** Default shared-variance threshold above which an indicator is redundant. */
    public static final double DEFAULT_THRESHOLD = 0.90;

    /** Default number of contiguous periods every verdict must hold in. */
    public static final int DEFAULT_BLOCKS = 4;

    /**
     * Largest number of periods; each keeps a correlation matrix of every pair of
     * indicators.
     */
    public static final int MAX_BLOCKS = 64;

    /** Default share of a sweep's information its representatives must cover. */
    public static final double DEFAULT_COVERAGE = 0.90;

    /**
     * Fewest samples a period needs before a verdict is drawn from it; shorter
     * periods leave every statistic undefined and nothing is dropped.
     */
    public static final int MIN_SAMPLES_PER_BLOCK = 30;

    static final int MAX_READ_ATTEMPTS = 3;

    private static final double PIVOT_TOLERANCE = 1e-12;
    private static final double EXPLANATION_SLACK = 0.01;

    private final BarSeries series;
    private final Map<String, Source> sources = new LinkedHashMap<>();
    private double threshold = DEFAULT_THRESHOLD;
    private int blocks = DEFAULT_BLOCKS;

    private IndicatorRedundancy(BarSeries series) {
        this.series = Objects.requireNonNull(series, "series must not be null");
    }

    /**
     * Starts an analysis of indicators built on {@code series}.
     *
     * @param series the bar series every indicator reads
     * @return a new builder
     * @throws NullPointerException if {@code series} is null
     * @since 0.30.2
     */
    public static IndicatorRedundancy of(BarSeries series) {
        return new IndicatorRedundancy(series);
    }

    /**
     * Adds an indicator compared on its bar-to-bar changes. Indicators added
     * earlier are preferred: of two redundant indicators, the earlier one is kept.
     *
     * @param name      unique, non-blank name used in the report
     * @param indicator indicator built on this analysis' series
     * @return this builder
     * @throws NullPointerException     if an argument is null
     * @throws IllegalArgumentException if the name is blank or already used, the
     *                                  indicator reads another series, or more than
     *                                  {@value #MAX_INDICATORS} indicators are
     *                                  added
     * @since 0.30.2
     */
    public IndicatorRedundancy add(String name, Indicator<Num> indicator) {
        return add(name, indicator, View.CHANGE);
    }

    /**
     * Adds an indicator compared on the given view.
     *
     * @param name      unique, non-blank name used in the report
     * @param indicator indicator built on this analysis' series
     * @param view      how the indicator's values are compared
     * @return this builder
     * @throws NullPointerException     if an argument is null
     * @throws IllegalArgumentException if the name is blank or already used, the
     *                                  indicator reads another series, or more than
     *                                  {@value #MAX_INDICATORS} indicators are
     *                                  added
     * @since 0.30.2
     */
    public IndicatorRedundancy add(String name, Indicator<Num> indicator, View view) {
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(indicator, "indicator must not be null");
        Objects.requireNonNull(view, "view must not be null");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (sources.containsKey(name)) {
            throw new IllegalArgumentException("Indicator name already added: " + name);
        }
        requireSameSeries(series, indicator, name);
        if (sources.size() == MAX_INDICATORS) {
            throw new IllegalArgumentException("At most " + MAX_INDICATORS + " indicators can be analyzed at once");
        }
        sources.put(name, new Source(indicator, view));
        return this;
    }

    /**
     * Sets the shared variance (R²) at or above which an indicator counts as
     * redundant. Defaults to {@value #DEFAULT_THRESHOLD}.
     *
     * @param threshold value in {@code (0, 1]}
     * @return this builder
     * @throws IllegalArgumentException if {@code threshold} is outside
     *                                  {@code (0, 1]}
     * @since 0.30.2
     */
    public IndicatorRedundancy threshold(double threshold) {
        this.threshold = requireShare(threshold, "threshold");
        return this;
    }

    /**
     * Sets how many contiguous periods the samples are split into; an indicator is
     * redundant only if the threshold holds in every one. Defaults to
     * {@value #DEFAULT_BLOCKS}.
     *
     * @param blocks number of periods, from 1 to {@value #MAX_BLOCKS}
     * @return this builder
     * @throws IllegalArgumentException if {@code blocks} is outside that range
     * @since 0.30.2
     */
    public IndicatorRedundancy blocks(int blocks) {
        if (blocks < 1 || blocks > MAX_BLOCKS) {
            throw new IllegalArgumentException("blocks must be between 1 and " + MAX_BLOCKS);
        }
        this.blocks = blocks;
        return this;
    }

    /**
     * Decides, in the order the indicators were added, which ones to keep: an
     * indicator is dropped when the indicators kept before it explain at least the
     * threshold of its variance in every period.
     *
     * @return the immutable report
     * @throws IllegalStateException           if no indicator was added
     * @throws ConcurrentModificationException if the series history changed during
     *                                         every read attempt
     * @since 0.30.2
     */
    public Report analyze() {
        if (sources.isEmpty()) {
            throw new IllegalStateException("Add at least one indicator before analyzing");
        }
        List<String> names = List.copyOf(sources.keySet());
        List<Source> sourceList = List.copyOf(sources.values());
        Samples samples = Samples.read(series, sourceList);
        int count = names.size();
        double[][] whole = samples.correlation(0, samples.size());
        double[][][] periods = samples.periodCorrelations(blocks);
        int[] periodSizes = periods == null ? null : samples.periodSizes(blocks);

        Map<String, Verdict> verdicts = new LinkedHashMap<>();
        List<Integer> kept = new ArrayList<>();
        for (int candidate = 0; candidate < count; candidate++) {
            double shared = jointShare(whole, candidate, kept);
            double worst = worstJointShare(periods, periodSizes, candidate, kept);
            int target = candidate;
            ToDoubleFunction<List<Integer>> periodShare = chosen -> worstJointShare(periods, periodSizes, target,
                    chosen);
            List<Integer> pair = List.of();
            if (Double.isNaN(worst) && periods != null) {
                // The kept set saturates a period; only single predictors are retried, since a
                // subset search would overfit it.
                for (int option : kept) {
                    double pairShare = periodShare.applyAsDouble(List.of(option));
                    if (pairShare >= threshold && !(pairShare <= worst)) {
                        worst = pairShare;
                        pair = List.of(option);
                    }
                }
            }
            boolean redundant = !kept.isEmpty() && worst >= threshold;
            List<Integer> explaining = !pair.isEmpty() ? pair
                    : redundant ? explanation(kept, periodShare, threshold)
                            : Double.isNaN(shared) ? List.of()
                                    : explanation(kept, chosen -> jointShare(whole, target, chosen),
                                            shared - EXPLANATION_SLACK);
            List<String> explainedBy = explaining.stream().map(names::get).toList();
            List<Integer> others = new ArrayList<>(count - 1);
            for (int other = 0; other < count; other++) {
                if (other != candidate) {
                    others.add(other);
                }
            }
            double unique = 1d - jointShare(whole, candidate, others);
            verdicts.put(names.get(candidate),
                    new Verdict(names.get(candidate), redundant, shared, worst, explainedBy, unique));
            if (!redundant) {
                kept.add(candidate);
            }
        }

        List<Pair> pairs = new ArrayList<>(count * (count - 1) / 2);
        for (int first = 0; first < count; first++) {
            for (int second = first + 1; second < count; second++) {
                double correlation = whole[first][second];
                double worst = periods == null ? Double.NaN : Double.POSITIVE_INFINITY;
                if (periods != null) {
                    for (double[][] period : periods) {
                        worst = Math.min(worst, square(period[first][second]));
                    }
                }
                pairs.add(new Pair(names.get(first), names.get(second), correlation, square(correlation),
                        Double.isInfinite(worst) ? Double.NaN : worst));
            }
        }
        return new Report(samples.startIndex(), samples.endIndex(), samples.size(), threshold, blocks, verdicts, pairs);
    }

    /**
     * Starts a parameter sweep: one indicator per value, built now by
     * {@code factory}, reduced to a few values that represent the rest. The
     * indicators added with {@link #add} are not part of the sweep.
     *
     * @param factory builds the indicator for one parameter value on this series
     * @param values  distinct parameter values, in the order bands are formed
     * @param <T>     parameter type, for example {@code Integer} or a record of
     *                several parameters
     * @return the sweep builder
     * @throws NullPointerException     if an argument, a value or a built indicator
     *                                  is null
     * @throws IllegalArgumentException if {@code values} is empty, has duplicates
     *                                  or more than {@value #MAX_SWEEP_VALUES}
     *                                  entries, or an indicator reads another
     *                                  series
     * @since 0.30.2
     */
    public <T> Sweep<T> sweep(Function<? super T, ? extends Indicator<Num>> factory, List<T> values) {
        Objects.requireNonNull(factory, "factory must not be null");
        Objects.requireNonNull(values, "values must not be null");
        if (values.isEmpty()) {
            throw new IllegalArgumentException("values must not be empty");
        }
        if (values.size() > MAX_SWEEP_VALUES) {
            throw new IllegalArgumentException("At most " + MAX_SWEEP_VALUES + " values can be swept at once");
        }
        List<T> copy = List.copyOf(values);
        if (new HashSet<>(copy).size() != copy.size()) {
            throw new IllegalArgumentException("values must be distinct");
        }
        List<Indicator<Num>> indicators = new ArrayList<>(copy.size());
        for (T value : copy) {
            Indicator<Num> indicator = Objects.requireNonNull(factory.apply(value),
                    () -> "factory returned null for " + value);
            requireSameSeries(series, indicator, String.valueOf(value));
            indicators.add(indicator);
        }
        return new Sweep<>(series, copy, indicators);
    }

    private static void requireSameSeries(BarSeries series, Indicator<Num> indicator, String name) {
        if (!IndicatorUtils.isSameSeries(indicator.getBarSeries(), series)) {
            throw new IllegalArgumentException("Indicator " + name + " must be built on the analyzed series");
        }
    }

    private static double requireShare(double value, String label) {
        if (!(value > 0d && value <= 1d)) {
            throw new IllegalArgumentException(label + " must be in (0, 1]");
        }
        return value;
    }

    private static double change(Num current, Num previous) {
        if (!Num.isFinite(current) || !Num.isFinite(previous)) {
            return Double.NaN;
        }
        try {
            return current.minus(previous).doubleValue();
        } catch (ArithmeticException | ClassCastException notRepresentable) {
            try {
                return current.bigDecimalValue().subtract(previous.bigDecimalValue()).doubleValue();
            } catch (ArithmeticException scaleOverflow) {
                return Double.NaN;
            }
        }
    }

    private static double logChange(Num current, Num previous) {
        if (!Num.isFinite(current) || !Num.isFinite(previous) || !current.isPositive() || !previous.isPositive()) {
            return Double.NaN;
        }
        double relative;
        if (current instanceof DecimalNum || previous instanceof DecimalNum) {
            // The series context may round too coarsely to tell large moves apart.
            BigDecimal base = previous.bigDecimalValue();
            try {
                relative = current.bigDecimalValue()
                        .subtract(base, MathContext.DECIMAL128)
                        .divide(base, MathContext.DECIMAL64)
                        .doubleValue();
            } catch (ArithmeticException scaleOverflow) {
                return logRatio(current, previous);
            }
        } else {
            double base = previous.doubleValue();
            relative = (current.doubleValue() - base) / base;
        }
        if (Double.isFinite(relative) && relative > -0.5d && relative < 1d) {
            return Math.log1p(relative);
        }
        return logRatio(current, previous);
    }

    private static double logRatio(Num current, Num previous) {
        if (current instanceof DecimalNum || previous instanceof DecimalNum) {
            BigDecimal numerator = current.bigDecimalValue();
            BigDecimal denominator = previous.bigDecimalValue();
            int numeratorPrecision = numerator.precision();
            int denominatorPrecision = denominator.precision();
            long numeratorExponent = (long) numeratorPrecision - numerator.scale();
            long denominatorExponent = (long) denominatorPrecision - denominator.scale();
            double numeratorMantissa = new BigDecimal(numerator.unscaledValue(), numeratorPrecision).doubleValue();
            double denominatorMantissa = new BigDecimal(denominator.unscaledValue(), denominatorPrecision)
                    .doubleValue();
            return Math.log(numeratorMantissa / denominatorMantissa)
                    + (numeratorExponent - denominatorExponent) * Math.log(10d);
        }
        double numerator = current.doubleValue();
        double denominator = previous.doubleValue();
        double ratio = numerator / denominator;
        return Double.isFinite(ratio) && ratio > 0d ? Math.log(ratio) : Math.log(numerator) - Math.log(denominator);
    }

    private static double square(double value) {
        return value * value;
    }

    // Adjusted R²: a short period fitted on many predictors explains noise too.
    private static double worstJointShare(double[][][] periods, int[] periodSizes, int target,
            List<Integer> predictors) {
        if (periods == null) {
            return Double.NaN;
        }
        double worst = Double.POSITIVE_INFINITY;
        for (int period = 0; period < periods.length; period++) {
            Fit fit = fit(periods[period], target, predictors);
            int residualFreedom = periodSizes[period] - fit.rank() - 1;
            if (Double.isNaN(fit.share()) || residualFreedom < 1) {
                return Double.NaN;
            }
            double adjusted = 1d - (1d - fit.share()) * (periodSizes[period] - 1) / residualFreedom;
            worst = Math.min(worst, adjusted);
        }
        return worst;
    }

    private static List<Integer> explanation(List<Integer> kept, ToDoubleFunction<List<Integer>> share, double goal) {
        List<Integer> chosen = new ArrayList<>();
        List<Integer> remaining = new ArrayList<>(kept);
        double reached = 0d;
        while (!remaining.isEmpty() && reached < goal) {
            int best = remaining.get(0);
            double bestShare = Double.NEGATIVE_INFINITY;
            for (int option : remaining) {
                chosen.add(option);
                double candidate = share.applyAsDouble(chosen);
                chosen.remove(chosen.size() - 1);
                if (candidate > bestShare) {
                    best = option;
                    bestShare = candidate;
                }
            }
            chosen.add(best);
            remaining.remove(Integer.valueOf(best));
            reached = bestShare;
        }
        return chosen;
    }

    static double jointShare(double[][] correlation, int target, List<Integer> predictors) {
        return fit(correlation, target, predictors).share();
    }

    private record Fit(double share, int rank) {
    }

    private static Fit fit(double[][] correlation, int target, List<Integer> predictors) {
        if (Double.isNaN(correlation[target][target])) {
            return new Fit(Double.NaN, 0);
        }
        List<Integer> usable = new ArrayList<>(predictors.size());
        for (int predictor : predictors) {
            if (!Double.isNaN(correlation[predictor][predictor])) {
                usable.add(predictor);
            }
        }
        int size = usable.size();
        if (size == 0) {
            return new Fit(0d, 0);
        }
        double[][] system = new double[size][size + 1];
        for (int row = 0; row < size; row++) {
            for (int column = 0; column < size; column++) {
                system[row][column] = correlation[usable.get(row)][usable.get(column)];
            }
            system[row][size] = correlation[usable.get(row)][target];
        }
        Solution solution = solve(system);
        double share = 0d;
        for (int row = 0; row < size; row++) {
            share += solution.coefficients()[row] * correlation[usable.get(row)][target];
        }
        return new Fit(Math.min(1d, Math.max(0d, share)), solution.rank());
    }

    private record Solution(double[] coefficients, int rank) {
    }

    // Collinear predictors get a zero coefficient: the others already span them.
    private static Solution solve(double[][] system) {
        int size = system.length;
        int[] pivotColumnOfRow = new int[size];
        Arrays.fill(pivotColumnOfRow, -1);
        int row = 0;
        for (int column = 0; column < size && row < size; column++) {
            int pivot = row;
            for (int candidate = row + 1; candidate < size; candidate++) {
                if (Math.abs(system[candidate][column]) > Math.abs(system[pivot][column])) {
                    pivot = candidate;
                }
            }
            if (Math.abs(system[pivot][column]) < PIVOT_TOLERANCE) {
                continue;
            }
            double[] swap = system[pivot];
            system[pivot] = system[row];
            system[row] = swap;
            for (int other = 0; other < size; other++) {
                if (other != row && system[other][column] != 0d) {
                    double factor = system[other][column] / system[row][column];
                    for (int k = column; k <= size; k++) {
                        system[other][k] -= factor * system[row][k];
                    }
                }
            }
            pivotColumnOfRow[row] = column;
            row++;
        }
        double[] coefficients = new double[size];
        for (int r = 0; r < row; r++) {
            int column = pivotColumnOfRow[r];
            coefficients[column] = system[r][size] / system[r][column];
        }
        return new Solution(coefficients, row);
    }

    /**
     * How an indicator's values are compared.
     *
     * @since 0.30.2
     */
    public enum View {
        /** Bar-to-bar difference; the default, suited to any indicator. */
        CHANGE,
        /**
         * Natural log of the bar-to-bar ratio, including finite positive decimal values
         * outside the {@code double} range. Undefined for non-positive values.
         */
        LOG_CHANGE,
        /** The values themselves; only meaningful for indicators without a trend. */
        LEVEL
    }

    /**
     * The verdict on one indicator.
     *
     * @param name                      the indicator's name
     * @param redundant                 whether the indicators kept before it
     *                                  explain at least the threshold in every
     *                                  period
     * @param sharedVariance            whole-sample R² explained by the indicators
     *                                  kept before it; {@code NaN} when undefined
     * @param worstPeriodSharedVariance lowest per-period R² explained by them,
     *                                  adjusted for the number of kept indicators;
     *                                  {@code NaN} when undefined or when a period
     *                                  has too few samples for that many indicators
     * @param explainedBy               earlier kept indicators, most explanatory
     *                                  first, added greedily: for a redundant
     *                                  indicator until they clear the threshold in
     *                                  every period, otherwise until they give
     *                                  nearly all of {@code sharedVariance}
     * @param uniqueShare               share of its variance no other analyzed
     *                                  indicator explains; {@code NaN} when
     *                                  undefined
     * @since 0.30.2
     */
    public record Verdict(String name, boolean redundant, double sharedVariance, double worstPeriodSharedVariance,
            List<String> explainedBy, double uniqueShare) {

        /**
         * Canonical constructor.
         */
        public Verdict {
            Objects.requireNonNull(name, "name must not be null");
            explainedBy = List.copyOf(explainedBy);
        }
    }

    /**
     * How much two indicators share.
     *
     * @param first                     first indicator's name
     * @param second                    second indicator's name
     * @param correlation               whole-sample Pearson correlation of their
     *                                  views
     * @param sharedVariance            {@code correlation} squared
     * @param worstPeriodSharedVariance lowest per-period shared variance
     * @since 0.30.2
     */
    public record Pair(String first, String second, double correlation, double sharedVariance,
            double worstPeriodSharedVariance) {
    }

    /**
     * Result of {@link IndicatorRedundancy#analyze()}.
     *
     * @since 0.30.2
     */
    public static final class Report {

        private final int startIndex;
        private final int endIndex;
        private final int sampleCount;
        private final double threshold;
        private final int blocks;
        private final Map<String, Verdict> verdicts;
        private final List<Pair> pairs;

        private Report(int startIndex, int endIndex, int sampleCount, double threshold, int blocks,
                Map<String, Verdict> verdicts, List<Pair> pairs) {
            this.startIndex = startIndex;
            this.endIndex = endIndex;
            this.sampleCount = sampleCount;
            this.threshold = threshold;
            this.blocks = blocks;
            this.verdicts = Collections.unmodifiableMap(new LinkedHashMap<>(verdicts));
            this.pairs = List
                    .copyOf(pairs.stream()
                            .sorted(Comparator.comparingDouble(
                                    (Pair pair) -> Double.isNaN(pair.sharedVariance()) ? -1d : pair.sharedVariance())
                                    .reversed())
                            .toList());
        }

        /**
         * @return names of the indicators to keep, in the order they were added
         * @since 0.30.2
         */
        public List<String> kept() {
            return verdicts.values().stream().filter(verdict -> !verdict.redundant()).map(Verdict::name).toList();
        }

        /**
         * @return names of the redundant indicators, in the order they were added
         * @since 0.30.2
         */
        public List<String> dropped() {
            return verdicts.values().stream().filter(Verdict::redundant).map(Verdict::name).toList();
        }

        /**
         * @return every verdict, in the order the indicators were added
         * @since 0.30.2
         */
        public List<Verdict> verdicts() {
            return List.copyOf(verdicts.values());
        }

        /**
         * @param name an analyzed indicator's name
         * @return the verdict on that indicator
         * @throws IllegalArgumentException if no indicator has that name
         * @since 0.30.2
         */
        public Verdict explain(String name) {
            Verdict verdict = verdicts.get(name);
            if (verdict == null) {
                throw new IllegalArgumentException("No analyzed indicator named " + name);
            }
            return verdict;
        }

        /**
         * @param name an analyzed indicator's name
         * @return share of its variance that no other analyzed indicator explains
         * @throws IllegalArgumentException if no indicator has that name
         * @since 0.30.2
         */
        public double uniqueShare(String name) {
            return explain(name).uniqueShare();
        }

        /**
         * @param first  an analyzed indicator's name
         * @param second another analyzed indicator's name
         * @return their shared variance, with {@code first} reported first
         * @throws IllegalArgumentException if a name is unknown or both are equal
         * @since 0.30.2
         */
        public Pair pair(String first, String second) {
            explain(first);
            explain(second);
            if (first.equals(second)) {
                throw new IllegalArgumentException("A pair needs two different indicators");
            }
            for (Pair pair : pairs) {
                if (pair.first().equals(first) && pair.second().equals(second)) {
                    return pair;
                }
                if (pair.first().equals(second) && pair.second().equals(first)) {
                    return new Pair(first, second, pair.correlation(), pair.sharedVariance(),
                            pair.worstPeriodSharedVariance());
                }
            }
            throw new IllegalStateException("Missing pair " + first + "/" + second);
        }

        /**
         * @return every pair, highest shared variance first
         * @since 0.30.2
         */
        public List<Pair> pairs() {
            return pairs;
        }

        /**
         * @return first bar index whose values were compared, or {@code -1} when there
         *         were no samples
         * @since 0.30.2
         */
        public int startIndex() {
            return startIndex;
        }

        /**
         * @return last bar index read, or {@code -1} when there were no samples
         * @since 0.30.2
         */
        public int endIndex() {
            return endIndex;
        }

        /**
         * @return number of bars where every view was defined
         * @since 0.30.2
         */
        public int sampleCount() {
            return sampleCount;
        }

        /**
         * @return the shared-variance threshold used
         * @since 0.30.2
         */
        public double threshold() {
            return threshold;
        }

        /**
         * @return the number of periods every verdict had to hold in
         * @since 0.30.2
         */
        public int blocks() {
            return blocks;
        }

        @Override
        public String toString() {
            StringBuilder text = new StringBuilder("IndicatorRedundancy.Report{samples=").append(sampleCount)
                    .append(", threshold=")
                    .append(threshold)
                    .append(", kept=")
                    .append(kept());
            for (Verdict verdict : verdicts.values()) {
                if (verdict.redundant()) {
                    text.append(", ")
                            .append(verdict.name())
                            .append(String.format(" explained by %s (shared %.3f)", verdict.explainedBy(),
                                    verdict.sharedVariance()));
                }
            }
            return text.append('}').toString();
        }
    }

    /**
     * Builder for a parameter sweep reduction; see
     * {@link IndicatorRedundancy#sweep(Function, List)}.
     *
     * @param <T> parameter type
     * @since 0.30.2
     */
    public static final class Sweep<T> {

        private final BarSeries series;
        private final List<T> values;
        private final List<Indicator<Num>> indicators;
        private View view = View.CHANGE;
        private double coverage = DEFAULT_COVERAGE;
        private boolean coverageSet;
        private double minimumShare = Double.NaN;

        private Sweep(BarSeries series, List<T> values, List<Indicator<Num>> indicators) {
            this.series = series;
            this.values = values;
            this.indicators = indicators;
        }

        /**
         * Sets how the swept indicators are compared. Defaults to {@link View#CHANGE}.
         *
         * @param view the view
         * @return this builder
         * @since 0.30.2
         */
        public Sweep<T> view(View view) {
            this.view = Objects.requireNonNull(view, "view must not be null");
            return this;
        }

        /**
         * Ranks values greedily, each pick adding the most average best shared
         * variance, and keeps the shortest prefix of that ranking that reaches
         * {@code coverage}. The ranking is not guaranteed to be the smallest set that
         * reaches it. Defaults to {@value IndicatorRedundancy#DEFAULT_COVERAGE}.
         *
         * @param coverage target in {@code (0, 1]}
         * @return this builder
         * @throws IllegalArgumentException if {@code coverage} is outside
         *                                  {@code (0, 1]}
         * @throws IllegalStateException    if {@link #minimumShare(double)} was set
         * @since 0.30.2
         */
        public Sweep<T> coverage(double coverage) {
            if (!Double.isNaN(minimumShare)) {
                throw new IllegalStateException("Choose coverage or minimumShare, not both");
            }
            this.coverage = requireShare(coverage, "coverage");
            this.coverageSet = true;
            return this;
        }

        /**
         * Splits the values, in the order given, into contiguous bands in which every
         * value shares at least {@code minimumShare} with every other, and represents
         * each band by its most central value.
         *
         * @param minimumShare shared variance in {@code (0, 1]}
         * @return this builder
         * @throws IllegalArgumentException if {@code minimumShare} is outside
         *                                  {@code (0, 1]}
         * @throws IllegalStateException    if {@link #coverage(double)} was set
         * @since 0.30.2
         */
        public Sweep<T> minimumShare(double minimumShare) {
            if (coverageSet) {
                throw new IllegalStateException("Choose coverage or minimumShare, not both");
            }
            this.minimumShare = requireShare(minimumShare, "minimumShare");
            return this;
        }

        /**
         * Runs the reduction.
         *
         * @return the immutable report
         * @throws ConcurrentModificationException if the series history changed during
         *                                         every read attempt
         * @since 0.30.2
         */
        public SweepReport<T> analyze() {
            List<Source> sources = indicators.stream().map(indicator -> new Source(indicator, view)).toList();
            Samples samples = Samples.read(series, sources);
            int count = values.size();
            double[][] share = new double[count][count];
            double[][] reported = new double[count][count];
            boolean defined = samples.size() >= MIN_SAMPLES_PER_BLOCK;
            if (defined) {
                double[][] correlation = samples.correlation(0, samples.size());
                for (int first = 0; first < count; first++) {
                    for (int second = 0; second < count; second++) {
                        double value = square(correlation[first][second]);
                        reported[first][second] = value;
                        share[first][second] = first == second ? 1d : Double.isNaN(value) ? 0d : value;
                    }
                }
            } else {
                for (int row = 0; row < count; row++) {
                    Arrays.fill(share[row], Double.NaN);
                    Arrays.fill(reported[row], Double.NaN);
                }
            }

            List<Double> curve = new ArrayList<>();
            int[] owner;
            if (!defined) {
                owner = new int[count];
                for (int index = 0; index < count; index++) {
                    owner[index] = index;
                }
            } else if (Double.isNaN(minimumShare)) {
                List<Integer> greedy = greedyCover(share, curve);
                int needed = 1;
                while (needed < curve.size() && curve.get(needed - 1) < coverage) {
                    needed++;
                }
                owner = nearestOwners(share, greedy.subList(0, needed));
            } else {
                greedyCover(share, curve);
                owner = bandOwners(share, minimumShare);
            }
            List<Integer> representatives = Arrays.stream(owner).distinct().sorted().boxed().toList();
            List<Group<T>> groups = new ArrayList<>();
            double total = 0d;
            for (int representative : representatives) {
                List<T> members = new ArrayList<>();
                double weakest = 1d;
                for (int index = 0; index < count; index++) {
                    if (owner[index] == representative) {
                        members.add(values.get(index));
                        weakest = Math.min(weakest, reported[representative][index]);
                        total += share[representative][index];
                    }
                }
                groups.add(new Group<>(values.get(representative), members, defined ? weakest : Double.NaN));
            }
            double achieved = defined ? total / count : Double.NaN;
            return new SweepReport<>(samples.startIndex(), samples.endIndex(), samples.size(), values, reported, groups,
                    achieved, curve);
        }

        private static List<Integer> greedyCover(double[][] share, List<Double> curve) {
            int count = share.length;
            double[] best = new double[count];
            boolean[] chosen = new boolean[count];
            List<Integer> order = new ArrayList<>();
            double covered = 0d;
            while (order.size() < count && covered < 1d) {
                int pick = -1;
                double pickTotal = -1d;
                for (int candidate = 0; candidate < count; candidate++) {
                    if (chosen[candidate]) {
                        continue;
                    }
                    double total = 0d;
                    for (int index = 0; index < count; index++) {
                        total += Math.max(best[index], share[candidate][index]);
                    }
                    if (total > pickTotal) {
                        pick = candidate;
                        pickTotal = total;
                    }
                }
                chosen[pick] = true;
                order.add(pick);
                for (int index = 0; index < count; index++) {
                    best[index] = Math.max(best[index], share[pick][index]);
                }
                covered = pickTotal / count;
                curve.add(covered);
            }
            return order;
        }

        private static int[] nearestOwners(double[][] share, List<Integer> representatives) {
            int[] owner = new int[share.length];
            for (int index = 0; index < share.length; index++) {
                int best = representatives.get(0);
                for (int representative : representatives) {
                    if (representative == index) {
                        best = representative;
                        break;
                    }
                    if (share[representative][index] > share[best][index]) {
                        best = representative;
                    }
                }
                owner[index] = best;
            }
            return owner;
        }

        private static int[] bandOwners(double[][] share, double minimumShare) {
            int count = share.length;
            int[] owner = new int[count];
            int start = 0;
            while (start < count) {
                int end = start;
                while (end + 1 < count && fitsBand(share, start, end + 1, minimumShare)) {
                    end++;
                }
                int center = start;
                double centerWorst = -1d;
                for (int candidate = start; candidate <= end; candidate++) {
                    double worst = 1d;
                    for (int member = start; member <= end; member++) {
                        worst = Math.min(worst, share[candidate][member]);
                    }
                    if (worst > centerWorst) {
                        center = candidate;
                        centerWorst = worst;
                    }
                }
                Arrays.fill(owner, start, end + 1, center);
                start = end + 1;
            }
            return owner;
        }

        private static boolean fitsBand(double[][] share, int start, int added, double minimumShare) {
            for (int member = start; member < added; member++) {
                if (share[member][added] < minimumShare) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * A representative parameter value and the values it stands in for.
     *
     * @param representative the value to backtest
     * @param members        the values it represents, itself included, in sweep
     *                       order
     * @param minimumShare   lowest shared variance between the representative and a
     *                       member; {@code NaN} when undefined
     * @param <T>            parameter type
     * @since 0.30.2
     */
    public record Group<T>(T representative, List<T> members, double minimumShare) {

        /**
         * Canonical constructor.
         */
        public Group {
            Objects.requireNonNull(representative, "representative must not be null");
            members = List.copyOf(members);
        }
    }

    /**
     * Result of {@link Sweep#analyze()}.
     *
     * @param <T> parameter type
     * @since 0.30.2
     */
    public static final class SweepReport<T> {

        private final int startIndex;
        private final int endIndex;
        private final int sampleCount;
        private final List<T> values;
        private final Map<T, Integer> positions;
        private final double[][] share;
        private final List<Group<T>> groups;
        private final double coverage;
        private final List<Double> coverageCurve;

        private SweepReport(int startIndex, int endIndex, int sampleCount, List<T> values, double[][] share,
                List<Group<T>> groups, double coverage, List<Double> coverageCurve) {
            this.startIndex = startIndex;
            this.endIndex = endIndex;
            this.sampleCount = sampleCount;
            this.values = List.copyOf(values);
            this.positions = new LinkedHashMap<>();
            for (int index = 0; index < values.size(); index++) {
                positions.put(values.get(index), index);
            }
            this.share = share;
            this.groups = List.copyOf(groups);
            this.coverage = coverage;
            this.coverageCurve = List.copyOf(coverageCurve);
        }

        /**
         * @return the values to backtest, in sweep order
         * @since 0.30.2
         */
        public List<T> representatives() {
            return groups.stream().map(Group::representative).toList();
        }

        /**
         * @param value a swept value
         * @return the representative that stands in for it
         * @throws IllegalArgumentException if {@code value} was not swept
         * @since 0.30.2
         */
        public T representativeOf(T value) {
            position(value);
            for (Group<T> group : groups) {
                if (group.members().contains(value)) {
                    return group.representative();
                }
            }
            throw new IllegalStateException("Unassigned value " + value);
        }

        /**
         * @return each representative with the values it stands in for, in sweep order
         * @since 0.30.2
         */
        public List<Group<T>> groups() {
            return groups;
        }

        /**
         * @param first  a swept value
         * @param second another swept value
         * @return their shared variance; {@code NaN} when undefined
         * @throws IllegalArgumentException if a value was not swept
         * @since 0.30.2
         */
        public double sharedVariance(T first, T second) {
            return share[position(first)][position(second)];
        }

        /**
         * @return average, over every swept value, of its shared variance with its
         *         representative; {@code NaN} when there were too few samples
         * @since 0.30.2
         */
        public double coverage() {
            return coverage;
        }

        /**
         * Coverage reached by the best 1, 2, 3, ... representatives chosen greedily, up
         * to full coverage. Use it to see where adding backtests stops paying.
         *
         * @return coverage by number of representatives, first entry for one
         *         representative; empty when there were too few samples
         * @since 0.30.2
         */
        public List<Double> coverageCurve() {
            return coverageCurve;
        }

        /**
         * @return every swept value, in sweep order
         * @since 0.30.2
         */
        public List<T> values() {
            return values;
        }

        /**
         * @return first bar index whose values were compared, or {@code -1} when there
         *         were no samples
         * @since 0.30.2
         */
        public int startIndex() {
            return startIndex;
        }

        /**
         * @return last bar index read, or {@code -1} when there were no samples
         * @since 0.30.2
         */
        public int endIndex() {
            return endIndex;
        }

        /**
         * @return number of bars where every swept view was defined
         * @since 0.30.2
         */
        public int sampleCount() {
            return sampleCount;
        }

        private int position(T value) {
            Integer position = positions.get(value);
            if (position == null) {
                throw new IllegalArgumentException("Value was not swept: " + value);
            }
            return position;
        }

        @Override
        public String toString() {
            return String.format("IndicatorRedundancy.SweepReport{samples=%d, representatives=%s, coverage=%.3f}",
                    sampleCount, representatives(), coverage);
        }
    }

    private record Source(Indicator<Num> indicator, View view) {
    }

    private record Bounds(int begin, int end, long revision) {

        static List<Bounds> capture(List<BarSeries> series) {
            List<Bounds> bounds = new ArrayList<>(series.size());
            for (BarSeries each : series) {
                bounds.add(each.withReadLock(
                        () -> new Bounds(each.getBeginIndex(), each.getEndIndex(), each.getBarHistoryRevision())));
            }
            return bounds;
        }

        // An eviction re-anchors windowed sources at the new head, so it can cause a
        // read failure; a plain append cannot.
        static boolean extended(List<Bounds> before, List<Bounds> after) {
            for (int i = 0; i < before.size(); i++) {
                Bounds was = before.get(i);
                Bounds now = after.get(i);
                if (now.revision() != was.revision() || now.begin() != was.begin() || now.end() < was.end()) {
                    return false;
                }
            }
            return true;
        }
    }

    private record Samples(int startIndex, int endIndex, double[][] columns) {

        int size() {
            return columns.length == 0 ? 0 : columns[0].length;
        }

        static Samples read(BarSeries series, List<Source> sources) {
            List<BarSeries> observed = new ArrayList<>(List.of(series));
            int[][] sourceSeries = new int[sources.size()][];
            for (int source = 0; source < sources.size(); source++) {
                sourceSeries[source] = observeSeries(sources.get(source).indicator(), observed);
            }
            for (int attempt = 0; attempt < MAX_READ_ATTEMPTS; attempt++) {
                List<Bounds> before = Bounds.capture(observed);
                Samples samples;
                try {
                    samples = readWithin(before, sources, sourceSeries);
                } catch (TransientValueException transientRead) {
                    continue;
                } catch (RuntimeException failure) {
                    if (Bounds.extended(before, Bounds.capture(observed))) {
                        throw failure;
                    }
                    continue;
                }
                // Even a plain append moves end-anchored windows, such as trend lines.
                if (before.equals(Bounds.capture(observed))) {
                    return samples;
                }
            }
            throw new ConcurrentModificationException("Bar series '" + series.getName() + "' changed during each of "
                    + MAX_READ_ATTEMPTS + " attempts to read a consistent history");
        }

        // Adds the series in the indicator's graph to observed and returns their
        // positions there.
        private static int[] observeSeries(Indicator<Num> root, List<BarSeries> observed) {
            Set<Integer> positions = new TreeSet<>();
            Set<Indicator<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
            Deque<Indicator<?>> pending = new ArrayDeque<>(List.of(root));
            while (!pending.isEmpty()) {
                Indicator<?> indicator = pending.removeLast();
                if (!visited.add(indicator)) {
                    continue;
                }
                BarSeries dependencySeries = indicator.getBarSeries();
                if (dependencySeries != null) {
                    int position = 0;
                    while (position < observed.size()
                            && !IndicatorUtils.isSameSeries(observed.get(position), dependencySeries)) {
                        position++;
                    }
                    if (position == observed.size()) {
                        observed.add(dependencySeries);
                    }
                    positions.add(position);
                }
                pending.addAll(indicator.getDependencies());
            }
            return positions.stream().mapToInt(Integer::intValue).toArray();
        }

        private static Samples readWithin(List<Bounds> bounds, List<Source> sources, int[][] sourceSeries) {
            int count = sources.size();
            int end = Integer.MAX_VALUE;
            long first = 0L;
            for (Bounds each : bounds) {
                end = Math.min(end, each.end());
                first = Math.max(first, each.begin());
            }
            // Each source warms up from the latest head in its own graph.
            for (int column = 0; column < count; column++) {
                Source source = sources.get(column);
                long begin = 0L;
                for (int position : sourceSeries[column]) {
                    begin = Math.max(begin, bounds.get(position).begin());
                }
                long lag = source.view() == View.LEVEL ? 0L : 1L;
                first = Math.max(first, begin + source.indicator().getCountOfUnstableBars() + lag);
            }
            if (end < 0 || first > end) {
                return new Samples(-1, -1, new double[count][0]);
            }
            int start = (int) first;
            int length = end - start + 1;
            double[][] raw = new double[count][length];
            boolean[] valid = new boolean[length];
            Arrays.fill(valid, true);
            for (int column = 0; column < count; column++) {
                Source source = sources.get(column);
                Indicator<Num> indicator = source.indicator();
                Num previous = source.view() == View.LEVEL ? null
                        : CachedIndicator.readNonTransient(indicator::getValue, start - 1);
                for (int row = 0; row < length; row++) {
                    Num current = CachedIndicator.readNonTransient(indicator::getValue, start + row);
                    double value = switch (source.view()) {
                    case CHANGE -> change(current, previous);
                    case LOG_CHANGE -> logChange(current, previous);
                    case LEVEL -> current.doubleValue();
                    };
                    raw[column][row] = value;
                    if (!Double.isFinite(value)) {
                        valid[row] = false;
                    }
                    previous = current;
                }
            }
            int kept = 0;
            int firstValid = -1;
            for (int row = 0; row < length; row++) {
                if (valid[row]) {
                    firstValid = firstValid < 0 ? start + row : firstValid;
                    kept++;
                }
            }
            if (kept == 0) {
                return new Samples(-1, -1, new double[count][0]);
            }
            double[][] columns = new double[count][kept];
            for (int column = 0; column < count; column++) {
                int target = 0;
                for (int row = 0; row < length; row++) {
                    if (valid[row]) {
                        columns[column][target++] = raw[column][row];
                    }
                }
            }
            return new Samples(firstValid, end, columns);
        }

        int[] periodSizes(int blocks) {
            int size = size();
            int[] sizes = new int[blocks];
            for (int block = 0; block < blocks; block++) {
                sizes[block] = (int) ((long) size * (block + 1) / blocks) - (int) ((long) size * block / blocks);
            }
            return sizes;
        }

        double[][][] periodCorrelations(int blocks) {
            int size = size();
            if (size / blocks < MIN_SAMPLES_PER_BLOCK) {
                return null;
            }
            double[][][] periods = new double[blocks][][];
            for (int block = 0; block < blocks; block++) {
                int from = (int) ((long) size * block / blocks);
                int to = (int) ((long) size * (block + 1) / blocks);
                periods[block] = correlation(from, to);
            }
            return periods;
        }

        double[][] correlation(int from, int to) {
            int count = columns.length;
            double[][] result = new double[count][count];
            if (to - from < MIN_SAMPLES_PER_BLOCK) {
                for (double[] row : result) {
                    Arrays.fill(row, Double.NaN);
                }
                return result;
            }
            double[][] centered = new double[count][to - from];
            double[] spread = new double[count];
            for (int column = 0; column < count; column++) {
                // Offsets from the first value keep small moves around a large level exact
                // and a constant column flat; scaling keeps their squares finite. Offsets
                // between opposite extremes overflow, so those columns scale first.
                double[] values = columns[column];
                double anchor = values[from];
                double scale = 0d;
                for (int row = from; row < to; row++) {
                    scale = Math.max(scale, Math.abs(values[row] - anchor));
                }
                boolean offsetsFinite = Double.isFinite(scale);
                if (!offsetsFinite) {
                    scale = 0d;
                    for (int row = from; row < to; row++) {
                        scale = Math.max(scale, Math.abs(values[row]));
                    }
                }
                // A power of two divides exactly, keeping nearby samples distinct.
                scale = scale == 0d ? 1d : Math.scalb(1d, Math.getExponent(scale));
                double[] offsets = centered[column];
                double sum = 0d;
                for (int row = from; row < to; row++) {
                    double offset = offsetsFinite ? (values[row] - anchor) / scale
                            : values[row] / scale - anchor / scale;
                    offsets[row - from] = offset;
                    sum += offset;
                }
                double meanOffset = sum / (to - from);
                double squares = 0d;
                for (int row = 0; row < offsets.length; row++) {
                    double deviation = offsets[row] - meanOffset;
                    offsets[row] = deviation;
                    squares += deviation * deviation;
                }
                spread[column] = Math.sqrt(squares);
            }
            for (int first = 0; first < count; first++) {
                for (int second = first; second < count; second++) {
                    double value;
                    if (!(spread[first] > 0d) || !(spread[second] > 0d)) {
                        value = Double.NaN;
                    } else if (first == second || Arrays.equals(centered[first], centered[second])) {
                        value = 1d;
                    } else if (opposite(centered[first], centered[second])) {
                        value = -1d;
                    } else {
                        double products = 0d;
                        double[] left = centered[first];
                        double[] right = centered[second];
                        for (int row = 0; row < left.length; row++) {
                            products += left[row] * right[row];
                        }
                        value = Math.max(-1d, Math.min(1d, products / spread[first] / spread[second]));
                    }
                    result[first][second] = value;
                    result[second][first] = value;
                }
            }
            return result;
        }

        private static boolean opposite(double[] left, double[] right) {
            for (int row = 0; row < left.length; row++) {
                if (left[row] != -right[row]) {
                    return false;
                }
            }
            return true;
        }
    }
}
