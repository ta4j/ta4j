/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonParseException;
import java.net.URLClassLoader;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.indicators.AbstractIndicator;
import org.ta4j.core.mocks.MockPlugins;
import org.ta4j.core.num.Num;

public class ComponentSerializationTest {

    @Test
    public void parsePlainTextNameAsLabel() {
        ComponentDescriptor descriptor = ComponentSerialization.parse("Entry");

        assertThat(descriptor.getLabel()).isEqualTo("Entry");
        assertThat(descriptor.getType()).isNull();
        assertThat(descriptor.getComponents()).isEmpty();
    }

    @Test
    public void parseKeywordPrefixedPlainTextAsLabel() {
        ComponentDescriptor descriptor = ComponentSerialization.parse("trueStrength");

        assertThat(descriptor.getLabel()).isEqualTo("trueStrength");
        assertThat(descriptor.getType()).isNull();
        assertThat(descriptor.getComponents()).isEmpty();
    }

    @Test
    public void serializeAndParseRoundTrip() {
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType("AndRule")
                .addComponent(ComponentDescriptor.labelOnly("Entry"))
                .addComponent(ComponentDescriptor.typeOnly("FixedRule"))
                .build();

        String json = ComponentSerialization.toJson(descriptor);
        ComponentDescriptor parsed = ComponentSerialization.parse(json);

        assertThat(parsed).isEqualTo(descriptor);
    }

    @Test
    public void parseNestedStructure() {
        String json = "{\"type\":\"OrRule\",\"rules\":[{\"label\":\"Entry\"},null,{\"type\":\"NotRule\",\"rules\":[{\"label\":\"Exit\"}]}]}";

        ComponentDescriptor descriptor = ComponentSerialization.parse(json);

        assertThat(descriptor.getType()).isEqualTo("OrRule");
        assertThat(descriptor.getComponents()).hasSize(3);
        assertThat(descriptor.getComponents().get(0).getLabel()).isEqualTo("Entry");
        assertThat(descriptor.getComponents().get(1)).isNull();
        assertThat(descriptor.getComponents().get(2).getType()).isEqualTo("NotRule");
        assertThat(descriptor.getComponents().get(2).getComponents()).hasSize(1);
        assertThat(descriptor.getComponents().get(2).getComponents().get(0).getLabel()).isEqualTo("Exit");
    }

    @Test
    public void parseNullReturnsNull() {
        ComponentDescriptor descriptor = ComponentSerialization.parse(null);

        assertThat(descriptor).isNull();
    }

    @Test
    public void parseEmptyStringReturnsNull() {
        ComponentDescriptor descriptor = ComponentSerialization.parse("");

        assertThat(descriptor).isNull();
    }

    @Test
    public void parseWhitespaceOnlyReturnsNull() {
        ComponentDescriptor descriptor = ComponentSerialization.parse("   ");

        assertThat(descriptor).isNull();
    }

    @Test
    public void parseMalformedJsonSyntaxThrows() {
        String malformedJson = "{invalid json syntax}";

        assertThrows(JsonParseException.class, () -> ComponentSerialization.parse(malformedJson));
    }

    @Test
    public void parseUnclosedBraceThrows() {
        String unclosedJson = "{\"type\":\"Test\"";

        assertThrows(JsonParseException.class, () -> ComponentSerialization.parse(unclosedJson));
    }

    @Test
    public void parseInvalidJsonArraySyntaxThrows() {
        String invalidArray = "{\"rules\":[{\"type\":\"Test\"}";

        assertThrows(JsonParseException.class, () -> ComponentSerialization.parse(invalidArray));
    }

    @Test
    public void parseNonObjectNonStringPrimitiveThrowsException() {
        assertThrows(JsonParseException.class, () -> {
            ComponentSerialization.parse("123");
        });
    }

    @Test
    public void parseBooleanPrimitiveThrowsException() {
        assertThrows(JsonParseException.class, () -> {
            ComponentSerialization.parse("true");
        });
    }

    @Test
    public void descriptorSerializationDoesNotInitializeResolvedClass() {
        InitializerProbe.initialized = false;
        ComponentDescriptor descriptor = ComponentDescriptor.builder()
                .withType(InitializingIndicator.class.getName())
                .withLabel("suppressed")
                .build();

        String json = ComponentSerialization.toJson(descriptor);

        assertThat(json).doesNotContain("suppressed");
        assertThat(InitializerProbe.initialized).isFalse();
    }

