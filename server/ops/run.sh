#!/bin/bash
# Nur lesen: Stand von radar und Freigabe.
python3 /root/radio-finder/server/absprache.py darf 2>&1
echo "radar seit: $(systemctl show -p ActiveEnterTimestamp --value radar)"
curl -s -m 5 http://localhost:8081/health | head -c 600; echo
