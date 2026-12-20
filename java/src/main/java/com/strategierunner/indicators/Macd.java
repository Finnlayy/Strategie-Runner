package com.strategierunner.indicators;

/** MACD (Pine {@code ta.macd}): EMA(fast) - EMA(slow), signal = EMA(macd, signalLength). */
public final class Macd {

    private final Ema fastEma;
    private final Ema slowEma;
    private final Ema signalEma;
    private double macdLine = Double.NaN;
    private double signalLine = Double.NaN;
    private double histogram = Double.NaN;

    public Macd(int fastLength, int slowLength, int signalLength) {
        this.fastEma = new Ema(fastLength);
        this.slowEma = new Ema(slowLength);
        this.signalEma = new Ema(signalLength);
    }

    public void update(double close) {
        macdLine = fastEma.update(close) - slowEma.update(close);
        signalLine = signalEma.update(macdLine);
        histogram = macdLine - signalLine;
    }

    public double macdLine() {
        return macdLine;
    }

    public double signalLine() {
        return signalLine;
    }

    public double histogram() {
        return histogram;
    }

    public void reset() {
        fastEma.reset();
        slowEma.reset();
        signalEma.reset();
        macdLine = Double.NaN;
        signalLine = Double.NaN;
        histogram = Double.NaN;
    }
}
