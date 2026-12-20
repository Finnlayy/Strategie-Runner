package com.strategierunner.indicators;

import com.strategierunner.core.Candle;

/**
 * ADX with Wilder smoothing (Pine {@code ta.dmi}).
 *
 * <p>Computes +DI, -DI and ADX from Wilder-smoothed TR/+DM/-DM; ADX itself is
 * the Wilder average of DX. Values are {@code NaN} until warmed up.</p>
 */
public final class Adx {

    private final int length;
    private double prevHigh = Double.NaN;
    private double prevLow = Double.NaN;
    private double prevClose = Double.NaN;

    private double sumTr;
    private double sumPlusDm;
    private double sumMinusDm;
    private int count;

    private double smoothTr = Double.NaN;
    private double smoothPlusDm = Double.NaN;
    private double smoothMinusDm = Double.NaN;

    private double adxSum;
    private int adxCount;
    private double adx = Double.NaN;
    private double diPlus = Double.NaN;
    private double diMinus = Double.NaN;

    public Adx(int length) {
        if (length < 1) throw new IllegalArgumentException("length < 1");
        this.length = length;
    }

    public double update(Candle bar) {
        if (Double.isNaN(prevClose)) {
            prevHigh = bar.high();
            prevLow = bar.low();
            prevClose = bar.close();
            return Double.NaN;
        }

        double tr = Math.max(bar.high() - bar.low(),
                Math.max(Math.abs(bar.high() - prevClose), Math.abs(bar.low() - prevClose)));
        double upMove = bar.high() - prevHigh;
        double downMove = prevLow - bar.low();
        double plusDm = (upMove > downMove && upMove > 0) ? upMove : 0;
        double minusDm = (downMove > upMove && downMove > 0) ? downMove : 0;

        prevHigh = bar.high();
        prevLow = bar.low();
        prevClose = bar.close();

        if (count < length) {
            sumTr += tr;
            sumPlusDm += plusDm;
            sumMinusDm += minusDm;
            count++;
            if (count < length) {
                return Double.NaN;
            }
            smoothTr = sumTr;
            smoothPlusDm = sumPlusDm;
            smoothMinusDm = sumMinusDm;
        } else {
            smoothTr = smoothTr - smoothTr / length + tr;
            smoothPlusDm = smoothPlusDm - smoothPlusDm / length + plusDm;
            smoothMinusDm = smoothMinusDm - smoothMinusDm / length + minusDm;
        }

        if (smoothTr <= 0) {
            diPlus = 0;
            diMinus = 0;
        } else {
            diPlus = 100.0 * smoothPlusDm / smoothTr;
            diMinus = 100.0 * smoothMinusDm / smoothTr;
        }
        double dx = (diPlus + diMinus == 0) ? 0
                : 100.0 * Math.abs(diPlus - diMinus) / (diPlus + diMinus);

        if (adxCount < length) {
            adxSum += dx;
            adxCount++;
            if (adxCount < length) {
                return Double.NaN;
            }
            adx = adxSum / length;
        } else {
            adx = (adx * (length - 1) + dx) / length;
        }
        return adx;
    }

    public double value() {
        return adx;
    }

    public double diPlus() {
        return diPlus;
    }

    public double diMinus() {
        return diMinus;
    }

    public void reset() {
        prevHigh = Double.NaN;
        prevLow = Double.NaN;
        prevClose = Double.NaN;
        sumTr = 0;
        sumPlusDm = 0;
        sumMinusDm = 0;
        count = 0;
        smoothTr = Double.NaN;
        smoothPlusDm = Double.NaN;
        smoothMinusDm = Double.NaN;
        adxSum = 0;
        adxCount = 0;
        adx = Double.NaN;
        diPlus = Double.NaN;
        diMinus = Double.NaN;
    }
}
