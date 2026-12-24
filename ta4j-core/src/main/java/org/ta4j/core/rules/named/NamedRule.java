/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.rules.named;

import org.ta4j.core.BarSeries;
import org.ta4j.core.Rule;
import org.ta4j.core.TradingRecord;
import org.ta4j.core.named.internal.NamedComponentRegistry;
import org.ta4j.core.rules.AbstractRule;

import java.util.List;
import java.util.Optional;

/**
 * Base class for rules that can be reconstructed from compact name tokens.
 *
 * <p>
 * Named rules follow the same compact-label convention as
 * {@code NamedStrategy}: the label starts with the simple class name followed
 * by underscore-delimited constructor parameters. The label is fixed for the
 * lifetime of the rule and is used as the canonical rule name in logs, JSON,
 * and CLI inputs.
 * </p>
 *
 * <p>
 * Implementations must provide a {@code (BarSeries, String...)} constructor
 * that parses the compact label parameters and delegates to a strongly typed
 * constructor. The strongly typed constructor validates its arguments while
 * computing the parameters it passes to {@link #NamedRule(Class, String...)},
 * so invalid input is rejected before the rule exists. Implementations must
 * also register their concrete type in a static initializer with
 * {@link #registerImplementation(Class)}.
 * </p>
 *
 * <p>
 * Unlike {@code NamedStrategy}, named rules serialize as their concrete rule
 * type while preserving the compact label as the rule name. This keeps rule
 * serialization compatible with the existing rule descriptor format.
 * </p>
 *
 * <p>
 * Registry bookkeeping (package scanning, class loading, registration, and
 * label handling) is shared with named strategies through
 * {@link NamedComponentRegistry}.
 * </p>
 *
 * @since 0.29.1
 */
public abstract class NamedRule extends AbstractRule {

    private static final NamedComponentRegistry<NamedRule> REGISTRY = new NamedComponentRegistry<>(NamedRule.class,
            "rule", "NamedRule", NamedRule.class, "org.ta4j.core.rules.named");

    private final String label;

    /**
     * Creates a named rule labelled by its concrete type and parameters, for
     * example {@code RsiThresholdRule_BELOW_14_30}.
     *
     * <p>
     * The label is built and validated before the superclass constructor runs, so
     * an invalid label is rejected before any rule instance exists and never leaves
     * a partially initialized rule behind.
     * </p>
     *
     * @param type       the concrete rule class; its simple name prefixes the label
     *                   so {@link #lookup(String)} rebuilds the same type
     * @param parameters constructor parameters encoded as label tokens
     * @throws NullPointerException     if {@code type} or a parameter is null
     * @throws IllegalArgumentException if {@code type} is anonymous, or if its
     *                                  simple name or a parameter contains the
     *                                  underscore label delimiter
     * @since 0.29.1
     */
    protected NamedRule(Class<? extends NamedRule> type, String... parameters) {
        this.label = buildLabel(type, parameters);
        super();
    }

    /**
     * Ensures core packages have been scanned and registers any discovered named
     * rules. Concurrent initialization calls wait for an in-progress scan to finish
     * before returning.
     *
     * @param basePackages optional extra packages to scan
     * @since 0.29.1
     */
    public static void initializeRegistry(String... basePackages) {
        REGISTRY.initializeRegistry(basePackages);
    }

    /**
     * Registers a named rule implementation. Ignored for classes of a loader whose
     * providers are or were registered; register those with an owner.
     *
     * @param type named rule subtype
     * @throws IllegalArgumentException when the type name cannot form a valid
     *                                  compact label
     * @since 0.29.1
     */
    public static void registerImplementation(Class<? extends NamedRule> type) {
        REGISTRY.registerImplementation(type);
    }

    /**
     * Registers a named rule implementation on behalf of {@code owner}, so that
     * {@link #unregisterAll(Object)} can later remove it, for example when a plugin
     * and its class loader are unloaded. The type may shadow a rule another owner
     * registered under the same simple name, never one registered without an owner.
     * A registration of {@code type} without an owner is taken over by
     * {@code owner}. To register a whole plugin, prefer
     * {@link org.ta4j.core.serialization.PluginRegistration}.
     *
     * @param owner token identifying the registering group, compared with
     *              {@link Object#equals(Object)}
     * @param type  named rule subtype
     * @throws IllegalArgumentException when the type name cannot form a valid
     *                                  compact label
     * @throws IllegalStateException    when the simple name is already registered
     *                                  without an owner, or by {@code owner}, for a
     *                                  different class
     * @since 0.31.2
     */
    public static void registerImplementation(Object owner, Class<? extends NamedRule> type) {
        REGISTRY.registerImplementations(owner, List.of(type));
    }

    /**
     * Registers, on behalf of {@code owner}, the rules listed by every
     * {@link NamedRuleProvider} that {@code loader} itself defines. Providers
     * visible only through a parent loader are ignored, so passing a plugin's
     * loader registers that plugin's rules alone. Every listed rule must be defined
     * by {@code loader} too. On failure nothing is registered.
     *
     * @param owner  token identifying the registering group, compared with
     *               {@link Object#equals(Object)}
     * @param loader class loader whose providers are used
     * @return the registered rule types, in provider order
     * @throws IllegalArgumentException            when a type name cannot form a
     *                                             valid compact label, or a listed
     *                                             rule is defined by another loader
     * @throws IllegalStateException               when a simple name conflicts, as
     *                                             for
     *                                             {@link #registerImplementation(Object, Class)}
     * @throws java.util.ServiceConfigurationError when a provider cannot be loaded
     *                                             or instantiated
     * @since 0.31.2
     */
    public static List<Class<? extends NamedRule>> registerProviders(Object owner, ClassLoader loader) {
        return REGISTRY.registerProviders(owner, loader, NamedRuleProvider.class, NamedRuleProvider::namedRules);
    }

