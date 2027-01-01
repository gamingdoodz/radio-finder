"""
Radar-Server: beobachtet rund um die Uhr tausende Internetradios und weiß,
was gerade wo läuft. Die App fragt nur noch hier – Suche in unter einer Sekunde.

API:
  GET /health                -> {"ok": true, "stations": n, "live": n}
  GET /search?q=<text>       -> Sender, auf denen das gerade läuft
  GET /now?limit=<n>         -> alles, was gerade läuft (neueste zuerst)
"""
import asyncio
import datetime
import base64
import gzip
import html
import json
import os
import socket
import re
import time
import unicodedata
from urllib.parse import urlparse

import aiohttp
from aiohttp import web

PORT = int(os.environ.get("PORT", "8080"))
MAX_STATIONS = int(os.environ.get("MAX_STATIONS", "12000"))
CONCURRENCY = min(160, int(os.environ.get("CONCURRENCY", "250")))   # 23.12.: ~600 offene Verbindungen bremsten andere Dienste (Empfang)

# ---------- Serverabsprache mit Valdrakor (Details: docs/SERVER-ABSPRACHE.md im Valdrakor-Repo) ----------
# Vorrang auf dem Server: Spiel vor Broker vor Hitradar vor Neuem. Das Spiel entscheidet.
# Stufe für Hitradar: budget.hitradar.level = frei | sparsam | pause
#   1. /api/last des Spiels  2. ohne Netz /run/serverabsprache/lage.json (gleiches Feld)
#   3. Datei fehlt oder älter als 2 Minuten: sparsam; nach 15 Minuten ohne Datei selbst messen
#      (Last je Kern ab 1,5 oder freier Speicher unter 10 % = pause, ab 1,0 oder unter 20 % = sparsam, sonst frei)
# frei = normal | sparsam = nichts Schweres neu anfangen, ein Drittel der Abfragen, keine KI, keine Cover
# pause = radar und KI fangen nichts Neues an; die App bekommt weiter den letzten Stand
# Meldung "jetzt": leicht (normal) | schwer (Senderliste laden, bis max. 6 h) | ruhe (bei pause, kaum Bedarf)
#   | update (nur radar-update/absprache.py: vor Neustart, bis max. 1 h, erst bei lage.json updateErlaubt true,
#     nie wenn updateDran "spiel"; danach sofort leicht). Ein laufendes "update" wird hier nie überschrieben.
# Die systemd-Grenzen des Spiels (radar.service.d/60-sparsam.conf) werden hier nie verändert.
LAGE_FILE = os.environ.get("ABSPRACHE_LAGE", "/run/serverabsprache/lage.json")
DIENST_FILE = os.environ.get("ABSPRACHE_DIENST", "/var/lib/serverabsprache/dienste/hitradar.json")
GAME_LAST_URL = os.environ.get("GAME_LAST_URL", "http://127.0.0.1:8100/api/last")
SPAR = {"low": False, "pause": False, "modus": "frei", "quelle": "start", "stufe": 0, "since": 0}
MELDUNG = {"jetzt": "leicht", "bis": 0, "am": 0}
NACHT = {"an": False}     # 1–6 Uhr (Berlin): Meldung bleibt "leicht", Hitradar fragt halb so oft ab (Vorgabe von Betreiber, 13.12.)


def ist_nacht() -> bool:
    try:
        from zoneinfo import ZoneInfo
        h = datetime.datetime.now(ZoneInfo("Europe/Berlin")).hour
    except Exception:
        h = (time.gmtime().tm_hour + 1) % 24
    return 1 <= h < 6



def _level(d):
    """budget.hitradar.level aus der Antwort des Spiels (oder None)."""
    try:
        v = d["budget"]["hitradar"]["level"]
        v = str(v).strip().lower()
        return v if v in ("frei", "sparsam", "pause") else None
    except Exception:
        return None


def _selbst_messen() -> str:
    try:
        last = os.getloadavg()[0] / (os.cpu_count() or 1)
        mem = {}
        for line in open("/proc/meminfo"):
            k, v = line.split(":", 1)
            mem[k] = int(v.split()[0])
        frei = mem.get("MemAvailable", 0) / max(1, mem.get("MemTotal", 1))
    except Exception:
        return "sparsam"
    if last >= 1.5 or frei < 0.10:
        return "pause"
    if last >= 1.0 or frei < 0.20:
        return "sparsam"
    return "frei"


UNITS = ("radar.service", "llm.service")
CPU = {"usec": 0, "t": 0.0, "pct": 0.0}


def _cg(unit, name):
    return open(f"/sys/fs/cgroup/system.slice/{unit}/{name}").read()


