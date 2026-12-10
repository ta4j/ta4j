/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.lppl;

import org.apache.commons.math3.exception.MathIllegalStateException;
import org.apache.commons.math3.exception.TooManyEvaluationsException;
import org.apache.commons.math3.optim.InitialGuess;
import org.apache.commons.math3.optim.MaxEval;
import org.apache.commons.math3.optim.SimpleValueChecker;
import org.apache.commons.math3.optim.nonlinear.scalar.GoalType;
import org.apache.commons.math3.optim.nonlinear.scalar.ObjectiveFunction;
import org.apache.commons.math3.optim.nonlinear.scalar.noderiv.NelderMeadSimplex;
import org.apache.commons.math3.optim.nonlinear.scalar.noderiv.SimplexOptimizer;

/**
 * Filimonov-Sornette LPPLS calibration of one window and the Filter 1
 * qualification used by {@link LPPLSConfidenceScanIndicator}.
 *
 * <p>
 * Time is normalized so the first window bar is {@code t1 = 0} and the last is
 * {@code t2 = 1} ({@code dt = 1}). Only {@code (tc, m, omega)} are searched;
 * the linear parameters {@code A, B, C1, C2} are solved by ordinary least
 * squares for every candidate. A deterministic grid seeds the search and the
 * best {@value #REFINED_SEEDS} seeds are refined with Nelder-Mead. No random
 * sampling is used, so identical inputs always give identical fits.
 *
 * <p>
 * Because the search admits {@code tc} before {@code t2}, the model uses
 * {@code |tc - t|} (floored at {@value #DISTANCE_FLOOR}), as the reference
 * implementations do.
 *
 * <p>
 * All arithmetic is primitive {@code double}: the nonlinear search and the
 * Commons Math optimizer operate on primitive arrays, and the inputs are
 * already compressed to centered log prices.
 */
final class LPPLSCalibrator {

    /** Search space: {@code tc in [t2 - 0.2dt, t2 + 0.2dt]}. */
    static final double SEARCH_MIN_TC = 0.8;
    static final double SEARCH_MAX_TC = 1.2;
    /** Search space: {@code m in [0, 2]}. */
    static final double SEARCH_MIN_M = 0.0;
    static final double SEARCH_MAX_M = 2.0;
    /** Search space: {@code omega in [1, 50]}. */
    static final double SEARCH_MIN_OMEGA = 1.0;
    static final double SEARCH_MAX_OMEGA = 50.0;

    static final int TC_GRID = 15;
    static final int M_GRID = 8;
    static final int OMEGA_GRID = 12;
    static final int REFINED_SEEDS = 3;
    static final int MAX_REFINEMENT_EVALUATIONS = 300;

    /** Filter 1 (frozen literature values; do not tune on data). */
    static final double FILTER_MIN_M = 0.01;
    static final double FILTER_MAX_M = 1.2;
    static final double FILTER_MIN_OMEGA = 2.0;
    static final double FILTER_MAX_OMEGA = 25.0;
    static final double FILTER_MIN_TC = 0.95;
    static final double FILTER_MAX_TC = 1.1;
    static final double FILTER_MIN_OSCILLATIONS = 2.5;
    static final double FILTER_MIN_DAMPING = 0.8;

    static final double DISTANCE_FLOOR = 1e-9;
    private static final double PIVOT_TOLERANCE = 1e-12;

    private LPPLSCalibrator() {
    }

    /**
     * Calibrates one window.
     *
     * @param logPrices finite log prices of the window, oldest first
     * @return the best fit, or {@code null} when no candidate admits a solution
     */
    static Fit fit(double[] logPrices) {
        int n = logPrices.length;
        double[] times = new double[n];
        double scale = n - 1.0;
        for (int i = 0; i < n; i++) {
            times[i] = i / scale;
        }
        Workspace workspace = new Workspace(times, logPrices);
        Fit[] seeds = gridSeeds(workspace);
        Fit best = null;
        for (Fit seed : seeds) {
            if (seed == null) {
                continue;
            }
            Fit refined = refine(workspace, seed);
            if (best == null || refined.rss() < best.rss()) {
                best = refined;
            }
        }
        return best;
    }

