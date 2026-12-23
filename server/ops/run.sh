#!/bin/bash
# Nur lesen: wohin hält radar Verbindungen offen, und was kommt dort an.
PID=$(systemctl show -p MainPID --value radar)
echo "PID $PID, Kinder: $(pgrep -P $PID | tr '\n' ' ')"
ss -tnpi 2>/dev/null | awk -v p="pid=$PID," '/ESTAB/{l=$0; getline d; if (index(l,p)) {print l; print d}}' > /tmp/rs.txt
echo "radar ESTAB: $(grep -c ESTAB /tmp/rs.txt)"
echo "--- Zielports:"; grep ESTAB /tmp/rs.txt | awk '{n=split($5,a,":"); print a[n]}' | sort | uniq -c | sort -rn | head -6
echo "--- Recv-Q Summe (Bytes): $(grep ESTAB /tmp/rs.txt | awk '{s+=$2} END{print s+0}')"
echo "--- bytes_received Summe: $(grep -o 'bytes_received:[0-9]*' /tmp/rs.txt | cut -d: -f2 | awk '{s+=$1} END{print s+0}')  Verbindungen: $(grep -c bytes_received /tmp/rs.txt)"
echo "--- älteste Verbindungen (lastsnd/rcv ms, Top 5 nach bytes_received):"
grep -o 'bytes_received:[0-9]*' /tmp/rs.txt | cut -d: -f2 | sort -rn | head -5 | tr '\n' ' '; echo
echo "--- Alle Prozesse, Verbindungen:"; ss -tnp 2>/dev/null | grep -o 'users:(("[^"]*"' | sort | uniq -c | sort -rn | head -6
ss -tnpi 2>/dev/null | grep -A1 "pid=$PID," | grep ESTAB | head -3
