#!/bin/bash
# Nur lesen: Abfragerate, Kernliste, Live.
curl -s -m 5 http://localhost:8081/health; echo
journalctl -u radar --since "-3 hours" --no-pager | grep -E "live:" | awk 'NR%20==1' | cut -c1-120
