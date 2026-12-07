/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Constructor;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.ta4j.core.BarSeries;
import org.ta4j.core.Indicator;
import org.ta4j.core.Rule;
import org.ta4j.core.Strategy;
import org.ta4j.core.indicators.helpers.ClosePriceIndicator;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.num.Num;
import org.ta4j.core.rules.BooleanRule;
import org.ta4j.core.rules.OverIndicatorRule;
import org.ta4j.core.rules.named.NamedRule;
import org.ta4j.core.strategy.named.NamedStrategy;
import org.ta4j.core.strategy.named.NamedStrategyProvider;

class PluginClassLoaderTest {

    private static final String PACKAGE = "acme.plugin";
    private static final String STRATEGY = PACKAGE + ".PluginStrategy";
    private static final String RULE = PACKAGE + ".PluginRule";
    private static final String INDICATOR = PACKAGE + ".PluginIndicator";

    @TempDir
    static Path pluginRoot;

    private static URLClassLoader firstVersion;
    private static URLClassLoader secondVersion;

    private final BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3, 4, 5).build();

    @BeforeAll
    static void compilePlugins() throws IOException {
        firstVersion = compilePlugin(pluginRoot.resolve("v1"));
        secondVersion = compilePlugin(pluginRoot.resolve("v2"));
    }

    @AfterAll
    static void closeLoaders() throws IOException {
        firstVersion.close();
        secondVersion.close();
    }

    @AfterEach
    void unregister() {
        for (Object owner : List.of("v1", "v2")) {
            NamedStrategy.unregisterAll(owner);
            NamedRule.unregisterAll(owner);
            TypeResolver.unregisterAll(owner);
        }
        NamedStrategy.lookup("HiddenStrategy").ifPresent(NamedStrategy::unregisterImplementation);
    }

    @Test
    void providerRegistersOnlyStrategiesDefinedByThePluginLoader() throws Exception {
        List<Class<? extends NamedStrategy>> registered = NamedStrategy.registerProviders("v1", firstVersion);

        assertEquals(List.of(firstVersion.loadClass(STRATEGY)), registered);
        assertSame(firstVersion.loadClass(STRATEGY), NamedStrategy.lookup("PluginStrategy").orElseThrow());
        assertEquals(List.of(), NamedStrategy.registerProviders("app", PluginClassLoaderTest.class.getClassLoader()));
    }

    @Test
    void pluginStrategyRoundTripsThroughStrategySerialization() throws Exception {
        NamedStrategy.registerProviders("v1", firstVersion);

        Strategy strategy = NamedStrategy.fromLabel(series, "PluginStrategy_7");
        Strategy restored = StrategySerialization.fromJson(series, StrategySerialization.toJson(strategy));

        assertSame(firstVersion.loadClass(STRATEGY), restored.getClass());
        assertEquals("PluginStrategy_7", restored.getName());
    }

    @Test
    void twoVersionsCoexistWhileTheOlderDrains() throws Exception {
        NamedStrategy.registerProviders("v1", firstVersion);
        Strategy draining = NamedStrategy.fromLabel(series, "PluginStrategy_1");
        NamedStrategy.registerProviders("v2", secondVersion);

        assertSame(secondVersion.loadClass(STRATEGY), NamedStrategy.fromLabel(series, "PluginStrategy_1").getClass());
        assertSame(firstVersion.loadClass(STRATEGY), draining.getClass());
        NamedStrategy.fromLabel(series, "PluginStrategy_2");
        assertSame(secondVersion.loadClass(STRATEGY), NamedStrategy.lookup("PluginStrategy").orElseThrow());

        assertEquals(1, NamedStrategy.unregisterAll("v2"));
        assertSame(firstVersion.loadClass(STRATEGY), NamedStrategy.lookup("PluginStrategy").orElseThrow());
        assertEquals(1, NamedStrategy.unregisterAll("v1"));
        assertFalse(NamedStrategy.lookup("PluginStrategy").isPresent());
    }

    @Test
    void pluginRuleAndIndicatorNeedARegisteredResolver() throws Exception {
        assertThrows(IndicatorSerializationException.class,
                () -> IndicatorSerialization.toJson(newPluginIndicator(firstVersion)));
        TypeResolver.register("v1", TypeResolver.definedBy(firstVersion));
        String json = RuleSerialization.describe(newPluginRule(firstVersion)).toString();
        String indicatorJson = IndicatorSerialization.toJson(newPluginIndicator(firstVersion));
        TypeResolver.unregisterAll("v1");

        assertThrows(IllegalArgumentException.class, () -> RuleSerialization.fromDescriptor(series, parse(json)));
        assertThrows(IllegalArgumentException.class,
                () -> RuleSerialization.fromTrustedDescriptor(series, parse(json)));
        IndicatorSerializationException unknown = assertThrows(IndicatorSerializationException.class,
                () -> IndicatorSerialization.fromJson(series, indicatorJson));
        assertTrue(unknown.getMessage().contains("Unknown indicator type"), unknown.getMessage());
    }

    @Test
    void registeredResolverRoundTripsPluginRulesAndIndicators() throws Exception {
        TypeResolver.register("v1", TypeResolver.definedBy(firstVersion));
        Rule rule = newPluginRule(firstVersion);
        ComponentDescriptor descriptor = parse(RuleSerialization.describe(rule).toString());

        assertEquals(RULE, descriptor.getType());
        assertSame(firstVersion.loadClass(RULE), descriptor.getTypeClass());
        for (Rule restored : List.of(RuleSerialization.fromDescriptor(series, descriptor),
                RuleSerialization.fromTrustedDescriptor(series, descriptor))) {
            assertSame(firstVersion.loadClass(RULE), restored.getClass());
            assertEquals(rule.isSatisfied(4), restored.isSatisfied(4));
        }

        Indicator<?> indicator = newPluginIndicator(firstVersion);
        String indicatorJson = IndicatorSerialization.toJson(indicator);
        assertTrue(indicatorJson.contains(INDICATOR), indicatorJson);
        Indicator<?> restoredIndicator = IndicatorSerialization.fromJson(series, indicatorJson);
        assertSame(firstVersion.loadClass(INDICATOR), restoredIndicator.getClass());
        assertEquals(indicator.getValue(3), restoredIndicator.getValue(3));
    }

    @Test
    void newestResolverWinsAndUnregisterAllRestoresTheOlder() throws Exception {
        TypeResolver.register("v1", TypeResolver.definedBy(firstVersion));
        TypeResolver.register("v2", TypeResolver.definedBy(secondVersion));

        assertSame(secondVersion.loadClass(RULE), RuleSerialization.resolveRuleType(RULE));
        assertEquals(1, TypeResolver.unregisterAll("v2"));
        assertSame(firstVersion.loadClass(RULE), RuleSerialization.resolveRuleType(RULE));
        assertEquals(1, TypeResolver.unregisterAll("v1"));
        assertThrows(IllegalArgumentException.class, () -> RuleSerialization.resolveRuleType(RULE));
    }

    @Test
    void resolvedTypesKeepTheExpectedSupertypeCheck() throws Exception {
        TypeResolver.register("v1", TypeResolver.definedBy(firstVersion));

        IllegalArgumentException wrongKind = assertThrows(IllegalArgumentException.class,
                () -> RuleSerialization.resolveRuleType(INDICATOR));
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> RuleSerialization.resolveRuleType(PACKAGE + ".Missing"));
        assertEquals(wrongKind.getMessage().replace(INDICATOR, "?"),
                missing.getMessage().replace(PACKAGE + ".Missing", "?"));
    }

    @Test
    void untrustedDescriptorsOnlyUsePublicConstructorsOfResolvedIndicators() throws Exception {
        TypeResolver.register("v1", TypeResolver.definedBy(firstVersion));
        Constructor<?> hidden = firstVersion.loadClass(PACKAGE + ".GuardedIndicator")
                .getDeclaredConstructor(Indicator.class);
        hidden.setAccessible(true);
        Indicator<?> guarded = (Indicator<?>) hidden.newInstance(new ClosePriceIndicator(series));
        Rule rule = (Rule) firstVersion.loadClass(RULE)
                .getConstructor(Indicator.class, Indicator.class)
                .newInstance(guarded, new ClosePriceIndicator(series));
        ComponentDescriptor descriptor = parse(RuleSerialization.describe(rule).toString());

        assertThrows(RuntimeException.class, () -> RuleSerialization.fromDescriptor(series, descriptor));
        assertSame(firstVersion.loadClass(RULE),
                RuleSerialization.fromTrustedDescriptor(series, descriptor).getClass());
    }

    @Test
    void registeredNamedRuleWinsOverAResolverForTheSameName() throws Exception {
        @SuppressWarnings("unchecked")
        Class<? extends NamedRule> registered = (Class<? extends NamedRule>) firstVersion
                .loadClass(PACKAGE + ".PluginNamedRule");
        NamedRule.registerImplementation("v1", registered);
        TypeResolver.register("v2", TypeResolver.definedBy(secondVersion));

        assertSame(registered, RuleSerialization.resolveRuleType(PACKAGE + ".PluginNamedRule"));
    }

    @Test
    void untrustedDescriptorsNeedAPublicConstructorForUnregisteredResolvedStrategies() {
        TypeResolver.register("v1", TypeResolver.definedBy(firstVersion));
        String json = """
                {"type":"acme.plugin.HiddenStrategy","label":"HiddenStrategy_1","parameters":{"unstableBars":0}}
                """;

        assertThrows(RuntimeException.class, () -> StrategySerialization.fromJson(series, json));
        assertEquals("HiddenStrategy_1", StrategySerialization.fromTrustedJson(series, json).getName());
    }

    @Test
    @SuppressWarnings("unchecked")
    void ruleChildrenMatchResolvedIndicatorsWhoseNameLacksIndicator() throws Exception {
        TypeResolver.register("v1", TypeResolver.definedBy(firstVersion));
        Indicator<Num> signal = (Indicator<Num>) firstVersion.loadClass(PACKAGE + ".Signal")
                .getConstructor(Indicator.class)
                .newInstance(new ClosePriceIndicator(series));
        Rule rule = new OverIndicatorRule(signal, new ClosePriceIndicator(series));
        ComponentDescriptor descriptor = parse(RuleSerialization.describe(rule).toString());

        Rule restored = RuleSerialization.fromDescriptor(series, descriptor);

        assertEquals(rule.isSatisfied(3), restored.isSatisfied(3));
    }

    @Test
    void untrustedStrategyChildrenSkipNonPublicDescriptorConstructorsOfResolvedRules() {
        TypeResolver.register("v1", TypeResolver.definedBy(firstVersion));
        String json = """
                {"type":"BaseStrategy","label":"Plugin","parameters":{"unstableBars":0},"rules":[{"type":"acme.plugin.Condition","label":"entry"},{"type":"acme.plugin.Condition","label":"exit"}]}
                """;

        assertThrows(IllegalArgumentException.class, () -> StrategySerialization.fromJson(series, json));
        assertEquals("Plugin", StrategySerialization.fromTrustedJson(series, json).getName());
    }

    @Test
    void pluginIndicatorsNamedLikeABuiltInAreRejectedOnWrite() throws Exception {
        TypeResolver.register("v1", TypeResolver.definedBy(firstVersion));
        Indicator<?> impostor = (Indicator<?>) firstVersion.loadClass("ClosePriceIndicator")
                .getConstructor(BarSeries.class)
                .newInstance(series);

        assertThrows(IndicatorSerializationException.class, () -> IndicatorSerialization.toJson(impostor));
    }

    @Test
    void providersMayOnlyListStrategiesTheirLoaderDefines() throws Exception {
        try (URLClassLoader child = compile(pluginRoot.resolve("child"), Map.of("acme.child.ChildStrategies", """
                package acme.child;

                import java.util.Collection;
                import java.util.List;
                import org.ta4j.core.strategy.named.NamedStrategy;
                import org.ta4j.core.strategy.named.NamedStrategyProvider;

                public class ChildStrategies implements NamedStrategyProvider {
                    @Override
                    public Collection<Class<? extends NamedStrategy>> namedStrategies() {
                        return List.of(acme.plugin.PluginStrategy.class);
                    }
                }
                """), "acme.child.ChildStrategies", firstVersion, pluginRoot.resolve("v1/classes").toString())) {
            assertThrows(IllegalArgumentException.class, () -> NamedStrategy.registerProviders("v2", child));
            assertFalse(NamedStrategy.lookup("PluginStrategy").isPresent());
        }
    }

    @Test
    void definedByIgnoresClassesFromParentLoaders() {
        TypeResolver resolver = TypeResolver.definedBy(firstVersion);

        assertTrue(resolver.resolve(RULE).isPresent());
        assertEquals(Optional.empty(), resolver.resolve(BooleanRule.class.getName()));
        assertEquals(Optional.empty(), resolver.resolve(PACKAGE + ".Missing"));
        assertNotSame(resolver.resolve(RULE).orElseThrow(),
                TypeResolver.definedBy(secondVersion).resolve(RULE).orElseThrow());
    }

    private Rule newPluginRule(ClassLoader loader) throws ReflectiveOperationException {
        Indicator<?> pluginIndicator = newPluginIndicator(loader);
        return (Rule) loader.loadClass(RULE)
                .getConstructor(Indicator.class, Indicator.class)
                .newInstance(pluginIndicator, new ClosePriceIndicator(series));
    }

    private Indicator<?> newPluginIndicator(ClassLoader loader) throws ReflectiveOperationException {
        return (Indicator<?>) loader.loadClass(INDICATOR)
                .getConstructor(Indicator.class)
                .newInstance(new ClosePriceIndicator(series));
    }

    private static ComponentDescriptor parse(String json) {
        return ComponentSerialization.parse(json);
    }

    private static URLClassLoader compilePlugin(Path root) throws IOException {
        Map<String, String> files = Map.of("PluginIndicator", """
                package acme.plugin;

                import org.ta4j.core.Indicator;
                import org.ta4j.core.indicators.CachedIndicator;
                import org.ta4j.core.num.Num;

                public class PluginIndicator extends CachedIndicator<Num> {
                    private final Indicator<Num> source;

                    public PluginIndicator(Indicator<Num> source) {
                        super(source);
                        this.source = source;
                    }

                    @Override
                    protected Num calculate(int index) {
                        return source.getValue(index).multipliedBy(getBarSeries().numFactory().two());
                    }

                    @Override
                    public int getCountOfUnstableBars() {
                        return 0;
                    }
                }
                """, "PluginRule", """
                package acme.plugin;

                import org.ta4j.core.Indicator;
                import org.ta4j.core.num.Num;
                import org.ta4j.core.rules.OverIndicatorRule;

                public class PluginRule extends OverIndicatorRule {
                    public PluginRule(Indicator<Num> first, Indicator<Num> second) {
                        super(first, second);
                    }
                }
                """, "PluginStrategy",
                """
                                        package acme.plugin;

                                        import org.ta4j.core.BarSeries;
                                        import org.ta4j.core.rules.BooleanRule;
                        import org.ta4j.core.rules.named.NamedRule;
                                        import org.ta4j.core.strategy.named.NamedStrategy;

                                        public class PluginStrategy extends NamedStrategy {
                                            public PluginStrategy(BarSeries series, String... parameters) {
                                                super(buildLabel(PluginStrategy.class, parameters), BooleanRule.TRUE, BooleanRule.FALSE);
                                            }
                                        }
                                        """,
                "GuardedIndicator", """
                        package acme.plugin;

                        import org.ta4j.core.BarSeries;
                        import org.ta4j.core.Indicator;
                        import org.ta4j.core.indicators.CachedIndicator;
                        import org.ta4j.core.num.Num;

                        public class GuardedIndicator extends CachedIndicator<Num> {
                            private final Indicator<Num> source;

                            public GuardedIndicator(BarSeries series) {
                                super(series);
                                throw new IllegalArgumentException("guarded");
                            }

                            GuardedIndicator(Indicator<Num> source) {
                                super(source);
                                this.source = source;
                            }

                            @Override
                            protected Num calculate(int index) {
                                return source.getValue(index);
                            }

                            @Override
                            public int getCountOfUnstableBars() {
                                return 0;
                            }
                        }
                        """, "PluginNamedRule", """
                        package acme.plugin;

                        import org.ta4j.core.BarSeries;
                        import org.ta4j.core.TradingRecord;
                        import org.ta4j.core.rules.named.NamedRule;

                        public class PluginNamedRule extends NamedRule {
                            public PluginNamedRule(BarSeries series, String... parameters) {
                                super(PluginNamedRule.class, parameters);
                            }

                            @Override
                            public boolean isSatisfied(int index, TradingRecord tradingRecord) {
                                return true;
                            }
                        }
                        """, "HiddenStrategy",
                """
                        package acme.plugin;

                        import org.ta4j.core.BarSeries;
                        import org.ta4j.core.rules.BooleanRule;
                        import org.ta4j.core.strategy.named.NamedStrategy;

                        public class HiddenStrategy extends NamedStrategy {
                            HiddenStrategy(BarSeries series, String... parameters) {
                                super(buildLabel(HiddenStrategy.class, parameters), BooleanRule.TRUE, BooleanRule.FALSE);
                            }
                        }
                        """,
                "Signal", """
                        package acme.plugin;

                        import org.ta4j.core.Indicator;
                        import org.ta4j.core.indicators.CachedIndicator;
                        import org.ta4j.core.num.Num;

                        public class Signal extends CachedIndicator<Num> {
                            private final Indicator<Num> source;

                            public Signal(Indicator<Num> source) {
                                super(source);
                                this.source = source;
                            }

                            @Override
                            protected Num calculate(int index) {
                                return source.getValue(index).plus(getBarSeries().numFactory().one());
                            }

                            @Override
                            public int getCountOfUnstableBars() {
                                return 0;
                            }
                        }
                        """, "Condition", """
                        package acme.plugin;

                        import org.ta4j.core.TradingRecord;
                        import org.ta4j.core.rules.AbstractRule;
                        import org.ta4j.core.serialization.ComponentDescriptor;

                        public class Condition extends AbstractRule {
                            private Condition(ComponentDescriptor descriptor) {
                            }

                            @Override
                            public boolean isSatisfied(int index, TradingRecord tradingRecord) {
                                return true;
                            }
                        }
                        """, "PluginStrategies", """
                        package acme.plugin;

                        import java.util.Collection;
                        import java.util.List;
                        import org.ta4j.core.strategy.named.NamedStrategy;
                        import org.ta4j.core.strategy.named.NamedStrategyProvider;

                        public class PluginStrategies implements NamedStrategyProvider {
                            @Override
                            public Collection<Class<? extends NamedStrategy>> namedStrategies() {
                                return List.of(PluginStrategy.class);
                            }
                        }
                        """);
        Map<String, String> sources = new LinkedHashMap<>();
        files.forEach((name, source) -> sources.put(PACKAGE + "." + name, source));
        sources.put("ClosePriceIndicator", """
                import org.ta4j.core.BarSeries;
                import org.ta4j.core.indicators.CachedIndicator;
                import org.ta4j.core.num.Num;

                public class ClosePriceIndicator extends CachedIndicator<Num> {
                    public ClosePriceIndicator(BarSeries series) {
                        super(series);
                    }

                    @Override
                    protected Num calculate(int index) {
                        return getBarSeries().numFactory().zero();
                    }

                    @Override
                    public int getCountOfUnstableBars() {
                        return 0;
                    }
                }
                """);
        return compile(root, sources, PACKAGE + ".PluginStrategies", PluginClassLoaderTest.class.getClassLoader(), "");
    }

    private static URLClassLoader compile(Path root, Map<String, String> sourcesByClass, String provider,
            ClassLoader parent, String extraClasspath) throws IOException {
        Path sources = root.resolve("src");
        Path classes = root.resolve("classes");
        Files.createDirectories(classes.resolve("META-INF/services"));
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        if (!extraClasspath.isEmpty()) {
            classpath += File.pathSeparator + extraClasspath;
        }
        List<String> arguments = new ArrayList<>(
                List.of("-d", classes.toString(), "-classpath", classpath, "-proc:none"));
        for (Map.Entry<String, String> file : sourcesByClass.entrySet()) {
            Path source = sources.resolve(file.getKey().replace('.', '/') + ".java");
            Files.createDirectories(source.getParent());
            Files.writeString(source, file.getValue());
            arguments.add(source.toString());
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler.run(null, null, null, arguments.toArray(String[]::new)) != 0) {
            throw new IllegalStateException("Plugin fixture failed to compile");
        }
        Files.writeString(classes.resolve("META-INF/services/" + NamedStrategyProvider.class.getName()),
                provider + "\n");
        try {
            return new URLClassLoader(new URL[] { classes.toUri().toURL() }, parent);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
