# Zypher AI: kompakter Forschungs-Abschlussbericht

## Geltungsbereich

Jeder manuell gestartete KI-Forschungslauf erhält weiterhin einen eigenen Bericht unter `zypher-research/reports`. Der gemeinsame autonome Nachtlauf von 00:00 bis 06:00 Uhr (Europe/Berlin) erhält genau einen zusammengeführten Abschlussbericht. Bei Abbruch oder Prozessunterbrechung wird derselbe Bericht als Teilbericht gespeichert. Manuelle Berichte werden nicht mit dem Nachtlauf zusammengeführt.

## Die zehn Berichtspunkte

1. **Gesamtstatus** – completed, partial, interrupted oder failed.
2. **Laufzeit** – angeforderte und tatsächlich gemessene Dauer.
3. **Quellen gefunden** – Anzahl neu entdeckter öffentlicher Quellen.
4. **Quellen geprüft** – Anzahl untersuchter Metadatensätze.
5. **Lizenz und Provenienz** – freigegeben zur weiteren Prüfung bzw. noch zu prüfen; keine pauschale Lizenzfreigabe behaupten.
6. **Bekannte/übersprungene Quellen** – Anzahl bereits katalogisierter oder deduplizierter Quellen.
7. **Technische Erkenntnisse** – kompakte Liste erkannter Architekturhinweise mit Kennzeichnung als Metadaten-Heuristik.
8. **Trainingsdaten/Modellübernahme** – tatsächlich erstellte Trainingsbeispiele und übernommene Modellgewichte; Metadatenforschung allein zählt nicht als Training.
9. **Fehler/Unterbrechungen** – Anzahl plus kurze konkrete Fehlerdetails.
10. **Speicherung** – Abschlussbericht und Forschungskatalog dauerhaft gespeichert oder Fehlerstatus.

## Datenhaltung

- Der Abschlussbericht bleibt kurz und enthält keine vollständigen Kandidatenlisten.
- Vollständige Quellenmetadaten und URLs bleiben im separaten, fortgeschriebenen `research-catalog.json`.
- Laufinterne Video-Provenienz bleibt in den internen Video-Trainingsberichten und Checkpoints.
- Der gemeinsame Nachtbericht enthält eine kompakte Zehn-Punkte-Zusammenfassung und knappe Statuswerte für Videolernen, KI-Forschung, Modellfortschritt, Checkpoint und Geräteschutz.
- Keine ausführlichen Rohberichte oder vollständigen Provenienz-Arrays werden in den gemeinsamen Nachtbericht eingebettet.
- Die zehn Punkte müssen auch bei Teilberichten vorhanden sein; fehlende Werte werden als unbekannt/0/nicht vorhanden ausgewiesen, nicht erfunden.

## Grenzen der aktuellen Forschung

Die öffentliche KI-Forschung ist derzeit metadata-only. Sie lädt keine Modellgewichte herunter, führt keinen fremden Code aus und erzeugt keine Trainingsbeispiele. Ein Bericht darf deshalb keine tatsächliche Modellübernahme oder ein Training suggerieren, wenn das nicht nachweislich stattgefunden hat.
