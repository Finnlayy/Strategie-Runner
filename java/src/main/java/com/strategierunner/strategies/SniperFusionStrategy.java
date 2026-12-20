package com.strategierunner.strategies;

import com.strategierunner.core.AbstractBarStrategy;
import com.strategierunner.core.BarSeries;
import com.strategierunner.core.Candle;
import com.strategierunner.core.CostModel;
import com.strategierunner.core.RiskConfig;
import com.strategierunner.core.Signal;
import com.strategierunner.indicators.Adx;
import com.strategierunner.indicators.Atr;
import com.strategierunner.indicators.Ema;
import com.strategierunner.indicators.Macd;
import com.strategierunner.indicators.Pivots;
import com.strategierunner.indicators.Rsi;
import com.strategierunner.indicators.Sma;
import com.strategierunner.indicators.Vwap;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoField;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Conversion of {@code QuantumForexTrader_SniperFusion_Strategy_v3.1} (Pine v6).
 *
 * <p>Edge: quantum-core directional scoring (exponentially weighted up/down
 * counts over 72 bars + decaying memory) fused with a 7-feature sniper bias
 * score, EMA/MTF/volume/ATR/candle filters and a 16-component long/short
 * score. Exits: ATR stop, TP ladder / Auto-TP (MFE quantile) / fractal TP /
 * trailing-from-top, ATR trailing stop, ratcheting profit lock, stop-and-reverse
 * (SAR) on longs, early reversal exits and an equity-peak drawdown guard.</p>
 *
 * <p>Data requirements: primary bars plus two auxiliary feeds — a 15m MTF
 * series (EMA-34 trend, Pine {@code [1]} + {@code lookahead_off} semantics)
 * and a 5m series (RSI-14, {@code [1]} shift). Attach via
 * {@link #attachMtfSeries(BarSeries)} / {@link #attachRsi5mSeries(BarSeries)}.
 * <b>Fail-closed:</b> without the feeds, MTF/RSI5m features stay false/NaN and
 * the corresponding score components simply do not fire.</p>
 *
 * <p>Hardening / bug fixes vs. the Pine original:</p>
 * <ul>
 *   <li>All logic on closed bars only ({@code calc_on_every_tick = false}
 *       kept); entries fill at the next bar's open (Pine filled at the
 *       signal-bar close via {@code process_orders_on_close}).</li>
 *   <li>Re-anchoring to the actual fill price happens in
 *       {@link #onEntryFilled} (Pine re-anchored to {@code position_avg_price}
 *       on the fill bar — same effect, explicit here).</li>
 *   <li><b>Bug fix:</b> Pine's {@code tp1Hit} was never set to {@code true},
 *       so early exits were dead with default settings. TP1 hits are now
 *       detected on TP touches.</li>
 *   <li><b>Bug fix:</b> with {@code allowShorts = false}, a long stop hit
 *       placed no exit order at all (position rode indefinitely). The stop
 *       now always closes; SAR reversal only when shorts are allowed.</li>
 *   <li>Costs: Pine modeled 0.05 % commission + 2 ticks slippage; here the
 *       explicit {@link CostModel} (0.05 %/side, 2 bps) applies.</li>
 * </ul>
 */
public final class SniperFusionStrategy extends AbstractBarStrategy {

    public enum ExitMode { TP_LADDER, AUTO_TP, FRACTAL_TP, TRAILING_FROM_TOP }

    /**
     * Reaction to a stop-out. {@code SAR_LONG_ONLY}: a long stop-out opens a short
     * immediately (v3.1). {@code BIAS_GATED_BOTH}: a stop-out reverses into the
     * opposite direction only when the 5m bias agrees and TP5 was not reached (v2.6).
     */
    public enum ReversalMode { NONE, SAR_LONG_ONLY, BIAS_GATED_BOTH }

