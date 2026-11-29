# QuasselPage

Lässt dir **PDFs und Webseiten** vorlesen – lokal auf dem eigenen Rechner, ohne Cloud, FOSS (AGPL-3.0).
Du siehst beim Zuhören immer, wo im Dokument die Stimme gerade ist, und kannst per Klick an jede Stelle springen.

- PDF öffnen, **in einen Satz klicken → ab dort vorlesen**
- beim Hören wird der **aktuelle Satz im PDF markiert**, die Ansicht scrollt mit
  (bei manuellem Scrollen pausiert das Mitscrollen, „Zur aktuellen Stelle“ holt es zurück)
- Webseiten (URL) werden **im Original-Look** angezeigt (gespeichertes HTML mit eingebetteten Stylesheets, ohne Skripte,
  in einem abgeschotteten iframe); der vorgelesene Satz wird direkt dort markiert, Klick in einen Satz → ab dort vorlesen.
  Umschaltbar auf eine „Lesefassung“ (nur Text); eingefügter Text erscheint immer als Lesefassung
- Audio wird **im Hintergrund vorgerendert**; was noch fehlt, wird beim Abspielen sofort mit Vorrang erzeugt
- Tempo 0,75–2×, ±15 s, Satz vor/zurück, Tastatur (Leertaste, ←/→, +/−), Medientasten
- merkt sich pro Dokument die letzte Stelle („Weiterhören“)
- Reader für Querformat-Bildschirme: Seitenvorschauen links, PDF in der Mitte, rechts Player, Tempo, Stimme
  und Inhaltsverzeichnis (aus der PDF-Gliederung bzw. den Überschriften); Player wahlweise **rechts oder unten**

