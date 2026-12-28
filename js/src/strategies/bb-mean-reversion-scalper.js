// ---------------------------------------------------------------------------
// Strategy: BB Mean Reversion Scalper (Pine v6 source: "BB Mean Reversion Scalper.txt")
// Edge: mean reversion to Bollinger bands, filtered by an ADX regime gate.
// Hardening vs. Pine: entries are triggered by a CLOSED bar that closes beyond
// the band and are filled at the next open (Pine placed resting limit orders
// one bar ahead, with calc_on_every_tick = true, which can repaint).
// ---------------------------------------------------------------------------

const BB_MR_CFG = Object.freeze({
  id: 'bb-mean-reversion-scalper',
  bbLength: 20,
  bbMult: 2.0,
  useRsiFilter: false,        // Pine default: off
  rsiLen: 14,
  rsiLong: 40,                // Pine: rsi[1] < 40
  rsiShort: 60,               // Pine: rsi[1] > 60
  useAdxFilter: true,         // Pine default: on
  adxLen: 14,
  adxMax: 25,                 // Pine: adx[1] < 25
  useAtrStop: false,          // Pine default: off
  atrLen: 14,
  atrMult: 1.5,
  slPct: 0.5,                 // hard stop, % of entry
  trailActPct: 0.2,           // trailing activation, % of entry
  trailOffPct: 0.1,           // trailing offset, % of entry
  amount: 0.05,               // base-asset units (see note: Pine sized 10 % of equity)
  cooldownBars: 1,
  tickSize: 0.01,
  tickDecimals: 2,
  feeRatePerSide: 0.0005,     // 0.05 % taker per side (informational; runner applies costs)
  slippageBps: 2.0,           // informational; runner applies slippage
});

function bbMrMakeInd(cfg) {
  return {
    win: RT.makeWindow(cfg.bbLength),
    rsi: RT.makeRsi(cfg.rsiLen),
    adx: RT.makeAdx(cfg.adxLen),
    atr: RT.makeAtr(cfg.atrLen),
  };
}

function bbMrOnBar(c) {
  const { bar, st, ind, cfg } = c;

  // Previous-bar values ([1] semantics) are read before updating with this bar.
  const adxPrev = st.prev.adx === undefined ? null : st.prev.adx;
  const rsiPrev = st.prev.rsi === undefined ? null : st.prev.rsi;

  ind.win.update(bar.c);
  const rsiNow = ind.rsi.update(bar.c);
  const adxNow = ind.adx.update(bar.h, bar.l, bar.c);
  const atrNow = ind.atr.update(bar.h, bar.l, bar.c);
  st.prev.adx = adxNow;
  st.prev.rsi = rsiNow;

  const basis = ind.win.mean();
  const sd = ind.win.stdev();
  if (basis === null || sd === null) return; // BB warmup: fail-closed

  const dev = cfg.bbMult * sd;
  const lower = basis - dev;
  const upper = basis + dev;

  // 1) Position management on this closed bar (uses stops known BEFORE this bar).
  if (st.side !== null) {
    const entry = st.entryPrice;
    const stopDist = cfg.useAtrStop
      ? (atrNow === null ? null : cfg.atrMult * atrNow)
      : (entry * cfg.slPct) / 100;
    if (stopDist !== null) {
      const trailAct = (entry * cfg.trailActPct) / 100;
      const trailOff = (entry * cfg.trailOffPct) / 100;
      if (st.side === 'long') {
        const hardStop = entry - stopDist;
        if (st.highestPrice - entry >= trailAct) st.trailArmed = true;
        if (st.trailArmed) RT.ratchetStop(st, st.highestPrice - trailOff);
        const stop = st.activeStopPrice === null ? hardStop : Math.max(hardStop, st.activeStopPrice);
        const fill = RT.stopFill('long', stop, bar);
        if (fill !== null) {
          RT.requestClose(c, fill, st.trailArmed ? 'Trailing stop' : 'Hard stop');
          return;
        }
      } else {
        const hardStop = entry + stopDist;
        if (entry - st.lowestPrice >= trailAct) st.trailArmed = true;
        if (st.trailArmed) RT.ratchetStop(st, st.lowestPrice + trailOff);
        const stop = st.activeStopPrice === null ? hardStop : Math.min(hardStop, st.activeStopPrice);
        const fill = RT.stopFill('short', stop, bar);
        if (fill !== null) {
          RT.requestClose(c, fill, st.trailArmed ? 'Trailing stop' : 'Hard stop');
          return;
        }
      }
    }
    RT.updateWatermarks(st, bar);
    return;
  }

  // 2) Entries: only when flat, no queued order, no cooldown (Pine: adx[1] regime gate).
  if (st.pending !== null) return;
  const adxOk = !cfg.useAdxFilter || (c.mode === 'ohlc' && adxPrev !== null && adxPrev < cfg.adxMax);
  if (!adxOk) return;
  const rsiLongOk = !cfg.useRsiFilter || (rsiPrev !== null && rsiPrev < cfg.rsiLong);
  const rsiShortOk = !cfg.useRsiFilter || (rsiPrev !== null && rsiPrev > cfg.rsiShort);

  if (bar.c <= lower && rsiLongOk) {
    RT.requestOpen(c, 'long', cfg.amount, 'Close below lower band');
  } else if (bar.c >= upper && rsiShortOk) {
    RT.requestOpen(c, 'short', cfg.amount, 'Close above upper band');
  }
}

RT.drive({
  id: BB_MR_CFG.id,
  cfg: BB_MR_CFG,
  makeInd: bbMrMakeInd,
  onBar: bbMrOnBar,
  prices: prices,
  highs: typeof highs === 'undefined' ? null : highs,
  lows: typeof lows === 'undefined' ? null : lows,
  opens: typeof opens === 'undefined' ? null : opens,
  volumes: typeof volumes === 'undefined' ? null : volumes,
  times: typeof times === "undefined" ? null : times,
  executeOrder: executeOrder,
});
