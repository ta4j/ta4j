/*
 * SPDX-License-Identifier: MIT
 */
package ta4jtest.external;

import org.ta4j.core.BarSeries;
import org.ta4j.core.TradingRecord;
import org.ta4j.core.rules.named.NamedRule;

/** Holds a nested {@link NamedRule} outside ta4j; tests register it. */
public final class RuleHolder {

    private RuleHolder() {
    }

    /** Satisfied on even indices. */
    public static final class RegisteredRule extends NamedRule {

        RegisteredRule() {
            super(RegisteredRule.class);
        }

        public RegisteredRule(BarSeries series, String... parameters) {
            super(RegisteredRule.class, parameters);
        }

        public static RegisteredRule create() {
            return new RegisteredRule();
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return index % 2 == 0;
        }
    }

    /** Declared with a literal '$', so its binary name is ambiguous. */
    public static final class Dollar$Rule extends NamedRule {

        Dollar$Rule() {
            super(Dollar$Rule.class);
        }

        public Dollar$Rule(BarSeries series, String... parameters) {
            super(Dollar$Rule.class, parameters);
        }

        public static Dollar$Rule create() {
            return new Dollar$Rule();
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return index % 2 == 1;
        }
    }
}
