package com.strategierunner.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Base class implementing the deterministic bar-by-bar state machine shared by
 * all converted strategies:
 *
 * <ol>
 *   <li><b>Reconcile</b> a pending entry at the current bar's open
 *       (next-open fill, exactly like the engine books it).</li>
 *   <li><b>Manage</b> the open position (stop-loss / take-profit / trailing
 *       checks against the closed bar's range, gap-aware).</li>
 *   <li><b>Evaluate</b> new entries only when flat and with no pending order.</li>
 * </ol>
 *
 * <p>Fail-closed: unclosed bars are ignored entirely.</p>
 */
public abstract class AbstractBarStrategy implements TradingStrategy {

    protected final CostModel costs;
    protected final RiskConfig risk;
    /** Equity used for sizing and drawdown guards; updated via {@link #setEquity(double)}. */
    protected double equity;

    /** Current position side; {@code null} means flat. */
    protected Signal.Side side;
    /** Open quantity (base units). */
    protected double quantity;
    /** Actual fill price of the open position (next-bar open). */
    protected double entryPrice = Double.NaN;
    /** Active stop-loss price; {@code NaN} means none. */
    protected double stopLoss = Double.NaN;
    /** Active take-profit price; {@code NaN} means none. */
    protected double takeProfit = Double.NaN;

    private Signal.Side pendingSide;
    private double pendingQuantity;
    private double pendingStop = Double.NaN;
    private double pendingTakeProfit = Double.NaN;

    protected AbstractBarStrategy(CostModel costs, RiskConfig risk) {
        this.costs = Objects.requireNonNull(costs, "costs");
        this.risk = Objects.requireNonNull(risk, "risk");
        this.equity = risk.equity();
    }

    /** Update the equity seen by sizing / drawdown logic (called by the engine). */
    public final void setEquity(double equity) {
        if (equity > 0) {
            this.equity = equity;
        }
    }

    @Override
    public final List<Signal> onBarClose(Candle bar) {
        Objects.requireNonNull(bar, "bar");
        if (!bar.isClosed()) {
            return List.of(); // fail-closed: never evaluate unclosed bars
        }
        List<Signal> signals = new ArrayList<>(2);
        beforeBar(bar);
        reconcilePendingEntry(bar);
        if (side != null) {
            onManagePosition(bar, signals);
        }
        if (side == null && pendingSide == null) {
            onEvaluateEntries(bar, signals);
        }
        return signals;
    }

    /**
     * Called once per closed bar before any position or entry logic. Strategies
     * update their indicators and bookkeeping here so that management and entry
     * evaluation see consistent state.
     */
    protected void beforeBar(Candle bar) {
    }

    /** Manage stops / take-profits / trailing for the open position on this closed bar. */
    protected abstract void onManagePosition(Candle bar, List<Signal> signals);

    /** Evaluate entry conditions on this closed bar (only called when flat). */
    protected abstract void onEvaluateEntries(Candle bar, List<Signal> signals);

    /**
     * Hook invoked right after a pending entry is filled at {@code bar.open()}.
     * Strategies use it to derive stops from the actual fill price when no
     * explicit stop was supplied at signal time.
     */
    protected void onEntryFilled(Candle bar) {
    }

    private void reconcilePendingEntry(Candle bar) {
        if (pendingSide == null) {
            return;
        }
        side = pendingSide;
        quantity = pendingQuantity;
        entryPrice = bar.open();
        stopLoss = pendingStop;
        takeProfit = pendingTakeProfit;
        pendingSide = null;
        pendingQuantity = 0;
        pendingStop = Double.NaN;
        pendingTakeProfit = Double.NaN;
        onEntryFilled(bar);
    }

    /** Queue an entry to be filled at the next bar's open. */
    protected final void requestEntry(Signal.Side entrySide, double qty,
                                      double stop, double takeProfitPrice,
                                      List<Signal> signals, String reason) {
        if (qty <= 0) {
            return;
        }
        pendingSide = entrySide;
        pendingQuantity = qty;
        pendingStop = stop;
        pendingTakeProfit = takeProfitPrice;
        signals.add(new Signal.Entry(entrySide, qty, reason));
    }

    /** Queue an entry without explicit stop/take-profit (derived in {@link #onEntryFilled}). */
    protected final void requestEntry(Signal.Side entrySide, double qty,
                                      List<Signal> signals, String reason) {
        requestEntry(entrySide, qty, Double.NaN, Double.NaN, signals, reason);
    }

    /** Emit an exit and update internal position state accordingly. */
    protected final void requestExit(double fraction, double referencePrice,
                                     String reason, List<Signal> signals) {
        signals.add(new Signal.Exit(fraction, referencePrice, reason));
        if (fraction >= 1.0) {
            flatten();
        } else {
            quantity *= (1.0 - fraction);
        }
    }

    protected final void flatten() {
        side = null;
        quantity = 0;
        entryPrice = Double.NaN;
        stopLoss = Double.NaN;
        takeProfit = Double.NaN;
    }

    protected final boolean isFlat() {
        return side == null;
    }

    protected final boolean isLong() {
        return side == Signal.Side.LONG;
    }

    protected final boolean isShort() {
        return side == Signal.Side.SHORT;
    }

    protected final boolean hasPendingEntry() {
        return pendingSide != null;
    }

    /** Unrealized PnL in price points (positive = profit), before costs. */
    protected final double unrealizedPnlPoints(Candle bar) {
        if (side == null) {
            return 0.0;
        }
        return side == Signal.Side.LONG ? bar.close() - entryPrice : entryPrice - bar.close();
    }

    /**
     * Gap-aware stop check against a closed bar.
     *
     * @return fill price if the stop was touched, {@code NaN} otherwise.
     *         If the bar gapped through the stop, the fill is the bar open.
     */
    protected static double stopFillPrice(Signal.Side positionSide, double stop, Candle bar) {
        if (Double.isNaN(stop)) {
            return Double.NaN;
        }
        if (positionSide == Signal.Side.LONG) {
            if (bar.open() <= stop) return bar.open();
            if (bar.low() <= stop) return stop;
        } else {
            if (bar.open() >= stop) return bar.open();
            if (bar.high() >= stop) return stop;
        }
        return Double.NaN;
    }

    /** Gap-aware take-profit check; mirrors {@link #stopFillPrice}. */
    protected static double takeProfitFillPrice(Signal.Side positionSide, double target, Candle bar) {
        if (Double.isNaN(target)) {
            return Double.NaN;
        }
        if (positionSide == Signal.Side.LONG) {
            if (bar.open() >= target) return bar.open();
            if (bar.high() >= target) return target;
        } else {
            if (bar.open() <= target) return bar.open();
            if (bar.low() <= target) return target;
        }
        return Double.NaN;
    }

    /**
     * Conservative intrabar ordering: if both stop and take-profit lie inside the
     * same bar's range, the stop is assumed to hit first (no optimistic fills).
     */
    protected final boolean stopHitBeforeTakeProfit(Candle bar) {
        double stopFill = stopFillPrice(side, stopLoss, bar);
        double tpFill = takeProfitFillPrice(side, takeProfit, bar);
        return !Double.isNaN(stopFill) && (Double.isNaN(tpFill) || stopFill != tpFill || adverseFirst(bar));
    }

    private boolean adverseFirst(Candle bar) {
        // Both levels inside the bar: assume the adverse excursion happened first.
        return true;
    }
}
