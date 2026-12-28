// ---------------------------------------------------------------------------
// Strategy: QuantumForexTrader SniperFusion Strategy v3.1
// (Pine v6: "QuantumForexTrader_SniperFusion_Strategy_v3.1__d17d8751cb.txt")
// Diagnosis: Pine strategy with quantum-memory core, 7-feature sniper score,
// 16-component long/short score, 15m MTF trend filter, TP-trailing exit mode
// ("Trailing from Top" = default), profit lock and SAR-style long->short reversal.
// Pine bug kept visible: tp1Hit is never set in v3.1, so "early exits only after
// TP1" never fires in Pine. Here the TP1 touch is tracked, so the gate works.
// ---------------------------------------------------------------------------

// @include shared/sniper-fusion-core.js

const SF31_CFG = Object.freeze({
  id: 'quantum-forex-sniper-fusion-v3-1',
  // Quantum core
  historyBars: 72, confThreshold: 0.54, momentumThreshold: 0.08,
  memoryDecay: 0.88, memoryThreshold: 0.05,
  // Filters
  useEMAfilter: true, useMTFfilter: true, useVolFilter: true, useATRfilter: true, useCandleFilter: true,
  trendEmaLen: 34, mtfMinutes: 15, volLookback: 24, volMultiplier: 0.90,
  atrLen: 14, atrMaLen: 21, atrMultiplier: 0.95, bodyRatioMin: 0.35,
  // Sniper
  useSniperBiasFilter: true, sniperMinPct: 57, useSniperCrossTrigger: true, strongBiasDiff: 40,
  // Signal
  signalIntervalMin: 15, signalScoreMin: 10, signalEdgeMin: 2, minMoveAtr: 0.30,
  useCloseActionForExit: true, allowLongs: true, allowShorts: true,
  // Hold / TP
  minHoldBars: 6, earlyExitAfterTP1: true, slAtrMult: 1.5,
  useTakeProfits: true, tpStepR: 0.5,
  exitMode: 'TRAILING',            // 'TRAILING' | 'TP_LADDER' | 'AUTO_TP' | 'FRACTAL_TP'
  autoTpLookback: 50, autoTpMinSamples: 30, autoTpQuantile: 55, autoTpMinR: 1.5, autoTpMaxR: 8.0,
  exitFallbackR: 3.0, fractalLen: 5,
  // Trailing SL and profit lock (R based, as in Pine)
  useTSL: true, tslAtrMult: 1.25, tslActivationMode: 'R', tslActivationValue: 2.0,
  useProfitLock: true, plGivebackR: 1.0,
  // Early exits
  useEarlyExit: true, exitEmaLen: 9, useRsiExit: true, rsiLength: 14, rsiOB: 75, rsiOS: 25,
  // Reversal after a long stop-out (SAR trigger)
  reversalMode: 'SAR_LONG',
  // Time filter (off by default in Pine)
  useTimeFilter: false, startHour: 7, endHour: 23,
  // Execution
  amount: 0.05,                    // base units; Pine sized by % equity (equity not available)
  cooldownBars: 0,
  tickSize: 0.01, tickDecimals: 2,   // verify against the exchange tick
});

function sf31MakeInd(cfg) { return sfMakeInd(cfg); }
function sf31OnBar(c) { sfOnBar(c); }

RT.drive({
  id: SF31_CFG.id,
  cfg: SF31_CFG,
  makeInd: sf31MakeInd,
  onBar: sf31OnBar,
  prices: prices,
  highs: typeof highs === 'undefined' ? null : highs,
  lows: typeof lows === 'undefined' ? null : lows,
  opens: typeof opens === 'undefined' ? null : opens,
  volumes: typeof volumes === 'undefined' ? null : volumes,
  times: typeof times === 'undefined' ? null : times,
  executeOrder: executeOrder,
});
