# Zypher AI – Produkt- und Sicherheitskonzept

## Leitbild
Zypher AI soll langfristig eine kostenlose Plattform für KI-Videoerstellung mit eigener Modelltechnologie werden.

## Konten und Anmeldung
Geplante Anmeldewege:
- E-Mail-Adresse
- Google
- Apple
- Microsoft
- Discord
- Weitere Anbieter über standardisierte OAuth-/OpenID-Connect-Anbindungen, sofern verfügbar und passend.

Eine Anmeldung „mit ChatGPT“ ist nicht automatisch ein allgemeiner Login-Provider. Eine OpenAI-Anbindung wird separat geprüft und nur umgesetzt, wenn dafür ein unterstützter Authentifizierungsweg existiert.

Konten benötigen sichere Sitzungen, E-Mail-Verifizierung, Passwort-Wiederherstellung, Datenschutz- und Kontolöschfunktionen. Provider-Geheimnisse und Tokens gehören ausschließlich ins Backend, niemals in den Browser oder ins öffentliche Repository.

## Community und Veröffentlichung
- Nutzer können Videos zunächst privat speichern.
- Veröffentlichung ist eine bewusste Aktion und niemals standardmäßig aktiv.
- Öffentliche Videos erhalten Titel, Beschreibung, Erstellerprofil und Meldeoption.
- Nutzer können eigene Veröffentlichungen zurückziehen und Inhalte löschen.
- Uploads und Veröffentlichungen benötigen Rechteprüfung sowie Moderation.
- Community-Funktionen brauchen Blockieren, Melden, Moderationswarteschlange und Einspruchsprozess.

## Inhaltsregeln
Nicht erlaubt:
- Explizite, drastische Gewaltdarstellungen, Gore und verstümmelnde Verletzungen.
- Darstellungen, die Tötungen oder schwere Gewalt verherrlichen oder feiern.
- Anleitungen, Werbung oder Verherrlichung von Drogenkonsum und Drogenhandel.
- Inhalte, die konkrete illegale Beschaffung oder Herstellung erleichtern.

Kontextabhängige fiktionale Darstellung:
- Nicht-anleitende, nicht-verherrlichende Filmszenen mit mehrdeutigen Requisiten, etwa einer nicht näher identifizierten grünen Substanz und Bargeld, können nach Kontextprüfung zulässig sein.
- Kriminalität darf in fiktionalen Geschichten vorkommen, solange sie nicht als Anleitung, Werbung oder Verherrlichung umgesetzt wird.
- Neutrale, dokumentarische oder kritische Darstellungen werden nach Kontext bewertet.

## Moderationsablauf
1. Prompt-Prüfung vor Generierung.
2. Video-Prüfung vor öffentlicher Veröffentlichung.
3. Automatische Erkennung plus menschliche Prüfung bei Grenzfällen und Einsprüchen.
4. Meldeweg für Community-Mitglieder.
5. Transparente Begründung und Einspruchsmöglichkeit bei Moderationsentscheidungen.

## Technischer Status
Die Anmeldung und Veröffentlichung sind derzeit nur als UI-Konzept im Frontend dargestellt. Es gibt noch keine echte Authentifizierung, Datenbank, Upload-Pipeline, Videoverarbeitung oder Moderations-Engine.

## Empfohlene Implementierungsreihenfolge
1. Backend und Datenbank (Nutzer, Projekte, Medien, Veröffentlichungen).
2. Authentifizierung mit E-Mail sowie Google, Apple und Microsoft; weitere Provider danach.
3. Private Projektbibliothek und Upload-Speicher.
4. Veröffentlichungsworkflow und öffentliche Galerie.
5. Moderationsschnittstellen, Richtlinienprüfung, Reports und Einsprüche.
6. Eigene KI-Engine und GPU-Trainingsumgebung schrittweise integrieren.
