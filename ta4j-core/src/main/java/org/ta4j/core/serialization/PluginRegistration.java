/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import org.ta4j.core.named.internal.NamedComponentRegistry;
import org.ta4j.core.rules.named.NamedRule;
import org.ta4j.core.rules.named.NamedRuleProvider;
import org.ta4j.core.strategy.named.NamedStrategy;
import org.ta4j.core.strategy.named.NamedStrategyProvider;

/**
 * Makes a plugin's components known to ta4j and, on {@link #close()}, forgets
 * them again so the plugin's class loader can be collected.
 * <p>
 * {@link #register(ClassLoader)} registers {@link TypeResolver#definedBy} for
 * the loader, plus the named strategies and rules listed by the
 * {@link NamedStrategyProvider} and {@link NamedRuleProvider} services the
 * loader defines. The returned handle owns all of it, so a second version of
 * the same plugin registered through its own loader coexists with the first and
 * shadows its names until the second handle is closed.
 *
 * <pre>{@code
 * PluginRegistration plugin = PluginRegistration.register(pluginLoader);
 * // ... later, when unloading the plugin
 * plugin.close();
 * }</pre>
 *
 * @since 0.31.2
 */
public final class PluginRegistration implements AutoCloseable {

    private final AtomicBoolean closed = new AtomicBoolean();
    private final List<Class<? extends NamedStrategy>> namedStrategies;
    private final List<Class<? extends NamedRule>> namedRules;

    private PluginRegistration(ClassLoader loader) {
        TypeResolver resolver = TypeResolver.definedBy(loader);
        Registered registered = NamedComponentRegistry
                .registerTogether(this, loader,
                        () -> new Registered(NamedStrategy.registerProviders(this, loader),
                                NamedRule.registerProviders(this, loader)),
                        () -> TypeResolver.register(this, resolver));
        namedStrategies = registered.strategies();
        namedRules = registered.rules();
    }

    private record Registered(List<Class<? extends NamedStrategy>> strategies, List<Class<? extends NamedRule>> rules) {
    }

    /**
     * Registers the components {@code loader} defines. They become resolvable
     * together once every provider is read and validated; on failure nothing is
     * registered. From then on only listed strategies and rules have compact
     * labels: a plugin class that registers itself without being listed, before or
     * after this call, is dropped. Labels an earlier package scan gave the loader's
     * classes are kept, and closing the handle does not remove them either.
     *
     * @param loader the plugin's class loader
     * @return the handle that unregisters the plugin when closed
     * @throws IllegalArgumentException            when a listed type cannot form a
     *                                             valid compact label or is defined
     *                                             by another loader
     * @throws IllegalStateException               when a listed type's simple name
     *                                             is already registered without an
     *                                             owner for a different class
     * @throws java.util.ServiceConfigurationError when a provider cannot be loaded
     *                                             or instantiated
     * @since 0.31.2
     */
    public static PluginRegistration register(ClassLoader loader) {
        return new PluginRegistration(Objects.requireNonNull(loader, "loader"));
    }

    /**
     * @return the named strategies registered for the plugin, in provider order
     * @since 0.31.2
     */
    public List<Class<? extends NamedStrategy>> namedStrategies() {
        return List.copyOf(namedStrategies);
    }

    /**
     * @return the named rules registered for the plugin, in provider order
     * @since 0.31.2
     */
    public List<Class<? extends NamedRule>> namedRules() {
        return List.copyOf(namedRules);
    }

    /**
     * Unregisters everything {@link #register(ClassLoader)} registered. Strategies
     * and rules already built keep working; descriptors and labels naming the
     * plugin's types resolve again to an older registration of the same name, if
     * any. Closing twice does nothing. The handle still lists the plugin's classes,
     * so release it too before expecting the class loader to be collected.
     *
     * @since 0.31.2
     */
    @Override
    public void close() {
        NamedComponentRegistry.exclusively(() -> closed.compareAndSet(false, true)
                ? NamedRule.unregisterAll(this) + NamedStrategy.unregisterAll(this) + TypeResolver.unregisterAll(this)
                : 0);
    }
}
