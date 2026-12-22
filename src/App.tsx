import React, { useState, useEffect } from 'react'
import {
  Aperture, ArrowUpRight, Clock3, Film, FolderOpen,
  HelpCircle, Layers3, Menu, Plus, Settings2, Sparkles, WandSparkles,
  ChevronDown, Image as ImageIcon, Play, X, UserRound, Globe2, ShieldCheck, Upload, LockKeyhole,
  Clapperboard, AudioLines, SlidersHorizontal, UserRoundPlus, Download, Search,
  FileVideo, FolderPlus, Mic, Music2, CircleHelp
} from 'lucide-react'

const examples = [
  { title: 'Neon city at midnight', type: 'Cinematic · 8 Sek.', tone: 'violet', art: 'city' },
  { title: 'Into the wild', type: 'Nature · 5 Sek.', tone: 'green', art: 'forest' },
  { title: 'Future in motion', type: 'Sci-Fi · 10 Sek.', tone: 'blue', art: 'future' },
]


const languageLabels: Record<string,string> = {de:'🇩🇪 Deutsch',en:'🇬🇧 English',es:'🇪🇸 Español',fr:'🇫🇷 Français',tr:'🇹🇷 Türkçe',pt:'🇵🇹 Português'}
const words: Record<string,Record<string,string>> = {
en:{'WORKSPACE':'WORKSPACE','MENÜ':'MENU','Mein Workspace':'My workspace','Video Studio':'Video Studio','Meine Projekte':'My projects','Medienbibliothek':'Media library','Community':'Community','Einstellungen':'Settings','Hilfe & Support':'Help & support','Anmelden':'Sign in','DEIN KREATIVER KI-SPACE':'YOUR CREATIVE AI SPACE','Deine Ideen.':'Your ideas.','In Bewegung.':'In motion.','Verwandle deine Vorstellungskraft in beeindruckende Videos.':'Turn your imagination into stunning videos.','Video erstellen':'Create video','Beschreibe, was du sehen möchtest.':'Describe what you want to see.','DEIN PROMPT':'YOUR PROMPT','FORMAT':'FORMAT','VIDEO-LÄNGE':'VIDEO LENGTH','KI-MODELL':'AI MODEL','Kreativ-Tools':'Creative tools','Bewegung':'Motion','Kamera':'Camera','Look & Stil':'Look & style','Audio':'Audio','Erweitert':'Advanced','Vorschau':'Preview','Starte mit einer Idee':'Start with an idea','Szenenplanung':'SCENE PLANNING','Storyboard & Szenen':'Storyboard & scenes','Charakter-Verwaltung':'Character manager','Charakter anlegen':'Add character','Medien hochladen':'Upload media','Export & Teilen':'Export & share','Sprache':'Language','Video generieren':'Generate video','Video veröffentlichen':'Publish video','Die Community startet bald':'The community is launching soon','Noch keine Projekte gespeichert':'No projects saved yet','Noch keine Charaktere angelegt':'No characters created yet','Einstellungen übernehmen':'Apply settings','Weiter mit':'Continue with','Willkommen bei Zypher Studio':'Welcome to Zypher Studio','Erstelle kostenlos dein Konto oder melde dich an.':'Create your free account or sign in.','DAUER':'DURATION','Entfernen':'Remove','Sekunden':'seconds'},
es:{'WORKSPACE':'ESPACIO DE TRABAJO','MENÜ':'MENÚ','Mein Workspace':'Mi espacio','Video Studio':'Estudio de vídeo','Meine Projekte':'Mis proyectos','Medienbibliothek':'Biblioteca multimedia','Community':'Comunidad','Einstellungen':'Configuración','Hilfe & Support':'Ayuda y soporte','Anmelden':'Iniciar sesión','DEIN KREATIVER KI-SPACE':'TU ESPACIO CREATIVO DE IA','Deine Ideen.':'Tus ideas.','In Bewegung.':'En movimiento.','Video erstellen':'Crear vídeo','DEIN PROMPT':'TU PROMPT','FORMAT':'FORMATO','VIDEO-LÄNGE':'DURACIÓN DEL VÍDEO','KI-MODELL':'MODELO DE IA','Kreativ-Tools':'Herramientas creativas','Bewegung':'Movimiento','Kamera':'Cámara','Look & Stil':'Estilo visual','Audio':'Audio','Erweitert':'Avanzado','Vorschau':'Vista previa','Starte mit einer Idee':'Empieza con una idea','Szenenplanung':'PLANIFICACIÓN DE ESCENAS','Charakter-Verwaltung':'Gestión de personajes','Charakter anlegen':'Crear personaje','Medien hochladen':'Subir archivos','Export & Teilen':'Exportar y compartir','Sprache':'Idioma','Video generieren':'Generar vídeo','Video veröffentlichen':'Publicar vídeo'},
fr:{'WORKSPACE':'ESPACE DE TRAVAIL','MENÜ':'MENU','Mein Workspace':'Mon espace','Video Studio':'Studio vidéo','Meine Projekte':'Mes projets','Medienbibliothek':'Médiathèque','Community':'Communauté','Einstellungen':'Paramètres','Hilfe & Support':'Aide et assistance','Anmelden':'Se connecter','DEIN KREATIVER KI-SPACE':'VOTRE ESPACE CRÉATIF IA','Deine Ideen.':'Vos idées.','In Bewegung.':'En mouvement.','Video erstellen':'Créer une vidéo','DEIN PROMPT':'VOTRE PROMPT','FORMAT':'FORMAT','VIDEO-LÄNGE':'DURÉE DE LA VIDÉO','KI-MODELL':'MODÈLE IA','Kreativ-Tools':'Outils créatifs','Bewegung':'Mouvement','Kamera':'Caméra','Look & Stil':'Style visuel','Audio':'Audio','Erweitert':'Avancé','Vorschau':'Aperçu','Starte mit einer Idee':'Commencez avec une idée','Szenenplanung':'PLANIFICATION DES SCÈNES','Charakter-Verwaltung':'Gestion des personnages','Charakter anlegen':'Créer un personnage','Medien hochladen':'Importer des médias','Export & Teilen':'Exporter et partager','Sprache':'Langue','Video generieren':'Générer une vidéo','Video veröffentlichen':'Publier une vidéo'},
tr:{'WORKSPACE':'ÇALIŞMA ALANI','MENÜ':'MENÜ','Mein Workspace':'Çalışma alanım','Video Studio':'Video stüdyosu','Meine Projekte':'Projelerim','Medienbibliothek':'Medya kitaplığı','Community':'Topluluk','Einstellungen':'Ayarlar','Hilfe & Support':'Yardım ve destek','Anmelden':'Giriş yap','DEIN KREATIVER KI-SPACE':'YARATICI YAPAY ZEKÂ ALANIN','Deine Ideen.':'Fikirlerin.','In Bewegung.':'Harekete geçsin.','Video erstellen':'Video oluştur','DEIN PROMPT':'İSTEMİN','FORMAT':'FORMAT','VIDEO-LÄNGE':'VİDEO SÜRESİ','KI-MODELL':'YAPAY ZEKÂ MODELİ','Kreativ-Tools':'Yaratıcı araçlar','Bewegung':'Hareket','Kamera':'Kamera','Look & Stil':'Görünüm ve stil','Audio':'Ses','Erweitert':'Gelişmiş','Vorschau':'Önizleme','Starte mit einer Idee':'Bir fikirle başla','Szenenplanung':'SAHNE PLANLAMA','Charakter-Verwaltung':'Karakter yönetimi','Charakter anlegen':'Karakter oluştur','Medien hochladen':'Medya yükle','Export & Teilen':'Dışa aktar ve paylaş','Sprache':'Dil','Video generieren':'Video oluştur','Video veröffentlichen':'Video yayınla'},
pt:{'WORKSPACE':'ESPAÇO DE TRABALHO','MENÜ':'MENU','Mein Workspace':'Meu espaço','Video Studio':'Estúdio de vídeo','Meine Projekte':'Meus projetos','Medienbibliothek':'Biblioteca de mídia','Community':'Comunidade','Einstellungen':'Configurações','Hilfe & Support':'Ajuda e suporte','Anmelden':'Entrar','DEIN KREATIVER KI-SPACE':'SEU ESPAÇO CRIATIVO DE IA','Deine Ideen.':'Suas ideias.','In Bewegung.':'Em movimento.','Video erstellen':'Criar vídeo','DEIN PROMPT':'SEU PROMPT','FORMAT':'FORMATO','VIDEO-LÄNGE':'DURAÇÃO DO VÍDEO','KI-MODELL':'MODELO DE IA','Kreativ-Tools':'Ferramentas criativas','Bewegung':'Movimento','Kamera':'Câmera','Look & Stil':'Visual e estilo','Audio':'Áudio','Erweitert':'Avançado','Vorschau':'Pré-visualização','Starte mit einer Idee':'Comece com uma ideia','Szenenplanung':'PLANEJAMENTO DE CENAS','Charakter-Verwaltung':'Gestão de personagens','Charakter anlegen':'Criar personagem','Medien hochladen':'Enviar mídia','Export & Teilen':'Exportar e compartilhar','Sprache':'Idioma','Video generieren':'Gerar vídeo','Video veröffentlichen':'Publicar vídeo'}
}

