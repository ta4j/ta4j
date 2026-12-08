/*
 * SPDX-License-Identifier: MIT
 */
package ta4jexamples.indicators;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class LPPLSConfidenceBenchmarkTest {

    @Test
    void rejectsArgumentsThatCannotWarmUpOrMeasure() {
        assertThrows(IllegalArgumentException.class,
                () -> LPPLSConfidenceBenchmark.main(new String[] { "800", "100" }));
        assertThrows(IllegalArgumentException.class,
                () -> LPPLSConfidenceBenchmark.main(new String[] { "753", String.valueOf(Integer.MAX_VALUE) }));
        assertThrows(IllegalArgumentException.class, () -> LPPLSConfidenceBenchmark.main(new String[] { "2000", "0" }));
        assertThrows(IllegalArgumentException.class, () -> LPPLSConfidenceBenchmark.main(new String[] { "abc" }));
    }
}
