# UI-Plan: Futures-/Perpetual-Scalping

**Status:** Vorschlag, noch nicht implementiert  
**Ziel:** Das bestehende Kraken-Runner-UI von einer allgemeinen Strategie-/Portfolioübersicht zu einem schnellen, klaren und risikobewussten Arbeitsplatz für Futures-/Perpetual-Scalping weiterentwickeln. Die Oberfläche soll Entscheidungen beschleunigen, aber keine Daten oder Ausführungsfähigkeiten vortäuschen.

## 1. Kurzbefund aus dem aktuellen UI

- `src/App.tsx` startet auf einer umfangreichen Overview mit Portfolio-, Strategie-, P&L- und Marktdaten. Die vielen Navigationspunkte machen den Weg von Marktsituation zu Position/Risiko für Scalping unnötig lang.
- `MarketPanel` zeigt OHLC-Charts und Orders, verwendet aber die allgemeinen `/api/market-data`-Ticker und Candles. Ein dedizierter Derivate-Workspace mit Perpetual-Instrument-Metadaten, Orderbuch, Trades/Tape und Funding ist nicht erkennbar.
- `KrakenLedgersPanel` ist ein Positions-Ledger, kein Echtzeit-Scalping-Terminal. Liquidationsabstand erscheint derzeit als statischer Text „Safe“.
- **Datenintegrität ist ein Vorab-Blocker:** `server.ts` berechnet bei `/api/kraken/positions/pro` für Live-Positionen aus `OpenPositions` Werte wie Markpreis und Liquidationspreis teils heuristisch; wenn keine Live-Positionen gefunden werden, liefert der Code Beispiel-Perpetual-/Margin-Positionen zurück. Das UI darf diese Beispieldaten nicht als echte Börsenpositionen darstellen. `fundingRate` ist dabei ebenfalls fest eingetragen. Vor einem Live-Scalping-UI müssen Herkunft, Aktualität und Verlässlichkeit der Daten sichtbar und verifiziert sein.
- Das globale UI fragt unter anderem im 6-Sekunden-Takt ab. Das ist für Portfolio-Monitoring geeignet, nicht als Grundlage für vermeintlich tick-nahe Orderbuch-/Ausführungsanzeigen.

## 2. Designideen auf vorhandene Backend-Funktionen abgebildet

Die Referenzen geben eine klare visuelle Richtung vor: dunkles Trading-Terminal, kompakte Status-/Kennzahlenleiste, Hauptchart, klar abgegrenzte Module und wenige Akzentfarben. Die spektakulären Grafiken werden aber nur übernommen, wenn die API die dargestellte Messgröße tatsächlich liefert. Folgende Zuordnung verhindert UI-Platzhalter, die wie Echtzeit-Marktdaten wirken:

