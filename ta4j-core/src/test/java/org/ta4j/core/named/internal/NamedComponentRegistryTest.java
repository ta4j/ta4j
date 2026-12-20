/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.named.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.ta4j.core.mocks.MockPlugins;
import org.ta4j.core.named.conflict.ConflictingStrategies;
import org.ta4j.core.strategy.named.NamedStrategy;
import org.ta4j.core.strategy.named.NamedStrategyFixture;

class NamedComponentRegistryTest {

    private static final Object OWNER = new Object();

    private static final String CONFLICT_PACKAGE = "org.ta4j.core.named.conflict";

    @Test
    public void failedPackageScanLeavesNoConflictingRegistrationOnRetry() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThrows(IllegalStateException.class, () -> registry.initializeRegistry(CONFLICT_PACKAGE));

            assertFalse(registry.lookup("ConflictingStrategy").isPresent());
            assertThrows(IllegalArgumentException.class, () -> registry.requireRegistered("ConflictingStrategy"));
        }
    }

    @Test
    public void failedPackageScanPreservesExplicitRegistrationsAndAllowsRecovery() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        registry.registerImplementation(ConflictingStrategies.First.ConflictingStrategy.class);

        assertThrows(IllegalStateException.class, () -> registry.initializeRegistry(CONFLICT_PACKAGE));

        assertEquals(ConflictingStrategies.First.ConflictingStrategy.class,
                registry.requireRegistered("ConflictingStrategy"));
        assertTrue(registry.unregisterImplementation(ConflictingStrategies.First.ConflictingStrategy.class));
        assertFalse(registry.lookup("ConflictingStrategy").isPresent());
        registry.registerImplementation(ConflictingStrategies.Second.ConflictingStrategy.class);
        assertEquals(ConflictingStrategies.Second.ConflictingStrategy.class,
                registry.requireRegistered("ConflictingStrategy"));
    }

    @Test
    public void failedPackageScanRetainsPreviouslySuccessfulPackages() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();

        assertThrows(IllegalStateException.class,
                () -> registry.initializeRegistry("org.ta4j.core.strategy.named", CONFLICT_PACKAGE));

        assertTrue(registry.lookup("ScanOnlyStrategyProbe").isPresent());
        assertFalse(registry.lookup("ConflictingStrategy").isPresent());
        registry.resetScanState();
        assertThrows(IllegalStateException.class, () -> registry.initializeRegistry(CONFLICT_PACKAGE));
        assertTrue(registry.lookup("ScanOnlyStrategyProbe").isPresent());
        assertFalse(registry.lookup("ConflictingStrategy").isPresent());
    }

    @Test
    public void failedJarScanLeavesNoConflictingRegistration(@TempDir Path tempDir) throws Exception {
        String packagePath = CONFLICT_PACKAGE.replace('.', '/');
        Path jar = tempDir.resolve("conflicting-components.jar");
        try (JarOutputStream archive = new JarOutputStream(Files.newOutputStream(jar))) {
            archive.putNextEntry(new JarEntry(packagePath + '/'));
            archive.closeEntry();
            for (Class<?> type : List.of(ConflictingStrategies.First.ConflictingStrategy.class,
                    ConflictingStrategies.Second.ConflictingStrategy.class)) {
                String resource = type.getName().replace('.', '/') + ".class";
                archive.putNextEntry(new JarEntry(resource));
                try (InputStream bytecode = type.getResourceAsStream('/' + resource)) {
                    assertNotNull(bytecode, resource);
                    bytecode.transferTo(archive);
                }
                archive.closeEntry();
            }
        }
        URL packageUrl = URI.create("jar:" + jar.toUri() + "!/" + packagePath).toURL();
        ClassLoader jarLoader = new ClassLoader(NamedStrategy.class.getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                return name.equals(packagePath) ? Collections.enumeration(List.of(packageUrl))
                        : super.getResources(name);
            }
        };
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(jarLoader);
            NamedComponentRegistry<NamedStrategy> registry = newRegistry();

            assertThrows(IllegalStateException.class, () -> registry.initializeRegistry(CONFLICT_PACKAGE));

            assertFalse(registry.lookup("ConflictingStrategy").isPresent());
            assertThrows(IllegalArgumentException.class, () -> registry.requireRegistered("ConflictingStrategy"));
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    @Test
    public void ownedRegistrationsShadowEarlierOwnersAndUnregisterByOwner() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        registry.registerImplementations("v1", List.of(ConflictingStrategies.First.ConflictingStrategy.class));
        registry.registerImplementations("v2", List.of(ConflictingStrategies.Second.ConflictingStrategy.class));
        registry.registerImplementation(ConflictingStrategies.First.ConflictingStrategy.class);

        assertEquals(ConflictingStrategies.Second.ConflictingStrategy.class,
                registry.requireRegistered("ConflictingStrategy"));
        assertEquals(1, registry.unregisterAll("v2"));
        assertEquals(ConflictingStrategies.First.ConflictingStrategy.class,
                registry.requireRegistered("ConflictingStrategy"));
        assertEquals(1, registry.unregisterAll("v1"));
        assertFalse(registry.lookup("ConflictingStrategy").isPresent());
        assertEquals(0, registry.unregisterAll("v1"));
    }

    @Test
    public void constructionAfterOwnerUnregistersDoesNotRestoreTheType() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        registry.registerImplementations("v1", List.of(ConflictingStrategies.First.ConflictingStrategy.class));
        registry.unregisterAll("v1");

        registry.registerImplementation(ConflictingStrategies.First.ConflictingStrategy.class);
        registry.registerImplementations("v2", List.of(ConflictingStrategies.Second.ConflictingStrategy.class));

        assertEquals(ConflictingStrategies.Second.ConflictingStrategy.class,
                registry.requireRegistered("ConflictingStrategy"));
        assertEquals(1, registry.unregisterAll("v2"));
        assertFalse(registry.lookup("ConflictingStrategy").isPresent());
    }

    @Test
    public void ownedRegistrationNeverShadowsAnUnownedOne() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        registry.registerImplementation(ConflictingStrategies.First.ConflictingStrategy.class);

        assertThrows(IllegalStateException.class, () -> registry.registerImplementations("plugin",
                List.of(ConflictingStrategies.Second.ConflictingStrategy.class)));
        assertEquals(ConflictingStrategies.First.ConflictingStrategy.class,
                registry.requireRegistered("ConflictingStrategy"));
        assertEquals(0, registry.unregisterAll("plugin"));
    }

    @Test
    public void ownedRegistrationBatchIsAllOrNothing() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();

        assertThrows(IllegalStateException.class,
                () -> registry.registerImplementations("plugin",
                        List.of(ConflictingStrategies.First.ConflictingStrategy.class,
                                ConflictingStrategies.Second.ConflictingStrategy.class)));
        assertFalse(registry.lookup("ConflictingStrategy").isPresent());
    }

    @Test
    public void unownedRegistrationCannotReplaceAnOwnedOne() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        registry.registerImplementations("plugin", List.of(ConflictingStrategies.First.ConflictingStrategy.class));

        assertThrows(IllegalStateException.class,
                () -> registry.registerImplementation(ConflictingStrategies.Second.ConflictingStrategy.class));
        assertTrue(registry.unregisterImplementation(ConflictingStrategies.First.ConflictingStrategy.class));
        assertFalse(registry.lookup("ConflictingStrategy").isPresent());
    }

    @Test
    public void secondPluginVersionRegisteringItselfLeavesTheFirstVersionsOwnedName() throws Exception {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        Class<? extends NamedStrategy> first = MockPlugins.firstVersion()
                .loadClass(MockPlugins.STRATEGY)
                .asSubclass(NamedStrategy.class);
        Class<? extends NamedStrategy> second = MockPlugins.secondVersion()
                .loadClass(MockPlugins.STRATEGY)
                .asSubclass(NamedStrategy.class);
        registry.registerImplementations(MockPlugins.FIRST_OWNER, List.of(first));

        registry.registerImplementation(second);
        registry.registerImplementations(MockPlugins.SECOND_OWNER, List.of(second));

        assertEquals(Optional.of(second), registry.lookup("PluginStrategy"));
        registry.unregisterAll(MockPlugins.SECOND_OWNER);
        assertEquals(Optional.of(first), registry.lookup("PluginStrategy"));
    }

    @Test
    public void failedAtomicActionKeepsTheOrderOfOtherRegistrations() throws Exception {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        registry.registerImplementations("a", List.of(ConflictingStrategies.First.ConflictingStrategy.class));
        registry.registerImplementations("b", List.of(ConflictingStrategies.Second.ConflictingStrategy.class));
        try (URLClassLoader plugin = new URLClassLoader(new URL[0], null)) {
            assertThrows(IllegalStateException.class, () -> NamedComponentRegistry.atomically(OWNER, plugin, () -> {
                registry.unregisterAll("a");
                registry.registerImplementations("a", List.of(ConflictingStrategies.First.ConflictingStrategy.class));
                throw new IllegalStateException("rejected");
            }));
        }

        assertEquals(ConflictingStrategies.First.ConflictingStrategy.class,
                registry.requireRegistered("ConflictingStrategy"));
    }

    @Test
    public void ownedRegistrationTakesOverAnUnownedRegistrationOfTheSameClass() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        registry.registerImplementation(ConflictingStrategies.First.ConflictingStrategy.class);
        registry.registerImplementations("plugin", List.of(ConflictingStrategies.First.ConflictingStrategy.class));

        assertEquals(1, registry.unregisterAll("plugin"));
        assertFalse(registry.lookup("ConflictingStrategy").isPresent());
        registry.registerImplementation(ConflictingStrategies.First.ConflictingStrategy.class);
        assertFalse(registry.lookup("ConflictingStrategy").isPresent());
    }

    @Test
    public void ownedRegistrationLeavesScannedClassesRegistered() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        registry.initializeRegistry("org.ta4j.core.strategy.named");
        registry.registerImplementations("plugin", List.of(NamedStrategyFixture.class));

        registry.unregisterAll("plugin");
        assertEquals(NamedStrategyFixture.class, registry.requireRegistered("NamedStrategyFixture"));
    }

    @Test
    public void scanAfterOwnedRegistrationKeepsTheScannedBaseline() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        registry.registerImplementations("plugin", List.of(NamedStrategyFixture.class));
        registry.initializeRegistry("org.ta4j.core.strategy.named");

        registry.unregisterAll("plugin");
        assertEquals(NamedStrategyFixture.class, registry.requireRegistered("NamedStrategyFixture"));
    }

    @Test
    public void atomicActionLetsOtherThreadsRegisterWhileItRuns() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();

        NamedComponentRegistry.atomically(OWNER, NamedStrategyFixture.class.getClassLoader(),
                () -> CompletableFuture.runAsync(() -> registry.registerImplementation(NamedStrategyFixture.class))
                        .orTimeout(30, TimeUnit.SECONDS)
                        .join());

        assertEquals(Optional.of(NamedStrategyFixture.class), registry.lookup("NamedStrategyFixture"));
    }

    @Test
    public void failedAtomicActionKeepsOwnedClassesFromRegisteringThemselves() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        assertThrows(IllegalStateException.class,
                () -> NamedComponentRegistry.atomically(OWNER, NamedStrategyFixture.class.getClassLoader(), () -> {
                    registry.registerImplementations(OWNER, List.of(NamedStrategyFixture.class));
                    throw new IllegalStateException("rejected");
                }));

        registry.registerImplementation(NamedStrategyFixture.class);

        assertTrue(registry.lookup("NamedStrategyFixture").isEmpty());
    }

    @Test
    public void failedAtomicActionKeepsAnotherOwnersAdoption() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        registry.registerImplementation(NamedStrategyFixture.class);
        Object other = new Object();
        assertThrows(IllegalStateException.class,
                () -> NamedComponentRegistry.atomically(OWNER, NamedStrategyFixture.class.getClassLoader(), () -> {
                    registry.registerImplementations(other, List.of(NamedStrategyFixture.class));
                    throw new IllegalStateException("rejected");
                }));

        registry.unregisterAll(other);

        assertTrue(registry.lookup("NamedStrategyFixture").isEmpty());
    }

    @Test
    public void packageScannedDuringAFailedAtomicActionCanBeScannedAgain() {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        assertThrows(IllegalStateException.class,
                () -> NamedComponentRegistry.atomically(OWNER, NamedStrategyFixture.class.getClassLoader(), () -> {
                    registry.initializeRegistry("org.ta4j.core.strategy.named");
                    throw new IllegalStateException("rejected");
                }));
        assertFalse(registry.lookup("ScanOnlyStrategyProbe").isPresent());

        registry.initializeRegistry("org.ta4j.core.strategy.named");

        assertTrue(registry.lookup("ScanOnlyStrategyProbe").isPresent());
    }

    @Test
    public void defaultScanOfARegistryCreatedDuringAFailedAtomicActionRunsAgain() throws Exception {
        List<NamedComponentRegistry<NamedStrategy>> created = new ArrayList<>();
        assertThrows(IllegalStateException.class,
                () -> NamedComponentRegistry.atomically(OWNER, NamedStrategyFixture.class.getClassLoader(), () -> {
                    NamedComponentRegistry<NamedStrategy> registry = new NamedComponentRegistry<>(NamedStrategy.class,
                            "strategy", "NamedStrategy", NamedStrategy.class, "org.ta4j.core.strategy.named");
                    created.add(registry);
                    assertTrue(registry.lookup("ScanOnlyStrategyProbe").isPresent());
                    throw new IllegalStateException("rejected");
                }));

        Class<? extends NamedStrategy> probe = Class
                .forName("org.ta4j.core.strategy.named.NamedStrategyTest$ScanOnlyStrategyProbe")
                .asSubclass(NamedStrategy.class);
        assertFalse(created.getFirst().unregisterImplementation(probe));
        assertTrue(created.getFirst().lookup("ScanOnlyStrategyProbe").isPresent());
    }

    @Test
    public void failedAtomicActionClearsRegistriesCreatedDuringIt() {
        List<NamedComponentRegistry<NamedStrategy>> created = new ArrayList<>();
        assertThrows(IllegalStateException.class,
                () -> NamedComponentRegistry.atomically(OWNER, NamedStrategyFixture.class.getClassLoader(), () -> {
                    NamedComponentRegistry<NamedStrategy> registry = newRegistry();
                    registry.registerImplementation(NamedStrategyFixture.class);
                    created.add(registry);
                    throw new IllegalStateException("rejected");
                }));

        assertTrue(created.getFirst().lookup("NamedStrategyFixture").isEmpty());
    }

    @Test
    public void failedAtomicActionKeepsRegistrationsOfOtherLoadersClasses() throws Exception {
        NamedComponentRegistry<NamedStrategy> registry = newRegistry();
        try (URLClassLoader plugin = new URLClassLoader(new URL[0], null)) {
            assertThrows(IllegalStateException.class, () -> NamedComponentRegistry.atomically(OWNER, plugin, () -> {
                registry.registerImplementation(NamedStrategyFixture.class);
                throw new IllegalStateException("rejected");
            }));
        }

        assertEquals(Optional.of(NamedStrategyFixture.class), registry.lookup("NamedStrategyFixture"));
    }

    private static NamedComponentRegistry<NamedStrategy> newRegistry() {
        return new NamedComponentRegistry<>(NamedStrategy.class, "strategy", "NamedStrategy", NamedStrategy.class);
    }
}
