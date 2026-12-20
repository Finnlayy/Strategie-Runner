package com.strategierunner.indicators;

import com.strategierunner.core.Candle;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Rolling highest-high / lowest-low over a fixed window (Pine
 * {@code ta.highest} / {@code ta.lowest}).
 *
 * <p>Implemented with monotonic deques for O(1) amortized updates. Each deque
 * entry carries the bar index at which it was inserted so stale entries can be
 * evicted once they leave the window.</p>
 */
public final class RollingHighLow {

    private record Entry(long index, double value) {
    }

    private final int length;
    private final Deque<Entry> highs = new ArrayDeque<>();
    private final Deque<Entry> lows = new ArrayDeque<>();
    private long index = -1;

    public RollingHighLow(int length) {
        if (length < 1) throw new IllegalArgumentException("length < 1");
        this.length = length;
    }

    public void update(Candle bar) {
        index++;
        while (!highs.isEmpty() && highs.peekLast().value() <= bar.high()) {
            highs.removeLast();
        }
        highs.addLast(new Entry(index, bar.high()));
        while (!lows.isEmpty() && lows.peekLast().value() >= bar.low()) {
            lows.removeLast();
        }
        lows.addLast(new Entry(index, bar.low()));
        while (!highs.isEmpty() && index - highs.peekFirst().index() >= length) {
            highs.removeFirst();
        }
        while (!lows.isEmpty() && index - lows.peekFirst().index() >= length) {
            lows.removeFirst();
        }
    }

    /** Highest high of the last {@code length} bars including the current one; NaN until warmed up. */
    public double highestHigh() {
        return index < length - 1 || highs.isEmpty() ? Double.NaN : highs.peekFirst().value();
    }

    /** Lowest low of the last {@code length} bars including the current one; NaN until warmed up. */
    public double lowestLow() {
        return index < length - 1 || lows.isEmpty() ? Double.NaN : lows.peekFirst().value();
    }

    public void reset() {
        highs.clear();
        lows.clear();
        index = -1;
    }
}
