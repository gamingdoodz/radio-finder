#!/bin/bash
# Nur lesen: Empfang, Verbindungen, CPU von radar nach 4 Min. Warmlauf.
sleep 240
PID=$(systemctl show -p MainPID --value radar)
echo "Verbindungen radar: $(ss -tnp 2>/dev/null | grep -c "pid=$PID,"), Port 443: $(ss -tnp 2>/dev/null | grep "pid=$PID," | grep -c ':443 ')"
IF=$(ip route | awk '/default/{print $5; exit}')
a=$(cat /sys/class/net/$IF/statistics/rx_bytes); c1=$(awk '{print $14+$15}' /proc/$PID/stat); sleep 30
c=$(cat /sys/class/net/$IF/statistics/rx_bytes); c2=$(awk '{print $14+$15}' /proc/$PID/stat)
echo "Host rein: $(( (c-a)*8/30000000 )) Mbit/s; radar CPU: $(( (c2-c1)/30 ))% eines Kerns"
curl -s -m 5 http://localhost:8081/health | cut -c1-330; echo
# 1798062339
