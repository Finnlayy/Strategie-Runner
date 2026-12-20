package com.strategierunner.core;

/**
 * Explicit execution-cost model: taker fee per side plus slippage in basis points.
 *
 * <p>Defaults follow the conversion spec: 0.05 % taker fee per side and 2 bps
 * slippage. The engine applies these on every fill; strategies may use
 * {@link #applySlippage(double, Signal.Side)} when they need a conservative
 * expected fill price for internal bookkeeping.</p>
 */
public record CostModel(double takerFeeRate, double slippageBps) {

    public CostModel {
        if (takerFeeRate < 0) {
            throw new IllegalArgumentException("takerFeeRate < 0");
        }
        if (slippageBps < 0) {
            throw new IllegalArgumentException("slippageBps < 0");
        }
    }

    /** Spec default: 0.05 % taker fee per side, 2 bps slippage. */
    public static CostModel standard() {
        return new CostModel(0.0005, 2.0);
    }

    /** Fee charged on one side of a trade for the given notional. */
    public double feeFor(double notional) {
        return Math.abs(notional) * takerFeeRate;
    }

    /** Round-trip fee for a position of the given notional (entry + exit). */
    public double roundTripFeeFor(double notional) {
        return 2.0 * feeFor(notional);
    }

    /**
     * Conservative fill price after slippage: buys pay up, sells receive less.
     */
    public double applySlippage(double price, Signal.Side side) {
        double bps = slippageBps / 10_000.0;
        return side == Signal.Side.LONG ? price * (1 + bps) : price * (1 - bps);
    }
}
