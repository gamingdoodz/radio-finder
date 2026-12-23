#!/bin/bash
# Nur lesen: Live-Zahl und Kern.
curl -s -m 5 http://localhost:8081/health | cut -c1-420; echo
journalctl -u radar --since "-40 min" --no-pager | grep "live:" | awk 'NR%4==1' | cut -c1-120
