'use strict';
// Runs a built dist script the way the platform runner does (vm context) and
// checks invariants. Usage: node test/run-dist.js <dist-file> [bars] [seed]

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const file = process.argv[2];
const bars = Number(process.argv[3] || 1500);
const seed = Number(process.argv[4] || 42);
if (!file) throw new Error('usage: node test/run-dist.js <dist-file> [bars] [seed]');

// Deterministic mean-reverting random walk with OHLC.
function makeData(n, s) {
  let x = s >>> 0;
  const rnd = () => {
    x = (x * 1664525 + 1013904223) >>> 0;
    return x / 4294967296;
  };
  const closes = [];
  const highs = [];
  const lows = [];
  const opens = [];
  const volumes = [];
  let p = 100;
  for (let i = 0; i < n; i++) {
    const drift = (100 - p) * 0.01;
    const shock = (rnd() - 0.5) * 2.2;
    const o = p;
    p = Math.max(1, p + drift + shock);
    const c = p;
    const h = Math.max(o, c) + rnd() * 0.6;
    const l = Math.min(o, c) - rnd() * 0.6;
    closes.push(Number(c.toFixed(2)));
    highs.push(Number(h.toFixed(2)));
    lows.push(Number(l.toFixed(2)));
    opens.push(Number(o.toFixed(2)));
    // Test-only volume (deterministic). Strategies themselves never synthesize volume.
    volumes.push(Math.round(800 + rnd() * 1600));
  }
  // 5-minute bars starting at a fixed UTC epoch (open times in ms).
  const times = Array.from({ length: n }, (_, i) => 1767225600000 + i * 300000);
  return { closes, highs, lows, opens, times, volumes };
}

function runCall(code, ctx) {
  const context = vm.createContext(ctx);
  new vm.Script(code).runInContext(context, { timeout: 5000 });
  return context;
}

const code = fs.readFileSync(path.resolve(file), 'utf8');
const data = makeData(bars, seed);

function baseCtx(k, orders, shared) {
  return {
    currentPrice: data.closes[k],
    prices: data.closes.slice(0, k + 1),
    highs: data.highs.slice(0, k + 1),
    lows: data.lows.slice(0, k + 1),
    opens: data.opens.slice(0, k + 1),
    times: data.times.slice(0, k + 1),
    volumes: data.volumes.slice(0, k + 1),
    executeOrder: (side, amount, price, meta) => {
      orders.push({ bar: k, side, amount, price, meta });
    },
    Math, Number, Date, Array, Object, JSON, Float64Array,
  };
}

// Mode A: fresh context per bar (exactly like the current runner).
const ordersA = [];
for (let k = 0; k < bars; k++) {
  runCall(code, baseCtx(k, ordersA));
}

// Mode B: one persistent context, __sigma survives across bars.
const ordersB = [];
const persistent = vm.createContext({ Math, Number, Date, Array, Object, JSON, Float64Array });
const script = new vm.Script(code);
for (let k = 0; k < bars; k++) {
  const c = baseCtx(k, ordersB);
  Object.assign(persistent, c);
  script.runInContext(persistent, { timeout: 5000 });
}

const same = JSON.stringify(ordersA) === JSON.stringify(ordersB);
console.log(`mode A (fresh ctx) orders: ${ordersA.length}`);
console.log(`mode B (persistent) orders: ${ordersB.length}`);
console.log(`identical across modes: ${same}`);

// Invariants on the emitted order stream.
let pos = null; // 'long' | 'short' | null, per the emitted stream
let violations = [];
const decimalsOk = (p) => Math.abs(p * 100 - Math.round(p * 100)) < 1e-9;
for (const o of ordersA) {
  if (!decimalsOk(o.price)) violations.push(`bar ${o.bar}: price ${o.price} not 2-decimal clean`);
  if (o.meta.intent === 'entry') {
    if (pos !== null) violations.push(`bar ${o.bar}: entry while position ${pos}`);
    pos = o.meta.direction;
  } else if (o.meta.intent === 'exit') {
    if (pos === null) violations.push(`bar ${o.bar}: exit while flat`);
    // Partial exits (TP1-TP4) keep the position open; only full exits flatten it.
    if (!o.meta.partial) pos = null;
  }
}
const entries = ordersA.filter((o) => o.meta.intent === 'entry').length;
const exits = ordersA.filter((o) => o.meta.intent === 'exit').length;
console.log(`entries: ${entries}, exits: ${exits}, open at end: ${pos !== null}`);
console.log(`violations: ${violations.length}`);
for (const v of violations.slice(0, 10)) console.log('  - ' + v);
if (!same || violations.length > 0) {
  process.exitCode = 1;
}