const completeTranslations: Record<string,Record<string,string>> = {
en: {
'Zypher Studio soll für alle frei zugänglich sein. Ohne Abo und ohne Paywall.':'Zypher Studio should be freely accessible to everyone. No subscription and no paywall.',
'Für alle kostenlos. Keine Abos. Keine Paywall.':'Free for everyone. No subscriptions. No paywall.',
'Beschreibe, was du sehen möchtest.':'Describe what you want to see.',
'Für längere Videos planen wir später mehrere Szenen und setzen sie zu einem Clip zusammen.':'For longer videos, you can plan multiple scenes and combine them into one clip.',
'Studio-Grundgerüst steht!':'The Studio foundation is ready!',
'Die Oberfläche unterstützt jetzt eine Ziellänge bis 60 Sekunden. Für echte Generierung verbinden wir später einen Videoanbieter; längere Clips können je nach Modell aus mehreren Szenen zusammengesetzt werden.':'The interface now supports a target length of up to 60 seconds. A video provider will be connected later for actual generation; longer clips may be assembled from multiple scenes depending on the model.',
'Dein nächstes Meisterwerk':'Your next masterpiece','Dein Video wird hier angezeigt':'Your video will appear here',
'Deine Videos. Deine Bühne.':'Your videos. Your stage.',
'Veröffentliche eigene Kreationen, entdecke Ideen anderer und entscheide selbst, was öffentlich sichtbar ist.':'Publish your creations, discover other ideas, and choose what is visible publicly.',
'Hier erscheinen öffentliche Videos der Zypher-Studio-Community. Private Projekte bleiben privat.':'Public videos from the Zypher Studio community will appear here. Private projects stay private.',
'Eine kreative Community mit klaren Grenzen':'A creative community with clear boundaries',
'Keine explizite Gewalt oder Gore, keine Darstellung oder Verherrlichung von Tötungen und keine Verherrlichung, Bewerbung oder Anleitung zu Drogenhandel und Drogenkonsum. Neutrale, nicht-anleitende fiktionale Szenen können im Kontext erlaubt sein.':'No graphic violence or gore, no depiction or glorification of killing, and no glorification, promotion, or instructions for drug trafficking or use. Neutral, non-instructional fictional scenes may be allowed in context.',
'Teile deine Kreation mit der Zypher-Studio-Community. Du behältst die Kontrolle über deine Inhalte.':'Share your creation with the Zypher Studio community. You remain in control of your content.',
'VIDEOTITEL':'VIDEO TITLE','BESCHREIBUNG':'DESCRIPTION',
'Ich bestätige, dass ich die Community-Regeln einhalte und die nötigen Rechte an meinem Video besitze.':'I confirm that I follow the community rules and own the necessary rights to my video.',
'Vor Veröffentlichung gibt es eine Inhaltsprüfung. Private Projekte werden nicht automatisch geteilt.':'Content is reviewed before publication. Private projects are never shared automatically.',
'Weiter zur Prüfung':'Continue to review','DEINE WERKZEUGE':'YOUR TOOLS',
'Passe Bewegung, Kamera, Stil, Audio und technische Details direkt für dein Video an. Die Bildrate ist bis maximal 60 FPS einstellbar.':'Adjust motion, camera, style, audio, and technical details for your video. The frame rate can be set up to 60 FPS.',
'BEWEGUNGSSTIL':'MOTION STYLE','Natürlich':'Natural','KAMERABEWEGUNG':'CAMERA MOVEMENT','BEWEGUNGSINTENSITÄT':'MOTION INTENSITY','KAMERA-GESCHWINDIGKEIT':'CAMERA SPEED',
'BLICKWINKEL':'VIEWING ANGLE','Augenhöhe':'Eye level','OBJEKTIV / BRENNWEITE':'LENS / FOCAL LENGTH','50 mm · Natürlich':'50 mm · Natural','SCHÄRFENTIEFE':'DEPTH OF FIELD','KAMERASTABILITÄT':'CAMERA STABILIZATION','VISUELLER STIL':'VISUAL STYLE','LICHTSTIMMUNG':'LIGHTING MOOD','FARBLOOK':'COLOR LOOK','Kühl':'Cool','DETAILGRAD':'DETAIL LEVEL',
'Musik auswählen':'Choose music','Umgebungsgeräusche und Effekte planen':'Plan ambient sounds and effects','Effekte hinzufügen':'Add effects','Wähle die gewünschte Bildrate. Mehr als 60 FPS sind nicht vorgesehen.':'Choose the desired frame rate. More than 60 FPS is not supported.',
'GENERIERUNGSQUALITÄT':'GENERATION QUALITY','Qualität priorisieren':'Prioritize quality','NEGATIVE PROMPT':'NEGATIVE PROMPT','SEED / REPRODUZIERBARKEIT':'SEED / REPRODUCIBILITY',
'SZENENPLANUNG':'SCENE PLANNING','Plane längere Videos Szene für Szene und behalte den Ablauf im Blick.':'Plan longer videos scene by scene and keep track of the sequence.',
'Szene hinzufügen':'Add scene','SZENENTITEL':'SCENE TITLE','SZENEN-PROMPT':'SCENE PROMPT','WIEDERVERWENDBARE FIGUREN':'REUSABLE CHARACTERS','LOKALER PROTOTYP':'LOCAL PROTOTYPE','CHARAKTERNAME':'CHARACTER NAME','AUSSEHEN & MERKMALE':'APPEARANCE & FEATURES',
'Deine Figuren erscheinen hier und können später mit Referenzbildern ergänzt werden.':'Your characters will appear here and can later be supplemented with reference images.',
'Prototyp: Charaktere bleiben vorerst nur während dieser Sitzung erhalten. Referenzbild-Upload und dauerhafte Speicherung kommen mit dem Backend.':'Prototype: Characters are currently kept only for this session. Reference image uploads and permanent storage will come with the backend.',
'Entwürfe, fertige Videos und gespeicherte Szenen an einem Ort.':'Drafts, finished videos, and saved scenes in one place.',
'Deine Entwürfe und generierten Videos werden später hier automatisch gesammelt.':'Your drafts and generated videos will be collected here automatically in the future.',
'ASSET-MANAGER':'ASSET MANAGER','Der Upload und die sichere Dateispeicherung werden später mit dem Backend aktiviert.':'Uploads and secure file storage will be enabled later with the backend.',
'AUSGABE':'OUTPUT','Lege schon jetzt fest, welche Exportoptionen Zypher Studio später anbieten soll.':'Set which export options Zypher Studio should offer later.',
'DATEIFORMAT':'FILE FORMAT','AUFLÖSUNG':'RESOLUTION','EXPORT-QUALITÄT':'EXPORT QUALITY','Hohe Qualität':'High quality','Kleine Dateigröße':'Small file size','Maximale Qualität':'Maximum quality','SICHTBARKEIT':'VISIBILITY','Öffentlich in der Community':'Public in the community',
'KONFIGURATION':'CONFIGURATION','Dein Konto, Datenschutz und deine persönlichen Studio-Vorgaben.':'Your account, privacy, and personal Studio preferences.',
'Optionen öffnen':'Open options','SUPPORT-CENTER':'SUPPORT CENTER','Antworten, Anleitungen und Kontaktmöglichkeiten für Zypher Studio.':'Answers, guides, and contact options for Zypher Studio.',
'Projekte durchsuchen...':'Search projects...','Zuletzt bearbeitet':'Recently edited','Alphabetisch':'Alphabetical','Erstellungsdatum':'Creation date','Alle':'All','Bilder':'Images','Videos':'Videos','Referenzen':'References','Deine Medien erscheinen hier':'Your media will appear here',
'Profil':'Profile','Konto & Login':'Account & login','Datenschutz':'Privacy','Benachrichtigungen':'Notifications','Darstellung':'Appearance','Sprache':'Language','Sicherheit':'Security',
'Erste Schritte':'Getting started','So erstellst du dein erstes KI-Video.':'How to create your first AI video.','Prompt-Leitfaden':'Prompt guide','So formulierst du gute Video-Prompts.':'How to write effective video prompts.','Community-Regeln':'Community guidelines','Was erlaubt ist und was nicht.':'What is and is not allowed.','Datenschutz & Sicherheit':'Privacy & security','Wie deine Projekte und Daten geschützt werden.':'How your projects and data are protected.',
'Noch nicht mit einem Benutzerkonto verbunden':'Not connected to a user account yet','Einstellungen übernehmen':'Apply settings','Entfernen':'Remove','Charakter anlegen':'Create character','Medien hochladen':'Upload media','Export-Einstellungen speichern':'Save export settings','Erstes Projekt anlegen':'Create your first project','Neues Projekt':'New project','Datei-Upload':'File upload','Export':'Export','Schließen':'Close','Menü öffnen':'Open menu','Menü schließen':'Close menu','Hinweis schließen':'Close notice','Sprache auswählen':'Choose language'
},
es: {
'Zypher Studio soll für alle frei zugänglich sein. Ohne Abo und ohne Paywall.':'Zypher Studio debe ser accesible para todos. Sin suscripción ni muro de pago.',
'Für alle kostenlos. Keine Abos. Keine Paywall.':'Gratis para todos. Sin suscripciones ni muros de pago.',
'Beschreibe, was du sehen möchtest.':'Describe lo que quieres ver.',
'Für längere Videos planen wir später mehrere Szenen und setzen sie zu einem Clip zusammen.':'Más adelante podrás planificar varias escenas y unirlas en un solo vídeo.',
'Studio-Grundgerüst steht!':'¡La base del estudio está lista!',
'Die Oberfläche unterstützt jetzt eine Ziellänge bis 60 Sekunden. Für echte Generierung verbinden wir später einen Videoanbieter; längere Clips können je nach Modell aus mehreren Szenen zusammengesetzt werden.':'La interfaz admite ahora una duración de hasta 60 segundos. Más adelante conectaremos un proveedor de vídeo para generar contenido; los clips largos podrán combinar varias escenas.',
'Dein nächstes Meisterwerk':'Tu próxima obra maestra','Dein Video wird hier angezeigt':'Tu vídeo aparecerá aquí',
'Deine Videos. Deine Bühne.':'Tus vídeos. Tu escenario.','Veröffentliche eigene Kreationen, entdecke Ideen anderer und entscheide selbst, was öffentlich sichtbar ist.':'Publica tus creaciones, descubre ideas y decide qué contenido es público.',
'Hier erscheinen öffentliche Videos der Zypher-Studio-Community. Private Projekte bleiben privat.':'Aquí aparecerán los vídeos públicos de la comunidad. Los proyectos privados seguirán siendo privados.',
'VIDEOTITEL':'TÍTULO DEL VÍDEO','BESCHREIBUNG':'DESCRIPCIÓN','Weiter zur Prüfung':'Continuar a revisión',
'DEINE WERKZEUGE':'TUS HERRAMIENTAS','BEWEGUNGSSTIL':'ESTILO DE MOVIMIENTO','Natürlich':'Natural','KAMERABEWEGUNG':'MOVIMIENTO DE CÁMARA','BEWEGUNGSINTENSITÄT':'INTENSIDAD DEL MOVIMIENTO','KAMERA-GESCHWINDIGKEIT':'VELOCIDAD DE CÁMARA','BLICKWINKEL':'ÁNGULO DE VISIÓN','Augenhöhe':'A la altura de los ojos','OBJEKTIV / BRENNWEITE':'OBJETIVO / DISTANCIA FOCAL','SCHÄRFENTIEFE':'PROFUNDIDAD DE CAMPO','KAMERASTABILITÄT':'ESTABILIZACIÓN DE CÁMARA','VISUELLER STIL':'ESTILO VISUAL','LICHTSTIMMUNG':'AMBIENTE DE ILUMINACIÓN','FARBLOOK':'ESTILO DE COLOR','Kühl':'Frío','DETAILGRAD':'NIVEL DE DETALLE','Musik auswählen':'Elegir música','Effekte hinzufügen':'Añadir efectos',
'GENERIERUNGSQUALITÄT':'CALIDAD DE GENERACIÓN','Qualität priorisieren':'Priorizar calidad','SZENENPLANUNG':'PLANIFICACIÓN DE ESCENAS','Szene hinzufügen':'Añadir escena','SZENENTITEL':'TÍTULO DE LA ESCENA','SZENEN-PROMPT':'PROMPT DE LA ESCENA','CHARAKTERNAME':'NOMBRE DEL PERSONAJE','AUSSEHEN & MERKMALE':'ASPECTO Y CARACTERÍSTICAS',
'Entwürfe, fertige Videos und gespeicherte Szenen an einem Ort.':'Borradores, vídeos terminados y escenas guardadas en un solo lugar.',
'ASSET-MANAGER':'GESTOR DE ARCHIVOS','AUSGABE':'EXPORTACIÓN','DATEIFORMAT':'FORMATO DE ARCHIVO','AUFLÖSUNG':'RESOLUCIÓN','EXPORT-QUALITÄT':'CALIDAD DE EXPORTACIÓN','Hohe Qualität':'Alta calidad','Kleine Dateigröße':'Archivo pequeño','Maximale Qualität':'Calidad máxima','SICHTBARKEIT':'VISIBILIDAD','Öffentlich in der Community':'Público en la comunidad',
'KONFIGURATION':'CONFIGURACIÓN','SUPPORT-CENTER':'CENTRO DE AYUDA','Antworten, Anleitungen und Kontaktmöglichkeiten für Zypher Studio.':'Respuestas, guías y formas de contacto de Zypher Studio.',
'Projekte durchsuchen...':'Buscar proyectos...','Zuletzt bearbeitet':'Modificado recientemente','Alphabetisch':'Alfabéticamente','Erstellungsdatum':'Fecha de creación','Alle':'Todos','Bilder':'Imágenes','Referenzen':'Referencias','Profil':'Perfil','Konto & Login':'Cuenta e inicio de sesión','Datenschutz':'Privacidad','Benachrichtigungen':'Notificaciones','Darstellung':'Apariencia','Sprache':'Idioma','Sicherheit':'Seguridad','Erste Schritte':'Primeros pasos','Prompt-Leitfaden':'Guía de prompts','Community-Regeln':'Normas de la comunidad','Datenschutz & Sicherheit':'Privacidad y seguridad','Entfernen':'Eliminar','Charakter anlegen':'Crear personaje','Medien hochladen':'Subir archivos','Export-Einstellungen speichern':'Guardar ajustes de exportación','Erstes Projekt anlegen':'Crear el primer proyecto','Neues Projekt':'Nuevo proyecto','Datei-Upload':'Subir archivo','Export':'Exportar','Optionen öffnen':'Abrir opciones','Einstellungen übernehmen':'Aplicar ajustes','Schließen':'Cerrar','Menü öffnen':'Abrir menú','Menü schließen':'Cerrar menú','Hinweis schließen':'Cerrar aviso','Sprache auswählen':'Elegir idioma'
},
fr: {
'Zypher Studio soll für alle frei zugänglich sein. Ohne Abo und ohne Paywall.':'Zypher Studio doit être accessible gratuitement à tous. Sans abonnement ni péage.',
'Für alle kostenlos. Keine Abos. Keine Paywall.':'Gratuit pour tous. Sans abonnement ni péage.',
'Beschreibe, was du sehen möchtest.':'Décrivez ce que vous souhaitez voir.',
'Für längere Videos planen wir später mehrere Szenen und setzen sie zu einem Clip zusammen.':'Vous pourrez bientôt planifier plusieurs scènes et les assembler en un seul clip.',
'Studio-Grundgerüst steht!':'La base du studio est prête !','Dein nächstes Meisterwerk':'Votre prochain chef-d’œuvre','Dein Video wird hier angezeigt':'Votre vidéo apparaîtra ici',
'Deine Videos. Deine Bühne.':'Vos vidéos. Votre scène.','Veröffentliche eigene Kreationen, entdecke Ideen anderer und entscheide selbst, was öffentlich sichtbar ist.':'Publiez vos créations, découvrez des idées et choisissez ce qui est visible publiquement.',
'VIDEOTITEL':'TITRE DE LA VIDÉO','BESCHREIBUNG':'DESCRIPTION','Weiter zur Prüfung':'Continuer vers la vérification',
'DEINE WERKZEUGE':'VOS OUTILS','BEWEGUNGSSTIL':'STYLE DE MOUVEMENT','Natürlich':'Naturel','KAMERABEWEGUNG':'MOUVEMENT DE CAMÉRA','BEWEGUNGSINTENSITÄT':'INTENSITÉ DU MOUVEMENT','KAMERA-GESCHWINDIGKEIT':'VITESSE DE LA CAMÉRA','BLICKWINKEL':'ANGLE DE VUE','Augenhöhe':'À hauteur des yeux','OBJEKTIV / BRENNWEITE':'OBJECTIF / DISTANCE FOCALE','SCHÄRFENTIEFE':'PROFONDEUR DE CHAMP','KAMERASTABILITÄT':'STABILISATION DE LA CAMÉRA','VISUELLER STIL':'STYLE VISUEL','LICHTSTIMMUNG':'AMBIANCE LUMINEUSE','FARBLOOK':'PALETTE DE COULEURS','Kühl':'Froid','DETAILGRAD':'NIVEAU DE DÉTAIL','Musik auswählen':'Choisir la musique','Effekte hinzufügen':'Ajouter des effets',
'GENERIERUNGSQUALITÄT':'QUALITÉ DE GÉNÉRATION','Qualität priorisieren':'Privilégier la qualité','SZENENPLANUNG':'PLANIFICATION DES SCÈNES','Szene hinzufügen':'Ajouter une scène','SZENENTITEL':'TITRE DE LA SCÈNE','SZENEN-PROMPT':'PROMPT DE LA SCÈNE','CHARAKTERNAME':'NOM DU PERSONNAGE','AUSSEHEN & MERKMALE':'APPARENCE ET CARACTÉRISTIQUES',
'Entwürfe, fertige Videos und gespeicherte Szenen an einem Ort.':'Brouillons, vidéos terminées et scènes enregistrées au même endroit.',
'ASSET-MANAGER':'GESTIONNAIRE DE MÉDIAS','AUSGABE':'EXPORTATION','DATEIFORMAT':'FORMAT DE FICHIER','AUFLÖSUNG':'RÉSOLUTION','EXPORT-QUALITÄT':'QUALITÉ D’EXPORTATION','Hohe Qualität':'Haute qualité','Kleine Dateigröße':'Fichier léger','Maximale Qualität':'Qualité maximale','SICHTBARKEIT':'VISIBILITÉ','Öffentlich in der Community':'Public dans la communauté',
'KONFIGURATION':'CONFIGURATION','SUPPORT-CENTER':'CENTRE D’ASSISTANCE','Antworten, Anleitungen und Kontaktmöglichkeiten für Zypher Studio.':'Réponses, guides et moyens de contacter Zypher Studio.',
'Projekte durchsuchen...':'Rechercher des projets...','Zuletzt bearbeitet':'Modifiés récemment','Alphabetisch':'Alphabétique','Erstellungsdatum':'Date de création','Alle':'Tout','Bilder':'Images','Referenzen':'Références','Profil':'Profil','Konto & Login':'Compte et connexion','Datenschutz':'Confidentialité','Benachrichtigungen':'Notifications','Darstellung':'Apparence','Sprache':'Langue','Sicherheit':'Sécurité','Erste Schritte':'Premiers pas','Prompt-Leitfaden':'Guide des prompts','Community-Regeln':'Règles de la communauté','Datenschutz & Sicherheit':'Confidentialité et sécurité','Entfernen':'Supprimer','Charakter anlegen':'Créer un personnage','Medien hochladen':'Importer des médias','Export-Einstellungen speichern':'Enregistrer les paramètres d’exportation','Erstes Projekt anlegen':'Créer le premier projet','Neues Projekt':'Nouveau projet','Datei-Upload':'Importer un fichier','Export':'Exporter','Optionen öffnen':'Ouvrir les options','Einstellungen übernehmen':'Appliquer les paramètres','Schließen':'Fermer','Menü öffnen':'Ouvrir le menu','Menü schließen':'Fermer le menu','Hinweis schließen':'Fermer la notification','Sprache auswählen':'Choisir la langue'
},
tr: {
'Zypher Studio soll für alle frei zugänglich sein. Ohne Abo und ohne Paywall.':'Zypher Studio herkes için ücretsiz ve erişilebilir olmalı. Abonelik veya ödeme duvarı yok.',
'Für alle kostenlos. Keine Abos. Keine Paywall.':'Herkes için ücretsiz. Abonelik yok. Ödeme duvarı yok.',
'Beschreibe, was du sehen möchtest.':'Ne görmek istediğini açıkla.',
'Für längere Videos planen wir später mehrere Szenen und setzen sie zu einem Clip zusammen.':'Daha uzun videolar için birden fazla sahne planlayıp tek klipte birleştirebileceksin.',
'Studio-Grundgerüst steht!':'Stüdyonun temeli hazır!','Dein nächstes Meisterwerk':'Sıradaki şaheseriniz','Dein Video wird hier angezeigt':'Videon burada görüntülenecek',
'Deine Videos. Deine Bühne.':'Videoların. Sahnen.','Veröffentliche eigene Kreationen, entdecke Ideen anderer und entscheide selbst, was öffentlich sichtbar ist.':'İçeriklerini yayınla, başkalarının fikirlerini keşfet ve nelerin herkese açık olacağını seç.',
'VIDEOTITEL':'VİDEO BAŞLIĞI','BESCHREIBUNG':'AÇIKLAMA','Weiter zur Prüfung':'İncelemeye devam et',
'DEINE WERKZEUGE':'ARAÇLARIN','BEWEGUNGSSTIL':'HAREKET STİLİ','Natürlich':'Doğal','KAMERABEWEGUNG':'KAMERA HAREKETİ','BEWEGUNGSINTENSITÄT':'HAREKET YOĞUNLUĞU','KAMERA-GESCHWINDIGKEIT':'KAMERA HIZI','BLICKWINKEL':'BAKIŞ AÇISI','Augenhöhe':'Göz hizası','OBJEKTIV / BRENNWEITE':'OBJEKTİF / ODAK UZAKLIĞI','SCHÄRFENTIEFE':'ALAN DERİNLİĞİ','KAMERASTABILITÄT':'KAMERA SABİTLEME','VISUELLER STIL':'GÖRSEL STİL','LICHTSTIMMUNG':'IŞIK ATMOSFERİ','FARBLOOK':'RENK GÖRÜNÜMÜ','Kühl':'Soğuk','DETAILGRAD':'AYRINTI DÜZEYİ','Musik auswählen':'Müzik seç','Effekte hinzufügen':'Efekt ekle',
'GENERIERUNGSQUALITÄT':'ÜRETİM KALİTESİ','Qualität priorisieren':'Kaliteye öncelik ver','SZENENPLANUNG':'SAHNE PLANLAMA','Szene hinzufügen':'Sahne ekle','SZENENTITEL':'SAHNE BAŞLIĞI','SZENEN-PROMPT':'SAHNE İSTEMİ','CHARAKTERNAME':'KARAKTER ADI','AUSSEHEN & MERKMALE':'GÖRÜNÜM VE ÖZELLİKLER',
'Entwürfe, fertige Videos und gespeicherte Szenen an einem Ort.':'Taslaklar, tamamlanmış videolar ve kayıtlı sahneler tek yerde.',
'ASSET-MANAGER':'MEDYA YÖNETİCİSİ','AUSGABE':'ÇIKTI','DATEIFORMAT':'DOSYA BİÇİMİ','AUFLÖSUNG':'ÇÖZÜNÜRLÜK','EXPORT-QUALITÄT':'DIŞA AKTARMA KALİTESİ','Hohe Qualität':'Yüksek kalite','Kleine Dateigröße':'Küçük dosya boyutu','Maximale Qualität':'Maksimum kalite','SICHTBARKEIT':'GÖRÜNÜRLÜK','Öffentlich in der Community':'Toplulukta herkese açık',
'KONFIGURATION':'YAPILANDIRMA','SUPPORT-CENTER':'DESTEK MERKEZİ','Antworten, Anleitungen und Kontaktmöglichkeiten für Zypher Studio.':'Zypher Studio için yanıtlar, kılavuzlar ve iletişim seçenekleri.',
'Projekte durchsuchen...':'Projelerde ara...','Zuletzt bearbeitet':'Son düzenlenen','Alphabetisch':'Alfabetik','Erstellungsdatum':'Oluşturulma tarihi','Alle':'Tümü','Bilder':'Görseller','Referenzen':'Referanslar','Profil':'Profil','Konto & Login':'Hesap ve giriş','Datenschutz':'Gizlilik','Benachrichtigungen':'Bildirimler','Darstellung':'Görünüm','Sprache':'Dil','Sicherheit':'Güvenlik','Erste Schritte':'Başlangıç','Prompt-Leitfaden':'İstem kılavuzu','Community-Regeln':'Topluluk kuralları','Datenschutz & Sicherheit':'Gizlilik ve güvenlik','Entfernen':'Kaldır','Charakter anlegen':'Karakter oluştur','Medien hochladen':'Medya yükle','Export-Einstellungen speichern':'Dışa aktarma ayarlarını kaydet','Erstes Projekt anlegen':'İlk projeyi oluştur','Neues Projekt':'Yeni proje','Datei-Upload':'Dosya yükleme','Export':'Dışa aktar','Optionen öffnen':'Seçenekleri aç','Einstellungen übernehmen':'Ayarları uygula','Schließen':'Kapat','Menü öffnen':'Menüyü aç','Menü schließen':'Menüyü kapat','Hinweis schließen':'Bildirimi kapat','Sprache auswählen':'Dil seç'
},
pt: {
'Zypher Studio soll für alle frei zugänglich sein. Ohne Abo und ohne Paywall.':'O Zypher Studio deve ser gratuito e acessível a todos. Sem assinatura nem barreira de pagamento.',
'Für alle kostenlos. Keine Abos. Keine Paywall.':'Gratuito para todos. Sem assinaturas. Sem barreiras de pagamento.',
'Beschreibe, was du sehen möchtest.':'Descreva o que deseja ver.',
'Für längere Videos planen wir später mehrere Szenen und juntamos sie zu einem Clip zusammen.':'Mais tarde, será possível planejar várias cenas e reuni-las em um único clipe.',
'Studio-Grundgerüst steht!':'A estrutura do estúdio está pronta!','Dein nächstes Meisterwerk':'Sua próxima obra-prima','Dein Video wird hier angezeigt':'Seu vídeo aparecerá aqui',
'Deine Videos. Deine Bühne.':'Seus vídeos. Seu palco.','Veröffentliche eigene Kreationen, entdecke Ideen anderer und entscheide selbst, was öffentlich sichtbar ist.':'Publique suas criações, descubra ideias e escolha o que ficará visível publicamente.',
'VIDEOTITEL':'TÍTULO DO VÍDEO','BESCHREIBUNG':'DESCRIÇÃO','Weiter zur Prüfung':'Continuar para revisão',
'DEINE WERKZEUGE':'SUAS FERRAMENTAS','BEWEGUNGSSTIL':'ESTILO DE MOVIMENTO','Natürlich':'Natural','KAMERABEWEGUNG':'MOVIMENTO DA CÂMERA','BEWEGUNGSINTENSITÄT':'INTENSIDADE DO MOVIMENTO','KAMERA-GESCHWINDIGKEIT':'VELOCIDADE DA CÂMERA','BLICKWINKEL':'ÂNGULO DE VISÃO','Augenhöhe':'Altura dos olhos','OBJEKTIV / BRENNWEITE':'LENTE / DISTÂNCIA FOCAL','SCHÄRFENTIEFE':'PROFUNDIDADE DE CAMPO','KAMERASTABILITÄT':'ESTABILIZAÇÃO DA CÂMERA','VISUELLER STIL':'ESTILO VISUAL','LICHTSTIMMUNG':'ATMOSFERA DE LUZ','FARBLOOK':'ESTILO DE COR','Kühl':'Frio','DETAILGRAD':'NÍVEL DE DETALHE','Musik auswählen':'Escolher música','Effekte hinzufügen':'Adicionar efeitos',
'GENERIERUNGSQUALITÄT':'QUALIDADE DE GERAÇÃO','Qualität priorisieren':'Priorizar qualidade','SZENENPLANUNG':'PLANEJAMENTO DE CENAS','Szene hinzufügen':'Adicionar cena','SZENENTITEL':'TÍTULO DA CENA','SZENEN-PROMPT':'PROMPT DA CENA','CHARAKTERNAME':'NOME DO PERSONAGEM','AUSSEHEN & MERKMALE':'APARÊNCIA E CARACTERÍSTICAS',
'Entwürfe, fertige Videos und gespeicherte Szenen an einem Ort.':'Rascunhos, vídeos finalizados e cenas salvas em um só lugar.',
'ASSET-MANAGER':'GERENCIADOR DE MÍDIA','AUSGABE':'SAÍDA','DATEIFORMAT':'FORMATO DO ARQUIVO','AUFLÖSUNG':'RESOLUÇÃO','EXPORT-QUALITÄT':'QUALIDADE DE EXPORTAÇÃO','Hohe Qualität':'Alta qualidade','Kleine Dateigröße':'Arquivo pequeno','Maximale Qualität':'Qualidade máxima','SICHTBARKEIT':'VISIBILIDADE','Öffentlich in der Community':'Público na comunidade',
'KONFIGURATION':'CONFIGURAÇÃO','SUPPORT-CENTER':'CENTRAL DE SUPORTE','Antworten, Anleitungen und Kontaktmöglichkeiten für Zypher Studio.':'Respostas, guias e formas de contato do Zypher Studio.',
'Projekte durchsuchen...':'Pesquisar projetos...','Zuletzt bearbeitet':'Editados recentemente','Alphabetisch':'Ordem alfabética','Erstellungsdatum':'Data de criação','Alle':'Todos','Bilder':'Imagens','Referenzen':'Referências','Profil':'Perfil','Konto & Login':'Conta e login','Datenschutz':'Privacidade','Benachrichtigungen':'Notificações','Darstellung':'Aparência','Sprache':'Idioma','Sicherheit':'Segurança','Erste Schritte':'Primeiros passos','Prompt-Leitfaden':'Guia de prompts','Community-Regeln':'Regras da comunidade','Datenschutz & Sicherheit':'Privacidade e segurança','Entfernen':'Remover','Charakter anlegen':'Criar personagem','Medien hochladen':'Enviar mídia','Export-Einstellungen speichern':'Salvar configurações de exportação','Erstes Projekt anlegen':'Criar primeiro projeto','Neues Projekt':'Novo projeto','Datei-Upload':'Enviar arquivo','Export':'Exportar','Optionen öffnen':'Abrir opções','Einstellungen übernehmen':'Aplicar configurações','Schließen':'Fechar','Menü öffnen':'Abrir menu','Menü schließen':'Fechar menu','Hinweis schließen':'Fechar aviso','Sprache auswählen':'Escolher idioma'
}
}
for (const [lang, entries] of Object.entries(completeTranslations)) words[lang] = {...words[lang], ...entries}

