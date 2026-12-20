package com.strategierunner.strategies;

import com.strategierunner.core.AbstractBarStrategy;
import com.strategierunner.core.Candle;
import com.strategierunner.core.CostModel;
import com.strategierunner.core.RiskConfig;
import com.strategierunner.core.Signal;
import com.strategierunner.indicators.Adx;
import com.strategierunner.indicators.Atr;
import com.strategierunner.indicators.BollingerBands;
import com.strategierunner.indicators.Macd;
import com.strategierunner.indicators.Rsi;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoField;
import java.util.List;

/**
 * Conversion of {@code BB Trend Breakout Scalper - ZECUSDT 5m Optimized.txt} (Pine v6).
 *
 * <p>Edge: trend continuation at wide Bollinger extremes (16, 4.0) with MACD-cross
 * timing, RSI momentum confirmation, an hourly trade limiter, ATR hard stop,
 * profit lock and a very tight trailing stop. Original used OCA resting orders
 * (long at upper band / short at lower band).</p>
 *
 * <p>Hardening vs. the Pine original:</p>
 * <ul>
 *   <li>OCA resting limit/stop orders replaced by a deterministic closed-bar
 *       trigger (band touch in limit mode, band close-break in stop mode),
 *       filled at the next bar's open. The Pine version re-priced orders
 *       intrabar ({@code calc_on_every_tick}) — repainting; here bands come
 *       from closed bars only.</li>
 *   <li>RSI/ADX filters keep the Pine {@code [1]} shift; MACD arming is updated
 *       on closed bars only (as in Pine).</li>
 *   <li>Profit-lock arming uses the closed bar's high/low (Pine used the
 *       confirmed bar's high/low — equivalent, but now strictly causal).</li>
 *   <li>Costs: taker fee 0.05 %/side + 2 bps slippage (Pine modeled none).</li>
 * </ul>
 */
public final class BbTrendBreakoutScalperStrategy extends AbstractBarStrategy {

    public enum EntryMode { LIMIT, STOP_BREAKOUT }

    /** Pine inputs with original defaults. */
    public record Config(
            int bbLength,
            double bbMult,
            EntryMode entryMode,
            double slPerc,
            boolean useAtrStop,
            int atrLen,
            double atrMult,
            boolean useProfitLock,
            double lockAfterPerc,
            double lockProfitPerc,
            boolean useTightTrail,
            double tightTrailActPerc,
            double tightTrailOffPerc,
            boolean useRsiFilter,
            int rsiLen,
            double rsiWeak,
            double rsiStrong,
            boolean useAdxFilter,
            int adxLen,
            double adxMax,
            boolean useMacdTiming,
            int macdFast,
            int macdSlow,
            int macdSignalLen,
            int macdValidBars,
            int cooldownBars,
            int maxTradesPerHour,
            boolean requireMacdSide,
            double equityFraction) {

        public static Config defaults() {
            return new Config(
                    16, 4.0, EntryMode.LIMIT,
                    2.0, true, 14, 4.5,
                    true, 0.18, 0.05,
                    true, 0.10, 0.05,
                    true, 25, 40.0, 60.0,
                    false, 6, 25.0,
                    true, 8, 21, 5, 8, 2, 3, true,
                    0.10);
        }
    }

    private final Config config;
    private final BollingerBands bands;
    private final Rsi rsi;
    private final Adx adx;
    private final Atr atr;
    private final Macd macd;

    private double prevRsi = Double.NaN;
    private double prevAdx = Double.NaN;
    private double prevMacdLine = Double.NaN;
    private double prevMacdSignal = Double.NaN;

    private long barIndex;
    private long lastBullCrossBar = -1;
    private long lastBearCrossBar = -1;
    private long lastEntryBar = -1;
    private int tradesThisHour;
    private int currentHour = -1;

    private double peakPrice = Double.NaN;
    private boolean lockArmed;
    private boolean trailArmed;

