# Zypher Studio – Video-Generator-Katalog

Stand der Recherche: 22. Dezember 2026  
Produktregel: **0 € Eigenkosten für Betreiber und Nutzer.** Kein Anbieter darf automatisch kostenpflichtig werden. Kein kostenpflichtiger API-Fallback.

## Wichtige Unterscheidung

Ein kostenloser Generator auf einer Anbieter-Webseite ist nicht automatisch kostenlos über eine API nutzbar. Ebenso sind offene Modellgewichte keine kostenlose Rechenleistung. Zypher Studio darf einen Dienst nur dann direkt im eigenen Backend ausführen, wenn API-Zugang, Kontingent, Nutzungsbedingungen und Datenschutz das ausdrücklich erlauben.

## Kandidaten mit verifizierten Angaben

| Dienst / Modell | Kostenloses Kontingent | Länge / Qualität | Einbindung in Zypher Studio | Bewertung |
|---|---|---|---|---|
| Hugging Face ZeroGPU Spaces (z. B. aktueller LTX-Test-Space) | Free-Konto: 5 GPU-Minuten pro Tag; nicht authentifiziert: 2 Minuten. Kontingent wird pro HF-Konto verbraucht. | Modellabhängig. Der aktuelle LTX-Space begrenzt einen Clip auf 8,5 Sekunden; die Qualität/Auflösung sind Space-spezifisch. | Gradio-Space besitzt API-Endpunkte. Kontingent ist zu klein und nicht als gemeinsames Kontingent für alle Zypher-Nutzer geeignet. | **Direkt angebunden, aber stark limitiert.** |
| fal MiniMax H3 Max – öffentliche Generatorseite | Die öffentliche Toolseite zeigt kostenlose Runs und deren verbleibende Anzahl/Neuladung. fal dokumentiert fünf kostenlose Runs pro Tag für das Tool; ohne Anmeldung 5 s bei 768p mit Audio. Die Verfügbarkeit hängt von Angebot/Berechtigung ab. | Öffentliche Gratis-Seite: 5 Sekunden, 768p, synchronisiertes Audio. Die Sandbox/API kann andere Längen anbieten, ist aber nicht automatisch kostenlos. | Der kostenlose Webseiten-Generator ist kein bestätigter kostenloser öffentlicher API-Tarif. Nicht per Scraping oder fremder Sitzung in Zypher automatisieren. Als externer Link nutzbar. | **Starker Gratis-Kandidat, zunächst extern.** |
| Google Vids / Veo | Google hat kostenlose Video-Erstellung in Google Vids beworben; ein dauerhaftes, festes Kontingent für eine öffentliche Entwickler-API ist damit nicht belegt. | Modell- und Kontoangebot abhängig; öffentliches API-Limit hier nicht bestätigt. | Consumer-Web-App, keine bestätigte kostenlose API für Zypher. | **Extern testen, nicht als Backend einplanen.** |
| Runway Free | 125 Credits einmalig, nicht monatlich. Die aktuelle Free-Plan-FAQ beschreibt Video-Generierung nicht als enthaltene Free-Funktion; API ist getrennt und kostenpflichtig pro Credit. | Die 125 Credits sind daher nicht als verlässliche kostenlose Video-Generierungen anzurechnen. | Keine kostenlose Video-API bestätigt. | **Nicht für den kostenlosen Zypher-Renderpfad.** |
| PicassoIA API | API-Runs kosten laut Anbieter 0 € pro Run, aber nur mit aktivem Infinite-Plan. Der Plan kostet Geld. Ohne Plan: 403 `plan_required`. | PicassoIA Video: 1–20 s, 480p/720p/1080p; bei 1080p ist die maximale Länge laut API-Fehlerhinweis auf 5 s begrenzt. Bis zu 5 parallele Jobs pro Konto. | Technisch API-fähig, aber die Voraussetzung ist kostenpflichtig. | **Ausgeschlossen: verletzt 0-€-Vorgabe.** |
| Hugging Face Inference Providers | Free-Konten haben laut Preisseite keine inkludierten monatlichen Credits. | Modellabhängig. | API vorhanden, aber kostenpflichtig ohne Credits. | **Ausgeschlossen als kostenloser Dauerbetrieb.** |
| Google Colab Free | Kostenlose GPU-Verfügbarkeit ist dynamisch, nicht garantiert und ohne festes veröffentlichtes GPU-Kontingent. | Hardware und Laufzeit variieren; maximal bis zu 12 Stunden pro Runtime laut FAQ, häufig kürzer. | Google untersagt u. a. Web-Service-Betrieb, Umgehung der Notebook-Oberfläche und verteilte Worker auf kostenlosen Managed Runtimes. Daher kein Zypher-Backend. | **Nur für erlaubte persönliche Experimente, nicht als Render-Server.** |

## Offene Modelle: keine API-Gratisquote, aber mögliche Eigen-Compute-Kandidaten

