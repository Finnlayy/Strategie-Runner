// ---------------------------------------------------------------------------
// SniperFusion core. Shared by
//   - "QuantumForexTrader_SniperFusion_Strategy_v3.1__d17d8751cb"  (exitMode TRAILING default)
//   - "QuantumForexTrader_SOLUSDT_SniperFusion_Strategy_v2.6_1mScalp" (TP ladder + stop reversal)
// Included into the strategy files via `// @include shared/sniper-fusion-core.js`.
//
// Pine semantics kept:
//   - Quantum core (historyBars close-to-close moves, weighted, memory with decay)
//   - 7-feature sniper score (VWAP, RSI, MACD, EMA9/21, ADX+EMA9, volume, 5m RSI)
//   - 16-component long/short score, signal interval, rearm distance, score edge
//   - 5m / MTF bias via closed higher-timeframe buckets, `[1]` + lookahead_off semantics
//   - Entry at next open (Pine fills market orders on the next bar), anchoring of
//     stop/TP levels to the fill price with the fill-bar ATR (Pine "anchored" block)
//   - Early reversal exits, RSI exhaustion, opposite-signal close (after minHoldBars)
// Hardening vs. Pine (documented in each strategy file):
//   - Trailing / profit-lock use watermarks of PREVIOUS bars (no intrabar look-ahead)
//   - Bars with missing volume or open time: no entries (fail-closed)
// ---------------------------------------------------------------------------

function sfQuantile(arr, pct) {
  const n = arr.length;
  if (n === 0) return null;
  const s = arr.slice().sort((a, b) => a - b);
  const q = Math.max(0, Math.min(100, pct)) * 0.01;
  const pos = (n - 1) * q;
  const lo = Math.floor(pos);
  const hi = Math.ceil(pos);
  return lo === hi ? s[lo] : s[lo] + (s[hi] - s[lo]) * (pos - lo);
}

function sfRollPush(arr, v, maxLen) {
  if (RT.isNum(v) && v >= 0) {
    arr.push(v);
    if (arr.length > maxLen) arr.shift();
  }
}

// Closed-bucket feed for higher timeframes. onComplete(lastCloseOfBucket) fires
// when the first bar of the NEXT bucket arrives (= bucket confirmed, lookahead_off).
function sfBucketFeed(tfMs, onComplete) {
  return {
    id: null,
    close: null,
    push(bar) {
      const b = Math.floor(bar.t / tfMs);
      if (this.id !== null && b !== this.id) onComplete(this.close);
      this.id = b;
      this.close = bar.c;
    },
  };
}

function sfMakeInd(cfg) {
  const ind = {
    ema9: RT.makeEma(9),
    ema21: RT.makeEma(21),
    trend: RT.makeEma(cfg.trendEmaLen),
    exitEma: RT.makeEma(cfg.exitEmaLen),
    rsi: RT.makeRsi(cfg.rsiLength),
    macd: RT.makeMacd(12, 26, 9),
    adx: RT.makeAdx(14),
    atr: RT.makeAtr(cfg.atrLen),
    atrBase: RT.makeSma(cfg.atrMaLen),
    volAvg: RT.makeSma(20),
    volSma: RT.makeSma(cfg.volLookback),
    vwapDay: null,
    vwapPv: 0,
    vwapV: 0,
    closes: [],
    highs: [],
    lows: [],
    fracH: null,
    fracL: null,
    rsi5mCalc: RT.makeRsi(cfg.rsiLength),
    rsi5mHist: [],
    mtfEma: RT.makeEma(cfg.trendEmaLen),
    mtfPrevEma: null,
    mtfHist: [],
  };
  ind.rsi5mFeed = sfBucketFeed(300000, (close) => {
    ind.rsi5mHist.push(ind.rsi5mCalc.update(close));
    if (ind.rsi5mHist.length > 3) ind.rsi5mHist.shift();
  });
  ind.mtfFeed = sfBucketFeed(cfg.mtfMinutes * 60000, (close) => {
    const e = ind.mtfEma.update(close);
    let cond = { bull: false, bear: false };
    if (e !== null && ind.mtfPrevEma !== null) {
      cond = { bull: close > e && e > ind.mtfPrevEma, bear: close < e && e < ind.mtfPrevEma };
    }
    ind.mtfPrevEma = e;
    ind.mtfHist.push(cond);
    if (ind.mtfHist.length > 3) ind.mtfHist.shift();
  });
  return ind;
}

