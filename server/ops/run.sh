#!/bin/bash
# Nur lesen: Ressourcenverbrauch von radar (Verlauf und jetzt).
echo "== Läufe (CPU-Zeit/Speicherspitze je Lauf) =="; journalctl -u radar --since "-4 days" --no-pager | grep -E "Consumed|Started radar|Deactivated" | cut -c1-170 | tail -24
PID=$(systemctl show -p MainPID --value radar)
echo "== jetzt =="; systemctl show radar -p MemoryCurrent,MemoryPeak,MemoryMax,CPUQuotaPerSecUSec,CPUUsageNSec,TasksCurrent 2>&1
ps -o pid,etime,cputime,rss,vsz,nlwp -p $PID
echo "== Messung 60 s =="; A=$(awk '{print $14+$15}' /proc/$PID/stat); sleep 60; B=$(awk '{print $14+$15}' /proc/$PID/stat); echo "CPU in 60 s: $(( (B-A) )) Ticks = $(( (B-A) * 100 / 6000 )) % eines Kerns"
curl -s -m 5 http://localhost:8081/health | head -c 600; echo
echo "== Gesamtserver =="; uptime; free -m | head -2; nproc
echo "== Verlauf Abfragen/live letzte 6 h =="; journalctl -u radar --since "-6 hours" --no-pager | grep -E "live:" | awk 'NR%12==1' | cut -c1-110
cat /etc/systemd/system/radar.service.d/*.conf 2>/dev/null | grep -v "^#" | head -12
# gemessen 17:12
# gemessen 18:20
