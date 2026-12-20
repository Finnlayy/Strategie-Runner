package com.strategierunner.core;

import java.util.List;

/**
 * Footprint data for one closed bar (Pine {@code request.footprint()} equivalent).
 *
 * <p>Strategies that need footprint/order-flow data declare this exact data
 * requirement and must fail closed when no footprint bar is available for the
 * current bar — synthetic footprint data must never be fabricated.</p>
 *
 * @param openTimeMillis bar open time (must match the {@link Candle} it belongs to)
 * @param levels         price levels with bid/ask volume, ascending by price
 * @param delta          net delta (ask volume - bid volume) for the bar
 * @param totalVolume    total traded volume for the bar
 */
public record FootprintBar(
        long openTimeMillis,
        List<Level> levels,
        double delta,
        double totalVolume) {

    public record Level(double price, double bidVolume, double askVolume) {
    }

    public FootprintBar {
        levels = List.copyOf(levels);
    }

    /** Point of control: price level with the highest traded volume. */
    public double pointOfControl() {
        Level best = null;
        double bestVolume = -1;
        for (Level level : levels) {
            double v = level.bidVolume() + level.askVolume();
            if (v > bestVolume) {
                bestVolume = v;
                best = level;
            }
        }
        return best == null ? Double.NaN : best.price();
    }

    /** Value area high: highest price level whose cumulative volume covers the top of the value area. */
    public double valueAreaHigh(double valueAreaFactor) {
        return valueAreaEdge(valueAreaFactor, true);
    }

    /** Value area low: lowest price level whose cumulative volume covers the bottom of the value area. */
    public double valueAreaLow(double valueAreaFactor) {
        return valueAreaEdge(valueAreaFactor, false);
    }

    private double valueAreaEdge(double factor, boolean high) {
        if (levels.isEmpty() || totalVolume <= 0) {
            return Double.NaN;
        }
        double target = totalVolume * factor;
        double poc = pointOfControl();
        int pocIndex = -1;
        for (int i = 0; i < levels.size(); i++) {
            if (levels.get(i).price() == poc) {
                pocIndex = i;
                break;
            }
        }
        if (pocIndex < 0) {
            return Double.NaN;
        }
        double accumulated = levels.get(pocIndex).bidVolume() + levels.get(pocIndex).askVolume();
        int up = pocIndex;
        int down = pocIndex;
        while (accumulated < target && (up < levels.size() - 1 || down > 0)) {
            double upVol = up < levels.size() - 1
                    ? levels.get(up + 1).bidVolume() + levels.get(up + 1).askVolume() : -1;
            double downVol = down > 0
                    ? levels.get(down - 1).bidVolume() + levels.get(down - 1).askVolume() : -1;
            if (upVol >= downVol) {
                up++;
                accumulated += upVol;
            } else {
                down--;
                accumulated += downVol;
            }
        }
        return levels.get(high ? up : down).price();
    }
}
