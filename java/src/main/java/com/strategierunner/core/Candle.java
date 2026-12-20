package com.strategierunner.core;

/**
 * A single OHLCV candle.
 *
 * <p>Strategies only ever evaluate <em>closed</em> candles ({@code isClosed == true}).
 * The engine is responsible for only calling {@link TradingStrategy#onBarClose(Candle)}
 * with closed candles; {@link AbstractBarStrategy} additionally fail-closes on
 * unclosed input.</p>
 */
public record Candle(
        long openTimeMillis,
        double open,
        double high,
        double low,
        double close,
        double volume,
        boolean isClosed) {

    public Candle {
        if (high < low) {
            throw new IllegalArgumentException("high < low");
        }
        if (open < low || open > high) {
            throw new IllegalArgumentException("open outside [low, high]");
        }
        if (close < low || close > high) {
            throw new IllegalArgumentException("close outside [low, high]");
        }
        if (volume < 0) {
            throw new IllegalArgumentException("volume < 0");
        }
    }

    /** Factory for a closed candle (the only kind strategies consume). */
    public static Candle closed(long openTimeMillis, double open, double high, double low, double close, double volume) {
        return new Candle(openTimeMillis, open, high, low, close, volume, true);
    }

    public double body() {
        return Math.abs(close - open);
    }

    public double range() {
        return high - low;
    }

    /** Body ratio in [0, 1]: |close - open| / (high - low); 0 for doji. */
    public double bodyRatio() {
        double r = range();
        return r <= 0 ? 0.0 : body() / r;
    }

    public boolean isBullish() {
        return close >= open;
    }
}
