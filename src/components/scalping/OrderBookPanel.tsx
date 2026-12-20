import { useMemo } from "react";
import { Layers, TrendingDown, TrendingUp } from "lucide-react";
import DataFreshnessBadge from "./DataFreshnessBadge";
import { JevMarketState, MarketTicker } from "./types";

interface OrderBookPanelProps {
  pair: string;
  ticker?: MarketTicker;
  jevState?: JevMarketState;
  fetchedAt: number;
  staleMs: number;
  error: boolean;
}

const LEVELS = 6;

/**
 * Depth ladder — intentionally heuristic (UI plan §2 "Rot": kein Echtzeit-Orderbuch).
 * The panel is sourced from the Jev MarketState (local heuristic) and labelled as
 * simulated on every row; it never pretends to be exchange orderflow.
 */
export default function OrderBookPanel({ pair, ticker, jevState, fetchedAt, staleMs, error }: OrderBookPanelProps) {
  const mid = ticker?.price;

  const ladder = useMemo(() => {
    if (!jevState || typeof mid !== "number" || mid <= 0) return null;
    const spread = Math.max(jevState.bid_ask_spread, mid * 0.00002);
    const step = spread / 2;
    const imbalance = Math.max(-1, Math.min(1, jevState.order_book_imbalance));
    const rows: Array<{ side: "bid" | "ask"; price: number; size: number; depth: number }> = [];
    let bidCum = 0;
    let askCum = 0;
    for (let i = 0; i < LEVELS; i++) {
      // Synthetic sizes biased by the reported imbalance — clearly labelled as simulated.
      const base = (0.55 + (LEVELS - i) / LEVELS) * (1 + Math.abs(imbalance) * 0.6);
      const bidSize = base * (1 + Math.max(0, imbalance) * 0.8);
      const askSize = base * (1 + Math.max(0, -imbalance) * 0.8);
      bidCum += bidSize;
      askCum += askSize;
      rows.push({ side: "bid", price: mid - step * (i + 1) + step / 2, size: bidSize, depth: bidCum });
      rows.push({ side: "ask", price: mid + step * (i + 1) - step / 2, size: askSize, depth: askCum });
    }
    return { spread, rows, bidCum, askCum };
  }, [jevState, mid]);

  const maxDepth = ladder ? Math.max(ladder.bidCum, ladder.askCum) : 1;

  return (
    <section className="bg-zinc-900 border border-zinc-800 rounded-lg flex flex-col min-h-0">
      <div className="flex items-center justify-between px-3.5 py-2.5 border-b border-zinc-800">
        <div className="flex items-center gap-2">
          <Layers className="w-4 h-4 text-violet-400" />
          <h2 className="text-xs font-mono font-bold text-white uppercase tracking-wider">Depth (simuliert)</h2>
        </div>
        <span
          className="px-1.5 py-0.5 rounded border border-amber-800/80 bg-amber-950/70 text-amber-300 text-[9px] font-mono font-bold uppercase"
          title="Kein Echtzeit-Orderbuch — heuristische Schätzung aus dem Jev MarketState."
        >
          Heuristisch
        </span>
      </div>

      <div className="px-3.5 pt-2.5 flex items-center justify-between gap-2 flex-wrap">
        <DataFreshnessBadge fetchedAt={fetchedAt} staleMs={staleMs} source="Jev MarketState" forceStale={error} />
        {ladder && (
          <span className="text-[10px] font-mono text-zinc-400">
            Spread ≈{" "}
            <span className="text-sky-300 font-bold">
              {ladder.spread.toLocaleString(undefined, { maximumFractionDigits: 4 })}
            </span>{" "}
            ({((ladder.spread / mid) * 10000).toFixed(1)} bps)
          </span>
        )}
      </div>

      {!ladder && (
        <div className="p-4 text-[11px] font-mono text-zinc-500 leading-relaxed">
          Keine Depth-Quelle verfügbar — es gibt in diesem Repo keinen bestätigten Orderbuch-/Depth-Feed.
          <span className="block mt-1 text-zinc-600">Solange wird hier keine Orderflow-Visualisierung vorgetäuscht.</span>
        </div>
      )}

      {ladder && (
        <>
          {/* Column header */}
          <div className="grid grid-cols-3 gap-2 px-3.5 py-1.5 text-[9px] font-mono uppercase tracking-wider text-zinc-500 border-b border-zinc-800/70 mt-2">
            <span>Preis</span>
            <span className="text-right">Größe*</span>
            <span className="text-right">Kum.</span>
          </div>

          <div className="flex-1 overflow-y-auto px-2 py-1.5 space-y-0.5 terminal-scroll">
            {[...ladder.rows]
              .sort((a, b) => b.price - a.price)
              .map((row, idx) => {
                const widthPct = Math.min(100, (row.depth / maxDepth) * 100);
                const isAsk = row.side === "ask";
                return (
                  <div key={idx} className="relative grid grid-cols-3 gap-2 px-1.5 py-[3px] text-[11px] font-mono rounded-sm overflow-hidden">
                    <div
                      className={`absolute inset-y-0 ${isAsk ? "right-0 bg-rose-950/50" : "left-0 bg-emerald-950/50"}`}
                      style={{ width: `${widthPct}%` }}
                    />
                    <span className={`relative ${isAsk ? "text-rose-300" : "text-emerald-300"} tabular-nums`}>
                      {row.price.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 4 })}
                    </span>
                    <span className="relative text-right text-zinc-300 tabular-nums">{row.size.toFixed(4)}</span>
                    <span className="relative text-right text-zinc-500 tabular-nums">{row.depth.toFixed(3)}</span>
                  </div>
                );
              })}
          </div>

          {/* Imbalance / micro trend summary */}
          <div className="border-t border-zinc-800 px-3.5 py-2.5 space-y-1.5">
            <div className="flex items-center justify-between text-[10px] font-mono">
              <span className="text-zinc-500 uppercase tracking-wider">Orderbuch-Ungleichgewicht</span>
              <span
                className={`font-bold flex items-center gap-1 ${
                  jevState.order_book_imbalance > 0.1
                    ? "text-emerald-400"
                    : jevState.order_book_imbalance < -0.1
                      ? "text-rose-400"
                      : "text-zinc-300"
                }`}
              >
                {jevState.order_book_imbalance > 0.1 ? (
                  <TrendingUp className="w-3 h-3" />
                ) : jevState.order_book_imbalance < -0.1 ? (
                  <TrendingDown className="w-3 h-3" />
                ) : null}
                {jevState.order_book_imbalance > 0 ? "+" : ""}
                {jevState.order_book_imbalance.toFixed(2)}
              </span>
            </div>
            <div className="flex items-center justify-between text-[10px] font-mono">
              <span className="text-zinc-500 uppercase tracking-wider">Micro-Trend</span>
              <span className="text-zinc-200 font-semibold uppercase">{jevState.micro_price_trend}</span>
            </div>
            <div className="text-[9px] font-mono text-zinc-600 leading-snug">
              * Größen sind simuliert (heuristisch, aus Jev MarketState abgeleitet) — kein Echtzeit-Orderbuch.
              Quelle: GET /api/jev/live-state/{pair}
            </div>
          </div>
        </>
      )}
    </section>
  );
}
