#!/bin/bash
# 13.12.: Betreiber (Besitzer von Server und Spiel) hat diesen einen Hitradar-Neustart ausdrücklich freigegeben,
# obwohl lage.json updateErlaubt noch false meldet. Nur Hitradars eigener Dienst (radar), nichts vom Spiel.
R=/root/radio-finder
AB="python3 $R/server/absprache.py"
pkill -f "/usr/local/bin/radar-update" 2>/dev/null; sleep 1   # wartender Lauf (sonst zweiter Neustart später)
cd $R && git log --oneline | head -1
systemctl restart radar
rm -f /var/lib/hitradar-neustart-offen
$AB melde leicht
sleep 5
echo "radar: $(systemctl is-active radar), seit $(systemctl show -p ActiveEnterTimestamp --value radar)"
