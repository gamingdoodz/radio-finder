#!/usr/bin/env python3
"""Valdrakor-Lieder für Hitradar bereitstellen (über radar-update.sh, nur lesen/kopieren, am Spiel ändert sich nichts, kein Abruf beim laufenden Spiel).
Ablageort (vom Spiel gefüllt: version.txt, lieder.json, playlists.json, audio/<kennung>_de|en.ogg) = Einstellung:
  Umgebung VALDRAKOR_DIR, sonst erste Zeile von /etc/hitradar/valdrakor-ordner, sonst /var/lib/serverabsprache/lieder.
Fehlt der Ordner oder ist er leer: still nichts tun. Nur nachts 1-6 Uhr (oder wenn noch nichts da ist); nur wenn sich version.txt
geändert hat, Neues/Geändertes nach OUT kopieren. Caddy liefert statisch aus."""
import json, os, shutil, sys, time

CONF = "/etc/hitradar/valdrakor-ordner"
OUT = os.environ.get("VALDRAKOR_OUT", "/var/lib/hitradar/valdrakor")

def quelle():
    d = os.environ.get("VALDRAKOR_DIR")
    if not d and os.path.exists(CONF):
        d = open(CONF, encoding="utf-8").readline().strip()
    d = d or "/var/lib/serverabsprache/lieder"
    return d if d and os.path.isdir(d) else None

def laden(src, name):
    try:
        return json.load(open(os.path.join(src, name), encoding="utf-8"))
    except Exception:
        return []

def main():
    src = quelle()
    if not src:
        print("Kein Valdrakor-Ordner da, später wieder"); return 0
    neu = os.path.exists(os.path.join(OUT, "songs.json"))
    if neu and not 1 <= time.localtime().tm_hour < 6:
        return 0
    try:
        ver = open(os.path.join(src, "version.txt"), encoding="utf-8").read().strip()
    except OSError:
        print("Noch keine version.txt, später wieder"); return 0
    vf = os.path.join(OUT, "version.txt")
    if neu and os.path.exists(vf) and open(vf, encoding="utf-8").read().strip() == ver:
        return 0
    songs, pl = laden(src, "lieder.json"), laden(src, "playlists.json")
    os.makedirs(OUT, exist_ok=True)
    st = os.statvfs(OUT); free = st.f_bavail * st.f_frsize
    res = []
    for s in songs:
        i = s["kennung"]; files = {}
        for lang in ("de", "en"):
            n = f"{i}_{lang}.ogg"; a = os.path.join(src, "audio", n); d = os.path.join(OUT, n)
            if not os.path.exists(a): continue
            try:
                if not os.path.exists(d) or os.path.getsize(d) != os.path.getsize(a) or os.path.getmtime(d) < os.path.getmtime(a):
                    if lang == "en" and free < 3 << 30: continue  # Platte knapp: nur deutsch
                    shutil.copyfile(a, d + ".tmp"); os.replace(d + ".tmp", d)
                files[lang] = n
            except OSError as e:
                print("Fehler", n, e)
        if "de" in files:
            res.append({"id": i, "titel": s["titel_de"], "titel_en": s.get("titel_en", ""), "dateien": files})
    if res:
        ids = {r["id"] for r in res}
        pls = [{"id": p["kennung"], "name": p["name_de"], "name_en": p.get("name_en", ""), "beschr": p.get("beschreibung_de", ""),
                "beschr_en": p.get("beschreibung_en", ""), "lieder": [i for i in p["lieder"] if i in ids]} for p in pl]
        tmp = os.path.join(OUT, "songs.json.tmp")
        json.dump({"lieder": res, "playlisten": [p for p in pls if p["lieder"]]}, open(tmp, "w", encoding="utf-8"), ensure_ascii=False)
        os.replace(tmp, os.path.join(OUT, "songs.json"))
        open(vf, "w", encoding="utf-8").write(ver)
    print(len(res), "Valdrakor-Lieder aus", src)

sys.exit(main())
