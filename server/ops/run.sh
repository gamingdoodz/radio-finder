#!/bin/bash
# Nur lesen: Zustand von radar (Live-Index, Titel).
PID=$(systemctl show -p MainPID --value radar)
systemctl show radar -p MemoryCurrent,MemoryPeak,MemoryMax,CPUQuotaPerSecUSec 2>&1
ps -o pid,etime,cputime,rss -p $PID
curl -s -m 5 http://localhost:8081/health | head -c 700; echo
curl -s -m 10 -H "Accept-Encoding: gzip" "http://localhost:8081/now?limit=20000&music=1" | gunzip | python3 -c "
import sys,json,time
d=json.load(sys.stdin); print('now music:',len(d)); print('Beispiel:',json.dumps(d[:2],ensure_ascii=False)[:400])
n=sum(1 for x in d if x.get('exact') or x.get('start')); print('mit Anfang:',n)"
curl -s -m 10 -H "Accept-Encoding: gzip" "http://localhost:8081/charts?cc=DE" | gunzip | head -c 300; echo
echo "== Verlauf live =="; journalctl -u radar --since "-6 hours" --no-pager | grep -E "live:" | awk 'NR%15==1' | cut -c1-120