def _ram_mb() -> int:
    """Ehrlich: was radar.py und die eigene KI (llm.service) gerade wirklich belegen (ohne frei gebbaren
    Datei-Zwischenspeicher), aufgerundet auf 100 MB."""
    total = 0
    for unit in UNITS:
        try:
            cur = int(_cg(unit, "memory.current").strip())
            stat = dict(l.split() for l in _cg(unit, "memory.stat").splitlines())
            total += max(0, cur - int(stat.get("inactive_file", 0)))
        except Exception:
            pass
    if total <= 0:
        try:
            import resource
            total = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss * 1024
        except Exception:
            total = 1200 * 1024 * 1024
    mb = total / (1024 * 1024)
    return int(-(-mb // 100) * 100)


def _cpu_messen():
    """Mittlere CPU von radar und KI in Prozent eines Kerns (gleitender Mittelwert, alle 30 s gemessen)."""
    usec = 0
    for unit in UNITS:
        try:
            for l in _cg(unit, "cpu.stat").splitlines():
                if l.startswith("usage_usec"):
                    usec += int(l.split()[1])
        except Exception:
            pass
    t = time.time()
    if CPU["t"] and usec >= CPU["usec"]:
        pct = (usec - CPU["usec"]) / 1e4 / max(1.0, t - CPU["t"])
        CPU["pct"] = pct if CPU["pct"] == 0 else 0.9 * CPU["pct"] + 0.1 * pct
    CPU.update(usec=usec, t=t)


def _cpu_pct() -> int:
    """Gemessene CPU aufgerundet auf 10 %, mindestens 10; vor der ersten Messung 50."""
    if not CPU["pct"]:
        return 50
    return max(10, int(-(-CPU["pct"] // 10) * 10))


def melden(jetzt: str = "leicht", bis_s: int = 0):
    """Anmeldung/Meldung in /var/lib/serverabsprache/dienste/hitradar.json (beim Start, täglich, vor/nach schwerer Arbeit)."""
    now_ms = int(time.time() * 1000)
    # Ein laufendes Update (eingetragen von radar-update / absprache.py) nie überschreiben
    if jetzt != "update":
        try:
            with open(DIENST_FILE, encoding="utf-8") as h:
                alt = json.load(h)
            if alt.get("jetzt") == "update" and int(alt.get("bis") or 0) > now_ms:
                MELDUNG.update(jetzt="update", bis=int(alt["bis"]), am=time.time())
                return
        except Exception:
            pass
    bis = 0
    if jetzt == "schwer":
        bis = now_ms + min(max(bis_s, 60), 6 * 3600) * 1000     # höchstens 6 Stunden
    elif jetzt == "update":
        bis = now_ms + min(max(bis_s, 60), 3600) * 1000         # höchstens 1 Stunde
    info = {"prio": "hitradar", "was": "Radio und KI", "unit": "radar.service", "jetzt": jetzt, "bis": bis,
            "cpu": _cpu_pct(), "ramMb": _ram_mb(), "t": now_ms}
    try:
        os.makedirs(os.path.dirname(DIENST_FILE), exist_ok=True)
        tmp = DIENST_FILE + ".tmp"
        with open(tmp, "w", encoding="utf-8") as h:
            json.dump(info, h)
        os.chmod(tmp, 0o644)
        os.replace(tmp, DIENST_FILE)
        MELDUNG.update(jetzt=jetzt, bis=bis, am=time.time())
        print(f"Serverabsprache: gemeldet {jetzt} ({info['ramMb']} MB)", flush=True)
    except Exception as e:
        # Ordner gehört dem Spiel (Schreibrecht kommt mit dessen nächstem Update): nichts ändern, nur protokollieren,
        # höchstens einmal pro Stunde, und nicht alle 30 s neu versuchen
        if time.time() - MELDUNG.get("fehler_am", 0) > 3600:
            print("Serverabsprache: Meldung nicht möglich:", e, flush=True)
            MELDUNG["fehler_am"] = time.time()
        MELDUNG.update(jetzt=jetzt, bis=bis, am=time.time())
    # Alte Anmeldung an falscher Stelle (bis 26.11.) entfernen
    try:
        os.remove(os.path.join(os.path.dirname(os.path.dirname(DIENST_FILE)), "hitradar.json"))
    except Exception:
        pass


HINWEISE_FILE = os.environ.get("ABSPRACHE_HINWEISE", "/run/serverabsprache/hinweise/hitradar.json")
HINWEISE = {"am": 0, "liste": [], "wichtig": 0}


def hinweise_lesen():
    """Hinweise des Spiels an Hitradar (einmal am Tag). Nur lesen und im Protokoll und in /health zeigen:
    nichts davon wird automatisch ausgeführt. Einträge mit "prio":"wichtig" werden als Aufgabe im Repo umgesetzt."""
    HINWEISE["am"] = time.time()
    try:
        with open(HINWEISE_FILE, encoding="utf-8") as h:
            d = json.load(h)
    except FileNotFoundError:
        HINWEISE.update(liste=[], wichtig=0)
        return
    except Exception as e:
        print("Serverabsprache: Hinweise nicht lesbar:", e, flush=True)
        return
    if isinstance(d, dict):
        d = d.get("hinweise") or d.get("liste") or [d]
    liste = []
    for x in d if isinstance(d, list) else []:
        if isinstance(x, dict):
            liste.append({k: str(v)[:300] for k, v in x.items() if isinstance(v, (str, int, float, bool))})
        elif isinstance(x, str):
            liste.append({"text": x[:300]})
    liste = liste[:20]
    HINWEISE.update(liste=liste, wichtig=sum(1 for x in liste if str(x.get("prio", "")).lower() == "wichtig"))
    for x in liste:
        print("Serverabsprache: Hinweis", json.dumps(x, ensure_ascii=False), flush=True)


def darf_schwer() -> bool:
    return SPAR["modus"] == "frei"


def _setze(modus: str, quelle: str):
    if modus != SPAR["modus"]:
        SPAR["since"] = int(time.time())
        print(f"Serverabsprache: Hitradar -> {modus} ({quelle})", flush=True)
    SPAR.update(modus=modus, quelle=quelle, low=modus != "frei", pause=modus == "pause")


async def follow_game():
    melden("leicht")
    ohne_datei_seit = None
    letzte_api = None
    async with aiohttp.ClientSession() as s:
        while True:
            modus, quelle = None, ""
            try:
                async with s.get(GAME_LAST_URL, timeout=aiohttp.ClientTimeout(total=4)) as r:
                    d = await r.json(content_type=None)
                SPAR["stufe"] = int(d.get("stufe") or 0)
                modus, quelle = _level(d), "api/last"
                if modus is None and d.get("hitradar") in ("low", "normal"):
                    modus = "sparsam" if d.get("hitradar") == "low" else "frei"   # ältere Spiel-Version
                if modus:
                    letzte_api = (time.time(), modus)
            except Exception:
                modus = None
            # Kurzer Aussetzer von /api/last: letzte Antwort gilt noch 2 Minuten (kein Hin und Her)
            if modus is None and letzte_api and time.time() - letzte_api[0] < 120:
                modus, quelle = letzte_api[1], "api/last"
            if modus is None:
                try:
                    if time.time() - os.path.getmtime(LAGE_FILE) < 120:
                        with open(LAGE_FILE, encoding="utf-8") as h:
                            modus, quelle = _level(json.load(h)), "lage.json"
                except Exception:
                    modus = None
            if modus is None:
                ohne_datei_seit = ohne_datei_seit or time.time()
                if time.time() - ohne_datei_seit >= 15 * 60:
                    modus, quelle = _selbst_messen(), "selbst gemessen"
                else:
                    modus, quelle = "sparsam", "keine Lage"
            else:
                ohne_datei_seit = None
            _setze(modus, quelle)
            _cpu_messen()
            if time.time() - HINWEISE["am"] > 24 * 3600:
                hinweise_lesen()
            # Bei "pause" braucht Hitradar kaum etwas: "ruhe", dann bekommen die anderen die Leistung
            NACHT["an"] = ist_nacht()
            soll = "ruhe" if modus == "pause" else "leicht"      # nachts weiter "leicht" (Vorgabe Valdrakor), nur halbe Abfragerate
            if MELDUNG["jetzt"] == "update":      # Update vorbei? Dann gilt wieder, was in der Datei steht
                try:
                    with open(DIENST_FILE, encoding="utf-8") as h:
                        alt = json.load(h)
                    if alt.get("jetzt") != "update":
                        MELDUNG.update(jetzt=alt.get("jetzt") or "leicht", bis=int(alt.get("bis") or 0))
                except Exception:
                    pass
            jetzt_ms = time.time() * 1000
            abgelaufen = MELDUNG["jetzt"] in ("schwer", "update") and MELDUNG["bis"] < jetzt_ms
            ruhig = MELDUNG["jetzt"] in ("leicht", "ruhe")
            # Stündlich neu melden (gemessene cpu/ramMb), bei Wechsel leicht <-> ruhe, abgelaufenes schwer/update
            if abgelaufen or (ruhig and (time.time() - MELDUNG["am"] > 3600 or MELDUNG["jetzt"] != soll)):
                melden(soll)
            await asyncio.sleep(30)
FRESH_SECONDS = 6 * 60
UA = "RadarServer/1.0"
RB_SERVERS = ["de1.api.radio-browser.info", "fi1.api.radio-browser.info", "de2.api.radio-browser.info"]

stations: list[dict] = []
now: dict[str, dict] = {}          # station id -> {title, norm, since, time}
no_status: set[str] = set()        # Server ohne Icecast-Statusseite
last_round = {"seconds": 0, "at": 0}


def normalize(s: str) -> str:
    s = unicodedata.normalize("NFD", s.lower())
    s = "".join(c for c in s if unicodedata.category(c) != "Mn")
    return re.sub(r"[^\w]+", " ", s).strip()


# Werbung/Ansagen, die wie "Künstler - Titel" aussehen ("Ein bisschen Verbraucherinformationen - paypal.com")
JUNK = re.compile(r"(?i)verbraucherinfo|ein angebot de[rs]|livestream|werbung|anzeige|hotline|jetzt anrufen|www\.|"
                  r"\b[\w-]+\.(?:com|de|ch|at|fm|net|org|info|eu|io|radio)\b|\d{3,}[\s/-]\d{2,}[\s/-]?\d*")


def is_song(t: str) -> bool:
    return (" - " in t or " – " in t) and not JUNK.search(t)


def put(st: dict, title: str):
    title = html.unescape(title).strip()
    t = time.time()
    old = now.get(st["id"])
    # exact = Liedanfang wirklich beobachtet (Wechsel zwischen zwei Abfragen). Sonst unbekannt (lief schon vorher).
    # acc = Genauigkeit des Anfangs in Sekunden (± so viel), nur sinnvoll bei exact
    if old and old["title"] == title and t - old["time"] < FRESH_SECONDS:
        since, exact, acc = old["since"], old.get("exact", False), old.get("acc", 60)
    elif old and t - old["time"] < 120:
        # Mitte zwischen den zwei Abfragen ist die beste Schätzung ...
        since, exact, acc = (old["time"] + t) / 2, True, (t - old["time"]) / 2
        # ... außer Anfang und Länge des vorigen Liedes sind bekannt: dann beginnt das neue, wo das alte endet
        dur = (covers.get(old.get("norm", "")) or {}).get("dur", 0)
        if old.get("exact") and dur and old.get("acc", 99) <= 15:
            ende = old["since"] + dur
            if old["time"] <= ende <= t:
                since, acc = ende, max(3, old.get("acc", 5))
    else:
        since, exact, acc = t, False, 60
    norm = normalize(title)
    now[st["id"]] = {"title": title, "norm": norm, "since": since, "time": t, "exact": exact, "acc": round(acc)}
    # Für die Kernliste: wann hier zuletzt Musik lief (Sender bleiben auch während Nachrichten drin)
    if is_song(title) and not TALK.search(title):
        song_seen[st["id"]] = t
    # Liedlänge im Hintergrund holen (für die genaue Prüfung am Liedende)
    if since != (old or {}).get("since") and is_song(title) and (norm not in covers or (covers[norm] and "dur" not in covers[norm])) and len(cover_queue) < 5000:
        cover_queue[norm] = title
    # Neues Lied auf einem Sender aus DE/AT/CH: für die Radio-Charts zählen
    if (not old or old["title"] != title) and is_song(title) and not TALK.search(title):
        if st.get("cc") in ("DE", "AT", "CH"):
            count_play(norm, title, st["id"], t)
        learn_neighbors(st["id"], norm, title)


# ---------------- Ähnliche Lieder: was Sender oft direkt hintereinander spielen ----------------
SIMILAR_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "similar.json")
last_song: dict = {}     # Sender -> zuletzt gespieltes Lied (norm)
neighbors: dict = {}     # norm -> {norm: Anzahl}
_neighbors_pruned = {"t": 0.0}
song_titles: dict = {}   # norm -> Titel


def learn_neighbors(sid, norm, title):
    song_titles[norm] = title
    prev = last_song.get(sid)
    last_song[sid] = norm
    if not prev or prev == norm:
        return
    for a, b in ((prev, norm), (norm, prev)):
        d = neighbors.setdefault(a, {})
        d[b] = d.get(b, 0) + 1
        if len(d) > 40:  # nur die häufigsten Nachbarn behalten
            for k, _ in sorted(d.items(), key=lambda kv: kv[1])[:15]:
                del d[k]
    # Speicher begrenzen: seltene Lieder vergessen. Höchstens alle 5 Min. (der Durchlauf über alle Einträge kostete
    # bei jedem Liedwechsel ~90 % der CPU von radar, gemessen mit py-spy am 13.12.) und gleich bis 150.000 herunter (RAM: 17:40 lag radar bei 1,26 GB, über MemoryHigh 1200M)
    if len(neighbors) > 100_000 and time.time() - _neighbors_pruned["t"] > 300:
        _neighbors_pruned["t"] = time.time()
        thr = 3
        while True:
            for k in [k for k, d in neighbors.items() if sum(d.values()) < thr]:
                neighbors.pop(k, None)
            if len(neighbors) <= 70_000 or thr > 100:
                break
            thr *= 2
        for k in [k for k in song_titles if k not in neighbors]:
            song_titles.pop(k, None)
        last_song.clear() if len(last_song) > 20_000 else None


def save_similar():
    try:
        keep = {k: dict(sorted(d.items(), key=lambda kv: -kv[1])[:25]) for k, d in neighbors.items() if sum(d.values()) >= 2}
        titles = {k: song_titles[k] for k in set(keep) | {n for d in keep.values() for n in d} if k in song_titles}
        with open(SIMILAR_FILE + ".tmp", "w", encoding="utf-8") as f:
            json.dump({"n": keep, "t": titles}, f)
        os.replace(SIMILAR_FILE + ".tmp", SIMILAR_FILE)
    except Exception as e:
        print("Ähnliche speichern:", e, flush=True)


def load_similar():
    try:
        with open(SIMILAR_FILE, encoding="utf-8") as f:
            d = json.load(f)
        n = d.get("n", {})
        if len(n) > 70_000:   # RAM: nur die 70.000 meistgespielten Lieder behalten
            top = sorted(n, key=lambda k: -sum(n[k].values()))[:70_000]
            n = {k: n[k] for k in top}
        neighbors.update(n)
        t = d.get("t", {})
        song_titles.update({k: v for k, v in t.items() if k in n})
        del d, n, t
        print(f"Ähnliche Lieder geladen: {len(neighbors)}", flush=True)
    except Exception:
        pass


_similar_cache: dict = {}


async def h_similar(req):
    q = normalize(req.query.get("q", ""))
    if not q:
        return web.json_response([])
    hit = _similar_cache.get(q)
    if hit and time.time() - hit[0] < 600:
        return gz(web.json_response(hit[1]))
    key = q if q in neighbors else None
    if key is None:
        # Ungefähr passend: Lied, das alle Wörter enthält (das mit den meisten Daten)
        words = q.split()
        best = 0
        # höchstens 150.000 Lieder durchsehen, damit der Server nicht blockiert
        for i, (k, d) in enumerate(neighbors.items()):
            if i > 150_000:
                break
            if all(w in k for w in words):
                n = sum(d.values())
                if n > best:
                    best, key = n, k
    out = []
    if key:
        for k, n in sorted(neighbors[key].items(), key=lambda kv: -kv[1])[:30]:
            if n >= 2 and k in song_titles:
                out.append({"title": song_titles[k], "score": n})
    if len(_similar_cache) > 3000:
        _similar_cache.clear()
    _similar_cache[q] = (time.time(), out)
    return gz(web.json_response(out))


SHARED: dict = {}  # gemeinsam genutzte Verbindung (vom Scanner)


# ---------------- Cover für alle: einmal bei Deezer holen, für alle Nutzer merken ----------------
cover_queue: dict = {}   # norm -> Titel, dessen Länge/Cover noch geholt werden soll


async def cover_worker():
    """Holt Liedlängen nach und nach (Deezer erlaubt nur wenige Anfragen pro Sekunde)."""
    while True:
        await asyncio.sleep(5 if SPAR["low"] else 0.4)
        if SPAR["pause"] or not cover_queue or "session" not in SHARED:
            continue
        norm, title = next(iter(cover_queue.items()))
        cover_queue.pop(norm, None)
        if norm in covers and (not covers[norm] or "dur" in covers[norm]):
            continue
        try:
            await find_cover(title)
        except Exception:
            pass


COVERS_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "covers.json")
covers: dict = {}          # norm -> {"art","title","artist"} oder {} (= nichts gefunden)
_cover_sem = asyncio.Semaphore(4)
_cover_last = {"t": 0.0}


def load_covers():
    try:
        with open(COVERS_FILE, encoding="utf-8") as f:
            covers.update(json.load(f))
    except Exception:
        pass


def save_covers():
    try:
        with open(COVERS_FILE + ".tmp", "w", encoding="utf-8") as f:
            json.dump(covers, f)
        os.replace(COVERS_FILE + ".tmp", COVERS_FILE)
    except Exception:
        pass


async def find_cover(title: str):
    key = normalize(title)
    if key in covers and (not covers[key] or "dur" in covers[key]):
        return covers[key]
    artist = re.split(r" - | – ", title, 1)[0].strip()
    song = re.split(r" - | – ", title, 1)[-1]
    song = re.sub(r"\(.*?\)|\[.*?\]", "", song).strip()
    res = {}
    try:
        # Erst genau, dann nur mit dem Hauptkünstler (z. B. "feat. Seth McFarland" falsch geschrieben)
        main_artist = re.split(r"(?i)\s+(?:feat\.?|ft\.?|featuring|x|&|und|and|vs\.?)\s+|,", artist)[0].strip()
        data = {}
        for q in dict.fromkeys([f"{artist} {song}", f"{main_artist} {song}"]):
            async with _cover_sem:
                # Deezer erlaubt ~50 Abfragen je 5 s: höchstens ~6 pro Sekunde
                wait = _cover_last["t"] + 0.17 - time.time()
                _cover_last["t"] = max(time.time(), _cover_last["t"] + 0.17)
                if wait > 0:
                    await asyncio.sleep(wait)
                async with SHARED["session"].get("https://api.deezer.com/search", params={"q": q, "limit": "5"},
                                                 timeout=aiohttp.ClientTimeout(total=8)) as r:
                    data = await r.json(content_type=None)
            if isinstance(data, dict) and data.get("error"):
                return None  # Limit erreicht o. Ä.: nicht als "kein Cover" merken, später nochmal
            if data.get("data"):
                break
        words_t = [w for w in normalize(song).split() if len(w) >= 2]
        words_a = [w for w in normalize(artist).split() if len(w) >= 3]
        for o in data.get("data", []):
            t, a = normalize(o.get("title_short") or o.get("title") or ""), normalize((o.get("artist") or {}).get("name", ""))
            if words_t and all(w in key for w in normalize(t).split() if len(w) >= 2) and (not words_a or any(w in a for w in words_a)):
                art = (o.get("album") or {}).get("cover_big") or ""
                if art:
                    res = {"art": art, "title": o.get("title_short") or o.get("title"), "artist": (o.get("artist") or {}).get("name", ""),
                           "dur": int(o.get("duration") or 0)}
                    break
    except Exception:
        return None  # später nochmal versuchen
    if len(covers) > 150_000:   # RAM: älteste Hälfte vergessen statt alles (14.12.: radar stieß an die Speichergrenze)
        for k in list(covers)[:75_000]:
            covers.pop(k, None)
    covers[key] = res
    return res


async def h_cover(req):
    t = (req.query.get("q") or "").strip()[:200]
    if not is_song(t):
        return web.json_response({})
    res = await find_cover(t)
    return web.json_response(res or {})


# ---------------- Prüfen auf Zuruf: läuft das wirklich gerade? ----------------
async def h_verify(req):
    ids = [i for i in (req.query.get("ids") or "").split(",") if i][:8]
    m = ids_map()
    sts = [m[i] for i in ids if i in m]

    async def one(st):
        n0 = now.get(st["id"])
        if n0 and time.time() - n0["time"] < 6:
            return  # gerade erst geprüft (Antwort gilt bis 15 s)
        try:
            await asyncio.wait_for(check(SHARED["session"], st), timeout=7)
        except Exception:
            pass
    await asyncio.gather(*(one(st) for st in sts))
    t = time.time()
    out = {}
    for st in sts:
        n = now.get(st["id"])
        if n and t - n["time"] < 15:
            out[st["id"]] = {"title": n["title"], "since": int(n["since"]), "exact": bool(n.get("exact")), "acc": int(n.get("acc", 60)) if n.get("exact") else -1}
    return web.json_response(out)


# ---------------- Senderlisten: beliebt, Kinder, Genres ----------------
_lists_cache: dict = {}


async def h_list(req):
    typ = (req.query.get("t") or "popular").lower()[:40]
    hit = _lists_cache.get(typ)
    if hit and time.time() - hit[0] < 3600:
        return gz(web.json_response(hit[1]))
    # Liste ist nach Beliebtheit sortiert
    if typ == "popular":
        sel = [st for st in stations if st.get("cc") in ("DE", "AT", "CH")][:150]
    elif typ == "kids":
        rx = re.compile(r"kinder|kids|children|teddy|kiraka|toggo|kakadu|disney|schlaflied|kinderfunk")
        sel = [st for st in stations if rx.search(st.get("tags", "")) or rx.search(st["name"].lower())][:100]
    elif typ.startswith("tag:"):
        tag = typ[4:]
        # Ganzes Wort im Tag statt Teilwort: "rock" passt zu "rock" und "classic rock", nicht zu "rockabilly" oder "krautrock".
        # Größere Auswahl mit Tags: die App sortiert selbst aus, welche Sender wirklich zur Richtung passen.
        trx = re.compile(r"(^|,)[^,]*\b" + re.escape(tag) + r"\b[^,]*(,|$)")
        de = [st for st in stations if trx.search(st.get("tags", "")) and st.get("cc") in ("DE", "AT", "CH")][:60]
        other = [st for st in stations if trx.search(st.get("tags", "")) and st.get("cc") not in ("DE", "AT", "CH")][:60]
        sel = de + other
    else:
        sel = []
    out = [{"id": st["id"], "name": st["name"], "url": st["url"], "favicon": st["favicon"], "tags": st.get("tags", "")} for st in sel]
    _lists_cache[typ] = (time.time(), out)
    return gz(web.json_response(out))


# ---------------- Gemeinsam lernen: was Hitradar-Hörer mögen (anonym) ----------------
POPULAR_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "popular.json")
pop_days: dict = {}   # Tag -> {"songs": {norm: n}, "mixes": {key: n}}
pop_titles: dict = {}  # norm -> Titel
_pop_cache = {"t": 0, "body": None}
EVENT_WEIGHT = {"heard": 1, "fav": 3, "playlist": 3, "mix": 1}


def load_popular():
    try:
        with open(POPULAR_FILE, encoding="utf-8") as f:
            d = json.load(f)
        pop_days.update({int(k): v for k, v in d.get("days", {}).items()})
        pop_titles.update(d.get("titles", {}))
    except Exception:
        pass


def save_popular():
    try:
        with open(POPULAR_FILE + ".tmp", "w", encoding="utf-8") as f:
            json.dump({"days": pop_days, "titles": pop_titles}, f)
        os.replace(POPULAR_FILE + ".tmp", POPULAR_FILE)
    except Exception:
        pass


async def h_event(req):
    """Anonyme Meldung aus der App: Lied gehört/gemerkt oder Mix gestartet. Keine Nutzerdaten."""
    typ = req.query.get("type", "")
    val = (req.query.get("v") or "").strip()[:150]
    if typ not in EVENT_WEIGHT or not val:
        return web.json_response({"ok": False})
    day = int(time.time() // 86400)
    d = pop_days.setdefault(day, {"songs": {}, "mixes": {}})
    if typ == "mix":
        if not re.fullmatch(r"[a-z0-9:_\- ]{1,60}", val.lower()) or val.startswith(("artist:", "similar:", "my:")):
            return web.json_response({"ok": False})
        d["mixes"][val] = d["mixes"].get(val, 0) + 1
    else:
        if not is_song(val) or TALK.search(val):
            return web.json_response({"ok": False})
        k = normalize(val)
        d["songs"][k] = d["songs"].get(k, 0) + EVENT_WEIGHT[typ]
        pop_titles[k] = val
    for old in [k for k in pop_days if k < day - 7]:
        pop_days.pop(old, None)
    return web.json_response({"ok": True})


async def h_popular(req):
    if not _pop_cache["body"] or time.time() - _pop_cache["t"] > 300:
        songs: dict = {}
        mixes: dict = {}
        today = int(time.time() // 86400)
        for day, d in pop_days.items():
            w = 1.0 if day == today else 0.7 ** (today - day)  # neuere Tage zählen mehr
            for k, n in d["songs"].items():
                songs[k] = songs.get(k, 0) + n * w
            for k, n in d["mixes"].items():
                mixes[k] = mixes.get(k, 0) + n * w
        out = {
            "songs": [{"title": pop_titles.get(k, k), "score": round(v, 1)}
                      for k, v in sorted(songs.items(), key=lambda kv: -kv[1])[:120]
                      if v >= 2 and real_song(k, pop_titles.get(k, k))][:60],
            "mixes": [{"key": k, "score": round(v, 1)} for k, v in sorted(mixes.items(), key=lambda kv: -kv[1])[:20]],
        }
        _pop_cache.update(t=time.time(), body=gzip.compress(json.dumps(out, ensure_ascii=False).encode(), 6))
    if "gzip" in req.headers.get("Accept-Encoding", ""):
        return web.Response(body=_pop_cache["body"], content_type="application/json", headers={"Content-Encoding": "gzip"})
    return web.Response(body=gzip.decompress(_pop_cache["body"]), content_type="application/json")


# ---------------- Sender nach Namen suchen (alle ~50.000) ----------------
_station_names = {"n": -1, "list": []}


_stations_cache: dict = {}   # Wörter -> (Zeit, Antwort)


async def h_stations(req):
    words = [w for w in normalize(req.query.get("q", "")).split() if w]
    if not words:
        return web.json_response([])
    ck = tuple(words) + (req.query.get("r", "all"),)
    hit = _stations_cache.get(ck)
    if hit and time.time() - hit[0] < 30:
        return gz(web.json_response(hit[1]))
    if _station_names["n"] != len(stations):
        _station_names.update(n=len(stations), list=[(normalize(st["name"]), st) for st in stations])
    out = []
    # Liste ist nach Beliebtheit sortiert: die ersten Treffer sind die bekanntesten Sender
    for name, st in _station_names["list"]:
        if all(w in name for w in words):
            n = now.get(st["id"])
            out.append({"id": st["id"], "name": st["name"], "url": st["url"], "favicon": st["favicon"],
                        "title": n["title"] if n and time.time() - n["time"] < FRESH_SECONDS else ""})
            if len(out) >= 30:
                break
    # Wenige Treffer: zusätzlich bei radio-browser nach dem Namen suchen (alle ~50.000 Sender, nur zum Suchen,
    # keine Titelabfrage). Ergebnis 30 Min. gemerkt, höchstens 1 Anfrage/s, Sperrliste gilt.
    if len(out) < 8 and len("".join(words)) >= 3 and "session" in SHARED:
        extra = await rb_name_search(" ".join(words))
        have = {o["id"] for o in out}
        reg = req.query.get("r", "all")
        for o in extra:
            if o["id"] not in have and len(out) < 30 and region_allows(reg, o.get("cc", "")):
                out.append(o)
    if len(_stations_cache) > 2000:
        _stations_cache.clear()
    _stations_cache[ck] = (time.time(), out)
    return gz(web.json_response(out))


_DACH = {"DE", "AT", "CH", "LI", "LU"}
_ENG = {"GB", "US", "IE", "CA", "AU", "NZ"}
_EUR = _DACH | {"GB", "IE", "NL", "BE", "FR", "IT", "ES", "PT", "DK", "SE", "NO", "FI", "PL", "CZ", "SK", "HU", "SI", "HR", "RO",
                "BG", "GR", "EE", "LV", "LT", "IS", "MT", "CY", "RS", "BA", "ME", "MK", "AL"}


def region_allows(reg: str, cc: str) -> bool:
    """Wie Region.kt in der App: dach / dach_en / eu / all."""
    cc = (cc or "").upper()
    if reg == "all":
        return True
    if reg == "eu":
        return cc in _EUR
    if reg == "dach_en":
        return cc in _DACH or cc in _ENG
    return cc in _DACH


_rb_cache: dict = {}
rb_known: dict = {}      # Sender aus der Zusatzsuche (id -> Daten), nur diese darf ein Hörer melden
rb_extra: set = set()    # davon schon in die Liste übernommen
_rb_last = {"t": 0.0}


def _blocked(st: dict) -> bool:
    try:
        block = [l.strip().lower() for l in open(os.path.join(os.path.dirname(__file__), "blocklist.txt"), encoding="utf-8")
                 if l.strip() and not l.startswith("#")]
    except Exception:
        return False
    return st["id"].lower() in block or any("." in b and b in st["url"].lower() for b in block)


async def rb_name_search(q: str) -> list:
    t = time.time()
    hit = _rb_cache.get(q)
    if hit and t - hit[0] < 1800:
        return hit[1]
    if t - _rb_last["t"] < 1.0 or len(_rb_cache) > 1000 and not _rb_cache.clear():
        return []
    _rb_last["t"] = t
    out = []
    for host in RB_SERVERS[:2]:
        try:
            async with SHARED["session"].get(f"https://{host}/json/stations/search", ssl=True,
                                             params={"name": q, "limit": "30", "order": "clickcount", "reverse": "true", "hidebroken": "true"},
                                             timeout=aiohttp.ClientTimeout(total=6)) as r:
                data = await r.json(content_type=None)
            for o in data:
                u = (o.get("url_resolved") or o.get("url") or "").strip()
                sid = o.get("stationuuid")
                if not sid or not u or o.get("hls") == 1:
                    continue
                st = {"id": sid, "name": re.sub(r"\s+", " ", re.sub(r"[_#*|~=]+", " ", o.get("name") or "")).strip() or "Radio",
                      "url": u, "favicon": (o.get("favicon") or "").strip()}
                if not _blocked(st):
                    st["cc"] = (o.get("countrycode") or "").upper()
                    out.append({**st, "title": "", "tags": (o.get("tags") or "").lower()[:200]})
                    if len(rb_known) > 20000:
                        rb_known.clear()
                    rb_known[sid] = out[-1]
            break
        except Exception:
            continue
    _rb_cache[q] = (t, out)
    return out


# ---------------- Werbung am Senderanfang: von allen Apps gemeldet, für alle gemerkt ----------------
ADS_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ads.json")
talk_until: dict = {}   # Sender-ID -> bis wann Hörer dort Sprache/Werbung melden (Zeit)
crowd_start: dict = {}  # Sender-ID -> norm des Liedes, dessen Anfang schon von einem Hörer gemeldet wurde
ads: dict = {}   # Sender-ID -> [Durchschnitt ms, Anzahl Meldungen]
_ads_cache = {"t": 0, "body": None}


def load_ads():
    try:
        with open(ADS_FILE, encoding="utf-8") as f:
            ads.update(json.load(f))
    except Exception:
        pass


def save_ads():
    try:
        with open(ADS_FILE + ".tmp", "w", encoding="utf-8") as f:
            json.dump(ads, f)
        os.replace(ADS_FILE + ".tmp", ADS_FILE)
    except Exception:
        pass


async def h_ad(req):
    """Eine App meldet: bei Sender s kam ms Millisekunden Werbung (0 = keine)."""
    sid = (req.query.get("s") or "")[:64]
    try:
        ms = int(req.query.get("ms", "-1"))
    except ValueError:
        ms = -1
    if not sid or ms < 0 or ms > 180_000 or sid not in ids_map():
        return web.json_response({"ok": False})
    avg, n = ads.get(sid, [0, 0])
    n = min(n + 1, 20)  # neuere Meldungen zählen stärker
    avg = avg + (ms - avg) / n
    ads[sid] = [int(avg), n]
    return web.json_response({"ok": True})


crowd_seen: dict = {}      # Sender -> wann ein Hörer zuletzt den Liedstart gemeldet hat


async def h_start(req):
    """Eine App hat den Liedwechsel selbst gehört: s = Sender, q = Titel, at = Anfang (Server-Zeit, s), a = Genauigkeit (± s).
    Wird nur übernommen, wenn es zum aktuellen Titel des Senders passt und glaubwürdig ist. Keine Nutzerdaten."""
    sid = (req.query.get("s") or "")[:64]
    q = (req.query.get("q") or "")[:200]
    try:
        at = float(req.query.get("at", "0"))
        acc = int(req.query.get("a", "8"))
    except ValueError:
        return web.json_response({"ok": False})
    t = time.time()
    # Sender nur aus der Zusatzsuche (nicht in der Serverliste): Hörer meldet den Titel -> Sender kommt vorübergehend
    # in die Liste, ohne dass der Server ihn je selbst abfragt (die Abdeckung wächst durch die Hörer)
    if sid in rb_known and sid not in ids_map() and 3 <= len(q) <= 200 and len(rb_extra) < 3000:
        st = rb_known[sid]
        rb_extra.add(sid)
        stations.append({k: st.get(k, "") for k in ("id", "name", "url", "favicon", "cc", "tags")})
        put(stations[-1], q)
        return web.json_response({"ok": True})
    n = now.get(sid)
    if not n or sid not in ids_map() or not q or t - n["time"] > 60:
        return web.json_response({"ok": False})
    norm = normalize(q)
    acc = max(2, min(acc, 15))
    # gleiches Lied wie beim Server, Anfang nicht in der Zukunft und höchstens 9 Minuten her, Genauigkeit besser als bisher
    if norm != n["norm"] or at > t + 2 or t - at > 540 or (n.get("exact") and n.get("acc", 60) <= acc):
        return web.json_response({"ok": False})
    # Schon einmal gemeldet: nur übernehmen, wenn es nahe beieinander liegt (gegen Unsinn-Meldungen)
    if crowd_start.get(sid) == norm and abs(at - n["since"]) > 20:
        return web.json_response({"ok": False})
    n["since"], n["exact"], n["acc"] = min(at, t), True, acc
    crowd_start[sid] = norm
    crowd_seen[sid] = t      # ein Hörer beobachtet den Sender: der Server muss ihn kurz nicht selbst abfragen
    if len(crowd_start) > 5000:
        crowd_start.clear()
    return web.json_response({"ok": True})


async def h_seen(req):
    """Eine App hat beim Vorhören diesen Titel auf dem Sender gesehen. Nur übernommen, wenn er zu unserem aktuellen Titel passt:
    Der Server fragt den Sender dann bis zum Liedende nicht selbst ab. Verändert keine Daten. Keine Nutzerdaten."""
    sid = (req.query.get("s") or "")[:64]
    q = (req.query.get("q") or "")[:200]
    t = time.time()
    n = now.get(sid)
    if not n or sid not in ids_map() or not q or t - n["time"] > 240 or normalize(q) != n["norm"] or t - crowd_seen.get(sid, 0) < 20:
        return web.json_response({"ok": False})
    crowd_seen[sid] = t
    return web.json_response({"ok": True})


async def h_talk(req):
    """Eine App hört auf Sender s gerade Sprache/Werbung (ms = wie lange schon). Andere Apps meiden den Sender kurz."""
    sid = (req.query.get("s") or "")[:64]
    try:
        ms = int(req.query.get("ms", "0"))
    except ValueError:
        ms = 0
    if not sid or ms < 15_000 or ms > 600_000 or sid not in ids_map():
        return web.json_response({"ok": False})
    t = time.time()
    if len(talk_until) > 5000:
        talk_until.clear()
    talk_until[sid] = max(talk_until.get(sid, 0), t + 90)   # höchstens 90 s, danach melden Hörer erneut
    return web.json_response({"ok": True})


async def h_ads(req):
    """Alle Sender mit bekannter Vorab-Werbung (für die Apps)."""
    if not _ads_cache["body"] or time.time() - _ads_cache["t"] > 300:
        out = {sid: v[0] for sid, v in ads.items() if v[0] >= 5000}
        _ads_cache.update(t=time.time(), body=gzip.compress(json.dumps(out).encode(), 6))
    if "gzip" in req.headers.get("Accept-Encoding", ""):
        return web.Response(body=_ads_cache["body"], content_type="application/json", headers={"Content-Encoding": "gzip"})
    return web.Response(body=gzip.decompress(_ads_cache["body"]), content_type="application/json")


# ---------------- Wünsch dir was: kleine KI auf dem Server ----------------
GENRES = {
    "xmas": "Weihnachtslieder", "charts": "aktuelle Hits/Charts", "pop": "Pop und Deutsch-Pop", "rap": "Rap und Hip-Hop",
    "dance": "Dance, Electronic, House, Techno", "rock": "Rock und Alternative", "schlager": "Schlager",
    "party": "Party, Après-Ski, Ballermann, Fasching", "80s": "80er", "90s": "90er", "2000s": "2000er",
    "summer": "Sommerhits, gute Laune", "deutschrap": "Deutschrap", "rockclassics": "Rock-Klassiker, Metal",
    "oldies": "Oldies, 60er, 70er", "latin": "Latin, Reggaeton", "country": "Country", "jazz": "Jazz, Soul, Blues",
    "classic": "Klassik, Orchester", "chill": "ruhig, entspannt, Einschlafen, Lounge, Romantik", "kids": "Kinderlieder",
}
LLM_URL = "http://127.0.0.1:8090/completion"
LLM_AN = False   # KI aus (Betreiber 21.12.): nur Stichwort-Regeln. llm.service bleibt auf dem Server, gehört nicht nur Hitradar
_wish_cache: dict = {}
_llm_lock = asyncio.Semaphore(1)
WISH_RULES = [
    ("xmas", r"weihnacht|christmas|xmas|advent"), ("kids", r"kinder|kids"), ("chill", r"ruhig|entspann|chill|schlaf|lounge|romant|kuschel"),
    ("party", r"party|feier|ballermann|apres|après|fasching|karneval"), ("80s", r"80er|achtziger"), ("90s", r"90er|neunziger"),
    ("2000s", r"2000er|nuller"), ("oldies", r"oldie|60er|70er|siebziger|sechziger"), ("deutschrap", r"deutschrap|deutscher rap"),
    ("rap", r"rap|hip ?hop"), ("rock", r"rock|metal|gitarre"), ("schlager", r"schlager"), ("dance", r"dance|techno|house|elektro|edm|tanz"),
    ("summer", r"sommer|gute laune|fröhlich|sonne"), ("jazz", r"jazz|soul|blues"), ("classic", r"klassik|orchester|mozart|beethoven"),
    ("latin", r"latin|reggaeton|salsa"), ("country", r"country"), ("charts", r"hits|charts|aktuell|neu"),
]


def wish_rules(q: str):
    ql = q.lower()
    for key, rx in WISH_RULES:
        if re.search(rx, ql):
            return {"genre": key, "artist": None, "ai": False}
    return None


async def ask_llm(session, q: str):
    genres = "\n".join(f"- {k}: {v}" for k, v in GENRES.items())
    # Fester Anfang (wird von der KI zwischengespeichert), der Wunsch kommt erst am Ende -> schnelle Antworten
    prompt = (
        "<|im_start|>system\nDu wählst Musik für eine Radio-App. Antworte nur mit JSON.\n"
        f"Mögliche genre-Werte:\n{genres}\n"
        "Wenn ein bestimmter Künstler oder eine Band genannt wird, schreibe den Namen in artist, sonst einen leeren Text.<|im_end|>\n"
        f"<|im_start|>user\nMusikwunsch: \"{q}\"<|im_end|>\n"
        "<|im_start|>assistant\n"
    )
    schema = {"type": "object", "properties": {
        "genre": {"type": "string", "enum": list(GENRES)},
        "artist": {"type": "string", "maxLength": 40}}, "required": ["genre", "artist"]}
    if SPAR["low"]:
        raise RuntimeError("Spiel braucht die Leistung")   # Stichwort-Regeln antworten stattdessen
    async with _llm_lock:
        async with session.post(LLM_URL, json={"prompt": prompt, "n_predict": 32, "temperature": 0.1,
                                               "json_schema": schema, "cache_prompt": True},
                                timeout=aiohttp.ClientTimeout(total=90)) as r:   # erster Wunsch startet die KI erst (läuft im Hintergrund)
            data = await r.json()
    out = json.loads(data.get("content", "{}"))
    return {"genre": out.get("genre") if out.get("genre") in GENRES else None,
            "artist": (out.get("artist") or "").strip() or None, "ai": True}


def _wish_clean(q, res):
    # Künstler nur übernehmen, wenn er wirklich im Wunsch vorkommt (die KI erfindet sonst gern einen)
    if res and res.get("artist"):
        a = res["artist"].lower()
        if a not in q.lower() or len(a) > 0.8 * len(q):
            res["artist"] = None
    return res if res and (res.get("genre") or res.get("artist")) else None


async def _wish_ai(q, key):
    """KI-Antwort holen und merken. Läuft weiter, auch wenn die App nicht so lange wartet
    (die KI startet erst bei Bedarf; so ist sie danach warm und die Antwort beim nächsten Mal da)."""
    try:
        async with aiohttp.ClientSession() as session:
            res = _wish_clean(q, await ask_llm(session, q))
    except Exception:
        res = None
    if res:
        if len(_wish_cache) > 2000:
            _wish_cache.clear()
        _wish_cache[key] = res
    return res


_wish_tasks: dict = {}


async def h_wish(req):
    q = (req.query.get("q") or "").strip()[:200]
    if not q:
        return web.json_response({})
    key = q.lower()
    hit = _wish_cache.get(key)
    if hit:
        return web.json_response(hit)
    # Eindeutige Stichwörter ("ruhig", "Party", "90er" …) sofort beantworten, die KI nur für den Rest
    res = wish_rules(q)
    if LLM_AN and res is None and not SPAR["low"] and (key in _wish_tasks or len(_wish_tasks) < 3):
        task = _wish_tasks.get(key)
        if task is None or task.done():
            task = _wish_tasks[key] = asyncio.create_task(_wish_ai(q, key))
            task.add_done_callback(lambda _t, k=key: _wish_tasks.pop(k, None))
        try:
            res = await asyncio.wait_for(asyncio.shield(task), 12)
        except Exception:
            res = None
    if res and res.get("ai"):
        return web.json_response(res)
    # Ohne KI-Antwort: Stichwort-Regeln, wird nicht gemerkt (die KI-Antwort kommt beim nächsten Mal)
    return web.json_response(wish_rules(q) or {"genre": None, "artist": None, "ai": False})


# ---------------- Radio-Charts: meistgespielt in den letzten 24 Stunden ----------------
TALK = re.compile(r"(?i)nachrichten|news|verkehr|wetter|werbung|podcast|interview|sendung|moderation|gewinnspiel|jingle|station id|\bon air\b")
CHARTS_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "charts.json")
chart_hours: dict = {}     # Stunde -> {norm: Anzahl Sender}
chart_seen: dict = {}      # Stunde -> set((norm, sender)) – jeder Sender zählt pro Stunde nur einmal
chart_titles: dict = {}    # norm -> schönster Titel
_charts_cache = {"t": 0, "body": None}
chart_cc: dict = {}        # Land -> Stunde -> {norm: Anzahl Sender} (nur im Speicher)
_charts_cc_cache: dict = {}


def count_play(norm, title, sid, t):
    hour = int(t // 3600)
    seen = chart_seen.setdefault(hour, set())
    if (norm, sid) in seen:
        return
    seen.add((norm, sid))
    c = chart_hours.setdefault(hour, {})
    c[norm] = c.get(norm, 0) + 1
    chart_titles[norm] = title
    # Zusätzlich je Land (Hörer wollen Lieder, die in ihrem Land laufen); DE/AT/CH gelten zusammen als "DE"
    cc = (ids_map().get(sid) or {}).get("cc") or ""
    cc = "DE" if cc in ("DE", "AT", "CH") else cc
    if cc:
        chart_cc.setdefault(cc, {}).setdefault(hour, {})
        cch = chart_cc[cc][hour]
        cch[norm] = cch.get(norm, 0) + 1
        for h in [h for h in chart_cc[cc] if h < hour - 24]:
            chart_cc[cc].pop(h, None)
    for h in [h for h in chart_hours if h < hour - 24]:
        chart_hours.pop(h, None)
        chart_seen.pop(h, None)


def save_charts():
    try:
        hours = {str(h): dict(sorted(c.items(), key=lambda kv: -kv[1])[:3000]) for h, c in chart_hours.items()}
        keep = {k for c in hours.values() for k in c}
        with open(CHARTS_FILE + ".tmp", "w", encoding="utf-8") as f:
            json.dump({"hours": hours, "titles": {k: v for k, v in chart_titles.items() if k in keep},
                       "seen": {k: int(v) for k, v in list(song_seen.items())[:6000]}, "cap": CORE.get("cap", 0)}, f)
        os.replace(CHARTS_FILE + ".tmp", CHARTS_FILE)
    except Exception as e:
        print("Charts speichern:", e, flush=True)


def load_charts():
    try:
        with open(CHARTS_FILE, encoding="utf-8") as f:
            d = json.load(f)
        now_h = int(time.time() // 3600)
        for h, c in d.get("hours", {}).items():
            if int(h) >= now_h - 24:
                chart_hours[int(h)] = c
        chart_titles.update(d.get("titles", {}))
        # Kernliste über Neustarts merken (sonst Aufwärmen von ~1 Std.): nur was in den letzten 3 h Musik lief
        if d.get("cap"):
            CORE["cap"] = min(200.0, float(d["cap"]))     # gelernte Leistung behalten (sonst wächst sie ab 5 nur 10 % je 2 Min.)
        for k, v in d.get("seen", {}).items():
            if time.time() - v < 3 * 3600:
                song_seen[k] = v
        print(f"Charts geladen: {len(chart_hours)} Stunden", flush=True)
    except Exception:
        pass


async def h_charts_cc(req, cc: str):
    """Charts eines Landes (Sender dort); zu wenig Daten -> weltweite Liste."""
    hit = _charts_cc_cache.get(cc)
    if not hit or time.time() - hit[0] > 300:
        total: dict = {}
        now_h = int(time.time() // 3600)
        for h, c in chart_cc.get(cc, {}).items():
            if h >= now_h - 24:
                for k, n in c.items():
                    total[k] = total.get(k, 0) + n
        top = sorted(((k, n) for k, n in total.items() if is_song(chart_titles.get(k, k))), key=lambda kv: -kv[1])[:160]
        top = [(k, n) for k, n in top if real_song(k, chart_titles.get(k, k))][:100]
        out = [{"title": chart_titles.get(k, k), "plays": n} for k, n in top if n >= 2]
        body = gzip.compress(json.dumps(out, ensure_ascii=False).encode(), 6) if len(out) >= 20 else None
        if len(_charts_cc_cache) > 80:
            _charts_cc_cache.clear()
        _charts_cc_cache[cc] = hit = (time.time(), body)
    if hit[1] is None:
        return None
    if "gzip" in req.headers.get("Accept-Encoding", ""):
        return web.Response(body=hit[1], content_type="application/json", headers={"Content-Encoding": "gzip"})
    return web.Response(body=gzip.decompress(hit[1]), content_type="application/json")


async def h_charts(req):
    cc = (req.query.get("cc") or "").upper()[:2]
    if cc.isalpha():
        r = await h_charts_cc(req, cc)
        if r is not None:
            return r
    # Alle 5 Minuten neu berechnen, sonst fertige Antwort
    if not _charts_cache["body"] or time.time() - _charts_cache["t"] > 300:
        total: dict = {}
        now_h = int(time.time() // 3600)
        for h, c in chart_hours.items():
            if h >= now_h - 24:
                for k, n in c.items():
                    total[k] = total.get(k, 0) + n
        top = sorted(((k, n) for k, n in total.items() if is_song(chart_titles.get(k, k))), key=lambda kv: -kv[1])[:160]
        # Nur echte Lieder (keine Sender-Slogans/Sendungen); was noch nicht nachgeschlagen ist, kommt beim nächsten Mal
        top = [(k, n) for k, n in top if real_song(k, chart_titles.get(k, k))][:100]
        out = [{"title": chart_titles.get(k, k), "plays": n} for k, n in top if n >= 3]
        _charts_cache.update(t=time.time(), body=gzip.compress(json.dumps(out, ensure_ascii=False).encode(), 6))
    if "gzip" in req.headers.get("Accept-Encoding", ""):
        return web.Response(body=_charts_cache["body"], content_type="application/json", headers={"Content-Encoding": "gzip"})
    return web.Response(body=gzip.decompress(_charts_cache["body"]), content_type="application/json")


_rising_cache = {"t": 0, "body": None}


async def h_rising(req):
    """Aufsteiger: Lieder, die in den letzten 6 Stunden viel öfter laufen als davor (neu oder gerade angesagt)."""
    if not _rising_cache["body"] or time.time() - _rising_cache["t"] > 600:
        now_h = int(time.time() // 3600)
        recent: dict = {}
        before: dict = {}
        for h, c in chart_hours.items():
            target = recent if h > now_h - 6 else before if h > now_h - 30 else None
            if target is None:
                continue
            for k, n in c.items():
                target[k] = target.get(k, 0) + n
        scored = []
        for k, r in recent.items():
            if r < 6 or not is_song(chart_titles.get(k, k)) or not real_song(k, chart_titles.get(k, k)):
                continue
            b = before.get(k, 0) * 6 / 24
            if r > 1.6 * b + 2:
                scored.append((r - b, k))
        scored.sort(reverse=True)
        out = [{"title": chart_titles.get(k, k), "score": round(sc, 1)} for sc, k in scored[:60]]
        _rising_cache.update(t=time.time(), body=json.dumps(out, ensure_ascii=False))
    return web.Response(text=_rising_cache["body"], content_type="application/json")


# ---------------- Senderliste ----------------

STATIONS_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "stations_cache.json")


def station_cap() -> int:
    """MAX_STATIONS meistgehörte weltweit + bis zu 4.200 zusätzliche aus DE/AT/CH."""
    return MAX_STATIONS + 4200


def load_cached_stations() -> bool:
    """Beim Start sofort die zuletzt gespeicherte Senderliste nehmen (kein Warten auf radio-browser)."""
    global stations
    try:
        with open(STATIONS_FILE, encoding="utf-8") as f:
            data = json.load(f)
        if data:
            # Höchstens so viele Sender wie erlaubt (MAX_STATIONS setzt das Spiel): DE/AT/CH zuerst behalten
            if len(data) > station_cap():
                dach = [s for s in data if s.get("cc") in ("DE", "AT", "CH")]
                rest = [s for s in data if s.get("cc") not in ("DE", "AT", "CH")]
                data = (dach + rest)[:station_cap()]
            stations = data
            print(f"Senderliste aus Speicher: {len(stations)} Sender", flush=True)
            return True
    except Exception:
        pass
    return False


def _url_ok(u: str) -> bool:
    """Nur http(s) und keine Adressen im eigenen Rechner/Netz (Schutz vor manipulierten Senderlisten)."""
    import ipaddress
    try:
        p = urlparse(u)
        h = (p.hostname or "").lower()
        if p.scheme not in ("http", "https") or not h or h == "localhost" or h.endswith((".local", ".internal")):
            return False
        try:
            return ipaddress.ip_address(h).is_global
        except ValueError:
            return True
    except Exception:
        return False


async def load_stations(session: aiohttp.ClientSession):
    global stations
    # In Seiten zu je 10.000 holen – eine riesige Anfrage bricht gern ab
    queries = [f"limit=10000&offset={o}" for o in range(0, MAX_STATIONS, 10000)] + [
        "countrycode=DE&limit=3000",
        "countrycode=AT&limit=600",
        "countrycode=CH&limit=600",
    ]
    found: dict[str, dict] = {}
    for q in queries:
        for host in RB_SERVERS:
            try:
                url = f"https://{host}/json/stations/search?{q}&order=clickcount&reverse=true&hidebroken=true"
                async with session.get(url, timeout=aiohttp.ClientTimeout(total=180)) as r:
                    data = await r.json(content_type=None)
                for o in data:
                    sid = o.get("stationuuid")
                    u = (o.get("url_resolved") or o.get("url") or "").strip()
                    if not sid or not u or o.get("hls") == 1 or not _url_ok(u):
                        continue
                    found.setdefault(sid, {
                        "id": sid,
                        "name": re.sub(r"\s+", " ", re.sub(r"[_#*|~=]+", " ", o.get("name") or "")).strip() or "Radio",
                        "url": u,
                        "favicon": (o.get("favicon") or "").strip(),
                        "cc": (o.get("countrycode") or "").upper(),
                        "tags": (o.get("tags") or "").lower()[:200],
                    })
                break
            except Exception:
                continue
    # Sperrliste (z. B. auf Wunsch eines Senders)
    try:
        block = [l.strip().lower() for l in open(os.path.join(os.path.dirname(__file__), "blocklist.txt"), encoding="utf-8")
                 if l.strip() and not l.startswith("#")]
    except Exception:
        block = []
    if block:
        found = {k: v for k, v in found.items()
                 if k.lower() not in block and not any("." in b and b in v["url"].lower() for b in block)}
    # Nur übernehmen, wenn die neue Liste nicht viel kleiner ist (sonst hat radio-browser gehakt)
    if found and (not stations or len(found) >= 0.8 * min(len(stations), station_cap())):
        stations = list(found.values())
        try:
            with open(STATIONS_FILE + ".tmp", "w", encoding="utf-8") as f:
                json.dump(stations, f)
            os.replace(STATIONS_FILE + ".tmp", STATIONS_FILE)
        except Exception as e:
            print("Senderliste speichern:", e, flush=True)
        print(f"Senderliste: {len(stations)} Sender", flush=True)
        return True
    print(f"Senderliste unvollständig ({len(found)}), behalte {len(stations)} Sender", flush=True)
    return False


# ---------------- Titel abfragen ----------------

def server_key(u: str):
    try:
        p = urlparse(u)
        port = p.port or (443 if p.scheme == "https" else 80)
        return f"{p.scheme}://{p.hostname}:{port}"
    except Exception:
        return None


async def icecast_titles(session, key: str):
    try:
        async with session.get(f"{key}/status-json.xsl", timeout=aiohttp.ClientTimeout(total=4)) as r:
            if r.status != 200:
                return None
            raw = await r.content.read(300_000)
            data = json.loads(raw)
        src = data.get("icestats", {}).get("source")
        if src is None:
            return None
        if isinstance(src, dict):
            src = [src]
        out = {}
        for o in src:
            path = urlparse(o.get("listenurl") or "").path
            title = (o.get("title") or "").strip()
            artist = (o.get("artist") or "").strip()
            full = f"{artist} - {title}" if artist and artist.lower() not in title.lower() else title
            if full and full != "-":
                out[path] = full
        return out or None
    except Exception:
        return None


async def shoutcast_titles(session, key: str):
    """Shoutcast-2-Statusseite: ein Abruf für alle Streams des Servers, ohne Audio zu laden.
    Pfad -> Titel; gibt es nur einen Stream, gilt er für jede Adresse dieses Servers ("*")."""
    try:
        async with session.get(f"{key}/statistics?json=1", timeout=aiohttp.ClientTimeout(total=4)) as r:
            if r.status != 200:
                return None
            data = json.loads(await r.content.read(500_000))
        streams = data.get("streams") if isinstance(data, dict) else None
        if not isinstance(streams, list) or not streams:
            return None
        out = {}
        for o in streams:
            if not isinstance(o, dict):
                continue
            title = (o.get("songtitle") or "").strip()
            if not title or title == "-":
                continue
            path = (o.get("streampath") or "").strip()
            if path:
                out[path if path.startswith("/") else "/" + path] = title
        if len(streams) == 1 and isinstance(streams[0], dict) and (streams[0].get("songtitle") or "").strip():
            out["*"] = streams[0]["songtitle"].strip()
        return out or None
    except Exception:
        return None


class KleinConnector(aiohttp.TCPConnector):
    """Kleiner Empfangspuffer je Verbindung: Sender schicken nach der Anfrage sofort einen großen Vorrat (Burst),
    der sonst im Kernel landet, obwohl wir nach ~20 KB schließen (Test: halbiert den Empfang)."""
    async def _wrap_create_connection(self, *a, **k):
        tr, pr = await super()._wrap_create_connection(*a, **k)
        try:
            so = tr.get_extra_info("socket")
            if so:
                so.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 8192)
                so.setsockopt(socket.IPPROTO_TCP, socket.TCP_WINDOW_CLAMP, 8192)
        except Exception:
            pass
        return tr, pr


# Empfangs-Grenze für Sender-Abfragen (23.12.: ohne Grenze ~47 Mbit/s, andere Dienste auf dem Server kamen kaum noch durch)
BW = {"t": time.time(), "frei": 0.0}
RX = {"bytes": 0, "t": time.time()}
BW_MAX = float(os.environ.get("BW_MAX", "3000000"))     # Bytes/s


async def bw_wait():
    while True:
        t = time.time()
        BW["frei"] = min(BW_MAX * 2, BW["frei"] + (t - BW["t"]) * BW_MAX)
        BW["t"] = t
        if BW["frei"] > 0:
            return
        await asyncio.sleep(0.2)


async def _icy(session, u: str, redirects: bool = True):
    """(Titel, ok): ok = Sender hat unter genau dieser Adresse gültige Metadaten geliefert."""
    await bw_wait()
    res, ok = None, False
    try:
        async with session.get(u, headers={"Icy-MetaData": "1"},
                               timeout=aiohttp.ClientTimeout(total=5, sock_connect=3, sock_read=3), allow_redirects=redirects) as r:
            try:
                metaint = int(r.headers.get("icy-metaint", "0") or 0)
                if r.status == 200 and 0 < metaint <= 128_000:
                    ok = True
                    for _ in range(2 if metaint <= 8_000 else 1):   # Icecast/Shoutcast schicken den Titel schon im ersten Block
                        await r.content.readexactly(metaint)
                        n = (await r.content.readexactly(1))[0]
                        if n == 0:
                            continue
                        raw = await r.content.readexactly(n * 16)
                        try:
                            text = raw.decode("utf-8")
                        except UnicodeDecodeError:
                            text = raw.decode("latin-1")
                        m = re.search(r"StreamTitle='(.*?)';", text, re.S)
                        t = m.group(1).strip() if m else ""
                        res = t if t and t != "-" else None
                        break
            finally:
                # Sofort hart schließen (abort): sonst wartet besonders TLS bis zu 30 s auf das Ende der Gegenseite,
                # und der Sender schickt in der Zeit weiter den Datenstrom (23.12.: ~555 offene Verbindungen, 50 Mbit/s)
                try:
                    c = r.connection
                    if c is not None and c.transport is not None:
                        c.transport.abort()
                except Exception:
                    pass
    except Exception:
        return None, False
    return res, ok


http_ok: dict = {}      # Host -> (Zeit, geht der Stream auch ohne TLS?)


async def icy_title(session, u: str):
    """Wo der Sender auch ohne TLS Metadaten liefert, http nehmen: kein TLS-Aufbau spart CPU und Daten."""
    if u.startswith("https://"):
        host = urlparse(u).netloc
        if ":" not in host:
            known = http_ok.get(host)
            if known is None or (not known[1] and time.time() - known[0] > 86400):
                t, ok = await _icy(session, "http://" + u[8:], redirects=False)
                http_ok[host] = (time.time(), ok)
                if len(http_ok) > 20000:
                    http_ok.clear()
                if ok:
                    return t
            elif known[1]:
                t, ok = await _icy(session, "http://" + u[8:], redirects=False)
                if ok:
                    return t
                http_ok[host] = (time.time(), False)
    return (await _icy(session, u))[0]


# Laufende Abfrage statt starrer Runden: Sender mit Liedtiteln werden alle ~75 s
# neu abgefragt, Sender ohne Titel immer seltener (bis 1x pro Stunde).
due: list = []                      # Heap: (nächster Zeitpunkt, Sender-ID)
fails: dict[str, int] = {}
status_cache: dict[str, tuple] = {}  # Server -> (Zeit, Titel je Pfad)
stats = {"checked": 0, "since": time.time()}


async def status_for(session, key):
    if not key or key in no_status:
        return None
    hit = status_cache.get(key)
    if hit and time.time() - hit[0] < 30:
        return hit[1]
    titles = await icecast_titles(session, key)
    if titles is None:
        # Kein Icecast: vielleicht Shoutcast 2 (spart das Anzapfen des Streams)
        titles = await shoutcast_titles(session, key)
    if titles is None:
        no_status.add(key)
    status_cache[key] = (time.time(), titles)
    return titles


icy_only: set = set()          # Sender, deren Statusseite einen veralteten/fremden Titel zeigt: immer den Datenstrom fragen
_status_ok: dict = {}          # Sender -> wann der Titel der Statusseite zuletzt am Datenstrom geprüft wurde


LAUT_RX = re.compile(r"(?i)^https?://(?:stream\.)?laut\.fm/([a-z0-9_-]+)")


def _laut_time(x: str) -> float:
    try:
        return datetime.datetime.strptime(x.strip(), "%Y-%m-%d %H:%M:%S %z").timestamp()
    except Exception:
        return 0.0


async def laut_current(session, name: str):
    """laut.fm: eine kleine JSON-Antwort mit sekundengenauem Anfang/Ende statt Datenstrom (weniger CPU, genauer)."""
    try:
        async with session.get(f"https://api.laut.fm/station/{name}/current_song", ssl=True,
                               timeout=aiohttp.ClientTimeout(total=4)) as r:
            if r.status != 200:
                return None
            o = json.loads(await r.content.read(50_000))
        start, end = _laut_time(o.get("started_at") or ""), _laut_time(o.get("ends_at") or "")
        artist = ((o.get("artist") or {}).get("name") or "").strip()
        title = (o.get("title") or "").strip()
        if start <= 0 or not title:
            return None
        return (f"{artist} - {title}" if artist else title), start, end
    except Exception:
        return None


async def check(session, st):
    key = server_key(st["url"])
    sid = st["id"]
    t = None
    m = LAUT_RX.match(st["url"])
    if m:
        lf = await laut_current(session, m.group(1).lower())
        if lf:
            title, start, end = lf
            stats["checked"] += 1
            put(st, title)
            n = now.get(sid)
            if n and abs(n["since"] - start) > 1:
                n["since"], n["exact"], n["acc"] = min(start, time.time()), True, 2   # laut.fm kennt den Anfang genau
            fails[sid] = 0
            if end > time.time():
                return max(5, min(end - time.time() + 1, 200))
            return 8
    if sid not in icy_only:
        titles = await status_for(session, key)
        if titles:
            path = urlparse(st["url"]).path or "/"
            t = titles.get(path) or titles.get(path.rstrip("/")) or titles.get("*")
        # Steht derselbe Titel schon über 9 Minuten auf der Statusseite, einmal am Datenstrom gegenprüfen
        # (manche Server zeigen dort einen alten Titel oder den eines anderen Streams)
        n = now.get(sid)
        if t and n and n["title"] == html.unescape(t).strip() and time.time() - n["since"] > 540 \
                and time.time() - _status_ok.get(sid, 0) > 600:
            echt = await icy_title(session, st["url"])
            if echt and normalize(echt) != normalize(t):
                icy_only.add(sid)
                t = echt
            else:
                _status_ok[sid] = time.time()
    if t is None:
        t = await icy_title(session, st["url"])
    stats["checked"] += 1
    if t:
        put(st, t)
        fails[sid] = 0
        # Liedlänge bekannt: genau dann nochmal schauen, wenn das Lied zu Ende sein müsste
        n = now.get(sid)
        if n and is_song(n["title"]):
            dur = (covers.get(n["norm"]) or {}).get("dur", 0)
            if dur:
                left = n["since"] + dur - time.time()
                if left > 0:
                    # Anfang sekundengenau bekannt: erst kurz vor dem Liedende wieder fragen (spart Abfragen, Anfang des nächsten
                    # Liedes bleibt genau). Höchstens 200 s, sonst gilt der Sender nach 6 Min. nicht mehr als live.
                    cap = 200 if n.get("exact") and n.get("acc", 99) <= 15 else 90
                    return max(8, min(left - 3, cap))
                if left > -150:
                    return 5       # müsste vorbei sein: kurz nacheinander prüfen, bis der Wechsel kommt (genauer Anfang)
        return 60 + (hash(sid) % 30)
    f = fails.get(sid, 0) + 1
    fails[sid] = f
    return min(3600, 120 * 2 ** min(f, 5))


# ---------------- Kernliste: lieber wenige Sender oft als alle selten ----------------
# Das Spiel gibt vor, wie viele Abfragen gleichzeitig laufen dürfen. Damit schafft der Server nur wenige
# Abfragen pro Sekunde. Werden alle ~10.000 Sender reihum gefragt, kommt jeder nur alle ~30 Minuten dran:
# kein Liedanfang ist bekannt und der Hit-Mix findet nichts. Darum: Sender, die gerade Musik mit Titel
# senden (DE/AT/CH zuerst, dann die beliebtesten), kommen alle ~80 s dran, der Rest nur selten.
# Gleiche Last (gleich viele gleichzeitige Abfragen), aber brauchbare Daten.
CORE = {"ids": set(), "rest": 0, "rate": 0.0, "at": 0.0}
song_seen: dict = {}     # Sender -> wann zuletzt ein Lied lief
_core_count = {"n": 0, "t": time.time(), "c": 0}


def update_core():
    t = time.time()
    el = t - _core_count["t"]
    if el < 120:
        return
    rate = (_core_count["n"] - _core_count["c"]) / el
    _core_count.update(t=t, c=_core_count["n"])
    rate = max(1.0, rate)
    CORE["rate"] = round(rate, 1)
    # Gemessen wird, wie viele Abfragen fällig waren, nicht wie viele gehen würden. Nur wenn sich Arbeit staut,
    # ist das die echte Leistung; sonst vorsichtig mehr zutrauen (sonst schrumpft die Kernliste immer weiter).
    # Echter Stau: viele Abfragen mehr als 10 s überfällig (ein einzelner langsamer Sender am Kopf zählt nicht,
    # sonst kippt die Leistung bei jedem Wackler nach unten und die Kernliste schrumpft immer weiter)
    stau = sum(1 for w, _ in due if w < t - 10) > max(30, len(CORE["ids"]) // 10)
    alt_cap = CORE.get("cap", 0)
    if stau:
        # Nicht schlagartig auf die gemessene Rate fallen (nach Neustart staut sich immer alles): höchstens 10 % je Runde
        cap = max(rate, alt_cap * 0.9)
    elif rate >= 0.8 * alt_cap:
        cap = min(200.0, max(rate, alt_cap * 1.1, 5.0))     # ausgelastet ohne Stau: etwas mehr zutrauen
    else:
        cap = max(rate, alt_cap)                            # noch nicht ausgelastet: so lassen
    cap = max(cap, 1.0)
    CORE["cap"] = round(cap, 1)
    # 70 % der Abfragen für die Kernliste (alle ~80 s je Sender), 30 % für alle anderen
    size = int(min(3000, max(150, cap * 0.7 * 80)))     # Takt ~80 s: längerer Takt macht Liedanfänge ungenau (13.12.: anfang_bekannt fiel mit 100 s auf 5)
    pos = {st["id"]: i for i, st in enumerate(stations)}
    ccs = {st["id"]: st.get("cc") for st in stations}
    cand = []
    for sid, seen in list(song_seen.items()):
        if t - seen > 3 * 3600:
            song_seen.pop(sid, None)
            continue
        if sid not in pos or is_wort(sid):
            continue
        cand.append((0 if ccs.get(sid) in ("DE", "AT", "CH") else 1, pos[sid], sid))
    cand.sort()
    # Dubletten (gleicher Sendername in anderer Qualität/URL) nehmen nur einen Platz: DACH zuerst, dann der Rest
    gesehen, uniq, byid = set(), [], ids_map()
    for c in cand:
        nm = normalize((byid.get(c[2]) or {}).get("name", "")) or c[2]
        if nm in gesehen:
            continue
        gesehen.add(nm)
        uniq.append(c)
    cand = uniq
    alt = CORE["ids"]
    CORE["ids"] = {sid for _, _, sid in cand[:size]}
    rest = max(1, len(stations) - len(CORE["ids"]))
    CORE["rest"] = int(min(7200, max(600, rest / max(0.3, cap * 0.3))))
    CORE["at"] = t
    neu = CORE["ids"] - alt
    if not neu:
        return
    import heapq
    if not CORE.get("sortiert"):
        # Beim ersten Mal (sobald es Kandidaten gibt) die ganze Warteschlange neu ordnen:
        # Kernliste gleich dran, der Rest verteilt über die Wartezeit
        CORE["sortiert"] = True
        items, k = [], 0
        for _, sid in due:
            if sid in CORE["ids"]:
                items.append((t + k * 0.01, sid)); k += 1
            else:
                items.append((t + (hash(sid) % CORE["rest"]), sid))
    else:
        # Neu in der Kernliste: gleich wieder dran statt erst nach der langen Wartezeit für den Rest
        items, k = [], 0
        for when, sid in due:
            if sid in neu and when > t + 90:
                items.append((t + k * 0.01, sid)); k += 1
            else:
                items.append((when, sid))
    due[:] = items
    heapq.heapify(due)


def schedule_all():
    import heapq
    due.clear()
    t = time.time()
    for i, st in enumerate(stations):
        heapq.heappush(due, (t + i * 0.002, st["id"]))


async def worker(session, ids):
    """Ein einziger Verteiler statt hunderter wartender Abfrager: schläft bis zum nächsten fälligen Sender
    und startet höchstens CONCURRENCY Abfragen gleichzeitig (sparsam: ein Drittel, pause: keine)."""
    import heapq
    running = {"n": 0}
    laufend = set()          # Verweise halten, sonst räumt Python laufende Abfragen weg
    frei = asyncio.Event()
    frei.set()

    async def one(st, sid):
        # Hörer hat gerade den Liedstart gemeldet: Titel ist frisch, Abfrage sparen (Serverlast)
        # Bei bekannter Liedlänge bis kurz vor dem Liedende (höchstens 200 s), sonst 45 s
        pause = 45.0
        n = now.get(sid)
        if n and n.get("exact") and is_song(n["title"]):
            dur = (covers.get(n["norm"]) or {}).get("dur", 0)
            if dur:
                pause = max(45.0, min(n["since"] + dur - time.time() - 3, 200.0))
        if time.time() - crowd_seen.get(sid, 0) < pause and n and time.time() - n["time"] < 240:
            heapq.heappush(due, (crowd_seen[sid] + pause, sid))
            running["n"] -= 1
            frei.set()
            return
        try:
            nxt = await check(session, st)
        except Exception:
            nxt = 600
        _core_count["n"] += 1
        # Nicht in der Kernliste: nur selten nachsehen (findet neue Musik-Sender für die Kernliste)
        if CORE["ids"] and sid not in CORE["ids"]:
            nxt = max(nxt, CORE["rest"])
        if SPAR["low"] or NACHT["an"]:
            nxt *= 1.5
        heapq.heappush(due, (time.time() + nxt, sid))
        running["n"] -= 1
        frei.set()

    while True:
        if SPAR["pause"]:
            await asyncio.sleep(5)
            continue
        if not due:
            await asyncio.sleep(1)
            continue
        wait = due[0][0] - time.time()
        if wait > 0:
            await asyncio.sleep(min(wait, 2))
            continue
        # sparsam: halb so viele gleichzeitig (warten auf Sender kostet kaum CPU, die Grenzen des Spiels gelten ohnehin)
        grenze = max(1, CONCURRENCY // 2) if (SPAR["low"] or NACHT["an"]) else CONCURRENCY
        if running["n"] >= grenze:
            frei.clear()
            try:
                await asyncio.wait_for(frei.wait(), 5)
            except asyncio.TimeoutError:
                pass
            continue
        _, sid = heapq.heappop(due)
        st = ids.get(sid)
        if st is None:
            continue
        running["n"] += 1
        t = asyncio.create_task(one(st, sid))
        laufend.add(t)
        t.add_done_callback(laufend.discard)


async def scanner():
    conn = KleinConnector(limit=CONCURRENCY, limit_per_host=20, ttl_dns_cache=600, ssl=False)
    # read_bufsize klein: aiohttp liest sonst je Verbindung bis ~128 KB im Voraus (23.12.: ~140 KB je Abfrage statt ~20 KB)
    tr = aiohttp.TraceConfig()

    async def _rx(_s, _c, p):
        RX["bytes"] += len(p.chunk)
        BW["frei"] -= len(p.chunk)
    tr.on_response_chunk_received.append(_rx)
    async with aiohttp.ClientSession(connector=conn, headers={"User-Agent": UA}, read_bufsize=8192, trace_configs=[tr]) as session:
        SHARED["session"] = session
        load_charts()
        CORE.setdefault("cap", 15.0)      # sinnvoller Start statt 5 (Kernliste ~840 statt ~280 Sender)
        load_similar()
        load_ads()
        load_covers()
        load_popular()
        load_traffic()
        asyncio.create_task(cover_worker())
        ids: dict = {}
        # Sofort mit der gespeicherten Liste loslegen, die frische Liste kommt danach
        workers = [asyncio.create_task(worker(session, ids))]
        if load_cached_stations():
            ids.update({s["id"]: s for s in stations})
            schedule_all()
        # Erst die Vorgabe des Spiels abwarten (höchstens 10 s)
        for _ in range(20):
            if SPAR["quelle"] != "start":
                break
            await asyncio.sleep(0.5)
        # Senderliste neu laden ist schwere Arbeit: nur bei "frei" (ohne gespeicherte Liste geht es nicht anders)
        if not stations or darf_schwer():
            melden("schwer", 30 * 60)
            try:
                if await load_stations(session):
                    ids.clear(); ids.update({s["id"]: s for s in stations})
                    schedule_all()
            finally:
                melden("leicht")
        while True:
            await asyncio.sleep(60)
            el = time.time() - stats["since"]
            last_round.update(seconds=int(el), at=int(time.time()))
            print(f"{len(stations)} Sender, {stats['checked']} Abfragen, live: {len(fresh())}", flush=True)
            update_traffic()
            update_core()
            if int(el) // 60 % 10 == 0:
                save_charts()
                save_ads()
                save_covers()
                save_popular()
            if int(el) // 60 % 30 == 15:
                save_similar()
            # Einmal am Tag neu – und öfter, solange die Liste zu klein ist
            # Einmal am Tag neu – und öfter, solange die Liste deutlich zu klein ist. Nur wenn das Spiel "frei" sagt.
            klein = len(stations) < 0.8 * min(20000, station_cap())
            if (el > 24 * 3600 or klein and int(el) // 60 % 30 == 29) and darf_schwer():
                melden("schwer", 30 * 60)
                try:
                    if await load_stations(session):
                        ids.clear(); ids.update({s["id"]: s for s in stations})
                        schedule_all()
                finally:
                    melden("leicht")
                stats.update(checked=0, since=time.time())


# ---------------- Casten: Sender ohne https weiterleiten (mit Datenbremse) ----------------
TRAFFIC_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "traffic.json")
RELAY_STOP = 8 * 1000 ** 4      # ab 8 TB im Monat keine Weiterleitung mehr (Oracle: 10 TB frei)
RELAY_MAX = 400                 # gleichzeitige Weiterleitungen
traffic = {"month": "", "bytes": 0, "last": 0}
relays = {"n": 0}


def tx_bytes() -> int:
    """Gesendete Bytes des ganzen Servers (nur echte Netzwerkkarten, ohne lo/docker/veth) – zählt auch andere Dienste mit."""
    total = 0
    try:
        for dev in os.listdir("/sys/class/net"):
            # Echte Karten haben /device; Docker-Brücken und veth-Paare nicht (deren Bytes würden doppelt zählen)
            if dev == "lo" or not os.path.exists(f"/sys/class/net/{dev}/device"):
                continue
            with open(f"/sys/class/net/{dev}/statistics/tx_bytes") as f:
                total += int(f.read().strip())
    except Exception:
        pass
    return total


def load_traffic():
    try:
        with open(TRAFFIC_FILE, encoding="utf-8") as f:
            traffic.update(json.load(f))
    except Exception:
        pass
    traffic["last"] = tx_bytes()   # Zähler startet nach Neustart des Rechners bei 0


def update_traffic():
    month = time.strftime("%Y-%m")
    cur = tx_bytes()
    delta = cur - traffic["last"] if cur >= traffic["last"] else cur
    traffic["last"] = cur
    if traffic["month"] != month:
        traffic.update(month=month, bytes=0)
    traffic["bytes"] += max(0, delta)
    try:
        with open(TRAFFIC_FILE + ".tmp", "w", encoding="utf-8") as f:
            json.dump(traffic, f)
        os.replace(TRAFFIC_FILE + ".tmp", TRAFFIC_FILE)
    except Exception:
        pass


def relay_ok() -> bool:
    return traffic["bytes"] < RELAY_STOP and relays["n"] < RELAY_MAX


async def h_relay(req):
    """Reicht einen Senderstream unverändert durch (nur bekannte Sender, nichts wird gespeichert)."""
    st = ids_map().get(req.query.get("id") or "")
    if not st:
        return web.Response(status=404)
    if not relay_ok():
        return web.Response(status=503, text="Weiterleitung pausiert")
    relays["n"] += 1
    resp = None
    try:
        # Eigene Verbindungen, damit Weiterleitungen die Sendersuche nicht ausbremsen
        if "relay" not in SHARED:
            SHARED["relay"] = aiohttp.ClientSession(connector=aiohttp.TCPConnector(limit=RELAY_MAX + 20, ssl=False),
                                                    headers={"User-Agent": UA})
        async with SHARED["relay"].get(st["url"], headers={"Icy-MetaData": "0"},
                                         timeout=aiohttp.ClientTimeout(total=None, sock_connect=10, sock_read=30)) as r:
            if r.status >= 400:
                return web.Response(status=502)
            resp = web.StreamResponse(headers={
                "Content-Type": r.headers.get("Content-Type", "audio/mpeg").split(";")[0],
                "Cache-Control": "no-cache", "Access-Control-Allow-Origin": "*"})
            await resp.prepare(req)
            async for chunk in r.content.iter_chunked(16384):
                if traffic["bytes"] >= RELAY_STOP:
                    break
                await resp.write(chunk)
            return resp
    except asyncio.CancelledError:
        raise
    except Exception:   # z. B. Lautsprecher hat aufgelegt: still beenden
        return resp if resp is not None and resp.prepared else web.Response(status=502)
    finally:
        relays["n"] -= 1


# ---------------- Server-Mix: ein durchgehender Stream, der nach jedem Lied zum nächsten Hit springt ----------------
# Für Alexa (und alles, was nur eine Adresse abspielen kann): Lied-Ende kommt aus den Titeln im Stream,
# Moderation/Werbung dazwischen wird übersprungen. Nur MP3-Sender mit gleicher Abtastrate (sonst stockt es).
mix_bad: set = set()        # Sender, die sich nicht eignen (kein MP3, keine Titel, Fehler)
_MP3_RATES = {0: 44100, 1: 48000, 2: 32000}


def mp3_rate(b: bytes):
    for i in range(min(len(b) - 4, 8000)):
        if b[i] == 0xFF and (b[i + 1] & 0xE0) == 0xE0:
            ver = (b[i + 1] >> 3) & 3
            if ver == 3 and ((b[i + 1] >> 1) & 3) == 1:     # MPEG-1 Layer III
                r = (b[i + 2] >> 2) & 3
                if r in _MP3_RATES and (b[i + 2] >> 4) not in (0, 15):
                    return _MP3_RATES[r]
    return None


def mix_fits(st, norm, title, genre):
    rx = re.compile(TAG_WORDS[genre]) if genre in TAG_WORDS else None
    if rx is not None:
        return bool(rx.search(st.get("tags", "")) or rx.search(title.lower()))
    return plays24(norm) >= 8


def mix_pick(genre, played, exclude):
    m = ids_map()
    t = time.time()
    rx = re.compile(TAG_WORDS[genre]) if genre in TAG_WORDS else None
    best, score = None, None
    for sid, n in fresh():
        st = m.get(sid)
        if not st or sid in exclude or sid in mix_bad or n["norm"] in played or not is_song(n["title"]) or TALK.search(n["title"]):
            continue
        if rx is not None and not (rx.search(st.get("tags", "")) or rx.search(n["title"].lower())):
            continue
        age = t - n["since"]
        if age > 150 or ending_soon(n, t):      # nur frisch angefangene Lieder
            continue
        sc = age + (240 if sid in ads else 0) - (0 if rx is not None else min(plays24(n["norm"]), 60) * 20)
        if score is None or sc < score:
            best, score = (st, n), sc
    return best


async def mix_song(resp, st, n, genre, played, state):
    """Spielt das Lied auf diesem Sender (und passende Folgelieder). False = Sender ungeeignet."""
    sess = SHARED.get("relay")
    if sess is None:
        sess = SHARED["relay"] = aiohttp.ClientSession(connector=aiohttp.TCPConnector(limit=RELAY_MAX + 20, ssl=False),
                                                       headers={"User-Agent": UA})
    async with sess.get(st["url"], headers={"Icy-MetaData": "1"},
                        timeout=aiohttp.ClientTimeout(total=None, sock_connect=8, sock_read=20)) as r:
        ctype = r.headers.get("Content-Type", "")
        metaint = int(r.headers.get("icy-metaint", "0") or 0)
        if r.status >= 400 or "mpeg" not in ctype or metaint <= 0:
            mix_bad.add(st["id"])
            return False
        expected = n["norm"]
        started = time.time()
        confirmed = False
        song_start = n["since"]
        dur = (covers.get(expected) or {}).get("dur", 0) if n.get("exact") else 0   # Anfang unbekannt: nicht nach Länge abbrechen
        first = True
        while True:
            audio = await r.content.readexactly(metaint)
            if first:
                rate = mp3_rate(audio)
                if state.get("rate") is None and rate:
                    state["rate"] = rate
                elif rate and state.get("rate") != rate:
                    mix_bad.add(st["id"])
                    return False
                first = False
            # Bis der erwartete Titel kommt (Vorab-Werbung, Sendername): nicht durchreichen, höchstens 25 s
            if confirmed or time.time() - started > 25:
                await resp.write(audio)
                count_relay(len(audio))
            ln = (await r.content.readexactly(1))[0] * 16
            if ln:
                meta = (await r.content.readexactly(ln)).decode("utf-8", "ignore")
                mt = re.search(r"StreamTitle='(.*?)';", meta)
                title = (mt.group(1) if mt else "").strip()
                norm = normalize(title)
                if norm == expected:
                    confirmed = True
                elif is_song(title) and not TALK.search(title):
                    if not confirmed and time.time() - started < 25:
                        expected, confirmed = norm, True     # Server war etwas veraltet: das ist das Lied
                    elif norm not in played and mix_fits(st, norm, title, genre):
                        expected, song_start = norm, time.time()   # passendes Folgelied: bleiben
                        dur = (covers.get(norm) or {}).get("dur", 0)
                        played.add(norm)
                    else:
                        return True
                elif confirmed:
                    return True      # Moderation, Jingle, Werbung: weiter zum nächsten Hit
            if confirmed and dur and time.time() - song_start > dur + 4:
                return True          # Lied laut Länge vorbei, Sender redet weiter
            if traffic["bytes"] >= RELAY_STOP:
                return True


def count_relay(n):
    pass   # Datenmenge zählt die Netzwerkkarte (siehe update_traffic)


async def h_mix(req):
    genre = (req.query.get("g") or "")[:20]
    first = req.query.get("first") or ""
    if not relay_ok():
        return web.Response(status=503, text="Pause")
    resp = web.StreamResponse(headers={"Content-Type": "audio/mpeg", "Cache-Control": "no-cache"})
    await resp.prepare(req)
    relays["n"] += 1
    played: set = set()
    state: dict = {}
    last = ""
    try:
        while True:
            if req.transport is None or req.transport.is_closing():
                break      # Hörer ist weg
            hit = None
            if first and first in ids_map() and first in now:
                hit = (ids_map()[first], now[first])
                first = ""
            hit = hit or mix_pick(genre, played, {last}) or mix_pick("", played, {last})
            if not hit:
                await asyncio.sleep(2)
                continue
            st, n = hit
            played.add(n["norm"])
            last = st["id"]
            if len(played) > 40:
                played.clear()
            try:
                await mix_song(resp, st, n, genre, played, state)
            except asyncio.CancelledError:
                raise
            except Exception:
                # Hörer weg? Dann aufhören. Sonst war nur der Sender schuld.
                if req.transport is None or req.transport.is_closing():
                    break
                mix_bad.add(st["id"])
    except Exception:
        pass
    finally:
        relays["n"] -= 1
    return resp


# ---------------- Alexa-Skill: "Alexa, sag Hit Radar, spiel Last Christmas" ----------------
PUBLIC = os.environ.get("PUBLIC_URL", "https://130-61-78-232.sslip.io")   # Alexa braucht https auf Port 443
TAG_WORDS = {"xmas": "christmas|weihnacht|xmas", "kids": "kinder|kids|children", "chill": "chill|lounge|relax|ambient",
             "party": "party|ballermann|apres", "80s": "80s|80er", "90s": "90s|90er", "2000s": "2000s|00s", "oldies": "oldies|60s|70s",
             "deutschrap": "deutschrap|deutsch rap", "rap": "hip ?hop|rap", "rock": "rock|metal", "schlager": "schlager",
             "dance": "dance|techno|house|edm|electro", "summer": "summer|hits", "jazz": "jazz|soul|blues", "classic": "classical|klassik",
             "latin": "latin|reggaeton", "country": "country", "charts": "charts|top 40|hits|pop"}
_alexa_certs: dict = {}


async def alexa_verify(req, body: bytes) -> bool:
    """Prüft, dass die Anfrage wirklich von Amazon kommt (Pflicht für Alexa-Skills)."""
    try:
        from urllib.parse import urlparse
        from cryptography import x509
        from cryptography.hazmat.primitives import hashes
        from cryptography.hazmat.primitives.asymmetric import padding
        url = req.headers.get("SignatureCertChainUrl", "")
        sig = req.headers.get("Signature-256", "")
        u = urlparse(url)
        path = os.path.normpath(u.path)
        if u.scheme.lower() != "https" or (u.hostname or "").lower() != "s3.amazonaws.com" \
                or not path.startswith("/echo.api/") or (u.port not in (None, 443)) or not sig:
            return False
        certs = _alexa_certs.get(url)
        if not certs:
            async with SHARED["session"].get(url, ssl=True, timeout=aiohttp.ClientTimeout(total=5)) as r:
                pem = await r.read()
            certs = x509.load_pem_x509_certificates(pem)
            try:  # ganze Kette bis zu einer vertrauenswürdigen Stelle prüfen
                from cryptography.x509.verification import PolicyBuilder, Store
                with open("/etc/ssl/certs/ca-certificates.crt", "rb") as f:
                    store = Store(x509.load_pem_x509_certificates(f.read()))
                PolicyBuilder().store(store).build_server_verifier(x509.DNSName("echo-api.amazon.com")).verify(certs[0], certs[1:])
            except ImportError:
                san = certs[0].extensions.get_extension_for_class(x509.SubjectAlternativeName).value
                if "echo-api.amazon.com" not in san.get_values_for_type(x509.DNSName):
                    return False
            _alexa_certs[url] = certs
        c = certs[0]
        nowdt = __import__("datetime").datetime.now(__import__("datetime").timezone.utc)
        nb = getattr(c, "not_valid_before_utc", None) or c.not_valid_before.replace(tzinfo=nowdt.tzinfo)
        na = getattr(c, "not_valid_after_utc", None) or c.not_valid_after.replace(tzinfo=nowdt.tzinfo)
        if not (nb <= nowdt <= na):
            _alexa_certs.pop(url, None)
            return False
        c.public_key().verify(base64.b64decode(sig), body, padding.PKCS1v15(), hashes.SHA256())
        ts = json.loads(body)["request"]["timestamp"]
        t = __import__("datetime").datetime.fromisoformat(ts.replace("Z", "+00:00")).timestamp()
        return abs(time.time() - t) <= 150
    except Exception as e:
        print("Alexa-Prüfung fehlgeschlagen:", repr(e), flush=True)
        return False


def ending_soon(n, t=None) -> bool:
    """Lied ist gleich vorbei: weniger als 1 Minute übrig (Länge bekannt) oder schon über 4 Minuten alt."""
    if not n.get("exact"):
        return True       # Anfang unbekannt: kann schon fast vorbei sein
    age = (t or time.time()) - n["since"]
    dur = (covers.get(n["norm"]) or {}).get("dur", 0)
    return dur - age < 60 if dur else age > 240


def real_song(norm: str, title: str) -> bool:
    """Echtes Lied (bei Deezer gefunden), keine Hörspielfolge, kein Sender-Slogan. Unbekannt: nachschlagen, erst mal nein."""
    c = covers.get(norm)
    if c is None:
        if len(cover_queue) < 5000:
            cover_queue[norm] = title
        return False
    return bool(c)


def plays24(norm: str) -> int:
    h0 = int(time.time() // 3600) - 24
    return sum(c.get(norm, 0) for h, c in chart_hours.items() if h >= h0)


def alexa_pick(query: str = "", genre: str = "", exclude: str = "", relaxed: bool = False):
    """Bester Sender: Lied läuft gerade (frisch angefangen), möglichst ohne Vorab-Werbung."""
    m = ids_map()
    t = time.time()
    words = [w for w in normalize(query).split() if w]
    rx = re.compile(TAG_WORDS.get(genre, "")) if genre and genre in TAG_WORDS else None
    best, score = None, None
    for sid, n in fresh():
        st = m.get(sid)
        # Gewünschtes Lied: auch nehmen, wenn der Anfang unbekannt ist; sonst nur frische Lieder
        # Alexa spielt nur https-Adressen; der Sender wird direkt abgespielt (keine Weiterleitung über den Server)
        if not st or sid == exclude or not st["url"].startswith("https://") or not is_song(n["title"]) or TALK.search(n["title"]) or \
                (not relaxed and ending_soon(n, t) and (n.get("exact") or not words)):
            continue
        if words:
            if not all(w in n["norm"] for w in words):
                continue
        elif rx is not None and not (rx.search(st.get("tags", "")) or rx.search(n["title"].lower())):
            continue
        age = t - n["since"]
        known = 0 if words else min(plays24(n["norm"]), 60) * 20
        sc = age + (240 if sid in ads else 0) + (600 if age > 200 else 0) - known
        if score is None or sc < score:
            best, score = (st, n), sc
    return best


def alexa_station(query: str, exclude: str = ""):
    """Sender nach Name ("SWR3", "Antenne Bayern"): nur https, bevorzugt der mit Live-Titel und die kürzeste Namensabweichung."""
    q = normalize(query).replace(" ", "")
    if len(q) < 3:
        return None
    best, score = None, None
    for st in stations:
        nm = normalize(st["name"]).replace(" ", "")
        if not nm or st["id"] == exclude or not st["url"].startswith("https://") or not (nm == q or nm.startswith(q) and len(q) >= 4):
            continue
        n = now.get(st["id"])
        sc = (0 if n and time.time() - n["time"] < FRESH_SECONDS else 1000) + (len(nm) - len(q))
        if score is None or sc < score:
            best, score = st, sc
    return best


def alexa_play(st, n, token: str, speech: str = ""):
    # Rechtssicher: Alexa spielt den Sender direkt von dessen Server. Hitradar schneidet nichts zusammen
    # und leitet keine Musik weiter ("Weiter" wählt einen anderen Sender, wie Umschalten am Radio).
    url = st["url"]
    out = {"version": "1.0", "response": {"shouldEndSession": True, "directives": [{
        "type": "AudioPlayer.Play", "playBehavior": "REPLACE_ALL",
        "audioItem": {"stream": {"url": url, "token": token, "offsetInMilliseconds": 0},
                      "metadata": {"title": n["title"][:100], "subtitle": st["name"][:100]}}}]}}
    if speech:
        out["response"]["outputSpeech"] = {"type": "PlainText", "text": speech}
    return out


def alexa_say(text: str, end: bool = True):
    return {"version": "1.0", "response": {"outputSpeech": {"type": "PlainText", "text": text}, "shouldEndSession": end}}


def spoken(title: str) -> str:
    a, _, b = title.partition(" - ")
    return f"{b.strip()} von {a.strip()}" if b else title


async def h_alexa(req):
    body = await req.read()
    if not await alexa_verify(req, body):
        return web.Response(status=400)
    data = json.loads(body)
    r = data.get("request", {})
    typ = r.get("type", "")
    token = (data.get("context", {}).get("AudioPlayer", {}) or {}).get("token", "") or r.get("token", "")

    def mix(genre="", exclude="", speech=True):
        hit = alexa_pick(genre=genre, exclude=exclude) or alexa_pick(exclude=exclude) or alexa_pick(exclude=exclude, relaxed=True)
        if not hit:
            # Notfall: irgendein https-Sender mit frischem Titel, sonst nichts sagen müssen
            for sid, n in fresh():
                st = ids_map().get(sid)
                if st and sid != exclude and st["url"].startswith("https://"):
                    hit = (st, n)
                    break
        if not hit:
            return alexa_say("Gerade finde ich nichts Passendes. Versuch es gleich nochmal.")
        st, n = hit
        return alexa_play(st, n, f"mix|{genre}|{st['id']}", f"Hit-Mix. {spoken(n['title'])}." if speech else "")

    if typ == "LaunchRequest":
        return web.json_response(mix())
    if typ == "IntentRequest":
        intent = r.get("intent", {})
        name = intent.get("name", "")
        slots = {k: (v.get("value") or "") for k, v in (intent.get("slots") or {}).items()}
        if name == "PlaySongIntent" and slots.get("song"):
            q = slots["song"]
            sst = alexa_station(q)
            if sst:
                n = now.get(sst["id"]) or {"title": sst["name"]}
                return web.json_response(alexa_play(sst, n, f"st|{q}|{sst['id']}", f"{sst['name']}."))
            hit = alexa_pick(query=q)
            if not hit:
                return web.json_response(alexa_say(f"{q} läuft gerade auf keinem Sender. Sag zum Beispiel: Hit-Mix.", end=False))
            st, n = hit
            return web.json_response(alexa_play(st, n, f"song|{q}|{st['id']}", f"{spoken(n['title'])} auf {st['name']}."))
        if name == "HitMixIntent":
            g = (wish_rules(slots.get("genre", "")) or {}).get("genre", "") if slots.get("genre") else ""
            return web.json_response(mix(g))
        if name in ("AMAZON.NextIntent", "AMAZON.ShuffleOnIntent"):
            g = token.split("|")[1] if token.startswith("mix|") else ""
            return web.json_response(mix(g, exclude=token.rsplit("|", 1)[-1], speech=False))
        if name in ("AMAZON.ResumeIntent", "AMAZON.StartOverIntent", "AMAZON.RepeatIntent", "AMAZON.PreviousIntent"):
            sid = token.rsplit("|", 1)[-1] if token else ""
            st = ids_map().get(sid)
            if st:
                n = now.get(sid) or {"title": st["name"]}
                return web.json_response(alexa_play(st, n, token))
            return web.json_response(mix())
        if name in ("AMAZON.PauseIntent", "AMAZON.StopIntent", "AMAZON.CancelIntent"):
            return web.json_response({"version": "1.0", "response": {"shouldEndSession": True,
                                                                  "directives": [{"type": "AudioPlayer.Stop"}]}})
        if name == "AMAZON.HelpIntent":
            return web.json_response(alexa_say("Sag zum Beispiel: spiel Last Christmas. Oder: starte den Hit-Mix. "
                                               "Oder: Hit-Mix mit Rock. Was möchtest du hören?", end=False))
        if name == "AMAZON.FallbackIntent":
            return web.json_response(alexa_say("Das habe ich nicht verstanden. Sag zum Beispiel: spiel Last Christmas.", end=False))
        return web.json_response(alexa_say("Das geht bei Hit Radar leider nicht."))
    if typ == "AudioPlayer.PlaybackFailed" and token.startswith("st|"):
        return web.json_response({"version": "1.0", "response": {"directives": [
            {"type": "AudioPlayer.Stop"}], "outputSpeech": {"type": "PlainText", "text": "Dieser Sender geht gerade nicht."}}})
    if typ == "AudioPlayer.PlaybackFailed" and token:
        # Sender geht nicht: gleiches Lied woanders oder nächster Hit
        kind, q, sid = (token.split("|") + ["", "", ""])[:3]
        hit = alexa_pick(query=q, exclude=sid) if kind == "song" else None
        if hit:
            st, n = hit
            return web.json_response({"version": "1.0", "response": {"directives":
                alexa_play(st, n, f"song|{q}|{st['id']}")["response"]["directives"]}})
        return web.json_response({"version": "1.0", "response": {"directives":
            mix(q if kind == "mix" else "", exclude=sid, speech=False)["response"]["directives"]}})
    # Andere Ereignisse (gestartet, gestoppt, Sitzung beendet): nichts sagen
    return web.json_response({"version": "1.0", "response": {}})


# ---------------- API ----------------

TALK_TAGS = re.compile(r"(?i)\b(news|talk|spoken|speech|nachrichten|politik|podcast|audiobook|h[öo]rspiel|sport|weather)\b")
MUSIC_TAGS = re.compile(r"(?i)\b(pop|rock|hits|music|musik|dance|classical|classic|jazz|schlager|oldies|hip|rap|electro|house|techno|metal|country|soul|top40|charts)\b")
_wort_cache: dict = {}


def is_wort(sid: str) -> bool:
    """Wortsender (Nachrichten/Talk/Podcast ohne Musik-Tags): Titel dort sind keine Lieder."""
    r = _wort_cache.get(sid)
    if r is None:
        tags = (ids_map().get(sid) or {}).get("tags", "")
        r = bool(TALK_TAGS.search(tags)) and not MUSIC_TAGS.search(tags)
        if len(_wort_cache) > 30000:
            _wort_cache.clear()
        _wort_cache[sid] = r
    return r


def stale(n: dict, t: float) -> bool:
    """Titel sicher veraltet: länger als Liedlänge + 60 s (ohne Länge: 8 Min.) auf dem Sender. Der Anfang ist nie zu früh
    angesetzt (unbekannt = erstes Sehen), also nie fälschlich veraltet."""
    dur = (covers.get(n.get("norm", "")) or {}).get("dur", 0)
    return t - n["since"] > (dur + 60 if dur else 480)


def fresh():
    t = time.time()
    return [(sid, n) for sid, n in now.items()
            if t - n["time"] < FRESH_SECONDS and not stale(n, t) and not is_wort(sid)]


by_id = lambda: {s["id"]: s for s in stations}


def item(st, n):
    return {"id": st["id"], "name": st["name"], "url": st["url"], "favicon": st["favicon"], "cc": st.get("cc", ""),
            "title": n["title"], "since": int(n["since"]), "seen": int(n["time"]), "exact": bool(n.get("exact")), "acc": int(n.get("acc", 60)) if n.get("exact") else -1}


def gz(resp):
    # Komprimiert senden: spart Daten in der App und Traffic am Server
    resp.enable_compression()
    return resp


async def h_health(_):
    return web.json_response({"ok": True, "stations": len(stations), "live": len(fresh()),
                              "checked": stats["checked"], "queue": len(due),
                              "traffic_gb": round(traffic["bytes"] / 1e9, 1), "relay": relay_ok(), "relays": relays["n"],
                              "spar": SPAR["low"], "modus": SPAR["modus"], "modus_quelle": SPAR["quelle"], "meldung": MELDUNG["jetzt"],
                              "hinweise": len(HINWEISE["liste"]), "hinweise_wichtig": HINWEISE["wichtig"],
                              "spiel_stufe": SPAR["stufe"], "kern": len(CORE["ids"]), "abfragen_s": CORE["rate"], "leistung_s": CORE.get("cap", 0),
                              "rx_mb": round(RX["bytes"] / 1e6), "rx_s": round(time.time() - RX["t"]), "anfang_bekannt": sum(1 for _, n in fresh() if n.get("exact")), "nur_datenstrom": len(icy_only)})


_search_cache: dict = {}  # Suchwörter -> (Zeit, Antwort)


async def h_search(req):
    words = tuple(sorted(w for w in normalize(req.query.get("q", "")).split() if w))
    if not words:
        return web.json_response([])
    # Gleiche Suche von vielen Nutzern (z. B. ein Hit): 15 s lang dieselbe Antwort
    hit = _search_cache.get(words)
    if hit and time.time() - hit[0] < 15:
        return gz(web.json_response(hit[1]))
    ids = ids_map()
    hits = [item(ids[sid], n) for sid, n in fresh() if sid in ids and all(w in n["norm"] for w in words)]
    hits.sort(key=lambda h: -h["since"])
    hits = hits[:200]
    if len(_search_cache) > 2000:
        _search_cache.clear()
    _search_cache[words] = (time.time(), hits)
    return gz(web.json_response(hits))


_now_cache: dict = {}   # (limit, music) -> (Zeit, gzip-Bytes)
_ids_cache = {"n": -1, "map": {}}


def ids_map():
    # Sender-Verzeichnis nur neu bauen, wenn sich die Liste geändert hat
    if _ids_cache["n"] != len(stations):
        _ids_cache.update(n=len(stations), map={s["id"]: s for s in stations})
    return _ids_cache["map"]


async def h_now(req):
    limit = min(int(req.query.get("limit", "5000")), 20000)
    music = req.query.get("music") == "1"
    key = (limit, music)
    hit = _now_cache.get(key)
    # Viele Nutzer: Antwort 15 s lang fertig gepackt wiederverwenden (kostet dann fast nichts)
    if not hit or time.time() - hit[0] > 15:
        ids = ids_map()
        # music=1: nur Liedtitel ("Künstler - Titel"), halb so viele Daten
        out = [item(ids[sid], n) for sid, n in fresh()
               if sid in ids and (not music or " - " in n["title"] or " – " in n["title"])]
        out.sort(key=lambda h: -h["since"])
        body = gzip.compress(json.dumps(out[:limit], separators=(",", ":")).encode(), 6)
        hit = (time.time(), body)
        _now_cache[key] = hit
    if "gzip" in req.headers.get("Accept-Encoding", ""):
        return web.Response(body=hit[1], content_type="application/json",
                            headers={"Content-Encoding": "gzip"})
    return web.Response(body=gzip.decompress(hit[1]), content_type="application/json")


# ---------------- Schnelles Abgleichen (nur Änderungen) ----------------
# Alle 15 s ein Schnappschuss mit Versionsnummer. Die App schickt ihre letzte Version mit
# und bekommt nur, was sich seitdem geändert hat – bei bekannten Sendern ohne Name/Adresse.
_snaps: list = []          # [(Version, Zeit, {sid: (title, since, seen)})]
_diff_cache: dict = {}     # (from, to) -> gzip-Bytes
_ver = {"n": 0}


def snapshot():
    t = time.time()
    if _snaps and t - _snaps[-1][1] < 15:
        return _snaps[-1]
    # Letzter Wert: Genauigkeit des Anfangs in s (±), -1 = Anfang unbekannt
    snap = {sid: (n["title"], int(n["since"]), int(n["time"]), 1 if n.get("exact") else 0,
                  int(n.get("acc", 60)) if n.get("exact") else -1,
                  1 if talk_until.get(sid, 0) > t else 0)
            for sid, n in fresh() if is_song(n["title"])}
    _ver["n"] += 1
    _snaps.append((_ver["n"], t, snap))
    del _snaps[:-60]  # ca. 15 Minuten Verlauf
    _diff_cache.clear()
    return _snaps[-1]


async def h_sync(req):
    ver, t, snap = snapshot()
    try:
        frm = int(req.query.get("from", "0"))
    except ValueError:
        frm = 0
    key = (frm, ver)
    body = _diff_cache.get(key)
    if body is None:
        ids = ids_map()
        old = next((s for v, _, s in _snaps if v == frm), None)
        if old is None:
            # Erstes Mal oder zu alt: alles, mit Senderdaten
            # Reihenfolge: ..., Titel, seit, gesehen, Land, genau, Genauigkeit in s (Land an Stelle 7 für ältere Apps)
            rows = [[sid, ids[sid]["name"], ids[sid]["url"], ids[sid]["favicon"], *val[:3], ids[sid].get("cc", ""), *val[3:]]
                    for sid, val in snap.items() if sid in ids]
            out = {"v": ver, "t": int(t), "full": 1, "rows": rows}
        else:
            rows = []
            for sid, val in snap.items():
                o = old.get(sid)
                if o is not None and (o[0], o[1], o[3], o[4], o[5:]) == (val[0], val[1], val[3], val[4], val[5:]):
                    continue  # unverändert (Titel, Anfang, Genauigkeit, Sprach-Hinweis; die Sehzeit allein zählt nicht)
                if o is not None:
                    rows.append([sid, *val])  # Sender kennt die App schon
                elif sid in ids:
                    rows.append([sid, ids[sid]["name"], ids[sid]["url"], ids[sid]["favicon"], *val[:3], ids[sid].get("cc", ""), *val[3:]])
            gone = [sid for sid in old if sid not in snap]
            out = {"v": ver, "t": int(t), "rows": rows, "gone": gone}
        body = gzip.compress(json.dumps(out, separators=(",", ":"), ensure_ascii=False).encode(), 6)
        _diff_cache[key] = body
    if "gzip" in req.headers.get("Accept-Encoding", ""):
        return web.Response(body=body, content_type="application/json", headers={"Content-Encoding": "gzip"})
    return web.Response(body=gzip.decompress(body), content_type="application/json")


# Testmodus (versteckt, nur für den Entwickler): Handy schickt Text-Protokoll (Sender, Titel, Ton-Status – kein Ton),
# abrufbar nur mit dem Code, den das Handy zufällig erzeugt. Nur im Arbeitsspeicher, höchstens 300 Zeilen je Code, 3 Tage.
testlogs = {}


async def h_testlog_post(req):
    code = (req.query.get("c") or "")[:24]
    if not (8 <= len(code) <= 24) or not code.isalnum():
        return web.json_response({"ok": False})
    body = (req.query.get("l") or "")[:2500]
    t = time.time()
    for k in [k for k, v in testlogs.items() if t - v[0] > 3 * 86400]:
        testlogs.pop(k, None)
    if code not in testlogs and len(testlogs) >= 10:
        return web.json_response({"ok": False})
    ent = testlogs.setdefault(code, [t, [], []])
    ent[0] = t
    ent[1].extend(l[:300] for l in body.split("\n") if l.strip())
    del ent[1][:-1500]
    return web.json_response({"ok": True})


async def h_testlog_get(req):
    code = (req.query.get("c") or "")[:24]
    ent = testlogs.get(code)
    return web.Response(text=("\n".join(ent[1]) + "\n" + "\n".join(ent[2])) if ent else "", content_type="text/plain")


# Diagnose senden (nur auf Knopfdruck in der App): Textprotokoll der App-Entscheidungen (Sender, Titel, Gründe, Zahlen).
# Keine Kennung, keine IP, kein Standort. Höchstens 2000 Zeichen je Teil, 200 Teile, 14 Tage, höchstens 150 Teile/Stunde insgesamt.
DIAG_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "diag.json")
_diag = {"items": None, "recent": []}


def _diag_load():
    if _diag["items"] is None:
        try:
            with open(DIAG_FILE, encoding="utf-8") as f:
                _diag["items"] = json.load(f)
        except Exception:
            _diag["items"] = []
    return _diag["items"]


async def h_diag_post(req):
    t = time.time()
    rid = (req.query.get("i") or "")[:12]
    if not rid.isalnum():
        return web.json_response({"ok": False})
    try:
        n = int(req.query.get("n") or 0)
    except ValueError:
        return web.json_response({"ok": False})
    d = (req.query.get("d") or "")[:2000]
    if not d.strip():
        return web.json_response({"ok": False})
    rec = _diag["recent"]
    rec[:] = [x for x in rec if t - x < 3600]
    if len(rec) >= 150:
        return web.json_response({"ok": False})
    rec.append(t)
    items = _diag_load()
    items[:] = [x for x in items if t - x["t"] < 14 * 86400]
    items.append({"t": int(t), "i": rid, "n": n, "v": (req.query.get("v") or "")[:12], "d": d})
    del items[:-200]
    try:
        with open(DIAG_FILE + ".tmp", "w", encoding="utf-8") as f:
            json.dump(items, f, ensure_ascii=False)
        os.replace(DIAG_FILE + ".tmp", DIAG_FILE)
    except Exception:
        pass
    return web.json_response({"ok": True})


DIAG_HASH = "3e003a5ae8e36e86c331934b4145821ac617663e604e0c695b3cd841b541eb6d"  # SHA-256 des Abruf-Passworts (das Passwort selbst liegt nur als GitHub-Secret DIAG_TOKEN)


async def h_diag_get(req):
    import hashlib
    if hashlib.sha256((req.query.get("t") or "").encode()).hexdigest() != DIAG_HASH:
        return web.Response(status=403, text="kein Zugriff\n")
    items = _diag_load()
    groups = {}
    for x in items:
        groups.setdefault(x["i"], []).append(x)
    out = []
    for rid, xs in sorted(groups.items(), key=lambda kv: kv[1][0]["t"]):
        xs.sort(key=lambda x: x["n"])
        when = datetime.datetime.fromtimestamp(xs[0]["t"]).strftime("%d.%m. %H:%M")
        out.append(f"##### Diagnose {rid} · gesendet {when} · Version {xs[0]['v']}\n" + "".join(x["d"] for x in xs))
    return web.Response(text="\n\n".join(out) or "keine Diagnosen\n", content_type="text/plain")


# Testmodus: während eines 20-Min-Selbsttests hört der Server den Sender mit, den das Handy gerade spielt (1 Stream gleichzeitig),
# und schreibt je 3 s eine Zeile (Musik/Sprache/Stille, grob nach Pegelschwankung). Es wird kein Ton gespeichert oder weitergegeben.
_tap = {"task": None}


def _classify(samples):
    """samples: 8000 16-bit-Werte (1 s, 8 kHz). Liefert (Pegel dB, Schwankung, Anteil leiser Rahmen)."""
    n = 160
    es = []
    for i in range(0, len(samples) - n + 1, n):
        seg = samples[i:i + n]
        es.append((sum(x * x for x in seg) / n) ** 0.5)
    if not es:
        return -99.0, 0.0, 0.0
    mean = sum(es) / len(es)
    if mean < 1:
        return -99.0, 0.0, 1.0
    import math
    db = 20 * math.log10(mean / 32768.0)
    var = sum((e - mean) ** 2 for e in es) / len(es)
    cv = (var ** 0.5) / mean
    low = sum(1 for e in es if e < 0.25 * mean) / len(es)
    return db, cv, low


async def _tap_run(code, sid, url, name):
    import array
    import shutil
    ent = testlogs.get(code)
    if ent is None:
        return
    def put(line):
        ent[2].append(line[:300]); del ent[2][:-200]; ent[0] = time.time()
    if not shutil.which("ffmpeg"):
        put("SERVER ffmpeg fehlt, kein Mithören")
        return
    put(f"SERVER hört mit: {name}")
    proc = await asyncio.create_subprocess_exec(
        "ffmpeg", "-nostdin", "-loglevel", "quiet", "-protocol_whitelist", "http,https,tcp,tls,crypto", "-user_agent", "Hitradar-Test", "-t", "1200", "-i", url,
        "-vn", "-ac", "1", "-ar", "8000", "-f", "s16le", "-",
        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL)
    win = []
    try:
        while True:
            chunk = await asyncio.wait_for(proc.stdout.readexactly(16000), timeout=20)
            a = array.array("h"); a.frombytes(chunk)
            win.append(_classify(a))
            if len(win) >= 3:
                db = sum(w[0] for w in win) / 3; cv = sum(w[1] for w in win) / 3; low = sum(w[2] for w in win) / 3
                win = []
                state = "Stille" if db < -55 else ("Sprache?" if cv > 0.8 and low > 0.12 else "Musik?")
                put(f"SERVER {time.strftime('%H:%M:%S')} | {name} | {state} | {db:.0f} dB cv {cv:.2f} leise {low:.2f}")
    except Exception:
        pass
    finally:
        try:
            proc.kill()
        except Exception:
            pass
    put("SERVER Mithören beendet")


async def h_testtap(req):
    code = (req.query.get("c") or "")[:24]
    sid = (req.query.get("s") or "")[:64]
    st = ids_map().get(sid)
    if code not in testlogs or not st:
        return web.json_response({"ok": False})
    old = _tap["task"]
    if old is not None and not old.done():
        old.cancel()
    _tap["task"] = asyncio.create_task(_tap_run(code, sid, st["url"], st["name"]))
    return web.json_response({"ok": True})


_APK = "/var/lib/hitradar-apk"


async def h_apk(req):
    """APK zum Selbst-Update (nur Nicht-Play-Installs): Datei + Build-Nummer, vom Bau-Lauf abgelegt."""
    name = "version" if req.path.endswith("/version") else "Hitradar.apk"
    f = os.path.join(_APK, name)
    if not os.path.isfile(f):
        return web.Response(status=404)
    return web.FileResponse(f)


async def h_gone(_):
    return web.Response(status=410, text="Abgeschaltet")


# Schutz vor Spam/Überlastung: je Adresse höchstens N Abfragen pro Minute (aufwendige Wege strenger). Hinter Caddy zählt die letzte X-Forwarded-For-Adresse.
_rl: dict = {}
_RL_HEAVY = {"/verify", "/cover", "/ad", "/ads", "/start", "/seen", "/talk", "/wish", "/stations", "/list", "/similar", "/tltap", "/diag", "/tlw", "/apk/Hitradar.apk", "/diaglog", "/testlog"}


_SEC_HEADERS = {"X-Content-Type-Options": "nosniff", "Referrer-Policy": "no-referrer", "X-Frame-Options": "DENY"}


@web.middleware
async def sec_headers(req, handler):
    try:
        resp = await handler(req)
    except web.HTTPException as e:
        resp = e
    if not resp.prepared:
        resp.headers.update(_SEC_HEADERS)
    return resp


@web.middleware
async def rate_limit(req, handler):
    if req.path == "/alexa" or req.path == "/health":
        return await handler(req)
    ip = req.remote or "?"
    if ip in ("127.0.0.1", "::1"):
        ip = (req.headers.get("X-Forwarded-For") or ip).split(",")[-1].strip()
    heavy = req.path in _RL_HEAVY
    limit = 40 if heavy else 300
    t = time.time()
    key = (ip, heavy)
    ent = _rl.get(key)
    if not ent or t - ent[0] >= 60:
        if len(_rl) > 20000:
            _rl.clear()
        ent = _rl[key] = [t, 0]
    ent[1] += 1
    if ent[1] > limit:
        return web.Response(status=429, text="zu viele Anfragen\n", headers={"Retry-After": "60"})
    return await handler(req)


async def main():
    app = web.Application(middlewares=[sec_headers, rate_limit], client_max_size=64 * 1024)
    app.add_routes([web.get("/apk/version", h_apk), web.get("/apk/Hitradar.apk", h_apk), web.get("/health", h_health), web.get("/search", h_search), web.get("/now", h_now),
                    web.get("/sync", h_sync), web.get("/charts", h_charts),
                    web.get("/similar", h_similar), web.get("/wish", h_wish),
                    web.get("/ad", h_ad), web.get("/ads", h_ads), web.get("/start", h_start), web.get("/seen", h_seen), web.get("/talk", h_talk), web.get("/stations", h_stations),
                    web.get("/cover", h_cover), web.get("/verify", h_verify), web.get("/list", h_list),
                    web.get("/event", h_event), web.get("/popular", h_popular),
                    # /relay und /mix abgeschaltet (Weitersenden bzw. Zusammenschneiden von Radiomusik ist ohne Lizenz nicht erlaubt)
                    web.get("/relay", h_gone), web.post("/alexa", h_alexa),
                    web.get("/tlw", h_testlog_post), web.get("/tltap", h_testtap), web.get("/testlog", h_testlog_get),
                    web.get("/diag", h_diag_post), web.get("/diaglog", h_diag_get),
                    web.get("/rising", h_rising), web.get("/mix", h_gone)])
    runner = web.AppRunner(app, access_log=None)  # keine Such-/IP-Protokolle speichern
    await runner.setup()
    await web.TCPSite(runner, "0.0.0.0", PORT).start()
    print(f"Radar-Server läuft auf Port {PORT}", flush=True)
    asyncio.create_task(follow_game())
    await scanner()


if __name__ == "__main__":
    try:
        import uvloop      # schnellere Ereignisschleife, weniger CPU je Abfrage (fehlt es, läuft alles wie bisher)
        uvloop.install()
    except Exception:
        pass
    asyncio.run(main())
