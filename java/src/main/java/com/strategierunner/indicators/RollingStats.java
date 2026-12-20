package com.strategierunner.indicators;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Rolling mean / population standard deviation / z-score over a fixed window
 * (Pine {@code ta.sma} + {@code ta.stdev}).
 */
public final class RollingStats {

    private final int length;
    private final Deque<Double> window = new ArrayDeque<>();
    private double sum;
    private double sumSquares;

    public RollingStats(int length) {
        if (length < 1) throw new IllegalArgumentException("length < 1");
        this.length = length;
    }

    public void update(double value) {
        window.addLast(value);
        sum += value;
        sumSquares += value * value;
        if (window.size() > length) {
            double out = window.removeFirst();
            sum -= out;
            sumSquares -= out * out;
        }
    }

    public double mean() {
        return window.size() < length ? Double.NaN : sum / length;
    }

    /** Population standard deviation (divide by N), matching Pine {@code ta.stdev}. */
    public double stdev() {
        if (window.size() < length) {
            return Double.NaN;
        }
        double mean = sum / length;
        return Math.sqrt(Math.max(0, sumSquares / length - mean * mean));
    }

    public double zScore(double value) {
        double mean = mean();
        double stdev = stdev();
        if (Double.isNaN(mean) || Double.isNaN(stdev) || stdev <= 0) {
            return Double.NaN;
        }
        return (value - mean) / stdev;
    }

    public void reset() {
        window.clear();
        sum = 0;
        sumSquares = 0;
    }
}