    public BbTrendBreakoutScalperStrategy(Config config, CostModel costs, RiskConfig risk) {
        super(costs, risk);
        this.config = config;
        this.bands = new BollingerBands(config.bbLength(), config.bbMult());
        this.rsi = new Rsi(config.rsiLen());
        this.adx = new Adx(config.adxLen());
        this.atr = new Atr(config.atrLen());
        this.macd = new Macd(config.macdFast(), config.macdSlow(), config.macdSignalLen());
    }

    public BbTrendBreakoutScalperStrategy() {
        this(Config.defaults(), CostModel.standard(),
                new RiskConfig(10_000, 1.0, 1.0, 100.0, 0, 1_000_000));
    }

    @Override
    public String name() {
        return "BB Trend Breakout Scalper - ZECUSDT 5m Optimized";
    }

    @Override
    public List<Signal> onBarClose(Candle bar) {
        if (!bar.isClosed()) {
            return List.of();
        }
        prevRsi = rsi.value();
        prevAdx = adx.value();
        prevMacdLine = macd.macdLine();
        prevMacdSignal = macd.signalLine();

        bands.update(bar.close());
        rsi.update(bar.close());
        adx.update(bar);
        atr.update(bar);
        macd.update(bar.close());

        // MACD cross arming on closed bars (Pine: barstate.isconfirmed).
        if (!Double.isNaN(prevMacdLine) && !Double.isNaN(prevMacdSignal)) {
            if (prevMacdLine <= prevMacdSignal && macd.macdLine() > macd.signalLine()) {
                lastBullCrossBar = barIndex;
            }
            if (prevMacdLine >= prevMacdSignal && macd.macdLine() < macd.signalLine()) {
                lastBearCrossBar = barIndex;
            }
        }

        int hour = Instant.ofEpochMilli(bar.openTimeMillis())
                .atOffset(ZoneOffset.UTC).get(ChronoField.HOUR_OF_DAY);
        int day = Instant.ofEpochMilli(bar.openTimeMillis())
                .atOffset(ZoneOffset.UTC).get(ChronoField.DAY_OF_YEAR);
        int hourStamp = day * 24 + hour;
        if (hourStamp != currentHour) {
            currentHour = hourStamp;
            tradesThisHour = 0;
        }

        barIndex++;
        return super.onBarClose(bar);
    }

    @Override
    protected void onManagePosition(Candle bar, List<Signal> signals) {
        if (isLong()) {
            peakPrice = Math.max(peakPrice, bar.high());
            if (config.useProfitLock() && bar.high() >= entryPrice * (1 + config.lockAfterPerc() / 100)) {
                lockArmed = true;
            }
            if (config.useTightTrail() && peakPrice >= entryPrice * (1 + config.tightTrailActPerc() / 100)) {
                trailArmed = true;
            }
            double effectiveStop = stopLoss;
            if (lockArmed) {
                effectiveStop = Math.max(effectiveStop, entryPrice * (1 + config.lockProfitPerc() / 100));
            }
            if (trailArmed) {
                effectiveStop = Math.max(effectiveStop, peakPrice * (1 - config.tightTrailOffPerc() / 100));
            }
            stopLoss = effectiveStop;
            double stopFill = stopFillPrice(Signal.Side.LONG, stopLoss, bar);
            if (!Double.isNaN(stopFill)) {
                requestExit(1.0, stopFill, trailArmed ? "Tight Trailing" : "Hard Stop", signals);
                resetExitState();
            }
        } else if (isShort()) {
            peakPrice = Math.min(peakPrice, bar.low());
            if (config.useProfitLock() && bar.low() <= entryPrice * (1 - config.lockAfterPerc() / 100)) {
                lockArmed = true;
            }
            if (config.useTightTrail() && peakPrice <= entryPrice * (1 - config.tightTrailActPerc() / 100)) {
                trailArmed = true;
            }
            double effectiveStop = stopLoss;
            if (lockArmed) {
                effectiveStop = Math.min(effectiveStop, entryPrice * (1 - config.lockProfitPerc() / 100));
            }
            if (trailArmed) {
                effectiveStop = Math.min(effectiveStop, peakPrice * (1 + config.tightTrailOffPerc() / 100));
            }
            stopLoss = effectiveStop;
            double stopFill = stopFillPrice(Signal.Side.SHORT, stopLoss, bar);
            if (!Double.isNaN(stopFill)) {
                requestExit(1.0, stopFill, trailArmed ? "Tight Trailing" : "Hard Stop", signals);
                resetExitState();
            }
        }
    }

