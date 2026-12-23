# Repo privat stellen – Checkliste

Vorbereitet (Stand 23.12.): App liest `servers.json` + `blocklist.txt` aus dem öffentlichen Repo `hitradar-schalter`
(Rückfall: altes Repo). Monitor läuft nur alle 2 h (Gratis-Minuten privat: ~2000/Monat).

Vorher:
1. Neue App-Version (liest hitradar-schalter) hochladen, Nutzer updaten lassen.
2. Listen künftig NUR in `hitradar-schalter` pflegen (`servers.json`, `blocklist.txt`). Server-Kopie `server/blocklist.txt` hier mitpflegen.
3. Server-Deploy-Key: auf dem Server `ssh-keygen -t ed25519 -N "" -f /root/.ssh/hitradar_deploy`, Public Key in GitHub
   (Repo → Settings → Deploy keys, nur Lesen), dann `git -C /root/radio-finder remote set-url origin git@github.com:gamingdoodz/radio-finder.git`
   und `GIT_SSH_COMMAND="ssh -i /root/.ssh/hitradar_deploy"` für fetch (in `server/radar-update.sh` + deploy-server.yml).
4. Dann: Settings → Danger Zone → Change visibility → Private.

APK-Selbst-Update (Nicht-Play): Bau-Lauf legt APK auf den Server (/var/lib/hitradar-apk), Server liefert /apk/Hitradar.apk + /apk/version (greift nach nächstem Server-Update + App-Upload).
Bricht danach (bewusst hingenommen): alte Apps mit GitHub-Releases-Update,
Neu-Setup-Skripte mit `curl raw…`.
