#!/bin/bash
# Nur lesen: ffmpeg da? Mithören-Stand.
command -v ffmpeg && ffmpeg -version | head -1 || echo "ffmpeg fehlt"
dpkg -l ffmpeg 2>/dev/null | tail -1 | cut -c1-80
systemctl show radar -p ActiveEnterTimestamp,MemoryCurrent
journalctl -u radar --since "-30 min" --no-pager | grep -iE "ffmpeg|mithör|testmodus" | tail -5 | cut -c1-200
