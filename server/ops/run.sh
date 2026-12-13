#!/bin/bash
# Nur lesen: Update-Freigabe vom Spiel.
python3 /root/radio-finder/server/absprache.py darf 2>&1
python3 - <<'P'
import json
d=json.load(open('/run/serverabsprache/lage.json'))
print({k:d.get(k) for k in ("updateErlaubt","updateDran","stufe","regel","schwerErlaubt","brokerFenster","schwerDran","grund")})
print("hitradar:", d.get("vorgaben",{}).get("hitradar"))
print("alle:", d.get("vorgaben",{}).get("alle",{}).get("kev"))
P
echo "radar seit: $(systemctl show -p ActiveEnterTimestamp --value radar)"
