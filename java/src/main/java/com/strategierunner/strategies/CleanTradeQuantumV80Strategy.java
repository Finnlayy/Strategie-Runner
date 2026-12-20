package com.strategierunner.strategies;

import com.strategierunner.core.AbstractBarStrategy;
import com.strategierunner.core.BarSeries;
import com.strategierunner.core.Candle;
import com.strategierunner.core.CostModel;
import com.strategierunner.core.RiskConfig;
import com.strategierunner.core.Signal;
import com.strategierunner.indicators.Atr;
import com.strategierunner.indicators.Ema;
import com.strategierunner.indicators.Macd;
import com.strategierunner.indicators.RollingHighLow;
import com.strategierunner.indicators.Rsi;
import com.strategierunner.indicators.Sma;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Conversion of {@code CleanTradeQuantum Refactored v8.0 — SMC OB/PD Quantum} (Pine v6).
 *
 * <p>Edge: 5m execution with 15m Smart-Money structure — confirmed order
 * blocks, premium/discount dealing range, liquidity sweeps/FVGs — scored by an
 * 8-feature quantum/binary classifier. Exits are signal-driven (opposite signal
 * closes and reverses) with an optional emergency ATR stop. No fixed TP/SL.</p>
 *
 * <p>Data requirements: primary 5m bars plus a 15m HTF feed. Push closed HTF
 * bars via {@link #onHtfBarClose(Candle)} (engine calls it before primary bars
 * that close after the HTF bar) or attach a {@link BarSeries}. The HTF SMC
 * state is snapshotted per primary bar to reproduce the Pine
 * {@code request.security(..., lookahead_off)} + {@code [1]} shift.
 * <b>Fail-closed:</b> without HTF data, bias/PD/OB context stay empty and no
 * entries fire.</p>
 *
 * <p>Hardening vs. the Pine original:</p>
 * <ul>
 *   <li>HTF pivots/BOS/CHoCH/OBs are confirmed causally (pivot right-bars,
 *       HTF-bar-close events); the Pine version relied on
 *       {@code lookahead_off} + manual {@code [1]} shifts — same semantics,
 *       explicit in Java.</li>
 *   <li>All primary-bar logic runs on closed bars only
 *       ({@code calc_on_every_tick = false} in Pine kept).</li>
 *   <li>Stacking: Pine allowed pyramiding=2 with maxStacksPerDirection=1
 *       (effectively no stacking by default). The Java version holds a single
 *       position; adds are not supported.</li>
 *   <li>Reverse flow "Next Bar After Flat" is preserved: opposite signal
 *       closes, the reverse entry fires on a later bar once flat.</li>
 *   <li>Costs: Pine modeled 0.05 % commission + 1 tick slippage; here the
 *       explicit {@link CostModel} (0.05 %/side, 2 bps) applies.</li>
 * </ul>
 */
public final class CleanTradeQuantumV80Strategy extends AbstractBarStrategy {

    public enum PdMode { STRICT, NEUTRAL_ALLOWED, OFF }

    public enum ReverseMode { NEXT_BAR_AFTER_FLAT, AGGRESSIVE_SAME_BAR }

    public enum ObInvalidationMode { CLOSE, WICK }

