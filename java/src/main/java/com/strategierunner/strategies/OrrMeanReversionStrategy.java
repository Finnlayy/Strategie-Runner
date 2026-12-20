package com.strategierunner.strategies;

import com.strategierunner.core.AbstractBarStrategy;
import com.strategierunner.core.Candle;
import com.strategierunner.core.CostModel;
import com.strategierunner.core.RiskConfig;
import com.strategierunner.core.Signal;
import com.strategierunner.indicators.Atr;
import com.strategierunner.indicators.BollingerBands;
import com.strategierunner.indicators.Ema;
import com.strategierunner.indicators.RollingHighLow;
import com.strategierunner.indicators.Rsi;
import com.strategierunner.indicators.Sma;
import com.strategierunner.indicators.Stochastic;
import com.strategierunner.indicators.Vwap;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoField;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Conversion of {@code ORR Mean Reversion v2.5 ZEC.P 1m.txt} (Pine v6).
 *
 * <p>Edge: opening-range rejection (fade a breakout of the 20-bar range back
 * toward VWAP/OR-mid) plus a Lux-style trend-pullback long, gated by a
 * percentile-based regime detector (TREND+VOL / TREND / CHOP / QUIET), RSI and
 * stochastic extremes, a breakout-bar wick gate and a daily drawdown guard.
 * Exits: ATR stop (3×), mean target, percent trailing (1 % activation /
 * 0.5 % distance, ratchet-only).</p>
 *
 * <p>Hardening vs. the Pine original:</p>
 * <ul>
 *   <li>OR levels exclude the current bar (Pine v2.2 fix kept): read from the
 *       rolling window before the current bar is folded in — the {@code [1]}
 *       shift.</li>
 *   <li>All gates evaluate on closed bars only; the Pine version evaluated
 *       intrabar with {@code calc_on_every_tick} defaults.</li>
 *   <li>Stop/target are fixed at signal time (Pine v2.2 fix kept) and survive
 *       the next-open fill — no v2.4 arming race.</li>
 *   <li>Reversals: Pine allowed entering against an open position
 *       ({@code position_size <= 0} checks); here entries only fire from flat
 *       (pyramiding = 0 equivalent) — a reverse signal first closes, then
 *       re-enters on a later bar.</li>
 *   <li>Daily drawdown guard uses the equity pushed by the engine via
 *       {@link #setEquity(double)}; without equity updates it never triggers
 *       (fail-safe).</li>
 *   <li>Costs: Pine modeled 0.05 % commission; here the explicit
 *       {@link CostModel} (0.05 %/side, 2 bps) applies.</li>
 *   <li>Dashboard-only volume z-score omitted (no effect on signals).</li>
 * </ul>
 */
public final class OrrMeanReversionStrategy extends AbstractBarStrategy {

    public enum LongMode { TREND_PULLBACK, EXTREM_REVERSAL, BOTH }

    public enum VwapAnchor { TREND_START, REGIME_CHANGE, SESSION_OPEN }

    /** Pine inputs with original defaults. */
    public record Config(
            int orLookback,
            double orExtension,
            double orBreakoutMin,
            boolean useSessionOr,
            boolean useVwap,
            boolean useOrMid,
            double meanRevertPct,
            int rsiLen,
            int rsiOverbought,
            int rsiOversold,
            int rsiMaxShort,
            int rsiMinLong,
            boolean useStoch,
            int stochK,
            int stochD,
            int stochSmooth,
            int stochOb,
            int stochOs,
            int emaFastLen,
            int emaSlowLen,
            boolean trendFilter,
            boolean counterTrend,
            int volMaLen,
            double volMultiplier,
            boolean volConfirm,
            int atrLen,
            double atrStopMult,
            double riskPercent,
            double maxDrawdownPct,
            boolean useTrailing,
            double trailActPct,
            double trailDistPct,
            int entryCooldown,
            int maxTradesDay,
            boolean useWickFilter,
            double maxWickRatio,
            boolean useFundingFilter,
            int fundingWindow,
            LongMode longMode,
            int pullbackRsiMax,
            boolean pullStochOk,
            boolean useRegimeFilter,
            int regLookback,
            int regErLen,
            int regEmaLen,
            int regAtrLen,
            int regBbLen,
            double trendPct,
            double volPct,
            int confirmN,
            boolean allowTrendVol,
            boolean allowTrendCalm,
            boolean allowChop,
            boolean allowQuiet,
            VwapAnchor vwapAnchor) {

        public static Config defaults() {
            return new Config(
                    20, 0.8, 0.03, false,
                    true, true, 0.7,
                    14, 80, 20, 98, 2,
                    true, 14, 3, 3, 90, 10,
                    13, 55, false, true,
                    20, 2.5, false,
                    14, 3.0, 0.5, 5.0,
                    true, 1.0, 0.5,
                    2, 30,
                    true, 0.15,
                    false, 5,
                    LongMode.BOTH, 45, false,
                    true, 40, 8, 13, 10, 14, 55.0, 60.0, 1,
                    true, true, true, false,
                    VwapAnchor.TREND_START);
        }
    }

    private final Config config;
    private final Ema emaFast;
    private final Ema emaSlow;
    private final Rsi rsi;
    private final Stochastic stoch;
    private final Vwap sessionVwap;
    private final Sma volMa;
    private final Atr atr;
    private final RollingHighLow orRolling;
    private final Ema emaReg;
    private final Atr atrReg;
    private final BollingerBands bbReg;

    // OR / breakout state
    private double orHigh = Double.NaN;
    private double orLow = Double.NaN;
    private double prevBarHigh = Double.NaN;
    private double prevBarLow = Double.NaN;
    private int barsSinceBreakAbove = -1;
    private int barsSinceBreakBelow = -1;
    private double brkWickRatioUp = 1.0;
    private double brkWickRatioDn = 1.0;

    // Regime detector state
    private final Deque<Double> closeHist = new ArrayDeque<>();
    private final Deque<Double> emaRegHist = new ArrayDeque<>();
    private final Deque<Double> trendRawHist = new ArrayDeque<>();
    private final Deque<Double> atrRegHist = new ArrayDeque<>();
    private final Deque<Double> bbWidthHist = new ArrayDeque<>();
    private int regime = 4;
    private int pending = 4;
    private int pendCnt;

    // Anchored VWAP
    private double anchoredPv;
    private double anchoredV;

    // Trade management
    private int barsSinceEntry;
    private int tradesToday;
    private int currentDayStamp = -1;
    private double dayStartEquity = Double.NaN;
    private double posHigh = Double.NaN;
    private double posLow = Double.NaN;
    private double trailStopPrice = Double.NaN;
    private double prevStochK = Double.NaN;

    public OrrMeanReversionStrategy(Config config, CostModel costs, RiskConfig risk) {
        super(costs, risk);
        this.config = config;
        this.emaFast = new Ema(config.emaFastLen());
        this.emaSlow = new Ema(config.emaSlowLen());
        this.rsi = new Rsi(config.rsiLen());
        this.stoch = new Stochastic(config.stochK(), config.stochSmooth(), config.stochD());
        this.sessionVwap = new Vwap();
        this.volMa = new Sma(config.volMaLen());
        this.atr = new Atr(config.atrLen());
        this.orRolling = new RollingHighLow(config.orLookback());
        this.emaReg = new Ema(config.regEmaLen());
        this.atrReg = new Atr(config.regAtrLen());
        this.bbReg = new BollingerBands(config.regBbLen(), 2.0);
        this.barsSinceEntry = config.entryCooldown() + 1;
    }

    public OrrMeanReversionStrategy() {
        this(Config.defaults(), CostModel.standard(),
                new RiskConfig(10_000, 0.5, 1.0, 100.0, 0, 1_000_000));
    }

    @Override
    public String name() {
        return "ORR Mean Reversion v2.5 ZEC.P 1m";
    }

    @Override
    public List<Signal> onBarClose(Candle bar) {
        if (!bar.isClosed()) {
            return List.of();
        }
        barsSinceEntry++;

        // OR levels exclude the current bar ([1] shift): read before folding in.
        orHigh = orRolling.highestHigh();
        orLow = orRolling.lowestLow();

        emaFast.update(bar.close());
        emaSlow.update(bar.close());
        rsi.update(bar.close());
        stoch.update(bar);
        sessionVwap.update(bar);
        volMa.update(bar.volume());
        atr.update(bar);
        emaReg.update(bar.close());
        atrReg.update(bar);
        bbReg.update(bar.close());
        orRolling.update(bar);

        updateRegime(bar);
        updateAnchoredVwap(bar);
        updateBreakouts(bar);

        prevBarHigh = bar.high();
        prevBarLow = bar.low();
        prevStochK = stoch.percentK();

        int dayStamp = dayStamp(bar);
        if (dayStamp != currentDayStamp) {
            currentDayStamp = dayStamp;
            tradesToday = 0;
            dayStartEquity = equity;
        }

        return super.onBarClose(bar);
    }

    private void updateRegime(Candle bar) {
        closeHist.addLast(bar.close());
        if (closeHist.size() > config.regErLen() + 1) {
            closeHist.removeFirst();
        }
        emaRegHist.addLast(emaReg.value());
        if (emaRegHist.size() > 4) {
            emaRegHist.removeFirst();
        }

        double trendRaw = Double.NaN;
        if (closeHist.size() > config.regErLen() && emaRegHist.size() >= 4 && !Double.isNaN(atrReg.value())) {
            double changeEr = Math.abs(bar.close() - closeHist.peekFirst());
            double volatilityEr = 0;
            double prev = Double.NaN;
            for (double c : closeHist) {
                if (!Double.isNaN(prev)) {
                    volatilityEr += Math.abs(c - prev);
                }
                prev = c;
            }
            double er = volatilityEr != 0 ? changeEr / volatilityEr : 0;
            double slopeRaw = (emaReg.value() - emaRegHist.peekFirst()) / 3.0;
            double slopeNrm = atrReg.value() != 0 ? Math.abs(slopeRaw) / atrReg.value() : 0;
            trendRaw = er * 0.6 + slopeNrm * 0.4;
        }

        double bbWidth = Double.NaN;
        if (!Double.isNaN(bbReg.basis()) && bbReg.basis() != 0) {
            bbWidth = 4 * (bbReg.upper() - bbReg.basis()) / bbReg.basis();
        }

        double trendScore = percentileRank(trendRawHist, trendRaw, config.regLookback());
        double atrPct = percentileRank(atrRegHist, atrReg.value(), config.regLookback());
        double bbPct = percentileRank(bbWidthHist, bbWidth, config.regLookback());
        double volScore = (atrPct + bbPct) / 2;

        pushHistory(trendRawHist, trendRaw);
        pushHistory(atrRegHist, atrReg.value());
        pushHistory(bbWidthHist, bbWidth);

        boolean isTrend = trendScore >= config.trendPct();
        boolean isVol = volScore >= config.volPct();
        int rawState = isTrend && isVol ? 1 : isTrend ? 2 : isVol ? 3 : 4;

        if (rawState == regime) {
            pendCnt = 0;
            pending = regime;
        } else {
            if (rawState == pending) {
                pendCnt++;
            } else {
                pending = rawState;
                pendCnt = 1;
            }
            if (pendCnt >= config.confirmN()) {
                regime = pending;
                pendCnt = 0;
            }
        }
    }

    private void updateAnchoredVwap(Candle bar) {
        boolean trendingNow = regime == 1 || regime == 2;
        // prevRegime tracked via lastRegime field updated below
        boolean trendingPrev = lastRegime == 1 || lastRegime == 2;
        boolean trendStart = trendingNow && !trendingPrev;
        boolean regimeChanged = regime != lastRegime;
        boolean sessionStart = dayStamp(bar) != lastVwapDayStamp;
        boolean anchorReset = switch (config.vwapAnchor()) {
            case TREND_START -> trendStart;
            case REGIME_CHANGE -> regimeChanged;
            case SESSION_OPEN -> sessionStart;
        };
        if (anchorReset) {
            anchoredPv = 0;
            anchoredV = 0;
        }
        double typical = (bar.high() + bar.low() + bar.close()) / 3.0;
        anchoredPv += typical * bar.volume();
        anchoredV += bar.volume();
        lastRegime = regime;
        lastVwapDayStamp = dayStamp(bar);
    }

    private int lastRegime = 4;
    private int lastVwapDayStamp = -1;

    private void updateBreakouts(Candle bar) {
        double orRange = orHigh - orLow;
        double minBreakout = orRange * config.orBreakoutMin();
        boolean brokeAbove = !Double.isNaN(orHigh) && !Double.isNaN(prevBarHigh)
                && bar.high() > orHigh + minBreakout && prevBarHigh <= orHigh + minBreakout;
        boolean brokeBelow = !Double.isNaN(orLow) && !Double.isNaN(prevBarLow)
                && bar.low() < orLow - minBreakout && prevBarLow >= orLow - minBreakout;

        if (brokeAbove) {
            barsSinceBreakAbove = 0;
            brkWickRatioUp = wickRatio(bar);
        } else if (barsSinceBreakAbove >= 0) {
            barsSinceBreakAbove++;
        }
        if (brokeBelow) {
            barsSinceBreakBelow = 0;
            brkWickRatioDn = wickRatio(bar);
        } else if (barsSinceBreakBelow >= 0) {
            barsSinceBreakBelow++;
        }
    }

    @Override
    protected void onManagePosition(Candle bar, List<Signal> signals) {
        if (isLong()) {
            posHigh = Double.isNaN(posHigh) ? bar.high() : Math.max(posHigh, bar.high());
            posLow = Double.NaN;
            if (config.useTrailing() && posHigh >= entryPrice * (1 + config.trailActPct() / 100)) {
                double ts = posHigh * (1 - config.trailDistPct() / 100);
                if (Double.isNaN(trailStopPrice) || ts > trailStopPrice) {
                    trailStopPrice = ts;
                }
            }
            double effStop = Double.isNaN(trailStopPrice) ? stopLoss : Math.max(stopLoss, trailStopPrice);
            double stopFill = stopFillPrice(Signal.Side.LONG, effStop, bar);
            double tpFill = takeProfitFillPrice(Signal.Side.LONG, takeProfit, bar);
            if (!Double.isNaN(stopFill) && (Double.isNaN(tpFill) || stopFirst(bar))) {
                requestExit(1.0, stopFill, "Stop Loss", signals);
                resetExitState();
            } else if (!Double.isNaN(tpFill)) {
                requestExit(1.0, tpFill, "Mean Target", signals);
                resetExitState();
            }
        } else if (isShort()) {
            posLow = Double.isNaN(posLow) ? bar.low() : Math.min(posLow, bar.low());
            posHigh = Double.NaN;
            if (config.useTrailing() && posLow <= entryPrice * (1 - config.trailActPct() / 100)) {
                double ts = posLow * (1 + config.trailDistPct() / 100);
                if (Double.isNaN(trailStopPrice) || ts < trailStopPrice) {
                    trailStopPrice = ts;
                }
            }
            double effStop = Double.isNaN(trailStopPrice) ? stopLoss : Math.min(stopLoss, trailStopPrice);
            double stopFill = stopFillPrice(Signal.Side.SHORT, effStop, bar);
            double tpFill = takeProfitFillPrice(Signal.Side.SHORT, takeProfit, bar);
            if (!Double.isNaN(stopFill) && (Double.isNaN(tpFill) || stopFirst(bar))) {
                requestExit(1.0, stopFill, "Stop Loss", signals);
                resetExitState();
            } else if (!Double.isNaN(tpFill)) {
                requestExit(1.0, tpFill, "Mean Target", signals);
                resetExitState();
            }
        }
    }

    @Override
    protected void onEvaluateEntries(Candle bar, List<Signal> signals) {
        if (Double.isNaN(orHigh) || Double.isNaN(orLow) || Double.isNaN(atr.value())) {
            return;
        }
        double orRange = orHigh - orLow;
        double orMid = (orHigh + orLow) / 2.0;
        double meanVwap = anchoredV > 0 ? anchoredPv / anchoredV : sessionVwap.value();
        double longTarget = config.useVwap() && config.useOrMid()
                ? Math.min(meanVwap, orMid) : config.useVwap() ? meanVwap : orMid;
        double shortTarget = config.useVwap() && config.useOrMid()
                ? Math.max(meanVwap, orMid) : config.useVwap() ? meanVwap : orMid;

        boolean regimePermitted = !config.useRegimeFilter()
                || (regime == 1 && config.allowTrendVol())
                || (regime == 2 && config.allowTrendCalm())
                || (regime == 3 && config.allowChop())
                || (regime == 4 && config.allowQuiet());

        boolean fundingBlocked = config.useFundingFilter() && isFundingTime(bar);
        boolean candBase = regimePermitted && !fundingBlocked;
        int orrWindow = config.orLookback() * 2;

        boolean candShortFade = candBase && barsSinceBreakAbove > 0 && barsSinceBreakAbove <= orrWindow
                && bar.high() > orHigh && bar.close() < orHigh && bar.close() < bar.high();
        boolean candLongFade = candBase && barsSinceBreakBelow > 0 && barsSinceBreakBelow <= orrWindow
                && bar.low() < orLow && bar.close() > orLow && bar.close() > bar.low();

        boolean rsiOkShort = rsi.value() > config.rsiOverbought() && rsi.value() < config.rsiMaxShort();
        boolean rsiOkLong = rsi.value() < config.rsiOversold() && rsi.value() > config.rsiMinLong();
        boolean stochOkShort = !config.useStoch()
                || (stoch.percentK() > config.stochOb() && stoch.percentK() < prevStochK);
        boolean stochOkLong = !config.useStoch()
                || (stoch.percentK() < config.stochOs() && stoch.percentK() > prevStochK);
        boolean wickBlockedUp = config.useWickFilter() && brkWickRatioUp < config.maxWickRatio();
        boolean wickBlockedDn = config.useWickFilter() && brkWickRatioDn < config.maxWickRatio();
        boolean volSpike = !Double.isNaN(volMa.value()) && bar.volume() > volMa.value() * config.volMultiplier();

        boolean trendUp = emaFast.value() > emaSlow.value();
        boolean trendDown = emaFast.value() < emaSlow.value();
        boolean longOk = !config.trendFilter() || config.counterTrend() || trendDown;
        boolean shortOk = !config.trendFilter() || config.counterTrend() || trendUp;

        boolean cooldownOk = barsSinceEntry >= config.entryCooldown();
        boolean tradesOk = tradesToday < config.maxTradesDay();
        boolean ddBreached = !Double.isNaN(dayStartEquity) && dayStartEquity > 0
                && (dayStartEquity - equity) / dayStartEquity * 100 > config.maxDrawdownPct();

        if (!cooldownOk || !tradesOk || ddBreached) {
            return;
        }

        double minDist = atr.value() * 0.5;
        double riskAmt = equity * config.riskPercent() / 100;
        double atrRisk = atr.value() * config.atrStopMult();
        double posSize = atrRisk > 0 ? Math.floor(riskAmt / atrRisk) : 0;

        boolean modeAllowsExtrem = config.longMode() != LongMode.TREND_PULLBACK;

        // Short fade after break above (Pine: enterLong).
        if (modeAllowsExtrem && candShortFade && !wickBlockedUp && rsiOkShort && stochOkShort
                && (!config.volConfirm() || volSpike) && longOk
                && bar.close() - longTarget > minDist && posSize > 0) {
            double stop = bar.close() + atr.value() * config.atrStopMult();
            requestEntry(Signal.Side.SHORT, posSize, stop, longTarget, signals, "ORR Short Fade");
            tradesToday++;
            return;
        }

        // Long fade after break below (Pine: enterShort).
        if (modeAllowsExtrem && candLongFade && !wickBlockedDn && rsiOkLong && stochOkLong
                && (!config.volConfirm() || volSpike) && shortOk
                && shortTarget - bar.close() > minDist && posSize > 0) {
            double stop = bar.close() - atr.value() * config.atrStopMult();
            requestEntry(Signal.Side.LONG, posSize, stop, shortTarget, signals, "ORR Long Fade");
            tradesToday++;
            return;
        }

        // Trend pullback long (Pine v2.5).
        if (config.longMode() != LongMode.EXTREM_REVERSAL) {
            double pullZoneTop = orLow + orRange * 0.15;
            boolean pullTouched = bar.low() <= pullZoneTop && bar.low() < orLow;
            boolean pullRejected = bar.close() > orLow && bar.close() > bar.open();
            boolean pullRsiOk = rsi.value() < config.pullbackRsiMax();
            boolean pullStochOk = !config.pullStochOk()
                    || (stoch.percentK() < 50 && stoch.percentK() > prevStochK);
            double pullStop = Math.min(bar.low(), orLow) - atr.value() * 0.5;
            double pullRisk = bar.close() - pullStop;
            double posSizePull = pullRisk > 0 ? Math.floor(riskAmt / pullRisk) : 0;
            if (candBase && trendUp && pullTouched && pullRejected && pullRsiOk && pullStochOk
                    && orHigh - bar.close() > minDist && posSizePull > 0) {
                requestEntry(Signal.Side.LONG, posSizePull, pullStop, orHigh, signals, "Trend Pullback Long");
                tradesToday++;
            }
        }
    }

    @Override
    protected void onEntryFilled(Candle bar) {
        barsSinceEntry = 0;
        posHigh = Double.NaN;
        posLow = Double.NaN;
        trailStopPrice = Double.NaN;
    }

    private void resetExitState() {
        posHigh = Double.NaN;
        posLow = Double.NaN;
        trailStopPrice = Double.NaN;
    }

    private static double wickRatio(Candle bar) {
        double range = bar.range();
        return range > 0 ? bar.body() / range : 1.0;
    }

    private boolean isFundingTime(Candle bar) {
        Instant instant = Instant.ofEpochMilli(bar.openTimeMillis());
        int hour = instant.atOffset(ZoneOffset.UTC).get(ChronoField.HOUR_OF_DAY);
        int minute = instant.atOffset(ZoneOffset.UTC).get(ChronoField.MINUTE_OF_HOUR);
        return (hour == 0 || hour == 8 || hour == 16) && minute <= config.fundingWindow();
    }

    private static int dayStamp(Candle bar) {
        Instant instant = Instant.ofEpochMilli(bar.openTimeMillis());
        return instant.atOffset(ZoneOffset.UTC).get(ChronoField.DAY_OF_YEAR) * 100
                + instant.atOffset(ZoneOffset.UTC).get(ChronoField.YEAR) % 100;
    }

    /**
     * Pine {@code pctRank}: fraction of the previous {@code lookback} values that
     * are &lt;= current, in percent. History holds at most {@code lookback}
     * previous values; with fewer bars available the rank is correspondingly
     * lower (mirrors Pine's na comparisons evaluating to false).
     */
    private static double percentileRank(Deque<Double> history, double current, int lookback) {
        if (Double.isNaN(current) || history.isEmpty()) {
            return Double.NaN;
        }
        int count = 0;
        for (double v : history) {
            if (v <= current) {
                count++;
            }
        }
        return 100.0 * count / lookback;
    }

    private void pushHistory(Deque<Double> history, double value) {
        if (Double.isNaN(value)) {
            return;
        }
        history.addLast(value);
        while (history.size() > config.regLookback()) {
            history.removeFirst();
        }
    }

    /** Conservative same-bar ordering: stop assumed first when both levels are inside the bar. */
    private static boolean stopFirst(Candle bar) {
        return true;
    }

    @Override
    public void reset() {
        emaFast.reset();
        emaSlow.reset();
        rsi.reset();
        stoch.reset();
        sessionVwap.reset();
        volMa.reset();
        atr.reset();
        orRolling.reset();
        emaReg.reset();
        atrReg.reset();
        bbReg.reset();
        orHigh = Double.NaN;
        orLow = Double.NaN;
        prevBarHigh = Double.NaN;
        prevBarLow = Double.NaN;
        barsSinceBreakAbove = -1;
        barsSinceBreakBelow = -1;
        brkWickRatioUp = 1.0;
        brkWickRatioDn = 1.0;
        closeHist.clear();
        emaRegHist.clear();
        trendRawHist.clear();
        atrRegHist.clear();
        bbWidthHist.clear();
        regime = 4;
        pending = 4;
        pendCnt = 0;
        anchoredPv = 0;
        anchoredV = 0;
        lastRegime = 4;
        lastVwapDayStamp = -1;
        barsSinceEntry = config.entryCooldown() + 1;
        tradesToday = 0;
        currentDayStamp = -1;
        dayStartEquity = Double.NaN;
        prevStochK = Double.NaN;
        resetExitState();
        flatten();
    }
}