// Pine `[1]` on a confirmed higher-timeframe series: the value of the bucket before the last one.
function sfHtfPrev(hist) {
  return hist.length >= 2 ? hist[hist.length - 2] : null;
}

function sfQuantum(cfg, ind, p) {
  const histLen = Math.min(cfg.historyBars, 4096);
  const n = ind.closes.length;
  let upCount = 0;
  let downCount = 0;
  for (let k = 1; k <= histLen && k + 1 <= n; k++) {
    const chg = ind.closes[n - k] - ind.closes[n - k - 1];
    const weight = 1.0 + (histLen - k) / histLen;
    if (chg > 0) upCount += weight;
    else if (chg < 0) downCount += weight;
  }
  const total = upCount + downCount;
  const bullProb = total > 0 ? upCount / total : 0;
  const bearProb = total > 0 ? downCount / total : 0;
  const trendDir = bullProb > bearProb ? 1 : bearProb > bullProb ? -1 : 0;
  const stateMomentum = Math.abs(bullProb - bearProb);
  const confidence = Math.max(bullProb, bearProb);
  const memoryInput = trendDir === 1 ? 0.18 + stateMomentum * 0.30
    : trendDir === -1 ? -(0.18 + stateMomentum * 0.30) : 0;
  const prevMemory = p.qMemory === undefined ? 0 : p.qMemory;
  const qMemory = Math.max(-1, Math.min(1, prevMemory * cfg.memoryDecay + memoryInput));
  p.qMemory = qMemory;
  const memoryBias = qMemory > cfg.memoryThreshold ? 1 : qMemory < -cfg.memoryThreshold ? -1 : 0;
  const preferredDir = trendDir !== 0 ? trendDir : memoryBias;
  return {
    trendDir,
    memoryBias,
    preferredDir,
    confidenceScore: confidence >= cfg.confThreshold ? 1 : 0,
    momentumScore: stateMomentum >= cfg.momentumThreshold ? 1 : 0,
  };
}

