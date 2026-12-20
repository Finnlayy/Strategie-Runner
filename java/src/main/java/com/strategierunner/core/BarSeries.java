package com.strategierunner.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A higher-timeframe (HTF) or auxiliary series of closed candles, fed by the
 * engine alongside the primary series.
 *
 * <p>Strategies that use HTF data (Pine {@code request.security(..., lookahead_off)}
 * equivalent) attach a {@code BarSeries} and query the last HTF bar that was
 * already closed at the current primary bar's open time. This reproduces the
 * HTF shift {@code [1]} semantics: an HTF bar is only visible after it closed,
 * never while it is still forming.</p>
 *
 * <p>Consumers that process the series incrementally keep their own cursor and
 * read new elements via {@link #size()} and {@link #get(int)}, which is O(1)
 * per element. {@link #lastClosedAtOrBefore(long)} is a binary search, O(log n).</p>
 *
 * <p>Fail-closed: if no HTF bar is available yet, {@link #lastClosedAtOrBefore(long)}
 * returns {@code null} and the strategy must block entries.</p>
 */
public final class BarSeries {

    private final List<Candle> bars = new ArrayList<>();

    /** Append a closed HTF candle (chronological order). */
    public void add(Candle bar) {
        Objects.requireNonNull(bar, "bar");
        if (!bar.isClosed()) {
            throw new IllegalArgumentException("BarSeries only accepts closed candles");
        }
        if (!bars.isEmpty() && bar.openTimeMillis() <= bars.get(bars.size() - 1).openTimeMillis()) {
            throw new IllegalArgumentException("BarSeries requires strictly increasing open times");
        }
        bars.add(bar);
    }

    /**
     * Last closed HTF bar whose open time is at or before {@code timeMillis}.
     * Returns {@code null} when the series has no such bar (fail-closed signal).
     */
    public Candle lastClosedAtOrBefore(long timeMillis) {
        int lo = 0;
        int hi = bars.size() - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (bars.get(mid).openTimeMillis() <= timeMillis) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found < 0 ? null : bars.get(found);
    }

    /** Element at chronological index {@code index} (0 = oldest). */
    public Candle get(int index) {
        return bars.get(index);
    }

    /** Most recently added closed bar, or {@code null} if empty. */
    public Candle lastClosed() {
        return bars.isEmpty() ? null : bars.get(bars.size() - 1);
    }

    /**
     * Immutable chronological copy of all bars. Costs O(n); prefer {@link #size()}
     * and {@link #get(int)} in per-bar code.
     */
    public List<Candle> snapshot() {
        return List.copyOf(bars);
    }

    public int size() {
        return bars.size();
    }

    public void clear() {
        bars.clear();
    }
}