function tr(value:string, language:string) {
 const leading = value.match(/^\\s*/)?.[0] ?? ''
 const trailing = value.match(/\\s*$/)?.[0] ?? ''
 const key = value.trim()
 return leading + (words[language]?.[key] || key) + trailing
}
function LocalizedText({children,language}:{children:any;language:string}):any {
 if(typeof children==='string') return tr(children,language)
 if(Array.isArray(children)) return children.map((item,index)=><LocalizedText key={index} language={language}>{item}</LocalizedText>)
 if(children && typeof children==='object' && children.props) {
  const props:any={...children.props}
  for(const key of ['placeholder','aria-label','title']) if(typeof props[key]==='string') props[key]=tr(props[key],language)
  if(props.children!==undefined) props.children=<LocalizedText language={language}>{props.children}</LocalizedText>
  return React.cloneElement(children,props)
 }
 return children
}
export default function App() {
 const [language,setLanguage]=useState(()=>{try{const saved=localStorage.getItem('zypher-language');if(saved)return saved;const detected=navigator.language.slice(0,2);return languageLabels[detected]?detected:'de'}catch{return 'de'}})
 useEffect(()=>{try{localStorage.setItem('zypher-language',language)}catch{}},[language])
 return <AppContent language={language} setLanguage={setLanguage}/>
}
function AppContent({language,setLanguage}:{language:string;setLanguage:(value:string)=>void}) {
  const [prompt, setPrompt] = useState('')
  const [ratio, setRatio] = useState('16:9')
  const [duration, setDuration] = useState('10 Sek.')
  const [model, setModel] = useState('Zypher Motion')
  const [notice, setNotice] = useState(false)
  const [menuOpen, setMenuOpen] = useState(false)
  const [authOpen, setAuthOpen] = useState(false)
  const [publishOpen, setPublishOpen] = useState(false)
  const [authNotice, setAuthNotice] = useState('')
  const [publishNotice, setPublishNotice] = useState('')
  const [publicTitle, setPublicTitle] = useState('')
  const [publicDescription, setPublicDescription] = useState('')
  const [policyAccepted, setPolicyAccepted] = useState(false)

  return (
    <LocalizedText language={language}><div className="app-shell">
      <aside className={`sidebar ${menuOpen ? 'sidebar-open' : ''}`}>
        <div className="brand"><div className="brand-mark"><Aperture size={21}/></div><span className="brand-wordmark">ZYPHER <span className="brand-ai">STUDIO</span></span></div>
        <div className="workspace-label">WORKSPACE <ChevronDown size={13}/></div>
        <button className="workspace-switch"><div className="workspace-avatar">Z</div><span>Mein Workspace</span><ChevronDown size={15}/></button>
        <div className="nav-label">MENÜ</div>
        <nav className="nav-list">
          <a className="nav-item active" href="#studio"><WandSparkles size={18}/> Video Studio <span className="nav-dot"/></a>
          <a className="nav-item" href="#projects"><Layers3 size={18}/> Meine Projekte</a>
          <a className="nav-item" href="#assets"><FolderOpen size={18}/> Medienbibliothek</a>
          <a className="nav-item" href="#storyboard"><Clapperboard size={18}/> Storyboard</a>
          <a className="nav-item" href="#community"><Globe2 size={18}/> Community</a>
        </nav>
        <div className="sidebar-bottom">
          <div className="free-card"><div className="free-card-icon"><Sparkles size={16}/></div><div><strong>100 % kostenlos</strong><p>Zypher Studio soll für alle frei zugänglich sein. Ohne Abo und ohne Paywall.</p></div><span className="free-pill">FREE</span></div>
          <a className="nav-item" href="#settings"><Settings2 size={18}/> Einstellungen</a>
          <a className="nav-item" href="#help"><HelpCircle size={18}/> Hilfe & Support</a>
          <div className="profile"><div className="profile-avatar">Z</div><div><strong>Zypher</strong><small>Free Workspace</small></div><button aria-label="Profiloptionen"><ChevronDown size={16}/></button></div>
        </div>
      </aside>

      <main className="main-area" id="studio">
        <header className="topbar"><button className="mobile-menu" onClick={() => setMenuOpen(!menuOpen)} aria-label="Menü öffnen"><Menu/></button><div className="breadcrumb">Workspace <span>/</span> <strong>Video Studio</strong></div><div className="top-actions"><label className="language-picker" title="Sprache"><Globe2 size={14}/><select aria-label="Sprache auswählen" value={language} onChange={e=>setLanguage(e.target.value)}>{Object.entries(languageLabels).map(([code,label])=><option key={code} value={code}>{label}</option>)}</select></label><span className="status-pill"><i/> Studio Preview</span><button className="login-button" onClick={()=>{setAuthNotice('');setAuthOpen(true)}}><UserRound size={15}/> Anmelden</button></div></header>
        <div className="content">
          <section className="welcome"><div><div className="eyebrow"><Sparkles size={14}/> DEIN KREATIVER KI-SPACE</div><h1>Deine Ideen. <span>In Bewegung.</span></h1><p>Verwandle deine Vorstellungskraft in beeindruckende Videos.</p><div className="free-promise"><Sparkles size={13}/> Für alle kostenlos. Keine Abos. Keine Paywall.</div></div><div className="welcome-orb"><div className="orb-ring ring-one"/><div className="orb-ring ring-two"/><Sparkles size={28}/></div></section>

          <section className="studio-grid">
            <div className="create-panel panel">
              <div className="panel-heading"><div className="heading-icon"><WandSparkles size={18}/></div><div><h2>Video erstellen</h2><p>Beschreibe, was du sehen möchtest.</p></div><span className="step-label">01 / CREATE</span></div>
              <label className="field-label" htmlFor="prompt">DEIN PROMPT</label>
              <div className="prompt-wrap"><textarea id="prompt" value={prompt} onChange={e => {setPrompt(e.target.value); setNotice(false)}} placeholder="Eine filmreife Kamerafahrt durch eine futuristische Stadt bei Nacht. Neonlichter spiegeln sich auf dem regennassen Asphalt..." maxLength={1200}/><div className="prompt-footer"><span><Sparkles size={14}/> Tipp: Beschreibe Motiv, Bewegung, Licht und Stimmung.</span><small>{prompt.length}/1200</small></div></div>
              <div className="settings-row">
                <div className="setting-group"><label className="field-label">FORMAT</label><div className="choice-row">{['16:9','9:16','1:1'].map(v=><button key={v} onClick={()=>setRatio(v)} className={`choice ${ratio===v?'selected':''}`}><span className={`ratio-icon ratio-${v.replace(':','')}`}/>{v}</button>)}</div></div>
                <div className="setting-group duration-group"><label className="field-label">VIDEO-LÄNGE <span className="duration-cap">BIS ZU 60 SEK.</span></label><div className="choice-row duration-choices">{['5 Sek.','10 Sek.','15 Sek.','20 Sek.','30 Sek.','45 Sek.','60 Sek.'].map(v=><button key={v} onClick={()=>setDuration(v)} className={`choice ${duration===v?'selected':''}`}><Clock3 size={13}/>{v}</button>)}</div><p className="duration-help">Für längere Videos planen wir später mehrere Szenen und setzen sie zu einem Clip zusammen.</p></div>
              </div>
              <div className="model-select"><div><span className="field-label">KI-MODELL</span><div className="model-name"><div className="model-symbol"><Aperture size={16}/></div><strong>{model}</strong><span className="model-tag">BETA</span></div></div><select value={model} onChange={e=>setModel(e.target.value)} aria-label="KI-Modell"><option>Zypher Motion</option><option>Zypher Cinema</option><option>Zypher Fast</option></select></div>
              <CreativeControls />
              <button className="generate-button" onClick={()=>setNotice(true)}><Sparkles size={18}/> Video generieren <span>→</span></button>
              {notice && <div className="notice"><div className="notice-icon"><InfoIcon/></div><div><strong>Studio-Grundgerüst steht!</strong><p>Die Oberfläche unterstützt jetzt eine Ziellänge bis 60 Sekunden. Für echte Generierung verbinden wir später einen Videoanbieter; längere Clips können je nach Modell aus mehreren Szenen zusammengesetzt werden.</p></div><button onClick={()=>setNotice(false)} aria-label="Hinweis schließen"><X size={15}/></button></div>}
              <p className="fine-print">Mit dem Generieren stimmst du unseren Nutzungsbedingungen zu.</p>
            </div>

            <div className="preview-panel panel"><div className="preview-heading"><div><h2>Vorschau</h2><p>Dein kreatives Ergebnis erscheint hier.</p></div><span className="preview-live"><i/> LIVE PREVIEW</span></div><div className="preview-screen"><div className="preview-grid"/><div className="preview-glow glow-a"/><div className="preview-glow glow-b"/><div className="preview-center"><div className="preview-play"><Play size={22} fill="currentColor"/></div><strong>Dein nächstes Meisterwerk</strong><span>Dein Video wird hier angezeigt</span></div><div className="preview-corner">ZY / 001</div></div><div className="preview-meta"><div><span>FORMAT</span><strong>{ratio}</strong></div><div><span>DAUER</span><strong>{duration}</strong></div><div><span>MAX. ZIELLÄNGE</span><strong>60 Sek.</strong></div></div></div>
          </section>

          <section className="examples-section" id="library"><div className="section-title"><div><div className="eyebrow">INSPIRATION</div><h2>Starte mit einer Idee</h2></div><button className="text-button" onClick={()=>setPrompt('Ein filmischer Clip mit dynamischer Kamerafahrt, atmosphärischem Licht und detailreicher Umgebung.')}>Beispiel-Prompt nutzen <ArrowUpRight size={15}/></button></div><div className="example-grid">{examples.map((item,i)=><button className="example-card" key={item.title} onClick={()=>setPrompt(['Eine futuristische Großstadt bei Nacht, Neonlichter spiegeln sich auf nassem Asphalt, langsame filmische Kamerafahrt.','Ein dichter, mystischer Wald im Morgennebel, Sonnenstrahlen brechen durch die Baumkronen, ruhige Kamerabewegung.','Eine futuristische Welt mit schwebender Architektur und leuchtenden Energielinien, dynamische Kamerafahrt.'][i])}><div className={`example-art art-${item.art}`}><div className="art-shape"/><div className="art-caption"><Film size={14}/> PROMPT IDEE 0{i+1}</div><div className="art-play"><Play size={15} fill="currentColor"/></div></div><div className="example-info"><div><strong>{item.title}</strong><span>{item.type}</span></div><Plus size={18}/></div></button>)}</div></section>
          <section className="community-section panel" id="community">
            <div className="section-title"><div><div className="eyebrow"><Globe2 size={13}/> ZYPHER COMMUNITY</div><h2>Deine Videos. Deine Bühne.</h2><p className="community-intro">Veröffentliche eigene Kreationen, entdecke Ideen anderer und entscheide selbst, was öffentlich sichtbar ist.</p></div><button className="publish-button" onClick={()=>{setPublishNotice('');setPublishOpen(true)}}><Upload size={15}/> Video veröffentlichen</button></div>
            <div className="community-empty"><div className="community-empty-icon"><Film size={23}/></div><strong>Die Community startet bald</strong><span>Hier erscheinen öffentliche Videos der Zypher-Studio-Community. Private Projekte bleiben privat.</span></div>
            <div className="safety-strip"><ShieldCheck size={17}/><div><strong>Eine kreative Community mit klaren Grenzen</strong><p>Keine explizite Gewalt oder Gore, keine Darstellung oder Verherrlichung von Tötungen und keine Verherrlichung, Bewerbung oder Anleitung zu Drogenhandel und Drogenkonsum. Neutrale, nicht-anleitende fiktionale Szenen können im Kontext erlaubt sein.</p></div></div>
          </section>
          <ToolWorkspace />
          <footer className="footer"><span>© 2026 Zypher Studio</span><span>100 % kostenlos für alle <Sparkles size={12}/></span><span>Version 0.1.0 · Preview</span></footer>
        </div>
      </main>
      {authOpen && <div className="modal-backdrop" onClick={()=>setAuthOpen(false)}><section className="zypher-modal" role="dialog" aria-modal="true" aria-labelledby="auth-title" onClick={e=>e.stopPropagation()}><button className="modal-close" onClick={()=>setAuthOpen(false)} aria-label="Schließen"><X size={18}/></button><div className="modal-symbol"><UserRound size={22}/></div><h2 id="auth-title">Willkommen bei Zypher Studio</h2><p className="modal-subtitle">Erstelle kostenlos dein Konto oder melde dich an.</p><div className="provider-list">{[['G','Google'],['●','Apple'],['▦','Microsoft'],['◉','Discord'],['@','E-Mail']].map(([icon,name])=><button key={name} onClick={()=>setAuthNotice(name+'-Anmeldung wird nach Einrichtung des Authentifizierungs-Backends aktiviert.')}><span className="provider-letter">{icon}</span> Weiter mit {name}</button>)}</div><p className="modal-note"><LockKeyhole size={13}/> Sicherer Login. Keine kostenpflichtigen Abos.</p><p className="modal-note">Eine direkte Anmeldung mit ChatGPT ist kein allgemein verfügbarer Login-Standard. Eine unterstützte OpenAI-Integration prüfen wir separat.</p>{authNotice && <div className="modal-notice">{authNotice}</div>}</section></div>}
      {publishOpen && <div className="modal-backdrop" onClick={()=>setPublishOpen(false)}><section className="zypher-modal publish-modal" role="dialog" aria-modal="true" aria-labelledby="publish-title" onClick={e=>e.stopPropagation()}><button className="modal-close" onClick={()=>setPublishOpen(false)} aria-label="Schließen"><X size={18}/></button><div className="modal-symbol"><Globe2 size={22}/></div><h2 id="publish-title">Video veröffentlichen</h2><p className="modal-subtitle">Teile deine Kreation mit der Zypher-Studio-Community. Du behältst die Kontrolle über deine Inhalte.</p><label className="field-label" htmlFor="public-title">VIDEOTITEL</label><input id="public-title" value={publicTitle} onChange={e=>setPublicTitle(e.target.value)} placeholder="Gib deinem Video einen Titel"/><label className="field-label" htmlFor="public-description">BESCHREIBUNG</label><textarea id="public-description" value={publicDescription} onChange={e=>setPublicDescription(e.target.value)} placeholder="Worum geht es in deinem Video?"/><label className="policy-check"><input type="checkbox" checked={policyAccepted} onChange={e=>setPolicyAccepted(e.target.checked)}/> Ich bestätige, dass ich die Community-Regeln einhalte und die nötigen Rechte an meinem Video besitze.</label><div className="publish-privacy"><LockKeyhole size={15}/> Vor Veröffentlichung gibt es eine Inhaltsprüfung. Private Projekte werden nicht automatisch geteilt.</div><button className="generate-button" disabled={!publicTitle.trim() || !policyAccepted} onClick={()=>setPublishNotice('Die Veröffentlichungsmaske ist vorbereitet. Konten, Upload, Moderation und öffentliche Galerie werden mit dem Backend aktiviert.')}>Weiter zur Prüfung <span>→</span></button>{publishNotice && <div className="modal-notice">{publishNotice}</div>}</section></div>}
      {menuOpen && <button className="mobile-scrim" onClick={()=>setMenuOpen(false)} aria-label="Menü schließen"/>}
    </div></LocalizedText>
  )
}