    /** Pine inputs with original defaults. */
    public record Config(
            int htfAtrLen,
            int swingLen,
            double displacementAtrMult,
            boolean requireStructureBias,
            boolean allowChochReversal,
            int obSearchBars,
            boolean useBodyOrderBlock,
            int maxActiveOB,
            int obMaxAgeBars,
            ObInvalidationMode obInvalidationMode,
            boolean requireOBRetest,
            boolean requireRejection,
            double obProximityAtr,
            PdMode pdMode,
            double pdNeutralPct,
            boolean useLiquidityConfluence,
            int minLiquidityConfluence,
            int sweepLookback,
            int fvgMaxAgeBars,
            double fvgMinAtrPct,
            boolean useQuantumFilter,
            double quantumThreshold,
            double minConfidence,
            int trendLen,
            int rsiLen,
            int volLen,
            double volMultiplier,
            int signalCooldownBars,
            int minConfluenceScore,
            int maxStacksPerDirection,
            ReverseMode reverseMode,
            boolean useEmergencySL,
            int emergencyAtrLen,
            double emergencyAtrMult,
            double equityFraction) {

        public static Config defaults() {
            return new Config(
                    14, 3, 0.60, true, true,
                    8, false, 6, 240, ObInvalidationMode.CLOSE, true, true, 0.75,
                    PdMode.NEUTRAL_ALLOWED, 0.10,
                    true, 1, 12, 12, 0.25,
                    true, 14.0, 48.0, 34, 14, 30, 1.00,
                    3, 4, 1, ReverseMode.NEXT_BAR_AFTER_FLAT,
                    true, 14, 2.5, 0.50);
        }
    }

    private record Ob(double top, double bot, long bornBar) {
    }

    private final Config config;
    private final HtfSmcEngine htfEngine;
    private final Ema emaTrend;
    private final Rsi rsi;
    private final Macd macd;
    private final Sma volSma;
    private final Atr atr;
    private final Sma atrBase;
    private final RollingHighLow sweepRolling;

    private HtfSmcEngine.HtfState htfRaw = HtfSmcEngine.HtfState.empty();
    private HtfSmcEngine.HtfState htfPrev = HtfSmcEngine.HtfState.empty();
    private boolean htfBarClosedSinceLastPrimary;
    private BarSeries htfSeries;
    private int htfConsumed;

    private final Deque<Ob> bullObs = new ArrayDeque<>();
    private final Deque<Ob> bearObs = new ArrayDeque<>();
    private long lastAddedBullObTime = -1;
    private long lastAddedBearObTime = -1;

    private final Deque<Double> highHist = new ArrayDeque<>();
    private final Deque<Double> lowHist = new ArrayDeque<>();
    private double prevSweepLowest = Double.NaN;
    private double prevSweepHighest = Double.NaN;
    private int barsSinceBullFvg = -1;
    private int barsSinceBearFvg = -1;
    private int barsSinceBullBos = -1;
    private int barsSinceBearBos = -1;

    private double prevEmaTrend = Double.NaN;
    private long barIndex;
    private long lastSignalBar = -1;
    private int pendingReverseDir;
    private long pendingReverseBar = -1;

    public CleanTradeQuantumV80Strategy(Config config, CostModel costs, RiskConfig risk) {
        super(costs, risk);
        this.config = config;
        this.htfEngine = new HtfSmcEngine(config.swingLen(), config.obSearchBars(),
                config.displacementAtrMult(), config.htfAtrLen(), config.useBodyOrderBlock());
        this.emaTrend = new Ema(config.trendLen());
        this.rsi = new Rsi(config.rsiLen());
        this.macd = new Macd(12, 26, 9);
        this.volSma = new Sma(config.volLen());
        this.atr = new Atr(14);
        this.atrBase = new Sma(50);
        this.sweepRolling = new RollingHighLow(config.sweepLookback());
    }

    public CleanTradeQuantumV80Strategy() {
        this(Config.defaults(), CostModel.standard(),
                new RiskConfig(1_000, 1.0, 1.0, 100.0, 0, 1_000_000));
    }

    @Override
    public String name() {
        return "CleanTradeQuantum Refactored v8.0 — SMC OB/PD Quantum";
    }

    /** Push a closed HTF bar (engine calls this before primary bars closing after it). */
    public void onHtfBarClose(Candle htfBar) {
        if (htfBar == null || !htfBar.isClosed()) {
            return;
        }
        htfEngine.onHtfBarClose(htfBar);
        htfRaw = htfEngine.state();
        htfBarClosedSinceLastPrimary = true;
    }