| Idee aus den Referenzbildern | Im Repository vorhanden | UI-Umsetzung / Grenze |
|---|---|---|
| **Top-Bar mit Live-Status und Kennzahlen** | `/api/kraken/status`, `/api/logs`, `/api/dashboard/init`; M8-Telemetrie | Verbindung, Paper/Live, Statusalter, Portfolio/P&L, aktive Worker und ggf. Trades anzeigen. Sharpe-, Sortino-, Gebühren- und Session-Drawdown-KPIs nur zeigen, wenn sie aus echten, zeitlich passenden Daten berechnet werden; nicht aus Mock-Werten ergänzen. |
| **Instrument-/Ticker-Leiste** | `/api/market-data`, `/api/kraken/symbols` | Bestehende Paare/Ticker wiederverwenden, Quelle und Zeitstempel sichtbar machen. Das Symbolverzeichnis ist nicht automatisch ein Perpetual-Kontraktkatalog: Spot-Symbole nicht als Futures-Kontrakte labeln. |
| **Candlestick-Chart mit Levels und Volumen** | `MarketPanel`; `/api/backtest/ohlc` liefert Kraken-OHLC; Orders und Trades werden im `MarketPanel` dargestellt | Re-use für OHLC/Ordermarker und Candles. Endpoint/Implementierung zuerst nachweisen, dass die Candles zum gewählten Derivate-Kontrakt gehören; derzeit ist dies kein bestätigter Perpetual-Marktdatenfeed. Entry/SL/TP-Linien nur aus tatsächlichen Positionen bzw. explizit als Nutzereingabe zeigen. |
| **Orderbuch, Depth, Footprint, CVD, Heatmap** | Kein bestätigter Orderbook-/Depth-/CVD-Feed in den untersuchten UI-/Server-Routen. `/api/jev/live-state/:pair` baut MarketState; `/api/quant/market-impact/simulate` simuliert Impact | In erster Iteration **nicht als Live-Orderflow visualisieren**. Der Jev-MarketState bzw. Market-Impact-Simulator kann – mit „heuristisch/simuliert“-Label und vollständiger Herkunft – als Analyse-/Simulationselement erscheinen; er ersetzt kein echtes Orderbuch und keine historischen Footprints. |
| **Liquidity Radar / Pair Snap / Liquidity Cluster** | Keine bestätigte Liquiditätscluster- oder Scanner-API gefunden | Nicht nachbauen als vermeintliche Live-Liquidität. Später nur mit definiertem Scan-Endpunkt, Messmethode, Zeitstempel und Datenabdeckung; bis dahin eine schlichte Watchlist aus vorhandenen Tickern verwenden. |
| **Signal-Konfidenz / Probability Ridge / Regime** | `/api/jev/evaluate`, `/api/jev/history`, `/api/quant/dfa/hurst`, `/api/quant/regime/ampel` | Jev-Signal samt `source` (OpenRouter oder lokaler Fastpath), Zeit und Gating-Gründen als Signal-Karte zeigen. Keine hübsche Wahrscheinlichkeitskurve aus einem einzelnen Score ableiten. Regime-/Hurst-Werte nur mit Ergebnis, Qualität und Zeitstempel anzeigen. |
| **Risk-/Execution-Gates und Kill-Switch** | `/api/quant/m8-engine/live-telemetry` + SSE `/api/quant/m8-engine/stream`, `/api/quant/m8-engine/reevaluate`, `/api/quant/execution/m8-judge`, `/api/emergency/cancel-all` | M8-Status, Gate-Namen, Grund, Messwert und Schwelle sind ein guter Kandidat für die zentrale „Risk & System“-Karte. `cancel-all` nur als bestätigte Aktion mit Serverantwort; prüfen, ob es offene Börsenorders tatsächlich storniert, bevor es „Exchange cancel all“ heißt. |
| **Positionen, Hebel, Margin, Liquidation und Funding** | `/api/kraken/positions/pro`, `/api/kraken/ledgers` | Vorhandene Ledger-Ansicht kann visuell verdichtet/reused werden. Live-Endpoint nutzt derzeit Kraken `OpenPositions` (Margin) und berechnet Teile des Mark-/Liquidationswerts heuristisch; bei leerer Live-Position liefert er Paper-Beispielpositionen, und Funding ist fest belegt. Daher derzeit keine verlässliche Perpetual-Live-Positionskarte. P0-Datenkorrektur ist Voraussetzung. |
| **Orderticket / Buy-Sell-Aktionen** | `/api/strategy/execute-trade` handelt über eine Strategie bzw. `manual`; `/api/jev/dispatch` dispatcht ein Signal an den Kraken-CLI-Agenten; `/api/emergency/cancel-all` | Vorhanden ist kein vollständiger, nachgewiesener Perpetual-Order-Lifecycle für frei konfigurierbare Limit-/Stop-/Post-only-/Reduce-only-Orders. UI zunächst als Paper-/Signal-Workflow ausführen. Kein Futures-Ticket mit nicht unterstützten Ordertypen vortäuschen. |
| **P&L, Equity Curve, Backtest und Heatmap** | `/api/logs`, `/api/pnl/history/:strategyId`, `/api/pnl/daily/:strategyId`, `/api/backtest/*`; `MetricsPanel`, `CalendarHeatmap`, Backtest-Panels | Bestehende P&L-/Backtest-Komponenten in die getrennte Analytics-Ansicht legen. Echte Resultate, Strategie, Zeitraum und Kostenannahmen ausweisen. Die Bilder zeigen teilweise fiktive Performance-Werte; diese nicht übernehmen. |