    @Test
    public void parseNullJsonPrimitiveReturnsNull() {
        ComponentDescriptor descriptor = ComponentSerialization.parse("null");

        assertThat(descriptor).isNull();
    }

    @Test
    public void parseEmptyObjectReturnsEmptyDescriptor() {
        ComponentDescriptor descriptor = ComponentSerialization.parse("{}");

        assertThat(descriptor).isNotNull();
        assertThat(descriptor.getType()).isNull();
        assertThat(descriptor.getLabel()).isNull();
        assertThat(descriptor.getComponents()).isEmpty();
        assertThat(descriptor.getParameters()).isEmpty();
    }

    @Test
    public void parseObjectMissingTypeAndLabelReturnsEmptyDescriptor() {
        String json = "{\"parameters\":{}}";

        ComponentDescriptor descriptor = ComponentSerialization.parse(json);

        assertThat(descriptor).isNotNull();
        assertThat(descriptor.getType()).isNull();
        assertThat(descriptor.getLabel()).isNull();
        assertThat(descriptor.getParameters()).isEmpty();
    }

    @Test
    public void parseObjectWithNullTypeAndLabelReturnsEmptyDescriptor() {
        String json = "{\"type\":null,\"label\":null}";

        ComponentDescriptor descriptor = ComponentSerialization.parse(json);

        assertThat(descriptor).isNotNull();
        assertThat(descriptor.getType()).isNull();
        assertThat(descriptor.getLabel()).isNull();
    }

    @Test
    public void parseArrayWithUnexpectedTypesThrowsException() {
        String json = "{\"rules\":[123,true]}";

        assertThrows(JsonParseException.class, () -> {
            ComponentSerialization.parse(json);
        });
    }

    @Test
    public void parseArrayWithMixedValidAndInvalidTypesThrowsException() {
        String json = "{\"rules\":[{\"label\":\"Entry\"},123]}";

        assertThrows(JsonParseException.class, () -> {
            ComponentSerialization.parse(json);
        });
    }

    @Test
    public void roundTripWithSpecialCharactersInLabel() {
        ComponentDescriptor original = ComponentDescriptor.builder()
                .withLabel("Entry: \"quoted\" & <special> chars")
                .build();

        String json = ComponentSerialization.toJson(original);
        ComponentDescriptor parsed = ComponentSerialization.parse(json);

        assertThat(parsed.getLabel()).isEqualTo(original.getLabel());
        assertThat(parsed).isEqualTo(original);
    }

    @Test
    public void roundTripWithSpecialCharactersInType() {
        ComponentDescriptor original = ComponentDescriptor.builder().withType("Test-Rule_123").build();

        String json = ComponentSerialization.toJson(original);
        ComponentDescriptor parsed = ComponentSerialization.parse(json);

        assertThat(parsed.getType()).isEqualTo(original.getType());
        assertThat(parsed).isEqualTo(original);
    }

    @Test
    public void roundTripWithEmptyStringInLabel() {
        ComponentDescriptor original = ComponentDescriptor.builder().withLabel("").withType("TestRule").build();

        String json = ComponentSerialization.toJson(original);
        ComponentDescriptor parsed = ComponentSerialization.parse(json);

        assertThat(parsed.getLabel()).isEqualTo(original.getLabel());
        assertThat(parsed).isEqualTo(original);
    }

    @Test
    public void roundTripWithUnicodeCharactersInLabel() {
        ComponentDescriptor original = ComponentDescriptor.builder().withLabel("Entry: 测试 🚀 émoji").build();

        String json = ComponentSerialization.toJson(original);
        ComponentDescriptor parsed = ComponentSerialization.parse(json);

        assertThat(parsed.getLabel()).isEqualTo(original.getLabel());
        assertThat(parsed).isEqualTo(original);
    }

    private static final class InitializerProbe {

        private static boolean initialized;
    }

    public static final class InitializingIndicator extends AbstractIndicator<Num> {

        static {
            InitializerProbe.initialized = true;
        }

        public InitializingIndicator(BarSeries series) {
            super(series);
        }

        @Override
        public Num getValue(int index) {
            return getBarSeries().numFactory().zero();
        }

        @Override
        public int getCountOfUnstableBars() {
            return 0;
        }
    }