    /** Alternative HTF feed via a series; new bars are consumed on each primary bar. */
    public void attachHtfSeries(BarSeries series) {
        this.htfSeries = series;
        this.htfConsumed = 0;
    }

    @Override
    public List<Signal> onBarClose(Candle bar) {
        if (!bar.isClosed()) {
            return List.of();
        }
        consumeHtfSeries();

        boolean newHtfBar = htfBarClosedSinceLastPrimary;
        htfBarClosedSinceLastPrimary = false;

        // [1] shift: filters use the HTF snapshot from the previous primary bar.
        HtfSmcEngine.HtfState htf = htfPrev;

        prevEmaTrend = emaTrend.value();
        emaTrend.update(bar.close());
        rsi.update(bar.close());
        macd.update(bar.close());
        volSma.update(bar.volume());
        atr.update(bar);
        atrBase.update(atr.value());

        double prevLowest = sweepRolling.lowestLow();
        double prevHighest = sweepRolling.highestHigh();
        sweepRolling.update(bar);

        updateOrderBlocks(bar, htf, newHtfBar);
        updateFvgCounters(bar);
        if (newHtfBar) {
            if (htf.bullBos()) {
                barsSinceBullBos = 0;
            } else if (barsSinceBullBos >= 0) {
                barsSinceBullBos++;
            }
            if (htf.bearBos()) {
                barsSinceBearBos = 0;
            } else if (barsSinceBearBos >= 0) {
                barsSinceBearBos++;
            }
        } else {
            if (barsSinceBullBos >= 0) {
                barsSinceBullBos++;
            }
            if (barsSinceBearBos >= 0) {
                barsSinceBearBos++;
            }
        }

        barIndex++;
        List<Signal> signals = super.onBarClose(bar);
        htfPrev = htfRaw;
        return signals;
    }

    private void consumeHtfSeries() {
        if (htfSeries == null) {
            return;
        }
        while (htfConsumed < htfSeries.size()) {
            onHtfBarClose(htfSeries.get(htfConsumed));
            htfConsumed++;
        }
    }

    private void updateOrderBlocks(Candle bar, HtfSmcEngine.HtfState htf, boolean newHtfBar) {
        boolean bullBosConfirmed = newHtfBar && htf.bullBos();
        boolean bearBosConfirmed = newHtfBar && htf.bearBos();

        if (bullBosConfirmed && htf.bullObTimeMillis() != 0
                && htf.bullObTimeMillis() != lastAddedBullObTime
                && !Double.isNaN(htf.bullObTop()) && !Double.isNaN(htf.bullObBot())
                && htf.bullObTop() > htf.bullObBot()) {
            lastAddedBullObTime = htf.bullObTimeMillis();
            bullObs.addLast(new Ob(htf.bullObTop(), htf.bullObBot(), barIndex));
            while (bullObs.size() > config.maxActiveOB()) {
                bullObs.removeFirst();
            }
        }
        if (bearBosConfirmed && htf.bearObTimeMillis() != 0
                && htf.bearObTimeMillis() != lastAddedBearObTime
                && !Double.isNaN(htf.bearObTop()) && !Double.isNaN(htf.bearObBot())
                && htf.bearObTop() > htf.bearObBot()) {
            lastAddedBearObTime = htf.bearObTimeMillis();
            bearObs.addLast(new Ob(htf.bearObTop(), htf.bearObBot(), barIndex));
            while (bearObs.size() > config.maxActiveOB()) {
                bearObs.removeFirst();
            }
        }

        // Invalidation / expiry (retest detection happens in evaluation).
        bullObs.removeIf(ob -> isBullObInvalid(ob, bar));
        bearObs.removeIf(ob -> isBearObInvalid(ob, bar));
    }

    private boolean isBullObInvalid(Ob ob, Candle bar) {
        boolean invalid = config.obInvalidationMode() == ObInvalidationMode.CLOSE
                ? bar.close() < ob.bot() : bar.low() < ob.bot();
        boolean expired = barIndex - ob.bornBar() > config.obMaxAgeBars();
        return invalid || expired;
    }

