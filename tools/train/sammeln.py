"""Hört kurz in echte Radio-Streams (nur im Arbeitsspeicher, Ton wird sofort verworfen) und behält nur YAMNet-Zahlen.
Etikett aus den Sendertiteln: Titel läuft 25+ s und bleibt >=120 s = Musik; Titel Nachrichten/Werbung/Verkehr = Sprache.
Ausgabe real.npz: S (n x 521 Klassenwerte), y, st (Sender-Nr). Kein Ton, keine Titel."""
import json, os, re, subprocess, sys, threading, time, urllib.request
import numpy as np, requests

MIN = float(os.environ.get("MINUTES", "30")); NST = int(os.environ.get("STATIONS", "40"))
W = 15600; SR = 16000
TALK = re.compile(r"nachrichten|news|werbung|verkehr|wetter|traffic|weather|spot|reklame|hörer|gewinnspiel", re.I)
BAD = re.compile(r"^\s*$|^-+$|jingle|radio|fm\b|\.de|\.com|\bwww\b|sender|live|stream|hits", re.I)

def stations():
    u = "https://de1.api.radio-browser.info/json/stations/search?countrycode=DE&hidebroken=true&order=clickcount&reverse=true&limit=200&is_https=true"
    r = json.load(urllib.request.urlopen(urllib.request.Request(u, headers={"User-Agent": "tools/1"}), timeout=30))
    out = [s["url_resolved"] for s in r if s.get("codec", "").upper() in ("MP3", "AAC", "AAC+") and s.get("url_resolved")]
    return out[:NST]