    @Test
    public void parseArrayWithExplicitNullEntriesPreservesNulls() {
        String json = "{\"type\":\"AndRule\",\"components\":[null,{\"label\":\"Entry\"},null]}";

        ComponentDescriptor descriptor = ComponentSerialization.parse(json);

        assertThat(descriptor.getType()).isEqualTo("AndRule");
        assertThat(descriptor.getComponents()).hasSize(3);
        assertThat(descriptor.getComponents().get(0)).isNull();
        assertThat(descriptor.getComponents().get(1).getLabel()).isEqualTo("Entry");
        assertThat(descriptor.getComponents().get(2)).isNull();
    }

    @Test
    public void roundTripWithNullEntriesInComponentArray() {
        ComponentDescriptor original = ComponentDescriptor.builder()
                .withType("OrRule")
                .addComponent(null)
                .addComponent(ComponentDescriptor.labelOnly("Entry"))
                .addComponent(null)
                .build();

        String json = ComponentSerialization.toJson(original);
        ComponentDescriptor parsed = ComponentSerialization.parse(json);

        assertThat(parsed.getComponents()).hasSize(3);
        assertThat(parsed.getComponents().get(0)).isNull();
        assertThat(parsed.getComponents().get(1).getLabel()).isEqualTo("Entry");
        assertThat(parsed.getComponents().get(2)).isNull();
        assertThat(parsed).isEqualTo(original);
    }

    @Test
    public void parseNestedArrayWithNullEntries() {
        String json = "{\"type\":\"AndRule\",\"components\":[{\"type\":\"OrRule\",\"components\":[null,{\"label\":\"Nested\"}]}]}";

        ComponentDescriptor descriptor = ComponentSerialization.parse(json);

        assertThat(descriptor.getType()).isEqualTo("AndRule");
        assertThat(descriptor.getComponents()).hasSize(1);
        ComponentDescriptor nested = descriptor.getComponents().get(0);
        assertThat(nested.getType()).isEqualTo("OrRule");
        assertThat(nested.getComponents()).hasSize(2);
        assertThat(nested.getComponents().get(0)).isNull();
        assertThat(nested.getComponents().get(1).getLabel()).isEqualTo("Nested");
    }

    // --- Regression: component-field routing precedence (rules vs components) ---

    @Test
    public void parseMixedPayloadIndicatorPrefersComponents() {
        // Indicator type with both rules and components: components takes precedence
        String json = "{\"type\":\"SMAIndicator\",\"parameters\":{\"barCount\":3},"
                + "\"rules\":[{\"label\":\"wrong\"}]," + "\"components\":[{\"type\":\"ClosePriceIndicator\"}]}";

        ComponentDescriptor descriptor = ComponentSerialization.parse(json);

        assertThat(descriptor.getType()).isEqualTo("SMAIndicator");
        assertThat(descriptor.getComponents()).hasSize(1);
        assertThat(descriptor.getComponents().get(0).getType()).isEqualTo("ClosePriceIndicator");
    }

    @Test
    public void parseMixedPayloadRulePrefersComponents() {
        // Rule type with both rules and components: components takes precedence
        String json = "{\"type\":\"AndRule\",\"label\":\"entry\"," + "\"rules\":[{\"label\":\"wrong\"}],"
                + "\"components\":[{\"label\":\"Entry\"},{\"type\":\"FixedRule\"}]}";

        ComponentDescriptor descriptor = ComponentSerialization.parse(json);

        assertThat(descriptor.getType()).isEqualTo("AndRule");
        assertThat(descriptor.getComponents()).hasSize(2);
        assertThat(descriptor.getComponents().get(0).getLabel()).isEqualTo("Entry");
        assertThat(descriptor.getComponents().get(1).getType()).isEqualTo("FixedRule");
    }

    @Test
    public void parseMixedPayloadStrategyPrefersRules() {
        // Strategy type with both rules and components: rules takes precedence
        String json = "{\"type\":\"BaseStrategy\",\"label\":\"Test\",\"parameters\":{\"unstableBars\":1},"
                + "\"components\":[{\"label\":\"wrong\"}],"
                + "\"rules\":[{\"type\":\"SerializableRule\",\"label\":\"entry\",\"parameters\":{\"satisfied\":true}},"
                + "{\"type\":\"SerializableRule\",\"label\":\"exit\",\"parameters\":{\"satisfied\":false}}]}";

        ComponentDescriptor descriptor = ComponentSerialization.parse(json);

        assertThat(descriptor.getType()).isEqualTo("BaseStrategy");
        assertThat(descriptor.getComponents()).hasSize(2);
        assertThat(descriptor.getComponents().get(0).getLabel()).isEqualTo("entry");
        assertThat(descriptor.getComponents().get(1).getLabel()).isEqualTo("exit");
    }

