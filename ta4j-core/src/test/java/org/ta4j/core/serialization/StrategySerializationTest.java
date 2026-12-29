/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URLClassLoader;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseStrategy;
import org.ta4j.core.BaseTradingRecord;
import org.ta4j.core.Indicator;
import org.ta4j.core.Rule;
import org.ta4j.core.Strategy;
import org.ta4j.core.TradingRecord;
import org.ta4j.core.Trade.TradeType;
import org.ta4j.core.mocks.MockPlugins;
import org.ta4j.core.named.NamedAssetRegistry;
import org.ta4j.core.num.DecimalNumFactory;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.DoubleNumFactory;
import org.ta4j.core.num.Num;
import org.ta4j.core.indicators.averages.SMAIndicator;
import org.ta4j.core.indicators.averages.EMAIndicator;
import org.ta4j.core.indicators.RSIIndicator;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.indicators.helpers.CrossIndicator;
import org.ta4j.core.indicators.helpers.FixedBooleanIndicator;
import org.ta4j.core.rules.named.NamedRule;
import org.ta4j.core.rules.AndRule;
import org.ta4j.core.rules.BooleanIndicatorRule;
import org.ta4j.core.rules.CrossedDownIndicatorRule;
import org.ta4j.core.rules.CrossedUpIndicatorRule;
import org.ta4j.core.rules.FixedRule;
import org.ta4j.core.rules.OrRule;
import org.ta4j.core.rules.OverIndicatorRule;
import org.ta4j.core.rules.StopGainRule;
import org.ta4j.core.rules.StopLossRule;
import org.ta4j.core.rules.UnderIndicatorRule;
import org.ta4j.core.strategy.named.NamedStrategy;
import org.ta4j.core.strategy.named.NamedStrategyFixture;

import ta4jtest.external.RuleHolder;

public class StrategySerializationTest {

    @Test
    public void fromDescriptorWrapsMissingFactoryMethodDependency() throws Exception {
        try (MissingDependencyFixture fixture = new MissingDependencyFixture()) {
            IllegalStateException exception = assertThrows(IllegalStateException.class,
                    () -> fixture.invoke("deserializeStrategy"));
            assertThat(exception).hasCauseInstanceOf(NoClassDefFoundError.class);
        }
    }

    /**
     * Cleans up static registrations made by test fixtures to prevent interference
     * between test runs, especially when tests execute in parallel or the test
     * suite runs multiple times in the same JVM.
     */
    @AfterEach
    public void tearDown() {
        // Unregister test-specific named strategies that use static initializers
        NamedStrategy.unregisterImplementation(ToggleNamedStrategy.class);
        NamedStrategy.unregisterImplementation(MultiLevelToggleNamedStrategy.class);
        NamedStrategy.unregisterImplementation(AutoScanNamedStrategy.class);
        MockPlugins.unregisterAll();
    }

    @Test
    public void describeStrategy() {
        Rule entry = new SerializableRule(true);
        Rule exit = new SerializableRule(false);

        Strategy strategy = new BaseStrategy("Serializable", entry, exit, 3);

        ComponentDescriptor descriptor = strategy.toDescriptor();

        assertThat(descriptor.getType()).isEqualTo("BaseStrategy");
        assertThat(descriptor.getLabel()).isEqualTo("Serializable");
        assertThat(descriptor.getParameters()).containsEntry("unstableBars", 3);
        assertThat(descriptor.getComponents()).hasSize(2);
        assertThat(descriptor.getComponents()).anySatisfy(child -> {
            assertThat(child.getLabel()).isEqualTo("entry");
            // SerializableRule is an inner class, so it uses fully qualified name
            assertThat(child.getType()).isEqualTo(SerializableRule.class.getName());
            assertThat(child.getParameters()).containsEntry("satisfied", true);
            // __args metadata is no longer serialized
        });
    }

    @Test
    public void roundTripBaseStrategy() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        Strategy original = new BaseStrategy("RoundTrip", new SerializableRule(true), new SerializableRule(false), 2);

        String json = original.toJson();
        Strategy restored = Strategy.fromJson(series, json);

        assertThat(restored).isInstanceOf(BaseStrategy.class);
        assertThat(restored.getName()).isEqualTo(original.getName());
        assertThat(restored.getUnstableBars()).isEqualTo(original.getUnstableBars());
        assertThat(restored.getEntryRule().getName()).isEqualTo(original.getEntryRule().getName());
        assertThat(restored.getExitRule().getName()).isEqualTo(original.getExitRule().getName());