    /** Pine inputs with original defaults. */
    public record Config(
            int historyBars,
            double confThreshold,
            double momentumThreshold,
            double memoryDecay,
            double memoryThreshold,
            boolean useEMAfilter,
            boolean useMTFfilter,
            boolean useVolFilter,
            boolean useATRfilter,
            boolean useCandleFilter,
            int trendEmaLen,
            int volLookback,
            double volMultiplier,
            int atrLen,
            int atrMaLen,
            double atrMultiplier,
            double bodyRatioMin,
            boolean useSniperBiasFilter,
            double sniperMinPct,
            boolean useSniperCrossTrigger,
            double strongBiasDiff,
            int signalIntervalMin,
            long barDurationMillis,
            int signalScoreMin,
            int signalEdgeMin,
            double minMoveAtr,
            boolean useCloseActionForExit,
            boolean allowLongs,
            boolean allowShorts,
            int minHoldBars,
            boolean earlyExitAfterTP1,
            double slAtrMultiplier,
            boolean useTakeProfits,
            double tpStepR,
            ExitMode exitMode,
            int autoTpLookback,
            int autoTpMinSamples,
            double autoTpQuantile,
            double autoTpMinR,
            double autoTpMaxR,
            double exitFallbackR,
            int fractalLen,
            boolean useRiskSizing,
            double riskPerTradePct,
            double maxPosPctOfEquity,
            boolean useEqGuard,
            double maxEqDrawdownPct,
            boolean useTrailingStop,
            double tslAtrMultiplier,
            double tslActivationR,
            boolean useProfitLock,
            double plGivebackR,
            boolean useEarlyExit,
            int exitEmaLength,
            boolean useRsiExit,
            int rsiLength,
            int rsiOverbought,
            int rsiOversold,
            boolean useTimeFilter,
            int startHour,
            int endHour,
            ReversalMode reversalMode,
            boolean tslActivationInAtr,
            boolean tpRatchet,
            String strategyName) {

        /**
         * v3.1 (Quantum Forex Trader SniperFusion). Long stop-outs trigger an
         * immediate SAR short; TSL activation in R; no TP ratchet; profit lock on;
         * ATR-risk sizing with equity-peak guard.
         */
        public static Config v31() {
            return new Config(
                    72, 0.54, 0.08, 0.88, 0.05,
                    true, true, true, true, true, 34, 24, 0.90, 14, 21, 0.95, 0.35,
                    true, 57.0, true, 40.0,
                    15, 60_000, 10, 2, 0.30, true, true, true,
                    6, true,
                    1.5, true, 0.5,
                    ExitMode.TRAILING_FROM_TOP, 50, 30, 55.0, 1.5, 8.0, 3.0, 5,
                    true, 1.5, 100.0, true, 10.0,
                    true, 1.25, 2.0,
                    true, 1.0,
                    true, 9, true, 14, 75, 25,
                    false, 7, 23,
                    ReversalMode.SAR_LONG_ONLY, false, false,
                    "QuantumForexTrader_SniperFusion_Strategy_v3.1");
        }

        /**
         * SOL v2.6 1m scalp. Ladder TP1-TP5 (20 % each, stop attached per chunk),
         * ratcheting stop floor at the highest touched TP, 2-ATR trailing after
         * +5 ATR, 100 % equity sizing, bias-gated stop reversal in both directions
         * (not after a full TP5 fill), 5m EMA-55 bias, no profit lock / equity guard.
         */
        public static Config solV26() {
            return new Config(
                    72, 0.54, 0.08, 0.88, 0.05,
                    true, true, true, true, true, 55, 24, 1.10, 14, 21, 0.95, 0.35,
                    true, 57.0, true, 40.0,
                    2, 60_000, 8, 2, 0.30, true, true, true,
                    5, true,
                    2.5, true, 0.75,
                    ExitMode.TP_LADDER, 50, 30, 55.0, 1.5, 8.0, 3.0, 5,
                    false, 1.5, 100.0, false, 10.0,
                    true, 2.0, 5.0,
                    false, 1.0,
                    true, 9, true, 14, 75, 25,
                    false, 7, 23,
                    ReversalMode.BIAS_GATED_BOTH, true, true,
                    "QuantumForexTrader_SOLUSDT_SniperFusion_Strategy_v2.6_1mScalp");
        }
    }

    private final Config config;
    private final Ema ema9;
    private final Ema ema21;
    private final Vwap vwap;
    private final Atr atr;
    private final Rsi rsi;
    private final Macd macd;
    private final Adx adx;
    private final Sma volAvg;
    private final Ema trendEma;
    private final Sma volSma;
    private final Sma atrBase;
    private final Ema exitEma;
    private final Pivots fractals;

    private final Deque<Double> closeHist = new ArrayDeque<>();
    private double qMemory;
    private double prevEma9 = Double.NaN;
    private double prevEma21 = Double.NaN;
    private double prevClose = Double.NaN;
    private double prevRsi = Double.NaN;
    private double curRsi = Double.NaN;
    private Candle prevBar;

    // Auxiliary feeds
    private BarSeries mtfSeries;
    private int mtfConsumed;
    private final Ema mtfEma;
    private final Deque<double[]> mtfPairs = new ArrayDeque<>(); // {close, emaAfter}
    private BarSeries rsi5mSeries;
    private int rsi5mConsumed;
    private final Rsi rsi5mInd = new Rsi(14);
    private final Deque<Double> rsi5mValues = new ArrayDeque<>();

    // Signal state
    private long barIndex;
    private long lastSignalBarIndex = -1;
    private int lastSignalType;
    private double lastSignalPrice = Double.NaN;
    private long lastActionBarIndex = -1;

    // Position state
    private double entryRisk = Double.NaN;
    private double trailingStopPrice = Double.NaN;
    private double profitLockPrice = Double.NaN;
    private double highestSinceEntry = Double.NaN;
    private double lowestSinceEntry = Double.NaN;
    private boolean tslActive;
    private long entryBarNum = -1;
    private final double[] tpPrices = new double[5];
    private final boolean[] tpHits = new boolean[5];
    private final boolean[] tpFilled = new boolean[5];
    private double initialQuantity;
    private double autoTpPrice = Double.NaN;
    private double fracTpPrice = Double.NaN;
    private double lastFracHigh = Double.NaN;
    private double lastFracLow = Double.NaN;

    // Auto-TP learning
    private final List<Double> autoMfeWinAtr = new ArrayList<>();
    private double cycleMfeAtr;
    private double autoEntryAtr = Double.NaN;
    private boolean autoCycleOpen;
    private double tradePnl;

    // Equity guard
    private double eqPeak = Double.NaN;

    public SniperFusionStrategy(Config config, CostModel costs, RiskConfig risk) {
        super(costs, risk);
        this.config = config;
        this.ema9 = new Ema(9);
        this.ema21 = new Ema(21);
        this.vwap = new Vwap();
        this.atr = new Atr(config.atrLen());
        this.rsi = new Rsi(config.rsiLength());
        this.macd = new Macd(12, 26, 9);
        this.adx = new Adx(14);
        this.volAvg = new Sma(20);
        this.trendEma = new Ema(config.trendEmaLen());
        this.mtfEma = new Ema(config.trendEmaLen());
        this.volSma = new Sma(config.volLookback());
        this.atrBase = new Sma(config.atrMaLen());
        this.exitEma = new Ema(config.exitEmaLength());
        this.fractals = new Pivots(config.fractalLen(), config.fractalLen());
        java.util.Arrays.fill(tpPrices, Double.NaN);
    }