function InfoIcon() {
  return <ImageIcon size={17}/>
}

function CreativeControls() {
  const [activeTab, setActiveTab] = useState('motion')
  const [toolNotice, setToolNotice] = useState('')
  const [negativePrompt, setNegativePrompt] = useState('')
  const [cameraMove, setCameraMove] = useState('Cinematic Dolly')
  const [motion, setMotion] = useState('Natürlich')
  const [quality, setQuality] = useState('Hoch')
  const [fps, setFps] = useState('30 FPS')
  const preview = (name: string) => setToolNotice(name + ' ist als Oberfläche vorbereitet. Die technische Anbindung folgt in einem späteren Entwicklungsschritt.')
  return <>
    <section className="tool-suite" id="tools">
      <div className="section-title"><div><div className="eyebrow"><SlidersHorizontal size={13}/> DEINE WERKZEUGE</div><h2>Kreativ-Tools</h2><p className="tool-intro">Passe Bewegung, Kamera, Stil, Audio und technische Details direkt für dein Video an. Die Bildrate ist bis maximal 60 FPS einstellbar.</p></div><span className="preview-tag">UI-VORSCHAU</span></div>
      <div className="tool-tabs">
        {[['motion','Bewegung'],['camera','Kamera'],['look','Look & Stil'],['audio','Audio'],['advanced','Erweitert']].map(([id,label])=><button key={id} className={activeTab===id?'active':''} onClick={()=>setActiveTab(id)}>{label}</button>)}
      </div>
      <div className="tool-panel panel">
        {activeTab==='motion' && <div className="tool-grid"><div><label className="field-label">BEWEGUNGSSTIL</label><select value={motion} onChange={e=>setMotion(e.target.value)}><option>Natürlich</option><option>Sanft & ruhig</option><option>Dynamisch</option><option>Action / schnell</option><option>Zeitlupe</option></select></div><div><label className="field-label">KAMERABEWEGUNG</label><select value={cameraMove} onChange={e=>setCameraMove(e.target.value)}><option>Cinematic Dolly</option><option>Tracking Shot</option><option>Orbit / 360°</option><option>Crane / Schwenk</option><option>Handkamera</option><option>Statische Kamera</option></select></div><div><label className="field-label">BEWEGUNGSINTENSITÄT</label><input type="range" min="0" max="100" defaultValue="55"/></div><div><label className="field-label">KAMERA-GESCHWINDIGKEIT</label><input type="range" min="0" max="100" defaultValue="45"/></div></div>}
        {activeTab==='camera' && <div className="tool-grid"><div><label className="field-label">BLICKWINKEL</label><select><option>Augenhöhe</option><option>Low Angle</option><option>High Angle</option><option>Vogelperspektive</option><option>Froschperspektive</option></select></div><div><label className="field-label">OBJEKTIV / BRENNWEITE</label><select><option>35 mm · Cinematic</option><option>18 mm · Weitwinkel</option><option>50 mm · Natürlich</option><option>85 mm · Portrait</option><option>Teleobjektiv</option><option>Makro</option></select></div><div><label className="field-label">SCHÄRFENTIEFE</label><select><option>Filmisch / Bokeh</option><option>Durchgehend scharf</option><option>Sehr geringe Tiefe</option></select></div><div><label className="field-label">KAMERASTABILITÄT</label><select><option>Stabilisiert</option><option>Leichte Handkamera</option><option>Dokumentarisch</option></select></div></div>}
        {activeTab==='look' && <div className="tool-grid"><div><label className="field-label">VISUELLER STIL</label><select><option>Fotorealistisch</option><option>Film / Kino</option><option>Anime</option><option>3D-Animation</option><option>Illustration</option><option>Dokumentarisch</option></select></div><div><label className="field-label">LICHTSTIMMUNG</label><select><option>Natürlich</option><option>Golden Hour</option><option>Neon / Nacht</option><option>Dramatisch</option><option>Soft Studio</option></select></div><div><label className="field-label">FARBLOOK</label><select><option>Neutral</option><option>Teal & Orange</option><option>Kühl</option><option>Warm</option><option>Monochrom</option></select></div><div><label className="field-label">DETAILGRAD</label><select value={quality} onChange={e=>setQuality(e.target.value)}><option>Standard</option><option>Hoch</option><option>Ultra</option></select></div></div>}
        {activeTab==='audio' && <div className="tool-grid"><div className="tool-feature"><Music2/><strong>Musik & Soundtrack</strong><span>Musikstil, Stimmung und Tempo festlegen</span><button onClick={()=>preview('Musikbibliothek')}>Musik auswählen</button></div><div className="tool-feature"><Mic/><strong>Voice-over & Sprache</strong><span>Sprecher, Sprache und Text vorbereiten</span><button onClick={()=>preview('Voice-over')}>Stimme konfigurieren</button></div><div className="tool-feature"><AudioLines/><strong>Soundeffekte</strong><span>Umgebungsgeräusche und Effekte planen</span><button onClick={()=>preview('Soundeffekte')}>Effekte hinzufügen</button></div></div>}
        {activeTab==='advanced' && <div className="tool-grid"><div><label className="field-label">BILDRATE · MAX. 60 FPS</label><select value={fps} onChange={e=>setFps(e.target.value)}><option>15 FPS</option><option>30 FPS</option><option>45 FPS</option><option>60 FPS</option></select><p className="field-hint">Wähle die gewünschte Bildrate. Mehr als 60 FPS sind nicht vorgesehen.</p></div><div><label className="field-label">GENERIERUNGSQUALITÄT</label><select><option>Ausgewogen</option><option>Qualität priorisieren</option><option>Geschwindigkeit priorisieren</option></select></div><div><label className="field-label">NEGATIVE PROMPT</label><textarea className="tool-textarea" value={negativePrompt} onChange={e=>setNegativePrompt(e.target.value)} placeholder="Was soll im Video vermieden werden?"/></div><div><label className="field-label">SEED / REPRODUZIERBARKEIT</label><input placeholder="Automatisch oder feste Seed-ID"/></div></div>}
        <div className="tool-footer"><span>Aktuelle Auswahl: {motion} · {cameraMove} · {fps}</span><button onClick={()=>preview('Werkzeug-Einstellungen')}>Einstellungen übernehmen <ArrowUpRight size={14}/></button></div>
        {toolNotice && <div className="modal-notice">{toolNotice}</div>}
      </div>
    </section>
  </>
}

