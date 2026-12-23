#!/usr/bin/env python3
"""Valdrakor-Lieder für Hitradar bereitstellen (läuft stündlich per radar-update, nur lesend auf Valdrakor).
Kopiert neue/geänderte Lieder (assets/audio/lieder/*_de|en.ogg) in Hitradars eigenen Ordner und schreibt songs.json.
Neue Lieder des Spiels kommen so von selbst dazu. Ausliefern macht Caddy (statisch), nicht radar."""
import json, os, re, shutil, sys

SRC = os.environ.get("VALDRAKOR_DIR", "/opt/valdrakor")
OUT = os.environ.get("VALDRAKOR_OUT", "/var/lib/hitradar/valdrakor")
LIEDER = os.path.join(SRC, "assets/audio/lieder")

def titles(path):
    try:
        t = open(path, encoding="utf-8").read()
    except OSError:
        return {}
    return {k: re.sub(r"\\(.)", r"\1", v) for k, v in re.findall(r"\b(\w+): '((?:[^'\\]|\\.)*)'", t)}

def main():
    if not os.path.isdir(LIEDER):
        print("Valdrakor-Lieder nicht gefunden:", LIEDER); return 0
    de = titles(os.path.join(SRC, "shared/liedtitel.ts"))
    en = titles(os.path.join(SRC, "shared/lang/en_liedtitel.ts"))
    os.makedirs(OUT, exist_ok=True)
    free = shutil.disk_usage(OUT).free
    songs = []
    for f in sorted(os.listdir(LIEDER)):
        m = re.fullmatch(r"(\w+)_de\.ogg", f)
        if not m: continue
        i = m.group(1)
        files = {}
        for lang in ("de", "en"):
            n = f"{i}_{lang}.ogg"; s = os.path.join(LIEDER, n); d = os.path.join(OUT, n)
            if not os.path.exists(s): continue
            if not os.path.exists(d) or os.path.getmtime(d) < os.path.getmtime(s) or os.path.getsize(d) != os.path.getsize(s):
                if free < 3 << 30 and lang == "en": continue  # Platte knapp: nur deutsche Fassung
                shutil.copy2(s, d + ".tmp"); os.replace(d + ".tmp", d)
            files[lang] = n
        songs.append({"id": i, "titel": de.get(i) or i.replace("_", " ").capitalize(), "titel_en": en.get(i) or "", "dateien": files})
    tmp = os.path.join(OUT, "songs.json.tmp")
    json.dump(songs, open(tmp, "w", encoding="utf-8"), ensure_ascii=False)
    os.replace(tmp, os.path.join(OUT, "songs.json"))
    print(len(songs), "Valdrakor-Lieder")
    return 0

sys.exit(main())