    /** Default: SniperFusion v3.1 preset with the standard cost model. */
    public SniperFusionStrategy() {
        this(Config.v31(), CostModel.standard(),
                new RiskConfig(10_000, 1.5, 1.0, 100.0, 0, 1_000_000));
    }

    @Override
    public String name() {
        return config.strategyName();
    }

    /** Attach the 15m MTF series (EMA-34 trend filter). */
    public void attachMtfSeries(BarSeries series) {
        this.mtfSeries = series;
        this.mtfConsumed = 0;
    }

    /** Attach the 5m series (RSI-14 sniper feature). */
    public void attachRsi5mSeries(BarSeries series) {
        this.rsi5mSeries = series;
        this.rsi5mConsumed = 0;
    }

    @Override
    protected void beforeBar(Candle bar) {
        consumeAuxSeries();

        prevEma9 = ema9.value();
        prevEma21 = ema21.value();
        prevClose = closeHist.isEmpty() ? Double.NaN : closeHist.peekLast();
        prevRsi = curRsi;
        prevTrendEmaValue = trendEma.value();
        prevExitEmaValue = exitEma.value();
        eqPeak = Double.isNaN(eqPeak) ? equity : Math.max(eqPeak, equity);

        ema9.update(bar.close());
        ema21.update(bar.close());
        vwap.update(bar);
        atr.update(bar);
        curRsi = rsi.update(bar.close());
        macd.update(bar.close());
        adx.update(bar);
        volAvg.update(bar.volume());
        trendEma.update(bar.close());
        volSma.update(bar.volume());
        atrBase.update(atr.value());
        exitEma.update(bar.close());
        fractals.update(bar);
        if (!Double.isNaN(fractals.pivotHigh())) {
            lastFracHigh = fractals.pivotHigh();
        }
        if (!Double.isNaN(fractals.pivotLow())) {
            lastFracLow = fractals.pivotLow();
        }

        closeHist.addLast(bar.close());
        // Pine sums close[i] - close[i+1] for i = 1..histLen, so the current close
        // plus histLen + 1 earlier closes are required.
        while (closeHist.size() > config.historyBars() + 2) {
            closeHist.removeFirst();
        }

        updateQuantumMemory();
        updateFractalTp(bar);
        updateCycleMfe(bar);

        barIndex++;
        prevBar = bar;
    }

    private void consumeAuxSeries() {
        if (mtfSeries != null) {
            while (mtfConsumed < mtfSeries.size()) {
                Candle h = mtfSeries.get(mtfConsumed);
                mtfEma.update(h.close());
                mtfPairs.addFirst(new double[]{h.close(), mtfEma.value()});
                while (mtfPairs.size() > 3) {
                    mtfPairs.removeLast();
                }
                mtfConsumed++;
            }
        }
        if (rsi5mSeries != null) {
            while (rsi5mConsumed < rsi5mSeries.size()) {
                Candle h = rsi5mSeries.get(rsi5mConsumed);
                rsi5mValues.addFirst(rsi5mInd.update(h.close()));
                while (rsi5mValues.size() > 3) {
                    rsi5mValues.removeLast();
                }
                rsi5mConsumed++;
            }
        }
    }

    /** MTF bull/bear with Pine [1] + lookahead_off double shift (2nd newest HTF bar). */
    private boolean mtfBull() {
        if (mtfPairs.size() < 3) {
            return false;
        }
        double[][] p = mtfPairs.toArray(new double[0][]);
        return p[1][0] > p[1][1] && p[1][1] > p[2][1];
    }

    private boolean mtfBear() {
        if (mtfPairs.size() < 3) {
            return false;
        }
        double[][] p = mtfPairs.toArray(new double[0][]);
        return p[1][0] < p[1][1] && p[1][1] < p[2][1];
    }

    /** RSI-5m with [1] shift (2nd newest confirmed value); NaN when unavailable. */
    private double rsi5m() {
        if (rsi5mValues.size() < 2) {
            return Double.NaN;
        }
        return rsi5mValues.toArray(new Double[0])[1];
    }

    private static boolean strictBull(Candle c) {
        return c.close() > c.open();
    }

    private static boolean strictBear(Candle c) {
        return c.close() < c.open();
    }

    // --- Quantum core ---

    private int trendDir;
    private double stateMomentum;
    private double confidence;
    private int memoryBias;
    private int preferredDir;