    @Test
    public void parseLegacyChildrenPayload() {
        String json = "{\"type\":\"OrRule\",\"children\":[{\"label\":\"Entry\"},{\"type\":\"NotRule\",\"children\":[{\"label\":\"Exit\"}]}]}";

        ComponentDescriptor descriptor = ComponentSerialization.parse(json);

        assertThat(descriptor.getType()).isEqualTo("OrRule");
        assertThat(descriptor.getComponents()).hasSize(2);
        assertThat(descriptor.getComponents().get(0).getLabel()).isEqualTo("Entry");
        assertThat(descriptor.getComponents().get(1).getType()).isEqualTo("NotRule");
        assertThat(descriptor.getComponents().get(1).getComponents()).hasSize(1);
        assertThat(descriptor.getComponents().get(1).getComponents().get(0).getLabel()).isEqualTo("Exit");
    }

    @Test
    public void parseLegacyBaseIndicatorsPayload() {
        String json = "{\"type\":\"SMAIndicator\",\"parameters\":{\"barCount\":2},\"baseIndicators\":[{\"type\":\"ClosePriceIndicator\"}]}";

        ComponentDescriptor descriptor = ComponentSerialization.parse(json);

        assertThat(descriptor.getType()).isEqualTo("SMAIndicator");
        assertThat(descriptor.getComponents()).hasSize(1);
        assertThat(descriptor.getComponents().get(0).getType()).isEqualTo("ClosePriceIndicator");
    }

    @Test
    public void parseLegacyChildrenTakesPrecedenceOverBaseIndicators() {
        // When only legacy fields present, children before baseIndicators (canonical
        // fallback order)
        String json = "{\"type\":\"AndRule\",\"children\":[{\"label\":\"A\"}],\"baseIndicators\":[{\"label\":\"B\"}]}";

        ComponentDescriptor descriptor = ComponentSerialization.parse(json);

        assertThat(descriptor.getType()).isEqualTo("AndRule");
        assertThat(descriptor.getComponents()).hasSize(1);
        assertThat(descriptor.getComponents().get(0).getLabel()).isEqualTo("A");
    }

    @Test
    public void indicatorLabelSuppressionPreserved() {
        // Indicators never serialize labels; verify round-trip strips label from
        // indicator
        ComponentDescriptor indicator = ComponentDescriptor.builder()
                .withType("SMAIndicator")
                .withLabel("ignored")
                .withParameters(Map.of("barCount", 2))
                .addComponent(ComponentDescriptor.typeOnly("ClosePriceIndicator"))
                .build();

        String json = ComponentSerialization.toJson(indicator);

        assertThat(json).doesNotContain("\"label\"");
        ComponentDescriptor parsed = ComponentSerialization.parse(json);
        assertThat(parsed.getType()).isEqualTo("SMAIndicator");
        assertThat(parsed.getLabel()).isNull();
        assertThat(parsed.getComponents()).hasSize(1);
    }

    @Test
    public void typeClassResolvesSimpleNamesInStandardPackagesOnly() {
        assertThat(ComponentDescriptor.typeOnly("BaseStrategy").getTypeClass())
                .isEqualTo(org.ta4j.core.BaseStrategy.class);
        assertThat(ComponentDescriptor.typeOnly("AndRule").getTypeClass()).isEqualTo(org.ta4j.core.rules.AndRule.class);
        assertThat(ComponentDescriptor.typeOnly(String.class.getName()).getTypeClass()).isEqualTo(String.class);
        assertThat(ComponentDescriptor.typeOnly("NoSuchComponent").getTypeClass()).isNull();
    }

    @Test
    public void resolveSubtypeHandlesUnresolvableClassesAndLinkageErrorsGracefully() {
        assertThat(ComponentDescriptor.resolveSubtype("NonExistentClass", Object.class)).isNull();
        assertThat(ComponentDescriptor.resolveSubtype("org.ta4j.core.serialization.MissingClass", Object.class))
                .isNull();
    }

