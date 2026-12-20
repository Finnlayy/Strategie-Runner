import { useMemo } from "react";
import { Activity, AlertTriangle, ArrowDownRight, ArrowUpRight, Clock, Coins, Info } from "lucide-react";
import DataFreshnessBadge from "./DataFreshnessBadge";
import { KrakenSymbolInfo, MarketTicker } from "./types";

interface DerivativesMarketHeaderProps {
  pair: string;
  pairs: MarketTicker[];
  onSelectPair: (pair: string) => void;
  ticker?: MarketTicker;
  symbolInfo?: KrakenSymbolInfo;
  fetchedAt: number;
  staleMs: number;
  error: boolean;
  mode: "paper" | "live";
}

const fmtPrice = (v: number | null | undefined) =>
  typeof v === "number" && Number.isFinite(v)
    ? v.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })
    : "n/a";

/**
 * Instrumentkopf (UI plan §4): contract, quote, tick/lot step, mark/last price,
 * 24h change, funding (only when a real source exists) and data provenance.
 */
export default function DerivativesMarketHeader({
  pair,
  pairs,
  onSelectPair,
  ticker,
  symbolInfo,
  fetchedAt,
  staleMs,
  error,
  mode
}: DerivativesMarketHeaderProps) {
  const sortedPairs = useMemo(
    () => [...pairs].sort((a, b) => a.pair.localeCompare(b.pair)),
    [pairs]
  );

  const change = ticker?.change24h ?? 0;
  const isUp = change >= 0;

  return (
    <section className="bg-zinc-900 border border-zinc-800 rounded-lg p-4 flex flex-wrap items-start gap-x-8 gap-y-4">
      {/* Instrument selector + contract metadata */}
      <div className="min-w-56">
        <label htmlFor="scalp-pair-select" className="block text-[9px] font-mono text-zinc-500 uppercase tracking-widest mb-1.5">
          Instrument
        </label>
        <select
          id="scalp-pair-select"
          value={pair}
          onChange={(e) => onSelectPair(e.target.value)}
          className="w-full bg-zinc-950 border border-zinc-700 rounded-md px-3 py-2 text-sm font-mono font-bold text-white focus:outline-none focus:ring-2 focus:ring-sky-500/60"
        >
          {sortedPairs.length === 0 && <option value={pair}>{pair}</option>}
          {sortedPairs.map((t) => (
            <option key={t.pair} value={t.pair}>
              {t.pair}
            </option>
          ))}
        </select>
        <div className="flex flex-wrap gap-1.5 mt-2">
          <span className="px-1.5 py-0.5 rounded bg-zinc-800 border border-zinc-700 text-[9px] font-mono text-zinc-300 uppercase tracking-wider">
            {symbolInfo?.pairDecimals !== undefined ? `Tick ${Math.pow(10, -symbolInfo.pairDecimals)}` : "Tick n/a"}
          </span>
          <span className="px-1.5 py-0.5 rounded bg-zinc-800 border border-zinc-700 text-[9px] font-mono text-zinc-300">
            Min {symbolInfo?.ordermin ? `${symbolInfo.ordermin} ${symbolInfo.base}` : "n/a"}
          </span>
          <span
            className="px-1.5 py-0.5 rounded bg-amber-950/70 border border-amber-800/70 text-[9px] font-mono text-amber-300 uppercase"
            title="Das Symbolverzeichnis ist ein Spot-Katalog, kein Perpetual-Kontraktkatalog."
          >
            Spot-Quelle
          </span>
        </div>
      </div>

      {/* Last price + 24h change */}
      <div>
        <div className="flex items-center gap-2 mb-1">
          <span className="text-[9px] font-mono text-zinc-500 uppercase tracking-widest">Mark / Last</span>
          <DataFreshnessBadge fetchedAt={fetchedAt} staleMs={staleMs} source="Kraken Ticker" forceStale={error} />
        </div>
        <div className="flex items-end gap-3">
          <span className="text-3xl font-mono font-bold text-white tabular-nums">${fmtPrice(ticker?.price)}</span>
          <span
            className={`flex items-center gap-1 text-sm font-mono font-bold pb-0.5 ${isUp ? "text-emerald-400" : "text-rose-400"}`}
          >
            {isUp ? <ArrowUpRight className="w-4 h-4" /> : <ArrowDownRight className="w-4 h-4" />}
            {isUp ? "+" : ""}
            {change.toFixed(2)}%
          </span>
        </div>
        <div className="text-[10px] font-mono text-zinc-500 mt-1">
          {ticker ? (
            <>24h H ${fmtPrice(ticker.high)} · L ${fmtPrice(ticker.low)}</>
          ) : (
            "Kein Ticker verfügbar"
          )}
        </div>
      </div>

      {/* Volume */}
      <div>
        <div className="flex items-center gap-1.5 text-[9px] font-mono text-zinc-500 uppercase tracking-widest mb-1">
          <Activity className="w-3 h-3" /> 24h Volumen
        </div>
        <div className="text-sm font-mono font-semibold text-zinc-200 tabular-nums">
          {ticker ? ticker.volume.toLocaleString(undefined, { maximumFractionDigits: 2 }) : "n/a"}
        </div>
      </div>

      {/* Funding — honestly unavailable (rot: kein Funding-Feed) */}
      <div>
        <div className="flex items-center gap-1.5 text-[9px] font-mono text-zinc-500 uppercase tracking-widest mb-1">
          <Coins className="w-3 h-3" /> Funding / nächste Zahlung
        </div>
        <div className="text-sm font-mono font-semibold text-zinc-500 flex items-center gap-1.5">
          <AlertTriangle className="w-3.5 h-3.5 text-amber-500" />
          nicht verfügbar
        </div>
        <div className="text-[9px] font-mono text-zinc-600">Kein bestätigter Funding-Feed</div>
      </div>

      {/* Derivatives capability note */}
      <div className="flex-1 min-w-52 max-w-80">
        <div className="flex items-center gap-1.5 text-[9px] font-mono text-zinc-500 uppercase tracking-widest mb-1">
          <Info className="w-3 h-3" /> Datenherkunft
        </div>
        <div className="text-[10px] font-mono text-zinc-400 leading-relaxed border border-zinc-800 rounded p-2 bg-zinc-950/70">
          {mode === "live" ? (
            <span className="text-rose-300">
              LIVE-Modus: Positionen ausschließlich aus <span className="font-bold">kraken:OpenPositions</span> — leere
              Listen sind echte Antworten, keine Demo-Daten.
            </span>
          ) : (
            <span>
              PAPER-Modus: Positionen sind <span className="text-amber-300 font-bold">Demo-Fixtures</span>, Marktdaten
              kommen vom öffentlichen Kraken-Ticker.
            </span>
          )}
          <div className="flex items-center gap-1.5 mt-1.5 text-zinc-500">
            <Clock className="w-3 h-3" />
            <DataFreshnessBadge fetchedAt={fetchedAt} staleMs={staleMs} forceStale={error} />
          </div>
        </div>
      </div>
    </section>
  );
}
