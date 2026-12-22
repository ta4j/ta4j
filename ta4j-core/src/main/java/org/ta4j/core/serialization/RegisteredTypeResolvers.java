/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.ta4j.core.named.internal.NamedComponentRegistry;

final class RegisteredTypeResolvers {

    private static volatile List<Registration> newestFirst = List.of();

    private RegisteredTypeResolvers() {
    }

    static synchronized void register(Object owner, TypeResolver resolver) {
        List<Registration> updated = new ArrayList<>(newestFirst.size() + 1);
        updated.add(
                new Registration(Objects.requireNonNull(owner, "owner"), Objects.requireNonNull(resolver, "resolver")));
        updated.addAll(newestFirst);
        newestFirst = List.copyOf(updated);
    }

    static synchronized int unregisterAll(Object owner) {
        Objects.requireNonNull(owner, "owner");
        List<Registration> kept = newestFirst.stream()
                .filter(registration -> !owner.equals(registration.owner()))
                .toList();
        int removed = newestFirst.size() - kept.size();
        newestFirst = kept;
        return removed;
    }

    /**
     * @return the newest registered resolution of {@code typeName} assignable to
     *         {@code expectedType}, or {@code null}; simple and ta4j names never
     *         reach resolvers, so a resolver cannot alias a built-in type
     */
    static <T> Class<? extends T> resolve(String typeName, Class<T> expectedType) {
        if (!isResolvableName(typeName)) {
            return null;
        }
        for (Registration registration : published()) {
            Class<?> resolved = registration.resolve(typeName);
            if (resolved != null && expectedType.isAssignableFrom(resolved)) {
                return resolved.asSubclass(expectedType);
            }
        }
        return null;
    }

    /**
     * @return whether any registered resolver, not only the newest, resolves
     *         {@code type}'s binary name to {@code type} itself
     */
    static boolean anyResolvesTo(Class<?> type) {
        String typeName = type.getName();
        if (!isResolvableName(typeName)) {
            return false;
        }
        for (Registration registration : published()) {
            if (registration.resolve(typeName) == type) {
                return true;
            }
        }
        return false;
    }

    private static List<Registration> published() {
        return NamedComponentRegistry.exclusively(() -> newestFirst);
    }

    private static boolean isResolvableName(String typeName) {
        return typeName != null && typeName.indexOf('.') >= 0
                && !typeName.startsWith(DescriptorTrust.CORE_PACKAGE_PREFIX);
    }

    private record Registration(Object owner, TypeResolver resolver) {

        Class<?> resolve(String typeName) {
            Optional<Class<?>> resolved;
            try {
                resolved = resolver.resolve(typeName);
            } catch (LinkageError ex) {
                throw new IllegalStateException("Registered TypeResolver failed to load " + typeName, ex);
            }
            if (resolved == null || resolved.isEmpty() || !resolved.get().getName().equals(typeName)) {
                return null;
            }
            return resolved.get();
        }
    }
}
