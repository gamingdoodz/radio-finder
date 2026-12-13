#!/bin/bash
# Nur lesen: Stand und live-Verlauf.
echo "radar seit: $(systemctl show -p ActiveEnterTimestamp --value radar)"
curl -s -m 5 http://localhost:8081/health | head -c 700; echo
PID=$(systemctl show -p MainPID --value radar); echo "CPU-Zeit radar bisher: $(ps -o cputime= -p $PID), Laufzeit: $(ps -o etime= -p $PID)"
journalctl -u radar --since "-90 min" --no-pager | grep -E "live:" | awk 'NR%3==1' | cut -c1-110 | tail -20
