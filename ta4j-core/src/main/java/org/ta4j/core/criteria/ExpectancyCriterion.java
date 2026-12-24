/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.criteria;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Position;
import org.ta4j.core.TradingRecord;
import org.ta4j.core.criteria.pnl.NetProfitLossRatioCriterion;
import org.ta4j.core.num.Num;

/**
 * Expectancy criterion (also called "Kelly Criterion").
 *
 * <p>
 * Measures the positive or negative expectancy. The higher the positive number,
 * the better a winning expectation. A negative number means there is only
 * losing expectations.
 *
 * <pre>
 * expectancy = P(win) * averageProfit / averageLoss - P(loss)
 * </pre>
 *
 * <p>
 * With at least one losing position, this is the average net profit per
 * position in units of the average loss: {@code -1} when every position loses.
 * Without a losing position the profit/loss ratio is taken as {@code 1}.
 * Break-even positions count towards the number of positions, but neither as a
 * win nor as a loss.
 *
 * @see <a href=
 *      "https://www.straightforex.com/advanced-forex-course/money-management/two-important-things-to-be-considered/">https://www.straightforex.com/advanced-forex-course/money-management/two-important-things-to-be-considered/</a>
 *
 */
public class ExpectancyCriterion extends AbstractAnalysisCriterion {

    private final NetProfitLossRatioCriterion profitLossRatioCriterion = new NetProfitLossRatioCriterion();
    private final NumberOfPositionsCriterion numberOfPositionsCriterion = new NumberOfPositionsCriterion();
    private final NumberOfWinningPositionsCriterion numberOfWinningPositionsCriterion = new NumberOfWinningPositionsCriterion();
    private final NumberOfLosingPositionsCriterion numberOfLosingPositionsCriterion = new NumberOfLosingPositionsCriterion();

    @Override
    public Num calculate(BarSeries series, Position position) {
        Num profitLossRatio = profitLossRatioCriterion.calculate(series, position);
        Num numberOfPositions = numberOfPositionsCriterion.calculate(series, position);
        Num numberOfWinningPositions = numberOfWinningPositionsCriterion.calculate(series, position);
        Num numberOfLosingPositions = numberOfLosingPositionsCriterion.calculate(series, position);
        return calculate(series, profitLossRatio, numberOfWinningPositions, numberOfLosingPositions, numberOfPositions);
    }

    @Override
    public Num calculate(BarSeries series, TradingRecord tradingRecord) {
        Num profitLossRatio = profitLossRatioCriterion.calculate(series, tradingRecord);
        Num numberOfPositions = numberOfPositionsCriterion.calculate(series, tradingRecord);
        Num numberOfWinningPositions = numberOfWinningPositionsCriterion.calculate(series, tradingRecord);
        Num numberOfLosingPositions = numberOfLosingPositionsCriterion.calculate(series, tradingRecord);
        return calculate(series, profitLossRatio, numberOfWinningPositions, numberOfLosingPositions, numberOfPositions);
    }

    /** The higher the criterion value, the better. */
    @Override
    public boolean betterThan(Num criterionValue1, Num criterionValue2) {
        return criterionValue1.isGreaterThan(criterionValue2);
    }

    private Num calculate(BarSeries series, Num profitLossRatio, Num numberOfWinningPositions,
            Num numberOfLosingPositions, Num numberOfAllPositions) {
        if (numberOfAllPositions.isZero()) {
            return series.numFactory().zero();
        }
        // Expectancy = ((1 + AW/AL) * P(win)) - P(win or loss)
        // P(win or loss) is 1 unless there are break-even positions
        Num one = series.numFactory().one();
        Num probabiltyToWinOnePosition = numberOfWinningPositions.dividedBy(numberOfAllPositions);
        Num probabilityToWinOrLose = numberOfWinningPositions.plus(numberOfLosingPositions)
                .dividedBy(numberOfAllPositions);
        return (one.plus(profitLossRatio)).multipliedBy(probabiltyToWinOnePosition).minus(probabilityToWinOrLose);
    }

}
