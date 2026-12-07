/*
 * SPDX-License-Identifier: MIT
 */
package ta4jtest.external;

import org.ta4j.core.TradingRecord;
import org.ta4j.core.rules.AbstractRule;

/**
 * A custom rule outside {@code org.ta4j.core} whose name does not mention
 * "Rule".
 */
public final class Gate extends AbstractRule {

    public Gate() {
    }

    @Override
    public boolean isSatisfied(int index, TradingRecord tradingRecord) {
        return true;
    }
}
