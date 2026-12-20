package com.strategierunner.core;

/**
 * An order intent emitted by a {@link TradingStrategy} on a closed bar.
 *
 * <p>Execution contract (deterministic, zero-repainting):</p>
 * <ul>
 *   <li>{@link Entry} orders are filled at the <b>open of the next bar</b>.</li>
 *   <li>{@link Exit} orders carry an explicit {@code referencePrice} (stop price for
 *       stop exits, close for signal exits) so the engine can book the fill
 *       deterministically without look-ahead.</li>
 * </ul>
 */
public sealed interface Signal permits Signal.Entry, Signal.Exit {

    enum Side { LONG, SHORT }

    /** Market entry intent; filled at next bar open by the engine. */
    record Entry(Side side, double quantity, String reason) implements Signal {
        public Entry {
            if (quantity <= 0) {
                throw new IllegalArgumentException("quantity must be > 0");
            }
        }
    }

    /**
     * Exit intent.
     *
     * @param quantityFraction fraction of the open position to close, in (0, 1];
     *                         1.0 closes the whole position
     * @param referencePrice   deterministic fill reference (stop price or close)
     * @param reason           human-readable cause, e.g. "SL", "TP1", "Trailing TP"
     */
    record Exit(double quantityFraction, double referencePrice, String reason) implements Signal {
        public Exit {
            if (quantityFraction <= 0 || quantityFraction > 1) {
                throw new IllegalArgumentException("quantityFraction must be in (0, 1]");
            }
        }
    }
}