    private static Fit[] gridSeeds(Workspace workspace) {
        int n = workspace.times.length;
        Fit[] seeds = new Fit[REFINED_SEEDS];
        double[] logDistance = new double[n];
        double[][] cos = new double[OMEGA_GRID][n];
        double[][] sin = new double[OMEGA_GRID][n];
        double[] power = new double[n];
        double[] omegas = new double[OMEGA_GRID];
        for (int w = 0; w < OMEGA_GRID; w++) {
            omegas[w] = midpoint(SEARCH_MIN_OMEGA, SEARCH_MAX_OMEGA, OMEGA_GRID, w);
        }
        double[] normal = new double[14];
        for (int k = 0; k < TC_GRID; k++) {
            double tc = SEARCH_MIN_TC + (SEARCH_MAX_TC - SEARCH_MIN_TC) * k / (TC_GRID - 1.0);
            for (int i = 0; i < n; i++) {
                logDistance[i] = Math.log(Math.max(Math.abs(tc - workspace.times[i]), DISTANCE_FLOOR));
            }
            for (int w = 0; w < OMEGA_GRID; w++) {
                for (int i = 0; i < n; i++) {
                    double phase = omegas[w] * logDistance[i];
                    cos[w][i] = Math.cos(phase);
                    sin[w][i] = Math.sin(phase);
                }
            }
            for (int j = 0; j < M_GRID; j++) {
                double m = midpoint(SEARCH_MIN_M, SEARCH_MAX_M, M_GRID, j);
                for (int i = 0; i < n; i++) {
                    power[i] = Math.exp(m * logDistance[i]);
                }
                for (int w = 0; w < OMEGA_GRID; w++) {
                    accumulate(workspace.logPrices, power, cos[w], sin[w], normal);
                    double[] beta = solve(normal);
                    if (beta == null) {
                        continue;
                    }
                    double rss = workspace.sumSquares - (beta[0] * normal[10] + beta[1] * normal[11]
                            + beta[2] * normal[12] + beta[3] * normal[13]);
                    if (Double.isFinite(rss)) {
                        insertSeed(seeds, new Fit(tc, m, omegas[w], beta[0], beta[1], beta[2], beta[3], rss));
                    }
                }
            }
        }
        return seeds;
    }

    private static Fit refine(Workspace workspace, Fit seed) {
        BestTracker tracker = new BestTracker(seed);
        ObjectiveFunction objective = new ObjectiveFunction(point -> {
            Fit candidate = solveAt(workspace, point[0], point[1], point[2]);
            if (candidate == null) {
                return Double.MAX_VALUE;
            }
            tracker.offer(candidate);
            return candidate.rss();
        });
        SimplexOptimizer optimizer = new SimplexOptimizer(new SimpleValueChecker(1e-10, 1e-14));
        try {
            optimizer.optimize(new MaxEval(MAX_REFINEMENT_EVALUATIONS), objective, GoalType.MINIMIZE,
                    new InitialGuess(new double[] { seed.tc(), seed.m(), seed.omega() }),
                    new NelderMeadSimplex(new double[] { 0.02, 0.1, 1.0 }));
        } catch (TooManyEvaluationsException e) {
            // The tracker keeps the best admissible point seen within the budget.
        } catch (MathIllegalStateException e) {
            // Degenerate simplex: fall back to the best point seen so far.
        }
        return tracker.best;
    }

