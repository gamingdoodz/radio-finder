#!/bin/bash
# Nur lesen: Wie läuft radar (Benutzer, Pfade, Rechte)?
echo "== Dienst =="
grep -hE '^(User|Group|WorkingDirectory|ExecStart|ReadWritePaths|ReadOnlyPaths|Protect|NoNewPrivileges|CPUQuota|MemoryMax|SupplementaryGroups|StateDirectory)' /etc/systemd/system/radar.service /etc/systemd/system/radar.service.d/*.conf 2>/dev/null
ls /etc/systemd/system/radar.service.d/ 2>/dev/null
echo "== Prozess =="
ps -o user,pid,cmd -C python,python3 2>/dev/null | grep -E 'radar|USER' ; ps -o user,cmd -C ffmpeg | head -3
echo "== Ordner =="
ls -ld /root /root/radio-finder /root/radio-finder/server /var/lib/hitradar /var/lib/hitradar-apk /var/lib/hitradar-neustart-offen /var/lib/serverabsprache /var/lib/serverabsprache/dienste /var/lib/serverabsprache/lieder /var/lib/serverabsprache/bilder /run/serverabsprache /run/serverabsprache/hinweise 2>&1
ls -l /var/lib/serverabsprache/dienste/ /run/serverabsprache/ 2>&1 | head -20
ls -l /root/radio-finder/server | head -40
echo "== Benutzer =="
getent passwd hitradar ubuntu; id ubuntu
echo "== cron/Caddy =="
cat /etc/cron.d/radar-update; ls /etc/caddy; ls -ld /etc/caddy/Caddyfile
echo "== Ports =="
ss -ltnp 2>/dev/null | grep -E ':(80|443|8080|8081) ' | sed 's/users:.*pid=\([0-9]*\).*/pid=\1/'
