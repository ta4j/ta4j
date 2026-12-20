/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.ref.WeakReference;
import java.net.URLClassLoader;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.ta4j.core.BarSeries;
import org.ta4j.core.BaseStrategy;
import org.ta4j.core.Strategy;
import org.ta4j.core.mocks.MockBarSeriesBuilder;
import org.ta4j.core.mocks.MockPlugins;
import org.ta4j.core.rules.BooleanRule;
import org.ta4j.core.rules.named.NamedRule;
import org.ta4j.core.strategy.named.NamedStrategy;

class PluginRegistrationTest {

    private static final String NAMED_RULE = MockPlugins.PACKAGE + ".PluginNamedRule";

    @AfterEach
    void unregisterPlugins() {
        MockPlugins.unregisterAll();
    }

    @Test
    void registersResolverStrategiesAndRulesUntilClosed() throws Exception {
        ClassLoader loader = MockPlugins.firstVersion();
        PluginRegistration plugin = PluginRegistration.register(loader);

        assertEquals(List.of(loader.loadClass(MockPlugins.STRATEGY)), plugin.namedStrategies());
        assertEquals(List.of(loader.loadClass(NAMED_RULE)), plugin.namedRules());
        assertSame(loader.loadClass(MockPlugins.RULE), RuleSerialization.resolveRuleType(MockPlugins.RULE).type());
        assertSame(loader.loadClass(NAMED_RULE), NamedRule.lookup("PluginNamedRule").orElseThrow());

        plugin.close();
        plugin.close();

        assertFalse(NamedStrategy.lookup("PluginStrategy").isPresent());
        assertFalse(NamedRule.lookup("PluginNamedRule").isPresent());
        assertThrows(IllegalArgumentException.class, () -> RuleSerialization.resolveRuleType(MockPlugins.RULE));
    }

    @Test
    void secondVersionShadowsTheFirstUntilItIsClosed() throws Exception {
        try (PluginRegistration first = PluginRegistration.register(MockPlugins.firstVersion())) {
            try (PluginRegistration second = PluginRegistration.register(MockPlugins.secondVersion())) {
                assertSame(second.namedStrategies().getFirst(), NamedStrategy.lookup("PluginStrategy").orElseThrow());
            }
            assertSame(first.namedStrategies().getFirst(), NamedStrategy.lookup("PluginStrategy").orElseThrow());
        }
    }

    @Test
    void failedRegistrationLeavesNothingRegistered() throws Exception {
        Class<? extends NamedRule> conflicting = MockPlugins.secondVersion()
                .loadClass(NAMED_RULE)
                .asSubclass(NamedRule.class);
        NamedRule.registerImplementation(conflicting);
        try {
            assertThrows(IllegalStateException.class, () -> PluginRegistration.register(MockPlugins.firstVersion()));

            assertFalse(NamedStrategy.lookup("PluginStrategy").isPresent());
            assertThrows(IllegalArgumentException.class, () -> RuleSerialization.resolveRuleType(MockPlugins.RULE));
        } finally {
            NamedRule.unregisterImplementation(conflicting);
        }
    }

    @Test
    void failedRegistrationKeepsEarlierRegistrationsOfThePluginsClasses() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        Class<? extends NamedRule> conflicting = MockPlugins.secondVersion()
                .loadClass(NAMED_RULE)
                .asSubclass(NamedRule.class);
        try (URLClassLoader loader = MockPlugins.newFirstVersionLoader()) {
            Class<?> strategy = loader.loadClass(MockPlugins.STRATEGY);
            strategy.getConstructor(BarSeries.class, String[].class).newInstance(series, new String[] { "0" });
            NamedRule.registerImplementation(conflicting);
            try {
                assertThrows(IllegalStateException.class, () -> PluginRegistration.register(loader));

                assertSame(strategy, NamedStrategy.lookup("PluginStrategy").orElseThrow());
            } finally {
                NamedRule.unregisterImplementation(conflicting);
                NamedStrategy.unregisterImplementation(strategy.asSubclass(NamedStrategy.class));
            }
        }
    }

    @Test
    void failedRegistrationUndoesRegistrationsMadeWhileLoadingProviders() throws Exception {
        try (URLClassLoader loader = MockPlugins.compile(MockPlugins.newRoot("eager"), Map.of("acme.eager.Eager", """
                package acme.eager;

                import org.ta4j.core.BarSeries;
                import org.ta4j.core.rules.BooleanRule;
                import org.ta4j.core.strategy.named.NamedStrategy;

                public class Eager extends NamedStrategy {
                    static {
                        NamedStrategy.registerImplementation(Eager.class);
                    }

                    public Eager(BarSeries series, String... parameters) {
                        super(buildLabel(Eager.class, parameters), BooleanRule.TRUE, BooleanRule.FALSE);
                    }
                }
                """, "acme.eager.Bad_Name", """
                package acme.eager;

                import org.ta4j.core.BarSeries;
                import org.ta4j.core.rules.BooleanRule;
                import org.ta4j.core.strategy.named.NamedStrategy;

                public class Bad_Name extends NamedStrategy {
                    public Bad_Name(BarSeries series, String... parameters) {
                        super("Bad", BooleanRule.TRUE, BooleanRule.FALSE);
                    }
                }
                """, "acme.eager.Provider", """
                package acme.eager;

                import java.util.Collection;
                import java.util.List;
                import org.ta4j.core.strategy.named.NamedStrategy;
                import org.ta4j.core.strategy.named.NamedStrategyProvider;

                public class Provider implements NamedStrategyProvider {
                    @Override
                    public Collection<Class<? extends NamedStrategy>> namedStrategies() {
                        try {
                            Class.forName("acme.eager.Eager");
                        } catch (ClassNotFoundException ex) {
                            throw new IllegalStateException(ex);
                        }
                        return List.of(Eager.class, Bad_Name.class);
                    }
                }
                """), "acme.eager.Provider", MockPlugins.class.getClassLoader(), "")) {
            assertThrows(IllegalArgumentException.class, () -> PluginRegistration.register(loader));

            assertFalse(NamedStrategy.lookup("Eager").isPresent());
        }
    }

    @Test
    void closedPluginLoaderBecomesUnreachable() throws Exception {
        WeakReference<ClassLoader> loader = loadUseAndClosePlugin();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (loader.get() != null && System.nanoTime() < deadline) {
            System.gc();
            Thread.sleep(10);
        }
        assertNull(loader.get(), "a registry still references the closed plugin's class loader");
    }

    private static WeakReference<ClassLoader> loadUseAndClosePlugin() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        try (URLClassLoader loader = MockPlugins.newFirstVersionLoader()) {
            loader.loadClass(MockPlugins.STRATEGY)
                    .getConstructor(BarSeries.class, String[].class)
                    .newInstance(series, new String[] { "0" });
            try (PluginRegistration plugin = PluginRegistration.register(loader)) {
                assertSame(plugin.namedRules().getFirst(), NamedRule.fromLabel(series, "PluginNamedRule").getClass());
                Strategy strategy = new BaseStrategy("Plugin", MockPlugins.newPluginRule(loader, series),
                        BooleanRule.FALSE);
                Strategy restored = StrategySerialization.fromJson(series, StrategySerialization.toJson(strategy));
                assertSame(loader.loadClass(MockPlugins.RULE), restored.getEntryRule().getClass());

                Strategy named = NamedStrategy.fromLabel(series, "PluginStrategy_1");
                assertSame(plugin.namedStrategies().getFirst(),
                        StrategySerialization.fromJson(series, StrategySerialization.toJson(named)).getClass());
            }
            return new WeakReference<>(loader);
        }
    }
}
