import { useEffect, useState } from "react";

interface DataFreshnessBadgeProps {
  /** epoch ms of the last successful fetch; 0 = never */
  fetchedAt: number;
  /** age threshold in ms after which data counts as stale */
  staleMs: number;
  /** short provenance label, e.g. "Kraken Ticker" */
  source?: string;
  /** force the stale state (e.g. upstream error) */
  forceStale?: boolean;
  className?: string;
}

function formatAge(ageMs: number): string {
  if (!Number.isFinite(ageMs)) return "nie geladen";
  const s = Math.floor(ageMs / 1000);
  if (s < 60) return `vor ${s}s`;
  const m = Math.floor(s / 60);
  if (m < 60) return `vor ${m}m`;
  return `vor ${Math.floor(m / 60)}h`;
}

/**
 * Uniform "source + age + stale" marker for every market-data component
 * (UI plan Phase 1.5: one consistent data-age display).
 */
export default function DataFreshnessBadge({
  fetchedAt,
  staleMs,
  source,
  forceStale = false,
  className = ""
}: DataFreshnessBadgeProps) {
  const [now, setNow] = useState(() => Date.now());

  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(t);
  }, []);

  const ageMs = fetchedAt > 0 ? Math.max(0, now - fetchedAt) : Infinity;
  const isStale = forceStale || ageMs >= staleMs;
  const isAging = !isStale && ageMs >= staleMs * 0.5;

  const tone = isStale
    ? "bg-rose-950/70 text-rose-300 border-rose-800/70"
    : isAging
      ? "bg-amber-950/70 text-amber-300 border-amber-800/70"
      : "bg-emerald-950/70 text-emerald-300 border-emerald-800/70";

  return (
    <span
      className={`inline-flex items-center gap-1.5 px-1.5 py-0.5 rounded border font-mono text-[9px] font-bold uppercase tracking-wider ${tone} ${className}`}
      title={source ? `Datenquelle: ${source}` : undefined}
    >
      <span className={`w-1.5 h-1.5 rounded-full ${isStale ? "bg-rose-400" : isAging ? "bg-amber-400" : "bg-emerald-400"}`} />
      {isStale ? "Veraltet" : formatAge(ageMs)}
      {source ? <span className="font-medium opacity-70 normal-case">· {source}</span> : null}
    </span>
  );
}
