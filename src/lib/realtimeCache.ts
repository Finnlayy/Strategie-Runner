// Shared client-side resource cache (UI plan §3 "Micro-UI-Features").
//
// Goals:
//  - One data source per resource: multiple components requesting the same URL share a
//    single in-flight request and a single stored result (dedupe / in-flight coalescing).
//  - Sensible update profiles: polling intervals are declared per resource; resources with
//    intervalMs = 0 only revalidate on mount/focus when stale.
//  - Visibility & focus rules: timers only run while the document is visible; on returning
//    to the tab exactly one revalidate pass runs (not one per interval poll).
//  - Stale-while-revalidate: the last response stays available and is marked with its age;
//    failures back off exponentially with jitter instead of looping.

import { useCallback, useEffect, useRef, useState } from "react";

export interface CacheSnapshot<T> {
  data: T | null;
  /** epoch ms of the last successful fetch; 0 = never fetched */
  fetchedAt: number;
  /** true when the last fetch attempt failed (stale data may still be present) */
  error: boolean;
  /** consecutive failures — used for backoff */
  failures: number;
  /** increments on every state change; snapshots are rebuilt only then */
  version: number;
}

export interface CacheOptions {
  /** polling interval in ms; 0 (default) = no auto polling (manual/focus revalidation only) */
  intervalMs?: number;
  /** age after which data counts as stale; defaults to max(intervalMs * 2, 30s) */
  staleMs?: number;
  /** per-request timeout, default 5s */
  timeoutMs?: number;
  /** when false the hook keeps its subscription dormant (no fetches) */
  enabled?: boolean;
}

interface CacheEntry {
  key: string;
  url: string;
  data: unknown;
  fetchedAt: number;
  error: boolean;
  failures: number;
  version: number;
  inflight: Promise<unknown> | null;
  listeners: Set<() => void>;
  timer: ReturnType<typeof setTimeout> | null;
  intervalMs: number;
  staleMs: number;
  timeoutMs: number;
  refCount: number;
  snapshot: CacheSnapshot<unknown>;
}

const store = new Map<string, CacheEntry>();

function rebuildSnapshot(entry: CacheEntry) {
  entry.snapshot = {
    data: entry.data as unknown,
    fetchedAt: entry.fetchedAt,
    error: entry.error,
    failures: entry.failures,
    version: entry.version
  };
}

function notify(entry: CacheEntry) {
  entry.version += 1;
  rebuildSnapshot(entry);
  entry.listeners.forEach((cb) => {
    try {
      cb();
    } catch (err) {
      console.error("Cache listener error:", err);
    }
  });
}

async function loadEntry(entry: CacheEntry): Promise<unknown> {
  if (entry.inflight) return entry.inflight;

  const promise = (async () => {
    try {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), entry.timeoutMs);
      try {
        const res = await fetch(entry.url, { signal: controller.signal });
        if (!res.ok) throw new Error(`HTTP ${res.status}`);
        const text = await res.text();
        if (!text || text.trim().startsWith("<")) throw new Error("non-JSON response");
        entry.data = JSON.parse(text);
        entry.fetchedAt = Date.now();
        entry.error = false;
        entry.failures = 0;
      } finally {
        clearTimeout(timer);
      }
    } catch {
      // Keep the previous payload (stale-while-revalidate) but record the failure.
      entry.error = true;
      entry.failures += 1;
    } finally {
      entry.inflight = null;
      notify(entry);
      armTimer(entry);
    }
    return entry.data;
  })();

  entry.inflight = promise;
  return promise;
}

function backoffDelay(entry: CacheEntry): number {
  const factor = Math.min(Math.pow(2, entry.failures), 8);
  const jitter = Math.random() * entry.intervalMs * 0.3;
  return entry.intervalMs * factor + jitter;
}

function armTimer(entry: CacheEntry) {
  if (entry.timer) {
    clearTimeout(entry.timer);
    entry.timer = null;
  }
  if (entry.refCount <= 0 || entry.intervalMs <= 0) return;
  if (typeof document !== "undefined" && document.visibilityState === "hidden") return;

  entry.timer = setTimeout(() => {
    entry.timer = null;
    void loadEntry(entry);
  }, backoffDelay(entry));
}

function ensureEntry(key: string, url: string, opts: Required<Pick<CacheOptions, "intervalMs" | "staleMs" | "timeoutMs">>): CacheEntry {
  let entry = store.get(key);
  if (!entry) {
    entry = {
      key,
      url,
      data: null,
      fetchedAt: 0,
      error: false,
      failures: 0,
      version: 0,
      inflight: null,
      listeners: new Set(),
      timer: null,
      intervalMs: opts.intervalMs,
      staleMs: opts.staleMs,
      timeoutMs: opts.timeoutMs,
      refCount: 0,
      snapshot: { data: null, fetchedAt: 0, error: false, failures: 0, version: 0 }
    };
    store.set(key, entry);
  } else {
    // Latest configuration wins (pair/tab switches update url + cadence).
    entry.url = url;
    entry.intervalMs = opts.intervalMs;
    entry.staleMs = opts.staleMs;
    entry.timeoutMs = opts.timeoutMs;
  }
  return entry;
}

