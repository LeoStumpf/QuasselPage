# QuasselPage – Hinweise für Claude

Aufbau, Betrieb und Android-App stehen in der README. Das Repo ist **öffentlich**: keine Passwörter, Server-Adressen
außer Beispielen, Keystores oder Betriebsnotizen committen. Betriebswerte des eigenen Servers stehen außerhalb des
Repos in `~/.config/quasselpage/ops.env` (gelesen von `scripts/ausrollen.sh`, `scripts/daten-holen.sh`,
`scripts/apk-veroeffentlichen.sh`); private Hinweise in `CLAUDE.local.md` (gitignored), falls vorhanden.

- Tests: `.venv/bin/python -m pytest` (müssen grün bleiben). Web-Oberfläche ohne Build (`web/`), Code-Kommentare englisch.
- Server ausrollen: `scripts/ausrollen.sh` (Docker auf dem eigenen Server, Daten bleiben).

## Android-Release

Nach jeder App-Änderung (`android/`): `versionCode`/`versionName` in `android/app/build.gradle` erhöhen →
`scripts/apk-bauen.sh` (signiertes Release-APK, Schlüssel über `android/key.properties`, stoppt danach Gradle) →
`scripts/apk-veroeffentlichen.sh` (der eigene Server bietet das Update dann in der App an).
Die `applicationId` `io.github.leostumpf.quasselpage` nie ändern. APKs mit eingebautem Zugang
(`.env.android.local`) nie veröffentlichen (kein GitHub-Release, nicht weitergeben).

Änderungen an `web/` wirken in der App erst, wenn der Server neu ausgerollt ist – dafür braucht es kein neues APK.
Die Brücke Seite ↔ App ist `window.QuasselAndroid.playback(playing, title, text)` (Seite → App) und
`window.quasselRemote(cmd)` (App → Seite, `toggle|play|pause|next|prev|fwd|back`), siehe `androidBridge()` in
`web/reader.js`; nur additiv ändern, im Desktop-Browser existiert `QuasselAndroid` nicht.
