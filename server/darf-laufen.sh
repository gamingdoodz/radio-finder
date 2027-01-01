#!/bin/bash
# Darf Hitradar laufen? Exit 0 = ja, 1 = nein (Pause/Aus von der gemeinsamen Serververwaltung).
# Marke /var/lib/hofmeister/marken/hitradar.json existiert nur, solange der Dienst nicht laufen soll.
# Fehlt sie, ist sie kaputt, abgelaufen oder von unbekannter Version: normal laufen (höchstens Warnung).
# Wird nach /usr/local/bin/hitradar-darf kopiert (von radar-update.sh); nur lesen, nichts ändern.
M=/var/lib/hofmeister/marken/hitradar.json
if [ -f "$M" ]; then
  python3 -I - "$M" <<'PY' || exit 1
import json, sys, time
try:
    d = json.load(open(sys.argv[1]))
    if d.get("v") != 1 or d.get("zustand") not in ("pause", "aus"):
        raise ValueError("unbekannt")
    bis = int(d.get("bis", 0))
    if bis == 0 or bis > time.time() * 1000:
        sys.exit(1)   # gültig: nicht laufen
except SystemExit:
    raise
except Exception as e:
    print("Warnung: Marke unlesbar (%s), Hitradar läuft normal" % e, file=sys.stderr)
PY
fi
# Spätere Verwaltung: nur ein ausdrückliches Exit 1 sperrt, ein Fehlen oder Absturz nie
D=/opt/hofmeister/bin/darf-laufen
if [ -x "$D" ]; then "$D" hitradar >/dev/null 2>&1; [ $? -eq 1 ] && exit 1; fi
exit 0
