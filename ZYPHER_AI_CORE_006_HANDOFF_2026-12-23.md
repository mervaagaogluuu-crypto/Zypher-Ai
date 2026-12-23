# Zypher AI – Core 0.06 Übergabeprotokoll
Stand: 23.12.2026
Version der fokussierten Android-Diagnose-App: 1.2.0
Branch: `feature/zypher-core-006-vulkan-soak`
PR: #7 – Focused Core 0.06 CPU/Vulkan verification APK 1.2.0

## Ziel der aktuellen Änderung
Die Android-App wird von einer allgemeinen Sammlung älterer Benchmarks auf eine schlanke Diagnoseoberfläche für Core 0.06 und den Nachweis der ExecuTorch-Vulkan-Ausführung reduziert.

## Umgesetzt im Repository
- MainActivity wurde auf Geräte-/Vulkan-Prüfung und Core-0.06-CPU/Vulkan-Modellvergleich reduziert.
- Alte Core-0.05-Inferenzoberfläche, synthetische Tensor-Add-Benchmarks und 5-/15-/30-Minuten-Dauerlast-UI wurden entfernt.
- Die nicht mehr verwendete Datei `Core006VulkanSoak.kt` wurde gelöscht.
- Android-Workflow exportiert nur noch das Core-0.06-CPU-Modell, das Vulkan-partitionierte Core-0.06-Modell und die gemeinsamen Testvektoren/Metadaten.
- App-Version auf 1.2.0 / versionCode 23 erhöht.
- Foreground-Benachrichtigung enthält Testphase, Prozentfortschritt, verstrichene Laufzeit, geschätzte Restzeit und eine Stop-Aktion.
- In-App-Steuerung enthält Test abbrechen und App schließen. Beim Schließen während eines Tests wird ein Abbruch bestätigt und angefordert.
- Android-POST_NOTIFICATIONS wird vor einem Teststart angefragt, damit der gewünschte sichtbare Fortschritt in der Benachrichtigungsleiste verfügbar ist.
- GPU-Delegate-Ausführung bleibt ausdrücklich `false` / `not_independently_verified`; numerische Übereinstimmung allein wird nicht als GPU-Nachweis ausgegeben.

## Wichtige Android-Einschränkung
Es gibt keine Android-Sonderberechtigung, die eine App zum Schließen ihrer eigenen Activity benötigt. Dafür ist eine explizite App-Schließen-Funktion eingebaut. Die Benachrichtigungsberechtigung ist davon getrennt. Android zeigt im eingeklappten Statusbereich üblicherweise nur das App-Symbol; Prozentfortschritt und Restzeit stehen in der laufenden Benachrichtigung bzw. deren aufgeklappter Ansicht.

## Letzter bekannter Code-Stand
- Letzter Code-Commit vor diesem Protokoll: `6a5e53641cbce7b5551b14a1a01a93e2c2d49c2f`
- Android Workflow Run #124, ID `51296935658`, prüft genau diesen Code-Stand.
- Run-Link: https://github.com/mervaagaogluuu-crypto/Zypher-Ai/actions/runs/51296935658
- Beim Erstellen dieses Protokolls war der Workflow noch `pending`; Build/Artifact sind daher noch nicht als erfolgreich bestätigt.
- Ältere Build-Läufe, die durch neuere Commits ersetzt wurden, wurden von GitHub Actions abgebrochen. Der vorherige Android-Build #108 war erfolgreich, enthielt aber noch den alten Code und ist nicht die APK 1.2.0.

## Vulkan-Backend-Profiling
Separater Workflow `Build ExecuTorch Vulkan Profiler`, Run #21 / ID `51295784909`:
- Android SDK/NDK/CMake installiert: erfolgreich.
- Gepinnter LunarG Vulkan SDK installiert: erfolgreich.
- ExecuTorch 1.5.1 Source vorbereitet: erfolgreich.
- Core-0.06-Vulkan-Modell exportiert: erfolgreich.
- Android arm64 `executor_runner` mit Event-Tracing: zum Zeitpunkt dieses Protokolls noch in Arbeit.
- Noch kein ETDump/Operator-Dispatch-Artefakt als erfolgreich hochgeladen bestätigt.

## Technische Wahrheitsregeln
- Vulkan-Hardwareerkennung oder ein nativer Vulkan-Compute-Test beweist nicht, dass Core-0.06-Modelloperatoren auf der GPU laufen.
- Das Laden des Vulkan-partitionierten Modells und numerische Übereinstimmung beweisen ohne Backend-/Operator-Dispatch-Trace nicht den Ausschluss von CPU-Fallback.
- `gpuDelegateExecutionConfirmed` bleibt bis zum unabhängigen Dispatch-Nachweis `false`.
- Keine APK als fertig oder erfolgreich gebaut melden, bevor der passende Workflow-Run abgeschlossen und das Debug-APK-Artefakt vorhanden ist.

## Nächste Schritte
1. Android Workflow Run #124 abwarten und Kotlin-/Gradle-Build sowie APK-Artefakt kontrollieren.
2. Bei Buildfehlern den konkreten Fehler aus dem Workflow-Log beheben.
3. Profiler-Run #21 abschließen und das arm64-Profiling-Artefakt prüfen.
4. Profiler-Runner auf dem Android-Gerät ausführen und ETDump/Backend-Dispatch-Daten auswerten.
5. Erst danach Aussagen zur tatsächlichen GPU-Operatorausführung und zu CPU-Fallback treffen.
