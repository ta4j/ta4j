/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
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
    void failedRegistrationLeavesOnlyEarlierRegistrations() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        try (URLClassLoader loader = MockPlugins.newFirstVersionLoader();
                URLClassLoader other = MockPlugins.newFirstVersionLoader()) {
            Class<? extends NamedRule> conflicting = other.loadClass(NAMED_RULE).asSubclass(NamedRule.class);
            NamedRule.registerImplementation(conflicting);
            try {
                assertThrows(IllegalStateException.class, () -> PluginRegistration.register(loader));

                assertFalse(NamedStrategy.lookup("PluginStrategy").isPresent());
                assertThrows(IllegalArgumentException.class, () -> RuleSerialization.resolveRuleType(MockPlugins.RULE));

                Class<? extends NamedStrategy> strategy = loader.loadClass(MockPlugins.STRATEGY)
                        .asSubclass(NamedStrategy.class);
                strategy.getConstructor(BarSeries.class, String[].class).newInstance(series, new String[] { "0" });
                assertThrows(IllegalStateException.class, () -> PluginRegistration.register(loader));

                assertSame(strategy, NamedStrategy.lookup("PluginStrategy").orElseThrow());
                NamedStrategy.unregisterImplementation(strategy);
            } finally {
                NamedRule.unregisterImplementation(conflicting);
            }
        }
    }

    @Test
    void nothingIsResolvableWhileProvidersAreRead() throws Exception {
        try (URLClassLoader loader = eagerPlugin("pending", """
                if (NamedStrategy.lookup("Eager").isPresent()
                        || org.ta4j.core.serialization.ComponentDescriptor.typeOnly("acme.eager.Eager")
                                .getTypeClass() != null) {
                    throw new IllegalStateException("visible too early");
                }
                return List.of(Eager.class);
                """); PluginRegistration plugin = PluginRegistration.register(loader)) {
            assertSame(plugin.namedStrategies().getFirst(), NamedStrategy.lookup("Eager").orElseThrow());
            assertSame(plugin.namedStrategies().getFirst(),
                    ComponentDescriptor.typeOnly("acme.eager.Eager").getTypeClass());
        }
    }

    @Test
    void unlistedSelfRegisteringClassesGetNoLabelAndDoNotOutliveThePlugin() throws Exception {
        BarSeries series = new MockBarSeriesBuilder().withData(1, 2, 3).build();
        try (URLClassLoader loader = eagerPlugin("unlisted", "return List.of();")) {
            Class<?> eager = loader.loadClass("acme.eager.Eager");
            eager.getConstructor(BarSeries.class, String[].class).newInstance(series, new String[0]);
            assertSame(eager, NamedStrategy.lookup("Eager").orElseThrow());
            try (PluginRegistration plugin = PluginRegistration.register(loader)) {
                assertEquals(List.of(), plugin.namedStrategies());
                assertFalse(NamedStrategy.lookup("Eager").isPresent());
                eager.getConstructor(BarSeries.class, String[].class).newInstance(series, new String[0]);
                assertFalse(NamedStrategy.lookup("Eager").isPresent());
            }
            eager.getConstructor(BarSeries.class, String[].class).newInstance(series, new String[0]);
            assertFalse(NamedStrategy.lookup("Eager").isPresent());
        }
    }

    @Test
    void overlappingRegistrationsAgreeOnTheNewestVersion() throws Exception {
        List<PluginRegistration> registered = new ArrayList<>();
        String property = "ta4j.test.overlap";
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        System.getProperties().put(property, (Runnable) () -> {
            reading.countDown();
            try {
                assertTrue(proceed.await(30, TimeUnit.SECONDS));
            } catch (InterruptedException ex) {
                throw new IllegalStateException(ex);
            }
        });
        try (URLClassLoader slow = eagerPlugin("overlap-slow", """
                ((Runnable) System.getProperties().get("ta4j.test.overlap")).run();
                return List.of(Eager.class);
                """); URLClassLoader fast = eagerPlugin("overlap-fast", "return List.of(Eager.class);")) {
            CompletableFuture<PluginRegistration> pending = CompletableFuture
                    .supplyAsync(() -> PluginRegistration.register(slow));
            assertTrue(reading.await(30, TimeUnit.SECONDS));
            registered.add(PluginRegistration.register(fast));
            proceed.countDown();
            registered.add(pending.get(30, TimeUnit.SECONDS));

            Class<?> newest = slow.loadClass("acme.eager.Eager");
            assertSame(newest, NamedStrategy.lookup("Eager").orElseThrow());
            assertSame(newest, ComponentDescriptor.typeOnly("acme.eager.Eager").getTypeClass());
        } finally {
            proceed.countDown();
            System.getProperties().remove(property);
            registered.forEach(PluginRegistration::close);
        }
    }

    /**
     * A plugin whose strategy registers itself when initialized, which happens
     * before {@code providerBody} runs.
     */
    private static URLClassLoader eagerPlugin(String root, String providerBody) throws Exception {
        return MockPlugins.compile(MockPlugins.newRoot(root), Map.of("acme.eager.Eager", """
                package acme.eager;

                import org.ta4j.core.BarSeries;
                import org.ta4j.core.rules.BooleanRule;
                import org.ta4j.core.strategy.named.NamedStrategy;

                public class Eager extends NamedStrategy {
                    static {
                        NamedStrategy.registerImplementation(Eager.class);
                    }

                    static void initialize() {
                    }

                    public Eager(BarSeries series, String... parameters) {
                        super(buildLabel(Eager.class, parameters), BooleanRule.TRUE, BooleanRule.FALSE);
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
                        Eager.initialize();
                        %s
                    }
                }
                """.formatted(providerBody)), "acme.eager.Provider", MockPlugins.class.getClassLoader(), "");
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
            Constructor<?> unlisted = loader.loadClass(MockPlugins.PACKAGE + ".HiddenStrategy")
                    .getDeclaredConstructor(BarSeries.class, String[].class);
            unlisted.setAccessible(true);
            unlisted.newInstance(series, new String[] { "0" });
            assertTrue(NamedStrategy.lookup("HiddenStrategy").isPresent());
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
