/*
 * SPDX-License-Identifier: MIT
 */
/**
 * Cycle-analysis indicators.
 *
 * <p>
 * Filters that isolate the cyclic part of a price series, following John F.
 * Ehlers' published methods: {@link SuperSmootherIndicator} removes
 * short-period noise, and {@link RoofingFilterIndicator} also removes the trend
 * so that only cycles inside a chosen period band remain.
 * </p>
 *
 * @since 0.30.2
 */
package org.ta4j.core.indicators.cycles;
