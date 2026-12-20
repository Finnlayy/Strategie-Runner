package com.strategierunner.core;

import java.util.List;

/**
 * Uniform interface for all converted strategies.
 *
 * <p>Contract:</p>
 * <ul>
 *   <li>{@link #onBarClose(Candle)} is called exactly once per <b>closed</b> bar,
 *       in chronological order. Strategies must never evaluate unclosed bars.</li>
 *   <li>Returned {@link Signal.Entry} orders are filled by the engine at the
 *       <b>open of the next bar</b> (deterministic, zero-repainting).</li>
 *   <li>Returned {@link Signal.Exit} orders carry an explicit reference price.</li>
 *   <li>Strategies are stateful and not thread-safe; one instance per backtest run.</li>
 * </ul>
 */
public interface TradingStrategy {

    /** Stable strategy name (Pine title). */
    String name();

    /**
     * Process one closed bar and return the order intents for this bar.
     * Implementations must ignore bars with {@code isClosed == false}.
     */
    List<Signal> onBarClose(Candle bar);

    /** Reset all internal state (indicators, position, counters). */
    default void reset() {
    }
}