### Konsequenz für das erste Design

Die Startansicht sollte sich an der letzten Referenz orientieren (klare Navigation, Top-Status/KPIs, Hauptchart, rechte Informationsspalte, darunter Ausführung und Risiko), aber statt nicht belegter Radar-/Footprint-Visualisierungen zunächst vorhandene **M8 Gates, Jev-Signalstatus, OHLC/Trades und Datenqualität** zeigen. Die ältere, sehr dichte Kachelwand ist als Inspiration für Farbsprache und Informationshierarchie brauchbar, nicht als Ziel für die Menge an gleichzeitig sichtbaren Widgets.

**Designstatus nach Backend-Reife:**
- **Grün – direkt verdichten/reusen:** System-/Paper-Live-Status, vorhandene Ticker, Strategie-/Orderlogs, OHLC-Historie (mit Marktart-Hinweis), M8 Gates/SSE, Jev Signalhistorie, Backtest/Portfolio-Analytics.
- **Gelb – erst Quelle/Qualität klären:** Live-Ticker-Frequenz, OHLC-Marktart für Perpetuals, Jev-Microstructure-Felder, Kraken Pro-/Margin-Ledger, alle Live-P&L- und Exposure-Kennzahlen.
- **Rot – aktuell nicht als Live-Funktion designen:** echtes Futures-Orderbuch/Depth, Footprint/CVD/Heatmap, Liquiditätscluster-Scan, Perpetual-Fundingfeed, authentischer Liquidationspreis und generisches Futures-Orderticket.

## 3. Micro-UI-Features, die unnötige Backend-Last vermeiden

Die Scalping-Ansicht soll schnell wirken, ohne jeden visuellen Tick mit zusätzlichem Serververkehr zu erkaufen. Wichtig ist die Trennung: Client-seitige Filter/Memoisierung senken Renderingkosten; weniger oder gebündelte Requests senken Backend-Last. Für echte hohe Marktdatenfrequenz braucht es einen passenden Stream, nicht immer aggressiveres REST-Polling.

### Geplante UI-Microfeatures

- **Lazy-Load pro Arbeitsbereich:** Orderbuch-/Scalping-Daten, Ledger und Analyse werden erst beim Öffnen der jeweiligen Ansicht geladen. Ein nicht sichtbarer Bereich hält keine eigenen Poller oder SSE-Verbindungen offen.
- **Eine Datenquelle pro Ressource:** App-Shell und Panels konsumieren einen gemeinsamen Client-Cache/Query-Layer. Keine separaten parallelen Requests derselben Positionen/Statusdaten, wenn zwei Widgets dieselbe Quelle verwenden.
- **Deduping und In-flight Coalescing:** mehrere Komponenten, die gleichzeitig dieselbe URL benötigen, teilen ein laufendes Promise/Resultat; schnelles Pair-/Tab-Wechseln bricht alte Requests ab.
- **Sinnvolle Aktualisierungsprofile:** Status/Wallets/Positionen langsamer (z. B. beim Öffnen, danach etwa 15–30 s und manuell), historische OHLC nur bei Pair-/Intervallwechsel, M8 per bestehendem Stream nur wenn sichtbar. Konkrete Intervalle nach tatsächlichem Datenalter/Rate-Limit festlegen, nicht als Latenzversprechen ausgeben.
- **Visibility- und Fokusregel:** beim Hintergrundtab pausieren; beim Zurückkehren genau ein Revalidate statt mehrere sofortige Interval-Polls. Backoff mit Jitter bei Fehlern/429 und keine Request-Schleifen während Offline-Zustand.
- **Stale-while-revalidate mit Quelle/Alter:** letzte Antwort weiter anzeigen, aber stale sichtbar markieren; ein Update beim Fokus statt permanenter Neuabfrage. Kritische Live-Aktionen bleiben bei stale Daten gesperrt.
- **Lokale UI-Interaktion:** Suche, Sortierung, Filter, Instrument-Favoriten und Tabellen-Tabs aus bereits geladenen Daten lokal berechnen. Tippen in Symbolsuche debounce (ca. 250–350 ms), nicht je Tastendruck den Server abfragen.
- **Selektive Aktualisierung:** KPI-Zahlen und Preisbadges nur aktualisieren, wenn der relevante Wert sich geändert hat; Charts/Listen memoisiert und nur mit begrenztem sichtbarem Verlauf rendern. Alte Logs/Trades virtualisieren statt immer größere DOM-Listen zu bauen.
- **Expliziter Refresh statt Dauerpolling für seltene Aktionen:** Ledger-Sync, Backtest, M8-Neubewertung und Signalbewertung werden nur nach Nutzeraktion ausgelöst; keine automatische Wiederholung bei Fehlern.

