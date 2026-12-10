/*
 * SPDX-License-Identifier: MIT
 */
package org.ta4j.core.indicators.lppl;

/**
 * Direction of a qualified LPPLS bubble fit, separated by the sign of the
 * power-law loading {@code B}.
 *
 * @since 0.30.2
 */
public enum LPPLSBubble {

    /**
     * Super-exponential growth toward a blow-off top ({@code B < 0}). Relevant to
     * long positions.
     */
    POSITIVE,

    /**
     * Super-exponential decline toward a capitulation bottom ({@code B > 0}).
     * Relevant to short positions.
     */
    NEGATIVE
}
