/*
 * SPDX-License-Identifier: MIT
 */
package ta4jexamples.analysis;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.ta4j.core.BarSeries;
import org.ta4j.core.analysis.IndicatorRedundancy;
import org.ta4j.core.indicators.ATRIndicator;
import org.ta4j.core.indicators.CCIIndicator;
import org.ta4j.core.indicators.MACDIndicator;
import org.ta4j.core.indicators.ROCIndicator;
import org.ta4j.core.indicators.RSIIndicator;
import org.ta4j.core.indicators.StochasticOscillatorKIndicator;
import org.ta4j.core.indicators.WilliamsRIndicator;
import org.ta4j.core.indicators.averages.EMAIndicator;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.bollinger.PercentBIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;

import ta4jexamples.datasources.JsonFileBarSeriesDataSource;

/**
 * Which common indicators carry the same information on daily BTC-USD, and
 * which few SMA lookbacks stand in for testing all of 2 to 100.
 */
public class IndicatorRedundancyDemo {

    private static final Logger LOG = LogManager.getLogger(IndicatorRedundancyDemo.class);
    static final String RESOURCE = "TradingView-INDEX_BTCUSD-PT1D-20091005_20260306.json";
    static final Instant FIRST_BAR = Instant.parse("2017-01-01T00:00:00Z");

    public static void main(String[] args) {
        BarSeries series = loadSeries();
        IndicatorRedundancy.Report report = analyzeIndicators(series);
        LOG.info("Bars {} to {}, {} samples", report.startIndex(), report.endIndex(), report.sampleCount());
        LOG.info("Keep: {}", report.kept());
        for (IndicatorRedundancy.Verdict verdict : report.verdicts()) {
            LOG.info(String.format("%-9s %-9s shared %.3f (worst period %.3f) explained by %s, unique %.3f",
                    verdict.name(), verdict.redundant() ? "drop" : "keep", verdict.sharedVariance(),
                    verdict.worstPeriodSharedVariance(), verdict.explainedBy(), verdict.uniqueShare()));
        }

        IndicatorRedundancy.SweepReport<Integer> sweep = sweepSmaLookbacks(series);
        LOG.info("SMA lookbacks to backtest: {} (coverage {})", sweep.representatives(),
                String.format("%.3f", sweep.coverage()));
        List<Double> curve = sweep.coverageCurve();
        for (int count = 1; count <= Math.min(8, curve.size()); count++) {
            LOG.info(String.format("  %d lookback(s) cover %.1f%%", count, 100d * curve.get(count - 1)));
        }
    }

    static BarSeries loadSeries() {
        try (InputStream stream = IndicatorRedundancyDemo.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (stream == null) {
                throw new IllegalStateException("Classpath resource not found: " + RESOURCE);
            }
            BarSeries full = JsonFileBarSeriesDataSource.DEFAULT_INSTANCE.loadSeries(stream);
            int first = full.getBeginIndex();
            while (first < full.getEndIndex() && full.getBar(first).getBeginTime().isBefore(FIRST_BAR)) {
                first++;
            }
            return full.getSubSeries(first, full.getEndIndex() + 1);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static IndicatorRedundancy.Report analyzeIndicators(BarSeries series) {
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        return IndicatorRedundancy.of(series)
                .add("sma20", new SMAIndicator(close, 20))
                .add("ema12", new EMAIndicator(close, 12))
                .add("ema26", new EMAIndicator(close, 26))
                .add("ema20", new EMAIndicator(close, 20))
                .add("macd", new MACDIndicator(close, 12, 26))
                .add("rsi14", new RSIIndicator(close, 14))
                .add("stochK14", new StochasticOscillatorKIndicator(series, 14))
                .add("willR14", new WilliamsRIndicator(series, 14))
                .add("cci20", new CCIIndicator(series, 20))
                .add("pctB20", new PercentBIndicator(close, 20, 2))
                .add("roc10", new ROCIndicator(close, 10))
                .add("atr14", new ATRIndicator(series, 14))
                .analyze();
    }

    static IndicatorRedundancy.SweepReport<Integer> sweepSmaLookbacks(BarSeries series) {
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        return IndicatorRedundancy.of(series)
                .sweep(n -> new SMAIndicator(close, n), IntStream.rangeClosed(2, 100).boxed().toList())
                .analyze();
    }
}