    private void updateQuantumMemory() {
        int histLen = Math.min(config.historyBars(), 4096);
        double[] closes = closeHist.toArray(new Double[0]);
        int n = closes.length;
        double upCount = 0;
        double downCount = 0;
        // Pine: close[i] - close[i + 1] for i = 1..histLen (previous bars only).
        int maxI = Math.min(histLen, n - 2);
        for (int i = 1; i <= maxI; i++) {
            double chg = closes[n - 1 - i] - closes[n - 2 - i];
            double weight = 1.0 + ((histLen - i) / (double) histLen);
            if (chg > 0) {
                upCount += weight;
            } else if (chg < 0) {
                downCount += weight;
            }
        }
        double totalMoves = upCount + downCount;
        double bullProb = totalMoves > 0 ? upCount / totalMoves : 0.0;
        double bearProb = totalMoves > 0 ? downCount / totalMoves : 0.0;
        trendDir = bullProb > bearProb ? 1 : bearProb > bullProb ? -1 : 0;
        stateMomentum = bullProb > bearProb ? bullProb - bearProb
                : bearProb > bullProb ? bearProb - bullProb : 0.0;
        confidence = Math.max(bullProb, bearProb);

        double memoryInput = trendDir == 1 ? (0.18 + stateMomentum * 0.30)
                : trendDir == -1 ? -(0.18 + stateMomentum * 0.30) : 0.0;
        qMemory = Math.max(-1.0, Math.min(1.0, qMemory * config.memoryDecay() + memoryInput));
        memoryBias = qMemory > config.memoryThreshold() ? 1
                : qMemory < -config.memoryThreshold() ? -1 : 0;
        preferredDir = trendDir != 0 ? trendDir : memoryBias;
    }

    // --- Signal computation ---

    private record SignalState(boolean longSignal, boolean shortSignal,
                               boolean rawLong, boolean rawShort) {
    }

    private SignalState computeSignals(Candle bar) {
        double vwapValue = vwap.value();
        double rsiValue = curRsi;
        double rsi5m = rsi5m();
        double adxValue = adx.value();

        double emaSlope = trendEma.value() - prevTrendEma();
        boolean emaBull = bar.close() > trendEma.value() && emaSlope > 0;
        boolean emaBear = bar.close() < trendEma.value() && emaSlope < 0;

        boolean volOK = !Double.isNaN(volSma.value()) && bar.volume() > volSma.value() * config.volMultiplier();
        boolean atrOK = !config.useATRfilter()
                || (!Double.isNaN(atrBase.value()) && atr.value() >= atrBase.value() * config.atrMultiplier());

        double candleRange = Math.max(bar.range(), 1e-8);
        double bodyRatio = bar.body() / candleRange;
        boolean bullCandle = strictBull(bar) && bodyRatio >= config.bodyRatioMin();
        boolean bearCandle = strictBear(bar) && bodyRatio >= config.bodyRatioMin();

        // Sniper scores (7 features each side)
        int bullSniper = 0;
        int bearSniper = 0;
        if (bar.close() > vwapValue) bullSniper++; else if (bar.close() < vwapValue) bearSniper++;
        if (rsiValue > 50) bullSniper++; else if (rsiValue < 50) bearSniper++;
        if (macd.macdLine() > macd.signalLine()) bullSniper++; else if (macd.macdLine() < macd.signalLine()) bearSniper++;
        if (ema9.value() > ema21.value()) bullSniper++; else if (ema9.value() < ema21.value()) bearSniper++;
        if (adxValue > 25 && bar.close() > ema9.value()) bullSniper++;
        if (adxValue > 25 && bar.close() < ema9.value()) bearSniper++;
        if (bar.volume() > volAvg.value() && strictBull(bar)) bullSniper++;
        if (bar.volume() > volAvg.value() && strictBear(bar)) bearSniper++;
        if (rsi5m > 50) bullSniper++; else if (rsi5m < 50) bearSniper++;
        double bullPct = bullSniper / 7.0 * 100.0;
        double bearPct = bearSniper / 7.0 * 100.0;
        double biasDiff = bullPct - bearPct;

        boolean sniperLongBias = bullPct > bearPct && bullPct >= config.sniperMinPct();
        boolean sniperShortBias = bearPct > bullPct && bearPct >= config.sniperMinPct();
        boolean emaCrossUp = !Double.isNaN(prevEma9) && !Double.isNaN(prevEma21)
                && prevEma9 <= prevEma21 && ema9.value() > ema21.value();
        boolean emaCrossDn = !Double.isNaN(prevEma9) && !Double.isNaN(prevEma21)
                && prevEma9 >= prevEma21 && ema9.value() < ema21.value();
        boolean sniperLongTrigger = config.useSniperCrossTrigger() && emaCrossUp && sniperLongBias
                && bar.close() > vwapValue && macd.macdLine() > macd.signalLine() && rsi5m > 50;
        boolean sniperShortTrigger = config.useSniperCrossTrigger() && emaCrossDn && sniperShortBias
                && bar.close() < vwapValue && macd.macdLine() < macd.signalLine() && rsi5m < 50;

        int confidenceScore = confidence >= config.confThreshold() ? 1 : 0;
        int momentumScore = stateMomentum >= config.momentumThreshold() ? 1 : 0;

        int longScore = (preferredDir == 1 ? 2 : 0) + (trendDir == 1 ? 1 : 0) + (memoryBias == 1 ? 1 : 0)
                + confidenceScore + momentumScore
                + (!config.useEMAfilter() || emaBull ? 1 : 0)
                + (!config.useMTFfilter() || mtfBull() ? 1 : 0)
                + (!config.useVolFilter() || volOK ? 1 : 0)
                + (atrOK ? 1 : 0)
                + (!config.useCandleFilter() || bullCandle ? 1 : 0)
                + (bullPct > bearPct ? 2 : 0)
                + (biasDiff >= config.strongBiasDiff() ? 1 : 0)
                + (bar.close() > vwapValue ? 1 : 0)
                + (macd.macdLine() > macd.signalLine() ? 1 : 0)
                + (adxValue > 25 ? 1 : 0)
                + (rsi5m > 50 ? 1 : 0);
        int shortScore = (preferredDir == -1 ? 2 : 0) + (trendDir == -1 ? 1 : 0) + (memoryBias == -1 ? 1 : 0)
                + confidenceScore + momentumScore
                + (!config.useEMAfilter() || emaBear ? 1 : 0)
                + (!config.useMTFfilter() || mtfBear() ? 1 : 0)
                + (!config.useVolFilter() || volOK ? 1 : 0)
                + (atrOK ? 1 : 0)
                + (!config.useCandleFilter() || bearCandle ? 1 : 0)
                + (bearPct > bullPct ? 2 : 0)
                + (-biasDiff >= config.strongBiasDiff() ? 1 : 0)
                + (bar.close() < vwapValue ? 1 : 0)
                + (macd.macdLine() < macd.signalLine() ? 1 : 0)
                + (adxValue > 25 ? 1 : 0)
                + (rsi5m < 50 ? 1 : 0);

        int longEdge = longScore - shortScore;
        int shortEdge = shortScore - longScore;

        long intervalBars = Math.max(1, (long) Math.ceil(config.signalIntervalMin() * 60_000.0 / config.barDurationMillis()));
        boolean newCheck = lastSignalBarIndex < 0 || barIndex - 1 - lastSignalBarIndex >= intervalBars;
        boolean longRearmOK = Double.isNaN(lastSignalPrice) || lastSignalType != 1
                || bar.close() >= lastSignalPrice + atr.value() * config.minMoveAtr();
        boolean shortRearmOK = Double.isNaN(lastSignalPrice) || lastSignalType != -1
                || bar.close() <= lastSignalPrice - atr.value() * config.minMoveAtr();
        boolean longBiasGate = !config.useSniperBiasFilter() || sniperLongBias || biasDiff >= config.strongBiasDiff();
        boolean shortBiasGate = !config.useSniperBiasFilter() || sniperShortBias || -biasDiff >= config.strongBiasDiff();

        boolean rawLong = inSession(bar) && newCheck && longRearmOK && longBiasGate
                && longScore >= config.signalScoreMin() && longEdge >= config.signalEdgeMin();
        boolean rawShort = inSession(bar) && newCheck && shortRearmOK && shortBiasGate
                && shortScore >= config.signalScoreMin() && shortEdge >= config.signalEdgeMin();
        rawLong = rawLong || sniperLongTrigger;
        rawShort = rawShort || sniperShortTrigger;

        if (rawLong && rawShort) {
            if (bullPct >= bearPct) {
                rawShort = false;
            } else {
                rawLong = false;
            }
        }
        return new SignalState(rawLong, rawShort, rawLong, rawShort);
    }

