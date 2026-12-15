#!/bin/bash
# Nur lesen: Morgenvergleich.
PID=$(systemctl show -p MainPID --value radar)
systemctl show radar -p MemoryCurrent,MemoryPeak,MemoryMax,MemorySwapCurrent,ActiveEnterTimestamp
ps -o etime,cputime,rss -p $PID
curl -s -m 5 http://localhost:8081/health; echo
journalctl -u radar --since "-7 hours" --no-pager | grep -E "live:" | awk 'NR%25==1' | cut -c1-120