### Konkrete Lastquellen im aktuellen Frontend

- `src/App.tsx` fragt Ticker, Logs/Metrics, Queue-Matrices und Kraken-Status gemeinsam alle 6 Sekunden ab, unabhängig davon, ob die jeweilige Seite gerade im Vordergrund ist.
- `MetricsPanel` lädt Pro-Positionen alle 10 Sekunden; `WalletsPanel` lädt Ledger alle 5 Sekunden, `KrakenLedgersPanel` alle 12 Sekunden. Diese Frequenzen sollten dem aktiven Use-Case entsprechen und identische Ledgerdaten möglichst teilen.
- `ExecutionRiskPanel` öffnet den M8-SSE-Stream; der Server sendet aktuell alle 1,5 Sekunden. Im Frontend hängt das Stream-Effect von `lastHeartbeatTime` ab, das bei jeder Nachricht aktualisiert wird. Dadurch wird der Effect inklusive EventSource/Watchdog laufend neu aufgebaut. **Das zuerst beheben:** stabile Stream-Lebensdauer, Heartbeat in `ref` statt als Effect-Dependency, genau ein REST-Fallback nur bei stale/abgebrochenem Stream.
- `/api/kraken/ledgers` ist eine kombinierte, potenziell teure Quelle; unnötige 5-Sekunden-Abfragen und gleichzeitige Ledger-Poller vermeiden.

### Stufenweise Umsetzung

1. **Frontend-only Quick Wins:** Poller nur im aktiven Tab starten, bestehende Intervalle zusammenführen, Heartbeat-Effect fixen, Promise-Deduping/Abbruch, lokale Filter und Debounce, sichtbare Stale-Anzeige. Keine Änderung am Handelsverhalten.
2. **Client-Cache:** zentraler Cache mit Key (Ressource + Pair + Modus), Aktualisierungsprofil je Datenklasse, Stale-Time, Fokus-Revalidate und Fehler-Backoff; manuelles Refresh respektiert Cache- und Rate-Limit-Regeln.
3. **Gezielte Backend-Entlastung:** einen Dashboard-Read-Endpunkt für kompatible Status-/Metrikdaten erwägen, damit identische Daten gemeinsam gelesen/berechnet werden; ETag/`If-None-Match` oder `updatedAt`-basierte unveränderte Antworten, serverseitiges kurzes Cachefenster für teure Ledgerabfragen sowie abonnenten-/sichtbarkeitsgerechte SSE-Frequenz. Keine Live-Handelsdaten künstlich cachen, wenn das eine falsche Frische suggeriert.
4. **Messung:** vor/nach Änderungen Requests pro Minute je Endpoint und Nutzeransicht, doppelte/in-flight Requests, SSE-Verbindungen, p50/p95 API-Latenz, 429-/Timeout-Rate und Rendering-/Long-Task-Zeit vergleichen. Ziel: weniger doppelte Requests und Berechnungen ohne erhöhte Datenalterung oder verschlechterte Sicherheit.

## 4. UX-Zielbild

Eine optionale **Scalping-Ansicht** als eigener, fokussierter Arbeitsbereich; bestehende Overview, Strategie- und Analyseansichten bleiben erhalten. Der Workspace priorisiert in dieser Reihenfolge:

