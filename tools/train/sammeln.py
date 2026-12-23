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
        def reader():
            buf = b""
            while not stop.is_set():
                d = p.stdout.read(4 * SR // 2)
                if not d: break
                buf += d
                while len(buf) >= 4 * W:   # ein Fenster je ~1 s, Rest weiter
                    x = np.frombuffer(buf[:4 * W], dtype=np.float32)
                    buf = buf[4 * SR:] if len(buf) >= 4 * SR else b""
                    ip.set_tensor(inp, np.clip(x, -1, 1)); ip.invoke()
                    rec.append((idx, state["seg"], time.time(), ip.get_tensor(outd).reshape(-1)[:521].copy()))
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
    S, y, st = [], [], []
    for idx, seg, t, sc in list(rec):
        v = segs.get((idx, seg))
        if not v or v[1] is None: continue
        t0, t1, title = v; lab = None
        if TALK.search(title) and (t - t0) > 8: lab = 1
        elif not TALK.search(title) and not BAD.search(title) and " - " in title and t1 - t0 >= 120 and t0 + 25 <= t <= t1 - 25: lab = 0
        if lab is not None: S.append(sc); y.append(lab); st.append(idx)
    print("Fenster gesamt", len(rec), "etikettiert", len(y), "Musik", y.count(0), "Sprache", y.count(1), "Sender", len(set(st)))
    np.savez("real.npz", S=np.array(S), y=np.array(y), st=np.array(st))
main()
