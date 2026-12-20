package com.strategierunner.strategies;

import com.strategierunner.core.AbstractBarStrategy;
import com.strategierunner.core.Candle;
import com.strategierunner.core.CostModel;
import com.strategierunner.core.RiskConfig;
import com.strategierunner.core.Signal;
import com.strategierunner.indicators.Adx;
import com.strategierunner.indicators.Atr;
import com.strategierunner.indicators.Ema;
import com.strategierunner.indicators.Macd;
import com.strategierunner.indicators.RollingHighLow;
import com.strategierunner.indicators.Sma;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Conversion of {@code Universal Aggressive Trend MACD v3.3 - Trailing TP (Dynamic Sizing).txt} (Pine v6).
 *
 * <p>Edge: MACD-cross arming (valid 10 bars) plus continuation breakouts in the
 * direction of a 99-EMA trend with slope confirmation, gated by ADX &gt; 20 and a
 * volume filter. Exits: ATR emergency stop (2.5× ATR-18) and a peak-profit
 * trailing take-profit (3 % giveback, armed at 0.5 % peak). Dynamic sizing by
 * risk per trade with leverage/margin caps.</p>
 *
 * <p>Hardening vs. the Pine original:</p>
 * <ul>
 *   <li>All logic already ran on {@code barstate.isconfirmed} in Pine; the Java
 *       version keeps that strictly causal bar-by-bar evaluation.</li>
 *   <li>Continuation uses the previous 5 bars' highest high / lowest low
 *       (Pine {@code ta.highest(...)[1]} shift) — read before the current bar
 *       is folded into the rolling window.</li>
 *   <li>Peak-profit tracking uses closed-bar closes only (Pine updated it on
 *       every tick, which could repaint the trailing level intrabar).</li>
 *   <li>Entries fill at the next bar's open; the Pine version filled at the
 *       signal-bar close. The ATR stop is anchored at the signal-bar close,
 *       exactly as in Pine.</li>
 *   <li>Costs: Pine modeled 0.05 % commission + 1 tick slippage; here the
 *       explicit {@link CostModel} (0.05 %/side, 2 bps) applies.</li>
 * </ul>
 */
public final class UniversalAggressiveTrendMacdStrategy extends AbstractBarStrategy {

    public enum TrailingTpMode { RELATIVE_FROM_PEAK, PERCENTAGE_POINTS }

    /** Pine inputs with original defaults. */
    public record Config(
            int fastLength,
            int slowLength,
            int signalLength,
            boolean useMacdArming,
            int macdValidBars,
            boolean useContinuation,
            int continuationLen,
            int cooldownBars,
            boolean allowLongs,
            boolean allowShorts,
            int trendEmaLength,
            boolean useEmaSlope,
            int emaSlopeBars,
            int adxLength,
            double adxThreshold,
            boolean useAdxFilter,
            boolean useVolumeFilter,
            int volSmaLength,
            double volMultiplier,
            int atrLength,
            double emergencyMult,
            boolean useOppositeExit,
            boolean useTrailingTp,
            TrailingTpMode trailingTpMode,
            double trailingTpGiveback,
            double trailingTpMinProfit) {

        public static Config defaults() {
            return new Config(
                    14, 39, 9,
                    true, 10,
                    true, 5,
                    3, true, true,
                    99, true, 3,
                    11, 20.0, true,
                    true, 22, 0.6,
                    18, 2.5, false,
                    true, TrailingTpMode.RELATIVE_FROM_PEAK, 3.0, 0.50);
        }
    }

    private final Config config;
    private final Macd macd;
    private final Ema trendEma;
    private final Adx adx;
    private final Sma volSma;
    private final Atr atr;
    private final RollingHighLow rolling;

    private double prevMacdLine = Double.NaN;
    private double prevMacdSignal = Double.NaN;
    private final Deque<Double> emaHistory = new ArrayDeque<>();

    private long barIndex;
    private long lastBullCrossBar = -1;
    private long lastBearCrossBar = -1;
    private long lastEntryBar = -1;

    private double peakProfitPerc = Double.NaN;
    private boolean trailingTpArmed;