1. **Kann ich den angezeigten Daten vertrauen?** Verbindung, Modus (Paper/Live), Quelle und Alter.
2. **Was passiert im gewählten Kontrakt?** Preis, Spread, Tiefe, letzte Trades, kurzfristiger Chart.
3. **Was kostet und riskiert der Trade?** Ordergröße, Gebühren, Slippage, Hebel, Margin, Stop-Risiko und Liquidationsabstand.
4. **Was ist bereits offen oder wird ausgeführt?** Positionen, offene Orders, letzte Fills und P&L.
5. **Kann ich sicher handeln oder muss ich pausieren?** Klare Risk-Gates, Kill-Switch und Schutz vor Fehlklicks.

### Desktop-Anordnung (dicht, aber priorisiert)

- **Kompakte Statusleiste oben:** Börse/Derivate-Verbindung, Paper/Live deutlich getrennt, Datenalter, Latenz, globaler Halt/Resume-Status.
- **Instrumentkopf:** Kontrakt, Quote-Währung, Tick-/Lot-Schritt, Mark-/Index-/Lastpreis, Spread in Ticks und Bps, 24h-Änderung, Funding-Satz und Zeit bis Funding (nur wenn echte Quelle verfügbar).
- **Hauptbereich:** Chart mit wählbaren 1s/5s/15s/1m/5m-Intervallen (nur für verfügbare Daten), Ausführungsmarker und optionalen VWAP/EMA/Volumen-Indikatoren; daneben Orderbuch und Trade-Tape.
- **Orderticket:** Limit/Market/Stop, Buy/Sell, Menge in Kontrakten und Notional, Hebel/Margin-Ansicht, Reduce-only und Post-only als explizite Optionen, Stop-Loss/Take-Profit sowie Gebühren-/Slippage-Schätzung. **Kein** voreingestelltes aggressives Leverage.
- **Untere Arbeitsleiste:** offene Orders, Positionen und jüngste Fills. Pro Position Entry, Markpreis, unrealisiertes P&L, realisierte Gebühren/Funding, Margin-Modus und verifizierter Liquidationspreis/-abstand.
- **Risikokarte:** maximales Risiko pro Trade und pro Sitzung, Tagesverlust-/Drawdown-Limit, verfügbare Margin, effektiver Hebel und Status der Ausführungsgates.

### Responsive und Bedienbarkeit

- Auf kleineren Displays werden Chart, Orderticket und Positionen als priorisierte Tabs statt als unlesbare Mini-Spalten gezeigt.
- Tastaturkürzel nur optional und konfigurierbar; keine Shortcuts, die ungefragt Live-Orders absenden.
- Kontrast, Statusfarben plus Text/Icon, Fokuszustände und reduzierte Animationen; kritische Zustände dürfen nicht nur durch Farbe signalisiert werden.
- Live-Aufträge benötigen eine eindeutige Live-Kennzeichnung und bei riskanten Änderungen eine Bestätigung mit Instrument, Richtung, Menge und maximalem Verlust.

## 5. Umsetzung in Phasen

### Phase 0 — Daten- und Sicherheits-Gate (P0, vor jeder Live-UI)

1. Kraken-Produktumfang verifizieren: Welche Futures-/Perpetual-Produkte, Endpunkte und Orderaktionen sind mit den vorhandenen Zugangsdaten tatsächlich verfügbar? Spot-Margin ist nicht gleich Perpetual.
2. Beispiel-/Fallback-Positionen aus Live-Antworten entfernen oder ausschließlich als explizit markierte Demo-Fixtures in Paper/Demo bereitstellen.
3. Keine abgeleiteten Schätzwerte als Börsenfakten ausgeben: Liquidationspreis, Funding, Mark-/Indexpreis, Margin und Gebühren müssen aus einer passenden, dokumentierten Quelle stammen. Unbekannte Werte als „nicht verfügbar“ anzeigen.
4. API-Antworten um klare Metadaten ergänzen: `mode`, `source`, `receivedAt`, `exchangeTimestamp`, `isStale`, `isSynthetic`/`dataQuality`, Fehlerstatus und unterstützte Fähigkeiten. Frontend soll stale/error/unsupported unterscheiden.
5. Live-Ausführung serverseitig absichern: maximale Ordergröße und Hebel, erlaubte Instrumente, Reduce-only-Schließung, Schutz vor doppelter Order, Kill-Switch und Reconciliation. UI-Checks sind keine Sicherheitsgrenze.

