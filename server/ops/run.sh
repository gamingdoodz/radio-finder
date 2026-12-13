#!/bin/bash
# 13.12.: Betreiber hat diesen einen Neustart von Hitradars eigenem Dienst (radar) ausdrücklich freigegeben. Nichts vom Spiel.
R=/root/radio-finder
AB="python3 $R/server/absprache.py"
pkill -f "/usr/local/bin/radar-update" 2>/dev/null; sleep 1
cd $R && git log --oneline | head -1
systemctl restart radar
rm -f /var/lib/hitradar-neustart-offen
$AB melde leicht
sleep 8
echo "radar: $(systemctl is-active radar), seit $(systemctl show -p ActiveEnterTimestamp --value radar)"
curl -s -m 5 http://localhost:8081/health | head -c 300; echo