    private double prevTrendEma() {
        return prevTrendEmaValue;
    }

    private double prevTrendEmaValue = Double.NaN;

    private boolean inSession(Candle bar) {
        if (!config.useTimeFilter()) {
            return true;
        }
        int hour = Instant.ofEpochMilli(bar.openTimeMillis())
                .atOffset(ZoneOffset.UTC).get(ChronoField.HOUR_OF_DAY);
        return config.startHour() <= config.endHour()
                ? (hour >= config.startHour() && hour < config.endHour())
                : (hour >= config.startHour() || hour < config.endHour());
    }

    private boolean eqGuardActive() {
        return config.useEqGuard() && !Double.isNaN(eqPeak) && eqPeak > 0
                && equity <= eqPeak * (1.0 - config.maxEqDrawdownPct() / 100.0);
    }

    @Override
    protected void onManagePosition(Candle bar, List<Signal> signals) {
        // 1) Stop check against the stop that was active BEFORE this bar. Trailing,
        //    profit-lock and TP ratchet updates below only affect subsequent bars,
        //    which avoids intrabar look-ahead (high/low ordering is unknown).
        double stopFill = stopFillPrice(side, stopLoss, bar);
        if (!Double.isNaN(stopFill)) {
            Signal.Side stoppedSide = side;
            Signal.Side reverseTo = reversalTarget(stoppedSide, bar);
            recordTradeClose(stopFill);
            requestExit(1.0, stopFill, reverseTo != null ? "Stop Loss (Reversal)" : "Stop Loss", signals);
            if (reverseTo != null) {
                double qty = entryQuantity(bar.close());
                requestEntry(reverseTo, qty, signals, reverseTo == Signal.Side.SHORT ? "Reverse Short" : "Reverse Long");
                lastSignalBarIndex = barIndex - 1;
                lastSignalType = reverseTo == Signal.Side.SHORT ? -1 : 1;
                lastSignalPrice = bar.close();
            }
            resetPositionState();
            return;
        }

        boolean trailEffective = config.useTrailingStop() || config.exitMode() == ExitMode.TRAILING_FROM_TOP;

        if (isLong()) {
            highestSinceEntry = Math.max(highestSinceEntry, bar.high());
            if (trailEffective) {
                double reachedR = config.tslActivationInAtr()
                        ? (highestSinceEntry - entryPrice) / atr.value()
                        : (entryRisk > 0 ? (highestSinceEntry - entryPrice) / entryRisk : 0);
                if (reachedR >= config.tslActivationR()) {
                    tslActive = true;
                }
                if (tslActive) {
                    double newTsl = highestSinceEntry - atr.value() * config.tslAtrMultiplier();
                    trailingStopPrice = Double.isNaN(trailingStopPrice) ? newTsl : Math.max(trailingStopPrice, newTsl);
                }
            }
            if (config.useProfitLock() && entryRisk > 0) {
                double reachedR = (highestSinceEntry - entryPrice) / entryRisk;
                if (reachedR >= 2.0) {
                    double lockCand = entryPrice + (reachedR - config.plGivebackR()) * entryRisk;
                    profitLockPrice = Double.isNaN(profitLockPrice) ? lockCand : Math.max(profitLockPrice, lockCand);
                }
            }
        } else if (isShort()) {
            lowestSinceEntry = Math.min(lowestSinceEntry, bar.low());
            if (trailEffective) {
                double reachedR = config.tslActivationInAtr()
                        ? (entryPrice - lowestSinceEntry) / atr.value()
                        : (entryRisk > 0 ? (entryPrice - lowestSinceEntry) / entryRisk : 0);
                if (reachedR >= config.tslActivationR()) {
                    tslActive = true;
                }
                if (tslActive) {
                    double newTsl = lowestSinceEntry + atr.value() * config.tslAtrMultiplier();
                    trailingStopPrice = Double.isNaN(trailingStopPrice) ? newTsl : Math.min(trailingStopPrice, newTsl);
                }
            }
            if (config.useProfitLock() && entryRisk > 0) {
                double reachedR = (entryPrice - lowestSinceEntry) / entryRisk;
                if (reachedR >= 2.0) {
                    double lockCand = entryPrice - (reachedR - config.plGivebackR()) * entryRisk;
                    profitLockPrice = Double.isNaN(profitLockPrice) ? lockCand : Math.min(profitLockPrice, lockCand);
                }
            }
        }

        double effStop = stopLoss;
        if (trailEffective && tslActive && !Double.isNaN(trailingStopPrice)) {
            effStop = isLong() ? Math.max(effStop, trailingStopPrice) : Math.min(effStop, trailingStopPrice);
        }
        if (!Double.isNaN(profitLockPrice)) {
            effStop = isLong() ? Math.max(effStop, profitLockPrice) : Math.min(effStop, profitLockPrice);
        }
        // TP ratchet: stop floor = highest touched TP level (sticky, never retreats).
        if (config.tpRatchet()) {
            for (int i = 4; i >= 0; i--) {
                if (tpHits[i] && !Double.isNaN(tpPrices[i])) {
                    effStop = isLong() ? Math.max(effStop, tpPrices[i]) : Math.min(effStop, tpPrices[i]);
                    break;
                }
            }
        }
        stopLoss = effStop;

        // Sticky TP touch flags for this bar (drive the early-exit gate and the ratchet).
        for (int i = 0; i < 5; i++) {
            if (!tpHits[i] && !Double.isNaN(tpPrices[i])
                    && !Double.isNaN(takeProfitFillPrice(side, tpPrices[i], bar))) {
                tpHits[i] = true;
            }
        }

        // TP ladder partials: each 20 % of the ORIGINAL position, sequential on the same bar.
        if (config.exitMode() == ExitMode.TP_LADDER && config.useTakeProfits()) {
            for (int i = 0; i < 5 && !isFlat(); i++) {
                if (!tpFilled[i] && !Double.isNaN(tpPrices[i])) {
                    double tpFill = takeProfitFillPrice(side, tpPrices[i], bar);
                    if (!Double.isNaN(tpFill)) {
                        tpFilled[i] = true;
                        double fraction = Math.min(1.0, 0.2 * initialQuantity / quantity);
                        recordTradeClose(tpFill, fraction);
                        requestExit(fraction, tpFill, "TP" + (i + 1), signals);
                    }
                }
            }
        } else if (config.exitMode() == ExitMode.AUTO_TP && !Double.isNaN(autoTpPrice)) {
            double tpFill = takeProfitFillPrice(side, autoTpPrice, bar);
            if (!Double.isNaN(tpFill)) {
                recordTradeClose(tpFill);
                requestExit(1.0, tpFill, "Auto TP", signals);
                resetPositionState();
                return;
            }
        } else if (config.exitMode() == ExitMode.FRACTAL_TP && !Double.isNaN(fracTpPrice)) {
            double tpFill = takeProfitFillPrice(side, fracTpPrice, bar);
            if (!Double.isNaN(tpFill)) {
                recordTradeClose(tpFill);
                requestExit(1.0, tpFill, "Fractal TP", signals);
                resetPositionState();
                return;
            }
        }

        // Early exits & opposite-signal close (after hold gate).
        long barsInTrade = entryBarNum < 0 ? 0 : barIndex - 1 - entryBarNum;
        boolean holdGatePassed = barsInTrade >= config.minHoldBars();
        if (!holdGatePassed) {
            return;
        }
        SignalState sig = computeSignals(bar);
        boolean earlyLongExitRaw = config.useEarlyExit() && (crossesBelowEma(bar)
                || (config.useRsiExit() && rsiExhaustionLong())
                || bearishEngulfing(bar));
        boolean earlyShortExitRaw = config.useEarlyExit() && (crossesAboveEma(bar)
                || (config.useRsiExit() && rsiExhaustionShort())
                || bullishEngulfing(bar));
        boolean tp1Gate = !config.earlyExitAfterTP1() || tpHits[0];
        boolean closeLongNow = isLong() && ((earlyLongExitRaw && tp1Gate)
                || (config.useCloseActionForExit() && sig.rawShort()));
        boolean closeShortNow = isShort() && ((earlyShortExitRaw && tp1Gate)
                || (config.useCloseActionForExit() && sig.rawLong()));
        if (closeLongNow || closeShortNow) {
            recordTradeClose(bar.close());
            requestExit(1.0, bar.close(), "Early / Opposite Exit", signals);
            resetPositionState();
        }
    }