    public UniversalAggressiveTrendMacdStrategy(Config config, CostModel costs, RiskConfig risk) {
        super(costs, risk);
        this.config = config;
        this.macd = new Macd(config.fastLength(), config.slowLength(), config.signalLength());
        this.trendEma = new Ema(config.trendEmaLength());
        this.adx = new Adx(config.adxLength());
        this.volSma = new Sma(config.volSmaLength());
        this.atr = new Atr(config.atrLength());
        this.rolling = new RollingHighLow(config.continuationLen());
    }

    public UniversalAggressiveTrendMacdStrategy() {
        this(Config.defaults(), CostModel.standard(),
                new RiskConfig(1_000, 1.0, 10.0, 25.0, 25.0, 10_000.0));
    }

    @Override
    public String name() {
        return "Universal Aggressive Trend MACD v3.3 - Trailing TP (Dynamic Sizing)";
    }

    @Override
    public List<Signal> onBarClose(Candle bar) {
        if (!bar.isClosed()) {
            return List.of();
        }
        prevMacdLine = macd.macdLine();
        prevMacdSignal = macd.signalLine();

        // Continuation reference: highest/lowest of the PREVIOUS bars ([1] shift),
        // read before the current bar enters the rolling window.
        lastHighestBefore = rolling.highestHigh();
        lastLowestBefore = rolling.lowestLow();

        macd.update(bar.close());
        trendEma.update(bar.close());
        adx.update(bar);
        volSma.update(bar.volume());
        atr.update(bar);
        rolling.update(bar);

        emaHistory.addLast(trendEma.value());
        while (emaHistory.size() > config.emaSlopeBars() + 1) {
            emaHistory.removeFirst();
        }

        if (!Double.isNaN(prevMacdLine) && !Double.isNaN(prevMacdSignal)) {
            if (prevMacdLine <= prevMacdSignal && macd.macdLine() > macd.signalLine()) {
                lastBullCrossBar = barIndex;
            }
            if (prevMacdLine >= prevMacdSignal && macd.macdLine() < macd.signalLine()) {
                lastBearCrossBar = barIndex;
            }
        }

        barIndex++;
        return super.onBarClose(bar);
    }

    @Override
    protected void onManagePosition(Candle bar, List<Signal> signals) {
        double currentProfitPerc = isLong()
                ? (bar.close() - entryPrice) / entryPrice * 100.0
                : (entryPrice - bar.close()) / entryPrice * 100.0;
        peakProfitPerc = Double.isNaN(peakProfitPerc)
                ? currentProfitPerc
                : Math.max(peakProfitPerc, currentProfitPerc);
        if (peakProfitPerc >= config.trailingTpMinProfit()) {
            trailingTpArmed = true;
        }

        // Emergency ATR stop (gap-aware).
        double stopFill = stopFillPrice(side, stopLoss, bar);
        if (!Double.isNaN(stopFill)) {
            requestExit(1.0, stopFill, "Emergency ATR Stop", signals);
            resetTrailingState();
            return;
        }

        // Optional opposite MACD-cross exit.
        boolean bullCross = lastBullCrossBar == barIndex - 1;
        boolean bearCross = lastBearCrossBar == barIndex - 1;
        if (config.useOppositeExit() && isLong() && bearCross) {
            requestExit(1.0, bar.close(), "MACD Reverse", signals);
            resetTrailingState();
            return;
        }
        if (config.useOppositeExit() && isShort() && bullCross) {
            requestExit(1.0, bar.close(), "MACD Reverse", signals);
            resetTrailingState();
            return;
        }

        // Trailing take-profit from peak profit, evaluated on bar close.
        if (config.useTrailingTp() && trailingTpArmed && !Double.isNaN(peakProfitPerc)) {
            double exitLevel = config.trailingTpMode() == TrailingTpMode.RELATIVE_FROM_PEAK
                    ? peakProfitPerc * (1.0 - config.trailingTpGiveback() / 100.0)
                    : peakProfitPerc - config.trailingTpGiveback();
            if (currentProfitPerc <= exitLevel) {
                requestExit(1.0, bar.close(), "Trailing TP", signals);
                resetTrailingState();
            }
        }
    }

