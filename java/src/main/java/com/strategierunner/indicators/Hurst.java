package com.strategierunner.indicators;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Hurst exponent via rescaled-range (R/S) analysis over a rolling window.
 *
 * <p>H &gt; 0.5 indicates persistence (trending), H &lt; 0.5 mean reversion.
 * R = max - min of the cumulative deviation from the mean,
 * S = population standard deviation, H = ln(R/S) / ln(n).</p>
 */
public final class Hurst {

    private final int window;
    private final Deque<Double> closes = new ArrayDeque<>();

    public Hurst(int window) {
        if (window < 2) throw new IllegalArgumentException("window < 2");
        this.window = window;
    }

    public double update(double close) {
        closes.addLast(close);
        if (closes.size() > window) {
            closes.removeFirst();
        }
        return value();
    }

    public double value() {
        int n = closes.size();
        if (n < window) {
            return Double.NaN;
        }
        double mean = 0;
        for (double c : closes) {
            mean += c;
        }
        mean /= n;

        double cumulative = 0;
        double maxCum = Double.NEGATIVE_INFINITY;
        double minCum = Double.POSITIVE_INFINITY;
        double variance = 0;
        for (double c : closes) {
            double deviation = c - mean;
            cumulative += deviation;
            maxCum = Math.max(maxCum, cumulative);
            minCum = Math.min(minCum, cumulative);
            variance += deviation * deviation;
        }
        double range = maxCum - minCum;
        double stdev = Math.sqrt(variance / n);
        if (range <= 0 || stdev <= 0) {
            return 0.5;
        }
        return Math.log(range / stdev) / Math.log(n);
    }

    public void reset() {
        closes.clear();
    }
}
