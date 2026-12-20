import { AlertTriangle, Briefcase, RefreshCw } from "lucide-react";
import DataFreshnessBadge from "./DataFreshnessBadge";
import { KrakenProPosition, MarketTicker } from "../../types";

export interface ProLedgerEnvelope {
  mode?: "paper" | "live";
  source?: string;
  receivedAt?: string;
  isStale?: boolean;
  isSynthetic?: boolean;
  dataQuality?: "live" | "demo" | "unavailable" | "error";
  error?: string;
  totalCollateralUSD: number;
  freeMarginUSD: number;
  usedMarginUSD: number;
  marginLevelPercent: number;
  totalUnrealizedPnL: number;
  unrealizedPnLPercent: number;
  effectiveLeverage: number;
  positions: KrakenProPosition[];
}

interface OpenPositionsPanelProps {
  ledger?: ProLedgerEnvelope | null;
  tickers: Record<string, MarketTicker>;
  fetchedAt: number;
  staleMs: number;
  error: boolean;
  onRefresh: () => void;
}

const fmtUsd = (v: number | null | undefined) =>
  typeof v === "number" && Number.isFinite(v)
    ? `$${v.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
    : "n/a";

const qualityBadge: Record<string, { label: string; cls: string }> = {
  live: { label: "Live · Kraken", cls: "bg-emerald-950/70 text-emerald-300 border-emerald-800" },
  demo: { label: "Demo-Fixture (Paper)", cls: "bg-amber-950/70 text-amber-300 border-amber-800" },
  unavailable: { label: "Keine Daten", cls: "bg-zinc-800 text-zinc-400 border-zinc-700" },
  error: { label: "Datenfehler", cls: "bg-rose-950/70 text-rose-300 border-rose-800" }
};

/** Quantitative liquidation distance — never a bare "Safe" label. */
function liqDistance(pos: KrakenProPosition, markFallback?: number): { pct: number | null; tone: string } {
  const liq = pos.liquidationPrice;
  const mark = pos.markPrice ?? markFallback;
  if (typeof liq !== "number" || typeof mark !== "number" || mark <= 0) {
    return { pct: null, tone: "text-zinc-500" };
  }
  const pct = (Math.abs(mark - liq) / mark) * 100;
  const tone = pct < 2 ? "text-rose-400 font-bold" : pct < 5 ? "text-amber-400 font-semibold" : "text-emerald-400";
  return { pct, tone };
}

/**
 * Open positions with provenance (UI plan Phase 1.4 / Phase 2.3):
 * live data is never mixed with demo fixtures, unknown values render as "n/a"
 * and liquidation proximity is shown quantitatively.
 */
export default function OpenPositionsPanel({
  ledger,
  tickers,
  fetchedAt,
  staleMs,
  error,
  onRefresh
}: OpenPositionsPanelProps) {
  const quality = ledger?.dataQuality ?? "unavailable";
  const badge = qualityBadge[quality] ?? qualityBadge.unavailable;
  const positions = ledger?.positions ?? [];

  return (
    <section className="bg-zinc-900 border border-zinc-800 rounded-lg flex flex-col min-h-0">
      {/* Header */}
      <div className="flex items-center justify-between gap-3 px-4 py-2.5 border-b border-zinc-800 flex-wrap">
        <div className="flex items-center gap-2">
          <Briefcase className="w-4 h-4 text-sky-400" />
          <h2 className="text-xs font-mono font-bold text-white uppercase tracking-wider">Offene Positionen</h2>
          <span className={`px-1.5 py-0.5 rounded border text-[9px] font-mono font-bold uppercase ${badge.cls}`}>
            {badge.label}
          </span>
        </div>
        <div className="flex items-center gap-2">
          <DataFreshnessBadge
            fetchedAt={fetchedAt}
            staleMs={staleMs}
            source={ledger?.source}
            forceStale={error || ledger?.isStale === true}
          />
          <button
            onClick={onRefresh}
            className="p-1 rounded border border-zinc-800 text-zinc-400 hover:text-white transition-colors"
            title="Positionen neu laden"
          >
            <RefreshCw className="w-3.5 h-3.5" />
          </button>
        </div>
      </div>

      {/* Meta strip: source + honest error surface */}
      <div className="px-4 py-2 border-b border-zinc-800/70 bg-zinc-950/60 flex items-start gap-2 text-[10px] font-mono text-zinc-500">
        <AlertTriangle className={`w-3.5 h-3.5 mt-px shrink-0 ${quality === "error" || quality === "unavailable" ? "text-rose-500" : "text-zinc-600"}`} />
        <span>
          Quelle: <span className="text-zinc-400 font-bold">{ledger?.source ?? "unbekannt"}</span>
          {ledger?.receivedAt ? <> · Stand {new Date(ledger.receivedAt).toLocaleTimeString([], { hour12: false })}</> : null}
          {quality === "demo" && (
            <span className="text-amber-400"> · Demo-Daten, KEINE echten Börsenpositionen</span>
          )}
          {ledger?.error && <span className="text-rose-400"> · {ledger.error}</span>}
          {quality === "live" && positions.length === 0 && (
            <span className="text-emerald-400"> · Echte Antwort: keine offenen Positionen</span>
          )}
        </span>
      </div>

      {/* Totals */}
      <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 px-4 py-2.5 border-b border-zinc-800/70">
        {[
          ["Kollateral", fmtUsd(ledger?.totalCollateralUSD)],
          ["Freie Margin", fmtUsd(ledger?.freeMarginUSD)],
          ["Margin-Level", ledger ? `${ledger.marginLevelPercent}%` : "n/a"],
          ["uP&L gesamt", ledger ? fmtUsd(ledger.totalUnrealizedPnL) : "n/a"]
        ].map(([label, value]) => (
          <div key={label}>
            <div className="text-[9px] font-mono uppercase tracking-widest text-zinc-500">{label}</div>
            <div className="text-sm font-mono font-bold text-zinc-200 tabular-nums">{value}</div>
          </div>
        ))}
      </div>

      {/* Table */}
      <div className="flex-1 overflow-x-auto overflow-y-auto terminal-scroll">
        <table className="w-full text-left text-xs min-w-[860px]">
          <thead>
            <tr className="bg-zinc-950/80 border-b border-zinc-800 text-[9px] font-mono text-zinc-500 uppercase tracking-wider">
              <th className="py-2 px-4">Instrument</th>
              <th className="py-2 px-4">Seite / Hebel</th>
              <th className="py-2 px-4 text-right">Größe / Notional</th>
              <th className="py-2 px-4 text-right">Entry</th>
              <th className="py-2 px-4 text-right">Mark</th>
              <th className="py-2 px-4 text-right">Liquidation</th>
              <th className="py-2 px-4 text-right">Margin</th>
              <th className="py-2 px-4 text-right">uP&amp;L</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-zinc-800/60">
            {positions.length > 0 ? (
              positions.map((pos, idx) => {
                const isLong = pos.type === "long";
                const ticker = tickers[pos.pair.replace(/ (Perp|Margin|Futures)$/, "")];
                const { pct, tone } = liqDistance(pos, ticker?.price);
                const synthetic = pos.isSynthetic || quality === "demo";
                return (
                  <tr key={`${pos.id}-${idx}`} className="hover:bg-zinc-800/30 transition-colors">
                    <td className="py-2.5 px-4">
                      <div className="flex items-center gap-2">
                        <span className={`w-2 h-2 rounded-full shrink-0 ${isLong ? "bg-emerald-400" : "bg-rose-400"}`} />
                        <div>
                          <span className="font-bold text-white text-[13px] block">{pos.pair}</span>
                          <span className="text-[9px] font-mono text-zinc-500 uppercase">
                            {pos.contractType}
                            {synthetic && <span className="text-amber-400"> · demo</span>}
                          </span>
                        </div>
                      </div>
                    </td>
                    <td className="py-2.5 px-4">
                      <div className="flex items-center gap-1.5">
                        <span
                          className={`text-[9px] px-1.5 py-0.5 rounded font-bold uppercase border ${
                            isLong
                              ? "bg-emerald-950/70 text-emerald-300 border-emerald-800"
                              : "bg-rose-950/70 text-rose-300 border-rose-800"
                          }`}
                        >
                          {pos.type}
                        </span>
                        <span className="text-[9px] px-1.5 py-0.5 rounded bg-zinc-800 text-zinc-300 border border-zinc-700 font-semibold">
                          {pos.leverage !== null ? `${pos.leverage}x` : "n/a"}
                        </span>
                      </div>
                    </td>
                    <td className="py-2.5 px-4 text-right">
                      <div className="font-semibold text-zinc-200 tabular-nums">{pos.size}</div>
                      <div className="text-[10px] text-zinc-500 tabular-nums">{fmtUsd(pos.notionalValueUSD)}</div>
                    </td>
                    <td className="py-2.5 px-4 text-right font-medium text-zinc-300 tabular-nums">
                      {fmtUsd(pos.entryPrice)}
                    </td>
                    <td className="py-2.5 px-4 text-right">
                      <div className="font-bold text-white tabular-nums">{fmtUsd(pos.markPrice)}</div>
                      <div className="text-[9px] text-zinc-600 font-mono">{pos.markPriceSource ?? ""}</div>
                    </td>
                    <td className="py-2.5 px-4 text-right">
                      {typeof pos.liquidationPrice === "number" ? (
                        <>
                          <div className="font-semibold text-rose-400 tabular-nums">{fmtUsd(pos.liquidationPrice)}</div>
                          <div className={`text-[9px] font-mono ${tone}`}>
                            {pct !== null ? `${pct.toFixed(1)}% entfernt` : "Distanz n/a"}
                          </div>
                        </>
                      ) : (
                        <>
                          <div className="font-semibold text-zinc-500">n/a</div>
                          <div className="text-[9px] font-mono text-zinc-600">keine Quelle</div>
                        </>
                      )}
                    </td>
                    <td className="py-2.5 px-4 text-right text-[11px]">
                      <div className="font-semibold text-zinc-200 tabular-nums">{fmtUsd(pos.collateralUSD)}</div>
                      <div className="text-[9px] text-zinc-600">Req {fmtUsd(pos.marginRequirementUSD)}</div>
                    </td>
                    <td className="py-2.5 px-4 text-right">
                      {pos.unrealizedPnLUSD !== null ? (
                        <>
                          <div
                            className={`font-bold text-sm tabular-nums ${
                              pos.unrealizedPnLUSD >= 0 ? "text-emerald-400" : "text-rose-400"
                            }`}
                          >
                            {pos.unrealizedPnLUSD >= 0 ? "+" : ""}
                            {fmtUsd(pos.unrealizedPnLUSD)}
                          </div>
                          {pos.unrealizedPnLPercent !== null && (
                            <div
                              className={`text-[10px] font-semibold tabular-nums ${
                                pos.unrealizedPnLPercent >= 0 ? "text-emerald-400" : "text-rose-400"
                              }`}
                            >
                              {pos.unrealizedPnLPercent >= 0 ? "+" : ""}
                              {pos.unrealizedPnLPercent}%
                            </div>
                          )}
                        </>
                      ) : (
                        <div className="text-[11px] text-zinc-500 font-mono">n/a</div>
                      )}
                    </td>
                  </tr>
                );
              })
            ) : (
              <tr>
                <td colSpan={8} className="py-8 text-center text-zinc-500 text-[11px] font-mono px-4">
                  {quality === "error"
                    ? "Positionsabfrage fehlgeschlagen — siehe Fehlerhinweis oben."
                    : quality === "unavailable"
                      ? "Keine Live-Daten verfügbar (Zugangsdaten fehlen oder Abfrage gesperrt)."
                      : quality === "demo"
                        ? "Keine Demo-Positionen vorhanden."
                        : "Keine offenen Positionen."}
                </td>
              </tr>
            )}
          </tbody>
        </table>
      </div>

      <div className="border-t border-zinc-800 px-4 py-2 text-[9px] font-mono text-zinc-600">
        GET /api/kraken/positions/pro · Paper- und Live-Daten werden nie ohne Kennzeichnung vermischt
      </div>
    </section>
  );
}
