# Zypher AI

Ein modernes KI-Video-Studio für die Erstellung und Verwaltung kreativer Videoideen.

## Entwicklungsstand

Die erste Oberfläche ist ein Frontend-Prototyp. Die Anbindung eines echten Video-Generierungsdienstes, Authentifizierung, Speicherung und Abrechnung sind noch nicht implementiert.

## Lokal starten

```bash
npm install
npm run dev
```

## Build prüfen

```bash
npm run build
```

## Geplante nächste Schritte

1. Anbieter für die Video-Generierung auswählen und API sicher anbinden.
2. Backend für Jobs, Status und Ergebnisdateien ergänzen.
3. Nutzerkonten und sichere Speicherung implementieren.
4. Generierte Videos in einer Projektbibliothek verwalten.

## Zypher AI Core 0.05

Core 0.05 erweitert den lokalen ExecuTorch-MLP-Test um fünf deterministische Eingabevektoren. Die Android-App prüft jeden Vektor numerisch, misst pro Vektor 25 Inferenzläufe und erstellt aggregierte Latenzwerte (Minimum, Median, p90, Maximum und Durchschnitt). Der Test überwacht vor und während der Inferenz die vorhandene Temperatur-/Thermal-Sicherheitsgrenze.

**Wichtige Einordnung:** Das Modell ist weiterhin untrainiert und dient ausschließlich der Runtime-, Korrektheits- und Performancevalidierung. Core 0.05 erzeugt noch keine Bilder oder Videos und ist kein Vergleichssieger gegen externe Videomodelle.


Der Core-0.05-Test ist über die Schaltfläche **ZYPHER AI CORE 0.05: INFERENZTEST** im Android-Dashboard erreichbar. Der lokale HTTP-Endpunkt `/core-inference` liefert denselben JSON-Testbericht.


## Studio Core 1.6.2: robuster lokaler Auftragslebenszyklus

- Gespeicherte Aufträge können explizit in die lokale Warteschlange eingereiht werden.
- Der Render Node verarbeitet eingereihte Aufträge durch eine deterministische Prompt-Validierung und speichert Status, Fortschritt, Zeitstempel und Meldung dauerhaft.
- Unterstützte Zustände: `saved`, `queued`, `validating`, `awaiting_generator`, `failed` und `cancelled`.
- Render bietet Aktionen zum Einreihen, Verarbeiten und Abbrechen offener Aufträge.
- Die Verarbeitung endet nach erfolgreicher lokaler Validierung bei `awaiting_generator`. Es wird ausdrücklich keine Modellinferenz und keine Videoausgabe gestartet.
- Die App-Version ist 1.6.2 (versionCode 44). Fehlerhafte oder abgebrochene Aufträge können einzeln erneut eingereiht werden; Wiederholungszähler und Statuswechsel werden dauerhaft gespeichert.
