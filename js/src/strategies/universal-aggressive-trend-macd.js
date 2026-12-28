// ---------------------------------------------------------------------------
// Strategy: Universal Aggressive Trend MACD v3.3 - Trailing TP (Dynamic Sizing)
// (Pine v6 source: "Universal Aggressive Trend MACD v3.3 - Trailing TP (Dynamic Sizing).txt")
// Edge: MACD-cross arming (valid for N bars) plus continuation breakouts in the
// direction of a 99-EMA trend with slope confirmation, gated by ADX and volume.
// Exits: ATR emergency stop (anchored at the signal close, as in Pine) and a
// peak-profit trailing take-profit.
// Hardening vs. Pine:
//  - Entries are decided on the closed bar and filled at the next open.
//  - Continuation reference = highest/lowest of the PREVIOUS bars ([1] shift).
//  - Peak profit is tracked on closed-bar closes only.
// Sizing: Pine used risk-based dynamic sizing against equity; equity is not
// available to the runner, so cfg.amount (base units) is used instead.
// ---------------------------------------------------------------------------

const UNIVERSAL_MACD_CFG = Object.freeze({
  id: 'universal-aggressive-trend-macd-v3-3',
  fastLength: 14,
  slowLength: 39,
  signalLength: 9,
  useMacdArming: true,
  macdValidBars: 10,
  useContinuation: true,
  continuationLen: 5,
  cooldownBars: 3,
  allowLongs: true,
  allowShorts: true,
  trendEmaLength: 99,
  useEmaSlope: true,
  emaSlopeBars: 3,
  adxLength: 11,
  adxThreshold: 20,
  useAdxFilter: true,
  useVolumeFilter: true,
  volSmaLength: 22,
  volMultiplier: 0.6,
  atrLength: 18,
  emergencyMult: 2.5,
  useOppositeExit: false,
  useTrailingTp: true,
  trailingTpGiveback: 3.0,    // % (relative to peak)
  trailingTpMinProfit: 0.5,   // % peak profit needed to arm
  amount: 0.05,               // base-asset units (see note above)
  tickSize: 0.01,
  tickDecimals: 2,
});

function universalMakeInd(cfg) {
  return {
    macd: RT.makeMacd(cfg.fastLength, cfg.slowLength, cfg.signalLength),
    ema: RT.makeEma(cfg.trendEmaLength),
    adx: RT.makeAdx(cfg.adxLength),
    vol: RT.makeSma(cfg.volSmaLength),
    atr: RT.makeAtr(cfg.atrLength),
    emaRing: [],
    hi: [],
    lo: [],
  };
}

