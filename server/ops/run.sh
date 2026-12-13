#!/bin/bash
# 13.12.: nur lesen – warum kommt die Update-Freigabe vom Spiel nicht an?
R=/root/radio-finder
AB="python3 $R/server/absprache.py"
echo "== darf =="; $AB darf 2>&1
echo "== bereit =="; $AB bereit && echo ja || echo nein
echo "== api/last =="; curl -s -m 5 http://127.0.0.1:8100/api/last | python3 -c 'import sys,json; d=json.load(sys.stdin); print({k: d.get(k) for k in ("updateErlaubt","updateDran","stufe","jetzt")})' 2>&1
echo "== Meldung =="; head -c 400 /var/lib/serverabsprache/dienste/hitradar.json 2>&1; echo
echo "== lage.json =="; sed -n "20,200p" /run/serverabsprache/lage.json | head -c 3500 2>&1; echo
echo "== offen =="; ls -la /var/lib/hitradar-neustart-offen 2>&1
echo "== radar seit =="; systemctl show -p ActiveEnterTimestamp --value radar
echo "== Prozesse radar-update =="; pgrep -af "radar-update|absprache.py" 2>&1 | head
