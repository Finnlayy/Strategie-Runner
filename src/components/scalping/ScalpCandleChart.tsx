import { useMemo, useState } from "react";
import {
  Bar,
  CartesianGrid,
  Cell,
  ComposedChart,
  Line,
  ReferenceLine,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis
} from "recharts";
import { BarChart3, Loader2, RefreshCw } from "lucide-react";
import DataFreshnessBadge from "./DataFreshnessBadge";
import { ScalpCandle } from "./types";

interface ScalpCandleChartProps {
  pair: string;
  candles: ScalpCandle[];
  intervalMin: number;
  onIntervalChange: (min: number) => void;
  isLoading: boolean;
  fetchedAt: number;
  staleMs: number;
  error: boolean;
  onRefresh: () => void;
  lastPrice?: number;
}

/** Kraken OHLC supports 1m and up — 1s/5s candles are not available from this source. */
const INTERVALS = [
  { min: 1, label: "1m" },
  { min: 5, label: "5m" },
  { min: 15, label: "15m" },
  { min: 60, label: "1h" }
];

interface ChartRow extends ScalpCandle {
  range: [number, number];
  body: [number, number];
  up: boolean;
  vwap: number | null;
  ema9: number | null;
}

function buildRows(candles: ScalpCandle[]): ChartRow[] {
  let cumPV = 0;
  let cumV = 0;
  let ema: number | null = null;
  const k = 2 / (9 + 1);

  return candles.map((c) => {
    const typical = (c.high + c.low + c.close) / 3;
    cumPV += typical * c.volume;
    cumV += c.volume;
    const vwap = cumV > 0 ? cumPV / cumV : null;
    ema = ema === null ? c.close : c.close * k + ema * (1 - k);

    const bodyLow = Math.min(c.open, c.close);
    const bodyHigh = Math.max(c.open, c.close);
    return {
      ...c,
      range: [c.low, c.high],
      body: [bodyLow, bodyHigh],
      up: c.close >= c.open,
      vwap,
      ema9: ema
    };
  });
}

const fmtPrice = (v: number) => `$${Number(v).toLocaleString(undefined, { maximumFractionDigits: 2 })}`;

