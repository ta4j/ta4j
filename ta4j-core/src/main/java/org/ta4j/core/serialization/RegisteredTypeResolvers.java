/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.serialization;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

final class RegisteredTypeResolvers {

    private static final List<Registration> REGISTRATIONS = new CopyOnWriteArrayList<>();

    private RegisteredTypeResolvers() {
    }

    static synchronized void register(Object owner, TypeResolver resolver) {
        REGISTRATIONS.add(
                new Registration(Objects.requireNonNull(owner, "owner"), Objects.requireNonNull(resolver, "resolver")));
    }

    static synchronized int unregisterAll(Object owner) {
        Objects.requireNonNull(owner, "owner");
        int before = REGISTRATIONS.size();
        REGISTRATIONS.removeIf(registration -> owner.equals(registration.owner()));
        return before - REGISTRATIONS.size();
    }

    /**
     * @return the newest registered resolution of {@code typeName} assignable to
     *         {@code expectedType}, or {@code null}; simple and ta4j names never
     *         reach resolvers, so a resolver cannot alias a built-in type
     */
    static <T> Class<? extends T> resolve(String typeName, Class<T> expectedType) {
        if (typeName == null || typeName.indexOf('.') < 0 || typeName.startsWith(DescriptorTrust.CORE_PACKAGE_PREFIX)) {
            return null;
        }
        List<Registration> snapshot = List.copyOf(REGISTRATIONS);
        for (int i = snapshot.size() - 1; i >= 0; i--) {
            Optional<Class<?>> resolved = snapshot.get(i).resolver().resolve(typeName);
            if (resolved != null && resolved.isPresent() && expectedType.isAssignableFrom(resolved.get())) {
                return resolved.get().asSubclass(expectedType);
            }
        }
        return null;
    }

    private record Registration(Object owner, TypeResolver resolver) {
    }
}
