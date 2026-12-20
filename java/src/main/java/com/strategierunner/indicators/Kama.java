package com.strategierunner.indicators;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Kaufman Adaptive Moving Average (KAMA).
 *
 * <p>ER = |close - close[n]| / Σ|Δclose| over {@code erLength};
 * SC = (ER * (fastSC - slowSC) + slowSC)² with fastSC = 2/(fastLength+1),
 * slowSC = 2/(slowLength+1); KAMA += SC * (close - KAMA).</p>
 */
public final class Kama {

    private final int erLength;
    private final double fastSc;
    private final double slowSc;
    private final Deque<Double> closes = new ArrayDeque<>();
    private double prevClose = Double.NaN;
    private double kama = Double.NaN;

    public Kama(int erLength, int fastLength, int slowLength) {
        if (erLength < 1 || fastLength < 1 || slowLength < 1) {
            throw new IllegalArgumentException("lengths must be >= 1");
        }
        this.erLength = erLength;
        this.fastSc = 2.0 / (fastLength + 1);
        this.slowSc = 2.0 / (slowLength + 1);
    }

    public double update(double close) {
        closes.addLast(close);
        if (closes.size() > erLength + 1) {
            closes.removeFirst();
        }
        if (Double.isNaN(prevClose)) {
            prevClose = close;
            kama = close;
            return kama;
        }
        double efficiencyRatio = 0;
        if (closes.size() > erLength) {
            double change = Math.abs(close - closes.peekFirst());
            double volatility = 0;
            double prev = Double.NaN;
            for (double c : closes) {
                if (!Double.isNaN(prev)) {
                    volatility += Math.abs(c - prev);
                }
                prev = c;
            }
            efficiencyRatio = volatility > 0 ? change / volatility : 0;
        }
        double sc = efficiencyRatio * (fastSc - slowSc) + slowSc;
        sc *= sc;
        kama += sc * (close - kama);
        prevClose = close;
        return kama;
    }

    public double value() {
        return kama;
    }

    public void reset() {
        closes.clear();
        prevClose = Double.NaN;
        kama = Double.NaN;
    }
}
