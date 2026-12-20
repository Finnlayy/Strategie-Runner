package com.strategierunner.strategies;

import com.strategierunner.core.AbstractBarStrategy;
import com.strategierunner.core.Candle;
import com.strategierunner.core.CostModel;
import com.strategierunner.core.RiskConfig;
import com.strategierunner.core.Signal;
import com.strategierunner.indicators.Adx;
import com.strategierunner.indicators.Atr;
import com.strategierunner.indicators.BollingerBands;
import com.strategierunner.indicators.Rsi;

import java.util.List;

/**
 * Conversion of {@code BB Mean Reversion Scalper.txt} (Pine v6).
 *
 * <p>Edge: fade Bollinger-band extremes (20, 2.0) back toward the basis while the
 * market is in a low-ADX regime. Original used resting limit orders on the bands
 * with previous-bar RSI/ADX filters.</p>
 *
 * <p>Hardening vs. the Pine original:</p>
 * <ul>
 *   <li>Resting limit orders replaced by a deterministic closed-bar trigger:
 *       a long signal fires when the closed bar's low touched the lower band
 *       (same trigger as the Pine limit fill), filled at the next bar's open.
 *       The Pine version re-priced the limit intrabar ({@code calc_on_every_tick}),
 *       which repaints; here the band is computed from closed bars only.</li>
 *   <li>RSI/ADX filters keep the Pine {@code [1]} shift (previous closed bar).</li>
 *   <li>Stop-loss / trailing are evaluated against the closed bar's range with
 *       gap-aware fills; the Pine ATR stop was re-issued every bar (moving stop),
 *       here it is fixed at entry.</li>
 *   <li>Costs: taker fee 0.05 %/side + 2 bps slippage via {@link CostModel}
 *       (Pine modeled no commission).</li>
 * </ul>
 */
public final class BbMeanReversionScalperStrategy extends AbstractBarStrategy {

    /** Pine inputs with original defaults. */
    public record Config(
            int bbLength,
            double bbMult,
            double slPerc,
            double trailActPerc,
            double trailOffPerc,
            boolean useRsiFilter,
            int rsiLen,
            boolean useAdxFilter,
            int adxLen,
            boolean useAtrStop,
            double atrMult,
            double equityFraction) {

        public static Config defaults() {
            return new Config(
                    20, 2.0,          // BB
                    0.5,              // hard SL %
                    0.2, 0.1,         // trailing activation / offset %
                    false, 14,        // RSI filter (off by default)
                    true, 14,         // ADX filter (on by default)
                    false, 1.5,       // ATR stop (off by default)
                    0.10);            // 10 % of equity per trade
        }
    }

    private final Config config;
    private final BollingerBands bands;
    private final Rsi rsi;
    private final Adx adx;
    private final Atr atr;

    private double prevRsi = Double.NaN;
    private double prevAdx = Double.NaN;
    private double peakPrice = Double.NaN;
    private boolean trailingArmed;

    public BbMeanReversionScalperStrategy(Config config, CostModel costs, RiskConfig risk) {
        super(costs, risk);
        this.config = config;
        this.bands = new BollingerBands(config.bbLength(), config.bbMult());
        this.rsi = new Rsi(config.rsiLen());
        this.adx = new Adx(config.adxLen());
        this.atr = new Atr(14);
    }

    public BbMeanReversionScalperStrategy() {
        this(Config.defaults(), CostModel.standard(),
                new RiskConfig(10_000, 1.0, 1.0, 100.0, 0, 1_000_000));
    }

    @Override
    public String name() {
        return "BB Mean Reversion Scalper";
    }

    @Override
    protected void onManagePosition(Candle bar, List<Signal> signals) {
        if (isLong()) {
            peakPrice = Math.max(peakPrice, bar.high());
            if (peakPrice >= entryPrice * (1 + config.trailActPerc() / 100)) {
                trailingArmed = true;
            }
            if (trailingArmed) {
                double trailStop = peakPrice * (1 - config.trailOffPerc() / 100);
                if (trailStop > stopLoss) {
                    stopLoss = trailStop;
                }
            }
            double stopFill = stopFillPrice(Signal.Side.LONG, stopLoss, bar);
            if (!Double.isNaN(stopFill)) {
                requestExit(1.0, stopFill, trailingArmed ? "Trailing Stop" : "Stop Loss", signals);
                trailingArmed = false;
                peakPrice = Double.NaN;
            }
        } else if (isShort()) {
            peakPrice = Math.min(peakPrice, bar.low());
            if (peakPrice <= entryPrice * (1 - config.trailActPerc() / 100)) {
                trailingArmed = true;
            }
            if (trailingArmed) {
                double trailStop = peakPrice * (1 + config.trailOffPerc() / 100);
                if (trailStop < stopLoss) {
                    stopLoss = trailStop;
                }
            }
            double stopFill = stopFillPrice(Signal.Side.SHORT, stopLoss, bar);
            if (!Double.isNaN(stopFill)) {
                requestExit(1.0, stopFill, trailingArmed ? "Trailing Stop" : "Stop Loss", signals);
                trailingArmed = false;
                peakPrice = Double.NaN;
            }
        }
    }

    @Override
    protected void onEvaluateEntries(Candle bar, List<Signal> signals) {
        boolean adxOk = !config.useAdxFilter() || (!Double.isNaN(prevAdx) && prevAdx < 25);
        boolean rsiLongOk = !config.useRsiFilter() || (!Double.isNaN(prevRsi) && prevRsi < 40);
        boolean rsiShortOk = !config.useRsiFilter() || (!Double.isNaN(prevRsi) && prevRsi > 60);

        if (!adxOk) {
            return;
        }
        double lower = bands.lower();
        double upper = bands.upper();
        if (Double.isNaN(lower) || Double.isNaN(upper)) {
            return;
        }

        // Deterministic equivalent of the Pine resting limit fill:
        // the closed bar touched the band.
        if (rsiLongOk && bar.low() <= lower) {
            double qty = config.equityFraction() * risk.equity() / bar.close();
            requestEntry(Signal.Side.LONG, qty, signals, "BB Lower Touch");
        } else if (rsiShortOk && bar.high() >= upper) {
            double qty = config.equityFraction() * risk.equity() / bar.close();
            requestEntry(Signal.Side.SHORT, qty, signals, "BB Upper Touch");
        }
    }

    @Override
    protected void onEntryFilled(Candle bar) {
        peakPrice = entryPrice;
        trailingArmed = false;
        double stopDistance = config.useAtrStop() && !Double.isNaN(atr.value())
                ? atr.value() * config.atrMult()
                : entryPrice * config.slPerc() / 100;
        stopLoss = isLong() ? entryPrice - stopDistance : entryPrice + stopDistance;
    }

    @Override
    public void reset() {
        bands.reset();
        rsi.reset();
        adx.reset();
        atr.reset();
        prevRsi = Double.NaN;
        prevAdx = Double.NaN;
        peakPrice = Double.NaN;
        trailingArmed = false;
        flatten();
    }

    @Override
    public List<Signal> onBarClose(Candle bar) {
        if (!bar.isClosed()) {
            return List.of();
        }
        // Snapshot the previous-bar filter values (Pine [1] shift), then advance
        // the indicators with the current closed bar before any evaluation.
        prevRsi = rsi.value();
        prevAdx = adx.value();
        bands.update(bar.close());
        rsi.update(bar.close());
        adx.update(bar);
        atr.update(bar);
        return super.onBarClose(bar);
    }
}