Alles läuft auf dem eigenen Rechner: Sprachausgabe mit **[KittenTTS 2 nano](https://huggingface.co/KittenML/kitten-tts-2-nano)**
(17 M Parameter, Apache-2.0, nur CPU, Standardstimme „Danny“; auf einem i7-8550U ca. 3–4× schneller als Echtzeit), PDF-Anzeige mit lokal mitgeliefertem **pdf.js**. Nach dem ersten Modell-Download macht
die App keine Netzanfragen mehr (außer beim Laden einer Webseite und deren Bildern).

## Einrichtung (Linux)

Voraussetzungen: Python 3.12 (z. B. `uv python install 3.12`), `ffmpeg`.

```bash
./scripts/setup-linux.sh        # .venv, torch (CPU), kittenml, spaCy-Modell, Modell-Download
./scripts/install-desktop.sh    # optional: Eintrag im Startmenü
./scripts/quasselpage           # startet den Server und öffnet den Browser
```

Die App läuft unter <http://127.0.0.1:8743/> (nur lokal erreichbar). „Beenden“ in der Bibliothek stoppt den Server.
Das TTS-Modell (~700 MB RAM) wird nach 10 min ohne Arbeit automatisch entladen.

Optionen/Umgebungsvariablen: `--port` / `QUASSELPAGE_PORT`, `--no-browser`, `-v` (Debug-Log),
`QUASSELPAGE_DATA` (Datenordner), `QUASSELPAGE_FFMPEG` (Pfad zu ffmpeg), `QUASSELPAGE_MODEL`.

## Server-Betrieb (Heimserver, z. B. fürs Tablet)

QuasselPage kann auch als Docker-Container auf einem Heimserver laufen (amd64 oder arm64, z. B. Orange Pi 5)
und wird dann im Browser von Tablet/Handy im Heimnetz benutzt. Ist `QUASSELPAGE_PASSWORD` gesetzt, lauscht die App
auf `QUASSELPAGE_HOST` (im Image `0.0.0.0`) und verlangt einen Login; das Login-Cookie hält gut ein Jahr.
Ohne Passwort startet sie nur auf 127.0.0.1. „Beenden“ ist im Server-Betrieb ausgeblendet.

```bash
docker build -t quasselpage .
docker run -d --name quasselpage -p 8743:8743 -v /pfad/zu/daten:/data \
  -e QUASSELPAGE_PASSWORD=… quasselpage
```

Bedarf: ~1 GB RAM beim Vorlesen (Modell wird nach 10 min Leerlauf entladen), ~3 GB Image, Daten unter `/data`
(`app/` Bibliothek, `hf/` Modell-Cache). `QUASSELPAGE_THREADS` legt die TTS-Threads fest.
Nur im Heimnetz betreiben bzw. für den Zugriff von außen hinter VPN oder HTTPS-Proxy stellen.
`scripts/ausrollen.sh` baut und startet den Container per SSH auf dem eigenen Server (Werte aus
`~/.config/quasselpage/ops.env`).
`scripts/daten-holen.sh` holt die Bibliothek vom Server in den lokalen Datenordner der Desktop-App
(nichts wird gelöscht, lokal neuere Dateien und die lokale `settings.json` bleiben; `--ohne-audio` lässt den
Audio-Cache weg, `--backup <ziel>` sichert Bibliothek und Einstellungen in einen anderen Ordner).

## Android-App

`android/` enthält eine kleine native App (Java, nur Android-Framework, keine Bibliotheken) für Handy und Tablet
im Heimnetz. Sie zeigt die Oberfläche **vom eigenen QuasselPage-Server** (Server-Betrieb oben) in einer WebView,
die Hochformat-Ansicht mit dem Player unten kommt also direkt vom Server. Dazu:

- meldet sich selbst an (POST `/login`, das Cookie landet in der WebView) und spricht **nur diesen Server** an;
  akzeptiert werden nur Adressen im Heimnetz/VPN (privat, CGNAT/Tailscale, IPv6-ULA). Andere Links öffnen im Browser.
- Server nicht erreichbar → eigene Seite „QuasselPage-Server nicht erreichbar – nur im Heimnetz oder über VPN“
  mit „Erneut versuchen“ (versucht es alle 15 s selbst).
- **liest bei ausgeschaltetem Bildschirm weiter**: Foreground-Service (Typ `mediaPlayback`) mit Medien-Benachrichtigung
  und MediaSession (Play/Pause, Satz vor/zurück, Kopfhörer-Tasten), WakeLock und WLAN-Lock nur während der Wiedergabe.
  Die Seite meldet ihren Zustand über `window.QuasselAndroid` (siehe `androidBridge()` in `web/reader.js`).
- PDFs über den Dateiauswahl-Dialog importieren, Update-Angebot, wenn der Server eine neuere Version hat.
- minSdk 21 (Android 5, aktualisierbare WebView nötig), targetSdk 35, `applicationId io.github.leostumpf.quasselpage`.

**Bauen** (JDK 17+, Android-SDK):

```bash
scripts/apk-bauen.sh     # android/app/build/outputs/apk/release/app-release.apk, stoppt danach den Gradle-Daemon
```

Ohne weitere Dateien entsteht die **allgemeine Variante**: Sie fragt beim ersten Start nach Server-Adresse und Passwort
(gespeichert nur in der App). Signiert wird mit `android/key.properties` (`storeFile`, `storePassword`, `keyAlias`,
`keyPassword`), fehlt sie, mit dem Debug-Schlüssel.

**Eigene Variante mit eingebautem Zugang:** `.env.android.local` im Repo-Hauptordner (gitignored) anlegen:

```
QUASSELPAGE_SERVER_URL=http://192.168.2.46:8743
QUASSELPAGE_PASSWORD=…
```

Dann steckt der Zugang im APK, Klartext-HTTP ist nur noch für diese Adresse erlaubt (die Network-Security-Config wird
beim Bauen erzeugt). **Ein solches APK nie veröffentlichen oder weitergeben** – es enthält das Passwort.

**Selbst-Update / Tablet:** `scripts/apk-veroeffentlichen.sh` legt APK + `version.json` auf den Server
(`<Datenordner>/android/`, Werte aus `~/.config/quasselpage/ops.env`). Der Server liefert sie unter `GET /api/app` und
`GET /api/app/quasselpage.apk` aus – **nur nach Anmeldung**. Die App bietet dann „Neue Version verfügbar“ an; im Browser
zeigt die Bibliothek im Server-Betrieb „Android-App laden“, so lässt sich die App z. B. auf einem alten Tablet direkt
installieren. Release-Ablauf: siehe `CLAUDE.md`.

## Wie es funktioniert

```
PDF ──PyMuPDF──► Wörter + Boxen ──► Kopf/Fußzeilen raus, Silbentrennung zusammenführen
                                   ──► Sätze (pysbd) mit Zeilen-Rechtecken pro Seite ──► doc.json
URL ──trafilatura──► Hauptinhalt ──► Sätze als <span data-s> ──► page.html + doc.json

Renderer-Thread (KittenTTS) ──► pro Satz eine Opus-Datei  audio/<stimme>/<satz>.opus
   Reihenfolge: angefragte Sätze > ab aktueller Position > Rest > andere Dokumente

Browser: pdf.js rendert Seiten, Highlight-Ebene aus den Rechtecken; zwei <audio>-Elemente
spielen Satz für Satz (nächster ist vorgeladen) ⇒ Sync ist exakt, kein Whisper nötig.
```

Daten liegen unter `~/.local/share/QuasselPage/` (Windows: `%LOCALAPPDATA%\QuasselPage`): je Dokument ein Ordner
mit Original, `doc.json`, `meta.json` und dem Audio-Cache.

Oberfläche: helles „Atelier Smaragd“-Design, Schriften **Inter** und **Space Grotesk** (SIL OFL 1.1, lokal unter
`web/vendor/fonts/`), App-Icon `web/icon.svg`.

## Tests

```bash
.venv/bin/python -m pytest
```

## Später / Ideen

- **Windows**: Code ist plattformneutral (pathlib, platformdirs, kein Unix-Socket, ffmpeg-Pfad konfigurierbar);
  fehlt noch ein `setup-windows.ps1` (Python 3.12 + ffmpeg via winget) und ein Test.
- **Android offline**: die App braucht den Server; später evtl. Export eines fertigen Pakets
  (Audio + Sync-JSON + PDF) zum Offline-Abspielen im selben HTML-Player.
- Export als M4B/MP3 mit Kapitelmarken.
- OCR für gescannte PDFs (Tesseract), Wort-genaue Markierung.
- Deutsche Stimmen (Anna, Mia, Lukas, Paul) sind wählbar, aber noch nicht auf Qualität geprüft;
  die Satztrennung ist derzeit auf Englisch eingestellt.
