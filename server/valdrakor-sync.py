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

def liste(name):
    """Erst die Datei vom Spiel (lieder.json / playlists.json), sonst die Kopie im Repo."""
    try:
        return json.load(get(BASE + name)), "Spiel"
    except Exception:
        fn = "valdrakor-lieder.json" if name == "lieder.json" else "valdrakor-playlisten.json"
        return json.load(open(os.path.join(HERE, "../config", fn), encoding="utf-8")), "Repo"

def main():
    # Nachts 1-6 Uhr (oder beim ersten Mal) prüfen, sonst nichts anfragen
    if os.path.exists(os.path.join(OUT, "songs.json")) and not 1 <= time.localtime().tm_hour < 6:
        return 0
    songs, quelle = liste("lieder.json")
    pl, _ = liste("playlists.json")
    os.makedirs(OUT, exist_ok=True)
    free = os.statvfs(OUT).f_bavail * os.statvfs(OUT).f_frsize
    res = []
    for s in songs:
        i = s["kennung"]; files = {}
        for lang in ("de", "en"):
            n = f"{i}_{lang}.ogg"; d = os.path.join(OUT, n)
            try:
                if os.path.exists(d):
                    files[lang] = n; continue  # vorhandene Dateien nie neu anfragen (Spielserver schonen)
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
        ids = {r["id"] for r in res}
        pls = [{"id": p["kennung"], "name": p["name_de"], "name_en": p["name_en"], "beschr": p["beschreibung_de"], "beschr_en": p["beschreibung_en"],
                "lieder": [i for i in p["lieder"] if i in ids]} for p in pl]
        json.dump({"lieder": res, "playlisten": [p for p in pls if p["lieder"]]}, open(tmp, "w", encoding="utf-8"), ensure_ascii=False)
        os.replace(tmp, os.path.join(OUT, "songs.json"))
    print(len(res), "Valdrakor-Lieder (Liste:", quelle + ")")

sys.exit(main())