function universalOnBar(c) {
  const { bar, st, ind, cfg, i } = c;
  const p = st.prev;

  // Flat: reset per-trade state so nothing leaks into the next trade.
  if (st.side === null) {
    p.peakProfit = null;
    p.trailArmed = false;
    p.emergencyStop = null;
  }

  // Continuation reference: extremes of the previous cfg.continuationLen bars.
  const prevHi = ind.hi.length >= cfg.continuationLen ? Math.max(...ind.hi) : null;
  const prevLo = ind.lo.length >= cfg.continuationLen ? Math.min(...ind.lo) : null;

  const prevMacd = p.macd === undefined ? null : p.macd;
  const m = ind.macd.update(bar.c);
  p.macd = m;
  const emaNow = ind.ema.update(bar.c);
  const adxNow = ind.adx.update(bar.h, bar.l, bar.c);
  const volNow = ind.vol.update(bar.v === null ? 0 : bar.v);
  const atrNow = ind.atr.update(bar.h, bar.l, bar.c);

  ind.hi.push(bar.h);
  ind.lo.push(bar.l);
  if (ind.hi.length > cfg.continuationLen) { ind.hi.shift(); ind.lo.shift(); }

  if (emaNow !== null) {
    ind.emaRing.push(emaNow);
    if (ind.emaRing.length > cfg.emaSlopeBars + 1) ind.emaRing.shift();
  }

  // MACD cross events on this closed bar.
  if (prevMacd && prevMacd.macd !== null && prevMacd.signal !== null && m.macd !== null && m.signal !== null) {
    p.bullCrossAt = prevMacd.macd <= prevMacd.signal && m.macd > m.signal ? i : p.bullCrossAt;
    p.bearCrossAt = prevMacd.macd >= prevMacd.signal && m.macd < m.signal ? i : p.bearCrossAt;
  }

  // 1) Management of an open position.
  if (st.side !== null) {
    const entry = st.entryPrice;
    const profitPct = st.side === 'long'
      ? ((bar.c - entry) / entry) * 100
      : ((entry - bar.c) / entry) * 100;
    p.peakProfit = p.peakProfit === null || p.peakProfit === undefined
      ? profitPct : Math.max(p.peakProfit, profitPct);
    if (p.peakProfit >= cfg.trailingTpMinProfit) p.trailArmed = true;

    // Emergency ATR stop (fixed level from the signal, gap-aware).
    const fill = RT.stopFill(st.side, p.emergencyStop, bar);
    if (fill !== null) {
      RT.requestClose(c, fill, 'Emergency ATR stop');
      return;
    }

    // Optional opposite MACD-cross exit (on the closed bar).
    if (cfg.useOppositeExit) {
      if (st.side === 'long' && p.bearCrossAt === i) { RT.requestClose(c, bar.c, 'MACD reverse'); return; }
      if (st.side === 'short' && p.bullCrossAt === i) { RT.requestClose(c, bar.c, 'MACD reverse'); return; }
    }

    // Trailing take-profit from peak profit, evaluated on the closed bar.
    if (cfg.useTrailingTp && p.trailArmed) {
      const exitLevel = p.peakProfit * (1 - cfg.trailingTpGiveback / 100);
      if (profitPct <= exitLevel) {
        RT.requestClose(c, bar.c, 'Trailing TP');
        return;
      }
    }
    return;
  }

  // 2) Entries (flat only, no queued order, cooldown respected).
  if (st.pending !== null) return;
  if (emaNow === null || adxNow === null || volNow === null || atrNow === null) return;
  if (ind.emaRing.length <= cfg.emaSlopeBars) return; // slope needs history
  const emaRef = ind.emaRing[0];

  const emaSlopeUp = !cfg.useEmaSlope || emaNow > emaRef;
  const emaSlopeDn = !cfg.useEmaSlope || emaNow < emaRef;
  const longTrendOk = bar.c > emaNow && emaSlopeUp;
  const shortTrendOk = bar.c < emaNow && emaSlopeDn;

  const adxOk = !cfg.useAdxFilter || adxNow > cfg.adxThreshold;
  const volumeOk = !cfg.useVolumeFilter || (bar.v !== null && bar.v > volNow * cfg.volMultiplier);
  if (!(adxOk && volumeOk)) return;

  const macdUp = m.macd !== null && m.signal !== null && m.macd > m.signal;
  const macdDn = m.macd !== null && m.signal !== null && m.macd < m.signal;
  const bullFresh = !cfg.useMacdArming || (p.bullCrossAt !== undefined && i - p.bullCrossAt <= cfg.macdValidBars && macdUp);
  const bearFresh = !cfg.useMacdArming || (p.bearCrossAt !== undefined && i - p.bearCrossAt <= cfg.macdValidBars && macdDn);

  const longCont = cfg.useContinuation && m.hist !== null && m.macd > m.signal && m.hist > 0
    && prevHi !== null && bar.c > prevHi;
  const shortCont = cfg.useContinuation && m.hist !== null && m.macd < m.signal && m.hist < 0
    && prevLo !== null && bar.c < prevLo;

  const cooldownOk = p.lastEntry === undefined || i - p.lastEntry >= cfg.cooldownBars;
  if (!cooldownOk) return;

  if (cfg.allowLongs && longTrendOk && (bullFresh || longCont)) {
    if (RT.requestOpen(c, 'long', cfg.amount, 'MACD long')) {
      p.emergencyStop = bar.c - atrNow * cfg.emergencyMult;
      p.lastEntry = i;
    }
  } else if (cfg.allowShorts && shortTrendOk && (bearFresh || shortCont)) {
    if (RT.requestOpen(c, 'short', cfg.amount, 'MACD short')) {
      p.emergencyStop = bar.c + atrNow * cfg.emergencyMult;
      p.lastEntry = i;
    }
  }
}

RT.drive({
  id: UNIVERSAL_MACD_CFG.id,
  cfg: UNIVERSAL_MACD_CFG,
  makeInd: universalMakeInd,
  onBar: universalOnBar,
  prices: prices,
  highs: typeof highs === 'undefined' ? null : highs,
  lows: typeof lows === 'undefined' ? null : lows,
  opens: typeof opens === 'undefined' ? null : opens,
  volumes: typeof volumes === 'undefined' ? null : volumes,
  times: typeof times === 'undefined' ? null : times,
  executeOrder: executeOrder,
});
