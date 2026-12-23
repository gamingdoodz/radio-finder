# Repo privat stellen (Betreiber allein, ohne Claude)

Alles ist vorbereitet. Nötig ist nur:
1. Erst eine App-Version hochladen, die `servers.json`/`blocklist.txt` aus `hitradar-schalter` liest (ab main 23.12.), und Nutzer updaten lassen.
2. GitHub → Repo radio-finder → Settings → ganz unten „Danger Zone“ → Change visibility → Make private.
3. Fertig. Nichts am Server nötig: der Bau-Lauf „Server aktualisieren“ schickt den Stand per SSH-Bündel (kein GitHub-Zugang auf dem Server).

Läuft danach weiter: Play-Upload (Geheimnis PLAY_SERVICE_ACCOUNT_JSON), Server-Updates, Not-Aus (hitradar-schalter bleibt öffentlich), Alexa, Datenschutz-URL.

Pflege danach: `servers.json`, `blocklist.txt` NUR in `hitradar-schalter` ändern (Server-Kopie `server/blocklist.txt` hier mitpflegen).

**APK-Download (feste Adresse):** https://hitradar.duckdns.org:8080/apk/Hitradar.apk (Version: .../apk/version).
Jeder erfolgreiche Bau-Lauf legt sie dort ab; die App (Nicht-Play-Installs) nutzt dieselbe Adresse zum Selbst-Update.

Grenzen privat: ca. 2000 Gratis-Minuten Actions pro Monat (Monitor läuft nur alle 2 h). Sind sie weg, stehen Bau und Upload bis Monatsanfang still; Geld wird nicht abgebucht, solange keine Zahlungsart mit Limit hinterlegt ist.
Alte Apps mit GitHub-Releases-Update verlieren diesen Weg (Play-Installs nicht).
