#!/bin/bash
# Nur lesen: Live-Zahl.
curl -s -m 5 http://localhost:8081/health | head -c 120; echo
