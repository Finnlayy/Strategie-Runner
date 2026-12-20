package com.strategierunner.indicators;

import java.util.ArrayDeque;
import java.util.Deque;

/** Simple moving average, O(1) per update via a rolling sum. */
public final class Sma {

    private final int length;
    private final Deque<Double> window = new ArrayDeque<>();
    private double sum;

    public Sma(int length) {
        if (length < 1) throw new IllegalArgumentException("length < 1");
        this.length = length;
    }

    public double update(double src) {
        window.addLast(src);
        sum += src;
        if (window.size() > length) {
            sum -= window.removeFirst();
        }
        return value();
    }

    /** SMA over the last {@code length} values; {@code NaN} until warmed up. */
    public double value() {
        return window.size() < length ? Double.NaN : sum / length;
    }

    public int count() {
        return window.size();
    }

    public void reset() {
        window.clear();
        sum = 0;
    }
}
