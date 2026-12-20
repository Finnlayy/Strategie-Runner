import { useMemo, useRef, useState } from "react";
import { AlertTriangle, CheckCircle2, Info, Lock, Send, XCircle } from "lucide-react";
import { KrakenSymbolInfo, MarketTicker, TradeOrder } from "../../types";

interface ScalpOrderTicketProps {
  pair: string;
  ticker?: MarketTicker;
  symbolInfo?: KrakenSymbolInfo;
  isPaperTrading: boolean;
  dataStale: boolean;
  dataError: boolean;
  /** M8 gatekeeper verdict when known (advisory display, enforced server-side) */
  m8Approved?: boolean | null;
  onOrderExecuted: () => void;
}

type Side = "buy" | "sell";
type OrderType = "market" | "limit";

const fmtUsd = (v: number) =>
  `$${v.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;

const newClientOrderId = () =>
  `scalp-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 8)}`;

/**
 * Paper-only scalping order ticket (UI plan Phase 1.4 / Phase 2.1).
 * - full preview: notional, fee/slippage assumptions, initial margin, stop risk
 * - simulated execution on the paper ledger only; live execution is locked until Phase 3
 * - stale data or live mode blocks the submit action visibly
 */
export default function ScalpOrderTicket({
  pair,
  ticker,
  symbolInfo,
  isPaperTrading,
  dataStale,
  dataError,
  m8Approved,
  onOrderExecuted
}: ScalpOrderTicketProps) {
  const [side, setSide] = useState<Side>("buy");
  const [orderType, setOrderType] = useState<OrderType>("market");
  const [amount, setAmount] = useState("0.01");
  const [limitPrice, setLimitPrice] = useState("");
  const [leverage, setLeverage] = useState(1);
  const [slippageBps, setSlippageBps] = useState(5);
  const [feePct, setFeePct] = useState(0.4);
  const [stopLossPct, setStopLossPct] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [result, setResult] = useState<TradeOrder | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const clientOrderIdRef = useRef(newClientOrderId());

  const baseAsset = pair.split("/")[0];
  const mid = ticker?.price ?? 0;
  const amountNum = Number(amount);
  const limitNum = Number(limitPrice);
  const stopNum = Number(stopLossPct);
  const minOrder = symbolInfo?.ordermin ? Number(symbolInfo.ordermin) : null;

  const refPrice = orderType === "limit" && limitNum > 0 ? limitNum : mid;
  const notional = Number.isFinite(amountNum) && amountNum > 0 && refPrice > 0 ? amountNum * refPrice : 0;
  const marginRequired = notional / Math.max(1, leverage);
  const feeEstimate = notional * (feePct / 100);
  const slippageEstimate = orderType === "market" ? notional * (slippageBps / 10000) : 0;
  const lossAtStop = Number.isFinite(stopNum) && stopNum > 0 ? notional * (stopNum / 100) : null;
  const stopPrice =
    lossAtStop !== null && refPrice > 0
      ? side === "buy"
        ? refPrice * (1 - stopNum / 100)
        : refPrice * (1 + stopNum / 100)
      : null;

  const limitMarketable =
    orderType !== "limit" ||
    (limitNum > 0 && mid > 0 && (side === "buy" ? limitNum >= mid : limitNum <= mid));

  const guards: Array<{ ok: boolean; label: string; detail: string }> = useMemo(() => {
    const list: Array<{ ok: boolean; label: string; detail: string }> = [];
    list.push({
      ok: isPaperTrading,
      label: "Paper-Modus",
      detail: isPaperTrading
        ? "Ausführung ausschließlich auf dem Paper-Ledger"
        : "LIVE-Modus aktiv — Ticket in Phase 1 gesperrt"
    });
    const fresh = !dataStale && !dataError && mid > 0;
    list.push({
      ok: fresh,
      label: "Marktdaten aktuell",
      detail: fresh ? "Ticker innerhalb des Stale-Fensters" : "Daten veraltet oder Fehler — Aktion gesperrt"
    });
    const amountOk = Number.isFinite(amountNum) && amountNum > 0;
    list.push({
      ok: amountOk,
      label: "Menge gültig",
      detail: amountOk ? `${amountNum} ${baseAsset}` : "Menge muss > 0 sein"
    });
    if (minOrder !== null) {
      const minOk = amountOk && amountNum >= minOrder;
      list.push({
        ok: minOk,
        label: "Börsen-Mindestgröße",
        detail: minOk ? `≥ ordermin ${minOrder}` : `unter ordermin ${minOrder} ${baseAsset}`
      });
    }
    list.push({
      ok: limitMarketable,
      label: "Order artbar",
      detail: limitMarketable
        ? orderType === "market"
          ? "Market-Order (simuliert mit Slippage)"
          : "Limit ist marktfähig (Paper-Sim füllt sofort)"
        : "Nicht marktfähiges Limit — Paper-Sim unterstützt keine ruhenden Orders"
    });
    return list;
  }, [isPaperTrading, dataStale, dataError, mid, amountNum, amount, baseAsset, minOrder, limitMarketable, orderType]);

  const allGuardsOk = guards.every((g) => g.ok);

  const submit = async () => {
    if (!allGuardsOk || submitting) return;
    setSubmitting(true);
    setErrorMsg(null);
    setResult(null);

    const fillPrice =
      orderType === "limit"
        ? limitNum
        : side === "buy"
          ? mid * (1 + slippageBps / 10000)
          : mid * (1 - slippageBps / 10000);

    try {
      const res = await fetch("/api/strategy/execute-trade", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          strategyId: "manual",
          type: side,
          amount: amountNum,
          pair,
          executionMode: "paper",
          priceOverride: fillPrice,
          clientOrderId: clientOrderIdRef.current
        })
      });
      const text = await res.text();
      let data: any = null;
      try {
        data = JSON.parse(text);
      } catch {
        /* non-JSON error body */
      }
      if (!res.ok) {
        setErrorMsg(data?.error || `Serverfehler (${res.status})`);
        return;
      }
      if (data?.order) {
        setResult(data.order as TradeOrder);
        onOrderExecuted();
      } else {
        setErrorMsg("Der Server hat keine Orderbestätigung geliefert.");
      }
    } catch (err: any) {
      setErrorMsg(err?.message || "Ausführung fehlgeschlagen.");
    } finally {
      setSubmitting(false);
      // New id for the next distinct submission.
      clientOrderIdRef.current = newClientOrderId();
    }
  };

  return (
    <section className="bg-zinc-900 border border-zinc-800 rounded-lg flex flex-col">
      {/* Header */}
      <div className="flex items-center justify-between px-4 py-2.5 border-b border-zinc-800">
        <div className="flex items-center gap-2">
          <Send className="w-4 h-4 text-sky-400" />
          <h2 className="text-xs font-mono font-bold text-white uppercase tracking-wider">Orderticket</h2>
        </div>
        <span
          className={`px-2 py-0.5 rounded border text-[10px] font-mono font-bold uppercase tracking-wider ${
            isPaperTrading
              ? "bg-amber-950/70 text-amber-300 border-amber-700"
              : "bg-rose-950/80 text-rose-300 border-rose-700"
          }`}
        >
          {isPaperTrading ? "Paper · simuliert" : "Live · gesperrt"}
        </span>
      </div>

      <div className="p-4 space-y-3.5 flex-1">
        {/* Mode / data guards */}
        {!isPaperTrading && (
          <div className="flex items-start gap-2 p-2.5 rounded-md bg-rose-950/60 border border-rose-800 text-[11px] font-mono text-rose-200">
            <Lock className="w-3.5 h-3.5 mt-0.5 shrink-0" />
            <span>
              Live-Ausführung ist in Phase 1 gesperrt. Dieses Ticket sendet <b>niemals</b> eine echte Börsenorder —
              erst nach Phase-3-Freigabe mit separatem Aktivierungsschritt.
            </span>
          </div>
        )}
        {isPaperTrading && (dataStale || dataError) && (
          <div className="flex items-start gap-2 p-2.5 rounded-md bg-amber-950/60 border border-amber-800 text-[11px] font-mono text-amber-200">
            <AlertTriangle className="w-3.5 h-3.5 mt-0.5 shrink-0" />
            <span>Marktdaten veraltet oder fehlerhaft — Orderaktionen sind gesperrt, bis frische Daten vorliegen.</span>
          </div>
        )}

        {/* Side */}
        <div className="grid grid-cols-2 gap-2">
          <button
            onClick={() => setSide("buy")}
            className={`py-2.5 rounded-md text-xs font-mono font-bold uppercase border transition-all ${
              side === "buy"
                ? "bg-emerald-600 text-white border-emerald-500 shadow-[0_0_10px_rgba(16,185,129,0.3)]"
                : "bg-zinc-950 text-zinc-400 border-zinc-800 hover:text-emerald-300"
            }`}
          >
            Long / Buy
          </button>
          <button
            onClick={() => setSide("sell")}
            className={`py-2.5 rounded-md text-xs font-mono font-bold uppercase border transition-all ${
              side === "sell"
                ? "bg-rose-600 text-white border-rose-500 shadow-[0_0_10px_rgba(244,63,94,0.3)]"
                : "bg-zinc-950 text-zinc-400 border-zinc-800 hover:text-rose-300"
            }`}
          >
            Short / Sell
          </button>
        </div>

        {/* Order type */}
        <div className="grid grid-cols-2 gap-2">
          {(["market", "limit"] as OrderType[]).map((t) => (
            <button
              key={t}
              onClick={() => setOrderType(t)}
              className={`py-1.5 rounded text-[11px] font-mono font-bold uppercase border ${
                orderType === t
                  ? "bg-sky-950/80 text-sky-300 border-sky-700"
                  : "bg-zinc-950 text-zinc-500 border-zinc-800 hover:text-zinc-300"
              }`}
            >
              {t === "market" ? "Market" : "Limit"}
            </button>
          ))}
        </div>

        {/* Amount */}
        <div>
          <label htmlFor="scalp-amount" className="block text-[9px] font-mono text-zinc-500 uppercase tracking-widest mb-1">
            Menge ({baseAsset})
          </label>
          <input
            id="scalp-amount"
            type="number"
            min="0"
            step="any"
            value={amount}
            onChange={(e) => setAmount(e.target.value)}
            className="w-full bg-zinc-950 border border-zinc-700 rounded-md px-3 py-2 text-sm font-mono text-white tabular-nums focus:outline-none focus:ring-2 focus:ring-sky-500/60"
          />
          {minOrder !== null && (
            <div className="text-[9px] font-mono text-zinc-500 mt-1">
              ordermin: {minOrder} {baseAsset}
              {Number(amount) > 0 && Number(amount) < minOrder && (
                <span className="text-rose-400 ml-1">— zu klein</span>
              )}
            </div>
          )}
        </div>

        {/* Limit price */}
        {orderType === "limit" && (
          <div>
            <label htmlFor="scalp-limit" className="block text-[9px] font-mono text-zinc-500 uppercase tracking-widest mb-1">
              Limitpreis (USD)
            </label>
            <input
              id="scalp-limit"
              type="number"
              min="0"
              step="any"
              value={limitPrice}
              placeholder={mid > 0 ? mid.toFixed(2) : ""}
              onChange={(e) => setLimitPrice(e.target.value)}
              className="w-full bg-zinc-950 border border-zinc-700 rounded-md px-3 py-2 text-sm font-mono text-white tabular-nums focus:outline-none focus:ring-2 focus:ring-sky-500/60"
            />
          </div>
        )}

        {/* Leverage + stop */}
        <div className="grid grid-cols-2 gap-2.5">
          <div>
            <label htmlFor="scalp-lev" className="block text-[9px] font-mono text-zinc-500 uppercase tracking-widest mb-1">
              Hebel (kein aggressiver Default)
            </label>
            <select
              id="scalp-lev"
              value={leverage}
              onChange={(e) => setLeverage(Number(e.target.value))}
              className="w-full bg-zinc-950 border border-zinc-700 rounded-md px-2 py-2 text-sm font-mono text-white focus:outline-none focus:ring-2 focus:ring-sky-500/60"
            >
              {[1, 2, 3, 5, 10].map((l) => (
                <option key={l} value={l}>
                  {l}x
                </option>
              ))}
            </select>
          </div>
          <div>
            <label htmlFor="scalp-stop" className="block text-[9px] font-mono text-zinc-500 uppercase tracking-widest mb-1">
              Stop-Loss (% )
            </label>
            <input
              id="scalp-stop"
              type="number"
              min="0"
              step="any"
              value={stopLossPct}
              placeholder="optional"
              onChange={(e) => setStopLossPct(e.target.value)}
              className="w-full bg-zinc-950 border border-zinc-700 rounded-md px-3 py-2 text-sm font-mono text-white tabular-nums focus:outline-none focus:ring-2 focus:ring-sky-500/60"
            />
          </div>
        </div>

        {/* Slippage / fee assumptions */}
        <div className="grid grid-cols-2 gap-2.5">
          <div>
            <label htmlFor="scalp-slip" className="block text-[9px] font-mono text-zinc-500 uppercase tracking-widest mb-1">
              Slippage (bps, Market)
            </label>
            <input
              id="scalp-slip"
              type="number"
              min="0"
              step="1"
              value={slippageBps}
              onChange={(e) => setSlippageBps(Math.max(0, Number(e.target.value)))}
              disabled={orderType !== "market"}
              className="w-full bg-zinc-950 border border-zinc-700 rounded-md px-3 py-2 text-sm font-mono text-white tabular-nums disabled:opacity-40 focus:outline-none focus:ring-2 focus:ring-sky-500/60"
            />
          </div>
          <div>
            <label htmlFor="scalp-fee" className="block text-[9px] font-mono text-zinc-500 uppercase tracking-widest mb-1">
              Gebühr (% Annahme)
            </label>
            <input
              id="scalp-fee"
              type="number"
              min="0"
              step="0.01"
              value={feePct}
              onChange={(e) => setFeePct(Math.max(0, Number(e.target.value)))}
              className="w-full bg-zinc-950 border border-zinc-700 rounded-md px-3 py-2 text-sm font-mono text-white tabular-nums focus:outline-none focus:ring-2 focus:ring-sky-500/60"
            />
          </div>
        </div>

        {/* Unsupported futures options — explicitly disabled, never faked */}
        <div className="flex flex-wrap gap-1.5">
          {["Reduce-only", "Post-only", "Stop-Market", "TP/SL-Bracket"].map((opt) => (
            <span
              key={opt}
              title="Nicht unterstützt: kein nachgewiesener Perpetual-Order-Lifecycle für diesen Ordertyp."
              className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded border border-dashed border-zinc-700 bg-zinc-950 text-[9px] font-mono text-zinc-500 uppercase"
            >
              <Lock className="w-2.5 h-2.5" /> {opt}
            </span>
          ))}
        </div>

        {/* Preview */}
        <div className="rounded-md border border-zinc-800 bg-zinc-950/80 p-3 space-y-1.5">
          <div className="flex items-center justify-between text-[9px] font-mono uppercase tracking-widest text-zinc-500 border-b border-zinc-800 pb-1.5">
            <span className="flex items-center gap-1">
              <Info className="w-3 h-3" /> Ordervorschau
            </span>
            <span className="text-zinc-600 normal-case tracking-normal">Annahmen sichtbar</span>
          </div>
          {[
            ["Referenzpreis", refPrice > 0 ? fmtUsd(refPrice) : "n/a"],
            ["Notional", notional > 0 ? fmtUsd(notional) : "n/a"],
            ["Initiale Margin", `${fmtUsd(marginRequired)} (${leverage}x)`],
            ["Gebühr (Annahme)", `${fmtUsd(feeEstimate)} · ${feePct}%`],
            ["Slippage (Schätzung)", slippageEstimate > 0 ? `${fmtUsd(slippageEstimate)} · ${slippageBps} bps` : "—"],
            ["Verlust am Stop", lossAtStop !== null ? `${fmtUsd(lossAtStop)} (${stopNum}%)` : "—"],
            ["Stop-Preis", stopPrice !== null ? fmtUsd(stopPrice) : "—"],
            ["Liquidationspreis", "n/a — keine Quelle"]
          ].map(([label, value]) => (
            <div key={label} className="flex items-center justify-between text-[11px] font-mono">
              <span className="text-zinc-500">{label}</span>
              <span className="text-zinc-200 font-semibold tabular-nums">{value}</span>
            </div>
          ))}
          <div className="text-[9px] font-mono text-zinc-600 leading-snug pt-1 border-t border-zinc-800">
            Gebühren/Slippage sind konfigurierbare Schätzwerte, keine Börsenbestätigung. P&amp;L-Realisierung erfolgt
            nach Kosten im Paper-Ledger.
          </div>
        </div>

        {/* Guard checklist */}
        <div className="space-y-1">
          {guards.map((g) => (
            <div key={g.label} className="flex items-start gap-1.5 text-[10px] font-mono">
              {g.ok ? (
                <CheckCircle2 className="w-3 h-3 text-emerald-500 mt-0.5 shrink-0" />
              ) : (
                <XCircle className="w-3 h-3 text-rose-500 mt-0.5 shrink-0" />
              )}
              <span className={g.ok ? "text-zinc-400" : "text-rose-300"}>
                <span className="font-bold">{g.label}</span> — {g.detail}
              </span>
            </div>
          ))}
          {m8Approved !== undefined && m8Approved !== null && (
            <div className="flex items-start gap-1.5 text-[10px] font-mono">
              {m8Approved ? (
                <CheckCircle2 className="w-3 h-3 text-emerald-500 mt-0.5 shrink-0" />
              ) : (
                <XCircle className="w-3 h-3 text-rose-500 mt-0.5 shrink-0" />
              )}
              <span className={m8Approved ? "text-zinc-400" : "text-rose-300"}>
                <span className="font-bold">M8 Gatekeeper</span> —{" "}
                {m8Approved ? "Verdict APPROVED (beratend, serverseitig erzwungen)" : "Verdict REJECTED — Order prüfen"}
              </span>
            </div>
          )}
        </div>
      </div>

      {/* Submit */}
      <div className="px-4 pb-4 space-y-2.5">
        <button
          onClick={submit}
          disabled={!allGuardsOk || submitting}
          className={`w-full py-3 rounded-md text-xs font-mono font-bold uppercase tracking-wider border transition-all ${
            !allGuardsOk
              ? "bg-zinc-800 text-zinc-500 border-zinc-700 cursor-not-allowed"
              : submitting
                ? "bg-sky-800 text-white border-sky-600 animate-pulse"
                : "bg-sky-600 hover:bg-sky-500 text-white border-sky-500 shadow-[0_0_12px_rgba(2,132,199,0.35)]"
          }`}
        >
          {submitting
            ? "Simuliere Ausführung…"
            : `Paper-Order simulieren · ${side.toUpperCase()} ${amount || "0"} ${baseAsset}`}
        </button>

        {errorMsg && (
          <div className="p-2.5 rounded-md bg-rose-950/60 border border-rose-800 text-[11px] font-mono text-rose-200 break-words">
            {errorMsg}
          </div>
        )}

        {result && (
          <div className="p-2.5 rounded-md bg-emerald-950/50 border border-emerald-800 text-[11px] font-mono text-emerald-200 space-y-1">
            <div className="flex items-center gap-1.5 font-bold uppercase text-[10px] tracking-wider">
              <CheckCircle2 className="w-3.5 h-3.5" /> Paper-Fill bestätigt
            </div>
            <div className="flex justify-between"><span className="text-emerald-400/80">Order-ID</span><span className="tabular-nums">{result.id}</span></div>
            <div className="flex justify-between"><span className="text-emerald-400/80">Preis</span><span className="tabular-nums">{fmtUsd(result.price)}</span></div>
            <div className="flex justify-between"><span className="text-emerald-400/80">Menge</span><span className="tabular-nums">{result.amount} {result.pair.split("/")[0]}</span></div>
            <div className="flex justify-between"><span className="text-emerald-400/80">Summe</span><span className="tabular-nums">{fmtUsd(result.total)}</span></div>
            <div className="flex justify-between"><span className="text-emerald-400/80">Modus</span><span className="uppercase">{result.executionMode || "paper"}</span></div>
          </div>
        )}
      </div>
    </section>
  );
}
