#!/bin/bash
sleep 180   # warm laufen lassen
# Nur lesen: bytes_received je Programm, 2 Messungen im Abstand von 10 s.
snap() { ss -tinp 2>/dev/null | awk '/^ESTAB|^CLOSE-WAIT|^FIN-WAIT|^TIME-WAIT/{l=$0; getline d; n=split($4,a,":"); k=$4" "$5; match(l,/users:\(\("[^"]*",pid=[0-9]+/); p=substr(l,RSTART+9,RLENGTH-9); if(match(d,/bytes_received:[0-9]+/)) b=substr(d,RSTART+15,RLENGTH-15); else b=0; print k"|"p"|"b}'; }
snap > /tmp/s1.txt; T1=$(date +%s.%N); sleep 10; snap > /tmp/s2.txt; T2=$(date +%s.%N)
python3 - <<'P'
import collections
def load(f):
    d={}
    for l in open(f):
        k,p,b=l.strip().split("|"); d[k]=(p,int(b or 0))
    return d
a,b=load("/tmp/s1.txt"),load("/tmp/s2.txt")
tot=collections.Counter(); cnt=collections.Counter(); neu=collections.Counter(); ziel=collections.Counter()
for k,(p,v) in b.items():
    old=a.get(k)
    d=v-(old[1] if old else 0)       # neue Verbindungen zählen komplett (Mindestwert)
    tot[p]+=d; cnt[p]+=1
    if not old: neu[p]+=1
    ziel[(p,k.split()[1].rsplit(":",1)[1])]+=d
print("Programm | Verbindungen | davon neu | MB in ~10 s | Mbit/s")
for p,v in tot.most_common(8): print(p,cnt[p],neu[p],round(v/1e6,1),round(v*8/1e7,1))
print("Ziel-Ports radar:")
for (p,port),v in sorted(ziel.items(),key=lambda x:-x[1])[:6]: print(p,port,round(v/1e6,1),"MB")
P
IF=$(ip route | awk '/default/{print $5; exit}')
a=$(cat /sys/class/net/$IF/statistics/rx_bytes); sleep 10; c=$(cat /sys/class/net/$IF/statistics/rx_bytes)
echo "Host $IF rein in 10 s: $(( (c-a)/1048576 )) MB = $(( (c-a)*8/10000000 )) Mbit/s"
curl -s -m 5 http://localhost:8081/health | cut -c1-300; echo; ss -tnp 2>/dev/null | grep -c "python"
