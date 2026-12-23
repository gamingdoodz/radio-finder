#!/bin/bash
# Nur lesen: Verbindungen und Empfang von radar (60 s messen).
sleep 240   # erst warm laufen lassen
PID=$(systemctl show -p MainPID --value radar)
echo "Verbindungen radar: $(ss -tnp 2>/dev/null | grep -c "pid=$PID,")  (davon ESTAB: $(ss -tnp state established 2>/dev/null | grep -c "pid=$PID,"))"
echo "Verbindungen gesamt: $(ss -tn | wc -l)"
IF=$(ip route | awk '/default/{print $5; exit}')
a=$(cat /sys/class/net/$IF/statistics/rx_bytes); b=$(cat /sys/class/net/$IF/statistics/tx_bytes)
sleep 60
c=$(cat /sys/class/net/$IF/statistics/rx_bytes); d=$(cat /sys/class/net/$IF/statistics/tx_bytes)
echo "Server gesamt 60 s: rein $(( (c-a)/1048576 )) MB = $(( (c-a)*8/60/1000000 )) Mbit/s, raus $(( (d-b)/1048576 )) MB"
echo "Verbindungen radar danach: $(ss -tnp 2>/dev/null | grep -c "pid=$PID,")"
curl -s -m 5 http://localhost:8081/health | cut -c1-400; echo
# gemessen vorher: 47 Mbit/s, 568 Verbindungen
# rx_mb in /health
