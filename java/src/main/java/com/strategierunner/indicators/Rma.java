package com.strategierunner.indicators;

/**
 * Wilder's moving average (Pine {@code ta.rma}): seeded with the SMA of the
 * first {@code length} values, then {@code rma = (rma[1] * (length - 1) + src) / length}.
 * Returns {@code NaN} until seeded.
 */
public final class Rma {

    private final int length;
    private double sum;
    private int count;
    private double value = Double.NaN;

    public Rma(int length) {
        if (length < 1) throw new IllegalArgumentException("length < 1");
        this.length = length;
    }

    public double update(double src) {
        if (count < length) {
            sum += src;
            count++;
            if (count == length) {
                value = sum / length;
            }
            return value;
        }
        value = (value * (length - 1) + src) / length;
        return value;
    }

    public double value() {
        return value;
    }

    public void reset() {
        sum = 0;
        count = 0;
        value = Double.NaN;
    }
}
