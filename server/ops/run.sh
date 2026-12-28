#!/bin/bash
# Nur lesen: läuft radar ohne root?
ps -o user,pid,cmd -C python | grep radar
grep -hE '^(User|WorkingDirectory|ExecStart|NoNewPrivileges|Protect)' /etc/systemd/system/radar.service
ls -ld /opt/hitradar /var/lib/serverabsprache/dienste/hitradar.json; ls /opt/hitradar | head -30
ps -o user,cmd -C ffmpeg | head -3
ls /var/lib/hitradar-nonroot-fehler 2>&1
sleep 60
curl -s -m 5 http://localhost:8081/health | cut -c1-200; echo
journalctl -u radar -n 6 --no-pager | cut -c1-160
# 1