    /**
     * Removes every named rule registered on behalf of {@code owner}.
     *
     * @param owner token passed to {@link #registerImplementation(Object, Class)}
     *              or {@link #registerProviders(Object, ClassLoader)}
     * @return number of registrations removed
     * @since 0.31.2
     */
    public static int unregisterAll(Object owner) {
        return REGISTRY.unregisterAll(owner);
    }

    /**
     * Unregisters a named rule implementation. This is primarily intended for
     * tests.
     *
     * @param type named rule subtype
     * @return {@code true} when the rule was removed
     * @since 0.29.1
     */
    public static boolean unregisterImplementation(Class<? extends NamedRule> type) {
        return REGISTRY.unregisterImplementation(type);
    }

    /**
     * Resolves a registered named rule type, initializing the default registry
     * first so rules registered through the default package scan are visible to a
     * plain lookup.
     *
     * @param simpleName simple class name
     * @return optional containing the registered type
     * @since 0.29.1
     */
    public static Optional<Class<? extends NamedRule>> lookup(String simpleName) {
        return REGISTRY.lookup(simpleName);
    }

    /**
     * Builds a compact label using the simple class name and optional parameters.
     *
     * @param type       concrete named rule type
     * @param parameters constructor parameters encoded as strings
     * @return compact rule label
     * @throws IllegalArgumentException when the rule type is anonymous or has a
     *                                  blank simple name, or when the rule type or
     *                                  a parameter contains the underscore label
     *                                  delimiter
     * @since 0.29.1
     */
    public static String buildLabel(Class<? extends NamedRule> type, String... parameters) {
        return REGISTRY.buildLabel(type, parameters);
    }

    /**
     * Splits a compact label into the simple class name and parameter tokens.
     *
     * @param label serialized label
     * @return immutable token list
     * @since 0.29.1
     */
    public static List<String> splitLabel(String label) {
        return REGISTRY.splitLabel(label);
    }

    /**
     * Resolves a registered named rule type or throws a descriptive error.
     *
     * @param simpleName named rule simple class name
     * @return registered type
     * @since 0.29.1
     */
    public static Class<? extends NamedRule> requireRegistered(String simpleName) {
        return REGISTRY.requireRegistered(simpleName);
    }

    /**
     * Rebuilds a named rule from its compact label, the inverse of
     * {@link #getName()}.
     *
     * <pre>{@code
     * Rule rule = NamedRule.fromLabel(series, "RsiThresholdRule_BELOW_14_30");
     * }</pre>
     *
     * <p>
     * The rule type must be registered (see {@link #registerImplementation(Class)}
     * and {@link #initializeRegistry(String...)}); the label parameters are passed
     * to its {@code (BarSeries, String...)} constructor.
     * </p>
     *
     * @param series bar series the rule evaluates
     * @param label  compact rule label
     * @return the rebuilt rule
     * @throws NullPointerException     if {@code series} or {@code label} is null
     * @throws IllegalArgumentException if the label is blank, names an unregistered
     *                                  rule, or carries parameters the rule rejects
     * @throws IllegalStateException    if the rule type has no accessible
     *                                  {@code (BarSeries, String...)} constructor
     * @since 0.29.1
     */
    public static NamedRule fromLabel(BarSeries series, String label) {
        return REGISTRY.fromLabel(series, label);
    }

    /**
     * Restores the default-scan baseline for tests: clears the scanned-package set
     * and the initialized flag so the next {@link #initializeRegistry(String...)}
     * or default lookup re-scans. Registered implementations are not removed.
     */
    static void resetRegistryStateForTests() {
        REGISTRY.resetScanState();
    }

    /**
     * Rejects renames, because the label is what
     * {@link #fromLabel(BarSeries, String)} rebuilds the rule from. Setting the
     * current label again is allowed, so descriptors that restore a rule's name
     * keep working.
     *
     * @param name the rule's current label
     * @throws UnsupportedOperationException if {@code name} differs from the label
     * @since 0.29.1
     */
    @Override
    public final void setName(String name) {
        if (!label.equals(name)) {
            throw new UnsupportedOperationException(
                    "Named rule labels are fixed: cannot rename '" + label + "' to '" + name + "'");
        }
    }

    /**
     * Returns the compact reconstruction label.
     *
     * @return compact rule label
     * @since 0.29.1
     */
    @Override
    public final String getName() {
        return label;
    }

    /**
     * Indicates that named rules always expose their compact label as a custom
     * name.
     *
     * @return always {@code true}
     * @since 0.29.1
     */
    @Override
    public boolean hasCustomName() {
        return true;
    }

    /**
     * Returns the compact reconstruction label as the default name.
     *
     * @return compact rule label
     * @since 0.29.1
     */
    @Override
    protected final String createDefaultName() {
        return label;
    }

    /**
     * Returns the compact reconstruction label as the trace display name so
     * named-rule evaluations are logged under their label rather than the concrete
     * implementation class.
     *
     * @return compact rule label used in trace logs
     * @since 0.29.1
     */
    @Override
    protected final String getTraceDisplayName() {
        return label;
    }

    /**
     * Evaluates the delegate rule as a trace child and traces the outer named-rule
     * result under the compact label.
     *
     * @param delegateRule  delegate rule performing the actual condition check
     * @param index         the bar index
     * @param tradingRecord trading history
     * @return true if the delegate rule is satisfied
     * @since 0.29.1
     */
    protected final boolean evaluateDelegate(Rule delegateRule, int index, TradingRecord tradingRecord) {
        boolean satisfied = evaluateChildRule(delegateRule, "delegate", index, tradingRecord);
        traceIsSatisfied(index, satisfied);
        return satisfied;
    }
}