// Entry evaluation on the closed bar. Returns raw long/short signals.
function sfSignals(cfg, bar, ind, p, i, q, v) {
  const close = bar.c;
  const open = bar.o;
  const range = Math.max(bar.h - bar.l, 1e-8);
  const bodyRatio = Math.abs(close - open) / range;
  const bullCandle = close > open && bodyRatio >= cfg.bodyRatioMin;
  const bearCandle = close < open && bodyRatio >= cfg.bodyRatioMin;

  const emaSlope = v.trend - v.trendPrev;
  const emaBull = close > v.trend && emaSlope > 0;
  const emaBear = close < v.trend && emaSlope < 0;
  const volOK = v.volSMA !== null && v.volume > v.volSMA * cfg.volMultiplier;
  const atrOK = !cfg.useATRfilter || (v.atrBase !== null && v.atr >= v.atrBase * cfg.atrMultiplier);

  // Sniper score: 7 features per side.
  let bullS = 0;
  let bearS = 0;
  if (close > v.vwap) bullS++; else if (close < v.vwap) bearS++;
  if (v.rsi > 50) bullS++; else if (v.rsi < 50) bearS++;
  if (v.macd.macd > v.macd.signal) bullS++; else if (v.macd.macd < v.macd.signal) bearS++;
  if (v.e9 > v.e21) bullS++; else if (v.e9 < v.e21) bearS++;
  if (v.adx > 25 && close > v.e9) bullS++;
  if (v.adx > 25 && close < v.e9) bearS++;
  if (v.volume > v.volAvg && close > open) bullS++;
  if (v.volume > v.volAvg && close < open) bearS++;
  if (v.rsi5m > 50) bullS++; else if (v.rsi5m < 50) bearS++;
  const bullPct = (bullS / 7) * 100;
  const bearPct = (bearS / 7) * 100;
  const biasDiff = bullPct - bearPct;

  const sniperLongBias = bullPct > bearPct && bullPct >= cfg.sniperMinPct;
  const sniperShortBias = bearPct > bullPct && bearPct >= cfg.sniperMinPct;
  const crossUp = p.prevE9 !== null && p.prevE21 !== null && p.prevE9 <= p.prevE21 && v.e9 > v.e21;
  const crossDn = p.prevE9 !== null && p.prevE21 !== null && p.prevE9 >= p.prevE21 && v.e9 < v.e21;
  const sniperLongTrigger = cfg.useSniperCrossTrigger && crossUp && sniperLongBias
    && close > v.vwap && v.macd.macd > v.macd.signal && v.rsi5m > 50;
  const sniperShortTrigger = cfg.useSniperCrossTrigger && crossDn && sniperShortBias
    && close < v.vwap && v.macd.macd < v.macd.signal && v.rsi5m < 50;

  const longScore = (q.preferredDir === 1 ? 2 : 0) + (q.trendDir === 1 ? 1 : 0) + (q.memoryBias === 1 ? 1 : 0)
    + q.confidenceScore + q.momentumScore
    + (!cfg.useEMAfilter || emaBull ? 1 : 0)
    + (!cfg.useMTFfilter || v.mtfBull ? 1 : 0)
    + (!cfg.useVolFilter || volOK ? 1 : 0)
    + (atrOK ? 1 : 0)
    + (!cfg.useCandleFilter || bullCandle ? 1 : 0)
    + (bullPct > bearPct ? 2 : 0)
    + (biasDiff >= cfg.strongBiasDiff ? 1 : 0)
    + (close > v.vwap ? 1 : 0)
    + (v.macd.macd > v.macd.signal ? 1 : 0)
    + (v.adx > 25 ? 1 : 0)
    + (v.rsi5m > 50 ? 1 : 0);
  const shortScore = (q.preferredDir === -1 ? 2 : 0) + (q.trendDir === -1 ? 1 : 0) + (q.memoryBias === -1 ? 1 : 0)
    + q.confidenceScore + q.momentumScore
    + (!cfg.useEMAfilter || emaBear ? 1 : 0)
    + (!cfg.useMTFfilter || v.mtfBear ? 1 : 0)
    + (!cfg.useVolFilter || volOK ? 1 : 0)
    + (atrOK ? 1 : 0)
    + (!cfg.useCandleFilter || bearCandle ? 1 : 0)
    + (bearPct > bullPct ? 2 : 0)
    + (-biasDiff >= cfg.strongBiasDiff ? 1 : 0)
    + (close < v.vwap ? 1 : 0)
    + (v.macd.macd < v.macd.signal ? 1 : 0)
    + (v.adx > 25 ? 1 : 0)
    + (v.rsi5m < 50 ? 1 : 0);
  const longEdge = longScore - shortScore;
  const shortEdge = shortScore - longScore;

  const intervalBars = Math.max(1, Math.ceil((cfg.signalIntervalMin * 60000) / v.barMs));
  const newCheck = p.lastSignalBar === undefined || p.lastSignalBar === null || i - p.lastSignalBar >= intervalBars;
  const lastType = p.lastSignalType === undefined ? 0 : p.lastSignalType;
  const lastPrice = p.lastSignalPrice === undefined ? null : p.lastSignalPrice;
  const longRearm = lastPrice === null || lastType !== 1 || close >= lastPrice + v.atr * cfg.minMoveAtr;
  const shortRearm = lastPrice === null || lastType !== -1 || close <= lastPrice - v.atr * cfg.minMoveAtr;
  const longBiasGate = !cfg.useSniperBiasFilter || sniperLongBias || biasDiff >= cfg.strongBiasDiff;
  const shortBiasGate = !cfg.useSniperBiasFilter || sniperShortBias || -biasDiff >= cfg.strongBiasDiff;

  let rawLong = v.sessionOK && newCheck && longRearm && longBiasGate
    && longScore >= cfg.signalScoreMin && longEdge >= cfg.signalEdgeMin;
  let rawShort = v.sessionOK && newCheck && shortRearm && shortBiasGate
    && shortScore >= cfg.signalScoreMin && shortEdge >= cfg.signalEdgeMin;
  rawLong = rawLong || sniperLongTrigger;
  rawShort = rawShort || sniperShortTrigger;
  if (rawLong && rawShort) {
    if (bullPct >= bearPct) rawShort = false;
    else rawLong = false;
  }
  return { rawLong, rawShort, longScore, shortScore };
}