**Abnahme:** Im Live-Modus werden weder Beispielpositionen noch angenommene Funding-/Liquidationsdaten als echt angezeigt; Datenlücken und veraltete Daten sperren riskante Aktionen sichtbar.

### Phase 1 — Scalping-Workspace im Paper-Modus (P1)

1. Neue Scalping-Route/Ansicht hinzufügen und aus der Header-Navigation direkt erreichbar machen; den bestehenden Overview nicht überladen.
2. Bestehende `MarketPanel`-Chartlogik wiederverwenden, aber Instrument, Zeitfenster und Datenquelle explizit an Derivate-Marktdaten koppeln.
3. Neue kleine Komponenten mit klaren Zuständigkeiten vorsehen, z. B. `ScalpingWorkspace`, `DerivativesMarketHeader`, `OrderBookPanel`, `TradeTape`, `ScalpOrderTicket`, `OpenPositionsPanel` und `RiskSummary`.
4. Paper-Orderticket mit Ordervorschau und simulierter Ausführung bauen. Paper- und Live-Daten nie in derselben Anzeige ohne eindeutige Kennzeichnung vermischen.
5. Status-/Datenalteranzeige in allen Marktdatenkomponenten einheitlich machen; bei Verbindungsabbruch letzte Werte als veraltet markieren statt sie als aktuell erscheinen zu lassen.

**Abnahme:** Ein Nutzer kann Instrument und Richtung wählen, Preis-/Spread-Informationen prüfen, ein Paper-Ticket konfigurieren und die simulierte Order samt Position nachvollziehen. Keine Live-Order ist aus dieser Phase möglich.

### Phase 2 — Risiko- und Ausführungsqualität (P1/P2)

1. Vor Orderfreigabe eine verständliche Vorschau: Notional, geschätzte Gebühren/Slippage, initiale Margin, Stop-Abstand und Verlust am Stop.
2. Risiko- und Sessionlimits serverseitig erzwingen; UI zeigt je Gate „bestanden/gesperrt“ mit Grund und Schwellenwert.
3. Positionsanzeige um tatsächliche, quellengestützte Entry-/Mark-/Liquidationsdaten und Gebühren/Funding erweitern. Liquidationsnähe quantitativ darstellen, nicht pauschal „Safe“.
4. Orderzustände robust abbilden: geplant, gesendet, angenommen, teilweise ausgeführt, ausgeführt, storniert, fehlgeschlagen; Reconciliation-Abweichungen priorisiert alarmieren.
5. Paper-Scalping mit realistischen Gebühren, Spread und konfigurierbarem Slippage abgleichen; P&L nach Kosten darstellen.

**Abnahme:** Ordervorschau und Positions-P&L verwenden konsistente Einheiten und erklären Annahmen; Limitüberschreitungen werden vor Orderannahme geblockt und serverseitig getestet.

### Phase 3 — Live im eng begrenzten Rollout (P2, nur nach Freigabe)

1. Live-Modus standardmäßig aus; separater Aktivierungsschritt mit sichtbarer Umgebung, Kontostatus und Bestätigung.
2. Zunächst nur wenige verifizierte Instrumente, niedrige konfigurierbare Maximalgröße und Hebel, keine unbeaufsichtigte Aktivierung.
3. Live-Daten und private Kontodaten nur über tatsächlich unterstützte Kraken-Schnittstellen; Polling/SSE/WebSocket-Frequenz entsprechend dokumentierter Rate Limits und tatsächlicher Latenz wählen.
4. Kill-Switch jederzeit erreichbar; Schließen/Reduce-only muss auch bei eingeschränkter Verbindung klar behandelt werden. Keine Behauptung, dass ein UI-Klick eine Börsenaktion ausgeführt hat, bevor der Server/Börsenstatus bestätigt.
5. Audit-Log für Orderabsicht, Serverentscheidung, Börsenantwort, Fill und Nutzeraktion; im UI Rückmeldung und Korrelations-ID anzeigen.

