// ---------------------------------------------------------------------------
// Strategy: QuantumForexTrader SOLUSDT SniperFusion Strategy v2.6 (1m scalp)
// (Pine v6: "QuantumForexTrader_SOLUSDT_SniperFusion_Strategy_v2.6_1mScalp.txt")
// Diagnosis: same signal engine as v3.1 with a faster 1m profile (5m MTF, EMA55,
// score 8, interval 2 min), fixed TP ladder TP1-TP5 (20 % each, rest at TP5),
// ATR-based trailing stop (activated after 5 ATR), and a stop reversal that is
// gated by the closed 5m bias (no fresh signal needed, as in Pine).
// Pine-consistent: tp1Hit is set here, so the early-exit gate works.
// ---------------------------------------------------------------------------

// @include shared/sniper-fusion-core.js

const SFSOL_V26_CFG = Object.freeze({
  id: 'quantum-forex-sniper-fusion-sol-v2-6-1m',
  historyBars: 72, confThreshold: 0.54, momentumThreshold: 0.08,
  memoryDecay: 0.88, memoryThreshold: 0.05,
  useEMAfilter: true, useMTFfilter: true, useVolFilter: true, useATRfilter: true, useCandleFilter: true,
  trendEmaLen: 55, mtfMinutes: 5, volLookback: 24, volMultiplier: 1.10,
  atrLen: 14, atrMaLen: 21, atrMultiplier: 0.95, bodyRatioMin: 0.35,
  useSniperBiasFilter: true, sniperMinPct: 57, useSniperCrossTrigger: true, strongBiasDiff: 40,
  signalIntervalMin: 2, signalScoreMin: 8, signalEdgeMin: 2, minMoveAtr: 0.30,
  useCloseActionForExit: true, allowLongs: true, allowShorts: true,
  minHoldBars: 5, earlyExitAfterTP1: true, slAtrMult: 2.5,
  useTakeProfits: true, tpStepR: 0.75,
  exitMode: 'TP_LADDER',
  autoTpLookback: 50, autoTpMinSamples: 30, autoTpQuantile: 55, autoTpMinR: 1.5, autoTpMaxR: 8.0,
  exitFallbackR: 3.0, fractalLen: 5,
  useTSL: true, tslAtrMult: 2.0, tslActivationMode: 'ATR', tslActivationValue: 5.0,
  useProfitLock: false, plGivebackR: 1.0,
  useEarlyExit: true, exitEmaLen: 9, useRsiExit: true, rsiLength: 14, rsiOB: 75, rsiOS: 25,
  reversalMode: 'BIAS_5M',
  useTimeFilter: false, startHour: 7, endHour: 23,
  amount: 0.05,
  cooldownBars: 0,
  tickSize: 0.01, tickDecimals: 2,   // verify against the exchange tick
});

function sfsolMakeInd(cfg) { return sfMakeInd(cfg); }
function sfsolOnBar(c) { sfOnBar(c); }

RT.drive({
  id: SFSOL_V26_CFG.id,
  cfg: SFSOL_V26_CFG,
  makeInd: sfsolMakeInd,
  onBar: sfsolOnBar,
  prices: prices,
  highs: typeof highs === 'undefined' ? null : highs,
  lows: typeof lows === 'undefined' ? null : lows,
  opens: typeof opens === 'undefined' ? null : opens,
  volumes: typeof volumes === 'undefined' ? null : volumes,
  times: typeof times === 'undefined' ? null : times,
  executeOrder: executeOrder,
});
