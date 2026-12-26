# Zypher AI: erstes vollständig eigenes Video

## Ziel

Das erste Video muss von Zyphers eigenen, neu trainierten Modellkomponenten erzeugt und vollständig auf dem Android-Gerät gerendert werden. Es darf keine externe Text-to-Video-API, keinen Hosted Model Space, keinen Inference-Provider und keinen Remote-Render-Fallback geben. Ein CI-Build darf Quellcode prüfen und APKs bauen, ist aber keine Laufzeit- oder Trainingsabhängigkeit.

## Bereits im Repository vorhandene Bausteine

- `zypher_video_model_v001.py`: eigenständig definierter 3D-Latent-Diffusion-Denoiser.
- `zypher_video_encoders_v001.py`: neu initialisierter Video-Encoder, Video-Decoder und Byte-Token-Conditioning-Encoder.
- `train_zypher_video_v001.py`: from-scratch Trainingsskript für vorbereitete Latents und Zypher-Conditionings.
- `prepare_zypher_video_data.py` und die Android-Videoingestion: vorhandene Teile der lizenzierten Daten-/Provenienzpipeline.
- `TheoraDecoder.kt` und native libtheoradec: vorhandener lokaler Theora-Decodierpfad für unterstützte Quellen.
- `StreamingTemporalLearner.kt`: echter lokaler Lernnachweis für Frame-Übergänge, aber ausdrücklich kein generatives Videomodell.

Diese Bausteine sind noch kein funktionsfähiger Generator. Das Core-0.40-Temporalmodell ist nicht das Text-to-Video-Modell.

## Noch notwendige Implementierung

1. **Daten und Rechte:** reproduzierbarer, deduplizierter Trainingsdatensatz mit SHA-256, Quell-URL, Lizenzstatus, erlaubter Nutzung, Auflösung, FPS, Clipgrenzen und getrennten Train-/Validierungs-/Holdout-Splits. Unklare Rechte bleiben ausgeschlossen.
2. **Zypher-eigener Autoencoder:** Encoder und Decoder müssen auf den eigenen zulässigen Videodaten trainiert werden. Zufallsinitialisierte Encoder-Ausgaben sind keine brauchbaren Trainingslatents.
3. **Prompt-Konditionierung:** Byte-Tokenizer und Conditioning-Transformer müssen mit dem Videomodell gemeinsam bzw. kontrolliert trainiert werden. Prompt-zu-Clip-Zuordnung und Holdout-Prüfung sind Pflicht.
4. **Diffusions-Training:** Denoiser auf echten Zypher-Latents trainieren; Checkpoints atomar speichern, wiederladen und per Hash prüfen. Trainingsverlust allein gilt nicht als Qualitätsnachweis.
5. **Android-Inferenz:** Modellformat und Operatoren auf ExecuTorch/Vulkan/CPU-Kompatibilität prüfen. Einen lokalen Sampler mit deterministischem Seed, Prompt-Conditioning, negativen Bedingungen und Speicher-/Thermal-Grenzen implementieren. Kein stiller Remote-Fallback.
6. **Frame-Decoder und Export:** Latents lokal decodieren, Frames über Android MediaCodec/MediaMuxer als MP4 ausgeben. Codec, Zeitstempel, FPS und Abbruchverhalten prüfen.
7. **End-to-End-Qualität:** mindestens drei deutlich unterschiedliche Prompts, mehrere Seeds je Prompt, Wiederholungen und tatsächliche Ausgabedatei-Vergleiche. Nicht nur Farben oder Seeds variieren: Szeneninhalt muss zum Prompt passen.
8. **Gerätevalidierung:** auf dem Galaxy S26 Ultra RAM, Speicher, Temperatur, Akku, Laufzeit und Stabilität messen. GPU/Vulkan nur mit unabhängigem Delegate-/Dispatch-Nachweis behaupten.
9. **Release-Gate:** Generator bleibt deaktiviert, bis ein vollständig lokal erzeugtes, prompt-konsistentes MP4 samt Modell-/Seed-/Prompt-/Checkpoint-Metadaten erfolgreich validiert wurde.

## Erstes realistisches Qualitätsziel

