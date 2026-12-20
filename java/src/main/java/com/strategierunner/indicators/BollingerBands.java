package com.strategierunner.indicators;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Bollinger Bands (Pine {@code ta.sma} + {@code ta.stdev}):
 * basis = SMA(close, length), bands = basis ± multiplier * population stdev.
 */
public final class BollingerBands {

    private final int length;
    private final double multiplier;
    private final Deque<Double> window = new ArrayDeque<>();
    private double sum;
    private double sumSquares;
    private double basis = Double.NaN;
    private double upper = Double.NaN;
    private double lower = Double.NaN;

    public BollingerBands(int length, double multiplier) {
        if (length < 1) throw new IllegalArgumentException("length < 1");
        this.length = length;
        this.multiplier = multiplier;
    }

    public void update(double close) {
        window.addLast(close);
        sum += close;
        sumSquares += close * close;
        if (window.size() > length) {
            double out = window.removeFirst();
            sum -= out;
            sumSquares -= out * out;
        }
        if (window.size() < length) {
            basis = Double.NaN;
            upper = Double.NaN;
            lower = Double.NaN;
            return;
        }
        basis = sum / length;
        double variance = Math.max(0, sumSquares / length - basis * basis);
        double stdev = Math.sqrt(variance);
        upper = basis + multiplier * stdev;
        lower = basis - multiplier * stdev;
    }

    public double basis() {
        return basis;
    }

    public double upper() {
        return upper;
    }

    public double lower() {
        return lower;
    }

    public void reset() {
        window.clear();
        sum = 0;
        sumSquares = 0;
        basis = Double.NaN;
        upper = Double.NaN;
        lower = Double.NaN;
    }
}