        TradingRecord record = new BaseTradingRecord();
        assertThat(restored.shouldEnter(3, record)).isTrue();
        assertThat(restored.shouldExit(3, record)).isFalse();
    }

    @Test
    void roundTripKeepsEveryChainedRule() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5, 6, 7, 8).build();
        Strategy original = new BaseStrategy("Chained",
                new FixedRule(0, 1, 2).and(new FixedRule(1, 2, 3).or(new FixedRule(0))).and(new FixedRule(2)),
                new FixedRule(4).or(new FixedRule(5)).or(new FixedRule(6)));

        Strategy restored = Strategy.fromJson(series, original.toJson());

        for (int index = series.getBeginIndex(); index <= series.getEndIndex(); index++) {
            assertThat(restored.shouldEnter(index)).as("entry at %d", index).isEqualTo(index == 2);
            assertThat(restored.shouldExit(index)).as("exit at %d", index).isEqualTo(index >= 4 && index <= 6);
        }
    }

    @Test
    public void roundTripBaseStrategyWithShortStartingType() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        Strategy original = new BaseStrategy("RoundTripShort", new SerializableRule(true), new SerializableRule(false),
                2, TradeType.SELL);

        ComponentDescriptor descriptor = original.toDescriptor();
        assertThat(descriptor.getParameters()).containsEntry("startingType", "SELL");

        String json = original.toJson();
        Strategy restored = Strategy.fromJson(series, json);

        assertThat(restored).isInstanceOf(BaseStrategy.class);
        assertThat(restored.getStartingType()).isEqualTo(TradeType.SELL);
        assertThat(restored.getUnstableBars()).isEqualTo(original.getUnstableBars());
    }

    @Test
    public void serializeIndicatorStrategyToJson() {
        BarSeries series = new MockBarSeriesBuilder().withData(23.1, 24.2, 25.3, 26.4).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator shortSma = new SMAIndicator(close, 2);
        SMAIndicator longSma = new SMAIndicator(close, 3);

        Rule entry = new CrossedUpIndicatorRule(shortSma, longSma);
        Rule exit = new StopLossRule(close, 1.5);

        Strategy strategy = new BaseStrategy("SMA Cross", entry, exit, 1);

        String json = strategy.toJson();

        assertThat(json).isEqualTo(
                """
                        {"type":"BaseStrategy","label":"SMA Cross","parameters":{"unstableBars":1},"rules":[{"type":"CrossedUpIndicatorRule","label":"entry","components":[{"type":"SMAIndicator","parameters":{"barCount":2},"components":[{"type":"ClosePriceIndicator"}]},{"type":"SMAIndicator","parameters":{"barCount":3},"components":[{"type":"ClosePriceIndicator"}]}]},{"type":"StopLossRule","label":"exit","parameters":{"lossPercentage":"1.5"},"components":[{"type":"ClosePriceIndicator"}]}]}""");
    }

    @Test
    public void versionTwoPayloadNormalizesToCanonicalDescriptor() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5, 6, 7, 8, 9, 10).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "Momentum_Crossover",
                  "unstableBars": 1,
                  "entryRule": {
                    "type": "CrossedUpIndicatorRule",
                    "args": ["SMA(12)", "SMA(26)"]
                  },
                  "exitRule": {
                    "type": "OrRule",
                    "rules": [
                      { "type": "StopLossRule", "args": ["2.5%"] },
                      { "type": "CrossedDownIndicatorRule", "args": ["SMA(12)", "SMA(26)"] }
                    ]
                  }
                }
                """;

        Strategy restored = Strategy.fromJson(series, v2Json);

        ComponentDescriptor expectedDescriptor = ComponentDescriptor.builder()
                .withType("BaseStrategy")
                .withLabel("Momentum_Crossover")
                .withParameters(Map.of("unstableBars", 1))
                .addComponent(ComponentDescriptor.builder()
                        .withType("CrossedUpIndicatorRule")
                        .withLabel("entry")
                        .addComponent(ComponentDescriptor.builder()
                                .withType("SMAIndicator")
                                .withParameters(Map.of("barCount", 12))
                                .addComponent(ComponentDescriptor.builder().withType("ClosePriceIndicator").build())
                                .build())
                        .addComponent(ComponentDescriptor.builder()
                                .withType("SMAIndicator")
                                .withParameters(Map.of("barCount", 26))
                                .addComponent(ComponentDescriptor.builder().withType("ClosePriceIndicator").build())
                                .build())
                        .build())
                .addComponent(ComponentDescriptor.builder()
                        .withType("OrRule")
                        .withLabel("exit")
                        .withParameters(Map.of("__customName", "OrRule(StopLossRule,CrossedDownIndicatorRule)"))
                        .addComponent(ComponentDescriptor.builder()
                                .withType("StopLossRule")
                                .withLabel("rule1")
                                .withParameters(Map.of("lossPercentage", "2.5"))
                                .addComponent(ComponentDescriptor.builder().withType("ClosePriceIndicator").build())
                                .build())
                        .addComponent(ComponentDescriptor.builder()
                                .withType("CrossedDownIndicatorRule")
                                .withLabel("rule2")
                                .addComponent(ComponentDescriptor.builder()
                                        .withType("SMAIndicator")
                                        .withParameters(Map.of("barCount", 12))
                                        .addComponent(
                                                ComponentDescriptor.builder().withType("ClosePriceIndicator").build())
                                        .build())
                                .addComponent(ComponentDescriptor.builder()
                                        .withType("SMAIndicator")
                                        .withParameters(Map.of("barCount", 26))
                                        .addComponent(
                                                ComponentDescriptor.builder().withType("ClosePriceIndicator").build())
                                        .build())
                                .build())
                        .build())
                .build();

        assertThat(restored).isInstanceOf(BaseStrategy.class);
        assertThat(restored.getName()).isEqualTo("Momentum_Crossover");
        assertThat(restored.getUnstableBars()).isEqualTo(1);
        assertThat(restored.toJson()).isEqualTo(ComponentSerialization.toJson(expectedDescriptor));
        assertThat(restored.toJson()).doesNotContain("\"version\":2");
    }

    @Test
    public void versionTwoPayloadSupportsNestedIndicatorObjectsAndShortStartingType() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 11, 9, 12, 13, 8, 14, 15, 7, 16).build();
        String v2Json = """
                {
                  "version": 2,
                  "type": "org.ta4j.core.BaseStrategy",
                  "name": "Short_RSI_Mean_Reversion",
                  "unstableBars": "2",
                  "startingType": "sell",
                  "entryRule": {
                    "type": "OverIndicatorRule",
                    "args": [
                      { "type": "RSI", "args": [14] },
                      60
                    ]
                  },
                  "exitRule": {
                    "type": "CrossedDownIndicatorRule",
                    "args": [
                      { "type": "EMA", "args": [{ "type": "RSI", "args": [14] }, 5] },
                      50
                    ]
                  }
                }
                """;

        ClosePriceIndicator closePriceIndicator = new ClosePriceIndicator(series);
        RSIIndicator rsiIndicator = new RSIIndicator(closePriceIndicator, 14);
        Rule expectedEntry = new OverIndicatorRule(rsiIndicator, 60);
        Rule expectedExit = new CrossedDownIndicatorRule(new EMAIndicator(rsiIndicator, 5), 50);
        Strategy expected = new BaseStrategy("Short_RSI_Mean_Reversion", expectedEntry, expectedExit, 2,
                TradeType.SELL);
        Strategy expectedCanonical = Strategy.fromJson(series, expected.toJson());

        Strategy restored = Strategy.fromJson(series, v2Json);

        assertThat(restored).isInstanceOf(BaseStrategy.class);
        assertThat(restored.getStartingType()).isEqualTo(TradeType.SELL);
        assertThat(restored.getUnstableBars()).isEqualTo(2);
        assertThat(restored.toJson()).isEqualTo(expectedCanonical.toJson());
    }

    @Test
    public void versionTwoPayloadBuildsUsableStrategyFromAuthoredJson() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 6, 4).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "Close_Price_Thresholds",
                  "entryRule": {
                    "type": "OverIndicatorRule",
                    "args": [{ "type": "ClosePrice" }, 5]
                  },
                  "exitRule": {
                    "type": "UnderIndicatorRule",
                    "args": ["ClosePrice", "5"]
                  }
                }
                """;

        Strategy restored = Strategy.fromJson(series, v2Json);

        assertThat(restored.shouldEnter(1, new BaseTradingRecord())).isTrue();
        assertThat(restored.shouldExit(2, new BaseTradingRecord())).isTrue();
    }

    @Test
    public void versionTwoPayloadAcceptsRuleStringShorthand() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 4, 3, 5).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "String_Rules",
                  "entryRule": "CrossedUp(SMA(2),SMA(3))",
                  "exitRule": "StopLoss(1.5%)"
                }
                """;

        Strategy restored = Strategy.fromJson(series, v2Json);

        assertThat(restored.getName()).isEqualTo("String_Rules");
        assertThat(restored.toJson()).contains("\"type\":\"CrossedUpIndicatorRule\"");
        assertThat(restored.toJson()).contains("\"lossPercentage\":\"1.5\"");
    }

    @Test
    public void versionTwoRuleStringShorthandAcceptsNumbersOutsideDoubleRange() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DecimalNumFactory.getInstance(40))
                .withData(1, 2, 3)
                .build();
        String authored = "1e309";
        String shorthandJson = """
                {
                  "version": 2,
                  "name": "Huge_Number_Shorthand",
                  "entryRule": "Over(ClosePrice,%s)",
                  "exitRule": "StopLoss(%s%%)"
                }
                """.formatted(authored, authored);
        String objectJson = """
                {
                  "version": 2,
                  "name": "Huge_Number_Shorthand",
                  "entryRule": { "type": "OverIndicatorRule", "args": ["ClosePrice", "%s"] },
                  "exitRule": { "type": "StopLossRule", "args": ["%s%%"] }
                }
                """.formatted(authored, authored);

        Strategy shorthandRestored = Strategy.fromJson(series, shorthandJson);
        Strategy objectRestored = Strategy.fromJson(series, objectJson);
        String shorthandCanonicalJson = shorthandRestored.toJson();
        String objectCanonicalJson = objectRestored.toJson();

        assertThat(shorthandCanonicalJson).contains("\"value\":");
        assertThat(shorthandCanonicalJson).contains("\"lossPercentage\":");
        assertThat(shorthandCanonicalJson).doesNotContain("Infinity");
        assertThat(objectCanonicalJson).contains("\"value\":");
        assertThat(objectCanonicalJson).contains("\"lossPercentage\":");
        assertThat(objectCanonicalJson).doesNotContain("Infinity");
    }

    @Test
    public void versionTwoPayloadAcceptsTopLevelStrategyMacro() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 4, 3, 5).build();
        String v2Json = """
                {
                  "version": 2,
                  "strategy": "SMA(2,3)",
                  "name": "Macro_SMA",
                  "unstableBars": 1
                }
                """;

        Strategy restored = Strategy.fromJson(series, v2Json);

        assertThat(restored.getName()).isEqualTo("Macro_SMA");
        assertThat(restored.getUnstableBars()).isEqualTo(1);
        assertThat(restored.toJson()).contains("\"type\":\"CrossedUpIndicatorRule\"");
        assertThat(restored.toJson()).contains("\"type\":\"CrossedDownIndicatorRule\"");
    }

    @Test
    public void strategyExpressionRoundTripsBuiltInMacro() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 4, 3, 5).build();

        Strategy restored = Strategy.fromExpression(series, "SMA(2,3)");

        assertThat(restored.toExpression()).isEqualTo("SMA(2,3)");
        assertThat(restored.toJson()).contains("\"type\":\"CrossedUpIndicatorRule\"");
        assertThat(restored.toJson()).contains("\"type\":\"CrossedDownIndicatorRule\"");
    }

    @Test
    public void compactJsonUsesNamedRuleShorthandWithoutChangingCanonicalJson() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 4, 3, 5).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator fast = new SMAIndicator(close, 2);
        SMAIndicator slow = new SMAIndicator(close, 3);
        Strategy original = new BaseStrategy("Compact", new CrossedUpIndicatorRule(fast, slow),
                new StopLossRule(close, 1.5), 1);
        String canonicalJson = original.toJson();

        String compactJson = original.toCompactJson();
        Strategy restored = Strategy.fromJson(series, compactJson);

        assertThat(compactJson).contains("\"version\":2");
        assertThat(compactJson).contains("\"entryRule\":\"SmaCrossUp(2,3)\"");
        assertThat(compactJson).contains("\"exitRule\":\"StopLoss(1.5)\"");
        assertThat(original.toJson()).isEqualTo(canonicalJson);
        assertThat(restored.toJson()).isEqualTo(canonicalJson);
    }

    @Test
    public void compactJsonRoundTripsUnnamedRuleAuthoredStrategy() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 4, 3, 5).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator fast = new SMAIndicator(close, 2);
        SMAIndicator slow = new SMAIndicator(close, 3);
        Strategy original = new BaseStrategy(new CrossedUpIndicatorRule(fast, slow), new StopLossRule(close, 1.5), 1);

        String compactJson = original.toCompactJson();
        Strategy restored = Strategy.fromJson(series, compactJson);

        assertThat(compactJson).doesNotContain("\"name\"");
        assertThat(restored.getName()).isNull();
        assertThat(restored.toJson()).isEqualTo(original.toJson());
    }

    @Test
    public void compactJsonUsesStrategyMacroWhenAvailable() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 4, 3, 5).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator fast = new SMAIndicator(close, 2);
        SMAIndicator slow = new SMAIndicator(close, 3);
        Strategy original = new BaseStrategy("Macro_Crossover", new CrossedUpIndicatorRule(fast, slow),
                new CrossedDownIndicatorRule(fast, slow), 1);

        String compactJson = original.toCompactJson();
        Strategy restored = Strategy.fromJson(series, compactJson);

        assertThat(compactJson).contains("\"strategy\":\"SMA(2,3)\"");
        assertThat(compactJson).contains("\"name\":\"Macro_Crossover\"");
        assertThat(compactJson).contains("\"unstableBars\":1");
        assertThat(restored.toJson()).isEqualTo(original.toJson());
    }

    @Test
    public void compactJsonStrategyMacroPreservesExplicitBuyOverrideWhenMacroDefaultsShort() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 4, 3, 5).build();
        NamedAssetRegistry registry = NamedAssetRegistry.builder()
                .registerStrategy("ShortMacro", List.of(), args -> shortMacroDescriptor(),
                        (descriptor, ignoredRegistry) -> "BaseStrategy".equals(descriptor.getType())
                                ? Optional.of("ShortMacro")
                                : Optional.empty())
                .build();
        Strategy original = new BaseStrategy("Short Macro", new SerializableRule(true), new SerializableRule(false));

        String compactJson = original.toCompactJson(registry);
        Strategy restored = Strategy.fromJson(series, compactJson, registry);

        assertThat(compactJson).contains("\"strategy\":\"ShortMacro\"");
        assertThat(compactJson).contains("\"startingType\":\"BUY\"");
        assertThat(restored.getStartingType()).isEqualTo(TradeType.BUY);
        assertThat(restored.toJson()).isEqualTo(original.toJson());
    }

    @Test
    public void compactJsonStrategyMacroPreservesUnnamedStrategy() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 4, 3, 5).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator fast = new SMAIndicator(close, 2);
        SMAIndicator slow = new SMAIndicator(close, 3);
        Strategy original = new BaseStrategy(new CrossedUpIndicatorRule(fast, slow),
                new CrossedDownIndicatorRule(fast, slow), 1);

        String compactJson = original.toCompactJson();
        Strategy restored = Strategy.fromJson(series, compactJson);

        assertThat(compactJson).contains("\"strategy\":\"SMA(2,3)\"");
        assertThat(compactJson).contains("\"name\":null");
        assertThat(restored.getName()).isNull();
        assertThat(restored.toJson()).isEqualTo(original.toJson());
    }

    @Test
    public void versionTwoPayloadUnsupportedVersionThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 3,
                  "name": "Unsupported",
                  "entryRule": { "type": "CrossedUpIndicatorRule", "args": ["SMA(2)", "SMA(3)"] },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("Unsupported strategy JSON version: 3");
    }

    @Test
    public void versionTwoPayloadUnsupportedRuleThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "UnsupportedRule",
                  "entryRule": { "type": "XorRule", "args": ["SMA(2)", "SMA(3)"] },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("Unsupported v2 rule type: XorRule");
    }

    @Test
    public void fromJsonRejectsMalformedJsonSyntax() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String json = "{\"version\":2,\"entryRule\":";

        assertThrows(com.google.gson.JsonParseException.class, () -> Strategy.fromJson(series, json));
    }

    @Test
    public void versionTwoPayloadRejectsUnexpectedStrategyField() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "UnexpectedStrategyField",
                  "unstableBar": 1,
                  "entryRule": { "type": "OverIndicatorRule", "args": ["RSI(2)", 50] },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("strategy.unstableBar");
    }

    @Test
    public void versionTwoPayloadRejectsUnexpectedRuleField() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "UnexpectedRuleField",
                  "entryRule": { "type": "OverIndicatorRule", "args": ["RSI(2)", 50], "threshold": 50 },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("entryRule.threshold");
    }

    @Test
    public void versionTwoPayloadRejectsUnexpectedIndicatorField() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "UnexpectedIndicatorField",
                  "entryRule": {
                    "type": "OverIndicatorRule",
                    "args": [
                      { "type": "RSI", "args": [2], "period": 14 },
                      50
                    ]
                  },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("entryRule.args[0].period");
    }

    @Test
    public void versionTwoPayloadInvalidNestedTypeIncludesLocation() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "BadType",
                  "entryRule": { "type": 5, "args": ["SMA(2)", "SMA(3)"] },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("entryRule.type");
    }

    @Test
    public void versionTwoPayloadRejectsNonNumericCustomIndicatorAliasInNumericRule() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        NamedAssetRegistry registry = NamedAssetRegistry.builder()
                .withDefaults()
                .registerIndicator("Flag", List.of(), args -> {
                    args.requireCount(0);
                    return ComponentDescriptor.builder()
                            .withType(FixedBooleanIndicator.class.getSimpleName())
                            .withParameters(Map.of("values", List.of(true, true, true)))
                            .build();
                })
                .build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "BadCustomIndicator",
                  "entryRule": { "type": "OverIndicatorRule", "args": ["Flag", 50] },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json, registry));

        assertThat(exception).hasMessageContaining("Expected numeric indicator")
                .hasMessageContaining("entryRule.args[0]");
    }

    @Test
    public void versionTwoPayloadInvalidNumericArgumentIncludesLocation() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "BadNumber",
                  "entryRule": { "type": "OverIndicatorRule", "args": ["RSI(14)", "abc"] },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("entryRule.args[1]");
    }

    @Test
    public void versionTwoPayloadDecimalVersionThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2.5,
                  "name": "BadVersion",
                  "entryRule": { "type": "CrossedUpIndicatorRule", "args": ["SMA(2)", "SMA(3)"] },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("version").hasMessageContaining("2.5");
    }

    @Test
    public void versionTwoPayloadDecimalUnstableBarsThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "BadUnstable",
                  "unstableBars": 1.9,
                  "entryRule": { "type": "CrossedUpIndicatorRule", "args": ["SMA(2)", "SMA(3)"] },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("unstableBars").hasMessageContaining("1.9");
    }

    @Test
    public void versionTwoPayloadNegativeUnstableBarsThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "BadUnstable",
                  "unstableBars": -1,
                  "entryRule": { "type": "CrossedUpIndicatorRule", "args": ["SMA(2)", "SMA(3)"] },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("unstableBars").hasMessageContaining(">= 0");
    }

    @Test
    public void canonicalPayloadRejectsMalformedStrategyParameters() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();

        String malformedUnstableBars = canonicalStrategyJson("{\"unstableBars\":1.9}");
        IllegalArgumentException unstableBarsException = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, malformedUnstableBars));
        assertThat(unstableBarsException).hasMessageContaining("unstableBars").hasMessageContaining("1.9");

        String malformedStartingType = canonicalStrategyJson("{\"startingType\":\"HOLD\"}");
        IllegalArgumentException startingTypeException = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, malformedStartingType));
        assertThat(startingTypeException).hasMessageContaining("starting type").hasMessageContaining("HOLD");
    }

    @Test
    public void canonicalPayloadRejectsMissingUnstableBarsValue() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();

        String malformedUnstableBars = canonicalStrategyJson("{\"unstableBars\":null}");
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, malformedUnstableBars));

        assertThat(exception).hasMessageContaining("unstableBars");
    }

    @Test
    public void versionTwoPayloadRejectsNonJsonIntegerObjectValues() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();

        for (String barCount : List.of("+7", "07")) {
            String v2Json = """
                    {
                      "version": 2,
                      "name": "BadInteger",
                      "entryRule": {
                        "type": "OverIndicatorRule",
                        "args": [
                          { "type": "SMA", "args": ["%s"] },
                          50
                        ]
                      },
                      "exitRule": { "type": "StopLossRule", "args": ["1.5%%"] }
                    }
                    """.formatted(barCount);

            IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                    () -> Strategy.fromJson(series, v2Json));

            assertThat(exception).hasMessageContaining("entryRule.args[0].args[0]").hasMessageContaining(barCount);
        }
    }

    @Test
    public void versionTwoPayloadDecimalObjectIndicatorBarCountThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "BadBarCount",
                  "entryRule": {
                    "type": "OverIndicatorRule",
                    "args": [
                      { "type": "RSI", "args": [14.5] },
                      50
                    ]
                  },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("entryRule.args[0].args[0]").hasMessageContaining("14.5");
    }

    @Test
    public void versionTwoPayloadNonPositiveIndicatorBarCountThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String zeroBarCountJson = """
                {
                  "version": 2,
                  "name": "ZeroBarCount",
                  "entryRule": { "type": "OverIndicatorRule", "args": ["SMA(0)", 50] },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;
        String negativeBarCountJson = """
                {
                  "version": 2,
                  "name": "NegativeBarCount",
                  "entryRule": {
                    "type": "OverIndicatorRule",
                    "args": [
                      { "type": "RSI", "args": [-14] },
                      50
                    ]
                  },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException zeroException = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, zeroBarCountJson));
        IllegalArgumentException negativeException = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, negativeBarCountJson));

        assertThat(zeroException).hasMessageContaining("entryRule.args[0]").hasMessageContaining("> 0");
        assertThat(negativeException).hasMessageContaining("entryRule.args[0].args[0]").hasMessageContaining("> 0");
    }

    @Test
    public void versionTwoPayloadNonFiniteNumericArgumentsThrow() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();

        for (String numericValue : List.of("\"NaN\"", "\"Infinity\"")) {
            String v2Json = """
                    {
                      "version": 2,
                      "name": "BadNumber",
                      "entryRule": { "type": "OverIndicatorRule", "args": ["RSI(14)", %s] },
                      "exitRule": { "type": "StopLossRule", "args": ["1.5%%"] }
                    }
                    """.formatted(numericValue);

            IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                    () -> Strategy.fromJson(series, v2Json));

            assertThat(exception).hasMessageContaining("entryRule.args[1]");
        }
    }

    @Test
    public void versionTwoPayloadPreservesAuthoredNumericPrecision() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DecimalNumFactory.getInstance(40))
                .withData(1, 2, 3)
                .build();
        String threshold = "9007199254740993";
        String stopLoss = "1.5000000000000000001";
        String v2Json = """
                {
                  "version": 2,
                  "name": "PreciseNumbers",
                  "entryRule": { "type": "OverIndicatorRule", "args": ["ClosePrice", "%s"] },
                  "exitRule": { "type": "StopLossRule", "args": ["%s%%"] }
                }
                """.formatted(threshold, stopLoss);

        Strategy restored = Strategy.fromJson(series, v2Json);

        assertThat(restored.toJson()).contains("\"value\":\"" + threshold + "\"");
        assertThat(restored.toJson()).contains("\"lossPercentage\":\"" + stopLoss + "\"");
    }

    @Test
    public void versionTwoPayloadTreatsCustomZeroArgIndicatorAliasesAsIndicators() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        NamedAssetRegistry registry = NamedAssetRegistry.builder()
                .withDefaults()
                .registerIndicator("VWAP", List.of(), args -> {
                    args.requireCount(0);
                    return ComponentDescriptor.builder().withType("ClosePriceIndicator").build();
                })
                .build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "CustomAlias",
                  "entryRule": { "type": "OverIndicatorRule", "args": ["SMA(2)", "VWAP"] },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        Strategy restored = Strategy.fromJson(series, v2Json, registry);

        assertThat(restored.toJson()).contains("\"type\":\"OverIndicatorRule\"");
        assertThat(restored.toJson()).contains("\"type\":\"ClosePriceIndicator\"");
    }

    @Test
    public void versionTwoPayloadRejectsJavaSpecificNumericStrings() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();

        for (String numericValue : List.of("0x1.0p0", "1d")) {
            String v2Json = """
                    {
                      "version": 2,
                      "name": "BadNumber",
                      "entryRule": { "type": "OverIndicatorRule", "args": ["RSI(14)", "%s"] },
                      "exitRule": { "type": "StopLossRule", "args": ["1.5%%"] }
                    }
                    """.formatted(numericValue);

            IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                    () -> Strategy.fromJson(series, v2Json));

            assertThat(exception).hasMessageContaining("entryRule.args[1]").hasMessageContaining(numericValue);
        }
    }

    @Test
    public void versionTwoPayloadRejectsIgnoredClosePriceObjectArgs() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "IgnoredClosePriceArgs",
                  "entryRule": {
                    "type": "OverIndicatorRule",
                    "args": [
                      { "type": "ClosePrice", "args": [12] },
                      50
                    ]
                  },
                  "exitRule": { "type": "StopLossRule", "args": ["1.5%"] }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("entryRule.args[0].args");
    }

    @Test
    public void versionTwoPayloadRejectsIgnoredCompositeRuleArgs() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String v2Json = """
                {
                  "version": 2,
                  "name": "IgnoredCompositeArgs",
                  "entryRule": { "type": "OverIndicatorRule", "args": ["RSI(2)", 50] },
                  "exitRule": {
                    "type": "OrRule",
                    "args": ["ignored"],
                    "rules": [
                      { "type": "StopLossRule", "args": ["1.5%"] },
                      { "type": "StopGainRule", "args": ["2.5%"] }
                    ]
                  }
                }
                """;

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, v2Json));

        assertThat(exception).hasMessageContaining("exitRule.args");
    }

    @Test
    public void canonicalPayloadWithTopLevelVersionMetadataStillUsesDescriptorPath() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        String canonicalJson = "{\"version\":2,\"type\":\"BaseStrategy\",\"label\":\"Canonical\","
                + "\"parameters\":{\"unstableBars\":1},\"rules\":[{\"type\":\"" + SerializableRule.class.getName()
                + "\",\"label\":\"entry\",\"parameters\":{\"satisfied\":true}},{\"type\":\""
                + SerializableRule.class.getName() + "\",\"label\":\"exit\",\"parameters\":{\"satisfied\":false}}]}";

        Strategy restored = Strategy.fromJson(series, canonicalJson);

        assertThat(restored).isInstanceOf(BaseStrategy.class);
        assertThat(restored.getName()).isEqualTo("Canonical");
        assertThat(restored.getUnstableBars()).isEqualTo(1);
        TradingRecord record = new BaseTradingRecord();
        assertThat(restored.shouldEnter(3, record)).isTrue();
        assertThat(restored.shouldExit(3, record)).isFalse();
    }

    @Test
    public void versionTwoPayloadAcceptsCanonicalRuleDescriptorObjects() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 4, 3, 5).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        Strategy original = new BaseStrategy("CanonicalRuleFallback", new SerializableRule(true),
                new StopLossRule(close, 1.5), 1);

        String compactJson = original.toCompactJson();
        Strategy restored = Strategy.fromJson(series, compactJson);

        assertThat(compactJson).contains(SerializableRule.class.getName());
        assertThat(restored.toJson()).isEqualTo(original.toJson());
    }

    @Test
    public void roundTripCompositeStrategy() {
        BarSeries series = new MockBarSeriesBuilder().withData(10, 12, 11, 13, 15, 14).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator slowSma = new SMAIndicator(close, 3);
        SMAIndicator fastSma = new SMAIndicator(close, 2);
        RSIIndicator shortRsi = new RSIIndicator(close, 3);
        RSIIndicator longRsi = new RSIIndicator(close, 5);

        Rule entry = new AndRule(new OverIndicatorRule(fastSma, slowSma), new UnderIndicatorRule(shortRsi, longRsi));
        Rule exit = new OrRule(new CrossedDownIndicatorRule(fastSma, slowSma), new StopGainRule(close, 4));

        Strategy original = new BaseStrategy("Composite", entry, exit, 2);
        String json = original.toJson();
        Strategy restored = Strategy.fromJson(series, json);

        assertThat(restored.getName()).isEqualTo("Composite");
        assertThat(restored.getUnstableBars()).isEqualTo(2);

        TradingRecord originalRecord = new BaseTradingRecord();
        TradingRecord restoredRecord = new BaseTradingRecord();
        assertThat(restored.shouldEnter(3, restoredRecord)).isEqualTo(original.shouldEnter(3, originalRecord));
        assertThat(restored.shouldExit(4, restoredRecord)).isEqualTo(original.shouldExit(4, originalRecord));
    }

    @Test
    public void roundTripBooleanRuleStrategy() {
        BarSeries series = new MockBarSeriesBuilder().withData(6, 5, 7, 9, 8).build();
        ClosePriceIndicator close = new ClosePriceIndicator(series);
        SMAIndicator fast = new SMAIndicator(close, 2);
        SMAIndicator slow = new SMAIndicator(close, 3);
        CrossIndicator signal = new CrossIndicator(fast, slow);

        Rule entry = new BooleanIndicatorRule(signal);
        Rule exit = entry.negation();

        Strategy original = new BaseStrategy("Boolean", entry, exit, 0);
        Strategy restored = Strategy.fromJson(series, original.toJson());

        TradingRecord originalRecord = new BaseTradingRecord();
        TradingRecord restoredRecord = new BaseTradingRecord();
        assertThat(restored.shouldEnter(1, restoredRecord)).isEqualTo(original.shouldEnter(1, originalRecord));
        assertThat(restored.shouldExit(1, restoredRecord)).isEqualTo(original.shouldExit(1, originalRecord));
        assertThat(restored.shouldExit(3, restoredRecord)).isEqualTo(original.shouldExit(3, originalRecord));
    }

    @Test
    public void describeNamedStrategy() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ToggleNamedStrategy strategy = ToggleNamedStrategy.create(series, true, false, 4);

        ComponentDescriptor descriptor = StrategySerialization.describe(strategy);

        assertThat(descriptor.getType()).isEqualTo(NamedStrategy.SERIALIZED_TYPE);
        assertThat(descriptor.getLabel()).isEqualTo("ToggleNamedStrategy_true_false_u4");
        assertThat(descriptor.getParameters()).isEmpty();
        assertThat(descriptor.getComponents()).isEmpty();
    }

    @Test
    public void roundTripNamedStrategy() {
        BarSeries series = new MockBarSeriesBuilder().withData(11, 12, 13, 14).build();
        ToggleNamedStrategy original = ToggleNamedStrategy.create(series, true, false, 3);

        String json = original.toJson();
        Strategy restored = Strategy.fromJson(series, json);

        assertThat(restored).isInstanceOf(ToggleNamedStrategy.class);
        assertThat(restored.getUnstableBars()).isEqualTo(3);
        assertThat(restored.toString()).isEqualTo("ToggleNamedStrategy_true_false_u3");

        TradingRecord record = new BaseTradingRecord();
        assertThat(restored.getName()).isEqualTo(original.getName());

        TradingRecord originalRecord = new BaseTradingRecord();
        assertThat(restored.shouldEnter(2, record)).isEqualTo(original.shouldEnter(2, originalRecord));
        assertThat(restored.shouldExit(2, record)).isEqualTo(original.shouldExit(2, originalRecord));

        assertThat(restored.shouldEnter(3, record)).isEqualTo(original.shouldEnter(3, originalRecord));
        assertThat(restored.shouldExit(3, record)).isEqualTo(original.shouldExit(3, originalRecord));
    }

    @Test
    public void roundTripNamedStrategyFixture() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(3, 6, 9, 12, 15)
                .build();
        NamedStrategyFixture.resetConstructionCounters();

        NamedStrategyFixture original = NamedStrategyFixture.create(series, series.numFactory().numOf(Double.NaN), 4);

        String json = original.toJson();
        Strategy restored = Strategy.fromJson(series, json);

        assertThat(restored).isInstanceOf(NamedStrategyFixture.class);
        NamedStrategyFixture reconstructed = (NamedStrategyFixture) restored;

        assertThat(NamedStrategyFixture.typedConstructionCount()).isEqualTo(1);
        assertThat(NamedStrategyFixture.varargsConstructionCount()).isEqualTo(1);
        assertThat(reconstructed.isDelegated()).isTrue();
        assertThat(Double.isNaN(reconstructed.getThreshold().doubleValue())).isTrue();
        assertThat(reconstructed.toString()).isEqualTo(original.toString());
        assertThat(reconstructed.getUnstableBars()).isEqualTo(original.getUnstableBars());
        assertThat(reconstructed.toDescriptor().getLabel()).isEqualTo(original.toDescriptor().getLabel());
        assertThat(json).contains("NaN");
    }

    @Test
    public void roundTripMultiLevelNamedStrategy() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        MultiLevelToggleNamedStrategy.resetConstructionCounters();

        MultiLevelToggleNamedStrategy original = MultiLevelToggleNamedStrategy.create(series, true, false, 2);

        String json = original.toJson();
        Strategy restored = Strategy.fromJson(series, json);

        assertThat(restored).isInstanceOf(MultiLevelToggleNamedStrategy.class);
        assertThat(MultiLevelToggleNamedStrategy.typedConstructionCount()).isEqualTo(1);
        assertThat(MultiLevelToggleNamedStrategy.varargsConstructionCount()).isEqualTo(1);
        assertThat(restored.getName()).isEqualTo(original.getName());
        assertThat(restored.getUnstableBars()).isEqualTo(original.getUnstableBars());
        assertThat(restored.toString()).isEqualTo(original.toString());
    }

    @Test
    public void namedStrategyMissingRegistrationThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(NamedStrategy.SERIALIZED_TYPE)
                .withLabel("UnregisteredStrategy_param")
                .build();

        assertThatThrownBy(() -> StrategySerialization.fromDescriptor(series, descriptor))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown named strategy");
    }

    @Test
    public void namedStrategyInvalidLabelThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(NamedStrategy.SERIALIZED_TYPE)
                .withLabel("_missingType")
                .build();

        assertThatThrownBy(() -> StrategySerialization.fromDescriptor(series, descriptor))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing strategy identifier")
                .hasMessageContaining("_missingType");
    }

    @Test
    public void namedStrategyMissingLabelThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder().withType(NamedStrategy.SERIALIZED_TYPE).build();

        assertThatThrownBy(() -> StrategySerialization.fromDescriptor(series, descriptor))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing label")
                .hasMessageContaining("type=");
    }

    @Test
    public void namedStrategyBlankLabelThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(NamedStrategy.SERIALIZED_TYPE)
                .withLabel("   ")
                .build();

        assertThatThrownBy(() -> StrategySerialization.fromDescriptor(series, descriptor))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing label");
    }

    @Test
    public void namedStrategyMalformedVarargWrongCountThrows() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(1, 2, 3)
                .build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(NamedStrategy.SERIALIZED_TYPE)
                .withLabel("NamedStrategyFixture_1.0")
                .build();

        assertThatThrownBy(() -> StrategySerialization.fromDescriptor(series, descriptor))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reconstruction failed")
                .hasMessageContaining("label='NamedStrategyFixture_1.0'")
                .hasMessageContaining("params=")
                .hasMessageContaining("NamedStrategyFixture expects");
    }

    @Test
    public void namedStrategyMalformedVarargInvalidNumberThrows() {
        BarSeries series = new MockBarSeriesBuilder().withNumFactory(DoubleNumFactory.getInstance())
                .withData(1, 2, 3)
                .build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(NamedStrategy.SERIALIZED_TYPE)
                .withLabel("NamedStrategyFixture_1.0_xyz")
                .build();

        assertThatThrownBy(() -> StrategySerialization.fromDescriptor(series, descriptor))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reconstruction failed")
                .hasMessageContaining("label='NamedStrategyFixture_1.0_xyz'")
                .hasMessageContaining("1.0")
                .hasMessageContaining("xyz");
    }

    @Test
    public void namedStrategyLabelLeadingUnderscoreThrows() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(NamedStrategy.SERIALIZED_TYPE)
                .withLabel("_paramOnly")
                .build();

        assertThatThrownBy(() -> StrategySerialization.fromDescriptor(series, descriptor))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing strategy identifier")
                .hasMessageContaining("leading underscore")
                .hasMessageContaining("_paramOnly");
    }

    @Test
    public void namedStrategyLegacyTypeDescriptorStillWorks() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        ToggleNamedStrategy.create(series, true, false, 2); // ensure registration

        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(ToggleNamedStrategy.class.getName())
                .withLabel("ToggleNamedStrategy_true_false_u2")
                .build();

        Strategy restored = StrategySerialization.fromDescriptor(series, descriptor);

        assertThat(restored).isInstanceOf(ToggleNamedStrategy.class);
        assertThat(restored.getName()).isEqualTo("ToggleNamedStrategy_true_false_u2");
    }

    @Test
    public void initializeRegistryScansAdditionalPackages() {
        BarSeries series = new MockBarSeriesBuilder().withData(2, 4, 6).build();
        NamedStrategy.initializeRegistry("org.ta4j.core.serialization");

        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(NamedStrategy.SERIALIZED_TYPE)
                .withLabel("AutoScanNamedStrategy_true_u0")
                .build();

        Strategy restored = StrategySerialization.fromDescriptor(series, descriptor);

        assertThat(restored).isInstanceOf(AutoScanNamedStrategy.class);
        assertThat(restored.getName()).isEqualTo("AutoScanNamedStrategy_true_u0");
    }

    @Test
    public void fromDescriptorFailsLoudForUnresolvableStrategyType() {
        // Strategies outside org.ta4j.core carry fully qualified names, but a type
        // that cannot be resolved on the classpath must fail loudly instead of
        // silently falling back to BaseStrategy.
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();

        // Create a descriptor with a fully qualified name outside org.ta4j.core
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("com.example.CustomStrategy")
                .withLabel("TestStrategy")
                .withParameters(Map.of("unstableBars", 1))
                .addComponent(ComponentDescriptor.builder()
                        .withType(SerializableRule.class.getName())
                        .withLabel("entry")
                        .withParameters(Map.of("satisfied", true))
                        .build())
                .addComponent(ComponentDescriptor.builder()
                        .withType(SerializableRule.class.getName())
                        .withLabel("exit")
                        .withParameters(Map.of("satisfied", false))
                        .build())
                .build();

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> StrategySerialization.fromDescriptor(series, descriptor));
        assertThat(exception.getMessage()).contains("Unknown strategy type: com.example.CustomStrategy");
    }

    @Test
    public void fromDescriptorRejectsNonStrategyTypeLikeMissingTypeWithoutInitializingIt() {
        // A resolvable class that does not implement Strategy must fail loudly, must
        // not run its static initializer, and must be indistinguishable from a
        // missing class so descriptor input cannot probe the classpath.
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        String probeType = StaticInitializerProbe.class.getName();

        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(probeType)
                .withLabel("TestStrategy")
                .withParameters(Map.of("unstableBars", 1))
                .addComponent(ComponentDescriptor.builder()
                        .withType(SerializableRule.class.getName())
                        .withLabel("entry")
                        .withParameters(Map.of("satisfied", true))
                        .build())
                .addComponent(ComponentDescriptor.builder()
                        .withType(SerializableRule.class.getName())
                        .withLabel("exit")
                        .withParameters(Map.of("satisfied", false))
                        .build())
                .build();

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> StrategySerialization.fromDescriptor(series, descriptor));
        assertThat(exception).hasMessage("Unknown strategy type: " + probeType).hasNoCause();
        assertThat(STATIC_INITIALIZER_PROBE_RUNS).hasValue(0);
    }

    @Test
    public void fromDescriptorRejectsNonRuleEntryTypeLikeMissingTypeWithoutInitializingIt() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        String probeType = StaticInitializerProbe.class.getName();

        IllegalArgumentException nonRule = assertThrows(IllegalArgumentException.class,
                () -> StrategySerialization.fromDescriptor(series, strategyWithEntryRuleType(probeType)));
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> StrategySerialization.fromDescriptor(series, strategyWithEntryRuleType("com.example.Missing")));

        assertThat(nonRule).hasMessage("Unknown rule type: " + probeType).hasNoCause();
        assertThat(missing).hasMessage("Unknown rule type: com.example.Missing").hasNoCause();
        assertThat(STATIC_INITIALIZER_PROBE_RUNS).hasValue(0);
    }

    private static ComponentDescriptor strategyWithEntryRuleType(String entryRuleType) {
        return ComponentDescriptor.builder()
                .withType(BaseStrategy.class.getName())
                .withLabel("TestStrategy")
                .withParameters(Map.of("unstableBars", 1))
                .addComponent(ComponentDescriptor.builder().withType(entryRuleType).withLabel("entry").build())
                .addComponent(ComponentDescriptor.builder()
                        .withType(SerializableRule.class.getName())
                        .withLabel("exit")
                        .withParameters(Map.of("satisfied", false))
                        .build())
                .build();
    }

    @Test
    public void customStrategyInTestPackageRoundTrips() {
        // Test that a custom strategy in the test package (org.ta4j.core.serialization)
        // can be round-tripped correctly
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        Rule entry = new SerializableRule(true);
        Rule exit = new SerializableRule(false);
        CustomTestStrategy original = new CustomTestStrategy("RoundTrip", entry, exit, 2);

        String json = original.toJson();
        Strategy restored = StrategySerialization.fromJson(series, json);

        // Should restore as the same type, not BaseStrategy
        assertThat(restored).isInstanceOf(CustomTestStrategy.class);
        assertThat(restored.getName()).isEqualTo(original.getName());
        assertThat(restored.getUnstableBars()).isEqualTo(original.getUnstableBars());

        TradingRecord record = new BaseTradingRecord();
        assertThat(restored.shouldEnter(3, record)).isTrue();
        assertThat(restored.shouldExit(3, record)).isFalse();
    }

    @Test
    public void strategyFromLegacyChildrenPayloadRoundTrips() {
        // Regression: BaseStrategy JSON using legacy "children" instead of "rules"
        // must parse and reconstruct correctly (ComponentSerialization routing)
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        String legacyJson = "{\"type\":\"BaseStrategy\",\"label\":\"Legacy\",\"parameters\":{\"unstableBars\":2},"
                + "\"children\":[{\"type\":\"" + SerializableRule.class.getName()
                + "\",\"label\":\"entry\",\"parameters\":{\"satisfied\":true}}," + "{\"type\":\""
                + SerializableRule.class.getName() + "\",\"label\":\"exit\",\"parameters\":{\"satisfied\":false}}]}";

        Strategy restored = StrategySerialization.fromJson(series, legacyJson);

        assertThat(restored).isInstanceOf(BaseStrategy.class);
        assertThat(restored.getName()).isEqualTo("Legacy");
        assertThat(restored.getUnstableBars()).isEqualTo(2);
        TradingRecord record = new BaseTradingRecord();
        assertThat(restored.shouldEnter(3, record)).isTrue();
        assertThat(restored.shouldExit(3, record)).isFalse();
    }

    @Test
    public void fromJsonRejectsUnknownStrategyType() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        String json = "{\"type\":\"NoSuchStrategy\",\"parameters\":{\"unstableBars\":0},\"rules\":[]}";

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> Strategy.fromJson(series, json));
        assertThat(exception.getMessage()).contains("Unknown strategy type: NoSuchStrategy");
    }

    @Test
    public void fromJsonFailsLoudWhenStrategyTypeHasNoSuitableConstructor() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        Strategy strategy = new NoSuitableConstructorStrategy(
                List.of(new SerializableRule(true), new SerializableRule(false)));

        String json = strategy.toJson();
        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> Strategy.fromJson(series, json));
        assertThat(exception.getMessage()).contains("No suitable constructor found for strategy type");
    }

    private static final AtomicInteger STATIC_INITIALIZER_PROBE_RUNS = new AtomicInteger();

    /**
     * Neither a strategy nor a rule; descriptor resolution must never initialize
     * it. The type name deliberately omits "Rule" so rule descriptors reach the
     * strategy-side rule resolver.
     */
    @Test
    public void untrustedJsonRejectsCustomTypesThatTrustedJsonRestores() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        Strategy original = new BaseStrategy("Custom", new ta4jtest.external.ExternalRules.TrustedRule(),
                new ta4jtest.external.ExternalRules.TrustedRule());
        String json = original.toJson();

        assertThrows(IllegalArgumentException.class, () -> StrategySerialization.fromJson(series, json));
        Strategy restored = StrategySerialization.fromTrustedJson(series, json);
        assertThat(restored.toJson()).isEqualTo(json);
    }

    @Test
    public void registeredNestedNamedRuleRoundTripsThroughCanonicalJson() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4).build();
        Class<RuleHolder.RegisteredRule> type = RuleHolder.RegisteredRule.class;
        Strategy original = new BaseStrategy("Registered", RuleHolder.RegisteredRule.create(),
                RuleHolder.RegisteredRule.create());
        String json = original.toJson();

        NamedRule.registerImplementation(type);
        try {
            Strategy restored = StrategySerialization.fromJson(series, json);
            assertThat(restored.getEntryRule()).isExactlyInstanceOf(type);
            assertThat(restored.getExitRule()).isExactlyInstanceOf(type);
            assertThat(restored.toJson()).isEqualTo(json);
        } finally {
            NamedRule.unregisterImplementation(type);
        }

        assertThrows(IllegalArgumentException.class, () -> StrategySerialization.fromJson(series, json));
    }

    @Test
    public void deeplyNestedVersionTwoRulesFailWithoutStackOverflow() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String leaf = "{\"type\":\"StopLoss\",\"args\":[1]}";
        String rule = leaf;
        for (int depth = 0; depth < 5_000; depth++) {
            rule = "{\"type\":\"And\",\"rules\":[" + rule + "," + leaf + "]}";
        }
        String json = "{\"version\":2,\"entryRule\":" + rule + ",\"exitRule\":" + leaf + "}";

        assertThrows(RuntimeException.class, () -> StrategySerialization.fromJson(series, json));
    }

    @Test
    public void escapedVersionKeyStillSelectsVersionTwoValidation() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        String json = "{\"\\u0076ersion\":2,\"type\":\"Unsupported\",\"entryRule\":\"StopLoss(1)\","
                + "\"exitRule\":\"StopGain(1)\"}";

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> StrategySerialization.fromJson(series, json));
        assertThat(failure).hasMessageContaining("Unsupported v2 strategy type");
    }

    private static final class StaticInitializerProbe {

        static {
            STATIC_INITIALIZER_PROBE_RUNS.incrementAndGet();
        }

        private StaticInitializerProbe() {
        }
    }

    private static final class NoSuitableConstructorStrategy extends BaseStrategy {

        private NoSuitableConstructorStrategy(List<Rule> rules) {
            super(rules.get(0), rules.get(1), 0);
        }
    }

    public static final class SerializableRule extends org.ta4j.core.rules.AbstractRule {

        private final boolean satisfied;

        public SerializableRule(boolean satisfied) {
            this.satisfied = satisfied;
        }

        @Override
        protected String createDefaultName() {
            ComponentDescriptor descriptor = ComponentDescriptor.builder()
                    .withType(getClass().getSimpleName())
                    .withParameters(Map.of("satisfied", satisfied))
                    .build();
            return ComponentSerialization.toJson(descriptor);
        }

        @Override
        public boolean isSatisfied(int index, TradingRecord tradingRecord) {
            return satisfied;
        }
    }

    private static final class MultiLevelToggleNamedStrategy extends NamedStrategy {

        private static final AtomicInteger TYPED_CONSTRUCTIONS = new AtomicInteger();
        private static final AtomicInteger VARARGS_CONSTRUCTIONS = new AtomicInteger();

        static {
            registerImplementation(MultiLevelToggleNamedStrategy.class);
        }

        private MultiLevelToggleNamedStrategy(BarSeries series, boolean entrySatisfied, boolean exitSatisfied,
                int unstableBars, boolean delegated) {
            super(buildLabel(entrySatisfied, exitSatisfied, unstableBars), new SerializableRule(entrySatisfied),
                    new SerializableRule(exitSatisfied), unstableBars);
            if (delegated) {
                VARARGS_CONSTRUCTIONS.incrementAndGet();
            } else {
                TYPED_CONSTRUCTIONS.incrementAndGet();
            }
        }

        private MultiLevelToggleNamedStrategy(BarSeries series, boolean entrySatisfied, boolean exitSatisfied,
                int unstableBars) {
            this(series, entrySatisfied, exitSatisfied, unstableBars, false);
        }

        public MultiLevelToggleNamedStrategy(BarSeries series, String... parameters) {
            this(series, parseBoolean(parameters, 0), parseBoolean(parameters, 1), parseUnstable(parameters), true);
        }

        static MultiLevelToggleNamedStrategy create(BarSeries series, boolean entrySatisfied, boolean exitSatisfied,
                int unstableBars) {
            return new MultiLevelToggleNamedStrategy(series, entrySatisfied, exitSatisfied, unstableBars);
        }

        static void resetConstructionCounters() {
            TYPED_CONSTRUCTIONS.set(0);
            VARARGS_CONSTRUCTIONS.set(0);
        }

        static int typedConstructionCount() {
            return TYPED_CONSTRUCTIONS.get();
        }

        static int varargsConstructionCount() {
            return VARARGS_CONSTRUCTIONS.get();
        }

        private static boolean parseBoolean(String[] parameters, int index) {
            validateLength(parameters, 3, "MultiLevelToggleNamedStrategy");
            return Boolean.parseBoolean(parameters[index]);
        }

        private static int parseUnstable(String[] parameters) {
            validateLength(parameters, 3, "MultiLevelToggleNamedStrategy");
            return parseUnstableToken(parameters[2]);
        }

        private static String buildLabel(boolean entrySatisfied, boolean exitSatisfied, int unstableBars) {
            return NamedStrategy.buildLabel(MultiLevelToggleNamedStrategy.class, Boolean.toString(entrySatisfied),
                    Boolean.toString(exitSatisfied), "u" + unstableBars);
        }
    }

    private static final class ToggleNamedStrategy extends NamedStrategy {

        static {
            registerImplementation(ToggleNamedStrategy.class);
        }

        protected ToggleNamedStrategy(BarSeries series, boolean entrySatisfied, boolean exitSatisfied,
                int unstableBars) {
            super(buildLabel(entrySatisfied, exitSatisfied, unstableBars), new SerializableRule(entrySatisfied),
                    new SerializableRule(exitSatisfied), unstableBars);
        }

        public ToggleNamedStrategy(BarSeries series, String... parameters) {
            this(series, parseBoolean(parameters, 0), parseBoolean(parameters, 1), parseUnstable(parameters));
        }

        static ToggleNamedStrategy create(BarSeries series, boolean entrySatisfied, boolean exitSatisfied,
                int unstableBars) {
            return new ToggleNamedStrategy(series, entrySatisfied, exitSatisfied, unstableBars);
        }

        private static boolean parseBoolean(String[] parameters, int index) {
            validateLength(parameters, 3, "ToggleNamedStrategy");
            return Boolean.parseBoolean(parameters[index]);
        }

        private static int parseUnstable(String[] parameters) {
            validateLength(parameters, 3, "ToggleNamedStrategy");
            return parseUnstableToken(parameters[2]);
        }

        private static String buildLabel(boolean entrySatisfied, boolean exitSatisfied, int unstableBars) {
            return NamedStrategy.buildLabel(ToggleNamedStrategy.class, Boolean.toString(entrySatisfied),
                    Boolean.toString(exitSatisfied), "u" + unstableBars);
        }
    }

    public static final class CustomTestStrategy extends BaseStrategy {

        public CustomTestStrategy(String name, Rule entryRule, Rule exitRule, int unstableBars) {
            super(name, entryRule, exitRule, unstableBars);
        }
    }

    private static final class AutoScanNamedStrategy extends NamedStrategy {

        private AutoScanNamedStrategy(BarSeries series, boolean entrySatisfied, int unstableBars) {
            super(NamedStrategy.buildLabel(AutoScanNamedStrategy.class, Boolean.toString(entrySatisfied),
                    "u" + unstableBars), new SerializableRule(entrySatisfied), new SerializableRule(!entrySatisfied),
                    unstableBars);
        }

        public AutoScanNamedStrategy(BarSeries series, String... parameters) {
            this(series, parseEntryArgument(parameters), parseUnstableArgument(parameters));
        }

        private static boolean parseEntryArgument(String[] parameters) {
            if (parameters == null || parameters.length < 2) {
                throw new IllegalArgumentException("AutoScanNamedStrategy expects [entry, unstable]");
            }
            return Boolean.parseBoolean(parameters[0]);
        }

        private static int parseUnstableArgument(String[] parameters) {
            if (parameters == null || parameters.length < 2) {
                throw new IllegalArgumentException("AutoScanNamedStrategy expects [entry, unstable]");
            }
            return parseUnstableToken(parameters[1]);
        }
    }

    private static void validateLength(String[] parameters, int expected, String name) {
        if (parameters == null || parameters.length < expected) {
            throw new IllegalArgumentException(name + " expects " + expected + " parameters");
        }
    }

    private static int parseUnstableToken(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("Unstable token cannot be blank");
        }
        if (token.startsWith("u")) {
            token = token.substring(1);
        }
        return Integer.parseInt(token);
    }

    private static String canonicalStrategyJson(String parameters) {
        String ruleType = SerializableRule.class.getName();
        return "{\"type\":\"BaseStrategy\",\"label\":\"MalformedCanonical\"," + "\"parameters\":" + parameters
                + ",\"rules\":[" + "{\"type\":\"" + ruleType
                + "\",\"label\":\"entry\",\"parameters\":{\"satisfied\":true}}," + "{\"type\":\"" + ruleType
                + "\",\"label\":\"exit\",\"parameters\":{\"satisfied\":false}}]}";
    }

    private static ComponentDescriptor shortMacroDescriptor() {
        return ComponentDescriptor.builder()
                .withType("BaseStrategy")
                .withLabel("Short Macro")
                .withParameters(Map.of("unstableBars", 0, "startingType", "SELL"))
                .addComponent(ComponentDescriptor.builder()
                        .withType(SerializableRule.class.getName())
                        .withLabel("entry")
                        .withParameters(Map.of("satisfied", true))
                        .build())
                .addComponent(ComponentDescriptor.builder()
                        .withType(SerializableRule.class.getName())
                        .withLabel("exit")
                        .withParameters(Map.of("satisfied", false))
                        .build())
                .build();
    }

    @Test
    public void pluginStrategyRoundTripsThroughStrategySerialization() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        NamedStrategy.registerProviders(MockPlugins.FIRST_OWNER, MockPlugins.firstVersion());

        Strategy strategy = NamedStrategy.fromLabel(series, "PluginStrategy_7");
        Strategy restored = StrategySerialization.fromJson(series, StrategySerialization.toJson(strategy));

        assertThat(restored.getClass()).isSameAs(MockPlugins.firstVersion().loadClass(MockPlugins.STRATEGY));
        assertThat(restored.getName()).isEqualTo("PluginStrategy_7");
    }

    @Test
    public void untrustedDescriptorsNeedAPublicConstructorForUnregisteredResolvedStrategies() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
        String json = """
                {"type":"acme.plugin.HiddenStrategy","label":"HiddenStrategy_1","parameters":{"unstableBars":0}}
                """;

        assertThrows(RuntimeException.class, () -> StrategySerialization.fromJson(series, json));
        assertThat(StrategySerialization.fromTrustedJson(series, json).getName()).isEqualTo("HiddenStrategy_1");
    }

    @Test
    public void untrustedStrategyChildrenSkipNonPublicDescriptorConstructorsOfResolvedRules() {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
        String json = """
                {"type":"BaseStrategy","label":"Plugin","parameters":{"unstableBars":0},"rules":[{"type":"acme.plugin.Condition","label":"entry"},{"type":"acme.plugin.Condition","label":"exit"}]}
                """;

        assertThrows(RuntimeException.class, () -> StrategySerialization.fromJson(series, json));
        assertThat(StrategySerialization.fromTrustedJson(series, json).getName()).isEqualTo("Plugin");
    }

    @Test
    public void resolvedRulesWhoseNameLacksRuleRoundTripInStrategies() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
        Class<?> gateType = MockPlugins.firstVersion().loadClass(MockPlugins.PACKAGE + ".Gate");
        Rule gate = (Rule) gateType.getConstructor(Indicator.class, Indicator.class)
                .newInstance(MockPlugins.newPluginIndicator(MockPlugins.firstVersion(), series),
                        new ClosePriceIndicator(series));
        Strategy strategy = new BaseStrategy("Gated", gate, new SerializableRule(false));

        Strategy restored = StrategySerialization.fromJson(series, StrategySerialization.toJson(strategy));

        assertThat(gate.isSatisfied(3)).isTrue();
        assertThat(restored.getEntryRule().getClass()).isSameAs(gateType);
        assertThat(restored.getEntryRule().isSatisfied(3)).isTrue();
    }

    private static final String THRESHOLD_SOURCE = """
            package acme.threshold;

            import org.ta4j.core.BarSeries;
            import org.ta4j.core.TradingRecord;
            import org.ta4j.core.num.Num;
            import org.ta4j.core.rules.named.NamedRule;

            public class Threshold extends NamedRule {
                private final Num amount;

                public Threshold(Num amount) {
                    super(Threshold.class, amount.toString());
                    this.amount = amount;
                }

                public Threshold(BarSeries series, String... parameters) {
                    this(series.numFactory().numOf(parameters[0]));
                }

                @Override
                public boolean isSatisfied(int index, TradingRecord tradingRecord) {
                    return amount.isPositive();
                }
            }
            """;

    @Test
    public void resolverBackedNamedRulesKeepTypedConstructorInference() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        try (URLClassLoader loader = MockPlugins.compile(MockPlugins.newRoot("threshold"),
                Map.of("acme.threshold.Threshold", THRESHOLD_SOURCE), "", MockPlugins.class.getClassLoader(), "")) {
            @SuppressWarnings("unchecked")
            Class<? extends NamedRule> threshold = (Class<? extends NamedRule>) loader
                    .loadClass("acme.threshold.Threshold");
            NamedRule.registerImplementation(MockPlugins.FIRST_OWNER, threshold);
            TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(loader));
            Rule entry = threshold.getConstructor(Num.class).newInstance(series.numFactory().numOf(2));
            Strategy strategy = new BaseStrategy("threshold", entry, entry);

            Strategy restored = StrategySerialization.fromJson(series, StrategySerialization.toJson(strategy));

            assertThat(restored.getEntryRule().getClass()).isSameAs(threshold);
            assertThat(restored.getEntryRule().isSatisfied(2)).isTrue();
        }
    }

    @Test
    public void newerResolverForAnotherVersionKeepsTypedConstructorInference() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        try (URLClassLoader first = MockPlugins.compile(MockPlugins.newRoot("threshold-v1"),
                Map.of("acme.threshold.Threshold", THRESHOLD_SOURCE), "", MockPlugins.class.getClassLoader(), "");
                URLClassLoader second = MockPlugins.compile(MockPlugins.newRoot("threshold-v2"),
                        Map.of("acme.threshold.Threshold", THRESHOLD_SOURCE), "", MockPlugins.class.getClassLoader(),
                        "")) {
            Class<? extends NamedRule> threshold = first.loadClass("acme.threshold.Threshold")
                    .asSubclass(NamedRule.class);
            NamedRule.registerImplementation(MockPlugins.FIRST_OWNER, threshold);
            TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(first));
            TypeResolver.register(MockPlugins.SECOND_OWNER, TypeResolver.definedBy(second));
            Rule entry = threshold.getConstructor(Num.class).newInstance(series.numFactory().numOf(2));

            Strategy restored = StrategySerialization.fromJson(series,
                    StrategySerialization.toJson(new BaseStrategy("threshold", entry, entry)));

            assertThat(restored.getEntryRule().getClass()).isSameAs(threshold);
            assertThat(restored.getEntryRule().isSatisfied(2)).isTrue();
        }
    }

    @Test
    public void failingResolverDoesNotBlockARegisteredNamedRule() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        try (URLClassLoader loader = MockPlugins.compile(MockPlugins.newRoot("threshold-failing-resolver"),
                Map.of("acme.threshold.Threshold", THRESHOLD_SOURCE), "", MockPlugins.class.getClassLoader(), "")) {
            Class<? extends NamedRule> threshold = loader.loadClass("acme.threshold.Threshold")
                    .asSubclass(NamedRule.class);
            NamedRule.registerImplementation(MockPlugins.FIRST_OWNER, threshold);
            Rule entry = threshold.getConstructor(Num.class).newInstance(series.numFactory().numOf(2));
            String json = StrategySerialization.toJson(new BaseStrategy("threshold", entry, entry));
            TypeResolver.register(MockPlugins.FIRST_OWNER, name -> {
                throw new NoClassDefFoundError(name);
            });

            Strategy restored = StrategySerialization.fromJson(series, json);

            assertThat(restored.getEntryRule().getClass()).isSameAs(threshold);
            assertThat(restored.getEntryRule().isSatisfied(2)).isTrue();
        }
    }

    @Test
    public void registeredNamedRuleKeepsItsLabelWhenAResolverDefinesAnIndicatorOfTheSameName() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();
        try (URLClassLoader indicatorLoader = MockPlugins.compile(MockPlugins.newRoot("toggle-indicator"),
                Map.of(MockPlugins.PACKAGE + ".Toggle", """
                        package %s;

                        import org.ta4j.core.BarSeries;
                        import org.ta4j.core.indicators.CachedIndicator;
                        import org.ta4j.core.num.Num;

                        public class Toggle extends CachedIndicator<Num> {
                            public Toggle(BarSeries series) {
                                super(series);
                            }

                            @Override
                            protected Num calculate(int index) {
                                return getBarSeries().numFactory().one();
                            }

                            @Override
                            public int getCountOfUnstableBars() {
                                return 0;
                            }
                        }
                        """.formatted(MockPlugins.PACKAGE)), "", MockPlugins.class.getClassLoader(), "")) {
            Class<? extends NamedRule> toggle = MockPlugins.firstVersion()
                    .loadClass(MockPlugins.PACKAGE + ".Toggle")
                    .asSubclass(NamedRule.class);
            NamedRule.registerImplementation(MockPlugins.FIRST_OWNER, toggle);
            TypeResolver.register(MockPlugins.SECOND_OWNER, TypeResolver.definedBy(indicatorLoader));
            Rule entry = toggle.getConstructor().newInstance();

            Strategy restored = StrategySerialization.fromJson(series,
                    StrategySerialization.toJson(new BaseStrategy("toggle", entry, entry)));

            assertThat(restored.getEntryRule().getClass()).isSameAs(toggle);
        }
    }

    @Test
    public void resolverForARegisteredCompositeKeepsItsChildrensFactories() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        try (URLClassLoader loader = MockPlugins.compile(MockPlugins.newRoot("composite"),
                Map.of("acme.composite.Pair", """
                        package acme.composite;

                        import org.ta4j.core.BarSeries;
                        import org.ta4j.core.Rule;
                        import org.ta4j.core.TradingRecord;
                        import org.ta4j.core.rules.named.NamedRule;

                        public class Pair extends NamedRule {
                            private final Rule first;
                            private final Rule second;

                            public Pair(Rule first, Rule second) {
                                super(Pair.class);
                                this.first = first;
                                this.second = second;
                            }

                            public Pair(Rule first, NamedRule second, Rule third) {
                                this(first, second);
                            }

                            public Pair(NamedRule first, Rule second, Rule third) {
                                this(first, second);
                            }

                            @Override
                            public boolean isSatisfied(int index, TradingRecord tradingRecord) {
                                return first.isSatisfied(index) && second.isSatisfied(index);
                            }
                        }
                        """, "acme.composite.Both", """
                        package acme.composite;

                        import org.ta4j.core.Rule;
                        import org.ta4j.core.TradingRecord;
                        import org.ta4j.core.rules.AbstractRule;

                        public class Both extends AbstractRule {
                            private final Rule first;
                            private final Rule second;

                            public Both(Rule first, Rule second) {
                                this.first = first;
                                this.second = second;
                            }

                            @Override
                            public boolean isSatisfied(int index, TradingRecord tradingRecord) {
                                return first.isSatisfied(index) && second.isSatisfied(index);
                            }
                        }
                        """, "acme.composite.Leaf", """
                        package acme.composite;

                        import org.ta4j.core.BarSeries;
                        import org.ta4j.core.TradingRecord;
                        import org.ta4j.core.rules.named.NamedRule;
                        import org.ta4j.core.serialization.ComponentDescriptor;

                        public class Leaf extends NamedRule {
                            private Leaf(Thread unmatched) {
                                super(Leaf.class);
                            }

                            public static Leaf fromDescriptor(BarSeries series, ComponentDescriptor descriptor) {
                                return new Leaf(null);
                            }

                            @Override
                            public boolean isSatisfied(int index, TradingRecord tradingRecord) {
                                return true;
                            }
                        }
                        """), "", MockPlugins.class.getClassLoader(), "")) {
            for (String name : List.of("Pair", "Leaf")) {
                NamedRule.registerImplementation(MockPlugins.FIRST_OWNER,
                        loader.loadClass("acme.composite." + name).asSubclass(NamedRule.class));
            }
            String json = """
                    {"type":"BaseStrategy","label":"Pairs","parameters":{"unstableBars":0},"rules":[{"type":"acme.composite.Pair","label":"entry","components":[{"type":"acme.composite.Leaf"},{"type":"acme.composite.Leaf"}]},{"type":"acme.composite.Leaf","label":"exit"}]}
                    """;
            Rule before = StrategySerialization.fromJson(series, json).getEntryRule();
            TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(loader));

            Rule after = StrategySerialization.fromJson(series, json).getEntryRule();

            assertThat(after.getClass()).isSameAs(before.getClass());
            assertThat(after.isSatisfied(2)).isTrue();
            String withParameter = json.replace("\"components\"", "\"parameters\":{\"level\":3},\"components\"");
            assertThrows(RuntimeException.class, () -> StrategySerialization.fromJson(series, withParameter));
            String withMetadata = json.replace("\"components\"",
                    "\"parameters\":{\"__customName\":\"Entry pair\"},\"components\"");
            assertThat(StrategySerialization.fromJson(series, withMetadata).getEntryRule().getClass())
                    .isSameAs(before.getClass());
            Rule named = StrategySerialization
                    .fromJson(series, withMetadata.replace("composite.Pair", "composite.Both"))
                    .getEntryRule();
            assertThat(named.getName()).isEqualTo("Entry pair");
            String ambiguous = json.replace("\"components\":[", "\"components\":[{\"type\":\"acme.composite.Leaf\"},");
            assertThrows(RuntimeException.class, () -> StrategySerialization.fromJson(series, ambiguous));
        }
    }
}