function sfSessionOK(cfg, bar) {
  if (!cfg.useTimeFilter) return true;
  if (bar.t === null) return false;
  // Pine uses exchange time; the runner only provides epoch ms, so UTC is used.
  const h = Math.floor(bar.t / 3600000) % 24;
  return cfg.startHour <= cfg.endHour
    ? (h >= cfg.startHour && h < cfg.endHour)
    : (h >= cfg.startHour || h < cfg.endHour);
}

// Closes the position (full) and records the cycle result for AUTO_TP learning.
function sfClose(c, p, refPrice, reason) {
  const st = c.st;
  if (st.side === null) return false;
  if (p.anchored && c.cfg.exitMode === 'AUTO_TP' && p.autoEntryAtr > 0) {
    const dir = st.side === 'long' ? 1 : -1;
    if ((refPrice - st.entryPrice) * dir > 0) {
      sfRollPush(p.winMfe, p.cycleMfe, c.cfg.autoTpLookback);
    }
  }
  p.anchored = false;
  return RT.requestClose(c, refPrice, reason);
}

// Opens a new position (queued, fills at next open) and resets the signal memory.
function sfOpen(c, dir, bar, cfg, p, reason) {
  if (!RT.requestOpen(c, dir, cfg.amount, reason)) return false;
  p.lastSignalBar = c.i;
  p.lastSignalType = dir === 'long' ? 1 : -1;
  p.lastSignalPrice = bar.c;
  return true;
}

// Stop / target level helpers relative to the anchored fill.
function sfAutoDist(p, cfg, risk, atrNow) {
  let d = risk * cfg.exitFallbackR;
  if (p.winMfe.length >= cfg.autoTpMinSamples && atrNow > 0) {
    const q = sfQuantile(p.winMfe, cfg.autoTpQuantile);
    d = Math.max(risk * cfg.autoTpMinR, Math.min(risk * cfg.autoTpMaxR, q * atrNow));
  }
  return d;
}

