import { useEffect, useMemo, useState } from "react";
import { Cpu, Database, Radio, ShieldCheck } from "lucide-react";
import { invalidateCache, useCachedJson } from "../../lib/realtimeCache";
import { KrakenSymbolInfo, MarketTicker } from "../../types";
import DataFreshnessBadge from "./DataFreshnessBadge";
import DerivativesMarketHeader from "./DerivativesMarketHeader";
import OpenPositionsPanel, { ProLedgerEnvelope } from "./OpenPositionsPanel";
import OrderBookPanel from "./OrderBookPanel";
import RiskSummary from "./RiskSummary";
import ScalpCandleChart from "./ScalpCandleChart";
import ScalpOrderTicket from "./ScalpOrderTicket";
import TradeTape from "./TradeTape";
import { JevMarketState, ScalpCandle } from "./types";

interface ScalpingWorkspaceProps {
  isPaperTrading: boolean;
  hasCredentials: boolean;
  defaultPair?: string;
  /** called after a paper fill so the app shell can re-sync logs/orders immediately */
  onOrdersChanged?: () => void;
}

type MobileTab = "chart" | "book" | "ticket" | "positions" | "risk";

// Kraken tickers are synced server-side every 15s — the stale threshold must sit
// comfortably above that cadence, otherwise healthy data would be flagged as stale.
const TICKER_STALE_MS = 40000;

function toScalpCandles(raw: any[]): ScalpCandle[] {
  return (raw || []).map((c: any, idx: number) => {
    const dateObj = new Date(c.timestamp || (c.time ? c.time * 1000 : Date.now()));
    const timeLabel = dateObj.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", hour12: false });
    return {
      time: timeLabel,
      candleKey: `${timeLabel}#${idx}`,
      timestampMs: dateObj.getTime(),
      price: c.close,
      open: c.open,
      high: c.high,
      low: c.low,
      close: c.close,
      volume: c.volume || 0
    } as ScalpCandle;
  });
}

/**
 * Futures-/Perpetual-Scalping-Workspace (UI plan Phase 1).
 *
 * Every panel is lazy: the workspace only mounts when its tab is opened, all pollers
 * live inside the shared realtime cache (dedupe + visibility pause + stale markers)
 * and no panel pretends to have data the backend cannot provide.
 */
