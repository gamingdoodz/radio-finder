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

def main():
    src = quelle()
    if not src:
        print("Kein Valdrakor-Ordner da, später wieder"); return 0
    os.makedirs(OUT, exist_ok=True)
    pruef = os.path.join(OUT, ".geprueft")
    if os.path.exists(pruef) and time.time() - os.path.getmtime(pruef) < 6 * 3600:
        return 0  # version.txt höchstens alle 6 Stunden lesen
    try:
        ver = open(os.path.join(src, "version.txt"), encoding="utf-8").read().strip()
    except OSError:
        print("Noch keine version.txt, später wieder"); return 0
    open(pruef, "w").close()
    vf = os.path.join(OUT, "version.txt")
    fertig = os.path.exists(os.path.join(OUT, "songs.json")) and os.path.exists(vf) and open(vf, encoding="utf-8").read().strip() == ver
    if fertig: return 0
    if not kopieren_erlaubt():
        print("Stufe nicht frei (oder lage.json fehlt), später wieder"); return 0
    songs, pl = laden(src, "lieder.json", "lieder"), laden(src, "playlists.json", "playlists")
    res, fehler = [], 0
    for s in songs:
        i = s["kennung"]; f = s.get("datei") or {}
        n = os.path.basename(f.get("datei") or f"audio/{i}_de.ogg"); a = os.path.join(src, "audio", n); d = os.path.join(OUT, n)
        if not os.path.exists(a): fehler += 1; continue
        try:
            if not (os.path.exists(d) and os.path.getsize(d) == os.path.getsize(a) and (not f.get("sha256") or sha(d) == f["sha256"])):
                shutil.copyfile(a, d + ".tmp")
                if f.get("sha256") and sha(d + ".tmp") != f["sha256"]:
                    os.remove(d + ".tmp"); print("Prüfsumme falsch", n); fehler += 1; continue
                os.replace(d + ".tmp", d)
            res.append({"id": i, "titel": s["titel"], "titel_en": "", "dateien": {"de": n}})
        except OSError as e:
            print("Fehler", n, e); fehler += 1
    if res:
        ids = {r["id"] for r in res}
        pls = [{"id": p["kennung"], "name": p["name_de"], "name_en": p.get("name_en", ""), "beschr": p.get("beschreibung_de", ""),
                "beschr_en": p.get("beschreibung_en", ""), "lieder": [i for i in p["lieder"] if i in ids]} for p in pl]
        tmp = os.path.join(OUT, "songs.json.tmp")
        json.dump({"lieder": res, "playlisten": [p for p in pls if p["lieder"]]}, open(tmp, "w", encoding="utf-8"), ensure_ascii=False)
        os.replace(tmp, os.path.join(OUT, "songs.json"))
        if not fehler: open(vf, "w", encoding="utf-8").write(ver)  # sonst nächster Lauf nochmal
    print(len(res), "Valdrakor-Lieder aus", src, "Version", ver, "Fehler", fehler)

sys.exit(main())
