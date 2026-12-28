// ---------------------------------------------------------------------------
// Strategy: BB Trend Breakout Scalper - ZECUSDT 5m Optimized
// (Pine v6 source: "BB Trend Breakout Scalper - ZECUSDT 5m Optimized.txt")
// Edge: trend continuation at wide Bollinger extremes (16, 4.0), MACD cross
// timing, RSI momentum filter, hourly trade limiter, hard stop, profit lock and
// a tight trailing stop.
// Hardening vs. Pine:
//  - OCA resting orders replaced by a closed-bar trigger, filled at next open.
//  - Lock / trailing arm from the PREVIOUS watermark, not from the current bar's
//    high/low, so a bar cannot arm and then stop itself (no intrabar look-ahead).
//  - Hourly limiter uses the closed bar's open time (fail-closed without times).
// ---------------------------------------------------------------------------

const BB_TREND_CFG = Object.freeze({
  id: 'bb-trend-breakout-scalper-zec-5m',
  bbLength: 16,
  bbMult: 4.0,
  entryMode: 'LIMIT',         // 'LIMIT' (band touch) | 'STOP_BREAKOUT' (close beyond band)
  slPct: 2.0,
  useAtrStop: true,
  atrLen: 14,
  atrMult: 4.5,
  useProfitLock: true,
  lockAfterPct: 0.18,         // arm lock once price moved this far in favor
  lockProfitPct: 0.05,        // lock stop at this profit
  useTightTrail: true,
  tightTrailActPct: 0.10,
  tightTrailOffPct: 0.05,
  useRsiFilter: true,
  rsiLen: 25,
  rsiWeak: 40,                // short only if rsi[1] < 40
  rsiStrong: 60,              // long only if rsi[1] > 60
  useAdxFilter: false,
  adxLen: 6,
  adxMax: 25,
  useMacdTiming: true,
  macdFast: 8,
  macdSlow: 21,
  macdSignal: 5,
  macdValidBars: 8,
  requireMacdSide: true,
  cooldownBars: 2,
  maxTradesPerHour: 3,
  amount: 0.05,               // base-asset units (Pine: 10 % of equity; equity not available)
  tickSize: 0.01,
  tickDecimals: 2,
});

function bbTrendMakeInd(cfg) {
  return {
    win: RT.makeWindow(cfg.bbLength),
    rsi: RT.makeRsi(cfg.rsiLen),
    adx: RT.makeAdx(cfg.adxLen),
    atr: RT.makeAtr(cfg.atrLen),
    macd: RT.makeMacd(cfg.macdFast, cfg.macdSlow, cfg.macdSignal),
  };
}

