/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.Num;

class RecentSwingIndicatorTest {

    @Test
    void defaultSwingsBetweenFilterTheSwingsUpToIndex() {
        final RecentSwingIndicator indicator = new ListSwingIndicator(List.of(2, 5, 8));

        assertThat(indicator.getSwingPointIndexesBetween(0, 9)).containsExactly(2, 5, 8);
        assertThat(indicator.getSwingPointIndexesBetween(3, 9)).containsExactly(5, 8);
        assertThat(indicator.getSwingPointIndexesBetween(5, 7)).containsExactly(5);
        assertThat(indicator.getSwingPointIndexesBetween(6, 7)).isEmpty();
        assertThat(indicator.getSwingPointIndexesBetween(9, 8)).isEmpty();
        assertThat(indicator.getSwingPointIndexesBetween(0, 1)).isEmpty();
    }

    @Test
    void defaultSwingsBetweenAreImmutable() {
        final RecentSwingIndicator indicator = new ListSwingIndicator(List.of(2, 5, 8));

        final List<Integer> swings = indicator.getSwingPointIndexesBetween(3, 9);

        assertThrows(UnsupportedOperationException.class, () -> swings.add(9));
    }

    /** Implements only the abstract methods, so the default method is tested. */
    private static final class ListSwingIndicator implements RecentSwingIndicator {

        private final List<Integer> swingIndexes;
        private final BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5, 6, 7, 8, 9, 10).build();
        private final Indicator<Num> priceIndicator = new ClosePriceIndicator(series);

        private ListSwingIndicator(List<Integer> swingIndexes) {
            this.swingIndexes = swingIndexes;
        }

        @Override
        public int getLatestSwingIndex(int index) {
            int latest = -1;
            for (int swingIndex : swingIndexes) {
                if (swingIndex <= index) {
                    latest = swingIndex;
                }
            }
            return latest;
        }

        @Override
        public List<Integer> getSwingPointIndexesUpTo(int index) {
            final List<Integer> result = new ArrayList<>();
            for (int swingIndex : swingIndexes) {
                if (swingIndex <= index) {
                    result.add(swingIndex);
                }
            }
            return result;
        }

        @Override
        public Indicator<Num> getPriceIndicator() {
            return priceIndicator;
        }

        @Override
        public Num getValue(int index) {
            return priceIndicator.getValue(index);
        }

        @Override
        public int getCountOfUnstableBars() {
            return 0;
        }

        @Override
        public BarSeries getBarSeries() {
            return series;
        }
    }
}
