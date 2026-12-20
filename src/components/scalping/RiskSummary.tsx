import { useCallback, useEffect, useState } from "react";
import {
  AlertOctagon,
  PlugZap,
  Radio,
  RefreshCw,
  ShieldAlert,
  ShieldCheck,
  Signal,
  Unplug,
  XCircle
} from "lucide-react";
import { useCachedJson } from "../../lib/realtimeCache";
import { safeFetchJson } from "../../lib/api";
import { JevHistoryItem, M8Gate, M8Telemetry } from "./types";

interface RiskSummaryProps {
  pair: string;
  isPaperTrading: boolean;
  dataStale: boolean;
}

type StreamStatus = "connecting" | "live" | "error";

/** M8 telemetry over the existing SSE stream — connected only while this view is mounted. */
function useM8Telemetry() {
  const [telemetry, setTelemetry] = useState<M8Telemetry | null>(null);
  const [status, setStatus] = useState<StreamStatus>("connecting");
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let source: EventSource | null = null;
    let disposed = false;
    setStatus("connecting");

    // Immediate REST snapshot so the card is never empty while the stream connects.
    void safeFetchJson<M8Telemetry>("/api/quant/m8-engine/live-telemetry", undefined, 4000).then((data) => {
      if (!disposed && data) setTelemetry(data);
    });

    try {
      source = new EventSource("/api/quant/m8-engine/stream");
      source.onmessage = (ev) => {
        try {
          const payload = JSON.parse(ev.data) as M8Telemetry;
          setTelemetry(payload);
          setStatus("live");
        } catch {
          /* ignore malformed frame */
        }
      };
      source.onerror = () => {
        if (disposed) return;
        source?.close();
        setStatus("error");
      };
    } catch {
      setStatus("error");
    }

    return () => {
      disposed = true;
      source?.close();
    };
  }, [attempt]);

  const reconnect = useCallback(() => setAttempt((a) => a + 1), []);
  return { telemetry, status, reconnect };
}

function GateRow({ gate }: { gate: M8Gate }) {
  return (
    <div
      className={`rounded border px-2.5 py-2 ${
        gate.passed ? "bg-emerald-950/30 border-emerald-900/70" : "bg-rose-950/40 border-rose-900/70"
      }`}
    >
      <div className="flex items-center justify-between gap-2">
        <span className="text-[10px] font-mono font-bold text-zinc-300 uppercase truncate">
          {gate.gate} · {gate.name}
        </span>
        {gate.passed ? (
          <ShieldCheck className="w-3.5 h-3.5 text-emerald-400 shrink-0" />
        ) : (
          <XCircle className="w-3.5 h-3.5 text-rose-400 shrink-0" />
        )}
      </div>
      <div className="flex items-center justify-between gap-2 mt-1 text-[9px] font-mono">
        <span className={gate.passed ? "text-emerald-300/90" : "text-rose-300/90"}>{gate.reason}</span>
        <span className="text-zinc-500 shrink-0">
          {gate.metric ? `${gate.metric} ` : ""}
          {gate.threshold ? `| ${gate.threshold}` : ""}
        </span>
      </div>
    </div>
  );
}

/**
 * Risk & Execution card (UI plan §2 / §4):
 * - M8 risk gates over the existing SSE stream (visible-only: closes on unmount)
 * - Jev signal card with source, time and gating reasons (no invented probability curves)
 * - Kill-switch with explicit confirmation and honest server response handling
 */
