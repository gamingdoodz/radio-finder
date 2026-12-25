#!/usr/bin/env python3
"""Valdrakor-Lieder für Hitradar bereitstellen (über radar-update.sh, nur lesen/kopieren, am Spiel ändert sich nichts, kein Abruf beim laufenden Spiel).
Ablageort (vom Spiel gefüllt: version.txt, lieder.json, playlists.json, audio/<kennung>_de|en.ogg) = Einstellung:
  Umgebung VALDRAKOR_DIR, sonst erste Zeile von /etc/hitradar/valdrakor-ordner, sonst /var/lib/serverabsprache/lieder.
Fehlt der Ordner oder ist er leer: still nichts tun. Alle 6 Stunden version.txt lesen; nur wenn sie sich geändert hat (und budget.hitradar.level in lage.json "frei" ist) Neues/Geändertes
nach OUT kopieren (sha256 vergleichen). Schema 2: lieder.json {lieder:[{kennung,titel,datei:{datei,bytes,sha256}}]}, playlists.json {playlists:[...]}. Caddy liefert statisch aus."""
import hashlib, json, os, shutil, sys, time

CONF = "/etc/hitradar/valdrakor-ordner"
OUT = os.environ.get("VALDRAKOR_OUT", "/var/lib/hitradar/valdrakor")

def quelle():
    d = os.environ.get("VALDRAKOR_DIR")
    if not d and os.path.exists(CONF):
        d = open(CONF, encoding="utf-8").readline().strip()
    d = d or "/var/lib/serverabsprache/lieder"
    return d if d and os.path.isdir(d) else None

LAGE = "/run/serverabsprache/lage.json"

def laden(src, name, key):
    try:
        return json.load(open(os.path.join(src, name), encoding="utf-8")).get(key, [])
    except Exception:
        return []

def sha(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while c := f.read(1 << 20): h.update(c)
    return h.hexdigest()

def kopieren_erlaubt():
    """Lieder prüfen/kopieren ist leichte Arbeit: erlaubt bei budget.hitradar.level "frei" (sparsam/pause: nicht). Ohne lage.json: warten."""
    try:
        d = json.load(open(LAGE, encoding="utf-8"))
        h = (d.get("budget") or {}).get("hitradar") or {}
        return (h.get("level") or d.get("regel")) == "frei"
    except Exception:
        return False

def quellen():
    """Ordner mit version.txt/lieder.json/playlists.json/audio/ : Valdrakor-Lieder und Hitradar Originals (Unterordner originals)."""
    d = quelle()
    return [] if not d else [("valdrakor", d), ("originals", os.path.join(d, "originals"))]

def uebernehmen(name, src, kopieren):
    """Lieder und Playlists einer Quelle; Dateien nur kopieren, wenn kopieren=True (Prüfsumme, nacheinander)."""
    res, pls, fehler = [], [], 0
    songs, pl = laden(src, "lieder.json", "lieder"), laden(src, "playlists.json", "playlists")
    for s in songs:
        i = s["kennung"]; f = s.get("datei") or {}
        n = os.path.basename(f.get("datei") or f"audio/{i}_de.ogg"); a = os.path.join(src, "audio", n); d = os.path.join(OUT, n)
        try:
            if kopieren and os.path.exists(a) and not (os.path.exists(d) and os.path.getsize(d) == os.path.getsize(a) and (not f.get("sha256") or sha(d) == f["sha256"])):
                shutil.copyfile(a, d + ".tmp")
                if f.get("sha256") and sha(d + ".tmp") != f["sha256"]:
                    os.remove(d + ".tmp"); print("Prüfsumme falsch", n); fehler += 1; continue
                os.replace(d + ".tmp", d)
        except OSError as e:
            print("Fehler", n, e); fehler += 1; continue
        if not os.path.exists(d): fehler += 1; continue
        res.append({"id": i, "titel": s["titel"], "titel_en": "", "dateien": {"de": n}, "ki": s.get("ki_angabe", ""), "ki_en": s.get("ai_disclosure", "")})
    ids = {r["id"] for r in res}
    for p in pl:
        l = [i for i in p["lieder"] if i in ids]
        if l: pls.append({"id": name + ":" + p["kennung"], "name": p["name_de"], "name_en": p.get("name_en", ""), "beschr": p.get("beschreibung_de", ""),
                          "beschr_en": p.get("beschreibung_en", ""), "lieder": l})
    return res, pls, fehler

def bilder_kopieren(erlaubt):
    """Themenbilder (KI, vom Spiel erzeugt) für die Kacheln: /var/lib/serverabsprache/bilder/*.jpg nach OUT/bilder (klein, nur wenn anders)."""
    src = os.environ.get("BILDER_DIR", "/var/lib/serverabsprache/bilder")
    if not erlaubt or not os.path.isdir(src): return
    os.makedirs(os.path.join(OUT, "bilder"), exist_ok=True)
    namen = []
    for n in sorted(os.listdir(src)):
        if not n.endswith(".jpg"): continue
        namen.append(n[:-4])
        a, d = os.path.join(src, n), os.path.join(OUT, "bilder", n)
        try:
            if not os.path.exists(d) or os.path.getsize(d) != os.path.getsize(a): shutil.copyfile(a, d + ".tmp"); os.replace(d + ".tmp", d)
        except OSError as e:
            print("Bild-Fehler", n, e)
    try:
        json.dump(namen, open(os.path.join(OUT, "bilder", "bilder.json"), "w"))
    except OSError: pass

def main():
    qs = quellen()
    if not qs:
        print("Kein Valdrakor-Ordner da, später wieder"); return 0
    os.makedirs(OUT, exist_ok=True)
    bilder_kopieren(kopieren_erlaubt())  # klein und schnell: bei jedem Lauf, auch innerhalb der 6 Stunden
    pruef = os.path.join(OUT, ".geprueft")
    if os.path.exists(pruef) and time.time() - os.path.getmtime(pruef) < 6 * 3600:
        return 0  # version.txt höchstens alle 6 Stunden lesen
    open(pruef, "w").close()
    erlaubt = kopieren_erlaubt()
    alle, plalle, neu = [], [], []
    for name, src in qs:
        try:
            ver = open(os.path.join(src, "version.txt"), encoding="utf-8").read().strip()
        except OSError:
            continue  # Ordner/version.txt noch nicht da: später wieder
        vf = os.path.join(OUT, f"version-{name}.txt")
        alt = open(vf, encoding="utf-8").read().strip() if os.path.exists(vf) else ""
        if alt != ver and not erlaubt:
            print(name, "neu, aber Stufe nicht frei (oder lage.json fehlt), später wieder"); open(pruef, "w").close(); os.utime(pruef, (0, 0)); continue
        res, pls, fehler = uebernehmen(name, src, alt != ver)
        alle += res; plalle += pls
        if alt != ver and not fehler: neu.append((vf, ver))
        print(name, len(res), "Lieder, Version", ver, "Fehler", fehler)
    if alle:
        plalle.sort(key=lambda p: not p["id"].startswith("originals:"))  # Hitradar Originals zuerst
        tmp = os.path.join(OUT, "songs.json.tmp")
        json.dump({"lieder": alle, "playlisten": plalle}, open(tmp, "w", encoding="utf-8"), ensure_ascii=False)
        os.replace(tmp, os.path.join(OUT, "songs.json"))
        for vf, ver in neu: open(vf, "w", encoding="utf-8").write(ver)
    return 0

sys.exit(main())
