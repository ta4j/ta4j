/*
 * SPDX-License-Identifier: MIT
 */
package ta4jexamples.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.analysis.IndicatorRedundancy;

@Tag("analysis-demo")
class IndicatorRedundancyDemoTest {

    @Test
    void findsRedundantIndicatorsAndRepresentativeLookbacksOnBtcUsd() {
        BarSeries series = IndicatorRedundancyDemo.loadSeries();
        assertEquals(IndicatorRedundancyDemo.FIRST_BAR, series.getBar(series.getBeginIndex()).getBeginTime());

        IndicatorRedundancy.Report report = IndicatorRedundancyDemo.analyzeIndicators(series);
        assertTrue(report.dropped().containsAll(List.of("willR14", "ema20", "ema26")), report::toString);
        assertTrue(report.kept().containsAll(List.of("sma20", "ema12", "macd", "rsi14", "stochK14", "atr14")),
                report::toString);
        assertEquals(List.of("stochK14"), report.explain("willR14").explainedBy());

        IndicatorRedundancy.SweepReport<Integer> sweep = IndicatorRedundancyDemo.sweepSmaLookbacks(series);
        assertTrue(sweep.coverage() >= 0.90, sweep::toString);
        assertTrue(sweep.representatives().size() >= 2 && sweep.representatives().size() <= 12, sweep::toString);
        assertTrue(sweep.coverageCurve().get(0) < 0.80, sweep::toString);
    }
}