    /**
     * Solves the linear parameters for one nonlinear point and computes the exact
     * residual sum of squares.
     *
     * @return the fit, or {@code null} outside the search space or when the linear
     *         system is singular
     */
    static Fit solveAt(Workspace workspace, double tc, double m, double omega) {
        if (!(tc >= SEARCH_MIN_TC && tc <= SEARCH_MAX_TC && m >= SEARCH_MIN_M && m <= SEARCH_MAX_M
                && omega >= SEARCH_MIN_OMEGA && omega <= SEARCH_MAX_OMEGA)) {
            return null;
        }
        int n = workspace.times.length;
        double[] power = new double[n];
        double[] cos = new double[n];
        double[] sin = new double[n];
        for (int i = 0; i < n; i++) {
            double logDistance = Math.log(Math.max(Math.abs(tc - workspace.times[i]), DISTANCE_FLOOR));
            power[i] = Math.exp(m * logDistance);
            double phase = omega * logDistance;
            cos[i] = Math.cos(phase);
            sin[i] = Math.sin(phase);
        }
        double[] normal = new double[14];
        accumulate(workspace.logPrices, power, cos, sin, normal);
        double[] beta = solve(normal);
        if (beta == null) {
            return null;
        }
        double rss = 0.0;
        for (int i = 0; i < n; i++) {
            double p = power[i];
            double predicted = beta[0] + beta[1] * p + beta[2] * p * cos[i] + beta[3] * p * sin[i];
            double residual = workspace.logPrices[i] - predicted;
            rss += residual * residual;
        }
        if (!Double.isFinite(rss)) {
            return null;
        }
        return new Fit(tc, m, omega, beta[0], beta[1], beta[2], beta[3], rss);
    }

    /**
     * Accumulates the upper triangle of {@code X'X} (indices 0..9, row-major) and
     * {@code X'y} (indices 10..13) for the basis {@code [1, p, p cos, p sin]}.
     */
    private static void accumulate(double[] y, double[] power, double[] cos, double[] sin, double[] normal) {
        double s00 = 0, s01 = 0, s02 = 0, s03 = 0, s11 = 0, s12 = 0, s13 = 0, s22 = 0, s23 = 0, s33 = 0;
        double y0 = 0, y1 = 0, y2 = 0, y3 = 0;
        for (int i = 0; i < y.length; i++) {
            double f1 = power[i];
            double f2 = f1 * cos[i];
            double f3 = f1 * sin[i];
            double yi = y[i];
            s00 += 1.0;
            s01 += f1;
            s02 += f2;
            s03 += f3;
            s11 += f1 * f1;
            s12 += f1 * f2;
            s13 += f1 * f3;
            s22 += f2 * f2;
            s23 += f2 * f3;
            s33 += f3 * f3;
            y0 += yi;
            y1 += f1 * yi;
            y2 += f2 * yi;
            y3 += f3 * yi;
        }
        normal[0] = s00;
        normal[1] = s01;
        normal[2] = s02;
        normal[3] = s03;
        normal[4] = s11;
        normal[5] = s12;
        normal[6] = s13;
        normal[7] = s22;
        normal[8] = s23;
        normal[9] = s33;
        normal[10] = y0;
        normal[11] = y1;
        normal[12] = y2;
        normal[13] = y3;
    }