    /**
     * Side to reverse into after a stop-out, or {@code null} for a plain stop.
     * SAR (v3.1): only a long stop-out flips to short, regardless of bias.
     * BIAS_GATED_BOTH (v2.6): either side flips when the 5m bias agrees, the
     * session is open and TP5 was not reached (TP5 means a full ladder exit).
     */
    private Signal.Side reversalTarget(Signal.Side stoppedSide, Candle bar) {
        switch (config.reversalMode()) {
            case SAR_LONG_ONLY:
                return stoppedSide == Signal.Side.LONG && config.allowShorts() && !eqGuardActive()
                        ? Signal.Side.SHORT : null;
            case BIAS_GATED_BOTH:
                if (tpHits[4] || !inSession(bar)) {
                    return null;
                }
                if (stoppedSide == Signal.Side.LONG && config.allowShorts() && mtfBear()) {
                    return Signal.Side.SHORT;
                }
                if (stoppedSide == Signal.Side.SHORT && config.allowLongs() && mtfBull()) {
                    return Signal.Side.LONG;
                }
                return null;
            case NONE:
            default:
                return null;
        }
    }

    private boolean crossesBelowEma(Candle bar) {
        return !Double.isNaN(prevClose) && prevClose >= prevExitEma()
                && bar.close() < exitEma.value();
    }

