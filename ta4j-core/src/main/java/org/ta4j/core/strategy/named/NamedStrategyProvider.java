/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.strategy.named;

import java.util.Collection;

/**
 * Service provider interface through which a jar lists its
 * {@link NamedStrategy} implementations without a package scan.
 * <p>
 * Declare an implementation in
 * {@code META-INF/services/org.ta4j.core.strategy.named.NamedStrategyProvider}
 * and register its strategies with
 * {@link NamedStrategy#registerProviders(Object, ClassLoader)}. Returning class
 * literals does not initialize the strategy classes.
 *
 * @since 0.30.2
 */
public interface NamedStrategyProvider {

    /**
     * @return the named strategy types this provider contributes
     * @since 0.30.2
     */
    Collection<Class<? extends NamedStrategy>> namedStrategies();
}
