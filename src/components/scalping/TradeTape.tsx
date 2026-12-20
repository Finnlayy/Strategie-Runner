import { Activity, ArrowDownRight, ArrowUpRight } from "lucide-react";
import DataFreshnessBadge from "./DataFreshnessBadge";
import { TapeTrade, normalizeKrakenTrades } from "./types";

interface TradeTapeProps {
  pair: string;
  rawTrades: unknown;
  fetchedAt: number;
  staleMs: number;
  error: boolean;
}

function formatExchangeTime(unixSeconds: number): string {
  const ms = unixSeconds * 1000;
  const d = new Date(ms);
  if (Number.isNaN(d.getTime())) return "--:--:--";
  return d.toLocaleTimeString([], { hour12: false, hour: "2-digit", minute: "2-digit", second: "2-digit" });
}

/**
 * Trade tape sourced from Kraken's public Trades endpoint — real exchange prints
 * with exchange timestamps, clearly attributed to their source.
 */
export default function TradeTape({ pair, rawTrades, fetchedAt, staleMs, error }: TradeTapeProps) {
  const trades: TapeTrade[] = normalizeKrakenTrades(rawTrades);
  const visible = trades.slice(-16).reverse();

  return (
    <section className="bg-zinc-900 border border-zinc-800 rounded-lg flex flex-col min-h-0">
      <div className="flex items-center justify-between px-3.5 py-2.5 border-b border-zinc-800">
        <div className="flex items-center gap-2">
          <Activity className="w-4 h-4 text-emerald-400" />
          <h2 className="text-xs font-mono font-bold text-white uppercase tracking-wider">Trade Tape</h2>
        </div>
        <DataFreshnessBadge fetchedAt={fetchedAt} staleMs={staleMs} source="Kraken Trades" forceStale={error} />
      </div>

      <div className="grid grid-cols-3 gap-2 px-3.5 py-1.5 text-[9px] font-mono uppercase tracking-wider text-zinc-500 border-b border-zinc-800/70">
        <span>Zeit</span>
        <span className="text-right">Preis</span>
        <span className="text-right">Größe</span>
      </div>

      <div className="flex-1 overflow-y-auto px-2 py-1.5 space-y-px terminal-scroll min-h-32">
        {visible.length === 0 && (
          <div className="p-3 text-[11px] font-mono text-zinc-500 leading-relaxed">
            Keine Trades verfügbar.
            <span className="block text-zinc-600 mt-0.5">
              Der öffentliche Kraken-Trade-Feed liefert gerade keine Daten für {pair} (Netzwerk/Rate-Limit).
            </span>
          </div>
        )}
        {visible.map((t, idx) => {
          const isBuy = t.side === "b";
          return (
            <div
              key={`${t.time}-${idx}`}
              className="grid grid-cols-3 gap-2 px-1.5 py-[3px] text-[11px] font-mono rounded-sm hover:bg-zinc-800/40"
            >
              <span className="text-zinc-500 tabular-nums">{formatExchangeTime(t.time)}</span>
              <span
                className={`text-right tabular-nums font-semibold flex items-center justify-end gap-1 ${
                  isBuy ? "text-emerald-300" : "text-rose-300"
                }`}
              >
                {isBuy ? <ArrowUpRight className="w-3 h-3" /> : <ArrowDownRight className="w-3 h-3" />}
                {t.price.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 5 })}
              </span>
              <span className="text-right text-zinc-400 tabular-nums">{t.volume.toFixed(5)}</span>
            </div>
          );
        })}
      </div>

      <div className="border-t border-zinc-800 px-3.5 py-2 text-[9px] font-mono text-zinc-600">
        Echte Börsendrucks · GET /api/kraken/trades/{pair} · Kraken public Trades
      </div>
    </section>
  );
}
