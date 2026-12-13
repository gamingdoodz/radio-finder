#!/bin/bash
# Nur lesen: live-Verlauf, Starts, Leistung, Spiel-Modus.
echo "radar seit: $(systemctl show -p ActiveEnterTimestamp --value radar)"
curl -s -m 5 http://localhost:8081/health | head -c 700; echo
echo "== Starts =="; journalctl -u radar --since "-8 hours" --no-pager | grep -E "Started radar|Stopping radar" | cut -c1-80
echo "== live =="; journalctl -u radar --since "-3 hours" --no-pager | grep -E "live:" | awk 'NR%4==1' | cut -c1-110 | tail -30
python3 -c "import json;d=json.load(open('/root/radio-finder/server/charts.json'));print('gespeicherter cap:',d.get('cap'),'seen:',len(d.get('seen',{})))" 2>&1
