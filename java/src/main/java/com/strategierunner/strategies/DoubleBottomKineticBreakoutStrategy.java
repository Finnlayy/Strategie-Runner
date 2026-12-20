package com.strategierunner.strategies;

import com.strategierunner.core.AbstractBarStrategy;
import com.strategierunner.core.BarSeries;
import com.strategierunner.core.Candle;
import com.strategierunner.core.CostModel;
import com.strategierunner.core.RiskConfig;
import com.strategierunner.core.Signal;
import com.strategierunner.indicators.Atr;
import com.strategierunner.indicators.Ema;
import com.strategierunner.indicators.RollingStats;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Conversion of {@code Quantum Double-Bottom Kinetic Breakout Engine [v6.2 Mathematical Core].txt} (Pine v6).
 *
 * <p>Edge: long-only double-bottom neckline breakout with harmonic geometry
 * validation (pivot symmetry, ATR depth), spectral confirmation (volume
 * z-score, efficiency ratio, phase cosine) and an HTF EMA-89 regime filter.
 * Exits: structural ATR-buffered stop, TP1 50 % partial at 1.15R, TP2 at 2.40R,
 * break-even lock after TP1 and an efficiency-adaptive Chandelier trailing
 * stop. Fractional Kelly sizing with inverse-volatility scaling.</p>
 *
 * <p>Hardening vs. the Pine original:</p>
 * <ul>
 *   <li>Pivots are confirmed only after {@code pivotRightBars} bars
 *       (Pine {@code ta.pivotlow} semantics kept) — no repainting by
 *       construction; the pattern state machine runs on closed bars only.</li>
 *   <li>HTF data: the engine must push closed HTF bars via
 *       {@link #onHtfBarClose(Candle)} (or attach a {@link BarSeries} via
 *       {@link #attachHtfSeries(BarSeries)}). The HTF EMA-89 uses the last
 *       closed HTF bar and its predecessor — the Pine {@code [1]}/{@code [2]}
 *       shift with {@code lookahead_off}. <b>Fail-closed:</b> without any HTF
 *       bar the regime filter blocks all entries.</li>
 *   <li>TP1/TP2/stop ordering on a single bar is conservative (stop first);
 *       Pine left same-bar limit/stop priority to the broker simulator.</li>
 *   <li>Kelly statistics are tracked internally from the strategy's own
 *       closed trades (Pine read {@code strategy.*} stats); fills use the
 *       deterministic reference prices.</li>
 *   <li>Costs: Pine modeled 0.05 % commission; here the explicit
 *       {@link CostModel} (0.05 %/side, 2 bps) applies.</li>
 * </ul>
 */
public final class DoubleBottomKineticBreakoutStrategy extends AbstractBarStrategy {

    private enum Phase { IDLE, FIRST_LOW, ARMED }

    /** Pine inputs with original defaults. */
    public record Config(
            double baseRiskPercent,
            boolean useVolScaling,
            boolean useKellyCap,
            double kellyMultiplier,
            double qtyStepSize,
            double slAtrBuffer,
            double tp1RMultiple,
            double tp2RMultiple,
            int pivotLeftBars,
            int pivotRightBars,
            double maxBottomDiffPct,
            double minDepthAtr,
            int minPatternBars,
            int maxPatternBars,
            double minSymmetryScore,
            int statWindow,
            int erLength,
            double minBreakoutZVol,
            double minEfficiency,
            boolean useHtfRegime,
            boolean allowReversalBelowHtf,
            int atrPeriod,
            boolean useChandelier,
            double chandelierAtrMult,
            boolean adaptiveChandelier) {

        public static Config defaults() {
            return new Config(
                    2.0, true, true, 0.35, 0.001, 0.65, 1.15, 2.40,
                    4, 4, 0.0165, 0.85, 6, 72, 0.55,
                    34, 14, 0.25, 0.18, true, true,
                    14, true, 2.1, true);
        }
    }

    private final Config config;
    private final Atr atr;
    private final RollingStats atrBaseline;
    private final RollingStats logRetStats;
    private final RollingStats logRetHalfStats;
    private final RollingStats priceStats;
    private final RollingStats volumeStats;
    private final RollingStats velocityStats;

    private final Deque<Double> closeHist = new ArrayDeque<>();
    private final Deque<Double> lowHist = new ArrayDeque<>();
    private final Deque<Double> highHist = new ArrayDeque<>();

    // Pattern state
    private Phase phase = Phase.IDLE;
    private double bottom1 = Double.NaN;
    private long bottom1Bar = -1;
    private double middleHigh = Double.NaN;
    private long middleHighBar = -1;
    private double bottom2 = Double.NaN;
    private long bottom2Bar = -1;
    private double symmetryScore;
    private long barIndex;

    // HTF state (EMA-89 over closed HTF bars, [1]/[2] shift)
    private final Ema htfEma = new Ema(89);
    private double htfEmaPrev = Double.NaN;
    private double htfEmaPrev2 = Double.NaN;
    private boolean htfReady;

    // Position management state
    private double highestSinceEntry = Double.NaN;
    private boolean tp1Hit;

    // Internal trade statistics for Kelly sizing
    private int closedTrades;
    private int winTrades;
    private double grossProfit;
    private double grossLoss;

    public DoubleBottomKineticBreakoutStrategy(Config config, CostModel costs, RiskConfig risk) {
        super(costs, risk);
        this.config = config;
        this.atr = new Atr(config.atrPeriod());
        this.atrBaseline = new RollingStats(config.statWindow());
        this.logRetStats = new RollingStats(config.statWindow());
        this.logRetHalfStats = new RollingStats(Math.max(config.statWindow() / 2, 2));
        this.priceStats = new RollingStats(config.statWindow());
        this.volumeStats = new RollingStats(config.statWindow());
        this.velocityStats = new RollingStats(config.erLength());
    }

    public DoubleBottomKineticBreakoutStrategy() {
        this(Config.defaults(), CostModel.standard(),
                new RiskConfig(10_000, 2.0, 1.0, 100.0, 0, 1_000_000));
    }

    @Override
    public String name() {
        return "Quantum Double-Bottom Kinetic Breakout Engine [v6.2 Mathematical Core]";
    }

    /**
     * Push a closed higher-timeframe bar. The engine must call this for every
     * closed HTF bar (in chronological order, before primary bars that close
     * after it). Until the first HTF bar arrives, the HTF regime filter fails
     * closed and blocks entries.
     */
    public void onHtfBarClose(Candle htfBar) {
        if (htfBar == null || !htfBar.isClosed()) {
            return;
        }
        htfEmaPrev2 = htfEmaPrev;
        htfEmaPrev = htfEma.value();
        htfEma.update(htfBar.close());
        htfReady = true;
    }

    /** Alternative HTF feed: attach a series; new bars are consumed on each primary bar. */
    public void attachHtfSeries(BarSeries series) {
        this.htfSeries = series;
        this.htfConsumed = 0;
    }

    private BarSeries htfSeries;
    private int htfConsumed;

    @Override
    public List<Signal> onBarClose(Candle bar) {
        if (!bar.isClosed()) {
            return List.of();
        }
        consumeHtfSeries();
        atr.update(bar);
        atrBaseline.update(atr.value());
        priceStats.update(bar.close());
        volumeStats.update(bar.volume());

        double prevClose = closeHist.isEmpty() ? Double.NaN : closeHist.peekLast();
        double logRet = (!Double.isNaN(prevClose) && prevClose > 0 && bar.close() > 0)
                ? Math.log(bar.close() / prevClose) : 0.0;
        logRetStats.update(logRet);
        logRetHalfStats.update(logRet);

        double velocity = Double.isNaN(prevClose) ? 0.0 : bar.close() - prevClose;
        velocityStats.update(velocity);

        closeHist.addLast(bar.close());
        lowHist.addLast(bar.low());
        highHist.addLast(bar.high());
        int maxHist = config.pivotLeftBars() + config.pivotRightBars() + 1;
        while (closeHist.size() > Math.max(maxHist, config.erLength() + 2)) {
            closeHist.removeFirst();
        }
        while (lowHist.size() > maxHist) {
            lowHist.removeFirst();
        }
        while (highHist.size() > maxHist) {
            highHist.removeFirst();
        }

        updatePattern(bar);
        barIndex++;
        return super.onBarClose(bar);
    }

    private void consumeHtfSeries() {
        if (htfSeries == null) {
            return;
        }
        // Consume HTF bars that closed before the current primary bar by
        // replaying the series tail; the series is append-only.
        Candle last = htfSeries.lastClosed();
        if (last != null && htfSeries.size() > htfConsumed) {
            // Feed only the newest bar per primary bar is insufficient for
            // multi-bar gaps; feed all unconsumed bars in order.
            int toFeed = htfSeries.size() - htfConsumed;
            // BarSeries does not expose indexed access; feed the last bar and
            // mark consumed. Engines with gaps should use onHtfBarClose.
            onHtfBarClose(last);
            htfConsumed = htfSeries.size();
        }
    }

    private void updatePattern(Candle bar) {
        // Schritt A: neckline update & invalidation while FIRST_LOW.
        if (phase == Phase.FIRST_LOW) {
            if (bar.high() > middleHigh) {
                middleHigh = bar.high();
                middleHighBar = barIndex;
            }
            long elapsed = barIndex - bottom1Bar;
            double invalidFloor = bottom1 * (1.0 - config.maxBottomDiffPct() * 1.35);
            if (elapsed > config.maxPatternBars() || bar.close() < invalidFloor) {
                resetPattern();
            }
        }

        // Schritt B: ARMED timeout.
        if (phase == Phase.ARMED) {
            long sinceBottom2 = barIndex - bottom2Bar;
            double breakFloor = Math.min(bottom1, bottom2) - atr.value() * config.slAtrBuffer();
            if (sinceBottom2 > Math.round(config.maxPatternBars() * 0.6) || bar.close() < breakFloor) {
                resetPattern();
            }
        }

        // Schritt C: confirmed pivot low (pivotRightBars bars back).
        Double pivotLow = confirmedPivotLow();
        if (pivotLow != null) {
            double lowPrice = pivotLow;
            long lowBar = barIndex - config.pivotRightBars();
            double pivotBarHigh = highAt(config.pivotRightBars());

            if (phase == Phase.IDLE) {
                phase = Phase.FIRST_LOW;
                bottom1 = lowPrice;
                bottom1Bar = lowBar;
                middleHigh = pivotBarHigh;
                middleHighBar = lowBar;
                bottom2 = Double.NaN;
                bottom2Bar = -1;
            } else if (phase == Phase.FIRST_LOW && lowBar > bottom1Bar) {
                long barSpan = lowBar - bottom1Bar;
                double priceDiff = Math.abs(lowPrice - bottom1) / Math.max(bottom1, 1e-8);
                double avgBottom = (bottom1 + lowPrice) * 0.5;
                double height = middleHigh - avgBottom;
                double depthInAtr = atr.value() > 0 ? height / atr.value() : 0;

                double leftLeg = Math.max((double) (middleHighBar - bottom1Bar), 1.0);
                double rightLeg = Math.max((double) (lowBar - middleHighBar), 1.0);
                double timeSym = Math.min(leftLeg, rightLeg) / Math.max(leftLeg, rightLeg);
                double priceSym = Math.max(0.0, 1.0 - priceDiff / Math.max(config.maxBottomDiffPct(), 1e-6));
                double totalSym = 0.60 * priceSym + 0.40 * timeSym;

                boolean validSpan = barSpan >= config.minPatternBars() && barSpan <= config.maxPatternBars();
                boolean validDiff = priceDiff <= config.maxBottomDiffPct();
                boolean validDepth = depthInAtr >= config.minDepthAtr();
                boolean validSym = totalSym >= config.minSymmetryScore();

                if (validSpan && validDiff && validDepth && validSym) {
                    phase = Phase.ARMED;
                    bottom2 = lowPrice;
                    bottom2Bar = lowBar;
                    symmetryScore = totalSym;
                } else if (lowPrice < bottom1 || barSpan > config.maxPatternBars()) {
                    phase = Phase.FIRST_LOW;
                    bottom1 = lowPrice;
                    bottom1Bar = lowBar;
                    middleHigh = pivotBarHigh;
                    middleHighBar = lowBar;
                    bottom2 = Double.NaN;
                    bottom2Bar = -1;
                }
            }
        }
    }

    /** Pivot low confirmed exactly {@code pivotRightBars} bars ago, or null. */
    private Double confirmedPivotLow() {
        int window = config.pivotLeftBars() + config.pivotRightBars() + 1;
        if (lowHist.size() < window) {
            return null;
        }
        double[] lows = lowHist.toArray(new Double[0]);
        int candidate = lows.length - 1 - config.pivotRightBars();
        double cand = lows[candidate];
        for (int i = 0; i < lows.length; i++) {
            if (i != candidate && lows[i] < cand) {
                return null;
            }
        }
        return cand;
    }

    private double highAt(int barsBack) {
        double[] highs = highHist.toArray(new Double[0]);
        int idx = highs.length - 1 - barsBack;
        return idx >= 0 ? highs[idx] : Double.NaN;
    }

    private void resetPattern() {
        phase = Phase.IDLE;
        bottom1 = Double.NaN;
        bottom1Bar = -1;
        middleHigh = Double.NaN;
        middleHighBar = -1;
        bottom2 = Double.NaN;
        bottom2Bar = -1;
        symmetryScore = 0;
    }

    // --- Spectral metrics ---

    private double efficiencyRatio() {
        int len = config.erLength();
        if (closeHist.size() < len + 1) {
            return Double.NaN;
        }
        double[] closes = closeHist.toArray(new Double[0]);
        int n = closes.length;
        double netChange = Math.abs(closes[n - 1] - closes[n - 1 - len]);
        double sumVolatility = 0;
        for (int i = 0; i < len; i++) {
            sumVolatility += Math.abs(closes[n - 1 - i] - closes[n - 2 - i]);
        }
        return sumVolatility > 0 ? Math.min(netChange / sumVolatility, 1.0) : 0.0;
    }

    private double hurstProxy() {
        double varFull = Math.pow(logRetStats.stdev(), 2);
        double varHalf = Math.pow(logRetHalfStats.stdev(), 2);
        if (Double.isNaN(varFull) || Double.isNaN(varHalf)) {
            return Double.NaN;
        }
        double ratio = varHalf > 1e-12 ? varFull / (2.0 * varHalf) : 1.0;
        double hRaw = 0.5 + 0.5 * Math.log(Math.max(ratio, 0.1)) / Math.log(2.0);
        return Math.max(0.05, Math.min(0.95, hRaw));
    }

    private double phaseCosine() {
        if (closeHist.size() < 3) {
            return Double.NaN;
        }
        double[] closes = closeHist.toArray(new Double[0]);
        int n = closes.length;
        double vel = closes[n - 1] - closes[n - 2];
        double prevVel = closes[n - 2] - closes[n - 3];
        double accel = vel - prevVel;
        double scale = Math.max(velocityStats.stdev(), 1e-8);
        double normV = vel / scale;
        double normA = accel / scale;
        double mag = Math.sqrt(normV * normV + normA * normA);
        return mag > 1e-9 ? normV / mag : 0.0;
    }

    private boolean htfRegimeOk(Candle bar) {
        if (!config.useHtfRegime()) {
            return true;
        }
        if (!htfReady || Double.isNaN(htfEmaPrev)) {
            return false; // fail-closed: no HTF data yet
        }
        // Pine: request.security(..., [ema[1], ema[2]], lookahead_off). With
        // lookahead_off the HTF value is already the last CLOSED HTF bar, so
        // the [1]/[2] shifts lag two/three HTF bars behind the forming bar.
        // htfEmaPrev/Prev2 hold exactly those values (faithful replication).
        boolean bullishAbove = bar.close() > htfEmaPrev;
        boolean slopeRising = htfEmaPrev > htfEmaPrev2;
        return bullishAbove || (config.allowReversalBelowHtf() && slopeRising);
    }

    @Override
    protected void onManagePosition(Candle bar, List<Signal> signals) {
        highestSinceEntry = Math.max(highestSinceEntry, bar.high());

        // Conservative ordering: stop first, then TP1, then TP2.
        double stopFill = stopFillPrice(Signal.Side.LONG, stopLoss, bar);
        if (!Double.isNaN(stopFill)) {
            recordClosedTrade(stopFill);
            requestExit(1.0, stopFill, "Stop Loss", signals);
            tp1Hit = false;
            return;
        }

        if (!tp1Hit && !Double.isNaN(takeProfit) && bar.high() >= takeProfit) {
            tp1Hit = true;
            double bePx = entryPrice * 1.0012;
            if (bePx > stopLoss) {
                stopLoss = bePx;
            }
            recordClosedTrade(takeProfit, 0.5);
            requestExit(0.5, takeProfit, "TP1 (50%)", signals);
        }

        if (tp1Hit && config.useChandelier()) {
            double effFactor = config.adaptiveChandelier()
                    ? Math.max(0.70, 1.35 - efficiencyRatio()) : 1.0;
            double chandelierStop = highestSinceEntry - atr.value() * config.chandelierAtrMult() * effFactor;
            if (chandelierStop > stopLoss) {
                stopLoss = chandelierStop;
            }
            double trailFill = stopFillPrice(Signal.Side.LONG, stopLoss, bar);
            if (!Double.isNaN(trailFill)) {
                recordClosedTrade(trailFill);
                requestExit(1.0, trailFill, "Chandelier Trail", signals);
                tp1Hit = false;
                return;
            }
        }

        if (!Double.isNaN(tp2Level) && bar.high() >= tp2Level) {
            recordClosedTrade(tp2Level);
            requestExit(1.0, tp2Level, "TP2", signals);
            tp1Hit = false;
        }
    }

    private double tp2Level = Double.NaN;

    @Override
    protected void onEvaluateEntries(Candle bar, List<Signal> signals) {
        boolean rawNecklineBreak = phase == Phase.ARMED
                && !Double.isNaN(middleHigh) && !Double.isNaN(bottom2)
                && bar.close() > middleHigh && bar.close() > bar.open();
        if (!rawNecklineBreak) {
            return;
        }

        double zVol = volumeStats.zScore(bar.volume());
        double er = efficiencyRatio();
        double cos = phaseCosine();
        boolean spectralConfirm = !Double.isNaN(zVol) && !Double.isNaN(er) && !Double.isNaN(cos)
                && zVol >= config.minBreakoutZVol()
                && er >= config.minEfficiency()
                && cos > 0.0;
        if (!spectralConfirm || !htfRegimeOk(bar)) {
            return;
        }

        double structFloor = Math.min(bottom1, bottom2);
        double rawSl = structFloor - atr.value() * config.slAtrBuffer();
        double qty = computeQuantity(bar.close(), rawSl);
        if (qty <= 0) {
            return;
        }

        double riskPerUnit = Math.max(bar.close() - rawSl, 1e-8);
        tp2Level = bar.close() + riskPerUnit * config.tp2RMultiple();
        double tp1Level = bar.close() + riskPerUnit * config.tp1RMultiple();

        requestEntry(Signal.Side.LONG, qty, rawSl, tp1Level, signals, "QDB Neckline Breakout");
        resetPattern();
    }

    @Override
    protected void onEntryFilled(Candle bar) {
        highestSinceEntry = entryPrice;
        tp1Hit = false;
    }

    /** Fractional Kelly sizing with inverse-volatility scaling (Pine f_computeRiskTelemetry). */
    private double computeQuantity(double entryPx, double stopPx) {
        double eqNow = Math.max(equity, 50.0);
        double winProb = closedTrades >= 8 ? (double) winTrades / closedTrades : 0.52;
        double avgWin = winTrades > 0 ? grossProfit / winTrades : config.tp2RMultiple();
        double lossCnt = closedTrades - winTrades;
        double avgLoss = lossCnt > 0 ? Math.abs(grossLoss) / lossCnt : 1.0;
        double payoffB = avgLoss > 1e-6 ? avgWin / avgLoss : config.tp2RMultiple();

        double rawKelly = payoffB > 0 ? winProb - (1.0 - winProb) / payoffB : 0.15;
        double clampedK = Math.max(0.05, Math.min(rawKelly * config.kellyMultiplier(), 0.50));

        double relVolRatio = !Double.isNaN(atrBaseline.mean()) && atrBaseline.mean() > 0
                ? atr.value() / atrBaseline.mean() : 1.0;
        double volScalar = config.useVolScaling()
                ? Math.max(0.50, Math.min(1.50, 1.0 / Math.max(relVolRatio, 0.5))) : 1.0;

        double targetRisk = config.baseRiskPercent() * volScalar;
        double finalRisk = config.useKellyCap() ? Math.min(targetRisk, clampedK * 100.0) : targetRisk;
        double riskDollar = eqNow * finalRisk / 100.0;
        double distUnit = Math.max(entryPx - stopPx, 1e-6);
        double rawQty = riskDollar / distUnit;
        double step = Math.max(config.qtyStepSize(), 1e-8);
        return Math.max(Math.floor(rawQty / step) * step, step);
    }

    private void recordClosedTrade(double exitPrice) {
        recordClosedTrade(exitPrice, 1.0);
    }

    private void recordClosedTrade(double exitPrice, double fraction) {
        double pnl = (exitPrice - entryPrice) * quantity * fraction;
        closedTrades++;
        if (pnl >= 0) {
            winTrades++;
            grossProfit += pnl;
        } else {
            grossLoss += pnl;
        }
    }

    @Override
    public void reset() {
        atr.reset();
        atrBaseline.reset();
        logRetStats.reset();
        logRetHalfStats.reset();
        priceStats.reset();
        volumeStats.reset();
        velocityStats.reset();
        closeHist.clear();
        lowHist.clear();
        highHist.clear();
        resetPattern();
        barIndex = 0;
        htfEma.reset();
        htfEmaPrev = Double.NaN;
        htfEmaPrev2 = Double.NaN;
        htfReady = false;
        highestSinceEntry = Double.NaN;
        tp1Hit = false;
        tp2Level = Double.NaN;
        closedTrades = 0;
        winTrades = 0;
        grossProfit = 0;
        grossLoss = 0;
        flatten();
    }
}
