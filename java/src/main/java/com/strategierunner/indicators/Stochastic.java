package com.strategierunner.indicators;

import com.strategierunner.core.Candle;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Stochastic oscillator (Pine {@code ta.stoch} + SMA smoothing):
 * %K = (close - lowestLow(k)) / (highestHigh(k) - lowestLow(k)) * 100,
 * smoothed %K = SMA(%K, kSmooth), %D = SMA(%K smoothed, dSmooth).
 */
public final class Stochastic {

    private final int kLength;
    private final int kSmooth;
    private final int dSmooth;
    private final Deque<Double> rawK = new ArrayDeque<>();
    private final Deque<Double> smoothK = new ArrayDeque<>();
    private final RollingHighLow rolling;
    private double percentK = Double.NaN;
    private double percentD = Double.NaN;

    public Stochastic(int kLength, int kSmooth, int dSmooth) {
        if (kLength < 1 || kSmooth < 1 || dSmooth < 1) {
            throw new IllegalArgumentException("lengths must be >= 1");
        }
        this.kLength = kLength;
        this.kSmooth = kSmooth;
        this.dSmooth = dSmooth;
        this.rolling = new RollingHighLow(kLength);
    }

    public void update(Candle bar) {
        rolling.update(bar);
        double highest = rolling.highestHigh();
        double lowest = rolling.lowestLow();
        if (Double.isNaN(highest) || Double.isNaN(lowest) || highest == lowest) {
            percentK = Double.NaN;
            return;
        }
        double raw = (bar.close() - lowest) / (highest - lowest) * 100.0;
        rawK.addLast(raw);
        if (rawK.size() > kSmooth) {
            rawK.removeFirst();
        }
        if (rawK.size() < kSmooth) {
            return;
        }
        double sum = 0;
        for (double v : rawK) {
            sum += v;
        }
        double smoothed = sum / kSmooth;
        smoothK.addLast(smoothed);
        if (smoothK.size() > dSmooth) {
            smoothK.removeFirst();
        }
        if (smoothK.size() < dSmooth) {
            percentK = smoothed;
            percentD = Double.NaN;
            return;
        }
        double dSum = 0;
        for (double v : smoothK) {
            dSum += v;
        }
        percentK = smoothed;
        percentD = dSum / dSmooth;
    }

    /** Smoothed %K (Pine {@code stochK}). */
    public double percentK() {
        return percentK;
    }

    /** %D (Pine {@code stochD}). */
    public double percentD() {
        return percentD;
    }

    public void reset() {
        rawK.clear();
        smoothK.clear();
        rolling.reset();
        percentK = Double.NaN;
        percentD = Double.NaN;
    }
}