**Abnahme:** Fehler, Latenz, Teilausführungen und stale Data wurden im Paper-/Testsystem und kontrollierten Live-Test validiert; Kill-Switch und Reconciliation wurden nachweislich geprüft.

### Phase 4 — Feinschliff und kontinuierliche Verbesserung (P3)

- Profile für Chartlayout, Shortcuts und Risikoparameter; keine stillen Änderungen von Sicherheitslimits.
- Performance prüfen: Chart-Updates entkoppeln, unnötige App-weite Re-Renders vermeiden, Hintergrundtab-Verhalten berücksichtigen.
- Nutzertests mit typischen Aufgaben (Instrument finden, Spread beurteilen, Risiko prüfen, Paper-Order platzieren, Position schließen).
- Kennzahlen nach Kosten: Fill-Rate, durchschnittliche Slippage, Gebühren, Latenz bis Bestätigung, Anteil abgelehnter Orders, Fehler-/Reconciliationrate. UI-Optimierung nicht allein auf höhere Orderfrequenz ausrichten.

## 6. Datenvertrag, den der Workspace benötigt

Für jedes Derivate-Instrument: eindeutige Contract-ID, Basis/Quote/Settlement, Kontrakttyp, Tick-/Lot-Schritt, Mindestnotional, erlaubte Ordertypen, Gebührenmodell und unterstützte Margin-Modi.

Für Marktdaten: Bid/Ask und Größen/Tiefe, Trades mit Börsenzeit, Candle-Intervall, Mark-/Index-/Lastpreis getrennt, Funding-Satz samt nächstem Funding-Zeitpunkt, Sequenz-/Zeitstempel und Datenalter. Jeder Wert trägt Quelle und Qualitätsstatus.

Für Orders/Positionen: Order-ID/Client-ID, Status/Fills, Side, Menge, Preis, Reduce-only/Post-only, Entry/Mark, Notional, Margin/Leverage-Modus, realisierte/unrealisierte P&L, Gebühren/Funding und authentischer Liquidationspreis, sofern die Börse diesen liefert.

## 7. Qualitäts- und Sicherheitskriterien

- Keine Demo-/Paper-Daten wirken wie Live-Daten; keine synthetische Position wird in einem Live-Ledger angezeigt.
- Fehlende, stale oder widersprüchliche Daten werden sichtbar; Live-Orderaktionen werden bei kritischen Datenlücken blockiert.
- Preis-, Menge-, Notional-, P&L- und Gebührenrechnungen werden mit festen Testfällen geprüft, inklusive Long/Short, Teilfills, Kontraktmultiplikator und Rundung auf Tick/Lot-Schritt.
- Accessibility: vollständige Tastaturbedienung, sichtbarer Fokus, verständliche Fehlermeldungen und Farbkontrast.
- Mobile Layouts bleiben sicher bedienbar, ohne dass kritische Bestätigungsschritte abgeschnitten werden.
- Der UI-Plan optimiert Geschwindigkeit der Informationsaufnahme und Ausführungsqualität, nicht Hebel, Risikoappetit oder Handelsfrequenz.

## 8. Empfohlene Reihenfolge

**P0:** Datenwahrheit und Derivate-Fähigkeiten klären → **P1:** Paper-Scalping-Workspace → **P1/P2:** Risiko-, Order- und Positionsfluss → **P2:** kontrollierter Live-Rollout → **P3:** Layout-/Performance-Optimierung.

Der wichtigste Startpunkt ist damit nicht ein neues Chart-Design, sondern die saubere Trennung von Spot-Margin, Perpetual-Demo und echten Live-Derivatedaten. Erst danach lohnt sich die Optimierung des schnellen Order-Workflows.