def worker(url, idx, rec, stop):
    import tensorflow as tf
    ip = tf.lite.Interpreter(model_path="app/src/main/assets/yamnet.tflite", num_threads=1)
    ip.resize_tensor_input(ip.get_input_details()[0]["index"], [W]); ip.allocate_tensors()
    inp = ip.get_input_details()[0]["index"]; outd = [d for d in ip.get_output_details() if d["shape"][-1] == 521][0]["index"]
    try:
        r = requests.get(url, headers={"Icy-MetaData": "1"}, stream=True, timeout=15)
        mi = int(r.headers.get("icy-metaint", 0))
        if not mi: return
        p = subprocess.Popen(["ffmpeg", "-v", "quiet", "-i", "pipe:0", "-ac", "1", "-ar", str(SR), "-f", "f32le", "-"],
                             stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        state = {"title": None, "t0": time.time(), "seg": 0}
        hashes.setdefault(idx, [])
        def reader():
            buf = b""; tail = np.zeros(0, np.float32); prevE = None; total = 0
            while not stop.is_set():
                d = p.stdout.read(4 * SR // 2)
                if not d: break
                d = d[: len(d) // 4 * 4]
                x = np.concatenate([tail, np.frombuffer(d, dtype=np.float32)])
                h, prevE, used = hash_frames(x, prevE)
                hashes[idx].append(h); tail = x[used:] if used else x
                total += len(d) // 4
                buf += d
                while len(buf) >= 4 * W:   # ein Fenster je ~1 s, Rest weiter
                    x = np.frombuffer(buf[:4 * W], dtype=np.float32)
                    buf = buf[4 * SR:] if len(buf) >= 4 * SR else b""
                    ip.set_tensor(inp, np.clip(x, -1, 1)); ip.invoke()
                    rec.append((idx, state["seg"], time.time(), ip.get_tensor(outd).reshape(-1)[:521].copy(), (total - len(buf) // 4 + W) / SR))
        threading.Thread(target=reader, daemon=True).start()
        it = r.iter_content(mi)
        while not stop.is_set():
            a = next(it); p.stdin.write(a)
            n = r.raw.read(1)
            if not n: break
            if n[0]:
                m = r.raw.read(n[0] * 16).decode("utf-8", "ignore")
                g = re.search(r"StreamTitle='(.*?)';", m)
                t = g.group(1) if g else ""
                if t != state["title"]:
                    state["title"] = t; state["seg"] += 1
                    meta.append((idx, state["seg"], time.time(), t))
    except Exception as e:
        print("Sender", idx, "Ende:", type(e).__name__)

meta = []
hashes = {}
HOP = 160; WIN = 1024
_hann = np.hanning(WIN).astype(np.float32)
_edges = np.unique(np.round(np.geomspace(300 / (SR / WIN), 2000 / (SR / WIN), 34)).astype(int))
def hash_frames(x, prevE):
    """Philips-Art Fingerabdruck: 1 Zahl (32 Bit) je 10 ms aus Helligkeitsunterschieden der Bänder. Nur Zahlen, kein Ton."""
    n = (len(x) - WIN) // HOP + 1
    if n <= 0: return np.zeros(0, np.uint32), prevE, 0
    idx = np.arange(WIN)[None, :] + HOP * np.arange(n)[:, None]
    P = np.abs(np.fft.rfft(x[idx] * _hann, axis=1)) ** 2
    E = np.add.reduceat(P, _edges[:-1], axis=1)[:, :33]
    E = np.concatenate([prevE[None, :], E]) if prevE is not None else np.concatenate([E[:1], E])
    d = E[:, :-1] - E[:, 1:]
    bits = ((d[1:] - d[:-1]) > 0).astype(np.uint32)
    h = (bits << np.arange(bits.shape[1], dtype=np.uint32)).sum(1).astype(np.uint32)
    return h, E[-1], n * HOP

def repeats(H, minsep=3000, stride=3, minvotes=8, minlen=10):
    """Wiederholte Stücke desselben Senders: Liste (Beginn_s, Ende_s). Vergleich nur über Zahlen."""
    n = len(H)
    if n < 6000: return []
    lo = (H & 0xFFFF).astype(np.int64); hi = (H >> 16).astype(np.int64)
    out = []
    for key in (lo, hi):
        order = np.argsort(key, kind="stable"); ks = key[order]
        q = np.arange(0, n, stride)
        a = np.searchsorted(ks, key[q], "left"); b = np.searchsorted(ks, key[q], "right")
        votes = {}
        for qi, x, y in zip(q, a, b):
            if y - x > 40: continue
            for pos in order[x:y]:
                d = qi - pos
                if d >= minsep: votes.setdefault(d // 3, []).append(qi)
        for d, qs in votes.items():
            if len(qs) < minvotes: continue
            qs = sorted(qs); st = qs[0]; last = qs[0]
            for t in qs[1:] + [None]:
                if t is None or t - last > 300:
                    if (last - st) / 100 >= minlen: out.append((st / 100, last / 100 + 1, d * 3 / 100))
                    if t is not None: st = t
                last = t if t is not None else last
    return out

def main():
    urls = stations(); print("Sender:", len(urls))
    rec = []; stop = threading.Event()
    th = [threading.Thread(target=worker, args=(u, i, rec, stop), daemon=True) for i, u in enumerate(urls)]
    for t in th: t.start(); time.sleep(0.5)
    time.sleep(MIN * 60); stop.set(); time.sleep(3)
    # Segmente: (Sender, Nr) -> Beginn, Ende, Titel
    segs = {}
    for idx, seg, t, title in sorted(meta, key=lambda m: m[2]): segs[(idx, seg)] = [t, None, title]
    for (idx, seg), v in segs.items():
        nx = segs.get((idx, seg + 1)); v[1] = nx[0] if nx else None
    S, y, st, src = [], [], [], []
    rep = {}
    for idx, hs in hashes.items():
        H = np.concatenate(hs) if hs else np.zeros(0, np.uint32)
        rep[idx] = repeats(H) if len(H) else []
    print("Wiederholungen je Sender:", sum(len(v) for v in rep.values()), "in", sum(1 for v in rep.values() if v), "Sendern")
    def in_rep(idx, at):
        for b, e, d in rep.get(idx, []):
            if b <= at <= e or b - d <= at <= e - d: return True
        return False
    for idx, seg, t, sc, at in list(rec):
        v = segs.get((idx, seg))
        if not v or v[1] is None: continue
        t0, t1, title = v; lab = None; sr = 0
        songlike = t1 - t0 >= 120 and " - " in title and not TALK.search(title) and not BAD.search(title)
        if TALK.search(title) and (t - t0) > 8: lab = 1
        elif not TALK.search(title) and not BAD.search(title) and " - " in title and t1 - t0 >= 120 and t0 + 25 <= t <= t1 - 25: lab = 0
        if lab is None and not songlike and in_rep(idx, at): lab = 1; sr = 2   # wiederholt unter Nicht-Lied = Werbung/Jingle
        elif lab == 1: sr = 1
        if lab is not None: S.append(sc); y.append(lab); st.append(idx); src.append(sr)
    print("Fenster gesamt", len(rec), "etikettiert", len(y), "Musik", y.count(0), "Sprache", y.count(1), "davon Wiederholung", src.count(2), "Sender", len(set(st)))
    np.savez("real.npz", S=np.array(S), y=np.array(y), st=np.array(st), src=np.array(src))
main()
