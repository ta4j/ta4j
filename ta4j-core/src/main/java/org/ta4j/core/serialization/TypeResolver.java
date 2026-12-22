/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import java.util.Objects;
import java.util.Optional;

/**
 * Resolves descriptor type names that ta4j's own class loader cannot see, such
 * as rules, indicators and strategies loaded from a plugin's class loader.
 * <p>
 * Registered resolvers are consulted by indicator, rule and strategy
 * (de)serialization and by {@link ComponentDescriptor#getTypeClass()} after
 * ta4j's own lookup finds nothing. They receive the descriptor's type name
 * exactly as written, which for a type outside ta4j is its binary name (for
 * example {@code com.acme.MyRule} or {@code com.acme.Outer$MyRule}); simple
 * names and names under {@code org.ta4j.core} are never passed to them, so
 * built-in types cannot be aliased. Classes in the default package are
 * therefore not resolvable. ta4j still checks that a resolved class has the
 * expected supertype and reports a missing class and a class of the wrong kind
 * with one message.
 * <p>
 * Registering a resolver is an explicit opt-in, so its types also resolve from
 * untrusted descriptors, like a registered {@code NamedRule}. Untrusted
 * reconstruction of a resolved type only uses public constructors, unless the
 * type is also a registered {@code NamedRule} or {@code NamedStrategy}. A
 * resolver must not initialize the classes it returns;
 * {@link #definedBy(ClassLoader)} does not. Reconstructing a class does
 * initialize it, so one that registers itself as a named strategy or rule stays
 * registered after its resolver is removed.
 * <p>
 * To load and unload a whole plugin, use {@link PluginRegistration}, which
 * registers {@link #definedBy(ClassLoader)} together with the plugin's named
 * strategies and rules.
 *
 * @since 0.31.2
 */
@FunctionalInterface
public interface TypeResolver {

    /**
     * @param typeName descriptor type name
     * @return the class named {@code typeName}, without running its initializer, or
     *         empty when this resolver does not know it; a class with another name
     *         is ignored
     * @since 0.31.2
     */
    Optional<Class<?>> resolve(String typeName);

    /**
     * Returns a resolver for the classes {@code loader} itself defines. Classes
     * that {@code loader} would only delegate to a parent loader are not resolved.
     * A class the loader finds but cannot define, for example because a dependency
     * is missing, fails with its {@link LinkageError} instead of resolving to
     * nothing.
     *
     * @param loader class loader, typically a plugin's
     * @return a resolver that loads classes without initializing them
     * @since 0.31.2
     */
    static TypeResolver definedBy(ClassLoader loader) {
        Objects.requireNonNull(loader, "loader");
        return typeName -> {
            try {
                Class<?> type = Class.forName(typeName, false, loader);
                return type.getClassLoader() == loader ? Optional.of(type) : Optional.empty();
            } catch (ClassNotFoundException ex) {
                return Optional.empty();
            }
        };
    }

    /**
     * Registers {@code resolver} on behalf of {@code owner}. Resolvers registered
     * later are consulted first.
     *
     * @param owner    token later passed to {@link #unregisterAll(Object)},
     *                 compared with {@link Object#equals(Object)}
     * @param resolver resolver to consult
     * @since 0.31.2
     */
    static void register(Object owner, TypeResolver resolver) {
        RegisteredTypeResolvers.register(owner, resolver);
    }

    /**
     * Removes every resolver registered on behalf of {@code owner}.
     *
     * @param owner token passed to {@link #register(Object, TypeResolver)}
     * @return number of resolvers removed
     * @since 0.31.2
     */
    static int unregisterAll(Object owner) {
        return RegisteredTypeResolvers.unregisterAll(owner);
    }
}