    private boolean crossesAboveEma(Candle bar) {
        return !Double.isNaN(prevClose) && prevClose <= prevExitEma()
                && bar.close() > exitEma.value();
    }

    private double prevExitEma() {
        return prevExitEmaValue;
    }

    private double prevExitEmaValue = Double.NaN;

    private boolean rsiExhaustionLong() {
        return !Double.isNaN(prevRsi) && prevRsi > config.rsiOverbought() && curRsi < config.rsiOverbought();
    }

    private boolean rsiExhaustionShort() {
        return !Double.isNaN(prevRsi) && prevRsi < config.rsiOversold() && curRsi > config.rsiOversold();
    }

    private boolean bullishEngulfing(Candle bar) {
        return prevBar != null && strictBull(bar) && !strictBull(prevBar)
                && bar.close() > prevBar.open() && bar.open() < prevBar.close();
    }

    private boolean bearishEngulfing(Candle bar) {
        return prevBar != null && strictBear(bar) && !strictBear(prevBar)
                && bar.close() < prevBar.open() && bar.open() > prevBar.close();
    }

    @Override
    protected void onEvaluateEntries(Candle bar, List<Signal> signals) {
        SignalState sig = computeSignals(bar);
        boolean actionAvailable = lastActionBarIndex < 0 || barIndex - 1 != lastActionBarIndex;
        if (!actionAvailable || eqGuardActive()) {
            return;
        }
        if (sig.longSignal() && config.allowLongs()) {
            double qty = entryQuantity(bar.close());
            if (qty > 0) {
                requestEntry(Signal.Side.LONG, qty, signals, "Long Entry");
                markSignal(bar, 1);
            }
        } else if (sig.shortSignal() && config.allowShorts()) {
            double qty = entryQuantity(bar.close());
            if (qty > 0) {
                requestEntry(Signal.Side.SHORT, qty, signals, "Short Entry");
                markSignal(bar, -1);
            }
        }
    }

    private void markSignal(Candle bar, int type) {
        lastActionBarIndex = barIndex - 1;
        lastSignalBarIndex = barIndex - 1;
        lastSignalType = type;
        lastSignalPrice = bar.close();
    }

    private double entryQuantity(double refPrice) {
        if (!config.useRiskSizing()) {
            return equity / refPrice;
        }
        double stopDist = atr.value() * config.slAtrMultiplier();
        double riskAmt = equity * config.riskPerTradePct() / 100.0;
        double qtyByRisk = stopDist > 0 ? riskAmt / stopDist : 0.0;
        double maxQtyByEquity = refPrice > 0 ? (equity * config.maxPosPctOfEquity() / 100.0) / refPrice : 0.0;
        return Math.min(qtyByRisk, maxQtyByEquity);
    }

    @Override
    protected void onEntryFilled(Candle bar) {
        // Re-anchor to the actual fill price (Pine: position_avg_price).
        entryRisk = atr.value() * config.slAtrMultiplier();
        stopLoss = isLong() ? entryPrice - entryRisk : entryPrice + entryRisk;
        highestSinceEntry = isLong() ? bar.high() : Double.NaN;
        lowestSinceEntry = isShort() ? bar.low() : Double.NaN;
        trailingStopPrice = Double.NaN;
        profitLockPrice = Double.NaN;
        tslActive = false;
        entryBarNum = barIndex - 1;
        tradePnl = 0;
        cycleMfeAtr = 0;
        autoEntryAtr = atr.value();
        autoCycleOpen = true;
        initialQuantity = quantity;
        for (int i = 0; i < 5; i++) {
            tpHits[i] = false;
            tpFilled[i] = false;
            tpPrices[i] = config.exitMode() != ExitMode.TP_LADDER ? Double.NaN
                    : isLong()
                    ? entryPrice + entryRisk * config.tpStepR() * (i + 1)
                    : entryPrice - entryRisk * config.tpStepR() * (i + 1);
        }
        autoTpPrice = config.exitMode() == ExitMode.AUTO_TP
                ? (isLong() ? entryPrice + autoTpDist(entryRisk) : entryPrice - autoTpDist(entryRisk))
                : Double.NaN;
        fracTpPrice = config.exitMode() == ExitMode.FRACTAL_TP
                ? (isLong()
                        ? (!Double.isNaN(lastFracHigh) && lastFracHigh > entryPrice ? lastFracHigh : entryPrice + entryRisk * config.exitFallbackR())
                        : (!Double.isNaN(lastFracLow) && lastFracLow < entryPrice ? lastFracLow : entryPrice - entryRisk * config.exitFallbackR()))
                : Double.NaN;
        if (config.exitMode() != ExitMode.TP_LADDER) {
            // Single-target modes expose their target as TP1 for the early-exit gate.
            tpPrices[0] = config.exitMode() == ExitMode.AUTO_TP ? autoTpPrice : fracTpPrice;
        }
    }

