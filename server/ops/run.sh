#!/bin/bash
# Nur messen (40 s Stichprobe, kaum Last): wohin geht die CPU von radar? py-spy in eigenem Ordner, kein Eingriff in radar.
PID=$(systemctl show -p MainPID --value radar)
echo "radar PID $PID, seit $(systemctl show -p ActiveEnterTimestamp --value radar)"
python3 -m venv /tmp/pyspy 2>&1 | tail -1
/tmp/pyspy/bin/pip install -q py-spy 2>&1 | tail -2
S1=$(awk '{print $14+$15}' /proc/$PID/stat); T1=$(date +%s.%N)
timeout 60 /tmp/pyspy/bin/py-spy record -d 40 -r 40 -f raw -o /tmp/prof.txt -p $PID >/dev/null 2>&1
S2=$(awk '{print $14+$15}' /proc/$PID/stat); T2=$(date +%s.%N)
python3 - "$S1" "$S2" "$T1" "$T2" <<'P'
import sys,collections
s1,s2,t1,t2=map(float,sys.argv[1:5]); hz=100
print("CPU-Auslastung radar in der Messung: %.1f %% eines Kerns" % (100*(s2-s1)/hz/(t2-t1)))
selfc=collections.Counter(); incl=collections.Counter(); tot=0
for line in open('/tmp/prof.txt'):
    st,_,n=line.rpartition(' '); n=int(n); tot+=n
    fr=st.split(';'); selfc[fr[-1]]+=n
    for f in set(fr): incl[f]+=n
print("Stichproben:",tot)
print("== selbst (Top 15) =="); [print(f"{100*c/tot:5.1f}% {f[:110]}") for f,c in selfc.most_common(15)]
print("== inklusive (Top 25) =="); [print(f"{100*c/tot:5.1f}% {f[:110]}") for f,c in incl.most_common(25)]
P
