#!/bin/bash
# Nur lesen: Verlauf der live-Zahl und Leistung.
echo "radar seit: $(systemctl show -p ActiveEnterTimestamp --value radar)"
curl -s -m 5 http://localhost:8081/health | head -c 700; echo
journalctl -u radar --since "-60 min" --no-pager | grep -E "live:" | awk 'NR%3==1' | cut -c1-120 | tail -25