function bbTrendOnBar(c) {
  const { bar, st, ind, cfg, i } = c;
  const p = st.prev;

  // [1]-values from the previous closed bar.
  const rsiPrev = p.rsi === undefined ? null : p.rsi;
  const adxPrev = p.adx === undefined ? null : p.adx;

  ind.win.update(bar.c);
  const rsiNow = ind.rsi.update(bar.c);
  const adxNow = ind.adx.update(bar.h, bar.l, bar.c);
  const atrNow = ind.atr.update(bar.h, bar.l, bar.c);
  const m = ind.macd.update(bar.c);
  p.rsi = rsiNow;
  p.adx = adxNow;

  // MACD cross arming on closed bars.
  const prevMacd = p.macd === undefined ? null : p.macd;
  if (prevMacd && prevMacd.macd !== null && prevMacd.signal !== null
      && m.macd !== null && m.signal !== null) {
    if (prevMacd.macd <= prevMacd.signal && m.macd > m.signal) p.lastBullCross = i;
    if (prevMacd.macd >= prevMacd.signal && m.macd < m.signal) p.lastBearCross = i;
  }
  p.macd = m;

  // Hourly limiter (UTC hour bucket). Only entries need it; exits never depend on time.
  if (bar.t !== null) {
    const hourStamp = Math.floor(bar.t / 3600000);
    if (p.hourStamp !== hourStamp) {
      p.hourStamp = hourStamp;
      p.tradesThisHour = 0;
    }
  }

  if (st.side === null) {
    p.lockArmed = false;
  }

  const basis = ind.win.mean();
  const sd = ind.win.stdev();

  // 1) Management of an open position (arming uses the previous watermark).
  if (st.side !== null) {
    const entry = st.entryPrice;
    const stopDist = cfg.useAtrStop
      ? (atrNow === null ? null : cfg.atrMult * atrNow)
      : (entry * cfg.slPct) / 100;
    if (stopDist !== null) {
      const hardStop = st.side === 'long' ? entry - stopDist : entry + stopDist;
      if (st.side === 'long') {
        const peakPrev = st.highestPrice;
        if (cfg.useProfitLock && peakPrev >= entry * (1 + cfg.lockAfterPct / 100)) p.lockArmed = true;
        if (cfg.useTightTrail && peakPrev >= entry * (1 + cfg.tightTrailActPct / 100)) st.trailArmed = true;
        if (p.lockArmed) RT.ratchetStop(st, entry * (1 + cfg.lockProfitPct / 100));
        if (st.trailArmed) RT.ratchetStop(st, peakPrev * (1 - cfg.tightTrailOffPct / 100));
        const stop = st.activeStopPrice === null ? hardStop : Math.max(hardStop, st.activeStopPrice);
        const fill = RT.stopFill('long', stop, bar);
        if (fill !== null) {
          RT.requestClose(c, fill, st.trailArmed ? 'Tight trailing stop' : 'Hard stop');
          return;
        }
      } else {
        const troughPrev = st.lowestPrice;
        if (cfg.useProfitLock && troughPrev <= entry * (1 - cfg.lockAfterPct / 100)) p.lockArmed = true;
        if (cfg.useTightTrail && troughPrev <= entry * (1 - cfg.tightTrailActPct / 100)) st.trailArmed = true;
        if (p.lockArmed) RT.ratchetStop(st, entry * (1 - cfg.lockProfitPct / 100));
        if (st.trailArmed) RT.ratchetStop(st, troughPrev * (1 + cfg.tightTrailOffPct / 100));
        const stop = st.activeStopPrice === null ? hardStop : Math.min(hardStop, st.activeStopPrice);
        const fill = RT.stopFill('short', stop, bar);
        if (fill !== null) {
          RT.requestClose(c, fill, st.trailArmed ? 'Tight trailing stop' : 'Hard stop');
          return;
        }
      }
    }
    RT.updateWatermarks(st, bar);
    return;
  }

  // 2) Entries (flat only, no queued order).
  if (st.pending !== null || basis === null || sd === null) return;
  if (bar.t === null) return; // fail-closed: hourly limiter needs open times
  const adxOk = !cfg.useAdxFilter || (c.mode === 'ohlc' && adxPrev !== null && adxPrev < cfg.adxMax);
  if (!adxOk) return;
  const weakOk = !cfg.useRsiFilter || (rsiPrev !== null && rsiPrev < cfg.rsiWeak);
  const strongOk = !cfg.useRsiFilter || (rsiPrev !== null && rsiPrev > cfg.rsiStrong);

  const cooldownOk = p.lastEntry === undefined || i - p.lastEntry >= cfg.cooldownBars;
  const hourlyOk = (p.tradesThisHour || 0) < cfg.maxTradesPerHour;
  if (!cooldownOk || !hourlyOk) return;

  const upper = basis + cfg.bbMult * sd;
  const lower = basis - cfg.bbMult * sd;
  const limit = cfg.entryMode === 'LIMIT';
  const longTrigger = limit ? bar.h >= upper : bar.c > upper;
  const shortTrigger = limit ? bar.l <= lower : bar.c < lower;

  const bullFresh = !cfg.useMacdTiming || (p.lastBullCross !== undefined
    && i - p.lastBullCross <= cfg.macdValidBars
    && (!cfg.requireMacdSide || (m.macd !== null && m.signal !== null && m.macd > m.signal)));
  const bearFresh = !cfg.useMacdTiming || (p.lastBearCross !== undefined
    && i - p.lastBearCross <= cfg.macdValidBars
    && (!cfg.requireMacdSide || (m.macd !== null && m.signal !== null && m.macd < m.signal)));

  if (strongOk && bullFresh && longTrigger) {
    if (RT.requestOpen(c, 'long', cfg.amount, 'BB upper breakout')) {
      p.lastEntry = i;
      p.tradesThisHour = (p.tradesThisHour || 0) + 1;
    }
  } else if (weakOk && bearFresh && shortTrigger) {
    if (RT.requestOpen(c, 'short', cfg.amount, 'BB lower breakdown')) {
      p.lastEntry = i;
      p.tradesThisHour = (p.tradesThisHour || 0) + 1;
    }
  }
}

RT.drive({
  id: BB_TREND_CFG.id,
  cfg: BB_TREND_CFG,
  makeInd: bbTrendMakeInd,
  onBar: bbTrendOnBar,
  prices: prices,
  highs: typeof highs === 'undefined' ? null : highs,
  lows: typeof lows === 'undefined' ? null : lows,
  opens: typeof opens === 'undefined' ? null : opens,
  volumes: typeof volumes === 'undefined' ? null : volumes,
  times: typeof times === 'undefined' ? null : times,
  executeOrder: executeOrder,
});
