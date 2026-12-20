package com.strategierunner.indicators;

/**
 * Exponential moving average, Pine {@code ta.ema} semantics:
 * {@code ema = alpha * src + (1 - alpha) * ema[1]}, {@code alpha = 2 / (length + 1)},
 * seeded with the first source value.
 */
public final class Ema {

    private final double alpha;
    private double value = Double.NaN;
    private boolean started;

    public Ema(int length) {
        if (length < 1) throw new IllegalArgumentException("length < 1");
        this.alpha = 2.0 / (length + 1);
    }

    public double update(double src) {
        if (!started) {
            value = src;
            started = true;
        } else {
            value = alpha * src + (1 - alpha) * value;
        }
        return value;
    }

    public double value() {
        return value;
    }

    public void reset() {
        value = Double.NaN;
        started = false;
    }
}
