/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.named.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.ta4j.core.BarSeries;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Registration and package-scanning support shared by the
 * {@link org.ta4j.core.rules.named.NamedRule} and
 * {@link org.ta4j.core.strategy.named.NamedStrategy} facades.
 *
 * <p>
 * This type is public only because the two facades live in different packages;
 * it is not an extension point. Register, look up, and label components through
 * the facades instead of constructing registries.
 * </p>
 *
 * <p>
 * Each component family owns one registry instance, configured with its
 * component base type, the default packages to scan, and the message nouns used
 * in validation and lookup errors. The registry maps simple class names to
 * concrete component implementations and discovers implementations by scanning
 * packages on the classpath (both directories and JARs). Scanning is lazy: the
 * default packages are scanned once, on first use, under the registry's
 * initialization lock so concurrent initialization calls wait for an
 * in-progress scan instead of racing.
 * </p>
 *
 * <p>
 * Registrations are validated against the compact-label convention: component
 * class names must be non-blank simple names without the underscore delimiter.
 * Scanned classes that fail validation are skipped with a debug log. Two
 * scanned classes sharing a simple name fail the scan with an
 * {@link IllegalStateException}, because a label could otherwise rebuild a
 * different class depending on classpath order. A failed package adds no
 * registrations and is scanned again on the next initialization; registrations
 * from successful packages and explicit registrations are retained.
 * </p>
 *
 * <p>
 * Registrations may carry an owner token so an application can later remove a
 * whole group, for example every class of a plugin, with
 * {@link #unregisterAll(Object)}. A registration with an owner may shadow a
 * simple name another owner registered, so two versions can coexist while one
 * drains; lookups return the most recent registration. It never shadows a
 * registration without an owner (built-in, scanned, or explicitly registered
 * classes). An owner registering a class that is already registered without an
 * owner, other than by a package scan, takes that registration over, so
 * unregistering the owner removes it too.
 * </p>
 *
 * <p>
 * Once a class loader's providers are registered, its classes enter a registry
 * only on behalf of an owner: registrations without one, and package scans,
 * skip them, and earlier registrations without one are removed. A class the
 * plugin does not list therefore cannot register itself and outlive the plugin.
 * </p>
 *
 * @param <T> named component base type owned by this registry
 * @since 0.29.1
 */
public final class NamedComponentRegistry<T> {

    private static final Logger LOGGER = LoggerFactory.getLogger(NamedComponentRegistry.class);
    private static final Object LOCK = new Object();
    private static final ThreadLocal<Batch> CURRENT_BATCH = new ThreadLocal<>();
    // Successful plus running provider registrations per loader, guarded by LOCK.
    private static final Map<ClassLoader, Integer> PROVIDER_LOADERS = new WeakHashMap<>();

    private final Class<T> componentType;
    private final String componentNoun;
    private final String facadeName;
    private final Class<?> loaderFallbackOwner;
    private final String[] defaultScanPackages;

    private final Map<String, List<Registration<T>>> registry = new ConcurrentHashMap<>();
    private final Set<String> scannedPackages = ConcurrentHashMap.newKeySet();
    private final Set<Class<?>> ownedTypes = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Class<?>> scannedTypes = Collections.newSetFromMap(new WeakHashMap<>());
    private final AtomicBoolean defaultPackagesInitialized = new AtomicBoolean();
    private final Object initializationLock = LOCK;

    /**
     * Creates a registry for one named component family.
     *
     * @param componentType       component base type that discovered classes must
     *                            extend
     * @param componentNoun       lowercase noun used in validation, lookup, and
     *                            scan messages (for example {@code "rule"})
     * @param facadeName          simple name of the facade exposing this registry
     *                            (for example {@code "NamedRule"})
     * @param loaderFallbackOwner type whose {@link ClassLoader} is used when the
     *                            thread context class loader is absent
     * @param defaultScanPackages packages scanned lazily on first registry use
     * @since 0.29.1
     */
    public NamedComponentRegistry(Class<T> componentType, String componentNoun, String facadeName,
            Class<?> loaderFallbackOwner, String... defaultScanPackages) {
        this.componentType = Objects.requireNonNull(componentType, "componentType");
        this.componentNoun = Objects.requireNonNull(componentNoun, "componentNoun");
        this.facadeName = Objects.requireNonNull(facadeName, "facadeName");
        this.loaderFallbackOwner = Objects.requireNonNull(loaderFallbackOwner, "loaderFallbackOwner");
        this.defaultScanPackages = Objects.requireNonNull(defaultScanPackages, "defaultScanPackages").clone();
    }

    /**
     * Runs {@code discovery}, collecting what its
     * {@link #registerProviders(Object, ClassLoader, Class, Function)} calls for
     * {@code owner} and {@code loader} find, then registers all of it in one step.
     * Nothing is visible to lookups before every collected type is validated, so on
     * failure nothing is registered, and overlapping calls take effect one after
     * the other in every registry.
     *
     * @param owner     the owner the discovery registers for
     * @param loader    class loader whose providers are registered
     * @param discovery the provider registrations to collect; runs without holding
     *                  the registry lock, so plugin classes can initialize while it
     *                  runs
     * @param publish   further registration made in the same step, after validation
     *                  and before the collected types become visible; when it
     *                  throws, nothing is registered
     * @param <R>       result type
     * @return the discovery's result
     * @since 0.31.2
     */
    public static <R> R registerTogether(Object owner, ClassLoader loader, Supplier<R> discovery, Runnable publish) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(loader, "loader");
        Objects.requireNonNull(discovery, "discovery");
        Objects.requireNonNull(publish, "publish");
        synchronized (LOCK) {
            PROVIDER_LOADERS.merge(loader, 1, Integer::sum);
        }
        boolean registered = false;
        try {
            Batch batch = new Batch(owner, loader, new LinkedHashMap<>());
            Batch enclosing = CURRENT_BATCH.get();
            R result;
            CURRENT_BATCH.set(batch);
            try {
                result = discovery.get();
            } finally {
                if (enclosing == null) {
                    CURRENT_BATCH.remove();
                } else {
                    CURRENT_BATCH.set(enclosing);
                }
            }
            synchronized (LOCK) {
                List<Runnable> publications = batch.typesByRegistry()
                        .entrySet()
                        .stream()
                        .map(staged -> staged.getKey().publication(batch, staged.getValue()))
                        .toList();
                publish.run();
                publications.forEach(Runnable::run);
            }
            registered = true;
            return result;
        } finally {
            if (!registered) {
                synchronized (LOCK) {
                    PROVIDER_LOADERS.computeIfPresent(loader, (key, count) -> count == 1 ? null : count - 1);
                }
            }
        }
    }

    /**
     * Runs {@code action} without any plugin becoming visible or disappearing
     * meanwhile, so readers never see one half registered. The action must not run
     * plugin code, which could wait for a class another thread is initializing.
     *
     * @param action short read or update of registration state
     * @param <R>    result type
     * @return the action's result
     * @since 0.31.2
     */
    public static <R> R exclusively(Supplier<R> action) {
        synchronized (LOCK) {
            return action.get();
        }
    }

    private record Batch(Object owner, ClassLoader loader,
            Map<NamedComponentRegistry<?>, List<Class<?>>> typesByRegistry) {
    }

    private static boolean definedByProviderLoader(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        for (ClassLoader own = NamedComponentRegistry.class.getClassLoader(); own != null; own = own.getParent()) {
            if (own == loader) {
                // ta4j's own loader never unloads before ta4j, and on a flat class path it
                // defines the application's self-registering classes too.
                return false;
            }
        }
        return PROVIDER_LOADERS.containsKey(loader);
    }

    /**
     * Ensures the default packages have been scanned and registers any discovered
     * components, then scans the supplied extra packages. Concurrent initialization
     * calls wait for an in-progress scan to finish before returning.
     *
     * @param basePackages optional extra packages to scan
     * @since 0.29.1
     */
    public void initializeRegistry(String... basePackages) {
        ensureDefaultRegistryInitialized();
        if (basePackages == null || basePackages.length == 0) {
            return;
        }
        scanPackages(basePackages);
    }

    /**
     * Registers a named component implementation. Registering a class that is
     * already registered, with or without an owner, does nothing, as does one that
     * an owner registered before: an instance constructed while its owner
     * unregisters must not restore it without an owner. So does a class whose
     * simple name only owners' classes from other class loaders hold, such as a
     * second plugin version initializing before its owner registers it, and any
     * class of a loader whose providers are or were registered.
     *
     * @param type component subtype
     * @throws IllegalArgumentException when the type name cannot form a valid
     *                                  compact label
     * @throws IllegalStateException    when a different component is already
     *                                  registered under the same simple name
     * @since 0.29.1
     */
    public void registerImplementation(Class<? extends T> type) {
        Objects.requireNonNull(type, "type");
        String key = buildLabel(type);
        synchronized (initializationLock) {
            if (!ownedTypes.contains(type) && !definedByProviderLoader(type)) {
                addUnowned(key, type);
            }
        }
    }

    /**
     * Registers named component implementations on behalf of {@code owner}; on
     * failure nothing is registered. The default packages are scanned first so an
     * owner cannot claim a built-in name. A listed class already registered without
     * an owner, other than by a package scan, is taken over by {@code owner}.
     *
     * @param owner token later passed to {@link #unregisterAll(Object)}, compared
     *              with {@link Object#equals(Object)}
     * @param types component subtypes
     * @throws IllegalArgumentException when a type name cannot form a valid compact
     *                                  label
     * @throws IllegalStateException    when a simple name is already registered
     *                                  without an owner for a different class, or
     *                                  {@code owner} registers two classes under
     *                                  one simple name
     * @since 0.31.2
     */
    public void registerImplementations(Object owner, Collection<? extends Class<? extends T>> types) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(types, "types");
        ensureDefaultRegistryInitialized();
        synchronized (initializationLock) {
            validated(owner, types).run();
        }
    }

    /**
     * Must be called, and its result run, under one hold of the lock.
     */
    private Runnable validated(Object owner, Collection<? extends Class<? extends T>> types) {
        Map<String, List<Registration<T>>> pending = new LinkedHashMap<>();
        for (Class<? extends T> type : types) {
            Objects.requireNonNull(type, "type");
            String key = buildLabel(type);
            List<Registration<T>> entries = pending.computeIfAbsent(key,
                    k -> new ArrayList<>(registry.getOrDefault(k, List.of())));
            boolean alreadyOwned = false;
            Registration<T> adopted = null;
            for (Registration<T> entry : entries) {
                if (entry.type() != type) {
                    if (entry.owner() == null || owner.equals(entry.owner())) {
                        throw conflict(key, entry.type());
                    }
                } else if (owner.equals(entry.owner())) {
                    alreadyOwned = true;
                } else if (entry.owner() == null && !scannedTypes.contains(type)) {
                    adopted = entry;
                }
            }
            if (adopted != null) {
                entries.remove(adopted);
            }
            if (!alreadyOwned) {
                entries.add(new Registration<>(type, owner));
            }
        }
        return () -> {
            pending.forEach((key, entries) -> registry.put(key, List.copyOf(entries)));
            ownedTypes.addAll(types);
        };
    }

    /**
     * Registers, on behalf of {@code owner}, the types listed by every
     * {@code providerType} service that {@code loader} itself defines. Providers
     * visible only through a parent loader are ignored, and every listed type must
     * be defined by {@code loader} too.
     *
     * @param owner        token later passed to {@link #unregisterAll(Object)}
     * @param loader       class loader whose providers are used
     * @param providerType service interface
     * @param listedTypes  extracts the listed types from a provider
     * @param <P>          service interface type
     * @return the registered types, in provider order
     * @throws IllegalArgumentException            when a listed type is defined by
     *                                             another loader or cannot form a
     *                                             valid compact label
     * @throws IllegalStateException               when a simple name conflicts, as
     *                                             for
     *                                             {@link #registerImplementations(Object, Collection)}
     * @throws java.util.ServiceConfigurationError when a provider cannot be loaded
     *                                             or instantiated
     * @since 0.31.2
     */
    public <P> List<Class<? extends T>> registerProviders(Object owner, ClassLoader loader, Class<P> providerType,
            Function<? super P, ? extends Collection<Class<? extends T>>> listedTypes) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(loader, "loader");
        Batch batch = CURRENT_BATCH.get();
        if (batch == null || batch.loader() != loader || !owner.equals(batch.owner())) {
            return registerTogether(owner, loader, () -> registerProviders(owner, loader, providerType, listedTypes),
                    () -> {
                    });
        }
        ensureDefaultRegistryInitialized();
        List<Class<? extends T>> types = ServiceLoader.load(providerType, loader)
                .stream()
                .filter(provider -> provider.type().getClassLoader() == loader)
                .flatMap(provider -> List.copyOf(listedTypes.apply(provider.get())).stream())
                .toList();
        for (Class<? extends T> type : types) {
            if (type.getClassLoader() != loader) {
                throw new IllegalArgumentException("Provider " + componentNoun + " " + type.getName()
                        + " is not defined by the given class loader");
            }
        }
        batch.typesByRegistry().computeIfAbsent(this, key -> new ArrayList<>()).addAll(types);
        return types;
    }

    private Runnable publication(Batch batch, List<Class<?>> staged) {
        List<Class<? extends T>> types = new ArrayList<>();
        staged.forEach(type -> types.add(type.asSubclass(componentType)));
        Runnable publication = validated(batch.owner(), types);
        return () -> {
            publication.run();
            dropUnowned(batch.loader());
        };
    }

    /**
     * Removes every registration made on behalf of {@code owner}. A simple name an
     * earlier owner also registered resolves to that earlier class again.
     *
     * @param owner token passed to
     *              {@link #registerImplementations(Object, Collection)}
     * @return number of registrations removed
     * @since 0.31.2
     */
    public int unregisterAll(Object owner) {
        Objects.requireNonNull(owner, "owner");
        synchronized (initializationLock) {
            int removed = 0;
            for (String key : List.copyOf(registry.keySet())) {
                removed += removeMatching(key, entry -> owner.equals(entry.owner()));
            }
            return removed;
        }
    }

    private void dropUnowned(ClassLoader loader) {
        for (String key : List.copyOf(registry.keySet())) {
            removeMatching(key, entry -> entry.owner() == null && entry.type().getClassLoader() == loader
                    && definedByProviderLoader(entry.type()) && !scannedTypes.contains(entry.type()));
        }
    }

    private void addUnowned(String key, Class<? extends T> type) {
        List<Registration<T>> entries = registry.getOrDefault(key, List.of());
        for (Registration<T> entry : entries) {
            if (entry.type() == type) {
                return;
            }
        }
        if (entries.isEmpty()) {
            registry.put(key, List.of(new Registration<>(type, null)));
        } else if (!entries.stream()
                .allMatch(entry -> entry.owner() != null && entry.type().getClassLoader() != type.getClassLoader())) {
            throw conflict(key, entries.getLast().type());
        }
    }

    private void addScanned(String key, Class<? extends T> type) {
        List<Registration<T>> entries = registry.getOrDefault(key, List.of());
        if (entries.stream().anyMatch(entry -> entry.type() == type && entry.owner() == null)) {
            return;
        }
        List<Registration<T>> withBaseline = new ArrayList<>(entries.size() + 1);
        withBaseline.add(new Registration<>(type, null));
        withBaseline.addAll(entries);
        registry.put(key, List.copyOf(withBaseline));
    }

    private int removeMatching(String key, Predicate<Registration<T>> match) {
        List<Registration<T>> entries = registry.get(key);
        if (entries == null) {
            return 0;
        }
        List<Registration<T>> kept = entries.stream().filter(match.negate()).toList();
        if (kept.isEmpty()) {
            registry.remove(key);
        } else if (kept.size() != entries.size()) {
            registry.put(key, kept);
        }
        return entries.size() - kept.size();
    }

    private void checkConflict(String name, Class<? extends T> existing, Class<? extends T> type) {
        if (existing != null && existing != type) {
            throw conflict(name, existing);
        }
    }

    private IllegalStateException conflict(String name, Class<? extends T> existing) {
        return new IllegalStateException(
                "Named " + componentNoun + " already registered for simple name " + name + ": " + existing.getName());
    }

    /**
     * Unregisters a named component implementation, whatever its owner. This is
     * primarily intended for tests.
     *
     * @param type component subtype to unregister
     * @return {@code true} when the component was removed, {@code false} when a
     *         different class was registered under the same simple name or no
     *         registration existed
     * @since 0.29.1
     */
    public boolean unregisterImplementation(Class<? extends T> type) {
        Objects.requireNonNull(type, "type");
        synchronized (initializationLock) {
            return removeMatching(type.getSimpleName(), entry -> entry.type() == type) > 0;
        }
    }

    /**
     * Resolves a registered named component type, initializing the default registry
     * first so components registered through the default package scan are visible
     * to a plain lookup.
     *
     * @param simpleName simple class name
     * @return optional containing the registered type
     * @since 0.29.1
     */
    public Optional<Class<? extends T>> lookup(String simpleName) {
        if (simpleName == null || simpleName.isBlank()) {
            return Optional.empty();
        }
        ensureDefaultRegistryInitialized();
        List<Registration<T>> entries = exclusively(() -> registry.get(simpleName));
        return entries == null ? Optional.empty() : Optional.of(entries.getLast().type());
    }

    /**
     * Builds a compact label using the simple class name and optional parameters.
     *
     * @param type       concrete component type
     * @param parameters constructor parameters encoded as strings
     * @return compact component label
     * @throws IllegalArgumentException when the component type is anonymous or has
     *                                  a blank simple name, or when the component
     *                                  type or a parameter contains the underscore
     *                                  label delimiter
     * @since 0.29.1
     */
    public String buildLabel(Class<? extends T> type, String... parameters) {
        Objects.requireNonNull(type, "type");
        String simpleName = type.getSimpleName();
        if (simpleName.isBlank()) {
            throw new IllegalArgumentException("Named " + componentNoun
                    + " types must have a non-blank simple name (anonymous classes are not supported): " + type);
        }
        if (simpleName.indexOf('_') >= 0) {
            throw new IllegalArgumentException(
                    "Named " + componentNoun + " class names cannot contain underscores: " + simpleName);
        }
        if (parameters == null || parameters.length == 0) {
            return simpleName;
        }
        for (int i = 0; i < parameters.length; i++) {
            String parameter = Objects.requireNonNull(parameters[i], "parameters[" + i + "]");
            if (parameter.indexOf('_') >= 0) {
                throw new IllegalArgumentException(
                        "Named " + componentNoun + " parameters cannot contain underscores: parameters[" + i + "]");
            }
        }
        return simpleName + '_' + String.join("_", parameters);
    }

    /**
     * Splits a compact label into the simple class name and parameter tokens.
     *
     * @param label serialized label
     * @return immutable token list
     * @throws IllegalArgumentException when the label is blank
     * @since 0.29.1
     */
    public List<String> splitLabel(String label) {
        Objects.requireNonNull(label, "label");
        if (label.isBlank()) {
            throw new IllegalArgumentException("Named " + componentNoun + " label cannot be blank");
        }
        return Collections.unmodifiableList(Arrays.asList(label.split("_", -1)));
    }

    /**
     * Resolves a registered named component type or throws a descriptive error.
     *
     * @param simpleName named component simple class name
     * @return registered type
     * @throws IllegalArgumentException when the simple name is unknown
     * @since 0.29.1
     */
    public Class<? extends T> requireRegistered(String simpleName) {
        ensureDefaultRegistryInitialized();
        return lookup(simpleName).orElseThrow(() -> new IllegalArgumentException(
                "Unknown named " + componentNoun + " '" + simpleName + "'. Ensure it is registered via " + facadeName
                        + ".registerImplementation() or initializeRegistry()."));
    }

    /**
     * Rebuilds a registered component from its compact label by calling the
     * component's {@code (BarSeries, String...)} constructor with the label's
     * parameter tokens.
     *
     * @param series bar series the component is built on
     * @param label  compact label such as {@code RsiThresholdRule_BELOW_14_30}
     * @return the rebuilt component, whose label equals {@code label} when the
     *         constructor encodes its parameters canonically
     * @throws NullPointerException     when {@code series} or {@code label} is null
     * @throws IllegalArgumentException when the label is blank, names an
     *                                  unregistered component, or its parameters
     *                                  are rejected by the component constructor
     * @throws IllegalStateException    when the component has no accessible
     *                                  {@code (BarSeries, String...)} constructor
     *                                  or the constructor fails for another reason
     * @since 0.29.1
     */
    public T fromLabel(BarSeries series, String label) {
        Objects.requireNonNull(series, "series");
        List<String> tokens = splitLabel(label);
        String simpleName = tokens.get(0);
        if (simpleName.isBlank()) {
            throw new IllegalArgumentException(
                    "Named " + componentNoun + " label is missing its class name: label='" + label + "'");
        }
        Class<? extends T> type = requireRegistered(simpleName);
        String[] parameters = tokens.subList(1, tokens.size()).toArray(String[]::new);
        Constructor<? extends T> constructor;
        try {
            constructor = type.getDeclaredConstructor(BarSeries.class, String[].class);
            constructor.setAccessible(true);
        } catch (NoSuchMethodException | RuntimeException ex) {
            throw new IllegalStateException("Named " + componentNoun
                    + " has no accessible (BarSeries, String...) constructor: " + type.getName(), ex);
        }
        try {
            return constructor.newInstance(series, parameters);
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof IllegalArgumentException) {
                throw new IllegalArgumentException(
                        "Invalid named " + componentNoun + " label '" + label + "': " + cause.getMessage(), cause);
            }
            throw new IllegalStateException(
                    "Failed to build named " + componentNoun + " " + type.getName() + " from label '" + label + "'",
                    cause);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(
                    "Failed to build named " + componentNoun + " " + type.getName() + " from label '" + label + "'",
                    ex);
        }
    }

    /**
     * Restores the default-scan baseline: clears the scanned-package set and the
     * initialized flag so the next lookup or initialization call re-scans.
     * Registered implementations are not removed. Primarily intended for tests and
     * environments that redefine the classpath between registry uses.
     *
     * @since 0.29.1
     */
    public void resetScanState() {
        synchronized (initializationLock) {
            scannedPackages.clear();
            defaultPackagesInitialized.set(false);
        }
    }

    private void ensureDefaultRegistryInitialized() {
        if (defaultPackagesInitialized.get()) {
            return;
        }
        synchronized (initializationLock) {
            if (!defaultPackagesInitialized.get()) {
                scanPackages(defaultScanPackages);
                defaultPackagesInitialized.set(true);
            }
        }
    }

    private void scanPackages(String... basePackages) {
        if (basePackages == null || basePackages.length == 0) {
            return;
        }
        synchronized (initializationLock) {
            ClassLoader loader = detectClassLoader();
            for (String basePackage : basePackages) {
                String normalized = normalizePackage(basePackage);
                if (normalized.isEmpty() || !scannedPackages.add(normalized)) {
                    continue;
                }
                try {
                    Map<String, Class<? extends T>> discovered = new LinkedHashMap<>();
                    scanPackage(normalized, loader, discovered);
                    if (discovered.values().removeIf(NamedComponentRegistry::definedByProviderLoader)) {
                        // A failed provider registration makes the skipped classes scannable again.
                        scannedPackages.remove(normalized);
                    }
                    for (Map.Entry<String, Class<? extends T>> entry : discovered.entrySet()) {
                        for (Registration<T> existing : registry.getOrDefault(entry.getKey(), List.of())) {
                            checkConflict(entry.getKey(), existing.type(), entry.getValue());
                        }
                    }
                    discovered.forEach(this::addScanned);
                    scannedTypes.addAll(discovered.values());
                } catch (RuntimeException ex) {
                    scannedPackages.remove(normalized);
                    throw ex;
                }
            }
        }
    }

    private ClassLoader detectClassLoader() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = loaderFallbackOwner.getClassLoader();
        }
        return loader;
    }

    private static String normalizePackage(String basePackage) {
        if (basePackage == null) {
            return "";
        }
        return basePackage.trim().replace('/', '.');
    }

    private void scanPackage(String basePackage, ClassLoader loader, Map<String, Class<? extends T>> discovered) {
        String path = basePackage.replace('.', '/');
        try {
            Enumeration<URL> resources = loader.getResources(path);
            while (resources.hasMoreElements()) {
                URL url = resources.nextElement();
                try {
                    String protocol = url.getProtocol();
                    if ("file".equals(protocol)) {
                        scanDirectory(basePackage, Paths.get(url.toURI()), loader, discovered);
                    } else if ("jar".equals(protocol)) {
                        scanJar(basePackage, url, loader, discovered);
                    }
                } catch (URISyntaxException ex) {
                    LOGGER.debug("Invalid URI while scanning package {}", basePackage, ex);
                } catch (IOException ex) {
                    LOGGER.debug("Failed to scan package {} from {}", basePackage, url, ex);
                }
            }
        } catch (IOException ex) {
            LOGGER.debug("Unable to enumerate resources for package {}", basePackage, ex);
        }
    }

    private void scanDirectory(String basePackage, Path directory, ClassLoader loader,
            Map<String, Class<? extends T>> discovered) throws IOException {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(directory)) {
            stream.filter(path -> Files.isRegularFile(path) && path.getFileName().toString().endsWith(".class"))
                    .forEach(path -> {
                        String className = toClassName(basePackage, directory, path);
                        loadComponent(className, loader, discovered);
                    });
        }
    }

    private static String toClassName(String basePackage, Path root, Path file) {
        Path relative = root.relativize(file);
        String name = relative.toString().replace('/', '.').replace('\\', '.');
        if (name.endsWith(".class")) {
            name = name.substring(0, name.length() - 6);
        }
        if (name.isEmpty()) {
            return basePackage;
        }
        return basePackage + '.' + name;
    }

    private void scanJar(String basePackage, URL packageUrl, ClassLoader loader,
            Map<String, Class<? extends T>> discovered) throws IOException {
        java.net.URLConnection connection = packageUrl.openConnection();
        if (!(connection instanceof JarURLConnection jarConnection)) {
            return;
        }
        jarConnection.setUseCaches(false);
        try (JarFile jarFile = jarConnection.getJarFile()) {
            String packagePath = basePackage.replace('.', '/') + '/';
            Enumeration<JarEntry> entries = jarFile.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (!name.endsWith(".class") || !name.startsWith(packagePath)) {
                    continue;
                }
                String className = name.substring(0, name.length() - 6).replace('/', '.');
                loadComponent(className, loader, discovered);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void loadComponent(String className, ClassLoader loader, Map<String, Class<? extends T>> discovered) {
        if (className == null || className.isBlank()) {
            return;
        }
        try {
            Class<?> candidate = Class.forName(className, false, loader);
            if (candidate == componentType || candidate.isInterface()
                    || Modifier.isAbstract(candidate.getModifiers())) {
                return;
            }
            if (componentType.isAssignableFrom(candidate)) {
                Class<? extends T> type = (Class<? extends T>) candidate;
                String key = buildLabel(type);
                checkConflict(key, discovered.get(key), type);
                discovered.put(key, type);
            }
        } catch (ClassNotFoundException | LinkageError ex) {
            LOGGER.debug("Unable to inspect named {} class {}", componentNoun, className, ex);
        } catch (IllegalArgumentException ex) {
            LOGGER.debug("Skipping invalid named {} class {}", componentNoun, className, ex);
        }
    }

    private record Registration<T>(Class<? extends T> type, Object owner) {
    }
}
