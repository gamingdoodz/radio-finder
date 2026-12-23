#!/usr/bin/env python3
"""Valdrakor-Lieder für Hitradar bereitstellen (stündlich über radar-update.sh, nur lesen, am Spiel ändert sich nichts).
Liste: erst die vom Spiel (GAME/assets/audio/lieder/lieder.json, falls es sie ausliefert), sonst config/valdrakor-lieder.json.
Fehlende/geänderte Ogg-Dateien lädt das Skript langsam (eine nach der anderen) von der öffentlichen /assets/-Route des Spiels
in Hitradars eigenen Ordner. Ausliefern macht Caddy statisch, radar bleibt unbelastet."""
import json, os, sys, time, urllib.request

GAME = os.environ.get("VALDRAKOR_URL", "https://valdrakor.duckdns.org:8443")
OUT = os.environ.get("VALDRAKOR_OUT", "/var/lib/hitradar/valdrakor")
HERE = os.path.dirname(os.path.abspath(__file__))
BASE = GAME + "/assets/audio/lieder/"

def get(url, method="GET", t=30):
    req = urllib.request.Request(url, method=method, headers={"User-Agent": "Hitradar-Sync"})
    return urllib.request.urlopen(req, timeout=t)

def liste():
    try:
        return json.load(get(BASE + "lieder.json")), "Spiel"
    except Exception:
        return json.load(open(os.path.join(HERE, "../config/valdrakor-lieder.json"), encoding="utf-8")), "Repo"

def main():
    songs, quelle = liste()
    os.makedirs(OUT, exist_ok=True)
    free = os.statvfs(OUT).f_bavail * os.statvfs(OUT).f_frsize
    res = []
    for s in songs:
        i = s["kennung"]; files = {}
        for lang in ("de", "en"):
            n = f"{i}_{lang}.ogg"; d = os.path.join(OUT, n)
            try:
                if os.path.exists(d):
                    files[lang] = n
                    if int(get(BASE + n, "HEAD").headers.get("Content-Length", -1)) == os.path.getsize(d): continue
                elif lang == "en" and free < 3 << 30: continue  # Platte knapp: nur deutsch
                with get(BASE + n, t=60) as r, open(d + ".tmp", "wb") as f:
                    while c := r.read(1 << 16): f.write(c)
                os.replace(d + ".tmp", d); files[lang] = n; time.sleep(1)
            except Exception as e:
                print("Fehler", n, e)
        if "de" in files:
            res.append({"id": i, "titel": s["titel_de"], "titel_en": s.get("titel_en", ""), "dateien": files})
    if res:
        tmp = os.path.join(OUT, "songs.json.tmp")
        json.dump(res, open(tmp, "w", encoding="utf-8"), ensure_ascii=False)
        os.replace(tmp, os.path.join(OUT, "songs.json"))
    print(len(res), "Valdrakor-Lieder (Liste:", quelle + ")")

sys.exit(main())
