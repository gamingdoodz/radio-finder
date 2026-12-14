#!/bin/bash
# Nur lesen: Last von radar und ffmpeg.
PID=$(systemctl show -p MainPID --value radar)
systemctl show radar -p MemoryCurrent,MemoryPeak,MemoryMax,CPUQuotaPerSecUSec,MemorySwapCurrent
ps -o pid,etime,cputime,rss -p $PID
echo "== ffmpeg =="; ps -C ffmpeg -o pid,etime,cputime,rss,args 2>/dev/null | cut -c1-120
A=$(awk '{print $14+$15}' /proc/$PID/stat); sleep 30; B=$(awk '{print $14+$15}' /proc/$PID/stat); echo "radar CPU 30 s: $(( (B-A)*100/3000 )) % eines Kerns"
top -b -n1 -w 200 | head -12 | tail -6
curl -s -m 5 http://localhost:8081/health | head -c 400; echo
