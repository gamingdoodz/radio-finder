#!/usr/bin/env python3
"""Valdrakor-Lieder für Hitradar bereitstellen (über radar-update.sh, nur lesen/kopieren, am Spiel ändert sich nichts, kein Abruf beim laufenden Spiel).
Ablageort (vom Spiel gefüllt: <kennung>_de.ogg / _en.ogg, lieder.json, playlists.json) = Einstellung:
  Umgebung VALDRAKOR_DIR, sonst erste Zeile der Datei /etc/hitradar/valdrakor-ordner. Ohne Ordner passiert nichts.
Nur nachts 1-6 Uhr (oder wenn songs.json fehlt); kopiert nur Neues/Geändertes nach OUT. Caddy liefert statisch aus."""
import json, os, shutil, sys, time

CONF = "/etc/hitradar/valdrakor-ordner"
OUT = os.environ.get("VALDRAKOR_OUT", "/var/lib/hitradar/valdrakor")
HERE = os.path.dirname(os.path.abspath(__file__))

def quelle():
    d = os.environ.get("VALDRAKOR_DIR")
    if not d and os.path.exists(CONF):
        d = open(CONF, encoding="utf-8").readline().strip()
    return d if d and os.path.isdir(d) else None

def laden(src, name):
    """Datei aus dem Ablageort, sonst Kopie im Repo (nur für die Listen)."""
    for p in (os.path.join(src, name), os.path.join(HERE, "../config", "valdrakor-" + ("playlisten.json" if name == "playlists.json" else name))):
        try:
            return json.load(open(p, encoding="utf-8"))
        except Exception:
            pass
    return []

def main():
    src = quelle()
    if not src:
        print("Kein Valdrakor-Ordner eingestellt/vorhanden, nichts zu tun"); return 0
    if os.path.exists(os.path.join(OUT, "songs.json")) and not 1 <= time.localtime().tm_hour < 6:
        return 0
    songs, pl = laden(src, "lieder.json"), laden(src, "playlists.json")
    os.makedirs(OUT, exist_ok=True)
    st = os.statvfs(OUT); free = st.f_bavail * st.f_frsize
    res = []
    for s in songs:
        i = s["kennung"]; files = {}
        for lang in ("de", "en"):
            n = f"{i}_{lang}.ogg"; a = os.path.join(src, n); d = os.path.join(OUT, n)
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
    print(len(res), "Valdrakor-Lieder aus", src)

sys.exit(main())