function subscribe(entry: CacheEntry, cb: () => void): () => void {
  entry.listeners.add(cb);
  entry.refCount += 1;
  return () => {
    entry.listeners.delete(cb);
    entry.refCount = Math.max(0, entry.refCount - 1);
    if (entry.refCount === 0 && entry.timer) {
      clearTimeout(entry.timer);
      entry.timer = null;
    }
  };
}

// ---------------------------------------------------------------------------
// Visibility / focus: exactly one revalidate pass when the user returns.
// ---------------------------------------------------------------------------
let visibilityBound = false;
let focusDebounce: ReturnType<typeof setTimeout> | null = null;

function revalidateVisibleEntries() {
  const now = Date.now();
  store.forEach((entry) => {
    if (entry.refCount <= 0) return;
    if (now - entry.fetchedAt >= entry.staleMs || entry.failures > 0) {
      void loadEntry(entry);
    } else {
      armTimer(entry);
    }
  });
}

function bindVisibilityHandlers() {
  if (visibilityBound || typeof document === "undefined") return;
  visibilityBound = true;

  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "visible") revalidateVisibleEntries();
  });
  window.addEventListener("focus", () => {
    if (focusDebounce) clearTimeout(focusDebounce);
    focusDebounce = setTimeout(() => {
      focusDebounce = null;
      if (typeof document === "undefined" || document.visibilityState === "visible") {
        revalidateVisibleEntries();
      }
    }, 400);
  });
}

// ---------------------------------------------------------------------------
// Imperative API (used by the app shell so shell + panels share one source)
// ---------------------------------------------------------------------------

/** Fetch through the shared cache: deduplicates concurrent calls and skips
 *  requests while the cached value is fresher than staleMs. */
export async function fetchCached<T>(key: string, url: string, opts?: CacheOptions): Promise<T | null> {
  bindVisibilityHandlers();
  const intervalMs = opts?.intervalMs ?? 0;
  const staleMs = opts?.staleMs ?? Math.max(intervalMs > 0 ? intervalMs * 2 : 30000, 5000);
  const timeoutMs = opts?.timeoutMs ?? 5000;
  const entry = ensureEntry(key, url, { intervalMs, staleMs, timeoutMs });

  const now = Date.now();
  if (entry.data !== null && now - entry.fetchedAt < staleMs) {
    return entry.data as T;
  }
  await loadEntry(entry);
  return entry.data as T;
}

/** Synchronous read of the last cached payload (may be null). */
export function getCachedData<T>(key: string): T | null {
  const entry = store.get(key);
  return entry ? ((entry.data as T) ?? null) : null;
}

/** Mark cached resources as stale and re-fetch the ones currently in use. */
export function invalidateCache(...keys: string[]) {
  keys.forEach((key) => {
    const entry = store.get(key);
    if (!entry) return;
    entry.fetchedAt = 0;
    if (entry.refCount > 0) void loadEntry(entry);
  });
}

// ---------------------------------------------------------------------------
// React binding
// ---------------------------------------------------------------------------

export interface CachedResource<T> extends CacheSnapshot<T> {
  /** age of the current payload in ms (Infinity when never fetched) */
  ageMs: number;
  /** true when the payload exists but is older than staleMs (or the last fetch failed) */
  isStale: boolean;
  refresh: () => void;
}

/**
 * Subscribe to a cached JSON resource. The resource is loaded on mount when missing
 * or stale, polled only while at least one component is mounted AND the tab is visible,
 * and backoff is applied automatically after failures.
 */
export function useCachedJson<T>(key: string, url: string, opts?: CacheOptions): CachedResource<T> {
  const enabled = opts?.enabled !== false;
  const intervalMs = opts?.intervalMs ?? 0;
  const timeoutMs = opts?.timeoutMs ?? 5000;
  const staleMs = opts?.staleMs ?? Math.max(intervalMs > 0 ? intervalMs * 2 : 30000, 5000);
  const [, setTick] = useState(0);

  useEffect(() => {
    bindVisibilityHandlers();
    if (!enabled) return;
    const entry = ensureEntry(key, url, { intervalMs, staleMs, timeoutMs });
    const unsub = subscribe(entry, () => setTick((t) => t + 1));

    if (entry.data === null || Date.now() - entry.fetchedAt >= entry.staleMs) {
      void loadEntry(entry);
    } else {
      armTimer(entry);
    }
    return unsub;
  }, [key, url, enabled, intervalMs, staleMs, timeoutMs]);

  const refresh = useCallback(() => {
    const entry = store.get(key);
    if (entry) void loadEntry(entry);
  }, [key]);

  const entry = store.get(key);
  const now = Date.now();
  if (!entry) {
    return { data: null, fetchedAt: 0, error: false, failures: 0, version: 0, ageMs: Infinity, isStale: true, refresh };
  }
  const ageMs = entry.fetchedAt > 0 ? Math.max(0, now - entry.fetchedAt) : Infinity;
  return {
    ...(entry.snapshot as CacheSnapshot<T>),
    ageMs,
    isStale: ageMs >= staleMs || (entry.error && entry.data !== null),
    refresh
  };
}