    /**
     * Solves the 4x4 normal equations with a Cholesky factorization.
     *
     * @return {@code [A, B, C1, C2]}, or {@code null} when the system is not
     *         numerically positive definite
     */
    private static double[] solve(double[] normal) {
        double[][] a = { { normal[0], normal[1], normal[2], normal[3] }, { normal[1], normal[4], normal[5], normal[6] },
                { normal[2], normal[5], normal[7], normal[8] }, { normal[3], normal[6], normal[8], normal[9] } };
        double[][] l = new double[4][4];
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j <= i; j++) {
                double sum = a[i][j];
                for (int k = 0; k < j; k++) {
                    sum -= l[i][k] * l[j][k];
                }
                if (i == j) {
                    if (!(sum > PIVOT_TOLERANCE * Math.max(1.0, a[i][i]))) {
                        return null;
                    }
                    l[i][i] = Math.sqrt(sum);
                } else {
                    l[i][j] = sum / l[j][j];
                }
            }
        }
        double[] b = { normal[10], normal[11], normal[12], normal[13] };
        double[] z = new double[4];
        for (int i = 0; i < 4; i++) {
            double sum = b[i];
            for (int k = 0; k < i; k++) {
                sum -= l[i][k] * z[k];
            }
            z[i] = sum / l[i][i];
        }
        double[] x = new double[4];
        for (int i = 3; i >= 0; i--) {
            double sum = z[i];
            for (int k = i + 1; k < 4; k++) {
                sum -= l[k][i] * x[k];
            }
            x[i] = sum / l[i][i];
        }
        for (double value : x) {
            if (!Double.isFinite(value)) {
                return null;
            }
        }
        return x;
    }

    private static void insertSeed(Fit[] seeds, Fit candidate) {
        for (int i = 0; i < seeds.length; i++) {
            if (seeds[i] == null || candidate.rss() < seeds[i].rss()) {
                System.arraycopy(seeds, i, seeds, i + 1, seeds.length - i - 1);
                seeds[i] = candidate;
                return;
            }
        }
    }

    private static double midpoint(double min, double max, int steps, int index) {
        return min + (max - min) * (index + 0.5) / steps;
    }

    /** Window inputs shared by every candidate evaluation. */
    static final class Workspace {

        final double[] times;
        final double[] logPrices;
        final double sumSquares;

        Workspace(double[] times, double[] logPrices) {
            this.times = times;
            this.logPrices = logPrices;
            double sum = 0.0;
            for (double value : logPrices) {
                sum += value * value;
            }
            this.sumSquares = sum;
        }
    }

    private static final class BestTracker {

        private Fit best;

        private BestTracker(Fit seed) {
            this.best = seed;
        }

        private void offer(Fit candidate) {
            if (candidate.rss() < best.rss()) {
                best = candidate;
            }
        }
    }

    /**
     * One calibrated window in normalized time ({@code t1 = 0}, {@code t2 = 1}).
     *
     * @param tc    critical time
     * @param m     power-law exponent
     * @param omega log-periodic angular frequency
     * @param a     level
     * @param b     power-law loading; negative for a positive bubble
     * @param c1    cosine loading
     * @param c2    sine loading
     * @param rss   residual sum of squares
     */
    record Fit(double tc, double m, double omega, double a, double b, double c1, double c2, double rss) {

        /** @return number of log-periodic oscillations between t1 and t2 */
        double oscillations() {
            return omega / (2.0 * Math.PI) * Math.log(Math.abs(tc) / Math.abs(tc - 1.0));
        }

        /** @return damping ratio {@code m|B| / (omega|C|)} */
        double damping() {
            return m * Math.abs(b) / (omega * Math.hypot(c1, c2));
        }

        /** @return {@code (tc - t2) / dt} */
        double criticalTimeOffset() {
            return tc - 1.0;
        }

        /**
         * Applies Filter 1.
         *
         * @return the qualified bubble type, or {@code null} when the fit does not
         *         qualify
         */
        LPPLSBubble qualify() {
            if (!(m >= FILTER_MIN_M && m <= FILTER_MAX_M && omega >= FILTER_MIN_OMEGA && omega <= FILTER_MAX_OMEGA
                    && tc >= FILTER_MIN_TC && tc <= FILTER_MAX_TC)) {
                return null;
            }
            if (!(oscillations() >= FILTER_MIN_OSCILLATIONS) || !(damping() >= FILTER_MIN_DAMPING)) {
                return null;
            }
            if (b < 0.0) {
                return LPPLSBubble.POSITIVE;
            }
            if (b > 0.0) {
                return LPPLSBubble.NEGATIVE;
            }
            return null;
        }
    }
}