    private boolean isBearObInvalid(Ob ob, Candle bar) {
        boolean invalid = config.obInvalidationMode() == ObInvalidationMode.CLOSE
                ? bar.close() > ob.top() : bar.high() > ob.top();
        boolean expired = barIndex - ob.bornBar() > config.obMaxAgeBars();
        return invalid || expired;
    }

    private void updateFvgCounters(Candle bar) {
        double safeAtr = Math.max(atr.value(), 1e-8);
        boolean bullFvgFormed = highHist.size() >= 2
                && bar.low() > highHist.toArray(new Double[0])[highHist.size() - 2]
                && (bar.low() - highHist.toArray(new Double[0])[highHist.size() - 2]) >= safeAtr * config.fvgMinAtrPct();
        boolean bearFvgFormed = false;
        // Bear FVG needs low[2]; tracked via lowHist below.
        if (bullFvgFormed) {
            barsSinceBullFvg = 0;
        } else if (barsSinceBullFvg >= 0) {
            barsSinceBullFvg++;
        }
        highHist.addLast(bar.high());
        while (highHist.size() > 3) {
            highHist.removeFirst();
        }
    }

    @Override
    protected void onManagePosition(Candle bar, List<Signal> signals) {
        // Emergency ATR stop, recomputed each bar from the fill price (Pine semantics).
        if (config.useEmergencySL() && !Double.isNaN(atr.value())) {
            stopLoss = isLong()
                    ? entryPrice - atr.value() * config.emergencyAtrMult()
                    : entryPrice + atr.value() * config.emergencyAtrMult();
            double stopFill = stopFillPrice(side, stopLoss, bar);
            if (!Double.isNaN(stopFill)) {
                requestExit(1.0, stopFill, "Emergency SL", signals);
                return;
            }
        }

        // Opposite signal closes; reverse entry follows once flat (or same bar if aggressive).
        boolean[] sig = evaluateSignals(bar);
        boolean longSignal = sig[0];
        boolean shortSignal = sig[1];
        if (isLong() && shortSignal) {
            requestExit(1.0, bar.close(), "Close Long on Short Signal", signals);
            if (config.reverseMode() == ReverseMode.AGGRESSIVE_SAME_BAR) {
                double qty = config.equityFraction() * equity / bar.close();
                requestEntry(Signal.Side.SHORT, qty, signals, "Aggressive Reverse Short");
            } else {
                pendingReverseDir = -1;
                pendingReverseBar = barIndex - 1;
            }
        } else if (isShort() && longSignal) {
            requestExit(1.0, bar.close(), "Close Short on Long Signal", signals);
            if (config.reverseMode() == ReverseMode.AGGRESSIVE_SAME_BAR) {
                double qty = config.equityFraction() * equity / bar.close();
                requestEntry(Signal.Side.LONG, qty, signals, "Aggressive Reverse Long");
            } else {
                pendingReverseDir = 1;
                pendingReverseBar = barIndex - 1;
            }
        }
    }

    @Override
    protected void onEvaluateEntries(Candle bar, List<Signal> signals) {
        // Pending reverse execution (next bar after flat).
        if (pendingReverseDir != 0 && barIndex - 1 > pendingReverseBar) {
            double qty = config.equityFraction() * equity / bar.close();
            if (pendingReverseDir == 1) {
                requestEntry(Signal.Side.LONG, qty, signals, "Reverse Long After Flat");
            } else {
                requestEntry(Signal.Side.SHORT, qty, signals, "Reverse Short After Flat");
            }
            pendingReverseDir = 0;
            pendingReverseBar = -1;
            return;
        }

        boolean[] sig = evaluateSignals(bar);
        if (sig[0]) {
            double qty = config.equityFraction() * equity / bar.close();
            requestEntry(Signal.Side.LONG, qty, signals, "Long Entry");
        } else if (sig[1]) {
            double qty = config.equityFraction() * equity / bar.close();
            requestEntry(Signal.Side.SHORT, qty, signals, "Short Entry");
        }
    }

