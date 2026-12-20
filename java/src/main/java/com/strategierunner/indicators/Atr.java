package com.strategierunner.indicators;

import com.strategierunner.core.Candle;

/**
 * Average True Range with Wilder smoothing (Pine {@code ta.atr}).
 * True range: {@code max(high - low, |high - prevClose|, |low - prevClose|)}.
 */
public final class Atr {

    private final Rma rma;
    private double prevClose = Double.NaN;

    public Atr(int length) {
        this.rma = new Rma(length);
    }

    public double update(Candle bar) {
        double tr;
        if (Double.isNaN(prevClose)) {
            tr = bar.high() - bar.low();
        } else {
            tr = Math.max(bar.high() - bar.low(),
                    Math.max(Math.abs(bar.high() - prevClose), Math.abs(bar.low() - prevClose)));
        }
        prevClose = bar.close();
        return rma.update(tr);
    }

    public double value() {
        return rma.value();
    }

    public void reset() {
        rma.reset();
        prevClose = Double.NaN;
    }
}