    private double autoTpDist(double riskDist) {
        double d = riskDist * config.exitFallbackR();
        if (autoMfeWinAtr.size() >= config.autoTpMinSamples() && atr.value() > 0) {
            double q = quantile(autoMfeWinAtr, config.autoTpQuantile());
            d = Math.max(riskDist * config.autoTpMinR(),
                    Math.min(riskDist * config.autoTpMaxR(), q * atr.value()));
        }
        return d;
    }

    private static double quantile(List<Double> values, double pct) {
        if (values.isEmpty()) {
            return Double.NaN;
        }
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compareTo);
        double pos = (sorted.size() - 1) * Math.max(0.0, Math.min(100.0, pct)) * 0.01;
        int lo = (int) Math.floor(pos);
        int hi = (int) Math.ceil(pos);
        double loV = sorted.get(lo);
        double hiV = sorted.get(hi);
        return lo == hi ? loV : loV + (hiV - loV) * (pos - lo);
    }

    private void updateFractalTp(Candle bar) {
        if (config.exitMode() != ExitMode.FRACTAL_TP || isFlat()) {
            return;
        }
        if (isLong() && !Double.isNaN(fractals.pivotHigh()) && fractals.pivotHigh() > entryPrice) {
            fracTpPrice = Double.isNaN(fracTpPrice) ? fractals.pivotHigh()
                    : Math.max(fracTpPrice, fractals.pivotHigh());
            tpPrices[0] = fracTpPrice;
        }
        if (isShort() && !Double.isNaN(fractals.pivotLow()) && fractals.pivotLow() < entryPrice) {
            fracTpPrice = Double.isNaN(fracTpPrice) ? fractals.pivotLow()
                    : Math.min(fracTpPrice, fractals.pivotLow());
            tpPrices[0] = fracTpPrice;
        }
    }

    private void updateCycleMfe(Candle bar) {
        if (!autoCycleOpen || isFlat() || Double.isNaN(autoEntryAtr) || autoEntryAtr <= 0) {
            return;
        }
        if (isLong()) {
            cycleMfeAtr = Math.max(cycleMfeAtr, (bar.high() - entryPrice) / autoEntryAtr);
        } else if (isShort()) {
            cycleMfeAtr = Math.max(cycleMfeAtr, (entryPrice - bar.low()) / autoEntryAtr);
        }
    }

    private void recordTradeClose(double exitPrice) {
        recordTradeClose(exitPrice, 1.0);
    }

    private void recordTradeClose(double exitPrice, double fraction) {
        double pnl = (isLong() ? exitPrice - entryPrice : entryPrice - exitPrice) * quantity * fraction;
        tradePnl += pnl;
    }

    private void resetPositionState() {
        // Auto-TP learning: push MFE of winning cycles.
        if (autoCycleOpen && tradePnl > 0) {
            autoMfeWinAtr.add(cycleMfeAtr);
            while (autoMfeWinAtr.size() > config.autoTpLookback()) {
                autoMfeWinAtr.remove(0);
            }
        }
        autoCycleOpen = false;
        cycleMfeAtr = 0;
        autoEntryAtr = Double.NaN;
        autoTpPrice = Double.NaN;
        fracTpPrice = Double.NaN;
        entryRisk = Double.NaN;
        trailingStopPrice = Double.NaN;
        profitLockPrice = Double.NaN;
        highestSinceEntry = Double.NaN;
        lowestSinceEntry = Double.NaN;
        tslActive = false;
        entryBarNum = -1;
        java.util.Arrays.fill(tpPrices, Double.NaN);
        java.util.Arrays.fill(tpHits, false);
        java.util.Arrays.fill(tpFilled, false);
        initialQuantity = 0;
        tradePnl = 0;
    }

    @Override
    public void reset() {
        ema9.reset();
        ema21.reset();
        vwap.reset();
        atr.reset();
        rsi.reset();
        macd.reset();
        adx.reset();
        volAvg.reset();
        trendEma.reset();
        volSma.reset();
        atrBase.reset();
        exitEma.reset();
        fractals.reset();
        closeHist.clear();
        qMemory = 0;
        prevEma9 = Double.NaN;
        prevEma21 = Double.NaN;
        prevClose = Double.NaN;
        prevRsi = Double.NaN;
        prevBar = null;
        mtfEma.reset();
        mtfPairs.clear();
        rsi5mInd.reset();
        rsi5mValues.clear();
        barIndex = 0;
        lastSignalBarIndex = -1;
        lastSignalType = 0;
        lastSignalPrice = Double.NaN;
        lastActionBarIndex = -1;
        trendDir = 0;
        stateMomentum = 0;
        confidence = 0;
        memoryBias = 0;
        preferredDir = 0;
        prevTrendEmaValue = Double.NaN;
        prevExitEmaValue = Double.NaN;
        lastFracHigh = Double.NaN;
        lastFracLow = Double.NaN;
        autoMfeWinAtr.clear();
        eqPeak = Double.NaN;
        resetPositionState();
        flatten();
    }
}
