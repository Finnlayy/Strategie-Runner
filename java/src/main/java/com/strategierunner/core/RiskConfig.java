package com.strategierunner.core;

/**
 * Risk / position-sizing configuration shared by the converted strategies.
 *
 * <p>Mirrors the Pine {@code f_calcQty} sizing used across the Quantum family:
 * risk a fixed percentage of equity per trade, cap the notional by margin
 * (leverage) and by absolute min/max notional bounds.</p>
 */
public record RiskConfig(
        double equity,
        double riskPerTradePct,
        double leverage,
        double maxMarginPct,
        double minPositionUsdt,
        double maxPositionUsdt) {

    public RiskConfig {
        if (equity <= 0) throw new IllegalArgumentException("equity <= 0");
        if (riskPerTradePct <= 0) throw new IllegalArgumentException("riskPerTradePct <= 0");
        if (leverage < 1) throw new IllegalArgumentException("leverage < 1");
        if (maxMarginPct <= 0 || maxMarginPct > 100) throw new IllegalArgumentException("maxMarginPct out of (0, 100]");
        if (minPositionUsdt < 0) throw new IllegalArgumentException("minPositionUsdt < 0");
        if (maxPositionUsdt <= 0) throw new IllegalArgumentException("maxPositionUsdt <= 0");
    }

    /**
     * Quantity for a trade whose stop is {@code stopDistance} price units away
     * from the reference entry price, following the Pine formula:
     * notional = min(riskCash / stopDistancePct, marginCap * leverage,
     * maxNotional), floored at minNotional.
     */
    public double quantityFor(double entryRef, double stopDistance) {
        if (entryRef <= 0 || stopDistance <= 0) {
            return 0.0;
        }
        double stopDistancePct = stopDistance / entryRef;
        double riskCash = equity * (riskPerTradePct / 100.0);
        double notionalByRisk = riskCash / stopDistancePct;
        double maxNotionalByMargin = equity * (maxMarginPct / 100.0) * leverage;
        double notional = Math.min(notionalByRisk, maxNotionalByMargin);
        notional = Math.min(notional, maxPositionUsdt);
        notional = Math.max(notional, minPositionUsdt);
        return notional / entryRef;
    }
}
