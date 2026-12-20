package com.strategierunner.strategies;

import com.strategierunner.core.Candle;
import com.strategierunner.indicators.Atr;
import com.strategierunner.indicators.Pivots;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Higher-timeframe Smart-Money-Structure engine (Pine {@code f_htfSmc} equivalent).
 *
 * <p>Fed with closed HTF bars in chronological order. Maintains confirmed swing
 * pivots, displacement-based BOS/CHoCH events, structure bias and order-block
 * candidates (last opposite candle before a BOS). All outputs are causal: a
 * pivot is only known {@code swingLen} HTF bars after it formed.</p>
 *
 * <p>The engine is fed via {@link #onHtfBarClose(Candle)}; the consuming
 * strategy snapshots {@link #state()} per primary bar to reproduce the Pine
 * {@code request.security(..., lookahead_off)} + {@code [1]} shift.</p>
 */
public final class HtfSmcEngine {

    /** Immutable SMC snapshot after one closed HTF bar. */
    public record HtfState(
            double open,
            double high,
            double low,
            double close,
            double volume,
            double atr,
            long timeMillis,
            double swingHigh,
            double swingLow,
            int bias,
            boolean bullBos,
            boolean bearBos,
            boolean bullChoch,
            boolean bearChoch,
            double bullObTop,
            double bullObBot,
            long bullObTimeMillis,
            double bearObTop,
            double bearObBot,
            long bearObTimeMillis) {

        public static HtfState empty() {
            return new HtfState(Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, 0, Double.NaN, Double.NaN, 0,
                    false, false, false, false,
                    Double.NaN, Double.NaN, 0, Double.NaN, Double.NaN, 0);
        }
    }

    private final int swingLen;
    private final int obSearchBars;
    private final double displacementAtrMult;
    private final boolean bodyOb;

    private final Atr atr;
    private final Pivots pivots;
    private final Deque<Candle> history = new ArrayDeque<>();

    private double lastSwingHigh = Double.NaN;
    private double lastSwingLow = Double.NaN;
    private int bias;
    private HtfState state = HtfState.empty();

    public HtfSmcEngine(int swingLen, int obSearchBars, double displacementAtrMult, int atrLen, boolean bodyOb) {
        this.swingLen = swingLen;
        this.obSearchBars = obSearchBars;
        this.displacementAtrMult = displacementAtrMult;
        this.bodyOb = bodyOb;
        this.atr = new Atr(atrLen);
        this.pivots = new Pivots(swingLen, swingLen);
    }

    /** Feed one closed HTF bar; updates {@link #state()}. */
    public void onHtfBarClose(Candle bar) {
        if (bar == null || !bar.isClosed()) {
            return;
        }
        atr.update(bar);
        pivots.update(bar);

        if (!Double.isNaN(pivots.pivotHigh())) {
            lastSwingHigh = pivots.pivotHigh();
        }
        if (!Double.isNaN(pivots.pivotLow())) {
            lastSwingLow = pivots.pivotLow();
        }

        Candle prev = history.peekLast();
        double body = bar.body();
        boolean displacementUp = bar.isBullish() && body >= atr.value() * displacementAtrMult
                && prev != null && bar.close() > prev.high();
        boolean displacementDn = !bar.isBullish() && body >= atr.value() * displacementAtrMult
                && prev != null && bar.close() < prev.low();

        int priorBias = bias;
        boolean bullBos = !Double.isNaN(lastSwingHigh) && prev != null
                && bar.close() > lastSwingHigh && prev.close() <= lastSwingHigh && displacementUp;
        boolean bearBos = !Double.isNaN(lastSwingLow) && prev != null
                && bar.close() < lastSwingLow && prev.close() >= lastSwingLow && displacementDn;
        boolean bullChoch = bullBos && priorBias == -1;
        boolean bearChoch = bearBos && priorBias == 1;

        if (bullBos) {
            bias = 1;
        } else if (bearBos) {
            bias = -1;
        }

        double bullObTop = Double.NaN;
        double bullObBot = Double.NaN;
        long bullObTime = 0;
        double bearObTop = Double.NaN;
        double bearObBot = Double.NaN;
        long bearObTime = 0;

        if (bullBos) {
            Candle[] hist = history.toArray(new Candle[0]);
            for (int i = 1; i <= obSearchBars && i <= hist.length; i++) {
                Candle c = hist[hist.length - i];
                if (!c.isBullish()) {
                    bullObTop = bodyOb ? c.open() : c.high();
                    bullObBot = bodyOb ? c.close() : c.low();
                    bullObTime = c.openTimeMillis();
                    break;
                }
            }
        }
        if (bearBos) {
            Candle[] hist = history.toArray(new Candle[0]);
            for (int i = 1; i <= obSearchBars && i <= hist.length; i++) {
                Candle c = hist[hist.length - i];
                if (c.isBullish()) {
                    bearObTop = bodyOb ? c.close() : c.high();
                    bearObBot = bodyOb ? c.open() : c.low();
                    bearObTime = c.openTimeMillis();
                    break;
                }
            }
        }

        state = new HtfState(bar.open(), bar.high(), bar.low(), bar.close(), bar.volume(),
                atr.value(), bar.openTimeMillis(), lastSwingHigh, lastSwingLow, bias,
                bullBos, bearBos, bullChoch, bearChoch,
                bullObTop, bullObBot, bullObTime, bearObTop, bearObBot, bearObTime);

        history.addLast(bar);
        while (history.size() > obSearchBars + 2) {
            history.removeFirst();
        }
    }

    /** Latest SMC state (after the most recently fed HTF bar). */
    public HtfState state() {
        return state;
    }

    public void reset() {
        atr.reset();
        pivots.reset();
        history.clear();
        lastSwingHigh = Double.NaN;
        lastSwingLow = Double.NaN;
        bias = 0;
        state = HtfState.empty();
    }
}