Zunächst ein kurzer, niedrig aufgelöster Testclip mit wenigen Frames, um den vollständigen Datenfluss zu beweisen. Dauer, Auflösung und FPS werden erst erhöht, wenn Modellqualität und Gerätesicherheit dies erlauben. Das ist ein technischer Integrations-Meilenstein, kein Versprechen für sofortige Kinoqualität.

## Nicht zulässige Abkürzungen

- Kein externes Modell als Generator oder Fallback.
- Keine fremden Gewichte als Zypher-Modell ausgeben.
- Keine synthetischen Smoke-Test-Daten als echtes Training deklarieren.
- Keine CPU-/Vulkan-/GPU-Ausführung ohne Messnachweis behaupten.
- Keine identischen oder promptfremden Videos als erfolgreiche Generierung werten.
- Keine Aktivierung der Studio-Schaltfläche vor bestandenen End-to-End-Tests.


## Android-Integrationsstand im Update PR #34

Die Android-App enthält jetzt `ZypherVideoGenerationRuntime` als fail-closed Laufzeit-Gate und zeigt den Modellstatus direkt im Studio an.

- Erwartetes Bundle-Verzeichnis: `filesDir/zypher_video_v001/`
- Manifest: `manifest.json`, Formatkennung `zypher-video-bundle-v1`
- Pflichtkomponenten: `denoiser.pte`, `conditioner.pte`, `decoder.pte`
- Jede Komponente muss im Manifest einen SHA-256-Wert besitzen und beim Laden bytegenau verifiziert werden.
- Manifest muss `trained_from_scratch=true`, `smoke_test_only=false`, `quality_gate_passed=true` und `training_steps>0` ausweisen.
- Das Modellpaket wird bei fehlender Komponente, Hashabweichung, falscher Herkunft oder fehlender Qualitätsfreigabe gesperrt.
- Vor einem Lauf werden freier RAM, Akkustand/Ladezustand und Android-Thermalstatus geprüft.
- Remote-Fallback bleibt explizit deaktiviert.

**Wichtige Grenze:** Das ursprüngliche Modellpaket- und Geräteschutz-Gate ist inzwischen um Kotlin-Code für ExecuTorch-Inferenz, Sampling, Decoder-Tensorprüfung und MediaCodec/MediaMuxer-Export ergänzt. Diese Kette ist noch nicht auf dem Gerät mit echten trainierten PTE-Dateien validiert. Die eigentliche Modellkonvertierung, ein vollständig auf Android laufender Trainingspfad für Encoder/Conditioner/Denoiser, echte Modellgewichte und die End-to-End-Geräte-/Qualitätsprüfung bleiben Release-Blocker. Es wird keine Generierung simuliert, solange diese Voraussetzungen fehlen.


## Lokale Inferenz- und MP4-Exportkette im PR #34

Die Android-Seite erhält zwei konkrete Laufzeitbausteine:

- `ZypherVideoInferenceEngine`: lädt ausschließlich die drei lokalen ExecuTorch-PTE-Dateien, tokenisiert den Prompt in Zypher-Byte-Tokens, ruft Conditioner/Denoiser/Decoder auf, führt einen deterministischen DDIM-artigen Samplingpfad aus und prüft Tensorformen sowie NaN/Inf. Die erwarteten Modul-Signaturen und Tensorlayouts sind im Quellcode festgehalten.
- `ZypherVideoMp4Exporter`: nimmt ausschließlich echte Decoder-Bitmaps entgegen und kodiert diese lokal mit Android MediaCodec/MediaMuxer in H.264/MP4. Er erzeugt keine Testbilder und erfindet keine Frames.

**Noch nicht freigegeben:** Es liegen noch keine nachgewiesen trainierten PTE-Dateien mit genau diesen Signaturen vor. Das bestehende Python-Trainingsskript trainiert nur den Denoiser auf vorbereiteten Latents/Conditionings und ist ein Desktop-PyTorch-Pfad. Es trainiert weder den Video-Autoencoder noch den Prompt-Conditioner vollständig und erfüllt nicht die Vorgabe „Training vollständig auf dem Android-Gerät“. Die Android-Inferenz- und Exportkette ist als Code integriert, aber ohne Modellkonvertierung, vollständiges On-Device-Training und Gerätetests nicht ausführbar. Das Release-Gate bleibt geschlossen.
