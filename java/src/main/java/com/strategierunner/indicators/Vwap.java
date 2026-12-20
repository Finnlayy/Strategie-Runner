package com.strategierunner.indicators;

import com.strategierunner.core.Candle;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoField;

/**
 * Session VWAP anchored at the UTC day boundary (Pine {@code ta.vwap(hlc3)}
 * with the default daily session).
 *
 * <p>Typical price = (high + low + close) / 3, weighted by volume.
 * Resets when the UTC calendar day of the bar changes.</p>
 */
public final class Vwap {

    private int currentDay = -1;
    private double cumulativePv;
    private double cumulativeVolume;

    public double update(Candle bar) {
        int day = Instant.ofEpochMilli(bar.openTimeMillis())
                .atOffset(ZoneOffset.UTC)
                .get(ChronoField.DAY_OF_YEAR);
        int year = Instant.ofEpochMilli(bar.openTimeMillis())
                .atOffset(ZoneOffset.UTC)
                .get(ChronoField.YEAR);
        int stamp = year * 1000 + day;
        if (stamp != currentDay) {
            currentDay = stamp;
            cumulativePv = 0;
            cumulativeVolume = 0;
        }
        double typical = (bar.high() + bar.low() + bar.close()) / 3.0;
        cumulativePv += typical * bar.volume();
        cumulativeVolume += bar.volume();
        return value();
    }

    public double value() {
        return cumulativeVolume <= 0 ? Double.NaN : cumulativePv / cumulativeVolume;
    }

    public void reset() {
        currentDay = -1;
        cumulativePv = 0;
        cumulativeVolume = 0;
    }
}