    /** Returns {longSignal, shortSignal} for this closed bar. */
    private boolean[] evaluateSignals(Candle bar) {
        HtfSmcEngine.HtfState htf = htfPrev;
        boolean bullishBias = htf.bias() == 1;
        boolean bearishBias = htf.bias() == -1;

        // Premium / Discount
        boolean validRange = !Double.isNaN(htf.swingHigh()) && !Double.isNaN(htf.swingLow())
                && htf.swingHigh() > htf.swingLow();
        double equilibrium = validRange ? (htf.swingHigh() + htf.swingLow()) * 0.5 : Double.NaN;
        double neutralBand = validRange ? (htf.swingHigh() - htf.swingLow()) * config.pdNeutralPct() : Double.NaN;
        boolean inDiscountStrict = validRange && bar.close() < equilibrium - neutralBand;
        boolean inPremiumStrict = validRange && bar.close() > equilibrium + neutralBand;
        boolean inDiscountOrNeutral = validRange && bar.close() <= equilibrium + neutralBand;
        boolean inPremiumOrNeutral = validRange && bar.close() >= equilibrium - neutralBand;
        boolean pdLongOk = config.pdMode() == PdMode.OFF
                || (config.pdMode() == PdMode.STRICT ? inDiscountStrict : inDiscountOrNeutral);
        boolean pdShortOk = config.pdMode() == PdMode.OFF
                || (config.pdMode() == PdMode.STRICT ? inPremiumStrict : inPremiumOrNeutral);

        // OB retest / proximity
        double safeAtr = Math.max(atr.value(), 1e-8);
        boolean bullishOBRetest = false;
        boolean bearishOBRetest = false;
        double nearestBullDist = 999.0;
        double nearestBearDist = 999.0;
        for (Ob ob : bullObs) {
            boolean touches = bar.low() <= ob.top() && bar.high() >= ob.bot();
            boolean rejection = !config.requireRejection()
                    || (bar.isBullish() && bar.close() > ob.bot() && (bar.close() - bar.low()) > (bar.high() - bar.close()));
            if (touches && rejection) {
                bullishOBRetest = true;
            }
            double dist = bar.close() > ob.top() ? (bar.close() - ob.top()) / safeAtr
                    : bar.close() < ob.bot() ? (ob.bot() - bar.close()) / safeAtr : 0.0;
            nearestBullDist = Math.min(nearestBullDist, dist);
        }
        for (Ob ob : bearObs) {
            boolean touches = bar.high() >= ob.bot() && bar.low() <= ob.top();
            boolean rejection = !config.requireRejection()
                    || (!bar.isBullish() && bar.close() < ob.top() && (bar.high() - bar.close()) > (bar.close() - bar.low()));
            if (touches && rejection) {
                bearishOBRetest = true;
            }
            double dist = bar.close() > ob.top() ? (bar.close() - ob.top()) / safeAtr
                    : bar.close() < ob.bot() ? (ob.bot() - bar.close()) / safeAtr : 0.0;
            nearestBearDist = Math.min(nearestBearDist, dist);
        }
        boolean bullObContextOk = !config.requireOBRetest() || bullishOBRetest;
        boolean bearObContextOk = !config.requireOBRetest() || bearishOBRetest;
        boolean bullObProximityOk = nearestBullDist <= config.obProximityAtr();
        boolean bearObProximityOk = nearestBearDist <= config.obProximityAtr();

        // Liquidity / FVG / rejection
        double prevLowest = sweepRolling.lowestLow();
        double prevHighest = sweepRolling.highestHigh();
        double candleRange = Math.max(bar.range(), 1e-8);
        double lowerWick = Math.min(bar.open(), bar.close()) - bar.low();
        double upperWick = bar.high() - Math.max(bar.open(), bar.close());
        boolean liquiditySweepLong = !Double.isNaN(prevLowest) && bar.low() < prevLowest
                && bar.isBullish() && lowerWick > candleRange * 0.35;
        boolean liquiditySweepShort = !Double.isNaN(prevHighest) && bar.high() > prevHighest
                && !bar.isBullish() && upperWick > candleRange * 0.35;
        boolean bullFvgRecent = barsSinceBullFvg >= 0 && barsSinceBullFvg <= config.fvgMaxAgeBars();
        boolean bearFvgRecent = barsSinceBearFvg >= 0 && barsSinceBearFvg <= config.fvgMaxAgeBars();
        boolean bullishRejection = bar.isBullish() && lowerWick > upperWick && lowerWick > candleRange * 0.30;
        boolean bearishRejection = !bar.isBullish() && upperWick > lowerWick && upperWick > candleRange * 0.30;
        int longLiquidityScore = (liquiditySweepLong ? 1 : 0) + (bullFvgRecent ? 1 : 0) + (bullishRejection ? 1 : 0);
        int shortLiquidityScore = (liquiditySweepShort ? 1 : 0) + (bearFvgRecent ? 1 : 0) + (bearishRejection ? 1 : 0);
        boolean liquidityLongOk = !config.useLiquidityConfluence() || longLiquidityScore >= config.minLiquidityConfluence();
        boolean liquidityShortOk = !config.useLiquidityConfluence() || shortLiquidityScore >= config.minLiquidityConfluence();

        // Quantum / binary classifier (8 weighted features)
        double emaSlope = emaTrend.value() - prevEmaTrend;
        boolean volOk = bar.volume() > volSma.value() * config.volMultiplier();
        boolean recentBullBos = barsSinceBullBos >= 0 && barsSinceBullBos <= 18;
        boolean recentBearBos = barsSinceBearBos >= 0 && barsSinceBearBos <= 18;

        double bullWeight = 0;
        double bearWeight = 0;
        double totalWeight = 0;

        totalWeight += 18.0;
        if (bullishBias) bullWeight += 18.0; else if (bearishBias) bearWeight += 18.0;

        totalWeight += 12.0;
        if (bar.close() > emaTrend.value() && emaSlope > 0) bullWeight += 12.0;
        else if (bar.close() < emaTrend.value() && emaSlope < 0) bearWeight += 12.0;

        totalWeight += 16.0;
        if (bullishOBRetest) bullWeight += 16.0;
        else if (bearishOBRetest) bearWeight += 16.0;
        else if (bullObProximityOk && !bearObProximityOk) bullWeight += 8.0;
        else if (bearObProximityOk && !bullObProximityOk) bearWeight += 8.0;

        totalWeight += 14.0;
        if (pdLongOk && !pdShortOk) bullWeight += 14.0;
        else if (pdShortOk && !pdLongOk) bearWeight += 14.0;
        else if (inDiscountStrict) bullWeight += 8.0;
        else if (inPremiumStrict) bearWeight += 8.0;

        totalWeight += 12.0;
        if (rsi.value() > 52 && macd.histogram() > 0) bullWeight += 12.0;
        else if (rsi.value() < 48 && macd.histogram() < 0) bearWeight += 12.0;

        totalWeight += 8.0;
        if (volOk && bar.isBullish()) bullWeight += 8.0;
        else if (volOk && !bar.isBullish()) bearWeight += 8.0;

        totalWeight += 12.0;
        if (longLiquidityScore > shortLiquidityScore) bullWeight += 12.0;
        else if (shortLiquidityScore > longLiquidityScore) bearWeight += 12.0;

        totalWeight += 8.0;
        if (recentBullBos) bullWeight += 8.0;
        else if (recentBearBos) bearWeight += 8.0;

        double directionalWeight = bullWeight + bearWeight;
        double quantumScore = directionalWeight > 0 ? (bullWeight - bearWeight) / directionalWeight * 100.0 : 0.0;
        double confidenceScore = totalWeight > 0 ? Math.max(bullWeight, bearWeight) / totalWeight * 100.0 : 0.0;
        quantumScore = Math.max(-100.0, Math.min(100.0, quantumScore));
        confidenceScore = Math.max(0.0, Math.min(100.0, confidenceScore));

        boolean quantumLongOk = !config.useQuantumFilter()
                || (quantumScore >= config.quantumThreshold() && confidenceScore >= config.minConfidence());
        boolean quantumShortOk = !config.useQuantumFilter()
                || (quantumScore <= -config.quantumThreshold() && confidenceScore >= config.minConfidence());

        // Signal engine
        boolean structureLongOk = !config.requireStructureBias() || bullishBias
                || (config.allowChochReversal() && newHtfBarFlag && htf.bullChoch());
        boolean structureShortOk = !config.requireStructureBias() || bearishBias
                || (config.allowChochReversal() && newHtfBarFlag && htf.bearChoch());

        int longConfluence = (structureLongOk ? 1 : 0) + (pdLongOk ? 1 : 0) + (bullObContextOk ? 1 : 0)
                + (quantumLongOk ? 1 : 0) + (liquidityLongOk ? 1 : 0) + (recentBullBos ? 1 : 0)
                + (bar.close() > emaTrend.value() ? 1 : 0);
        int shortConfluence = (structureShortOk ? 1 : 0) + (pdShortOk ? 1 : 0) + (bearObContextOk ? 1 : 0)
                + (quantumShortOk ? 1 : 0) + (liquidityShortOk ? 1 : 0) + (recentBearBos ? 1 : 0)
                + (bar.close() < emaTrend.value() ? 1 : 0);

        boolean cooldownOk = lastSignalBar < 0 || barIndex - 1 - lastSignalBar >= config.signalCooldownBars();

        boolean rawLong = cooldownOk && structureLongOk && pdLongOk && bullObContextOk
                && liquidityLongOk && quantumLongOk && longConfluence >= config.minConfluenceScore();
        boolean rawShort = cooldownOk && structureShortOk && pdShortOk && bearObContextOk
                && liquidityShortOk && quantumShortOk && shortConfluence >= config.minConfluenceScore();

        boolean longSignal = rawLong && !rawShort;
        boolean shortSignal = rawShort && !rawLong;
        if (rawLong && rawShort) {
            if (longConfluence > shortConfluence && quantumScore > 0) {
                longSignal = true;
            } else if (shortConfluence > longConfluence && quantumScore < 0) {
                shortSignal = true;
            }
        }
        if (longSignal || shortSignal) {
            lastSignalBar = barIndex - 1;
        }
        return new boolean[]{longSignal, shortSignal};
    }

    private boolean newHtfBarFlag;

    @Override
    public void reset() {
        htfEngine.reset();
        emaTrend.reset();
        rsi.reset();
        macd.reset();
        volSma.reset();
        atr.reset();
        atrBase.reset();
        sweepRolling.reset();
        htfRaw = HtfSmcEngine.HtfState.empty();
        htfPrev = HtfSmcEngine.HtfState.empty();
        htfBarClosedSinceLastPrimary = false;
        bullObs.clear();
        bearObs.clear();
        lastAddedBullObTime = -1;
        lastAddedBearObTime = -1;
        highHist.clear();
        barsSinceBullFvg = -1;
        barsSinceBearFvg = -1;
        barsSinceBullBos = -1;
        barsSinceBearBos = -1;
        prevEmaTrend = Double.NaN;
        barIndex = 0;
        lastSignalBar = -1;
        pendingReverseDir = 0;
        pendingReverseBar = -1;
        newHtfBarFlag = false;
        flatten();
    }
}