    @Test
    public void mixedPayloadOfAResolvedRuleWithoutTheSuffixPrefersComponents() {
        TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
        try {
            ComponentDescriptor descriptor = ComponentSerialization.parse("""
                    {"type":"acme.plugin.Gate","rules":[{"type":"A"}],"components":[{"type":"B"},{"type":"C"}]}
                    """);

            assertThat(descriptor.getComponents()).extracting(ComponentDescriptor::getType).containsExactly("B", "C");
        } finally {
            MockPlugins.unregisterAll();
        }
    }

    @Test
    public void resolvedRuleKeepsItsLabelWhenANewerIndicatorSharesItsName() throws Exception {
        TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(MockPlugins.firstVersion()));
        try (URLClassLoader newer = MockPlugins.compile(MockPlugins.newRoot("gate-indicator"),
                Map.of("acme.plugin.Gate", """
                        package acme.plugin;

                        import org.ta4j.core.BarSeries;
                        import org.ta4j.core.indicators.helpers.ConstantIndicator;
                        import org.ta4j.core.num.Num;

                        public class Gate extends ConstantIndicator<Num> {
                            public Gate(BarSeries series) {
                                super(series, series.numFactory().one());
                            }
                        }
                        """), "", MockPlugins.class.getClassLoader(), "")) {
            TypeResolver.register(MockPlugins.SECOND_OWNER, TypeResolver.definedBy(newer));
            ComponentDescriptor descriptor = ComponentDescriptor.builder()
                    .withType("acme.plugin.Gate")
                    .withLabel("entry")
                    .build();

            assertThat(ComponentSerialization.parse(ComponentSerialization.toJson(descriptor)).getLabel())
                    .isEqualTo("entry");
        } finally {
            MockPlugins.unregisterAll();
        }
    }

    @Test
    public void mixedPayloadOfAResolvedRuleNamedLikeAStrategyPrefersComponents() throws Exception {
        try (URLClassLoader loader = MockPlugins.compile(MockPlugins.newRoot("strategy-named-rule"),
                Map.of("acme.plugin.OddStrategy", """
                        package acme.plugin;

                        import org.ta4j.core.rules.BooleanRule;

                        public class OddStrategy extends BooleanRule {
                            public OddStrategy() {
                                super(true);
                            }
                        }
                        """), "", MockPlugins.class.getClassLoader(), "")) {
            TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(loader));

            assertThat(ComponentSerialization.parse("""
                    {"type":"acme.plugin.OddStrategy","rules":[{"type":"A"}],"components":[{"type":"B"}]}
                    """).getComponents()).extracting(ComponentDescriptor::getType).containsExactly("B");
        } finally {
            MockPlugins.unregisterAll();
        }
    }

    @Test
    public void mixedPayloadOfAResolvedStrategyPrefersRules() throws Exception {
        String strategySource = """
                package acme.plugin;

                import org.ta4j.core.BaseStrategy;
                import org.ta4j.core.rules.BooleanRule;

                public class %1$s extends BaseStrategy {
                    public %1$s() {
                        super(BooleanRule.TRUE, BooleanRule.FALSE);
                    }
                }
                """;
        ClassLoader parent = MockPlugins.class.getClassLoader();
        try (URLClassLoader rules = MockPlugins.compile(MockPlugins.newRoot("same-name-rule"),
                Map.of("acme.plugin.OddStrategy", """
                        package acme.plugin;

                        import org.ta4j.core.rules.BooleanRule;

                        public class OddStrategy extends BooleanRule {
                            public OddStrategy() {
                                super(true);
                            }
                        }
                        """), "", parent, "");
                URLClassLoader strategies = MockPlugins
                        .compile(MockPlugins.newRoot("rule-named-strategy"),
                                Map.of("acme.plugin.OddRule", strategySource.formatted("OddRule"),
                                        "acme.plugin.OddStrategy", strategySource.formatted("OddStrategy")),
                                "", parent, "")) {
            TypeResolver.register(MockPlugins.FIRST_OWNER, TypeResolver.definedBy(strategies));
            TypeResolver.register(MockPlugins.SECOND_OWNER, TypeResolver.definedBy(rules));

            for (String type : List.of("OddRule", "OddStrategy")) {
                assertThat(ComponentSerialization.parse("""
                        {"type":"acme.plugin.%s","rules":[{"type":"A"}],"components":[{"type":"B"}]}
                        """.formatted(type)).getComponents()).extracting(ComponentDescriptor::getType)
                        .containsExactly("A");
            }
        } finally {
            MockPlugins.unregisterAll();
        }
    }
}
