/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.DayOfWeek;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.net.URLClassLoader;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.Bar;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseStrategy;
import org.ta4j.core.BaseTradingRecord;
import org.ta4j.core.Indicator;
import org.ta4j.core.Rule;
import org.ta4j.core.Strategy;
import org.ta4j.core.TradingRecord;
import org.ta4j.core.Trade.TradeType;
import org.ta4j.core.indicators.ATRIndicator;
import org.ta4j.core.indicators.MACDIndicator;
import org.ta4j.core.indicators.averages.EMAIndicator;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.ConstantIndicator;
import org.ta4j.core.indicators.helpers.CrossIndicator;
import org.ta4j.core.indicators.helpers.DateTimeIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockPlugins;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.num.NaN;
import org.ta4j.core.num.Num;
import org.ta4j.core.rules.AndRule;
import org.ta4j.core.rules.AbstractRule;
import org.ta4j.core.rules.AndWithThresholdRule;
import org.ta4j.core.rules.BooleanRule;
import org.ta4j.core.rules.CrossedDownIndicatorRule;
import org.ta4j.core.rules.CrossedUpIndicatorRule;
import org.ta4j.core.rules.DayOfWeekRule;
import org.ta4j.core.rules.FixedRule;
import org.ta4j.core.rules.InPipeRule;
import org.ta4j.core.rules.NotRule;
import org.ta4j.core.rules.OrRule;
import org.ta4j.core.rules.named.NamedRule;
import org.ta4j.core.rules.InSlopeRule;
import org.ta4j.core.rules.LossTriggeredCooldownRule;
import org.ta4j.core.rules.OrWithThresholdRule;
import org.ta4j.core.rules.OverIndicatorRule;
import org.ta4j.core.rules.RuleCopies;
import org.ta4j.core.rules.TrailingFixedAmountStopGainRule;
import org.ta4j.core.rules.TrailingFixedAmountStopLossRule;
import org.ta4j.core.rules.TriggeredRule;
import org.ta4j.core.rules.UnderIndicatorRule;
import org.ta4j.core.rules.VoteRule;
import org.ta4j.core.rules.XorRule;

import ta4jtest.external.RuleHolder;

/**
 * Comprehensive tests for rule serialization and deserialization.
 *
 * <p>
 * This test class consolidates tests for:
 * <ul>
 * <li>Nested component extraction in rule serialization</li>
 * <li>Varargs parameter serialization</li>
 * <li>Custom name preservation</li>
 * <li>AndRule-specific serialization scenarios</li>
 * </ul>
 */
public class RuleSerializationTest {

    @Test
    public void fromDescriptorWrapsMissingConstructorDependency() throws Exception {
        try (MissingDependencyFixture fixture = new MissingDependencyFixture()) {
            IllegalStateException exception = assertThrows(IllegalStateException.class,
                    () -> fixture.invoke("deserializeRule"));
            assertThat(exception).hasCauseInstanceOf(NoClassDefFoundError.class);
        }
    }

    @Test
    public void fromDescriptorKeepsMissingDependencyCauseOfNestedRule() throws Exception {
        try (MissingDependencyFixture fixture = new MissingDependencyFixture()) {
            IllegalStateException exception = assertThrows(IllegalStateException.class,
                    () -> fixture.invoke("deserializeNestedRule"));
            assertThat(exception).hasCauseInstanceOf(NoClassDefFoundError.class)
                    .hasMessageContaining(MissingDependencyFixture.BrokenRule.class.getName());
        }
    }

    @Test
    public void fromDescriptorKeepsMissingDependencyCauseOfTwiceNestedRule() throws Exception {
        try (MissingDependencyFixture fixture = new MissingDependencyFixture()) {
            IllegalStateException exception = assertThrows(IllegalStateException.class,
                    () -> fixture.invoke("deserializeTwiceNestedRule"));
            assertThat(exception).hasCauseInstanceOf(NoClassDefFoundError.class)
                    .hasMessageContaining(MissingDependencyFixture.BrokenRule.class.getName());
        }
    }

    @Test
    public void fromDescriptorKeepsMissingDependencyCauseOfChainLinkRule() throws Exception {
        try (MissingDependencyFixture fixture = new MissingDependencyFixture()) {
            IllegalStateException exception = assertThrows(IllegalStateException.class,
                    () -> fixture.invoke("deserializeChainLinkRule"));
            assertThat(exception).hasCauseInstanceOf(NoClassDefFoundError.class)
                    .hasMessageContaining(MissingDependencyFixture.BrokenRule.class.getName());
        }
    }

    @Test
    public void fromDescriptorKeepsMissingDependencyCauseOfNestedIndicator() throws Exception {
        try (MissingDependencyFixture fixture = new MissingDependencyFixture()) {
            RuntimeException exception = assertThrows(RuntimeException.class,
                    () -> fixture.invoke("deserializeNestedIndicatorRule"));
            assertThat(exception.getClass().getName()).isEqualTo(IndicatorSerializationException.class.getName());
            assertThat(exception).hasCauseInstanceOf(NoClassDefFoundError.class);
        }
    }

    @Test
    public void fromDescriptorStillReportsConstructorMismatchOfNestedRule() {
        BarSeries series = new MockBarSeriesBuilder().build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("NotRule")
                .addComponent(ComponentDescriptor.typeOnly("OverIndicatorRule"))
                .build();

        RuleSerializationException exception = assertThrows(RuleSerializationException.class,
                () -> RuleSerialization.fromDescriptor(series, descriptor));

        assertThat(exception).hasMessageContaining("No compatible constructor").hasNoCause();
    }

    @Test
    public void fromDescriptorStillRebuildsNestedRule() {
        BarSeries series = new MockBarSeriesBuilder().build();
        ComponentDescriptor descriptor = RuleSerialization.describe(new NotRule(BooleanRule.TRUE));

        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertThat(restored).isInstanceOf(NotRule.class);
        assertThat(restored.isSatisfied(0)).isFalse();
    }

    // ==================== Nested Components Tests ====================

    /**
     * Tests for nested component extraction in rule serialization.
     *
     * <p>
     * These tests verify that composite indicators (like {@link CrossIndicator})
     * stored as fields in rules are correctly "unwrapped" to extract their nested
     * components via getter methods, so they can be matched against constructor
     * parameters during deserialization.
     */
    @Test
    public void extractNestedComponentsFromCrossIndicatorInCrossedUpRule() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator shortSma = new SMAIndicator(close, 2);
        SMAIndicator longSma = new SMAIndicator(close, 3);