export default function ScalpingWorkspace({
  isPaperTrading,
  hasCredentials,
  defaultPair = "BTC/USD",
  onOrdersChanged
}: ScalpingWorkspaceProps) {
  const [pair, setPair] = useState<string>(defaultPair);
  const [intervalMin, setIntervalMin] = useState<number>(5);
  const [mobileTab, setMobileTab] = useState<MobileTab>("chart");

  // --- Shared cached resources (deduped against the app shell where keys match) ---
  const tickersRes = useCachedJson<MarketTicker[]>("market-data", "/api/market-data", {
    intervalMs: 6000,
    staleMs: TICKER_STALE_MS
  });
  const ohlcRes = useCachedJson<{ candles: any[] }>(
    `ohlc:${pair}:${intervalMin}`,
    `/api/backtest/ohlc?pair=${encodeURIComponent(pair)}&interval=${intervalMin}&count=120`,
    { intervalMs: 0, staleMs: 60000 }
  );
  const tapeRes = useCachedJson<{ pair: string; trades: unknown }>(
    `trades:${pair}`,
    `/api/kraken/trades/${encodeURIComponent(pair)}`,
    { intervalMs: 8000, staleMs: 12000 }
  );
  const proRes = useCachedJson<ProLedgerEnvelope>("pro-positions", "/api/kraken/positions/pro", {
    intervalMs: 15000,
    staleMs: 20000
  });
  const symbolsRes = useCachedJson<{ symbols: KrakenSymbolInfo[] }>("kraken-symbols", "/api/kraken/symbols", {
    intervalMs: 0,
    staleMs: 600000
  });
  const jevStateRes = useCachedJson<JevMarketState>(
    `jev-state:${pair}`,
    `/api/jev/live-state/${encodeURIComponent(pair)}`,
    { intervalMs: 10000, staleMs: 15000 }
  );

  const tickers = tickersRes.data ?? [];
  const ticker = useMemo(() => tickers.find((t) => t.pair === pair), [tickers, pair]);
  const tickerMap = useMemo(() => {
    const map: Record<string, MarketTicker> = {};
    tickers.forEach((t) => (map[t.pair] = t));
    return map;
  }, [tickers]);
  const symbolInfo = useMemo(
    () => symbolsRes.data?.symbols?.find((s) => s.symbol === pair || s.wsname === pair),
    [symbolsRes.data, pair]
  );
  const candles = useMemo(() => toScalpCandles(ohlcRes.data?.candles ?? []), [ohlcRes.data]);

  // Data age is measured from the exchange timestamp of the ticker itself,
  // not from when the browser happened to fetch it.
  const tickerFetchedAt = ticker?.timestamp ? new Date(ticker.timestamp).getTime() : tickersRes.fetchedAt;
  const tickerAgeMs = ticker?.timestamp ? Date.now() - new Date(ticker.timestamp).getTime() : Infinity;
  const tickerStale = tickerAgeMs > TICKER_STALE_MS || tickersRes.error;
  const dataStale = tickerStale || !ticker;

  // Invalidate shared resources after a paper fill so every consumer re-syncs.
  const handleOrderExecuted = () => {
    invalidateCache("pro-positions", "logs");
    proRes.refresh();
    onOrdersChanged?.();
  };

  // Keep the selected pair valid when the ticker set changes.
  useEffect(() => {
    if (tickers.length > 0 && !tickers.some((t) => t.pair === pair) && !symbolsRes.data) {
      setPair(tickers[0].pair);
    }
  }, [tickers, pair, symbolsRes.data]);

  const tabBtn = (id: MobileTab, label: string) => (
    <button
      onClick={() => setMobileTab(id)}
      className={`px-3 py-1.5 rounded text-[11px] font-mono font-bold uppercase transition-colors ${
        mobileTab === id
          ? "bg-zinc-800 text-white border border-zinc-700"
          : "text-zinc-400 hover:text-zinc-200 border border-transparent"
      }`}
    >
      {label}
    </button>
  );

  const showOn = (id: MobileTab, desktopClass: string) =>
    `${mobileTab === id ? "block" : "hidden"} ${desktopClass}`;

  return (
    <div className="space-y-4">
      {/* Workspace status strip */}
      <div className="flex items-center justify-between gap-3 flex-wrap bg-zinc-900 border border-zinc-800 rounded-lg px-4 py-2.5">
        <div className="flex items-center gap-2.5 flex-wrap">
          <span className="flex items-center gap-1.5 text-xs font-mono font-bold text-white uppercase tracking-wider">
            <Cpu className="w-4 h-4 text-sky-400" /> Scalping Workspace
          </span>
          <span
            className={`px-2 py-0.5 rounded border text-[10px] font-mono font-bold uppercase tracking-wider ${
              isPaperTrading
                ? "bg-amber-950/70 text-amber-300 border-amber-700"
                : "bg-rose-950/70 text-rose-300 border-rose-700"
            }`}
          >
            {isPaperTrading ? "Paper (L2)" : "Live (L4) — Ausführung gesperrt"}
          </span>
          <span
            className={`flex items-center gap-1.5 px-2 py-0.5 rounded border text-[10px] font-mono font-bold uppercase ${
              hasCredentials
                ? "bg-emerald-950/60 text-emerald-300 border-emerald-900"
                : "bg-zinc-800 text-zinc-400 border-zinc-700"
            }`}
            title="Zugangsdaten werden nur geprüft, nie angezeigt."
          >
            <Radio className="w-3 h-3" />
            {hasCredentials ? "Kraken-Keys erkannt" : "Keine Kraken-Keys"}
          </span>
          <DataFreshnessBadge
            fetchedAt={tickerFetchedAt}
            staleMs={TICKER_STALE_MS}
            source="Kraken Ticker"
            forceStale={tickersRes.error}
          />
        </div>
        <div className="flex items-center gap-3 text-[10px] font-mono text-zinc-500">
          <span className="flex items-center gap-1" title="Positionsdaten kommen ausschließlich aus dem Server-Ledger">
            <Database className="w-3 h-3" /> Ledger-Quelle: {proRes.data?.source ?? "unbekannt"}
          </span>
          <span className="flex items-center gap-1 text-zinc-600">
            <ShieldCheck className="w-3 h-3" /> Phase 1 · keine Live-Order
          </span>
        </div>
      </div>

      {/* Mobile tab bar (desktop shows everything) */}
      <div className="flex items-center gap-1 xl:hidden overflow-x-auto pb-1">
        {tabBtn("chart", "Chart")}
        {tabBtn("book", "Buch/Tape")}
        {tabBtn("ticket", "Ticket")}
        {tabBtn("positions", "Positionen")}
        {tabBtn("risk", "Risiko")}
      </div>

      <DerivativesMarketHeader
        pair={pair}
        pairs={tickers}
        onSelectPair={setPair}
        ticker={ticker}
        symbolInfo={symbolInfo}
        fetchedAt={tickerFetchedAt}
        staleMs={TICKER_STALE_MS}
        error={tickersRes.error}
        mode={isPaperTrading ? "paper" : "live"}
      />

      {/* Chart + orderbook/tape */}
      <div className="grid grid-cols-1 xl:grid-cols-12 gap-4">
        <div className={`xl:col-span-8 ${mobileTab === "chart" ? "block" : "hidden xl:block"}`}>
          <ScalpCandleChart
            pair={pair}
            candles={candles}
            intervalMin={intervalMin}
            onIntervalChange={setIntervalMin}
            isLoading={ohlcRes.data === null}
            fetchedAt={ohlcRes.fetchedAt}
            staleMs={60000}
            error={ohlcRes.error}
            onRefresh={ohlcRes.refresh}
            lastPrice={ticker?.price}
          />
        </div>
        <div
          className={`xl:col-span-4 flex flex-col gap-4 ${
            mobileTab === "book" ? "block" : "hidden xl:flex"
          }`}
        >
          <OrderBookPanel
            pair={pair}
            ticker={ticker}
            jevState={jevStateRes.data ?? undefined}
            fetchedAt={jevStateRes.fetchedAt}
            staleMs={15000}
            error={jevStateRes.error}
          />
          <TradeTape
            pair={pair}
            rawTrades={tapeRes.data?.trades}
            fetchedAt={tapeRes.fetchedAt}
            staleMs={12000}
            error={tapeRes.error}
          />
        </div>
      </div>

      {/* Ticket + positions */}
      <div className="grid grid-cols-1 xl:grid-cols-12 gap-4">
        <div className={`xl:col-span-4 ${mobileTab === "ticket" ? "block" : "hidden xl:block"}`}>
          <ScalpOrderTicket
            pair={pair}
            ticker={ticker}
            symbolInfo={symbolInfo}
            isPaperTrading={isPaperTrading}
            dataStale={dataStale}
            dataError={tickersRes.error}
            onOrderExecuted={handleOrderExecuted}
          />
        </div>
        <div className={`xl:col-span-8 ${mobileTab === "positions" ? "block" : "hidden xl:block"}`}>
          <OpenPositionsPanel
            ledger={proRes.data}
            tickers={tickerMap}
            fetchedAt={proRes.fetchedAt}
            staleMs={20000}
            error={proRes.error}
            onRefresh={proRes.refresh}
          />
        </div>
      </div>

      {/* Risk & execution */}
      <div className={showOn("risk", "xl:block")}>
        <RiskSummary pair={pair} isPaperTrading={isPaperTrading} dataStale={dataStale} />
      </div>
    </div>
  );
}
