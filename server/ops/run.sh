#!/bin/bash
# Nur lesen: Alexa-Auswahl prüfen.
curl -s -m 5 http://localhost:8081/health | head -c 600; echo
python3 - <<'P'
import json,urllib.request
d=json.load(urllib.request.urlopen("http://localhost:8081/now?limit=20000&music=1",timeout=10))
print("frisch mit Lied:",len(d),"https:",sum(1 for x in d if x["url"].startswith("https://")))
P
