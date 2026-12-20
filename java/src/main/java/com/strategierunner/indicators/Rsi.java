package com.strategierunner.indicators;

/**
 * Relative Strength Index with Wilder smoothing (Pine {@code ta.rsi}).
 * Returns {@code NaN} until the first full window is available.
 */
public final class Rsi {

    private final int length;
    private double prevClose = Double.NaN;
    private double avgGain = Double.NaN;
    private double avgLoss = Double.NaN;
    private int count;

    public Rsi(int length) {
        if (length < 1) throw new IllegalArgumentException("length < 1");
        this.length = length;
    }

    public double update(double close) {
        if (Double.isNaN(prevClose)) {
            prevClose = close;
            return Double.NaN;
        }
        double change = close - prevClose;
        prevClose = close;
        double gain = Math.max(change, 0);
        double loss = Math.max(-change, 0);

        if (count < length) {
            avgGain = Double.isNaN(avgGain) ? gain : avgGain + gain;
            avgLoss = Double.isNaN(avgLoss) ? loss : avgLoss + loss;
            count++;
            if (count < length) {
                return Double.NaN;
            }
            avgGain /= length;
            avgLoss /= length;
        } else {
            avgGain = (avgGain * (length - 1) + gain) / length;
            avgLoss = (avgLoss * (length - 1) + loss) / length;
        }

        if (avgLoss == 0) {
            return 100.0;
        }
        double rs = avgGain / avgLoss;
        return 100.0 - 100.0 / (1.0 + rs);
    }

    public void reset() {
        prevClose = Double.NaN;
        avgGain = Double.NaN;
        avgLoss = Double.NaN;
        count = 0;
    }
}