function ToolWorkspace() {
  const [, setToolNotice] = useState('')
  const [projectSearch, setProjectSearch] = useState('')
  const [assetFilter, setAssetFilter] = useState('Alle')
  const [settingsTab, setSettingsTab] = useState('Profil')
  const [scenes, setScenes] = useState([
    { id: 1, title: 'Einführung & Establishing Shot', prompt: 'Zeige den Schauplatz und führe die Stimmung ein.', duration: 5 },
    { id: 2, title: 'Hauptaktion & Bewegung', prompt: 'Die Hauptfigur tritt in Aktion; die Kamera folgt dynamisch.', duration: 5 },
    { id: 3, title: 'Abschluss & Übergang', prompt: 'Ein prägnanter Abschluss mit filmischem Übergang.', duration: 5 },
  ])
  const [characters, setCharacters] = useState<{id:number;name:string;description:string}[]>([])
  const [characterName, setCharacterName] = useState('')
  const [characterDescription, setCharacterDescription] = useState('')
  const [workspaceNotice, setWorkspaceNotice] = useState('')
  const preview = (name: string) => setToolNotice(name + ' ist als Oberfläche vorbereitet. Die technische Anbindung folgt in einem späteren Entwicklungsschritt.')
  return <>
    <section className="workspace-section" id="storyboard">
      <div className="section-title"><div><div className="eyebrow"><Clapperboard size={13}/> SZENENPLANUNG</div><h2>Storyboard & Szenen</h2><p className="tool-intro">Plane längere Videos Szene für Szene und behalte den Ablauf im Blick.</p></div><button className="publish-button" onClick={()=>preview('Neue Szene')}><Plus size={15}/> Szene hinzufügen</button></div>
      <div className="scene-editor-toolbar">
        <span><strong>{scenes.length} Szenen</strong> · Gesamtlänge: {scenes.reduce((sum, scene) => sum + scene.duration, 0)} Sek.</span>
        <button className="publish-button" onClick={()=>setScenes(current=>[...current,{id:Date.now(),title:'Neue Szene',prompt:'Beschreibe, was in dieser Szene passiert.',duration:5}])}><Plus size={14}/> Szene hinzufügen</button>
      </div>
      <div className="scene-grid">{scenes.map((scene,index)=><div className="scene-card" key={scene.id}>
        <div className="scene-card-top"><div className="scene-number">SZENE {String(index+1).padStart(2,'0')}</div><button className="scene-remove" aria-label="Szene entfernen" disabled={scenes.length===1} onClick={()=>setScenes(current=>current.filter(item=>item.id!==scene.id))}>Entfernen</button></div>
        <div className="scene-placeholder"><Film size={22}/><span>Storyboard-Bild folgt</span></div>
        <label className="field-label">SZENENTITEL</label><input className="scene-input" value={scene.title} onChange={e=>setScenes(current=>current.map(item=>item.id===scene.id?{...item,title:e.target.value}:item))}/>
        <label className="field-label">SZENEN-PROMPT</label><textarea className="scene-prompt" value={scene.prompt} onChange={e=>setScenes(current=>current.map(item=>item.id===scene.id?{...item,prompt:e.target.value}:item))}/>
        <label className="field-label">DAUER</label><select className="scene-duration" value={scene.duration} onChange={e=>setScenes(current=>current.map(item=>item.id===scene.id?{...item,duration:Number(e.target.value)}:item))}>{[3,5,8,10,15,20].map(seconds=><option key={seconds} value={seconds}>{seconds} Sekunden</option>)}</select>
      </div>)}</div>
      <section className="character-manager panel">
        <div className="character-manager-heading"><div><div className="eyebrow"><UserRoundPlus size={13}/> WIEDERVERWENDBARE FIGUREN</div><h3>Charakter-Verwaltung</h3><p>Lege Figuren mit festen Merkmalen an und verwende ihre Beschreibung in deiner Szenenplanung.</p></div><span className="preview-tag">LOKALER PROTOTYP</span></div>
        <div className="character-form">
          <div><label className="field-label" htmlFor="character-name">CHARAKTERNAME</label><input id="character-name" value={characterName} onChange={e=>setCharacterName(e.target.value)} placeholder="z. B. Alex"/></div>
          <div><label className="field-label" htmlFor="character-description">AUSSEHEN & MERKMALE</label><textarea id="character-description" value={characterDescription} onChange={e=>setCharacterDescription(e.target.value)} placeholder="Frisur, Kleidung, Gesichtszüge und besondere Merkmale ..."/></div>
          <button className="publish-button" disabled={!characterName.trim()} onClick={()=>{setCharacters(current=>[...current,{id:Date.now(),name:characterName.trim(),description:characterDescription.trim()}]);setCharacterName('');setCharacterDescription('');setWorkspaceNotice('Charakter wurde für diese Sitzung hinzugefügt. Dauerhafte Speicherung folgt mit dem Backend.')}}><Plus size={14}/> Charakter anlegen</button>
        </div>
        {characters.length===0?<div className="character-empty"><UserRoundPlus size={20}/><strong>Noch keine Charaktere angelegt</strong><span>Deine Figuren erscheinen hier und können später mit Referenzbildern ergänzt werden.</span></div>:<div className="character-list">{characters.map(character=><article className="character-card" key={character.id}><div className="character-avatar"><UserRound size={18}/></div><div><strong>{character.name}</strong><p>{character.description||'Noch keine Merkmale hinterlegt.'}</p></div><button onClick={()=>setCharacters(current=>current.filter(item=>item.id!==character.id))}>Entfernen</button></article>)}</div>}
        {workspaceNotice && <div className="modal-notice">{workspaceNotice}</div>}
        <p className="character-footnote"><LockKeyhole size={12}/> Prototyp: Charaktere bleiben vorerst nur während dieser Sitzung erhalten. Referenzbild-Upload und dauerhafte Speicherung kommen mit dem Backend.</p>
      </section>
    </section>

    <section className="workspace-section" id="projects">
      <div className="section-title"><div><div className="eyebrow"><FolderOpen size={13}/> WORKSPACE</div><h2>Meine Projekte</h2><p className="tool-intro">Entwürfe, fertige Videos und gespeicherte Szenen an einem Ort.</p></div><button className="publish-button" onClick={()=>preview('Neues Projekt')}><FolderPlus size={15}/> Neues Projekt</button></div>
      <div className="library-toolbar"><div className="search-field"><Search size={15}/><input value={projectSearch} onChange={e=>setProjectSearch(e.target.value)} placeholder="Projekte durchsuchen..."/></div><select><option>Zuletzt bearbeitet</option><option>Alphabetisch</option><option>Erstellungsdatum</option></select></div>
      <div className="project-empty"><div><FolderOpen size={25}/></div><strong>Noch keine Projekte gespeichert</strong><span>Deine Entwürfe und generierten Videos werden später hier automatisch gesammelt.</span><button onClick={()=>preview('Projekt erstellen')}>Erstes Projekt anlegen <Plus size={14}/></button></div>
    </section>

    <section className="workspace-section" id="assets">
      <div className="section-title"><div><div className="eyebrow"><ImageIcon size={13}/> ASSET-MANAGER</div><h2>Medienbibliothek</h2><p className="tool-intro">Verwalte Uploads, Referenzbilder, Audio und exportierte Dateien.</p></div><button className="publish-button" onClick={()=>preview('Datei-Upload')}><Upload size={15}/> Medien hochladen</button></div>
      <div className="asset-filters">{['Alle','Bilder','Videos','Audio','Referenzen'].map(v=><button className={assetFilter===v?'active':''} key={v} onClick={()=>setAssetFilter(v)}>{v}</button>)}</div>
      <div className="project-empty asset-empty"><div><FileVideo size={25}/></div><strong>Deine Medien erscheinen hier</strong><span>Der Upload und die sichere Dateispeicherung werden später mit dem Backend aktiviert.</span></div>
    </section>

    <section className="workspace-section" id="export">
      <div className="section-title"><div><div className="eyebrow"><Download size={13}/> AUSGABE</div><h2>Export & Teilen</h2><p className="tool-intro">Lege schon jetzt fest, welche Exportoptionen Zypher Studio später anbieten soll.</p></div></div>
      <div className="export-grid"><div><label className="field-label">DATEIFORMAT</label><select><option>MP4 · H.264</option><option>MP4 · H.265</option><option>WebM</option><option>MOV</option></select></div><div><label className="field-label">AUFLÖSUNG</label><select><option>1080p · Full HD</option><option>720p · HD</option><option>1440p · 2K</option><option>2160p · 4K</option></select></div><div><label className="field-label">EXPORT-QUALITÄT</label><select><option>Hohe Qualität</option><option>Kleine Dateigröße</option><option>Maximale Qualität</option></select></div><div><label className="field-label">SICHTBARKEIT</label><select><option>Privat</option><option>Nur mit Link</option><option>Öffentlich in der Community</option></select></div></div>
      <button className="generate-button export-action" onClick={()=>preview('Export')}>Export-Einstellungen speichern <Download size={16}/></button>
    </section>

    <section className="workspace-section" id="settings">
      <div className="section-title"><div><div className="eyebrow"><Settings2 size={13}/> KONFIGURATION</div><h2>Einstellungen</h2><p className="tool-intro">Dein Konto, Datenschutz und deine persönlichen Studio-Vorgaben.</p></div></div>
      <div className="settings-layout"><div className="settings-menu">{['Profil','Konto & Login','Datenschutz','Benachrichtigungen','Darstellung','Sprache','Sicherheit'].map(v=><button className={settingsTab===v?'active':''} key={v} onClick={()=>setSettingsTab(v)}>{v}</button>)}</div><div className="settings-content"><strong>{settingsTab}</strong><p>Die Einstellungen für {settingsTab.toLowerCase()} werden hier verwaltet, sobald Konten und Backend angebunden sind.</p><div className="setting-placeholder"><LockKeyhole size={17}/> Noch nicht mit einem Benutzerkonto verbunden</div><button onClick={()=>preview(settingsTab+'-Einstellungen')}>Optionen öffnen <ArrowUpRight size={13}/></button></div></div>
    </section>

    <section className="workspace-section" id="help">
      <div className="section-title"><div><div className="eyebrow"><CircleHelp size={13}/> SUPPORT-CENTER</div><h2>Hilfe & Support</h2><p className="tool-intro">Antworten, Anleitungen und Kontaktmöglichkeiten für Zypher Studio.</p></div></div>
      <div className="help-grid">{[['Erste Schritte','So erstellst du dein erstes KI-Video.'],['Prompt-Leitfaden','So formulierst du gute Video-Prompts.'],['Community-Regeln','Was erlaubt ist und was nicht.'],['Datenschutz & Sicherheit','Wie deine Projekte und Daten geschützt werden.']].map(([title,desc])=><button key={title} onClick={()=>preview(title)}><CircleHelp size={17}/><strong>{title}</strong><span>{desc}</span><ArrowUpRight size={13}/></button>)}</div>
    </section>
  </>
}
