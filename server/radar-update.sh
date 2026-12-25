#!/bin/bash
# Neuen Server-Code holen und radar nur nach Absprache mit Valdrakor neu starten.
# Wird nach /usr/local/bin/radar-update kopiert (stündlich per cron und vom Workflow "Server aktualisieren").
# Aufruf: radar-update [Stand vor dem Holen]   (der Workflow holt selbst und gibt den alten Stand mit)
# Regel: vorher "jetzt":"update" (bis höchstens 1 h), erst bei updateErlaubt true und updateDran nicht "spiel",
# danach sofort "leicht". Klappt es nicht, bleibt der Neustart vorgemerkt und der nächste Lauf versucht es wieder.
REPO=${RADAR_REPO:-/root/radio-finder}
OFFEN=/var/lib/hitradar-neustart-offen
AB="python3 $REPO/server/absprache.py"
cd "$REPO" || exit 0

# Immer nur ein Lauf gleichzeitig (cron und Workflow)
exec 9>/run/radar-update.lock
flock -n 9 || { echo "radar-update läuft schon"; exit 0; }

# Eigene Domain (DuckDNS) für Caddy: nur eintragen, wenn sie auf diesen Server zeigt (Caddy-Reload, radar bleibt an)
DOM=hitradar.duckdns.org
if ! grep -q "^$DOM:8080" /etc/caddy/Caddyfile 2>/dev/null \
   && [ "$(getent hosts $DOM | cut -d' ' -f1)" = "$(curl -s -m 10 https://api.ipify.org)" ]; then
  printf '\n%s:8080 {\n    encode gzip\n    reverse_proxy localhost:8081\n}\n' "$DOM" >> /etc/caddy/Caddyfile
  systemctl reload caddy || sed -i "/^$DOM:8080/,/^}/d" /etc/caddy/Caddyfile
fi

# Valdrakor-Lieder (nur lesend vom Spiel) in Hitradars eigenen Ordner kopieren, Caddy liefert sie statisch aus (keine Last auf radar)
mkdir -p /var/lib/hitradar/valdrakor && chmod 755 /var/lib/hitradar /var/lib/hitradar/valdrakor
(nice -n 19 python3 "$REPO/server/valdrakor-sync.py" >/var/log/valdrakor-sync.log 2>&1 &) 9>&-
if ! grep -q valdrakor.snip /etc/caddy/Caddyfile 2>/dev/null; then
  printf 'handle /valdrakor/* {\n    root * /var/lib/hitradar\n    header Cache-Control "public, max-age=86400"\n    file_server\n}\n' > /etc/caddy/valdrakor.snip
  cp /etc/caddy/Caddyfile /etc/caddy/Caddyfile.vor-valdrakor
  sed -i 's|^\([[:space:]]*\)reverse_proxy localhost:8081|\1import /etc/caddy/valdrakor.snip\n&|' /etc/caddy/Caddyfile
  if caddy validate --config /etc/caddy/Caddyfile >/dev/null 2>&1; then systemctl reload caddy
  else cp /etc/caddy/Caddyfile.vor-valdrakor /etc/caddy/Caddyfile; fi
fi

# Datenschutz + Impressum: Caddy holt die fertigen Seiten (Name nur dort, nicht im Repo) von GitHub Pages, noindex, kaum Last
if ! grep -q rechtstexte.snip /etc/caddy/Caddyfile 2>/dev/null; then
  cat > /etc/caddy/rechtstexte.snip <<'S'
@rechts path /datenschutz /impressum
handle @rechts {
    rewrite * /hitradar-schalter{path}.html
    header X-Robots-Tag "noindex, nofollow, noarchive"
    header Cache-Control "public, max-age=3600"
    reverse_proxy https://gamingdoodz.github.io {
        header_up Host gamingdoodz.github.io
    }
}
S
  cp /etc/caddy/Caddyfile /etc/caddy/Caddyfile.vor-rechtstexte
  sed -i 's|^\([[:space:]]*\)reverse_proxy localhost:8081|\1import /etc/caddy/rechtstexte.snip\n&|' /etc/caddy/Caddyfile
  if caddy validate --config /etc/caddy/Caddyfile >/dev/null 2>&1; then systemctl reload caddy
  else cp /etc/caddy/Caddyfile.vor-rechtstexte /etc/caddy/Caddyfile; fi
fi

OLD=${1:-$(git rev-parse HEAD)}
# main kann neu geschrieben sein: nicht pullen, sondern genau den Stand von GitHub übernehmen
# Stand kommt per Bau-Lauf (Bündel) oder, solange das Repo öffentlich ist, von GitHub
git fetch -q origin main 2>/dev/null || true
git reset -q --hard origin/main || echo "Zurücksetzen fehlgeschlagen, alter Stand bleibt"
if [ "$OLD" != "$(git rev-parse HEAD)" ] && ! git diff --quiet "$OLD" HEAD -- server/ ':!server/ops'; then
  touch "$OFFEN"
  # Neue Fassung von sich selbst übernehmen
  install -m 755 server/radar-update.sh /usr/local/bin/radar-update
fi
[ -f "$OFFEN" ] || { echo "Kein Neustart nötig"; exit 0; }
# radar wurde inzwischen anders neu gestartet (z. B. vom Spiel) und läuft schon mit dem neuen Stand? Dann nichts tun.
START=$(date -d "$(systemctl show -p ActiveEnterTimestamp --value radar)" +%s 2>/dev/null || echo 0)
if [ "$START" -gt "$(stat -c %Y "$OFFEN")" ]; then
  rm -f "$OFFEN"; echo "radar läuft schon mit dem neuen Stand, kein Neustart nötig"; exit 0
fi

# Liefert das Spiel noch gar keine Freigabe (lage.json kommt erst mit dem nächsten Valdrakor-Update),
# nicht "update" melden und den Platz nicht blockieren: vorgemerkt lassen, nächster Lauf prüft wieder.
$AB bereit || { echo "Update-Freigabe vom Spiel gibt es noch nicht, Neustart bleibt vorgemerkt"; exit 0; }
$AB melde update 1800
if $AB warte 1500; then
  $AB melde update 600
  # Testmodus: Mithören braucht ffmpeg (einmalig, nur wenn es fehlt)
  command -v ffmpeg >/dev/null || DEBIAN_FRONTEND=noninteractive apt-get install -y -q ffmpeg >/dev/null 2>&1 || true
  ./server/venv/bin/pip install -q -r server/requirements.txt 2>/dev/null || true
  systemctl restart radar
  rm -f "$OFFEN"
  $AB melde leicht
  echo "radar neu gestartet"
else
  $AB melde leicht
  echo "Update nicht erlaubt, Neustart bleibt vorgemerkt (nächster Versuch beim nächsten Lauf)"
fi
exit 0
