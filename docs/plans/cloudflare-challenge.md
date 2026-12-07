# Plan: Cloudflare- und Captcha-Seiten bei Extension-Quellen

Stand: 7. Dezember 2026. Nur Plan, noch nichts umgesetzt.

## Ausgangslage (geprüft im Code)

- Der Host-Transport (`ProductionExtensionHttpTransport`) gibt bei jedem Status außerhalb von 2xx nur
  `TRANSPORT_FAILURE` mit dem Statuscode zurück. Der Body wird verworfen, die Extension sieht ihn nicht.
- Das Ledger (`FileExtensionNetworkLedger`) behandelt 403 und 503 wie jeden Fehler: Backoff 30 min, verdoppelt bis
  6 h, aber nur auf der URL, nicht auf dem Host. Ein Challenge auf dem ganzen Host wird so pro URL neu "entdeckt".
- Der Alt-Parser (`AniWorldParser`, `AniWorldEvidenceParser`) erkennt Challenge-Seiten an Wörtern wie
  `cloudflare` und `captcha` und meldet sie als blockiert. Der Extension-Pfad hat das nicht, weil er den Body
  nie bekommt.
- Es gibt keine Cookies, keine Credentials und keinen geteilten Client. Das ist gewollt und bleibt die Grundlage.
- Gemessen am 7. Dezember 2026: aniworld.to liegt derzeit hinter ddos-guard (Header `server: ddos-guard`), nicht
  hinter Cloudflare. Die Erkennung muss also beide Anbieter kennen; Wörter wie `cloudflare` allein reichen nicht.

## Ziel

1. Eine Challenge wird sicher erkannt und klar angezeigt ("Quelle verlangt eine Prüfung"), statt als stummer
   Fehler im Debug-Block.
2. Keine Daten gehen verloren: zuletzt gültige Daten bleiben sichtbar, fällige Ziele bleiben fällig.
3. Kein Hämmern: eine Challenge setzt eine Host-Pause, nicht 22 einzelne URL-Fehlschläge.
4. Optional, nur auf Wunsch des Nutzers: die Prüfung im App-Browser selbst lösen und das Ergebnis eng begrenzt
   weiterverwenden.
5. Nichts davon umgeht eine Prüfung automatisch. Kein Captcha-Solver, kein Fremddienst, kein Fingerprint-Spoofing.

## Schritt 1: Erkennen (klein, sicher, zuerst)

Im Transport, bevor der Body verworfen wird, für Status 403, 429, 503 und auch 200:

- Header: `cf-mitigated: challenge` (verlässlichstes Signal), `server: cloudflare` zusammen mit 403/503,
  `cf-ray` vorhanden.
- Body (nur die ersten 16 KiB, nur bei `text/html`): Marker wie `challenge-platform`, `cf-chl-`,
  `__cf_chl_`, `<title>Just a moment...</title>`, `turnstile`, `captcha`.
- Ergebnis als neuer Outcome `CHALLENGE` (Ledger) und neuer Response-Status `CHALLENGE_REQUIRED` (an den
  Koordinator, nicht an die Extension; die Extension bekommt wie heute `TRANSPORT_FAILURE`, damit das WASM-ABI
  gleich bleibt).
- Tests: Fixtures für die drei bekannten Formen (403 mit `cf-mitigated`, 503 "Just a moment", 200 mit
  Turnstile-Seite) plus Gegenproben (normale 403 ohne Marker, normale Seite, die das Wort "captcha" im Text hat).

## Schritt 2: Reagieren ohne Datenverlust

- Ledger: `CHALLENGE` setzt eine Cooldown-Zeile auf dem Host-Schlüssel (wie 429), Start 15 min, verdoppelt bis 6 h.
  Damit stoppt ein Lauf nach dem ersten Treffer statt jede URL einzeln zu probieren.
- Koordinator: Anfragen, die wegen der Host-Pause nicht laufen, gelten als `DEFERRED`, nicht als `FAILED`. Die
  Frische-Zeilen (`ExtensionFreshnessKeys`) werden nicht gesetzt, also bleibt alles fällig.
- Bestehende Beobachtungen werden nicht gelöscht oder abgewertet. Die Anzeige nutzt weiter den letzten
  erfolgreichen Stand, mit Hinweis "Stand von <Zeit>".
- Speed-Modus fällt bei `CHALLENGE` automatisch auf Stabil zurück (eine Anfrage zur Zeit, keine parallelen
  Folgenseiten), bis ein Lauf wieder sauber durchgeht.

## Schritt 3: Anzeige

- Extension-Karte und Debug-Block: Status "Prüfung verlangt" mit Zeitpunkt und nächstem Versuch.
- Sync-Statistik: eigener Zähler `challenge`, getrennt von `HOST_COOLDOWN` und echten Fehlern.
- Benachrichtigung nur einmal pro Pause, nicht pro Lauf, und nur wenn der Nutzer Hinweise eingeschaltet hat.

## Schritt 4 (optional, eigene Entscheidung nötig): Prüfung selbst lösen

Nur bauen, wenn Schritt 1 bis 3 im Alltag zeigen, dass Challenges regelmäßig kommen.

- Knopf "Prüfung im Browser lösen" öffnet eine WebView nur für den betroffenen Host (Allowlist = `grantedHosts`
  der Extension). Der Nutzer löst die Prüfung selbst.
- Danach liest der Host ausschließlich das Cookie `cf_clearance` für genau diesen Host und speichert es
  verschlüsselt (Android Keystore), mit Ablaufzeit aus dem Cookie, höchstens 24 h.
- Problem, das vorher geprüft werden muss: `cf_clearance` ist an User-Agent und meist an die IP gebunden. Der
  Transport muss dann denselben User-Agent wie die WebView senden. Ob das reicht, ist ohne Test gegen die echte
  Seite nicht sicher; das ist ein Prototyp-Punkt, keine Zusage.
- Grenzen: das Cookie geht nur an exakt diesen Host, nie an Weiterleitungsziele auf anderen Hosts, nie an die
  Extension selbst. Abmelden/Löschen pro Extension in den Einstellungen.
- Bei Erfolg wird die Host-Pause sofort aufgehoben und ein manueller Lauf gestartet.

## Offene Fragen

- Wie oft kommt eine Challenge tatsächlich? Erst nach Schritt 1 messbar (Zähler aus Schritt 3).
- Rechtliches und Nutzungsbedingungen der Quelle: muss vor Schritt 4 geklärt werden.
- Ob Schritt 4 mit der festen HTTP/1.1-, Identity-Encoding- und DNS-Prüfung des Transports zusammenpasst, oder
  ob Cloudflare den Client trotz Cookie am TLS-Fingerprint erkennt. Unbekannt, nur per Prototyp klärbar.

## Reihenfolge und Umfang

| Schritt | Inhalt | Risiko |
|---|---|---|
| 1 | Erkennen, neuer Outcome, Tests | gering |
| 2 | Host-Pause, DEFERRED statt FAILED, Fallback auf Stabil | gering |
| 3 | Anzeige und Zähler | gering |
| 4 | WebView-Lösung mit `cf_clearance` | mittel bis hoch, nur nach Messung |
