// Shared runtime for all converted strategies.
// This file is inlined by js/build.js into every strategy script, so it must not
// use require/import. Everything is accessed through the RT namespace.

const RT = (function () {
  'use strict';

  const COSTS = Object.freeze({ feeRatePerSide: 0.0005, slippageBps: 2.0 });

  const isNum = (x) => typeof x === 'number' && Number.isFinite(x);
  const isArrOfLen = (a, n) => Array.isArray(a) && a.length === n;

  // ---------------------------------------------------------------------------
  // Indicators. All are stateful and update in O(1) per bar (ring buffers
  // where a window is needed). Warmup is fail-closed: value() returns null
  // until the indicator is fully converged.
  // ---------------------------------------------------------------------------

  // Wilder RMA, seeded with the SMA of the first `len` inputs (Pine ta.rma).
  function makeRma(len) {
    let seedSum = 0;
    let seeded = 0;
    let v = null;
    return {
      update(x) {
        if (v === null) {
          seedSum += x;
          seeded++;
          if (seeded === len) v = seedSum / len;
          return v;
        }
        v = (v * (len - 1) + x) / len;
        return v;
      },
      value() { return v; },
    };
  }

  // EMA seeded with the SMA of the first `len` inputs (Pine ta.ema).
  function makeEma(len) {
    const k = 2 / (len + 1);
    let seedSum = 0;
    let seeded = 0;
    let v = null;
    return {
      update(x) {
        if (v === null) {
          seedSum += x;
          seeded++;
          if (seeded === len) v = seedSum / len;
          return v;
        }
        v = (x - v) * k + v;
        return v;
      },
      value() { return v; },
    };
  }

  // Ring-buffer window with running mean and population stdev (1/N).
  // Welford add/remove keeps the variance numerically stable.
  function makeWindow(len) {
    const buf = new Float64Array(len);
    let idx = 0;
    let n = 0;
    let mean = 0;
    let m2 = 0;
    return {
      update(x) {
        if (n === len) {
          const old = buf[idx];
          if (n > 1) {
            const meanOld = mean;
            mean = (n * meanOld - old) / (n - 1);
            m2 -= (old - meanOld) * (old - mean);
          }
          n--;
        }
        buf[idx] = x;
        idx = (idx + 1) % len;
        n++;
        const d = x - mean;
        mean += d / n;
        m2 += d * (x - mean);
      },
      full() { return n === len; },
      mean() { return n === len ? mean : null; },
      // Population standard deviation (Pine ta.stdev, biased).
      stdev() { return n === len ? Math.sqrt(Math.max(0, m2) / len) : null; },
    };
  }

  // SMA over a ring buffer (running sum).
  function makeSma(len) {
    const buf = new Float64Array(len);
    let idx = 0;
    let filled = 0;
    let sum = 0;
    return {
      update(x) {
        if (filled === len) sum -= buf[idx];
        else filled++;
        buf[idx] = x;
        sum += x;
        idx = (idx + 1) % len;
        return filled === len ? sum / len : null;
      },
      value() { return filled === len ? sum / len : null; },
    };
  }

  // True range + Wilder ATR. Warm after atrLen + 1 bars (fail-closed).
  function makeAtr(len) {
    const rma = makeRma(len);
    let prevC = null;
    let bars = 0;
    let v = null;
    return {
      update(h, l, c) {
        bars++;
        const tr = prevC === null ? h - l
          : Math.max(h - l, Math.abs(h - prevC), Math.abs(l - prevC));
        prevC = c;
        const r = rma.update(tr);
        v = bars >= len + 1 ? r : null;
        return v;
      },
      value() { return v; },
    };
  }

  // Wilder RSI. Warm after len + 1 closes.
  function makeRsi(len) {
    const ag = makeRma(len);
    const al = makeRma(len);
    let prevC = null;
    let bars = 0;
    let v = null;
    return {
      update(c) {
        bars++;
        if (prevC !== null) {
          const d = c - prevC;
          const g = ag.update(Math.max(d, 0));
          const l = al.update(Math.max(-d, 0));
          if (g !== null && l !== null) {
            v = bars >= len + 1 ? (l === 0 ? 100 : 100 - 100 / (1 + g / l)) : null;
          }
        }
        prevC = c;
        return v;
      },
      value() { return v; },
    };
  }

  // Wilder ADX (Pine ta.dmi). Both RMA layers must converge: valid only from
  // bar 2 * len + 1 onward; before that value() is null (no entry allowed).
  function makeAdx(len) {
    const rTr = makeRma(len);
    const rP = makeRma(len);
    const rM = makeRma(len);
    const rDx = makeRma(len);
    let prev = null;
    let bars = 0;
    let adx = null;
    return {
      update(h, l, c) {
        bars++;
        if (prev !== null) {
          const up = h - prev.h;
          const dn = prev.l - l;
          const pdm = up > dn && up > 0 ? up : 0;
          const mdm = dn > up && dn > 0 ? dn : 0;
          const tr = Math.max(h - l, Math.abs(h - prev.c), Math.abs(l - prev.c));
          const t = rTr.update(tr);
          const p = rP.update(pdm);
          const m = rM.update(mdm);
          if (t !== null && p !== null && m !== null && t > 0) {
            const diP = (100 * p) / t;
            const diM = (100 * m) / t;
            const s = diP + diM;
            const dx = s > 0 ? (100 * Math.abs(diP - diM)) / s : 0;
            const a = rDx.update(dx);
            adx = bars >= 2 * len + 1 ? a : null;
          }
        }
        prev = { h, l, c };
        return adx;
      },
      value() { return adx; },
    };
  }

  // MACD line, signal and histogram (Pine ta.macd).
  function makeMacd(fast, slow, sig) {
    const ef = makeEma(fast);
    const es = makeEma(slow);
    const eg = makeEma(sig);
    let m = null;
    let s = null;
    return {
      update(c) {
        const a = ef.update(c);
        const b = es.update(c);
        if (a !== null && b !== null) {
          m = a - b;
          s = eg.update(m);
        }
        return { macd: m, signal: s, hist: m !== null && s !== null ? m - s : null };
      },
    };
  }

  // ---------------------------------------------------------------------------
  // Data contract (currentPrice / prices / optional highs, lows, opens, volumes)
  // ---------------------------------------------------------------------------

  // Builds a validated closed bar for index i. Returns null for corrupt input,
  // which the driver treats fail-closed (no new entries).
  // Without OHLC the bar collapses to close-to-close (h = l = c, o = previous close).
  function makeBar(d, i, mode) {
    const c = d.prices[i];
    if (!isNum(c)) return null;
    let h = c;
    let l = c;
    if (mode === 'ohlc') {
      h = d.highs[i];
      l = d.lows[i];
      if (!isNum(h) || !isNum(l) || h < l || c > h || c < l) return null;
    }
    let o = i > 0 ? d.prices[i - 1] : c;
    if (d.opens && isNum(d.opens[i])) {
      o = d.opens[i];
      if (o > h || o < l) return null;
    } else {
      o = Math.min(Math.max(o, l), h);
    }
    const v = d.volumes && isNum(d.volumes[i]) ? d.volumes[i] : null;
    // Open time in epoch ms (optional). Strategies needing time fail closed if null.
    const t = d.times && isNum(d.times[i]) ? d.times[i] : null;
    return { i, o, h, l, c, v, t };
  }

  // Integer tick rounding followed by toFixed cleanup (no 50.00000000000001).
  function quantize(price, tick, decimals) {
    if (!isNum(price) || !isNum(tick) || tick <= 0) return null;
    const ticks = Math.round(price / tick);
    return Number((ticks * tick).toFixed(decimals));
  }

  // Gap-aware stop fill. Stops fire on touch (conservative).
  function stopFill(side, stop, bar) {
    if (!isNum(stop)) return null;
    if (side === 'long') {
      if (bar.o <= stop) return bar.o;
      if (bar.l <= stop) return stop;
      return null;
    }
    if (bar.o >= stop) return bar.o;
    if (bar.h >= stop) return stop;
    return null;
  }

  // Conservative take-profit / limit fill: strictly beyond the level (no touch-only fills).
  function targetFill(side, target, bar) {
    if (!isNum(target)) return null;
    if (side === 'long') {
      if (bar.o > target) return bar.o;
      if (bar.h > target) return target;
      return null;
    }
    if (bar.o < target) return bar.o;
    if (bar.l < target) return target;
    return null;
  }

  // ---------------------------------------------------------------------------
  // Persistent per-strategy state, namespaced in globalThis.__sigma[strategyId]
  // ---------------------------------------------------------------------------

  function resetState(id, cfg, mode, makeInd) {
    const root = (globalThis.__sigma = globalThis.__sigma || {});
    root[id] = {
      side: null,              // 'long' | 'short' | null (flat)
      amount: 0,
      entryPrice: null,
      highestPrice: null,      // watermark for LONG trailing
      lowestPrice: null,       // watermark for SHORT trailing
      trailArmed: false,
      activeStopPrice: null,   // monotone trailing/ratchet stop
      barsInTrade: 0,
      cooldownLeft: 0,
      lastBarCount: -1,
      pending: null,           // entry queued for next bar's open
      halted: false,           // set on corrupt input: no new entries
      mode,
      ind: makeInd(cfg),
      prev: {},                // previous-bar values for Pine [1] semantics
    };
    return root[id];
  }

  // ---------------------------------------------------------------------------
  // Order API. Flat-only guard, pending-entry guard and cooldown guard.
  // Entries are queued and filled at the open of the next bar.
  // executeOrder(side, amount, price, meta) is called only on the last bar
  // (emit = true). Replay bars update state silently.
  // ---------------------------------------------------------------------------

  function emitOrder(ctx, side, amount, price, meta) {
    const p = quantize(price, ctx.cfg.tickSize, ctx.cfg.tickDecimals);
    if (p === null || !(amount > 0)) return;
    ctx.executeOrder(side, amount, p, meta);
  }

  function requestOpen(ctx, dir, amount, reason) {
    const st = ctx.st;
    if (st.side !== null || st.pending !== null || st.cooldownLeft > 0 || st.halted) return false;
    if (!(amount > 0)) return false;
    st.pending = { dir, amount, reason };
    if (ctx.emit) {
      emitOrder(ctx, dir === 'long' ? 'buy' : 'sell', amount, ctx.bar.c,
        { intent: 'entry', direction: dir, reason });
    }
    return true;
  }

  function requestClose(ctx, refPrice, reason) {
    const st = ctx.st;
    if (st.side === null) return false;
    if (ctx.emit) {
      emitOrder(ctx, st.side === 'long' ? 'sell' : 'buy', st.amount, refPrice,
        { intent: 'exit', direction: st.side, reason });
    }
    st.side = null;
    st.amount = 0;
    st.entryPrice = null;
    st.highestPrice = null;
    st.lowestPrice = null;
    st.trailArmed = false;
    st.activeStopPrice = null;
    st.barsInTrade = 0;
    st.cooldownLeft = ctx.cfg.cooldownBars;
    return true;
  }

  // Partial exit of `amount` base units at refPrice. Falls back to a full close
  // when the amount covers the whole remaining position.
  function requestPartialClose(ctx, amount, refPrice, reason) {
    const st = ctx.st;
    if (st.side === null || !(amount > 0)) return false;
    if (amount >= st.amount - 1e-12) return requestClose(ctx, refPrice, reason);
    if (ctx.emit) {
      emitOrder(ctx, st.side === 'long' ? 'sell' : 'buy', amount, refPrice,
        { intent: 'exit', direction: st.side, reason, partial: true });
    }
    st.amount -= amount;
    return true;
  }

  // Watermarks move only with bars that have already been fully evaluated.
  // Call after the stop check of the same bar, so the current bar's extremes
  // cannot trigger a stop they did not exist for.
  function updateWatermarks(st, bar) {
    if (st.side === 'long') st.highestPrice = Math.max(st.highestPrice, bar.h);
    else if (st.side === 'short') st.lowestPrice = Math.min(st.lowestPrice, bar.l);
  }

  // Monotone ratchet: a long stop only moves up, a short stop only down.
  function ratchetStop(st, candidate) {
    if (!isNum(candidate)) return;
    if (st.side === 'long') {
      st.activeStopPrice = st.activeStopPrice === null ? candidate : Math.max(st.activeStopPrice, candidate);
    } else if (st.side === 'short') {
      st.activeStopPrice = st.activeStopPrice === null ? candidate : Math.min(st.activeStopPrice, candidate);
    }
  }

  // Per-bar state transitions that happen before strategy logic:
  // cooldown countdown, queued-entry fill at this bar's open, bars-in-trade.
  function advance(ctx) {
    const st = ctx.st;
    if (st.cooldownLeft > 0) st.cooldownLeft--;
    if (st.pending !== null) {
      const p = st.pending;
      st.pending = null;
      if (st.side === null) {
        const entry = quantize(ctx.bar.o, ctx.cfg.tickSize, ctx.cfg.tickDecimals);
        if (entry !== null) {
          st.side = p.dir;
          st.amount = p.amount;
          st.entryPrice = entry;
          st.highestPrice = entry;
          st.lowestPrice = entry;
          st.trailArmed = false;
          st.activeStopPrice = null;
          st.barsInTrade = 0;
        }
      }
    } else if (st.side !== null) {
      st.barsInTrade++;
    }
  }

  // ---------------------------------------------------------------------------
  // Driver: replays unseen bars silently and runs onBar on each new bar.
  // Works both with persistent globalThis.__sigma and with a fresh context per
  // call (then the full history is replayed and only the last bar emits).
  // ---------------------------------------------------------------------------

  function drive(opts) {
    const { id, cfg, makeInd, onBar, executeOrder } = opts;
    const d = {
      prices: opts.prices,
      highs: opts.highs,
      lows: opts.lows,
      opens: opts.opens,
      volumes: opts.volumes,
      times: opts.times,
    };
    const n = Array.isArray(d.prices) ? d.prices.length : 0;
    if (n === 0) return;

    const mode = isArrOfLen(d.highs, n) && isArrOfLen(d.lows, n) ? 'ohlc' : 'close_fallback';
    const root = (globalThis.__sigma = globalThis.__sigma || {});
    let st = root[id];
    if (!st || st.lastBarCount > n - 1 || st.mode !== mode) {
      st = resetState(id, cfg, mode, makeInd);
    }

    for (let i = st.lastBarCount + 1; i < n; i++) {
      const bar = makeBar(d, i, mode);
      if (bar === null) {
        st.halted = true;     // fail-closed: corrupt bar blocks new entries
        st.lastBarCount = i;
        continue;
      }
      const ctx = {
        i, bar, st, cfg, mode,
        ind: st.ind,
        emit: i === n - 1,
        executeOrder,
      };
      advance(ctx);
      onBar(ctx);
      st.lastBarCount = i;
    }
  }

  return {
    COSTS, isNum, makeRma, makeEma, makeWindow, makeSma, makeAtr, makeRsi,
    makeAdx, makeMacd, quantize, stopFill, targetFill, requestOpen,
    requestClose, requestPartialClose, updateWatermarks, ratchetStop, drive,
  };
})();
