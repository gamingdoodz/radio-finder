#!/bin/bash
# Nur lesen: Alexa-Endpunkt prüfen.
echo "radar seit: $(systemctl show -p ActiveEnterTimestamp --value radar)"
echo "alexa lokal: $(curl -s -m 5 -o /dev/null -w '%{http_code}' -X POST -d '{}' http://localhost:8081/alexa)"
echo "alexa 443: $(curl -s -m 8 -o /dev/null -w '%{http_code}' -X POST -d '{}' https://130-61-78-232.sslip.io/alexa)"
python3 -c "import cryptography;print('cryptography',cryptography.__version__)" 2>&1 | tail -1
journalctl -u radar --since "-30 min" --no-pager | grep -i "alexa" | cut -c1-200 | tail -10
