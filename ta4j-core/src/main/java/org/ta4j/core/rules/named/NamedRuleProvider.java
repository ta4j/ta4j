/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.rules.named;

import java.util.Collection;

/**
 * Service provider interface through which a jar lists its {@link NamedRule}
 * implementations without a package scan.
 * <p>
 * Declare an implementation in
 * {@code META-INF/services/org.ta4j.core.rules.named.NamedRuleProvider} and
 * register its rules with
 * {@link NamedRule#registerProviders(Object, ClassLoader)} or
 * {@link org.ta4j.core.serialization.PluginRegistration}. Returning class
 * literals does not initialize the rule classes.
 *
 * @since 0.31.2
 */
public interface NamedRuleProvider {

    /**
     * @return the named rule types this provider contributes
     * @since 0.31.2
     */
    Collection<Class<? extends NamedRule>> namedRules();
}