    @Override
    protected void onEvaluateEntries(Candle bar, List<Signal> signals) {
        boolean adxOk = !config.useAdxFilter() || (!Double.isNaN(prevAdx) && prevAdx < config.adxMax());
        boolean weakMomentumOk = !config.useRsiFilter() || (!Double.isNaN(prevRsi) && prevRsi < config.rsiWeak());
        boolean strongMomentumOk = !config.useRsiFilter() || (!Double.isNaN(prevRsi) && prevRsi > config.rsiStrong());

        boolean cooldownOk = lastEntryBar < 0 || barIndex - lastEntryBar >= config.cooldownBars();
        boolean hourlyLimitOk = tradesThisHour < config.maxTradesPerHour();
        boolean frequencyOk = cooldownOk && hourlyLimitOk;

        boolean bullMacdFresh = !config.useMacdTiming() || (lastBullCrossBar >= 0
                && barIndex - lastBullCrossBar <= config.macdValidBars()
                && (!config.requireMacdSide() || macd.macdLine() > macd.signalLine()));
        boolean bearMacdFresh = !config.useMacdTiming() || (lastBearCrossBar >= 0
                && barIndex - lastBearCrossBar <= config.macdValidBars()
                && (!config.requireMacdSide() || macd.macdLine() < macd.signalLine()));

        if (!adxOk || !frequencyOk) {
            return;
        }
        double upper = bands.upper();
        double lower = bands.lower();
        if (Double.isNaN(upper) || Double.isNaN(lower)) {
            return;
        }

        boolean longTrigger = config.entryMode() == EntryMode.LIMIT
                ? bar.high() >= upper
                : bar.close() > upper;
        boolean shortTrigger = config.entryMode() == EntryMode.LIMIT
                ? bar.low() <= lower
                : bar.close() < lower;

        if (strongMomentumOk && bullMacdFresh && longTrigger) {
            double qty = config.equityFraction() * risk.equity() / bar.close();
            requestEntry(Signal.Side.LONG, qty, signals, "BB Upper Breakout");
            lastEntryBar = barIndex;
            tradesThisHour++;
        } else if (weakMomentumOk && bearMacdFresh && shortTrigger) {
            double qty = config.equityFraction() * risk.equity() / bar.close();
            requestEntry(Signal.Side.SHORT, qty, signals, "BB Lower Breakdown");
            lastEntryBar = barIndex;
            tradesThisHour++;
        }
    }

    @Override
    protected void onEntryFilled(Candle bar) {
        peakPrice = entryPrice;
        lockArmed = false;
        trailArmed = false;
        double stopDistance = config.useAtrStop() && !Double.isNaN(atr.value())
                ? atr.value() * config.atrMult()
                : entryPrice * config.slPerc() / 100;
        stopLoss = isLong() ? entryPrice - stopDistance : entryPrice + stopDistance;
    }

    private void resetExitState() {
        peakPrice = Double.NaN;
        lockArmed = false;
        trailArmed = false;
    }

    @Override
    public void reset() {
        bands.reset();
        rsi.reset();
        adx.reset();
        atr.reset();
        macd.reset();
        prevRsi = Double.NaN;
        prevAdx = Double.NaN;
        prevMacdLine = Double.NaN;
        prevMacdSignal = Double.NaN;
        barIndex = 0;
        lastBullCrossBar = -1;
        lastBearCrossBar = -1;
        lastEntryBar = -1;
        tradesThisHour = 0;
        currentHour = -1;
        resetExitState();
        flatten();
    }
}