Diese Modelle können ohne Lizenzgebühr heruntergeladen werden, sofern die jeweilige Lizenz und Nutzung eingehalten werden. Das bedeutet **nicht**, dass die Generierung kostenlos ist: Sie benötigt GPU-Rechenzeit, Speicher und Strom. Es gibt deshalb keine seriöse feste Anzahl kostenloser Generierungen pro Tag.

| Modellfamilie | Bekannte Fähigkeiten / Größenordnung | Lizenz- und Betriebsnotiz | Status |
|---|---|---|---|
| Alibaba Wan 2.2 TI2V-5B / A14B | 5B-Variante: bis 720p; A14B benötigt sehr viel GPU-Speicher. Einzelclips sind kurz und müssen für längere Filme zusammengesetzt werden. | Wan 2.2 wird unter Apache 2.0 veröffentlicht; Hardwarebedarf bleibt. | **Priorität für spätere Community-/Open-Compute-Tests.** |
| Lightricks LTX-Video / LTX-2.x | Video-Generierung, neuere Varianten mit Audio und erweiterten Story-/Shot-Funktionen. | Je nach Modellversion eigene Lizenzbedingungen prüfen; nicht pauschal als Apache/Open Source bezeichnen. | **Priorität: vorhandene LTX-Erfahrung weiterverwenden, Lizenz prüfen.** |
| Tencent HunyuanVideo / HunyuanVideo 1.5 | Open-Weight-Video-Modell; Modellvarianten und Speicherbedarf unterscheiden sich stark. | Community-Lizenz statt pauschal freier Apache-Lizenz; geografische und kommerzielle Einschränkungen vor Einsatz prüfen. | **Technischer Kandidat, Lizenzprüfung erforderlich.** |
| CogVideoX | Kleinere und größere Varianten; ältere Modellkarten nennen kurze Clips und begrenzte native Auflösung/FPS. | Lizenz ist versionsabhängig; 2B und 5B nicht gleich behandeln. | **Experimenteller Kandidat.** |
| Genmo Mochi 1 | Open-Weight-Text-zu-Video, auf kurze Clips und hohe GPU-Anforderungen ausgelegt. | Apache-2.0-Angabe für Mochi 1 prüfen und die konkrete Modellkarte archivieren. | **Experimenteller Kandidat.** |

## Konsequenz für die Produktarchitektur

Zypher Studio braucht einen zentralen Generator-Katalog statt fest verdrahteter Modellnamen.

Jeder Eintrag muss mindestens diese Metadaten enthalten:

- Anzeigename, Anbieter, Modell-ID und Status
- Zugangsart: direkte API, eigener GPU-Worker oder externer Link
- Kostenloses Kontingent: Anzahl, Zeitraum, Reset-Regel und Geltungsbereich
- maximale Clip-Länge und erlaubte Längen-Auswahl
- unterstützte Auflösungen, FPS und Seitenverhältnisse
- Text-zu-Video, Bild-zu-Video, Referenz-zu-Video und Audio-Unterstützung
- erforderliche Zugangsdaten und deren sichere Ablage
- Lizenz, kommerzielle Nutzungsrechte und geografische Einschränkungen
- Fehler-/Quota-Verhalten und ob der Dienst ohne Kostenrisiko aufgerufen werden kann

Beim Auswählen eines Modells darf die Oberfläche nur die für genau dieses Modell gültigen Längen-, Auflösungs- und FPS-Werte anbieten. Nicht unterstützte Optionen müssen ausgeblendet oder deaktiviert werden. Vor jedem API-Aufruf muss eine Kostenprüfung sicherstellen, dass der Aufruf innerhalb eines bestätigten kostenlosen Kontingents liegt. Wenn das Kontingent aufgebraucht ist, wird gestoppt oder ein anderer nachweislich kostenloser Anbieter angeboten – niemals automatisch bezahlt.

## Quellen

- Hugging Face ZeroGPU-Kontingente: https://huggingface.co/docs/hub/spaces-api-endpoints
- Hugging Face Spaces als API: https://huggingface.co/docs/hub/spaces-api-endpoints
- Hugging Face Inference-Provider-Preise: https://huggingface.co/docs/inference-providers/main/pricing
- Hugging Face Text-to-Video-API: https://huggingface.co/docs/inference-providers/en/guides/text-to-video
- fal MiniMax H3 / H3 Max: https://fal.ai/minimax-h3 und https://fal.ai/minimax-h3-max
- Google Colab FAQ und Einschränkungen: https://research.google.com/colaboratory/faq.html
- Runway Free-Plan: https://runway.com/pricing
- PicassoIA API-Voraussetzungen und Preise: https://picassoia.com/en/api und https://picassoia.com/en/api/pricing
- PicassoIA Video-API-Spezifikation: https://picassoia.com/en/explore/picassoia-video/api
- Offene Modellübersicht (als Orientierung, konkrete Model Cards/Lizenzen vor Einbindung prüfen): https://www.cinemadrop.com/blog/open-source-ai-video-generator