export default function ScalpCandleChart({
  pair,
  candles,
  intervalMin,
  onIntervalChange,
  isLoading,
  fetchedAt,
  staleMs,
  error,
  onRefresh,
  lastPrice
}: ScalpCandleChartProps) {
  const [showVwap, setShowVwap] = useState(true);
  const [showEma, setShowEma] = useState(true);
  const [showVolume, setShowVolume] = useState(true);

  const rows = useMemo(() => buildRows(candles), [candles]);

  const { priceMin, priceMax, volMax } = useMemo(() => {
    if (rows.length === 0) return { priceMin: 0, priceMax: 1, volMax: 1 };
    let lo = Math.min(...rows.map((r) => r.low));
    let hi = Math.max(...rows.map((r) => r.high));
    const pad = (hi - lo) * 0.06 || hi * 0.001;
    lo -= pad;
    hi += pad;
    if (typeof lastPrice === "number" && lastPrice > 0) {
      lo = Math.min(lo, lastPrice - pad);
      hi = Math.max(hi, lastPrice + pad);
    }
    return { priceMin: lo, priceMax: hi, volMax: Math.max(...rows.map((r) => r.volume), 1) };
  }, [rows, lastPrice]);

  return (
    <section className="bg-zinc-900 border border-zinc-800 rounded-lg flex flex-col h-full min-h-0">
      {/* Toolbar */}
      <div className="flex items-center justify-between gap-3 px-4 py-2.5 border-b border-zinc-800 flex-wrap">
        <div className="flex items-center gap-2">
          <BarChart3 className="w-4 h-4 text-sky-400" />
          <h2 className="text-xs font-mono font-bold text-white uppercase tracking-wider">
            {pair} · OHLC
          </h2>
          <DataFreshnessBadge fetchedAt={fetchedAt} staleMs={staleMs} source="Kraken OHLC" forceStale={error} />
        </div>

        <div className="flex items-center gap-1.5 flex-wrap">
          {INTERVALS.map((iv) => (
            <button
              key={iv.min}
              onClick={() => onIntervalChange(iv.min)}
              className={`px-2 py-1 rounded text-[10px] font-mono font-bold border transition-colors ${
                intervalMin === iv.min
                  ? "bg-sky-950/80 text-sky-300 border-sky-700"
                  : "bg-zinc-950 text-zinc-400 border-zinc-800 hover:text-zinc-200"
              }`}
            >
              {iv.label}
            </button>
          ))}
          <span
            className="px-1.5 py-1 rounded text-[9px] font-mono text-zinc-500 border border-dashed border-zinc-700"
            title="Kraken OHLC liefert ab 1 Minute — 1s/5s-Candles stehen nicht zur Verfügung."
          >
            1s/5s n/v
          </span>
          <div className="w-px h-4 bg-zinc-800 mx-1" />
          <button
            onClick={() => setShowVwap((v) => !v)}
            className={`px-2 py-1 rounded text-[10px] font-mono font-bold border ${showVwap ? "bg-amber-950/70 text-amber-300 border-amber-800" : "bg-zinc-950 text-zinc-500 border-zinc-800"}`}
          >
            VWAP
          </button>
          <button
            onClick={() => setShowEma((v) => !v)}
            className={`px-2 py-1 rounded text-[10px] font-mono font-bold border ${showEma ? "bg-indigo-950/70 text-indigo-300 border-indigo-800" : "bg-zinc-950 text-zinc-500 border-zinc-800"}`}
          >
            EMA9
          </button>
          <button
            onClick={() => setShowVolume((v) => !v)}
            className={`px-2 py-1 rounded text-[10px] font-mono font-bold border ${showVolume ? "bg-zinc-800 text-zinc-300 border-zinc-700" : "bg-zinc-950 text-zinc-500 border-zinc-800"}`}
          >
            Volumen
          </button>
          <button
            onClick={onRefresh}
            className="p-1 rounded border border-zinc-800 text-zinc-400 hover:text-white transition-colors"
            title="OHLC neu laden (nur bei Pair-/Intervallwechsel automatisch)"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${isLoading ? "animate-spin" : ""}`} />
          </button>
        </div>
      </div>

      {/* Chart body */}
      <div className="relative flex-1 min-h-[300px] p-2">
        {isLoading && rows.length === 0 && (
          <div className="absolute inset-0 flex items-center justify-center text-zinc-500 text-xs font-mono gap-2 z-10">
            <Loader2 className="w-4 h-4 animate-spin" /> Lade OHLC…
          </div>
        )}
        {!isLoading && rows.length === 0 && (
          <div className="absolute inset-0 flex flex-col items-center justify-center text-zinc-500 text-xs font-mono gap-2 z-10">
            <span>Keine OHLC-Daten für {pair} verfügbar.</span>
            <button onClick={onRefresh} className="text-sky-400 underline underline-offset-2">
              Erneut versuchen
            </button>
          </div>
        )}
        {rows.length > 0 && (
          <ResponsiveContainer width="100%" height="100%">
            <ComposedChart data={rows} margin={{ top: 12, right: 12, left: 0, bottom: 0 }}>
              <CartesianGrid stroke="#27272a" strokeDasharray="2 2" vertical={false} opacity={0.5} />
              <XAxis
                dataKey="candleKey"
                stroke="#52525b"
                fontSize={9}
                tickLine={false}
                minTickGap={48}
                tickFormatter={(val) => (typeof val === "string" ? val.split("#")[0] : val)}
              />
              <YAxis
                yAxisId="price"
                orientation="right"
                stroke="#52525b"
                fontSize={9}
                tickLine={false}
                width={70}
                domain={[priceMin, priceMax]}
                tickFormatter={(val) => fmtPrice(Number(val))}
              />
              {showVolume && (
                <YAxis
                  yAxisId="vol"
                  orientation="left"
                  domain={[0, volMax * 4]}
                  hide
                />
              )}

              <Tooltip
                contentStyle={{
                  backgroundColor: "#18181b",
                  borderColor: "#27272a",
                  borderRadius: "6px",
                  boxShadow: "0 4px 12px rgba(0,0,0,0.5)"
                }}
                labelStyle={{ color: "#a1a1aa", fontFamily: "monospace", fontSize: "11px", fontWeight: "bold" }}
                content={({ active, payload, label }) => {
                  if (!active || !payload || payload.length === 0) return null;
                  const row = payload[0].payload as ChartRow;
                  if (!row) return null;
                  const displayLabel = typeof label === "string" ? label.split("#")[0] : String(label ?? "");
                  return (
                    <div className="bg-zinc-900 border border-zinc-700/80 rounded p-2.5 text-xs font-mono shadow-xl space-y-1 min-w-44">
                      <div className="flex justify-between items-center text-zinc-400 text-[10px] border-b border-zinc-800 pb-1">
                        <span>{displayLabel}</span>
                        <span className="text-zinc-500 font-bold">{pair}</span>
                      </div>
                      {[
                        ["Open", fmtPrice(row.open)],
                        ["High", fmtPrice(row.high)],
                        ["Low", fmtPrice(row.low)],
                        ["Close", fmtPrice(row.close)],
                        ["Volumen", row.volume.toLocaleString(undefined, { maximumFractionDigits: 4 })],
                        ...(row.vwap !== null ? [["VWAP", fmtPrice(row.vwap)]] : []),
                        ...(row.ema9 !== null ? [["EMA9", fmtPrice(row.ema9)]] : [])
                      ].map(([k, v]) => (
                        <div key={k as string} className="flex justify-between gap-4 text-[11px]">
                          <span className="text-zinc-500">{k}</span>
                          <span className={`font-semibold tabular-nums ${k === "Close" ? (row.up ? "text-emerald-400" : "text-rose-400") : "text-zinc-200"}`}>
                            {v}
                          </span>
                        </div>
                      ))}
                    </div>
                  );
                }}
              />

              {/* Volume (bottom quarter) */}
              {showVolume && (
                <Bar yAxisId="vol" dataKey="volume" fill="#3f3f46" opacity={0.45} isAnimationActive={false} />
              )}

              {/* Candle wicks: full [low, high] range drawn as a thin center line */}
              <Bar
                yAxisId="price"
                dataKey="range"
                shape={(props: any) => {
                  const { x, width, y, height } = props;
                  if (typeof x !== "number" || typeof y !== "number") return null;
                  const w = Math.max(1, Math.min(width ?? 2, 3));
                  return (
                    <rect
                      x={x + (width ?? 2) / 2 - w / 2}
                      y={y}
                      width={w}
                      height={Math.max(height ?? 1, 1)}
                      fill="#71717a"
                    />
                  );
                }}
                isAnimationActive={false}
              />

              {/* Candle bodies with per-candle direction colors */}
              <Bar yAxisId="price" dataKey="body" isAnimationActive={false} barSize={7}>
                {rows.map((r, i) => (
                  <Cell key={i} fill={r.up ? "#10b981" : "#f43f5e"} stroke={r.up ? "#059669" : "#e11d48"} strokeWidth={0.5} />
                ))}
              </Bar>

              {showVwap && (
                <Line
                  yAxisId="price"
                  type="monotone"
                  dataKey="vwap"
                  stroke="#f59e0b"
                  strokeWidth={1.4}
                  dot={false}
                  isAnimationActive={false}
                  strokeDasharray="4 3"
                  connectNulls
                />
              )}
              {showEma && (
                <Line
                  yAxisId="price"
                  type="monotone"
                  dataKey="ema9"
                  stroke="#818cf8"
                  strokeWidth={1.4}
                  dot={false}
                  isAnimationActive={false}
                  connectNulls
                />
              )}

              {typeof lastPrice === "number" && lastPrice > 0 && (
                <ReferenceLine
                  yAxisId="price"
                  y={lastPrice}
                  stroke="#38bdf8"
                  strokeDasharray="3 3"
                  strokeWidth={1.2}
                  label={{
                    value: `Mark ${fmtPrice(lastPrice)}`,
                    position: "insideTopRight",
                    fill: "#38bdf8",
                    fontSize: 9,
                    fontFamily: "monospace"
                  }}
                />
              )}
            </ComposedChart>
          </ResponsiveContainer>
        )}
      </div>
    </section>
  );
}
