#!/bin/bash
# Neuen Server-Code holen und radar nur nach Absprache mit Valdrakor neu starten.
# Wird nach /usr/local/bin/radar-update kopiert (stündlich per cron und vom Workflow "Server aktualisieren").
# Aufruf: radar-update [Stand vor dem Holen]   (der Workflow holt selbst und gibt den alten Stand mit)
# Regel: vorher "jetzt":"update" (bis höchstens 1 h), erst bei updateErlaubt true und updateDran nicht "spiel",
# danach sofort "leicht". Klappt es nicht, bleibt der Neustart vorgemerkt und der nächste Lauf versucht es wieder.
REPO=${RADAR_REPO:-/root/radio-finder}
OFFEN=/var/lib/hitradar-neustart-offen
AB="python3 $REPO/server/absprache.py"
RUN=/opt/hitradar            # Laufordner von radar (Benutzer hitradar, ohne Root-Rechte); $REPO bleibt nur zum Holen/Deployen
UNIT=/etc/systemd/system/radar.service
cd "$REPO" || exit 0

# Immer nur ein Lauf gleichzeitig (cron und Workflow)
exec 9>/run/radar-update.lock
flock -n 9 || { echo "radar-update läuft schon"; exit 0; }

# Statusdatei für die Serververwaltung: nur schreiben, wenn sie existiert (sonst still überspringen), max. 4 KB, keine Geheimnisse
EXTERN=/var/lib/hofmeister/extern/hitradar.json
extern() {
  [ -f "$EXTERN" ] || return 0
  local l=ok w=0 a=false
  [ -f "$OFFEN" ] && w=1
  [ -f "$FEHLER" ] && l=fehler
  /usr/local/bin/hitradar-darf || a=true
  [ "$a" = false ] && ! curl -sf -m 5 http://localhost:8081/health >/dev/null && l=fehler
  local t; t=$(( $(date +%s) * 1000 ))
  printf '{"v":1,"t":%s,"version":"%s","update":{"letzter":"%s","t":%s,"wartet":%s,"angehalten":%s},"fristen":[{"name":"targetSdk anheben (Play, voraussichtlich, pruefen)","bis":%s}]}\n' \
    "$t" "$(git -C "$REPO" rev-parse --short HEAD 2>/dev/null)" "$l" "$t" "$w" "$a" "$(( $(date -d 2027-08-31 +%s) * 1000 ))" > "$EXTERN" 2>/dev/null || true
}
trap extern EXIT

# Code nach $RUN, Neustart als Benutzer hitradar. Erste Umstellung: stoppen, Daten kopieren, Unit ändern; bei Fehler zurück auf root.
FEHLER=/var/lib/hitradar-nonroot-fehler   # nach gescheiterter Umstellung nicht stündlich neu versuchen
umstellen() { grep -q '^User=root' "$UNIT" 2>/dev/null && [ ! -f "$FEHLER" ]; }
neustart() {
  id hitradar >/dev/null 2>&1 || useradd -r -d "$RUN" -s /usr/sbin/nologin hitradar
  mkdir -p "$RUN"
  [ -x "$RUN/venv/bin/python" ] || python3 -m venv "$RUN/venv"
  install -m 644 server/radar.py server/blocklist.txt server/requirements.txt "$RUN/"
  chown -R hitradar:hitradar "$RUN"
  runuser -u hitradar -- "$RUN/venv/bin/pip" install -q -r "$RUN/requirements.txt" 2>/dev/null || true
  if umstellen; then
    systemctl stop radar
    cp -n "$UNIT" "$UNIT.vor-nonroot"
    nice -n 19 cp -a -n server/*.json "$RUN/" 2>/dev/null
    chown -R hitradar:hitradar "$RUN"
    chown hitradar:hitradar /var/lib/serverabsprache/dienste/hitradar.json 2>/dev/null
    sed -i -e 's|^User=root|User=hitradar\nNoNewPrivileges=true\nProtectHome=true\nProtectSystem=full|' \
      -e "s|^WorkingDirectory=.*|WorkingDirectory=$RUN|" -e "s|^ExecStart=.*|ExecStart=$RUN/venv/bin/python radar.py|" "$UNIT"
    systemctl daemon-reload
    systemctl start radar
    for _ in $(seq 12); do sleep 5; curl -sf -m 10 http://localhost:8081/health >/dev/null && break; done
    if ! curl -sf -m 10 http://localhost:8081/health >/dev/null; then
      echo "Umstellung fehlgeschlagen, zurück auf root"; touch "$FEHLER"; journalctl -u radar -n 8 --no-pager
      cp "$UNIT.vor-nonroot" "$UNIT"; chown root:root /var/lib/serverabsprache/dienste/hitradar.json 2>/dev/null
      systemctl daemon-reload; systemctl restart radar
    fi
  else
    systemctl restart radar
  fi
}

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
# Einmalige Umstellung (28.12.): radar lief als root → eigener Benutzer; Umstellung läuft im selben Neustart-Fenster
umstellen && touch "$OFFEN"
# Gemeinsame Serververwaltung: Prüfer + Unit-Bedingung einrichten (radar startet nur, wenn hitradar-darf Exit 0 gibt)
install -m 755 server/darf-laufen.sh /usr/local/bin/hitradar-darf
if [ ! -f /etc/systemd/system/radar.service.d/verwaltung.conf ]; then
  mkdir -p /etc/systemd/system/radar.service.d
  printf '[Service]\nExecCondition=/usr/local/bin/hitradar-darf\n' > /etc/systemd/system/radar.service.d/verwaltung.conf
  systemctl daemon-reload
fi
# Pause/Aus gewollt: nichts starten, Update bleibt vorgemerkt, still beenden
/usr/local/bin/hitradar-darf || { echo "Pause/Aus durch Serververwaltung, kein Start, Update bleibt vorgemerkt"; exit 0; }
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
  neustart
  rm -f "$OFFEN"
  $AB melde leicht
  echo "radar neu gestartet"
else
  $AB melde leicht
  echo "Update nicht erlaubt, Neustart bleibt vorgemerkt (nächster Versuch beim nächsten Lauf)"
fi
exit 0