    @Override
    protected void onEvaluateEntries(Candle bar, List<Signal> signals) {
        double emaSlopeRef = emaHistory.size() > config.emaSlopeBars()
                ? emaHistory.peekFirst() : Double.NaN;
        boolean emaSlopeUp = !config.useEmaSlope()
                || (!Double.isNaN(emaSlopeRef) && trendEma.value() > emaSlopeRef);
        boolean emaSlopeDn = !config.useEmaSlope()
                || (!Double.isNaN(emaSlopeRef) && trendEma.value() < emaSlopeRef);

        boolean longTrendOk = bar.close() > trendEma.value() && emaSlopeUp;
        boolean shortTrendOk = bar.close() < trendEma.value() && emaSlopeDn;

        boolean adxOk = !config.useAdxFilter() || adx.value() > config.adxThreshold();
        double volSmaValue = volSma.value();
        boolean volumeOk = !config.useVolumeFilter()
                || (!Double.isNaN(volSmaValue) && bar.volume() > volSmaValue * config.volMultiplier());
        boolean marketOk = adxOk && volumeOk;

        boolean bullCrossFresh = !config.useMacdArming() || (lastBullCrossBar >= 0
                && barIndex - 1 - lastBullCrossBar <= config.macdValidBars()
                && macd.macdLine() > macd.signalLine());
        boolean bearCrossFresh = !config.useMacdArming() || (lastBearCrossBar >= 0
                && barIndex - 1 - lastBearCrossBar <= config.macdValidBars()
                && macd.macdLine() < macd.signalLine());

        double highestBefore = lastHighestBefore;
        double lowestBefore = lastLowestBefore;

        boolean longContinuation = config.useContinuation()
                && macd.macdLine() > macd.signalLine()
                && macd.histogram() > 0
                && !Double.isNaN(highestBefore)
                && bar.close() > highestBefore;
        boolean shortContinuation = config.useContinuation()
                && macd.macdLine() < macd.signalLine()
                && macd.histogram() < 0
                && !Double.isNaN(lowestBefore)
                && bar.close() < lowestBefore;

        boolean cooldownOk = lastEntryBar < 0 || barIndex - 1 - lastEntryBar >= config.cooldownBars();

        if (!marketOk || !cooldownOk) {
            return;
        }

        if (config.allowLongs() && longTrendOk && (bullCrossFresh || longContinuation)) {
            double stop = bar.close() - atr.value() * config.emergencyMult();
            double qty = risk.quantityFor(bar.close(), Math.abs(bar.close() - stop));
            if (qty > 0) {
                requestEntry(Signal.Side.LONG, qty, stop, Double.NaN, signals, "MACD Long");
                lastEntryBar = barIndex - 1;
                resetTrailingState();
            }
        } else if (config.allowShorts() && shortTrendOk && (bearCrossFresh || shortContinuation)) {
            double stop = bar.close() + atr.value() * config.emergencyMult();
            double qty = risk.quantityFor(bar.close(), Math.abs(bar.close() - stop));
            if (qty > 0) {
                requestEntry(Signal.Side.SHORT, qty, stop, Double.NaN, signals, "MACD Short");
                lastEntryBar = barIndex - 1;
                resetTrailingState();
            }
        }
    }

    private double lastHighestBefore = Double.NaN;
    private double lastLowestBefore = Double.NaN;

    private void resetTrailingState() {
        peakProfitPerc = Double.NaN;
        trailingTpArmed = false;
    }

    @Override
    public void reset() {
        macd.reset();
        trendEma.reset();
        adx.reset();
        volSma.reset();
        atr.reset();
        rolling.reset();
        prevMacdLine = Double.NaN;
        prevMacdSignal = Double.NaN;
        emaHistory.clear();
        barIndex = 0;
        lastBullCrossBar = -1;
        lastBearCrossBar = -1;
        lastEntryBar = -1;
        lastHighestBefore = Double.NaN;
        lastLowestBefore = Double.NaN;
        resetTrailingState();
        flatten();
    }
}