function sfOnBar(c) {
  const { bar, st, ind, cfg, i } = c;
  const p = st.prev;
  if (!Array.isArray(p.winMfe)) p.winMfe = [];

  // Previous-bar snapshots ([1] semantics), read before this bar is folded in.
  const prevE9 = ind.ema9.value();
  const prevE21 = ind.ema21.value();
  const prevTrend = ind.trend.value();
  const prevExit = ind.exitEma.value();
  const prevRsi = p.rsi === undefined ? null : p.rsi;
  const prevBar = p.bar === undefined ? null : p.bar;
  const prevClose = p.close === undefined ? null : p.close;
  p.prevE9 = prevE9;
  p.prevE21 = prevE21;

  // Bar period measured from open times (causal; the chart period is not visible to the runner).
  if (bar.t !== null && p.lastT !== undefined && p.lastT !== null && bar.t > p.lastT) {
    p.barMs = bar.t - p.lastT;
  }
  p.lastT = bar.t;

  // Indicator updates on this closed bar.
  ind.ema9.update(bar.c);
  ind.ema21.update(bar.c);
  const trendNow = ind.trend.update(bar.c);
  const exitNow = ind.exitEma.update(bar.c);
  const rsiNow = ind.rsi.update(bar.c);
  const macdNow = ind.macd.update(bar.c);
  const adxNow = ind.adx.update(bar.h, bar.l, bar.c);
  const atrNow = ind.atr.update(bar.h, bar.l, bar.c);
  const volume = bar.v;
  const volAvgNow = volume === null ? null : ind.volAvg.update(volume);
  const volSmaNow = volume === null ? null : ind.volSma.update(volume);
  const atrBaseNow = atrNow === null ? ind.atrBase.value() : ind.atrBase.update(atrNow);
  ind.closes.push(bar.c);
  const keepCloses = Math.min(cfg.historyBars, 4096) + 2;
  if (ind.closes.length > keepCloses) ind.closes.shift();
  sfUpdateFractals(cfg, ind, bar, p);

  p.rsi = rsiNow;
  p.bar = bar;
  p.close = bar.c;

  // VWAP of hlc3, reset per UTC day. Needs volume.
  let vwapNow = null;
  if (volume !== null && bar.t !== null) {
    const day = Math.floor(bar.t / 86400000);
    if (ind.vwapDay !== day) { ind.vwapDay = day; ind.vwapPv = 0; ind.vwapV = 0; }
    ind.vwapPv += ((bar.h + bar.l + bar.c) / 3) * volume;
    ind.vwapV += volume;
    vwapNow = ind.vwapV > 0 ? ind.vwapPv / ind.vwapV : null;
  }

  // Higher-timeframe feeds (closed buckets only).
  if (bar.t !== null) {
    ind.rsi5mFeed.push(bar);
    ind.mtfFeed.push(bar);
  }
  const rsi5m = sfHtfPrev(ind.rsi5mHist);
  const mtfPrev = sfHtfPrev(ind.mtfHist);
  const mtfBull = !!(mtfPrev && mtfPrev.bull);
  const mtfBear = !!(mtfPrev && mtfPrev.bear);

  const q = sfQuantum(cfg, ind, p);
  const sessionOK = sfSessionOK(cfg, bar);
  const barMs = p.barMs === undefined ? null : p.barMs;

  const warm = trendNow !== null && prevTrend !== null && exitNow !== null
    && rsiNow !== null && macdNow.signal !== null && adxNow !== null && atrNow !== null
    && atrBaseNow !== null && volAvgNow !== null && volSmaNow !== null && vwapNow !== null
    && ind.ema21.value() !== null && rsi5m !== null && ind.closes.length >= cfg.historyBars + 2
    && volume !== null && barMs !== null && macdNow.macd !== null;

  let sig = { rawLong: false, rawShort: false };
  if (warm) {
    sig = sfSignals(cfg, bar, ind, p, i, q, {
      vwap: vwapNow, rsi: rsiNow, rsi5m, macd: macdNow, adx: adxNow,
      e9: ind.ema9.value(), e21: ind.ema21.value(), volAvg: volAvgNow, volume, volSMA: volSmaNow,
      atr: atrNow, atrBase: atrBaseNow, trend: trendNow, trendPrev: prevTrend,
      mtfBull, mtfBear, barMs, sessionOK,
    });
  }

  // ---- Flat: reset per-trade memory ----
  if (st.side === null) {
    p.anchored = false;
  }

  // ---- In position ----
  if (st.side !== null) {
    const side = st.side;
    const dir = side === 'long' ? 1 : -1;

    // Anchor to the fill (first bar in the position), exactly like Pine's
    // "if inLong and not anchored" block: risk = ATR of this bar.
    if (!p.anchored && atrNow !== null) {
      p.anchored = true;
      const entry = st.entryPrice;
      const risk = atrNow * cfg.slAtrMult;
      p.entryRisk = risk;
      p.autoEntryAtr = atrNow;
      p.cycleMfe = 0;
      p.tp1Touched = false;
      p.tpFilled = [false, false, false, false, false];
      p.tslActive = false;
      p.trailStop = null;
      p.lockStop = null;
      p.autoTp = cfg.exitMode === 'AUTO_TP' ? entry + dir * sfAutoDist(p, cfg, risk, atrNow) : null;
      p.fracTp = null;
      if (cfg.exitMode === 'FRACTAL_TP') {
        p.fracTp = side === 'long'
          ? (ind.fracH !== null && ind.fracH > entry ? ind.fracH : entry + risk * cfg.exitFallbackR)
          : (ind.fracL !== null && ind.fracL < entry ? ind.fracL : entry - risk * cfg.exitFallbackR);
      }
    }
    if (!p.anchored) return;

    const entry = st.entryPrice;
    const risk = p.entryRisk;
    const initialStop = entry - dir * risk;

    // Effective stop from PREVIOUS-bar state (trail / lock are monotone and only move on closed bars).
    let effStop = initialStop;
    if (cfg.useTSL && p.tslActive && p.trailStop !== null) {
      effStop = side === 'long' ? Math.max(effStop, p.trailStop) : Math.min(effStop, p.trailStop);
    }
    if (cfg.useProfitLock && p.lockStop !== null) {
      effStop = side === 'long' ? Math.max(effStop, p.lockStop) : Math.min(effStop, p.lockStop);
    }

    // 1) Stop (gap-aware). Full exit, then optional reversal.
    const stopFill = RT.stopFill(side, effStop, bar);
    if (stopFill !== null) {
      const tp5Done = p.tpFilled[4] === true;
      sfClose(c, p, stopFill, 'Stop loss');
      st.cooldownLeft = 0;
      if (cfg.reversalMode === 'SAR_LONG') {
        // v3.1: a long stop-out reverses short unconditionally (no signal check).
        if (side === 'long' && cfg.allowShorts) {
          sfOpen(c, 'short', bar, cfg, p, 'SAR reverse short');
        }
      } else if (cfg.reversalMode === 'BIAS_5M') {
        // v2.6: after a stop-out (no TP5), enter the opposite side if the closed 5m bias agrees.
        if (!tp5Done && sessionOK) {
          if (side === 'long' && cfg.allowShorts && mtfBear) sfOpen(c, 'short', bar, cfg, p, 'Stop reversal short');
          else if (side === 'short' && cfg.allowLongs && mtfBull) sfOpen(c, 'long', bar, cfg, p, 'Stop reversal long');
        }
      }
      return;
    }

    // 2) TP touch flag (tp1Hit in v2.6; Pine v3.1 never sets it, see notes).
    if (!p.tp1Touched) {
      const tp1 = entry + dir * risk * cfg.tpStepR;
      if (side === 'long' ? bar.h >= tp1 : bar.l <= tp1) p.tp1Touched = true;
    }

    // 3) Take-profit exits.
    if (cfg.useTakeProfits) {
      if (cfg.exitMode === 'TP_LADDER') {
        for (let k = 0; k < 5 && st.side !== null; k++) {
          if (p.tpFilled[k]) continue;
          const tp = entry + dir * risk * cfg.tpStepR * (k + 1);
          const tf = RT.targetFill(side, tp, bar);
          if (tf === null) continue;
          p.tpFilled[k] = true;
          if (k < 4) {
            RT.requestPartialClose(c, cfg.amount * 0.2, tf, 'TP' + (k + 1));
          } else {
            sfClose(c, p, tf, 'TP5 rest');
          }
        }
        if (st.side === null) return;
      } else if (cfg.exitMode === 'AUTO_TP' && p.autoTp !== null) {
        const tf = RT.targetFill(side, p.autoTp, bar);
        if (tf !== null) { sfClose(c, p, tf, 'Auto TP'); return; }
      } else if (cfg.exitMode === 'FRACTAL_TP' && p.fracTp !== null) {
        // Fractal target: ratchets with new confirmed pivots beyond the entry (bar-confirmed).
        const tf = RT.targetFill(side, p.fracTp, bar);
        if (tf !== null) { sfClose(c, p, tf, 'Fractal TP'); return; }
      }
    }

    // 4) Signal-based exits (after the minimum hold). Pine counts the fill bar as 1.
    const holdOk = st.barsInTrade + 1 >= cfg.minHoldBars;
    const tp1Gate = !cfg.earlyExitAfterTP1 || p.tp1Touched;
    const rsiExhaustion = cfg.useRsiExit && prevRsi !== null && (side === 'long'
      ? (prevRsi > cfg.rsiOB && rsiNow < cfg.rsiOB)
      : (prevRsi < cfg.rsiOS && rsiNow > cfg.rsiOS));
    const bullishEng = prevBar !== null && bar.c > bar.o && prevBar.c < prevBar.o
      && bar.c > prevBar.o && bar.o < prevBar.c;
    const bearishEng = prevBar !== null && bar.c < bar.o && prevBar.c > prevBar.o
      && bar.c < prevBar.o && bar.o > prevBar.c;
    const earlyRaw = cfg.useEarlyExit && prevExit !== null && exitNow !== null && (side === 'long'
      ? ((prevClose !== null && prevClose >= prevExit && bar.c < exitNow) || rsiExhaustion || bearishEng)
      : ((prevClose !== null && prevClose <= prevExit && bar.c > exitNow) || rsiExhaustion || bullishEng));
    const earlyExit = earlyRaw && holdOk && tp1Gate;
    const oppositeExit = cfg.useCloseActionForExit && holdOk
      && (side === 'long' ? sig.rawShort : sig.rawLong);
    if (earlyExit || oppositeExit) {
      sfClose(c, p, bar.c, earlyExit ? 'Early reversal exit' : 'Opposite signal exit');
      return;
    }

    // 5) Watermarks include this bar only after all checks above (no intrabar look-ahead).
    RT.updateWatermarks(st, bar);

    // 6) Learning / ratchets for the next bar.
    if (cfg.exitMode === 'AUTO_TP' && p.autoEntryAtr > 0) {
      const mfe = side === 'long' ? (bar.h - entry) / p.autoEntryAtr : (entry - bar.l) / p.autoEntryAtr;
      p.cycleMfe = Math.max(p.cycleMfe, mfe);
    }
    if (cfg.exitMode === 'FRACTAL_TP' && p.fracTp !== null && p.newFracH !== null && side === 'long'
        && p.newFracH > entry) {
      p.fracTp = Math.max(p.fracTp, p.newFracH);
    }
    if (cfg.exitMode === 'FRACTAL_TP' && p.fracTp !== null && p.newFracL !== null && side === 'short'
        && p.newFracL < entry) {
      p.fracTp = Math.min(p.fracTp, p.newFracL);
    }
    const reachedR = risk > 0 ? dir * (st.highestPrice - entry) / risk : 0;
    const reachedRShort = risk > 0 ? (entry - st.lowestPrice) / risk : 0;
    const reached = side === 'long' ? reachedR : reachedRShort;
    if (cfg.useTSL && atrNow !== null) {
      const activated = cfg.tslActivationMode === 'R'
        ? reached >= cfg.tslActivationValue
        : (side === 'long' ? st.highestPrice - entry : entry - st.lowestPrice) >= atrNow * cfg.tslActivationValue;
      if (activated) p.tslActive = true;
      if (p.tslActive) {
        const cand = side === 'long' ? st.highestPrice - atrNow * cfg.tslAtrMult
          : st.lowestPrice + atrNow * cfg.tslAtrMult;
        p.trailStop = p.trailStop === null ? cand : (side === 'long' ? Math.max(p.trailStop, cand) : Math.min(p.trailStop, cand));
      }
    }
    if (cfg.useProfitLock && risk > 0 && reached >= 2.0) {
      const cand = side === 'long'
        ? entry + (reached - cfg.plGivebackR) * risk
        : entry - (reached - cfg.plGivebackR) * risk;
      p.lockStop = p.lockStop === null ? cand : (side === 'long' ? Math.max(p.lockStop, cand) : Math.min(p.lockStop, cand));
    }
    return;
  }

  // ---- Flat: entries ----
  if (!warm || st.pending !== null) return;
  if (sig.rawLong && cfg.allowLongs) sfOpen(c, 'long', bar, cfg, p, 'Long entry');
  else if (sig.rawShort && cfg.allowShorts) sfOpen(c, 'short', bar, cfg, p, 'Short entry');
}

// Fractal pivots (ta.pivothigh / ta.pivotlow with L = R = fractalLen). A pivot at
// bar i-L is confirmed on bar i, so it is only used from the confirming bar onward.
function sfUpdateFractals(cfg, ind, bar, p) {
  const fl = cfg.fractalLen;
  ind.highs.push(bar.h);
  ind.lows.push(bar.l);
  if (ind.highs.length > 2 * fl + 1) ind.highs.shift();
  if (ind.lows.length > 2 * fl + 1) ind.lows.shift();
  p.newFracH = null;
  p.newFracL = null;
  if (ind.highs.length === 2 * fl + 1) {
    const hc = ind.highs[fl];
    let isH = true;
    for (let k = 0; k < ind.highs.length; k++) if (k !== fl && ind.highs[k] > hc) { isH = false; break; }
    if (isH) { ind.fracH = hc; p.newFracH = hc; }
    const lc = ind.lows[fl];
    let isL = true;
    for (let k = 0; k < ind.lows.length; k++) if (k !== fl && ind.lows[k] < lc) { isL = false; break; }
    if (isL) { ind.fracL = lc; p.newFracL = lc; }
  }
}