        Rule rule = new CrossedUpIndicatorRule(shortSma, longSma);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);

        // Verify the rule type is correct
        assertThat(descriptor.getType()).isEqualTo("CrossedUpIndicatorRule");

        // Verify that nested components from CrossIndicator are extracted
        // The rule stores a CrossIndicator, but the constructor takes two separate
        // indicators
        // So we should see both indicators in the components list
        assertThat(descriptor.getComponents()).hasSize(2);

        // Verify both indicators are present (order may vary, so check types)
        ComponentDescriptor first = descriptor.getComponents().get(0);
        ComponentDescriptor second = descriptor.getComponents().get(1);

        assertThat(first.getType()).isEqualTo("SMAIndicator");
        assertThat(second.getType()).isEqualTo("SMAIndicator");

        // Verify the barCount parameters are preserved
        boolean foundShort = false;
        boolean foundLong = false;
        for (ComponentDescriptor component : descriptor.getComponents()) {
            if (component.getType().equals("SMAIndicator")) {
                Object barCount = component.getParameters().get("barCount");
                if (barCount != null) {
                    if (barCount.equals(2)) {
                        foundShort = true;
                    } else if (barCount.equals(3)) {
                        foundLong = true;
                    }
                }
            }
        }
        assertThat(foundShort).as("Should find SMAIndicator with barCount=2").isTrue();
        assertThat(foundLong).as("Should find SMAIndicator with barCount=3").isTrue();
    }

    @Test
    public void extractNestedComponentsFromCrossIndicatorInCrossedDownRule() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator first = new SMAIndicator(close, 2);
        SMAIndicator second = new SMAIndicator(close, 3);

        Rule rule = new CrossedDownIndicatorRule(first, second);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);

        // Verify the rule type is correct
        assertThat(descriptor.getType()).isEqualTo("CrossedDownIndicatorRule");

        // Verify that nested components from CrossIndicator are extracted
        assertThat(descriptor.getComponents()).hasSize(2);
        assertThat(descriptor.getComponents().get(0).getType()).isEqualTo("SMAIndicator");
        assertThat(descriptor.getComponents().get(1).getType()).isEqualTo("SMAIndicator");
    }

    @Test
    public void roundTripCrossedUpIndicatorRuleWithNestedComponents() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator shortSma = new SMAIndicator(close, 2);
        SMAIndicator longSma = new SMAIndicator(close, 3);

        Rule original = new CrossedUpIndicatorRule(shortSma, longSma);

        // Serialize and deserialize
        ComponentDescriptor descriptor = RuleSerialization.describe(original);
        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        // Verify the restored rule is of the correct type
        assertThat(restored).isInstanceOf(CrossedUpIndicatorRule.class);

        // Verify the rule behaves the same way
        CrossedUpIndicatorRule originalRule = (CrossedUpIndicatorRule) original;
        CrossedUpIndicatorRule restoredRule = (CrossedUpIndicatorRule) restored;

        // Both should have the same nested indicators accessible via getters
        Indicator<Num> originalLow = originalRule.getLow();
        Indicator<Num> originalUp = originalRule.getUp();
        Indicator<Num> restoredLow = restoredRule.getLow();
        Indicator<Num> restoredUp = restoredRule.getUp();

        assertThat(originalLow).isNotNull();
        assertThat(originalUp).isNotNull();
        assertThat(restoredLow).isNotNull();
        assertThat(restoredUp).isNotNull();

        // Verify the indicators have the same values at various indices
        for (int i = 0; i < series.getBarCount(); i++) {
            assertThat(restored.isSatisfied(i)).as("Rule should behave the same at index %d", i)
                    .isEqualTo(original.isSatisfied(i));
        }
    }

    @Test
    public void roundTripCrossedDownIndicatorRuleWithNestedComponents() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator first = new SMAIndicator(close, 2);
        SMAIndicator second = new SMAIndicator(close, 3);

        Rule original = new CrossedDownIndicatorRule(first, second);

        // Serialize and deserialize
        ComponentDescriptor descriptor = RuleSerialization.describe(original);
        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        // Verify the restored rule is of the correct type
        assertThat(restored).isInstanceOf(CrossedDownIndicatorRule.class);

        // Verify the rule behaves the same way
        for (int i = 0; i < series.getBarCount(); i++) {
            assertThat(restored.isSatisfied(i)).as("Rule should behave the same at index %d", i)
                    .isEqualTo(original.isSatisfied(i));
        }
    }

    @Test
    public void crossedDownRoundTripKeepsOperandOrder() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator first = new SMAIndicator(close, 2);
        SMAIndicator second = new SMAIndicator(close, 3);
        CrossedDownIndicatorRule original = new CrossedDownIndicatorRule(first, second);

        ComponentDescriptor descriptor = RuleSerialization.describe(original);
        CrossedDownIndicatorRule restored = (CrossedDownIndicatorRule) RuleSerialization.fromDescriptor(series,
                descriptor);

        assertThat(descriptor.getComponents().get(0).getParameters()).containsEntry("barCount", 2);
        assertThat(restored.getUp().toString()).isEqualTo(original.getUp().toString());
        assertThat(restored.getLow().toString()).isEqualTo(original.getLow().toString());
        assertThat(RuleSerialization.describe(restored)).isEqualTo(descriptor);
    }

    @Test
    public void extractNestedComponentsWithConstantIndicators() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        ConstantIndicator<Num> constant = new ConstantIndicator<>(series, series.numFactory().numOf(10));

        Rule rule = new CrossedUpIndicatorRule(close, constant);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);

        // Verify nested components are extracted
        assertThat(descriptor.getComponents()).hasSize(2);
        assertThat(descriptor.getComponents().get(0).getType()).isIn("ClosePriceIndicator", "ConstantIndicator");
        assertThat(descriptor.getComponents().get(1).getType()).isIn("ClosePriceIndicator", "ConstantIndicator");
    }

    @Test
    public void extractNestedComponentsWithNumberThreshold() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);

        // Use constructor that takes Number threshold (creates ConstantIndicator
        // internally)
        Rule rule = new CrossedUpIndicatorRule(close, 10);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);

        // Verify nested components are extracted
        assertThat(descriptor.getComponents()).hasSize(2);
        // One should be ClosePriceIndicator, the other should be ConstantIndicator
        boolean foundClose = false;
        boolean foundConstant = false;
        for (ComponentDescriptor component : descriptor.getComponents()) {
            if (component.getType().equals("ClosePriceIndicator")) {
                foundClose = true;
            } else if (component.getType().equals("ConstantIndicator")) {
                foundConstant = true;
            }
        }
        assertThat(foundClose).isTrue();
        assertThat(foundConstant).isTrue();
    }

    @Test
    public void extractNestedComponentsWithNumThreshold() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        Num threshold = series.numFactory().numOf(10);

        // Use constructor that takes Num threshold (creates ConstantIndicator
        // internally)
        Rule rule = new CrossedUpIndicatorRule(close, threshold);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);

        // Verify nested components are extracted
        assertThat(descriptor.getComponents()).hasSize(2);
        assertThat(descriptor.getComponents().get(0).getType()).isIn("ClosePriceIndicator", "ConstantIndicator");
        assertThat(descriptor.getComponents().get(1).getType()).isIn("ClosePriceIndicator", "ConstantIndicator");
    }

    @Test
    public void nestedComponentsExtractionPreservesComponentOrder() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator indicator1 = new SMAIndicator(close, 2);
        SMAIndicator indicator2 = new SMAIndicator(close, 3);

        Rule rule = new CrossedUpIndicatorRule(indicator1, indicator2);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);

        // Verify components are extracted
        assertThat(descriptor.getComponents()).hasSize(2);

        // Round-trip should preserve functionality
        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);
        ComponentDescriptor restoredDescriptor = RuleSerialization.describe(restored);

        assertThat(restoredDescriptor.getComponents()).hasSize(2);
    }

    @Test
    public void nestedComponentsExtractionWorksInStrategyContext() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator shortSma = new SMAIndicator(close, 2);
        SMAIndicator longSma = new SMAIndicator(close, 3);

        Rule entry = new CrossedUpIndicatorRule(shortSma, longSma);
        Rule exit = new CrossedDownIndicatorRule(shortSma, longSma);

        org.ta4j.core.Strategy strategy = new org.ta4j.core.BaseStrategy("Test", entry, exit, 1);

        // Serialize strategy
        ComponentDescriptor strategyDescriptor = strategy.toDescriptor();

        // Verify entry rule has nested components extracted
        ComponentDescriptor entryDescriptor = strategyDescriptor.getComponents().get(0);
        assertThat(entryDescriptor.getType()).isEqualTo("CrossedUpIndicatorRule");
        assertThat(entryDescriptor.getComponents()).hasSize(2);

        // Verify exit rule has nested components extracted
        ComponentDescriptor exitDescriptor = strategyDescriptor.getComponents().get(1);
        assertThat(exitDescriptor.getType()).isEqualTo("CrossedDownIndicatorRule");
        assertThat(exitDescriptor.getComponents()).hasSize(2);

        // Round-trip the strategy
        org.ta4j.core.Strategy restoredStrategy = org.ta4j.core.serialization.StrategySerialization
                .fromDescriptor(series, strategyDescriptor);

        // Verify the restored strategy works correctly
        assertThat(restoredStrategy.getName()).isEqualTo("Test");
        assertThat(restoredStrategy.getUnstableBars()).isEqualTo(1);
    }

    @Test
    public void serializeTrailingFixedAmountStopGainRuleKeepsNumericParametersAlignedByName() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DecimalNumFactory.getInstance())
                .withData(100, 110, 90, 95, 105)
                .build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        TrailingFixedAmountStopGainRule rule = new TrailingFixedAmountStopGainRule(close, series.numFactory().numOf(7),
                2);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);
        assertThat(descriptor.getParameters()).containsEntry("gainAmount", "7").containsEntry("barCount", 2);

        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);
        ComponentDescriptor restoredDescriptor = RuleSerialization.describe(restored);
        assertThat(restoredDescriptor.getParameters()).isEqualTo(descriptor.getParameters());
    }

    @Test
    public void serializeTrailingFixedAmountStopLossRuleKeepsNumericParametersAlignedByName() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DecimalNumFactory.getInstance())
                .withData(100, 110, 90, 95, 105)
                .build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        TrailingFixedAmountStopLossRule rule = new TrailingFixedAmountStopLossRule(close, series.numFactory().numOf(7),
                2);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);
        assertThat(descriptor.getParameters()).containsEntry("lossAmount", "7").containsEntry("barCount", 2);

        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);
        ComponentDescriptor restoredDescriptor = RuleSerialization.describe(restored);
        assertThat(restoredDescriptor.getParameters()).isEqualTo(descriptor.getParameters());
    }

    @Test
    public void deserializePrefersNumConstructorOverNumberWhenBothMatch() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DecimalNumFactory.getInstance())
                .withData(1, 2, 3)
                .build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(ConstructorPreferenceRule.class.getName())
                .withParameters(Map.of("amount", "7", "barCount", 2))
                .build();

        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertThat(restored).isInstanceOf(ConstructorPreferenceRule.class);
        ConstructorPreferenceRule constructorPreferenceRule = (ConstructorPreferenceRule) restored;
        assertThat(constructorPreferenceRule.getConstructorUsed()).isEqualTo("num");
        assertThat(constructorPreferenceRule.getAmount().toString()).isEqualTo("7");
        assertThat(constructorPreferenceRule.getBarCount()).isEqualTo(2);
    }

    @Test
    public void deserializeRejectsAmbiguousConstructorInferenceWhenSpecificityTies() {
        BarSeries series = new MockBarSeriesBuilder().withData(1).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(AmbiguousNumericRule.class.getName())
                .withParameters(Map.of("amount", 7, "barCount", 2))
                .build();

        RuleSerializationException exception = assertThrows(RuleSerializationException.class,
                () -> RuleSerialization.fromDescriptor(series, descriptor));
        assertThat(exception.getMessage()).contains("Ambiguous constructor inference");
    }

    @Test
    public void nestedComponentsExtractionHandlesMultipleCompositeIndicators() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator sma1 = new SMAIndicator(close, 2);
        SMAIndicator sma2 = new SMAIndicator(close, 3);
        SMAIndicator sma3 = new SMAIndicator(close, 4);

        // Create rules with different composite indicators
        Rule rule1 = new CrossedUpIndicatorRule(sma1, sma2);
        Rule rule2 = new CrossedDownIndicatorRule(sma2, sma3);

        // Both should serialize correctly with nested components extracted
        ComponentDescriptor desc1 = RuleSerialization.describe(rule1);
        ComponentDescriptor desc2 = RuleSerialization.describe(rule2);

        assertThat(desc1.getComponents()).hasSize(2);
        assertThat(desc2.getComponents()).hasSize(2);

        // Both should round-trip correctly
        Rule restored1 = RuleSerialization.fromDescriptor(series, desc1);
        Rule restored2 = RuleSerialization.fromDescriptor(series, desc2);

        assertThat(restored1).isInstanceOf(CrossedUpIndicatorRule.class);
        assertThat(restored2).isInstanceOf(CrossedDownIndicatorRule.class);
    }

    // ==================== Varargs Tests ====================

    @Test
    public void serializeAndRebuildNumericVarargs() {
        Rule rule = new FixedRule(1, 3, 5);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);

        Object arrayValues = null;
        for (Map.Entry<String, Object> entry : descriptor.getParameters().entrySet()) {
            Object value = entry.getValue();
            if (!(value instanceof List<?> list)) {
                continue;
            }
            if (!list.isEmpty() && list.get(0) instanceof Map<?, ?>) {
                continue;
            }
            arrayValues = list;
            break;
        }

        assertThat(arrayValues).as("Expected to find indexes list in descriptor parameters").isNotNull();
        assertThat(arrayValues).isInstanceOf(List.class);
        @SuppressWarnings("unchecked")
        List<Integer> indexes = (List<Integer>) arrayValues;
        assertThat(indexes).containsExactly(1, 3, 5);
        assertThat(descriptor.getParameters()).containsKey("indexes");

        Rule reconstructed = RuleSerialization.fromDescriptor(new MockBarSeriesBuilder().build(), descriptor);
        assertThat(reconstructed).isInstanceOf(FixedRule.class);
        assertThat(reconstructed.isSatisfied(1)).isTrue();
        assertThat(reconstructed.isSatisfied(2)).isFalse();
        assertThat(reconstructed.isSatisfied(5)).isTrue();
    }

    @Test
    public void deserializeChainRuleRejectsNullChainLinksAndRules() {
        BarSeries series = new MockBarSeriesBuilder().build();
        ComponentDescriptor initialRule = ComponentDescriptor.builder()
                .withType("FixedRule")
                .withParameters(Map.of("indexes", List.of(1)))
                .build();
        ComponentDescriptor nullEntryDescriptor = ComponentDescriptor.builder()
                .withType("ChainRule")
                .addComponent(initialRule)
                .withParameters(Map.of("chainLinks", Collections.singletonList(null)))
                .build();
        ComponentDescriptor missingRuleDescriptor = ComponentDescriptor.builder()
                .withType("ChainRule")
                .addComponent(initialRule)
                .withParameters(Map.of("chainLinks", List.of(Map.of("threshold", 1))))
                .build();

        IllegalArgumentException nullEntry = assertThrows(IllegalArgumentException.class,
                () -> RuleSerialization.fromDescriptor(series, nullEntryDescriptor));
        IllegalArgumentException missingRule = assertThrows(IllegalArgumentException.class,
                () -> RuleSerialization.fromDescriptor(series, missingRuleDescriptor));

        assertThat(nullEntry).hasMessageContaining("Chain link entry cannot be null");
        assertThat(missingRule).hasMessageContaining("Chain link rule cannot be null");
    }

    @Test
    public void deserializeChainRulePropagatesUnexpectedChainLinkRuleFailure() {
        BarSeries series = new MockBarSeriesBuilder().build();
        ComponentDescriptor brokenRule = ComponentDescriptor.builder()
                .withType(BrokenRenameRule.class.getName())
                .withParameters(Map.of("__customName", "custom"))
                .build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("ChainRule")
                .addComponent(ComponentDescriptor.builder()
                        .withType("FixedRule")
                        .withParameters(Map.of("indexes", List.of(1)))
                        .build())
                .withParameters(Map.of("chainLinks", List.of(Map.of("rule", brokenRule))))
                .build();

        NullPointerException exception = assertThrows(NullPointerException.class,
                () -> RuleSerialization.fromDescriptor(series, descriptor));

        assertThat(exception).hasMessage("failed to restore rule name");
    }

    @Test
    public void serializeAndRebuildEnumVarargs() {
        var series = new MockBarSeriesBuilder().build();
        series.barBuilder().endTime(Instant.parse("2024-01-01T12:00:00Z")).add(); // Monday
        series.barBuilder().endTime(Instant.parse("2024-01-02T12:00:00Z")).add(); // Tuesday
        series.barBuilder().endTime(Instant.parse("2024-01-03T12:00:00Z")).add(); // Wednesday
        series.barBuilder().endTime(Instant.parse("2024-01-04T12:00:00Z")).add(); // Thursday
        series.barBuilder().endTime(Instant.parse("2024-01-05T12:00:00Z")).add(); // Friday

        DateTimeIndicator dateTime = new DateTimeIndicator(series, Bar::getEndTime);
        DayOfWeekRule rule = new DayOfWeekRule(dateTime, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);

        assertThat(descriptor.getParameters()).containsKey("daysOfWeek");

        List<String> days = null;
        for (Map.Entry<String, Object> entry : descriptor.getParameters().entrySet()) {
            Object value = entry.getValue();
            if (!(value instanceof List<?> list)) {
                continue;
            }
            if (!list.isEmpty() && list.get(0) instanceof Map<?, ?>) {
                continue;
            }
            boolean allStrings = true;
            for (Object element : list) {
                if (element != null && !(element instanceof String)) {
                    allStrings = false;
                    break;
                }
            }
            if (allStrings) {
                @SuppressWarnings("unchecked")
                List<String> cast = (List<String>) list;
                days = cast;
                break;
            }
        }

        assertThat(days).as("Expected to find daysOfWeek list in descriptor parameters").isNotNull();
        assertThat(days).containsExactlyInAnyOrder("WEDNESDAY", "FRIDAY");

        Rule reconstructed = RuleSerialization.fromDescriptor(series, descriptor);
        assertThat(reconstructed).isInstanceOf(DayOfWeekRule.class);
        Set<DayOfWeek> expected = Set.of(DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY);
        Set<DayOfWeek> actual;
        try {
            var field = DayOfWeekRule.class.getDeclaredField("daysOfWeekSet");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            Set<DayOfWeek> value = (Set<DayOfWeek>) field.get(reconstructed);
            actual = value;
        } catch (IllegalAccessException | NoSuchFieldException ex) {
            throw new AssertionError("Unable to inspect reconstructed rule", ex);
        }
        assertThat(actual).containsExactlyInAnyOrderElementsOf(expected);
    }

    // ==================== Custom Name Tests ====================

    @Test
    public void preserveCustomNameForSimpleRule() {
        BarSeries series = new MockBarSeriesBuilder().build();
        Rule rule = new FixedRule(1);
        rule.setName("My Custom Rule");

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);
        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertThat(restored.getName()).isEqualTo("My Custom Rule");
    }

    @Test
    public void preserveCustomNameForCompositeRule() {
        BarSeries series = new MockBarSeriesBuilder().build();
        Rule entryRule = new FixedRule(1);
        entryRule.setName("Entry");
        Rule exitRule = new FixedRule(2);
        exitRule.setName("Exit");

        Rule andRule = new AndRule(entryRule, exitRule);
        // AndRule automatically sets its name based on child names
        String originalName = andRule.getName();

        ComponentDescriptor descriptor = RuleSerialization.describe(andRule);
        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertThat(restored.getName()).isEqualTo(originalName);
        // Verify child rules also preserved their names
        AndRule restoredAnd = (AndRule) restored;
        assertThat(restoredAnd.getRule1().getName()).isEqualTo("Entry");
        assertThat(restoredAnd.getRule2().getName()).isEqualTo("Exit");
    }

    @Test
    public void preserveCustomNameForNestedCompositeRules() {
        BarSeries series = new MockBarSeriesBuilder().build();
        Rule entryRule = new FixedRule(1);
        entryRule.setName("Entry");
        Rule exitRule = new FixedRule(2);
        exitRule.setName("Exit");

        Rule innerAnd = new AndRule(entryRule, exitRule);
        Rule notExit = new NotRule(exitRule);
        Rule outerOr = new OrRule(innerAnd, notExit);

        String originalName = outerOr.getName();

        ComponentDescriptor descriptor = RuleSerialization.describe(outerOr);
        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertThat(restored.getName()).isEqualTo(originalName);
    }

    @Test
    public void preserveCustomNameForOrRule() {
        BarSeries series = new MockBarSeriesBuilder().build();
        Rule rule1 = new FixedRule(1);
        rule1.setName("Rule1");
        Rule rule2 = new FixedRule(2);
        rule2.setName("Rule2");

        Rule orRule = new OrRule(rule1, rule2);
        String originalName = orRule.getName();

        ComponentDescriptor descriptor = RuleSerialization.describe(orRule);
        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertThat(restored.getName()).isEqualTo(originalName);
    }

    @Test
    public void preserveCustomNameForXorRule() {
        BarSeries series = new MockBarSeriesBuilder().build();
        Rule rule1 = new FixedRule(1);
        rule1.setName("Rule1");
        Rule rule2 = new FixedRule(2);
        rule2.setName("Rule2");

        Rule xorRule = new XorRule(rule1, rule2);
        String originalName = xorRule.getName();

        ComponentDescriptor descriptor = RuleSerialization.describe(xorRule);
        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertThat(restored.getName()).isEqualTo(originalName);
    }

    @Test
    public void preserveCustomNameForNotRule() {
        BarSeries series = new MockBarSeriesBuilder().build();
        Rule rule = new FixedRule(1);
        rule.setName("MyRule");

        Rule notRule = new NotRule(rule);
        String originalName = notRule.getName();

        ComponentDescriptor descriptor = RuleSerialization.describe(notRule);
        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertThat(restored.getName()).isEqualTo(originalName);
    }

    // ==================== AndRule-Specific Tests ====================

    private static Fixture newFixture() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator slowSma = new SMAIndicator(close, 3);
        SMAIndicator fastSma = new SMAIndicator(close, 2);

        Rule entry = new AndRule(new OverIndicatorRule(fastSma, slowSma), new UnderIndicatorRule(fastSma, slowSma));
        Rule exit = new UnderIndicatorRule(fastSma, slowSma);

        Strategy strategy = new BaseStrategy("Test", entry, exit, 2);

        return new Fixture(series, entry, strategy);
    }

    private static ComponentDescriptor withChildLabels(ComponentDescriptor descriptor) {
        ComponentDescriptor.Builder parent = ComponentDescriptor.builder()
                .withType(descriptor.getType())
                .withParameters(descriptor.getParameters());
        int index = 1;
        for (ComponentDescriptor component : descriptor.getComponents()) {
            ComponentDescriptor.Builder child = ComponentDescriptor.builder()
                    .withType(component.getType())
                    .withLabel("rule" + index++)
                    .withParameters(component.getParameters());
            for (ComponentDescriptor nested : component.getComponents()) {
                child.addComponent(nested);
            }
            parent.addComponent(child.build());
        }
        return parent.build();
    }

    @Test
    public void roundTripAndRuleWithIndicatorRules() {
        Fixture fixture = newFixture();

        // Serialize
        ComponentDescriptor descriptor = RuleSerialization.describe(fixture.andRule());
        ComponentDescriptor parsed = ComponentSerialization.parse(ComponentSerialization.toJson(descriptor));

        // Deserialize
        Rule restored = RuleSerialization.fromDescriptor(fixture.series(), parsed);

        assertThat(restored).isInstanceOf(AndRule.class);
        assertThat(restored.isSatisfied(3)).isEqualTo(fixture.andRule().isSatisfied(3));
    }

    @Test
    public void roundTripAndRuleFromJson() {
        Fixture fixture = newFixture();

        // Serialize to JSON
        ComponentDescriptor descriptor = RuleSerialization.describe(fixture.andRule());
        String json = ComponentSerialization.toJson(descriptor);

        // Deserialize from JSON
        ComponentDescriptor parsed = ComponentSerialization.parse(json);
        Rule restored = RuleSerialization.fromDescriptor(fixture.series(), parsed);

        assertThat(restored).isInstanceOf(AndRule.class);
        assertThat(restored.isSatisfied(3)).isEqualTo(fixture.andRule().isSatisfied(3));
    }

    @Test
    public void deserializeAndRuleWithLabeledComponents() {
        Fixture fixture = newFixture();

        ComponentDescriptor descriptor = RuleSerialization.describe(fixture.andRule());
        ComponentDescriptor labeled = withChildLabels(descriptor);

        Rule restored = RuleSerialization.fromDescriptor(fixture.series(), labeled);

        assertThat(restored).isInstanceOf(AndRule.class);
        assertThat(restored.isSatisfied(3)).isEqualTo(fixture.andRule().isSatisfied(3));
    }

    @Test
    public void roundTripStrategyWithAndRule() {
        Fixture fixture = newFixture();

        String json = fixture.strategy().toJson();
        Strategy restored = Strategy.fromJson(fixture.series(), json);

        assertThat(restored.getName()).isEqualTo("Test");
        assertThat(restored.getUnstableBars()).isEqualTo(2);
        assertThat(restored.getEntryRule()).isInstanceOf(AndRule.class);

        TradingRecord originalRecord = new BaseTradingRecord();
        TradingRecord restoredRecord = new BaseTradingRecord();
        assertThat(restored.shouldEnter(3, restoredRecord))
                .isEqualTo(fixture.strategy().shouldEnter(3, originalRecord));
    }

    // ==================== VoteRule Rule-Array Tests ====================

    @Test
    @SuppressWarnings("unchecked")
    public void describeVoteRuleIncludesRuleArrayMetadata() {
        BarSeries series = new MockBarSeriesBuilder().withData(1).build();
        VoteRule rule = new VoteRule(2, BooleanRule.TRUE, BooleanRule.FALSE, BooleanRule.TRUE);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);
        Object metadata = descriptor.getParameters().get("__ruleArray_rules");
        assertThat(metadata).as("VoteRule metadata should list component labels").isInstanceOf(List.class);
        List<String> labels = (List<String>) metadata;
        assertThat(labels).containsExactly("rulesIdx0", "rulesIdx1", "rulesIdx2");
        assertThat(descriptor.getComponents()).hasSize(3).allSatisfy(component -> {
            assertThat(component.getLabel()).isNotNull();
            assertThat(component.getType()).isEqualTo("BooleanRule");
        });

        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);
        assertThat(restored).isInstanceOf(VoteRule.class);
        for (int i = 0; i < series.getBarCount(); i++) {
            assertThat(restored.isSatisfied(i)).isEqualTo(rule.isSatisfied(i));
        }
    }

    @Test
    public void reconstructVoteRuleFromDescriptorMetadata() {
        BarSeries series = new MockBarSeriesBuilder().withData(1).build();

        ComponentDescriptor ruleA = ComponentDescriptor.builder()
                .withType("BooleanRule")
                .withLabel("rulesIdx0")
                .withParameters(Map.of("satisfied", true))
                .build();
        ComponentDescriptor ruleB = ComponentDescriptor.builder()
                .withType("BooleanRule")
                .withLabel("rulesIdx1")
                .withParameters(Map.of("satisfied", false))
                .build();
        ComponentDescriptor ruleC = ComponentDescriptor.builder()
                .withType("BooleanRule")
                .withLabel("rulesIdx2")
                .withParameters(Map.of("satisfied", true))
                .build();

        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("VoteRule")
                .withParameters(
                        Map.of("requiredVotes", 2, "__ruleArray_rules", List.of("rulesIdx0", "rulesIdx1", "rulesIdx2")))
                .addComponent(ruleA)
                .addComponent(ruleB)
                .addComponent(ruleC)
                .build();

        Rule reconstructed = RuleSerialization.fromDescriptor(series, descriptor);
        assertThat(reconstructed).isInstanceOf(VoteRule.class);
        assertThat(reconstructed.isSatisfied(0)).as("two true votes should satisfy rule").isTrue();

        ComponentDescriptor roundTripped = RuleSerialization.describe(reconstructed);
        assertThat(roundTripped.getParameters().get("__ruleArray_rules"))
                .isEqualTo(descriptor.getParameters().get("__ruleArray_rules"));
    }

    @Test
    public void customNamesAreSerializedOutOfBandAndRestored() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        FixedRule left = new FixedRule(1);
        left.setName("left-label");
        FixedRule right = new FixedRule(2);
        Rule composite = new AndRule(left, right);
        composite.setName("my-custom-rule");

        ComponentDescriptor descriptor = RuleSerialization.describe(composite);
        assertThat(descriptor.getLabel()).isEqualTo("my-custom-rule");
        assertThat(descriptor.getParameters()).containsEntry("__customName", "my-custom-rule");

        String json = composite.toJson();
        Rule restored = Rule.fromJson(series, json);
        assertThat(restored.getName()).isEqualTo("my-custom-rule");
        assertThat(((AndRule) restored).getRule1().getName()).isEqualTo("left-label");
    }

    @Test
    public void fromJsonRejectsMalformedJsonSyntax() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String json = "{\"type\":\"BooleanRule\"";

        assertThrows(com.google.gson.JsonParseException.class, () -> Rule.fromJson(series, json));
    }

    @Test
    public void fromDescriptorRejectsNonRuleTypeLikeMissingTypeWithoutInitializingIt() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String probeType = StaticInitializerProbe.class.getName();

        IllegalArgumentException nonRule = assertThrows(IllegalArgumentException.class,
                () -> RuleSerialization.fromDescriptor(series, ComponentDescriptor.typeOnly(probeType)));
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class, () -> RuleSerialization
                .fromDescriptor(series, ComponentDescriptor.typeOnly("com.example.MissingRule")));

        assertThat(nonRule).hasMessage("Unknown rule type: " + probeType).hasNoCause();
        assertThat(missing).hasMessage("Unknown rule type: com.example.MissingRule").hasNoCause();
        assertThat(STATIC_INITIALIZER_PROBE_RUNS).hasValue(0);
    }

    @Test
    public void fromDescriptorDecodesEnumsFromDeclaredTypeWithoutLoadingEnumTypeMetadata() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("WaitForRule")
                .withParameters(Map.of("tradeType", TradeType.SELL.name(), "numberOfBars", 1, "__enumType_tradeType",
                        StaticInitializerProbe.class.getName()))
                .build();

        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertThat(RuleSerialization.describe(restored).getParameters()).containsEntry("tradeType", "SELL");
        assertThat(STATIC_INITIALIZER_PROBE_RUNS).hasValue(0);
    }

    @Test
    public void fromDescriptorRejectsFractionalIntegerParameter() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("WaitForRule")
                .withParameters(Map.of("tradeType", TradeType.BUY.name(), "numberOfBars", 1.9))
                .build();

        RuleSerializationException exception = assertThrows(RuleSerializationException.class,
                () -> RuleSerialization.fromDescriptor(series, descriptor));

        assertThat(exception).hasMessageContaining("No compatible constructor");
    }

    @Test
    public void fromDescriptorRejectsOverflowingIntegerParameter() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("WaitForRule")
                .withParameters(Map.of("tradeType", TradeType.BUY.name(), "numberOfBars", 2147483648L))
                .build();

        RuleSerializationException exception = assertThrows(RuleSerializationException.class,
                () -> RuleSerialization.fromDescriptor(series, descriptor));

        assertThat(exception).hasMessageContaining("No compatible constructor");
    }

    @Test
    public void overloadedIndicatorConstructorRequiresConcreteIndicatorTypeMatch() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ClosePriceIndicator closePrice = new ClosePriceIndicator(series);
        OverloadedIndicatorRule rule = new OverloadedIndicatorRule(closePrice, 2);

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);
        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertThat(descriptor.getComponents()).hasSize(1);
        assertThat(descriptor.getComponents().get(0).getType()).isEqualTo("ClosePriceIndicator");
        assertThat(restored).isInstanceOf(OverloadedIndicatorRule.class);
        assertThat(((OverloadedIndicatorRule) restored).getConstructorUsed()).isEqualTo("generic");
    }

    @Test
    public void nestedConstructorMatchingRetainsCompatibilityForUnknownRule() {
        BarSeries series = new MockBarSeriesBuilder().withData(1).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("AndRule")
                .addComponent(ComponentDescriptor.typeOnly("MissingRule"))
                .addComponent(ComponentDescriptor.builder()
                        .withType("BooleanRule")
                        .withParameters(Map.of("satisfied", true))
                        .build())
                .build();

        RuleSerializationException exception = assertThrows(RuleSerializationException.class,
                () -> RuleSerialization.fromDescriptor(series, descriptor));

        assertThat(exception).hasMessageContaining("No compatible constructor");
    }

    @Test
    public void nestedConstructorMatchingPropagatesUnexpectedRuleFailure() {
        BarSeries series = new MockBarSeriesBuilder().withData(1).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("AndRule")
                .addComponent(ComponentDescriptor.builder()
                        .withType(BrokenRenameRule.class.getName())
                        .withParameters(Map.of("__customName", "custom"))
                        .build())
                .addComponent(ComponentDescriptor.builder()
                        .withType("BooleanRule")
                        .withParameters(Map.of("satisfied", true))
                        .build())
                .build();

        NullPointerException exception = assertThrows(NullPointerException.class,
                () -> RuleSerialization.fromDescriptor(series, descriptor));

        assertThat(exception).hasMessage("failed to restore rule name");
    }

    @Test
    public void nestedReflectiveRuleConstructorKeepsUnexpectedCause() {
        BarSeries series = new MockBarSeriesBuilder().withData(1).build();
        ComponentDescriptor broken = ComponentDescriptor.typeOnly(BrokenConstructorRule.class.getName());
        ComponentDescriptor nested = ComponentDescriptor.builder().withType("NotRule").addComponent(broken).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder().withType("NotRule").addComponent(nested).build();

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> RuleSerialization.fromDescriptor(series, descriptor));

        assertThat(exception).hasRootCauseInstanceOf(NullPointerException.class)
                .hasRootCauseMessage("broken rule constructor");
    }

    @Test
    public void nestedReflectiveConstructorValidationStillReportsMismatch() {
        BarSeries series = new MockBarSeriesBuilder().withData(1).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("NotRule")
                .addComponent(ComponentDescriptor.typeOnly(InvalidConstructorRule.class.getName()))
                .build();

        RuleSerializationException exception = assertThrows(RuleSerializationException.class,
                () -> RuleSerialization.fromDescriptor(series, descriptor));

        assertThat(exception).hasMessageContaining("No compatible constructor").hasNoCause();
    }

    public static final class BrokenConstructorRule extends AbstractRule {

        public BrokenConstructorRule() {
            throw new NullPointerException("broken rule constructor");
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return false;
        }
    }

    private static final class InvalidConstructorRule extends AbstractRule {

        InvalidConstructorRule() {
            throw new IllegalArgumentException("invalid configuration");
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return false;
        }
    }

    private static final AtomicInteger STATIC_INITIALIZER_PROBE_RUNS = new AtomicInteger();

    /** Not a rule or enum; descriptor resolution must never initialize it. */
    @Test
    public void untrustedDescriptorRejectsRuleOutsideTa4jWithoutInitializingIt() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ComponentDescriptor descriptor = ComponentDescriptor
                .typeOnly(ta4jtest.external.ExternalRules.UntrustedProbe.class.getName());

        assertThrows(IllegalArgumentException.class, () -> RuleSerialization.fromDescriptor(series, descriptor));
        assertThat(ta4jtest.external.ExternalRules.PROBE_INITIALIZATIONS).hasValue(0);
    }

    @Test
    public void trustedDescriptorRestoresCustomRuleOutsideTa4j() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ComponentDescriptor descriptor = RuleSerialization.describe(new ta4jtest.external.ExternalRules.TrustedRule());

        assertThrows(IllegalArgumentException.class, () -> RuleSerialization.fromDescriptor(series, descriptor));
        assertThat(RuleSerialization.fromTrustedDescriptor(series, descriptor))
                .isInstanceOf(ta4jtest.external.ExternalRules.TrustedRule.class);
    }

    @Test
    public void registeredNestedNamedRuleRoundTripsByBinaryName() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        Class<RuleHolder.RegisteredRule> type = RuleHolder.RegisteredRule.class;
        Rule original = RuleHolder.RegisteredRule.create();
        ComponentDescriptor descriptor = RuleSerialization.describe(original);
        assertThat(descriptor.getType()).isEqualTo("ta4jtest.external.RuleHolder$RegisteredRule");

        NamedRule.registerImplementation(type);
        try {
            assertThat(NamedRule.lookup("RegisteredRule")).contains(type);
            Rule restored = RuleSerialization.fromDescriptor(series, descriptor);
            assertThat(restored).isExactlyInstanceOf(type);
            assertThat(restored.getName()).isEqualTo(original.getName());
            assertThat(restored.isSatisfied(2)).isTrue();
            assertThat(restored.isSatisfied(3)).isFalse();

            // Only the package-private no-arg constructor matches a bare type.
            assertThat(RuleSerialization.fromDescriptor(series, ComponentDescriptor.typeOnly(type.getName())))
                    .isExactlyInstanceOf(type);

            for (String impostor : List.of("ta4jtest.other.RuleHolder$RegisteredRule",
                    "ta4jtest.external.Other$RegisteredRule", "ta4jtest.external.RegisteredRule",
                    "RuleHolder$RegisteredRule")) {
                assertThrows(IllegalArgumentException.class,
                        () -> RuleSerialization.fromDescriptor(series, ComponentDescriptor.typeOnly(impostor)),
                        impostor);
            }
        } finally {
            NamedRule.unregisterImplementation(type);
        }

        assertThrows(IllegalArgumentException.class, () -> RuleSerialization.fromDescriptor(series, descriptor));
    }

    @Test
    public void registeredNestedNamedRuleWithDollarInSimpleNameRoundTrips() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        Class<RuleHolder.Dollar$Rule> type = RuleHolder.Dollar$Rule.class;
        Rule original = RuleHolder.Dollar$Rule.create();
        ComponentDescriptor descriptor = RuleSerialization.describe(original);
        assertThat(descriptor.getType()).isEqualTo("ta4jtest.external.RuleHolder$Dollar$Rule");

        NamedRule.registerImplementation(type);
        try {
            assertThat(NamedRule.lookup("Dollar$Rule")).contains(type);
            Rule restored = RuleSerialization.fromDescriptor(series, descriptor);
            assertThat(restored).isExactlyInstanceOf(type);
            assertThat(restored.getName()).isEqualTo(original.getName());
            assertThat(restored.isSatisfied(3)).isTrue();
            assertThat(restored.isSatisfied(2)).isFalse();

            for (String impostor : List.of("ta4jtest.other.RuleHolder$Dollar$Rule",
                    "ta4jtest.external.Other$Dollar$Rule", "ta4jtest.external.RuleHolder$Rule")) {
                assertThrows(IllegalArgumentException.class,
                        () -> RuleSerialization.fromDescriptor(series, ComponentDescriptor.typeOnly(impostor)),
                        impostor);
            }
        } finally {
            NamedRule.unregisterImplementation(type);
        }

        assertThrows(IllegalArgumentException.class, () -> RuleSerialization.fromDescriptor(series, descriptor));
    }

    @Test
    public void untrustedDescriptorCannotUseNonPublicConstructors() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        // The private constructor skips the validation the public constructor
        // performs and wraps an arbitrary rule.
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("org.ta4j.core.rules.elliott.ElliottScenarioTimeStopRule")
                .addComponent(RuleSerialization.describe(BooleanRule.TRUE))
                .build();

        assertThrows(RuleSerializationException.class, () -> RuleSerialization.fromDescriptor(series, descriptor));
        assertThat(RuleSerialization.fromTrustedDescriptor(series, descriptor).getClass().getSimpleName())
                .isEqualTo("ElliottScenarioTimeStopRule");
    }

    private static final class StaticInitializerProbe {

        static {
            STATIC_INITIALIZER_PROBE_RUNS.incrementAndGet();
        }

        private StaticInitializerProbe() {
        }
    }

    public static final class BrokenRenameRule extends AbstractRule {

        @Override
        public void setName(String name) {
            throw new NullPointerException("failed to restore rule name");
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return false;
        }
    }

    public static final class ConstructorPreferenceRule extends AbstractRule {

        private final Num amount;
        private final int barCount;
        private final String constructorUsed;

        public ConstructorPreferenceRule(Num amount, int barCount) {
            this.amount = amount;
            this.barCount = barCount;
            this.constructorUsed = "num";
        }

        public ConstructorPreferenceRule(Number amount, int barCount) {
            this.amount = DecimalNumFactory.getInstance().numOf(amount);
            this.barCount = barCount;
            this.constructorUsed = "number";
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return false;
        }

        private Num getAmount() {
            return amount;
        }

        private int getBarCount() {
            return barCount;
        }

        private String getConstructorUsed() {
            return constructorUsed;
        }
    }

    public static final class OverloadedIndicatorRule extends AbstractRule {

        private final Indicator<Num> indicator;
        private final int barCount;
        private final String constructorUsed;

        public OverloadedIndicatorRule(ATRIndicator indicator, int barCount) {
            this.indicator = indicator;
            this.barCount = barCount;
            this.constructorUsed = "atr";
        }

        public OverloadedIndicatorRule(Indicator<Num> indicator, int barCount) {
            this.indicator = indicator;
            this.barCount = barCount;
            this.constructorUsed = "generic";
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return false;
        }

        private Indicator<Num> getIndicator() {
            return indicator;
        }

        private int getBarCount() {
            return barCount;
        }

        private String getConstructorUsed() {
            return constructorUsed;
        }
    }

    public static final class AmbiguousNumericRule extends AbstractRule {

        private final Number amount;
        private final Number barCount;

        public AmbiguousNumericRule(Integer amount, Long barCount) {
            this.amount = amount;
            this.barCount = barCount;
        }

        public AmbiguousNumericRule(Long amount, Integer barCount) {
            this.amount = amount;
            this.barCount = barCount;
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return false;
        }

        private Number getAmount() {
            return amount;
        }

        private Number getBarCount() {
            return barCount;
        }
    }

    @Test
    public void toDescriptorRejectsNonFiniteNumericParameter() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        Rule rule = new InSlopeRule(new ClosePriceIndicator(series), NaN.NaN);

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, rule::toDescriptor);
        assertThat(exception.getMessage()).contains("Non-finite numeric parameter");
    }

    private record Fixture(BarSeries series, Rule andRule, Strategy strategy) {
    }

    @AfterEach
    void unregisterPlugins() {
        MockPlugins.unregisterAll();
    }

    @Test
    void pluginRulesNeedARegisteredResolverToRestore() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
        String json = RuleSerialization.describe(MockPlugins.newPluginRule(MockPlugins.firstVersion(), series))
                .toString();
        TypeResolver.unregisterAll(MockPlugins.FIRST_OWNER);

        assertThrows(IllegalArgumentException.class,
                () -> RuleSerialization.fromDescriptor(series, ComponentSerialization.parse(json)));
        assertThrows(IllegalArgumentException.class,
                () -> RuleSerialization.fromTrustedDescriptor(series, ComponentSerialization.parse(json)));
    }

    @Test
    void registeredResolverRoundTripsPluginRules() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
        Class<?> pluginRule = MockPlugins.firstVersion().loadClass(MockPlugins.RULE);
        Rule rule = MockPlugins.newPluginRule(MockPlugins.firstVersion(), series);
        ComponentDescriptor descriptor = ComponentSerialization.parse(RuleSerialization.describe(rule).toString());

        assertEquals(MockPlugins.RULE, descriptor.getType());
        assertSame(pluginRule, descriptor.getTypeClass());
        for (Rule restored : List.of(RuleSerialization.fromDescriptor(series, descriptor),
                RuleSerialization.fromTrustedDescriptor(series, descriptor))) {
            assertSame(pluginRule, restored.getClass());
            assertEquals(rule.isSatisfied(4), restored.isSatisfied(4));
        }
    }

    @Test
    void registeredNamedRuleWinsOverAResolverForTheSameName() throws Exception {
        @SuppressWarnings("unchecked")
        Class<? extends NamedRule> registered = (Class<? extends NamedRule>) MockPlugins.firstVersion()
                .loadClass(MockPlugins.PACKAGE + ".PluginNamedRule");
        NamedRule.registerImplementation(MockPlugins.FIRST_OWNER, registered);
        TypeResolver.register(MockPlugins.SECOND_OWNER, TypeResolver.definedBy(MockPlugins.secondVersion()));

        assertSame(registered, RuleSerialization.resolveRuleType(MockPlugins.PACKAGE + ".PluginNamedRule").type());
    }

    @Test
    void resolversDoNotOverrideBuiltInChildTypes() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        TypeResolver.register(MockPlugins.FIRST_OWNER, name -> {
            throw new AssertionError("resolver consulted for " + name);
        });
        Rule rule = new OverIndicatorRule(new ClosePriceIndicator(series), new ClosePriceIndicator(series));
        ComponentDescriptor descriptor = ComponentSerialization.parse(RuleSerialization.describe(rule).toString());

        assertSame(OverIndicatorRule.class, RuleSerialization.fromDescriptor(series, descriptor).getClass());
    }

    @Test
    void ruleChildrenMatchResolvedIndicatorsWhateverTheirName() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
        for (String type : List.of("Signal", "RuleSignal")) {
            @SuppressWarnings("unchecked")
            Indicator<Num> plugin = (Indicator<Num>) MockPlugins.firstVersion()
                    .loadClass(MockPlugins.PACKAGE + "." + type)
                    .getConstructor(Indicator.class)
                    .newInstance(new ClosePriceIndicator(series));
            Rule rule = new OverIndicatorRule(plugin, new ClosePriceIndicator(series));
            ComponentDescriptor descriptor = ComponentSerialization.parse(RuleSerialization.describe(rule).toString());

            Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

            assertEquals(rule.isSatisfied(3), restored.isSatisfied(3), type);
        }
    }

    @Test
    void registeredNamedRuleChildrenMatchByClassWhateverTheirName() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
        Class<? extends NamedRule> toggleType = MockPlugins.firstVersion()
                .loadClass(MockPlugins.PACKAGE + ".Toggle")
                .asSubclass(NamedRule.class);
        NamedRule.registerImplementation(MockPlugins.FIRST_OWNER, toggleType);
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("AndRule")
                .addComponent(ComponentDescriptor.builder().withType(toggleType.getName()).build())
                .addComponent(RuleSerialization.describe(BooleanRule.TRUE))
                .build();

        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertSame(AndRule.class, restored.getClass());
        assertThat(restored.isSatisfied(3)).isTrue();
    }

    @Test
    void ruleChildrenSkipNewerResolversOfTheWrongKind() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        String signal = MockPlugins.PACKAGE + ".Signal";
        try (URLClassLoader ruleLoader = MockPlugins.compile(MockPlugins.newRoot("signal-rule"), Map.of(signal, """
                package %s;

                public class Signal extends org.ta4j.core.rules.AbstractRule {
                    @Override
                    public boolean isSatisfied(int index, org.ta4j.core.TradingRecord tradingRecord) {
                        return true;
                    }
                }
                """.formatted(MockPlugins.PACKAGE)), "", MockPlugins.class.getClassLoader(), "")) {
            TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
            TypeResolver.register(MockPlugins.SECOND_OWNER, TypeResolver.definedBy(ruleLoader));
            @SuppressWarnings("unchecked")
            Indicator<Num> plugin = (Indicator<Num>) MockPlugins.firstVersion()
                    .loadClass(signal)
                    .getConstructor(Indicator.class)
                    .newInstance(new ClosePriceIndicator(series));
            Rule rule = new OverIndicatorRule(plugin, new ClosePriceIndicator(series));
            ComponentDescriptor descriptor = ComponentSerialization.parse(RuleSerialization.describe(rule).toString());

            Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

            assertEquals(rule.isSatisfied(3), restored.isSatisfied(3));
        }
    }

    @Test
    void namedRulesDoNotShadowBuiltInChildTypes() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        try (URLClassLoader loader = MockPlugins.compile(MockPlugins.newRoot("shadow"),
                Map.of("acme.shadow.ClosePriceIndicator", """
                        package acme.shadow;

                        import org.ta4j.core.BarSeries;
                        import org.ta4j.core.TradingRecord;
                        import org.ta4j.core.rules.named.NamedRule;

                        public class ClosePriceIndicator extends NamedRule {
                            public ClosePriceIndicator(BarSeries series, String... parameters) {
                                super(ClosePriceIndicator.class, parameters);
                            }

                            @Override
                            public boolean isSatisfied(int index, TradingRecord tradingRecord) {
                                return true;
                            }
                        }
                        """), "", getClass().getClassLoader(), "")) {
            NamedRule.registerImplementation(MockPlugins.FIRST_OWNER,
                    loader.loadClass("acme.shadow.ClosePriceIndicator").asSubclass(NamedRule.class));
            Rule rule = new OverIndicatorRule(new ClosePriceIndicator(series), new ClosePriceIndicator(series));
            ComponentDescriptor descriptor = ComponentSerialization.parse(RuleSerialization.describe(rule).toString());

            assertSame(OverIndicatorRule.class, RuleSerialization.fromDescriptor(series, descriptor).getClass());
        }
    }

    @Test
    void trustedNestedRulesMatchCustomChildrenWhateverTheirName() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        ComponentDescriptor descriptor = RuleSerialization.describe(new NotRule(new ta4jtest.external.Gate()));

        Rule restored = RuleSerialization.fromTrustedDescriptor(series, descriptor);

        assertSame(NotRule.class, restored.getClass());
        assertThat(restored.isSatisfied(3)).isFalse();
    }

    @Test
    void chainedRulesKeepEveryOperand() {
        Rule a = new FixedRule(1);
        Rule b = new FixedRule(2);
        Rule c = new FixedRule(3);
        Rule aOrB = a.or(b);
        Rule all = aOrB.or(c);

        assertCopySatisfiedAt(aOrB.or(c), 1, 2, 3);
        assertCopySatisfiedAt(a.or(b.or(c)), 1, 2, 3);
        assertCopySatisfiedAt(all.or(new FixedRule(4)), 1, 2, 3, 4);
        assertCopySatisfiedAt(all.and(aOrB).and(b), 2);
        assertCopySatisfiedAt(aOrB.and(new FixedRule(2, 3)), 2);
        assertCopySatisfiedAt(a.xor(b).xor(c), 1, 2, 3);
        assertCopySatisfiedAt(all.negation(), 0, 4, 5);
        assertCopySatisfiedAt(a.negation().or(c), 0, 2, 3, 4, 5);
        assertCopySatisfiedAt(new AndWithThresholdRule(aOrB, c, 2), 3);
        assertCopySatisfiedAt(new OrWithThresholdRule(aOrB, c, 1), 1, 2, 3);
        assertCopySatisfiedAt(new VoteRule(1, all, new FixedRule(5)), 1, 2, 3, 5);
    }

    @Test
    void optionalRuleStaysAbsentWhenAnotherRuleIsChained() {
        Rule all = new FixedRule(1).or(new FixedRule(2)).or(new FixedRule(3));
        TriggeredRule.Stage stage = new TriggeredRule.Stage(new FixedRule(4), new FixedRule(5));

        ComponentDescriptor withoutReset = RuleSerialization.describe(new TriggeredRule(all, stage));
        ComponentDescriptor withReset = RuleSerialization.describe(new TriggeredRule(new FixedRule(0), all, stage));

        // Active rule, trigger and delegate
        assertThat(withoutReset.getComponents()).hasSize(3);
        assertCopySatisfiedAt(new TriggeredRule(all, stage), 1, 2, 3, 5);
        // The reset rule follows the active rule and keeps its own chain
        assertThat(withReset.getComponents()).hasSize(4);
        assertThat(withReset.getComponents().get(1).getComponents()).extracting(ComponentDescriptor::getType)
                .containsExactly("OrRule", "FixedRule");
    }

    @Test
    void cooldownKeepsChainedResetRule() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 9, 9, 9, 9, 9).build();
        TradingRecord record = new BaseTradingRecord();
        record.enter(0, series.getBar(0).getClosePrice(), series.numFactory().one());
        record.exit(1, series.getBar(1).getClosePrice(), series.numFactory().one());
        Rule reset = new FixedRule(2).or(new FixedRule(3)).or(new FixedRule(4));
        Rule rule = new LossTriggeredCooldownRule(series, 10, reset, TradeType.BUY);

        Rule restored = RuleSerialization.fromDescriptor(series, RuleSerialization.describe(rule));

        assertThat(satisfiedIndexes(restored, series, record)).containsExactly(2, 3, 4);
    }

    @Test
    void indicatorRulesKeepOperandsNextToCompositeIndicators() {
        BarSeries series = new MockBarSeriesBuilder().withData(5, 7, 6, 9, 4, 8, 3, 11, 10, 2, 12, 6, 7, 5, 9).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        MACDIndicator macd = new MACDIndicator(close, 2, 4);
        EMAIndicator signal = macd.getSignalLine(3);

        for (Rule rule : List.of(new OverIndicatorRule(macd, signal), new UnderIndicatorRule(macd, signal),
                new CrossedDownIndicatorRule(macd, signal), new InPipeRule(close, 8, 4))) {
            Rule restored = RuleSerialization.fromDescriptor(series, RuleSerialization.describe(rule));

            List<Integer> expected = satisfiedIndexes(rule, series, null);
            assertThat(expected).isNotEmpty().hasSizeLessThan(series.getBarCount());
            assertThat(satisfiedIndexes(restored, series, null)).as(rule.getClass().getSimpleName())
                    .isEqualTo(expected);
        }
    }

    @Test
    void fieldsNamedUnlikeTheirParametersComeBeforeNestedComponents() {
        BarSeries series = new MockBarSeriesBuilder().withData(5, 7, 6, 9, 4, 8, 3, 11, 10, 2).build();
        MACDIndicator macd = new MACDIndicator(new ClosePriceIndicator(series), 2, 4);
        Rule chained = new FixedRule(1).or(new FixedRule(2));
        Rule rule = new RenamedFieldsRule(chained, new NotRule(new FixedRule(3)), macd, new SMAIndicator(macd, 3));

        ComponentDescriptor descriptor = RuleSerialization.describe(rule);

        assertThat(descriptor.getComponents()).extracting(ComponentDescriptor::getType)
                .containsExactly("OrRule", "NotRule", "MACDIndicator", "SMAIndicator");
    }

    @Test
    void fieldNamedLikeLaterParameterIsNotTakenByEarlierOne() {
        BarSeries series = new MockBarSeriesBuilder().withData(5, 7, 6, 9, 4, 8, 3, 11, 10, 2).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator sma = new SMAIndicator(close, 3);
        Rule rule = new PartlyRenamedFieldsRule(new FixedRule(1, 2, 3, 5, 6), new FixedRule(2), close, sma);
        List<Integer> expected = satisfiedIndexes(rule, series, null);

        // Swapping either pair of operands gives other indexes
        assertThat(expected).containsExactly(1, 3, 5);
        Rule copy = RuleCopies.copy(rule);
        assertNotSame(rule, copy);
        assertThat(satisfiedIndexes(copy, series, null)).isEqualTo(expected);
        ComponentDescriptor descriptor = ComponentSerialization.parse(rule.toJson());
        assertThat(satisfiedIndexes(RuleSerialization.fromTrustedDescriptor(series, descriptor), series, null))
                .isEqualTo(expected);
    }

    @Test
    void nestedComponentsStandInForCompositeFieldBeforeLaterOperand() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator sma = new SMAIndicator(close, 3);
        EMAIndicator ema = new EMAIndicator(close, 3);

        for (Rule rule : List.of(new GuardedCrossRule(sma, ema, close), new RenamedGuardedCrossRule(sma, ema, close))) {
            assertThat(RuleSerialization.describe(rule).getComponents()).as(rule.getClass().getSimpleName())
                    .extracting(ComponentDescriptor::getType)
                    .containsExactly("SMAIndicator", "EMAIndicator", "ClosePriceIndicator");
        }
    }

    @Test
    void nestedComponentsStandInForCompositeFieldNextToBooleanOperand() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator sma = new SMAIndicator(close, 3);
        EMAIndicator ema = new EMAIndicator(close, 3);
        CrossIndicator guard = new CrossIndicator(close, sma);

        for (Rule rule : List.of(new BooleanGuardedCrossRule(guard, sma, ema),
                new RenamedBooleanGuardedCrossRule(guard, sma, ema))) {
            assertThat(RuleSerialization.describe(rule).getComponents()).as(rule.getClass().getSimpleName())
                    .extracting(ComponentDescriptor::getType)
                    .containsExactly("CrossIndicator", "SMAIndicator", "EMAIndicator");
            assertNotSame(rule, RuleCopies.copy(rule));
        }
    }

    @Test
    void nestedComponentsAreIgnoredWhenFieldsFillEveryParameter() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        Rule rule = new DerivedCrossRule(new CrossIndicator(close, new SMAIndicator(close, 3)),
                new EMAIndicator(close, 3));

        assertThat(RuleSerialization.describe(rule).getComponents()).extracting(ComponentDescriptor::getType)
                .containsExactly("CrossIndicator", "EMAIndicator");
    }

    @Test
    void nestedComponentsOfTwoCompositeFieldsStayApart() {
        BarSeries series = new MockBarSeriesBuilder().withData(5, 7, 6, 9, 4, 8, 3, 11, 10, 2).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        Rule rule = new TwoCrossesRule(close, new SMAIndicator(close, 2), new EMAIndicator(close, 3),
                new SMAIndicator(close, 4));
        List<ComponentDescriptor> expected = RuleSerialization.describe(rule).getComponents();

        assertThat(expected).extracting(ComponentDescriptor::getType)
                .containsExactly("ClosePriceIndicator", "SMAIndicator", "EMAIndicator", "SMAIndicator");
        assertThat(expected).extracting(ComponentDescriptor::getLabel).doesNotHaveDuplicates();
        Rule copy = RuleCopies.copy(rule);
        assertNotSame(rule, copy);
        assertThat(RuleSerialization.describe(copy).getComponents()).isEqualTo(expected);
        ComponentDescriptor descriptor = ComponentSerialization.parse(rule.toJson());
        Rule restored = RuleSerialization.fromTrustedDescriptor(series, descriptor);
        assertThat(RuleSerialization.describe(restored).getComponents()).isEqualTo(expected);
    }

    private static void assertCopySatisfiedAt(Rule rule, Integer... indexes) {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5, 6).build();

        // A failed copy returns the source, which would satisfy the check below
        Rule copy = RuleCopies.copy(rule);
        assertNotSame(rule, copy);
        assertThat(satisfiedIndexes(copy, series, null)).containsExactly(indexes);
        assertThat(satisfiedIndexes(Rule.fromJson(series, rule.toJson()), series, null)).containsExactly(indexes);
    }

    private static List<Integer> satisfiedIndexes(Rule rule, BarSeries series, TradingRecord record) {
        return IntStream.rangeClosed(series.getBeginIndex(), series.getEndIndex())
                .filter(index -> rule.isSatisfied(index, record))
                .boxed()
                .toList();
    }

    public static final class GuardedCrossRule extends AbstractRule {
        private final CrossIndicator cross;
        private final Indicator<Num> reference;

        public GuardedCrossRule(Indicator<Num> first, Indicator<Num> second, Indicator<Num> reference) {
            this.cross = new CrossIndicator(second, first);
            this.reference = reference;
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return cross.getValue(index) && !reference.getValue(index).isNaN();
        }
    }

    public static final class RenamedGuardedCrossRule extends AbstractRule {
        private final CrossIndicator cross;
        private final Indicator<Num> baseline;

        public RenamedGuardedCrossRule(Indicator<Num> first, Indicator<Num> second, Indicator<Num> reference) {
            this.cross = new CrossIndicator(second, first);
            this.baseline = reference;
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return cross.getValue(index) && !baseline.getValue(index).isNaN();
        }
    }

    /** The cross field could fill the guard parameter, but the guard field does. */
    public static final class BooleanGuardedCrossRule extends AbstractRule {
        private final Indicator<Boolean> guard;
        private final CrossIndicator cross;

        public BooleanGuardedCrossRule(Indicator<Boolean> guard, Indicator<Num> first, Indicator<Num> second) {
            this.guard = guard;
            this.cross = new CrossIndicator(second, first);
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return guard.getValue(index) && cross.getValue(index);
        }
    }

    /**
     * Like {@link BooleanGuardedCrossRule}, but no field has a parameter's name.
     */
    public static final class RenamedBooleanGuardedCrossRule extends AbstractRule {
        private final Indicator<Boolean> condition;
        private final CrossIndicator cross;

        public RenamedBooleanGuardedCrossRule(Indicator<Boolean> guard, Indicator<Num> first, Indicator<Num> second) {
            this.condition = guard;
            this.cross = new CrossIndicator(second, first);
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return condition.getValue(index) && cross.getValue(index);
        }
    }

    /** Derives the cross field, which is not an operand, from its reference. */
    public static final class DerivedCrossRule extends AbstractRule {
        private final Indicator<Boolean> guard;
        private final CrossIndicator cross;
        private final Indicator<Num> baseline;

        public DerivedCrossRule(Indicator<Boolean> guard, Indicator<Num> reference) {
            this.guard = guard;
            this.cross = new CrossIndicator(new SMAIndicator(reference, 2), new SMAIndicator(reference, 3));
            this.baseline = reference;
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return guard.getValue(index) && cross.getValue(index) && !baseline.getValue(index).isNaN();
        }
    }

    public static final class TwoCrossesRule extends AbstractRule {
        private final CrossIndicator entry;
        private final CrossIndicator filter;

        public TwoCrossesRule(Indicator<Num> firstUp, Indicator<Num> firstLow, Indicator<Num> secondUp,
                Indicator<Num> secondLow) {
            this.entry = new CrossIndicator(firstLow, firstUp);
            this.filter = new CrossIndicator(secondLow, secondUp);
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return entry.getValue(index) || filter.getValue(index);
        }
    }

    /** Declares the fields of its second and fourth parameters first. */
    public static final class PartlyRenamedFieldsRule extends AbstractRule {
        private final Rule guard;
        private final Rule left;
        private final Indicator<Num> slow;
        private final Indicator<Num> fast;

        public PartlyRenamedFieldsRule(Rule firstOperand, Rule guard, Indicator<Num> firstIndicator,
                Indicator<Num> slow) {
            this.guard = guard;
            this.left = firstOperand;
            this.slow = slow;
            this.fast = firstIndicator;
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return left.isSatisfied(index, tradingRecord) && !guard.isSatisfied(index, tradingRecord)
                    && fast.getValue(index).isGreaterThan(slow.getValue(index));
        }
    }

    public static final class RenamedFieldsRule extends AbstractRule {
        private final Rule left;
        private final Rule right;
        private final Indicator<Num> fast;
        private final Indicator<Num> slow;

        public RenamedFieldsRule(Rule firstRule, Rule secondRule, Indicator<Num> firstIndicator,
                Indicator<Num> secondIndicator) {
            this.left = firstRule;
            this.right = secondRule;
            this.fast = firstIndicator;
            this.slow = secondIndicator;
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return (left.isSatisfied(index, tradingRecord) || right.isSatisfied(index, tradingRecord))
                    && fast.getValue(index).isGreaterThan(slow.getValue(index));
        }
    }
}
