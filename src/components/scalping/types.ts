// Shared local types for the scalping workspace components.
// Server-side interfaces are mirrored here minimally — only the fields the UI renders.

import { MarketTicker, KrakenSymbolInfo } from "../../types";

export type { MarketTicker, KrakenSymbolInfo };

/** Jev MarketState (heuristic — never presented as real orderflow). */
export interface JevMarketState {
  timestamp: number;
  symbol: string;
  bid_ask_spread: number;
  order_book_imbalance: number;
  delta_vof: number;
  recent_volatility_atr: number;
  micro_price_trend: string;
}

export interface JevGating {
  spread_safe: boolean;
  urgency_sufficient: boolean;
  confidence_sufficient: boolean;
  reasons: string[];
}

export interface JevSignalOutput {
  symbol: string;
  timestamp: number;
  signal: "long" | "short" | "wait";
  probabilities: { long: number; short: number; wait: number };
  urgency_score: number;
  spread_safe_probability: number;
  executable_action: boolean;
  gating: JevGating;
  source: "openrouter_jev" | "local_heuristic";
  execution_plan?: {
    action: "buy" | "sell" | "none";
    order_type: "limit" | "market";
    suggested_volume: number;
    suggested_price?: number;
    cli_command: string;
  };
}

export interface JevHistoryItem {
  id: string;
  timestamp: number;
  market_state: JevMarketState;
  signal: JevSignalOutput;
  dispatch_result?: {
    status: string;
    message: string;
    executed_at: number;
    cli_command: string;
    order_id?: string;
  };
}

export interface M8Gate {
  gate: string;
  name: string;
  passed: boolean;
  reason: string;
  metric?: string;
  threshold?: string;
}

/** Only the fields rendered by the workspace are typed strictly. */
export interface M8Telemetry {
  timestamp: string;
  engine_status?: {
    global_state: string;
    health_score: number;
    uptime_seconds?: number;
  };
  sizing_model?: {
    model_name: string;
    kelly_fraction: number;
    max_single_trade_cap_usd: number;
    portfolio_equity_usd: number;
  };
  gatekeeper: {
    approved: boolean;
    verdict: string;
    primary_symbol: string;
    gates: M8Gate[];
    last_evaluated: string;
  };
}

/** One entry of Kraken's public Trades feed (array form: [price, volume, time, side, ...]). */
export type KrakenPublicTradeRaw = [string, string, number, string, string, string?];

export interface TapeTrade {
  price: number;
  volume: number;
  time: number;
  side: "b" | "s";
}

/** Normalizes the Kraken public trades payload (array-of-arrays or objects). */
export function normalizeKrakenTrades(raw: unknown): TapeTrade[] {
  if (!Array.isArray(raw)) return [];
  const out: TapeTrade[] = [];
  for (const item of raw) {
    if (Array.isArray(item)) {
      const price = Number(item[0]);
      const volume = Number(item[1]);
      const time = Number(item[2]);
      const side = item[3] === "s" ? "s" : "b";
      if (Number.isFinite(price) && Number.isFinite(volume) && Number.isFinite(time)) {
        out.push({ price, volume, time, side });
      }
    } else if (item && typeof item === "object") {
      const o = item as Record<string, unknown>;
      const price = Number(o.price);
      const volume = Number(o.volume ?? o.size);
      const time = Number(o.time ?? o.timestamp);
      const side = o.side === "s" || o.type === "sell" ? "s" : "b";
      if (Number.isFinite(price) && Number.isFinite(volume) && Number.isFinite(time)) {
        out.push({ price, volume, time, side });
      }
    }
  }
  return out;
}

/** Candle row returned by /api/backtest/ohlc, normalized for the chart. */
export interface ScalpCandle {
  time: string;
  candleKey: string;
  timestampMs: number;
  open: number;
  high: number;
  low: number;
  close: number;
  volume: number;
}
