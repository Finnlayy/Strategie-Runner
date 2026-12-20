package com.strategierunner.indicators;

import com.strategierunner.core.Candle;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Confirmed pivot highs/lows (Pine {@code ta.pivothigh} / {@code ta.pivotlow}).
 *
 * <p>A pivot is only reported {@code rightBars} after it formed — zero
 * repainting by construction. {@link #pivotHigh()} / {@link #pivotLow()}
 * return the confirmed pivot value on the bar it becomes known, {@code NaN}
 * otherwise. The pivot bar itself is {@code rightBars} bars back.</p>
 */
public final class Pivots {

    private final int leftBars;
    private final int rightBars;
    private final Deque<Double> highs = new ArrayDeque<>();
    private final Deque<Double> lows = new ArrayDeque<>();
    private double pivotHigh = Double.NaN;
    private double pivotLow = Double.NaN;

    public Pivots(int leftBars, int rightBars) {
        if (leftBars < 1 || rightBars < 1) {
            throw new IllegalArgumentException("bars must be >= 1");
        }
        this.leftBars = leftBars;
        this.rightBars = rightBars;
    }

    public void update(Candle bar) {
        pivotHigh = Double.NaN;
        pivotLow = Double.NaN;
        highs.addLast(bar.high());
        lows.addLast(bar.low());
        int window = leftBars + rightBars + 1;
        if (highs.size() > window) {
            highs.removeFirst();
            lows.removeFirst();
        }
        if (highs.size() < window) {
            return;
        }
        double[] h = highs.toArray(new Double[0]);
        double[] l = lows.toArray(new Double[0]);
        int candidate = leftBars; // index of the bar rightBars back
        boolean isHigh = true;
        boolean isLow = true;
        for (int i = 0; i < h.length; i++) {
            if (i == candidate) {
                continue;
            }
            if (h[i] >= h[candidate]) {
                isHigh = false;
            }
            if (l[i] <= l[candidate]) {
                isLow = false;
            }
        }
        if (isHigh) {
            pivotHigh = h[candidate];
        }
        if (isLow) {
            pivotLow = l[candidate];
        }
    }

    /** Confirmed pivot high on this bar, or NaN. */
    public double pivotHigh() {
        return pivotHigh;
    }

    /** Confirmed pivot low on this bar, or NaN. */
    public double pivotLow() {
        return pivotLow;
    }

    public void reset() {
        highs.clear();
        lows.clear();
        pivotHigh = Double.NaN;
        pivotLow = Double.NaN;
    }
}
