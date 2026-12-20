'use strict';
// Verifies runtime indicators against direct reference computations.
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const src = fs.readFileSync(path.join(__dirname, '..', 'src', 'runtime.js'), 'utf8');
const ctx = vm.createContext({ Math, Number, Float64Array, Array, Object, JSON });
vm.runInContext(src + '\nthis.RT = RT;', ctx);
const RT = ctx.RT;

let fails = 0;
const check = (name, ok, extra = '') => { console.log(`${ok ? 'PASS' : 'FAIL'} ${name} ${extra}`); if (!ok) fails++; };

// 1) Rolling population stdev (Welford add/remove) vs direct two-pass.
let seed = 7; const rnd = () => (seed = (seed * 1664525 + 1013904223) >>> 0) / 4294967296;
const xs = Array.from({ length: 500 }, () => 1e4 + (rnd() - 0.5) * 3);
const W = 20; const win = RT.makeWindow(W);
let maxErr = 0;
xs.forEach((x, i) => {
  win.update(x);
  if (i >= W - 1) {
    const sl = xs.slice(i - W + 1, i + 1);
    const m = sl.reduce((a, b) => a + b, 0) / W;
    const sd = Math.sqrt(sl.reduce((a, b) => a + (b - m) ** 2, 0) / W);
    maxErr = Math.max(maxErr, Math.abs(sd - win.stdev()));
  }
});
check('window stdev (population, Welford) matches direct', maxErr < 1e-9, `maxErr=${maxErr.toExponential(2)}`);

// 2) ADX fail-closed warmup: null before 2*len+1 bars, numeric after.
const len = 14; const adx = RT.makeAdx(len);
let firstValid = -1;
for (let i = 0; i < 200; i++) {
  const c = 100 + Math.sin(i / 5) * 5 + i * 0.01;
  const v = adx.update(c + 0.5, c - 0.5, c);
  if (v !== null && firstValid < 0) firstValid = i + 1; // bar count
}
check('ADX warm at bar >= 2*len+1', firstValid >= 2 * len + 1, `first valid at bar ${firstValid}, need >= ${2 * len + 1}`);

// 3) ATR warmup at len+1 bars.
const atr = RT.makeAtr(14); let atrFirst = -1;
for (let i = 0; i < 40; i++) { const v = atr.update(10 + i * 0.1 + 0.3, 10 + i * 0.1 - 0.3, 10 + i * 0.1); if (v !== null && atrFirst < 0) atrFirst = i + 1; }
check('ATR warm at bar >= len+1', atrFirst >= 15, `first valid at bar ${atrFirst}`);

// 4) Tick quantization is free of binary artifacts.
const q = RT.quantize(50.000000000001, 0.01, 2);
check('quantize returns clean 2-decimal number', q === 50, `got ${q}`);
const q2 = RT.quantize(0.1 + 0.2, 0.01, 2);
check('quantize 0.1+0.2 -> 0.3', q2 === 0.3, `got ${q2}`);

console.log(fails === 0 ? 'ALL PASS' : `${fails} FAILED`);
process.exitCode = fails ? 1 : 0;