export default function RiskSummary({ pair, isPaperTrading, dataStale }: RiskSummaryProps) {
  const { telemetry, status, reconnect } = useM8Telemetry();
  const jev = useCachedJson<{ history: JevHistoryItem[] }>("jev-history", "/api/jev/history", {
    intervalMs: 20000,
    staleMs: 30000
  });

  const [killArmed, setKillArmed] = useState(false);
  const [killBusy, setKillBusy] = useState(false);
  const [killResult, setKillResult] = useState<{ stoppedCount: number; message: string } | null>(null);
  const [killError, setKillError] = useState<string | null>(null);

  const latest = jev.data?.history && jev.data.history.length > 0 ? jev.data.history[0] : null;
  const gates = telemetry?.gatekeeper?.gates ?? [];
  const approved = telemetry?.gatekeeper?.approved;

  const triggerKillSwitch = async () => {
    if (killBusy) return;
    setKillBusy(true);
    setKillError(null);
    try {
      const res = await fetch("/api/emergency/cancel-all", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ reason: "Scalping-Workspace Kill-Switch (manuell)" })
      });
      const data = await res.json();
      if (!res.ok || data?.success === false) {
        setKillError(data?.error || `Serverfehler (${res.status})`);
      } else {
        setKillResult({ stoppedCount: Number(data.stoppedCount) || 0, message: String(data.message || "") });
      }
    } catch (err: any) {
      setKillError(err?.message || "Kill-Switch-Aufruf fehlgeschlagen.");
    } finally {
      setKillBusy(false);
      setKillArmed(false);
    }
  };

  return (
    <section className="bg-zinc-900 border border-zinc-800 rounded-lg">
      <div className="flex items-center justify-between px-4 py-2.5 border-b border-zinc-800 flex-wrap gap-2">
        <div className="flex items-center gap-2">
          <ShieldAlert className="w-4 h-4 text-amber-400" />
          <h2 className="text-xs font-mono font-bold text-white uppercase tracking-wider">Risiko &amp; Ausführung</h2>
        </div>
        <div className="flex items-center gap-2 flex-wrap">
          {/* Mode + data gates as chips */}
          <span
            className={`px-1.5 py-0.5 rounded border text-[9px] font-mono font-bold uppercase ${
              isPaperTrading
                ? "bg-amber-950/70 text-amber-300 border-amber-800"
                : "bg-rose-950/70 text-rose-300 border-rose-800"
            }`}
          >
            Modus: {isPaperTrading ? "Paper" : "Live"}
          </span>
          <span
            className={`px-1.5 py-0.5 rounded border text-[9px] font-mono font-bold uppercase ${
              dataStale
                ? "bg-rose-950/70 text-rose-300 border-rose-800"
                : "bg-emerald-950/70 text-emerald-300 border-emerald-800"
            }`}
          >
            Daten: {dataStale ? "veraltet — gesperrt" : "aktuell"}
          </span>
          <span
            className={`px-1.5 py-0.5 rounded border text-[9px] font-mono font-bold uppercase flex items-center gap-1 ${
              approved === undefined
                ? "bg-zinc-800 text-zinc-400 border-zinc-700"
                : approved
                  ? "bg-emerald-950/70 text-emerald-300 border-emerald-800"
                  : "bg-rose-950/70 text-rose-300 border-rose-800"
            }`}
          >
            M8: {approved === undefined ? "n/a" : approved ? "Approved" : "Rejected"}
          </span>
        </div>
      </div>

      <div className="p-4 grid grid-cols-1 lg:grid-cols-3 gap-4">
        {/* M8 gates */}
        <div className="lg:col-span-2 space-y-2.5">
          <div className="flex items-center justify-between">
            <span className="text-[10px] font-mono uppercase tracking-widest text-zinc-500">
              M8 Risk-Gates (serverseitig erzwungen)
            </span>
            <span className="flex items-center gap-1.5 text-[9px] font-mono">
              {status === "live" ? (
                <span className="text-emerald-400 flex items-center gap-1">
                  <Radio className="w-3 h-3 animate-pulse" /> SSE verbunden
                </span>
              ) : status === "connecting" ? (
                <span className="text-amber-400 flex items-center gap-1">
                  <PlugZap className="w-3 h-3" /> verbinde…
                </span>
              ) : (
                <button onClick={reconnect} className="text-rose-400 flex items-center gap-1 hover:underline">
                  <Unplug className="w-3 h-3" /> Stream getrennt — neu verbinden
                </button>
              )}
              <button onClick={reconnect} className="text-zinc-500 hover:text-zinc-300 ml-1" title="Telemetrie neu abrufen">
                <RefreshCw className="w-3 h-3" />
              </button>
            </span>
          </div>

          {telemetry?.gatekeeper && (
            <div
              className={`rounded-md border px-3 py-2 flex items-center justify-between gap-3 ${
                telemetry.gatekeeper.approved
                  ? "bg-emerald-950/40 border-emerald-800"
                  : "bg-rose-950/50 border-rose-800"
              }`}
            >
              <span
                className={`text-[11px] font-mono font-bold uppercase tracking-wider ${
                  telemetry.gatekeeper.approved ? "text-emerald-300" : "text-rose-300"
                }`}
              >
                {telemetry.gatekeeper.verdict}
              </span>
              <span className="text-[9px] font-mono text-zinc-500">
                {telemetry.gatekeeper.primary_symbol} ·{" "}
                {new Date(telemetry.gatekeeper.last_evaluated).toLocaleTimeString([], { hour12: false })}
              </span>
            </div>
          )}

          {gates.length > 0 ? (
            <div className="grid grid-cols-1 md:grid-cols-2 gap-2">
              {gates.map((g) => (
                <GateRow key={g.gate + g.name} gate={g} />
              ))}
            </div>
          ) : (
            <div className="text-[11px] font-mono text-zinc-500 border border-dashed border-zinc-800 rounded p-3">
              Keine Gate-Telemetrie verfügbar — Stream/Endpunkt antwortet gerade nicht.
            </div>
          )}

          {telemetry?.sizing_model && (
            <div className="text-[9px] font-mono text-zinc-600">
              {telemetry.sizing_model.model_name} · Kelly {(telemetry.sizing_model.kelly_fraction * 100).toFixed(1)}% ·
              Max-Trade-Cap ${telemetry.sizing_model.max_single_trade_cap_usd.toLocaleString()}
            </div>
          )}
        </div>

        {/* Right column: Jev signal + kill switch */}
        <div className="space-y-3">
          {/* Jev signal card */}
          <div className="rounded border border-zinc-800 bg-zinc-950/70 p-3 space-y-2">
            <div className="flex items-center justify-between">
              <span className="flex items-center gap-1.5 text-[10px] font-mono uppercase tracking-widest text-zinc-500">
                <Signal className="w-3.5 h-3.5" /> Jev-Signal · {pair}
              </span>
              <button onClick={jev.refresh} className="text-zinc-600 hover:text-zinc-300" title="Signal neu laden">
                <RefreshCw className="w-3 h-3" />
              </button>
            </div>

            {latest ? (
              <>
                <div className="flex items-center justify-between gap-2">
                  <span
                    className={`px-2 py-1 rounded text-[11px] font-mono font-bold uppercase border ${
                      latest.signal.signal === "long"
                        ? "bg-emerald-950/70 text-emerald-300 border-emerald-800"
                        : latest.signal.signal === "short"
                          ? "bg-rose-950/70 text-rose-300 border-rose-800"
                          : "bg-zinc-800 text-zinc-300 border-zinc-700"
                    }`}
                  >
                    {latest.signal.signal}
                  </span>
                  <span
                    className={`px-1.5 py-0.5 rounded border text-[9px] font-mono font-bold uppercase ${
                      latest.signal.source === "openrouter_jev"
                        ? "bg-indigo-950/70 text-indigo-300 border-indigo-800"
                        : "bg-zinc-800 text-zinc-400 border-zinc-700"
                    }`}
                    title="Herkunft des Signals — OpenRouter-LLM oder lokaler Heuristik-Fastpath"
                  >
                    {latest.signal.source === "openrouter_jev" ? "OpenRouter" : "Local Fastpath"}
                  </span>
                </div>
                <div className="grid grid-cols-2 gap-x-3 gap-y-1 text-[10px] font-mono">
                  <span className="text-zinc-500">Urgency</span>
                  <span className="text-right text-zinc-200 tabular-nums">{latest.signal.urgency_score.toFixed(2)}</span>
                  <span className="text-zinc-500">Spread-safe</span>
                  <span className="text-right text-zinc-200 tabular-nums">
                    {latest.signal.spread_safe_probability.toFixed(2)}
                  </span>
                  <span className="text-zinc-500">Ausführbar</span>
                  <span className={`text-right ${latest.signal.executable_action ? "text-emerald-400" : "text-zinc-400"}`}>
                    {latest.signal.executable_action ? "ja" : "nein"}
                  </span>
                  <span className="text-zinc-500">Zeit</span>
                  <span className="text-right text-zinc-400">
                    {new Date(latest.signal.timestamp).toLocaleTimeString([], { hour12: false })}
                  </span>
                </div>
                {latest.signal.gating.reasons.length > 0 && (
                  <ul className="space-y-0.5 border-t border-zinc-800 pt-1.5">
                    {latest.signal.gating.reasons.slice(0, 4).map((r, i) => (
                      <li key={i} className="text-[9px] font-mono text-zinc-500 leading-snug flex gap-1">
                        <span className="text-zinc-600">›</span> {r}
                      </li>
                    ))}
                  </ul>
                )}
                {latest.dispatch_result && (
                  <div className="text-[9px] font-mono text-zinc-500 border-t border-zinc-800 pt-1.5">
                    Dispatch: <span className="text-zinc-400">{latest.dispatch_result.status}</span> ·{" "}
                    {latest.dispatch_result.message}
                  </div>
                )}
              </>
            ) : (
              <div className="text-[10px] font-mono text-zinc-500">
                Noch kein Signal ausgewertet. Bewertung über{" "}
                <span className="text-zinc-400">POST /api/jev/evaluate</span> oder Jev-Bridge.
              </div>
            )}
          </div>

          {/* Kill switch */}
          <div className="rounded border border-rose-900/70 bg-rose-950/30 p-3 space-y-2">
            <div className="flex items-center gap-1.5 text-[10px] font-mono uppercase tracking-widest text-rose-400">
              <AlertOctagon className="w-3.5 h-3.5" /> Kill-Switch
            </div>

            {!killArmed && !killResult && (
              <button
                onClick={() => setKillArmed(true)}
                className="w-full py-2 rounded border border-rose-700 bg-rose-900/60 hover:bg-rose-800 text-rose-100 text-[11px] font-mono font-bold uppercase tracking-wider transition-colors"
              >
                Not-Aus vorbereiten
              </button>
            )}

            {killArmed && (
              <div className="space-y-2">
                <p className="text-[10px] font-mono text-rose-200/90 leading-relaxed">
                  Stoppt <b>alle aktiven Worker</b> und räumt Order-Queues. Ein Börsen-CancelAll wird zusätzlich an
                  Kraken dispatcht (asynchrone Bestätigung in den System-Logs).
                </p>
                <div className="flex gap-2">
                  <button
                    onClick={triggerKillSwitch}
                    disabled={killBusy}
                    className="flex-1 py-2 rounded bg-rose-600 hover:bg-rose-500 disabled:opacity-60 text-white text-[11px] font-mono font-bold uppercase"
                  >
                    {killBusy ? "Sende…" : "Wirklich auslösen"}
                  </button>
                  <button
                    onClick={() => setKillArmed(false)}
                    disabled={killBusy}
                    className="px-3 py-2 rounded border border-zinc-700 text-zinc-400 text-[11px] font-mono"
                  >
                    Abbrechen
                  </button>
                </div>
              </div>
            )}

            {killResult && (
              <div className="text-[10px] font-mono space-y-1 text-emerald-200/90 bg-emerald-950/40 border border-emerald-900/60 rounded p-2">
                <div className="font-bold uppercase text-[9px] tracking-wider text-emerald-300">
                  Server bestätigt · {killResult.stoppedCount} Worker angehalten
                </div>
                <div className="text-zinc-300/90 leading-snug">{killResult.message}</div>
                <div className="text-zinc-500">
                  Hinweis: Die Börsen-Antwort von Kraken folgt asynchron — sie wird nicht hier, sondern im
                  Event-/System-Log bestätigt.
                </div>
                <button onClick={() => setKillResult(null)} className="text-zinc-400 underline underline-offset-2">
                  Meldung schließen
                </button>
              </div>
            )}

            {killError && (
              <div className="text-[10px] font-mono text-rose-300 bg-rose-950/50 border border-rose-900 rounded p-2">
                {killError}
              </div>
            )}
          </div>
        </div>
      </div>
    </section>
  );
}
