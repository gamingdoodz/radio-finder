"""Kleines Modell auf YAMNet-Basis: Musik (auch Gesang) vs. Sprache (auch über Musikbett).
Nur freie Daten (LibriSpeech CC-BY, FMA-small Auszug). Ton wird nur im Speicher/Temp-Ordner benutzt, nichts wird veröffentlicht.
Ausgabe: bericht.md (Vergleich mit der heutigen Regel) und kopf.json (Gewichte), nur wenn besser."""
import io, json, os, random, subprocess, sys, tarfile, urllib.request, zipfile
import numpy as np

R = random.Random(1); N = np.random.default_rng(1)
SR = 16000; W = 15600
TMP = "/tmp/train"; os.makedirs(TMP, exist_ok=True)
N_MUSIC = int(os.environ.get("N_MUSIC", "300"))
N_SPEECH = int(os.environ.get("N_SPEECH", "300"))

def decode(path):
    out = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-t", "30", "-ac", "1", "-ar", str(SR), "-f", "f32le", "-"],
                         capture_output=True).stdout
    return np.frombuffer(out, dtype=np.float32)

def get_music():
    from remotezip import RemoteZip
    url = "https://os.unil.cloud.switch.ch/fma/fma_small.zip"
    files = []
    with RemoteZip(url) as z:
        names = [n for n in z.namelist() if n.endswith(".mp3")]
        R.shuffle(names)
        for n in names[:N_MUSIC]:
            try:
                p = z.extract(n, TMP); a = decode(p); os.remove(p)
                if len(a) > SR * 10: files.append(a)
            except Exception as e:
                print("skip", n, e)
    return files

def get_speech():
    tgz = f"{TMP}/dev.tgz"
    for i in range(6):
        try: urllib.request.urlretrieve("https://www.openslr.org/resources/12/dev-clean.tar.gz", tgz); break
        except Exception as e:
            print("Download-Fehler", e); import time; time.sleep(20 * (i + 1))
    out = []
    with tarfile.open(tgz) as t:
        ms = [m for m in t.getmembers() if m.name.endswith(".flac")]
        R.shuffle(ms)
        for m in ms[:N_SPEECH]:
            p = t.extract(m, TMP); a = decode(os.path.join(TMP, m.name)); out.append(a)
    return out

def radioish(a):
    """Rundfunk-Klang grob nachahmen: Tiefpass, Kompression, Pegel."""
    a = a - a.mean()
    a = np.tanh(a / (np.abs(a).max() + 1e-6) * R.uniform(1.5, 4)) * R.uniform(0.3, 0.9)
    k = R.choice([1, 2, 3]); 
    return np.convolve(a, np.ones(k) / k, mode="same").astype(np.float32) if k > 1 else a

def windows(a, n):
    if len(a) < W: return []
    return [a[s:s + W] for s in (N.integers(0, len(a) - W, n))]

def build(music, speech):
    X, y = [], []   # y: 0 Musik, 1 Sprache (auch über Musik)
    for m in music:
        for w in windows(radioish(m), 6): X.append(w); y.append(0)
    for s in speech:
        sp = radioish(s)
        for w in windows(sp, 3): X.append(w); y.append(1)
        m = R.choice(music)
        if len(m) > W and len(sp) > W:
            for _ in range(3):   # Sprecher über Musikbett, Bett 3-20 dB leiser
                a = windows(sp, 1)[0]; b = windows(radioish(m), 1)[0]
                g = 10 ** (-R.uniform(3, 20) / 20)
                X.append((a + b * g * (np.abs(a).mean() / (np.abs(b).mean() + 1e-6))).astype(np.float32)); y.append(1)
    return np.array(X), np.array(y)

def features(X):
    import tensorflow as tf
    ip = tf.lite.Interpreter(model_path="app/src/main/assets/yamnet.tflite")
    ip.resize_tensor_input(ip.get_input_details()[0]["index"], [W]); ip.allocate_tensors()
    det = ip.get_output_details(); print([ (d["name"], d["shape"].tolist()) for d in det])
    sc = [d for d in det if d["shape"][-1] == 521][0]
    S, E = [], []
    for w in X:
        ip.set_tensor(ip.get_input_details()[0]["index"], np.clip(w, -1, 1).astype(np.float32)); ip.invoke()
        S.append(ip.get_tensor(sc["index"]).reshape(-1, 521)[0])
    S = np.array(S); return S, S

def rule(S):   # heutige Regel (MixLogic.soundVerdict ohne Titel): 1=Sprache, 0=Musik, -1=unklar
    sp = S[:, 0:4].max(1); si = S[:, 24:32].max(1); mu = np.maximum(S[:, 132:277].max(1), si)
    return np.where((mu >= .45) & (sp < .35), 0, np.where((sp >= .45) & (sp >= mu * .7), 1, -1))

def main():
    music, speech = get_music(), get_speech()
    print("Musik", len(music), "Sprache", len(speech))
    # Aufteilung nach Quelldatei (kein Leck): 80 % Training
    km, ks = int(len(music) * .8), int(len(speech) * .8)
    Xtr, ytr = build(music[:km], speech[:ks]); Xte, yte = build(music[km:], speech[ks:])
    Str, Etr = features(Xtr); Ste, Ete = features(Xte)
    import tensorflow as tf
    mu_, sd_ = Etr.mean(0), Etr.std(0) + 1e-6
    m = tf.keras.Sequential([tf.keras.layers.Input((521,)), tf.keras.layers.Dense(32, activation="relu"),
                             tf.keras.layers.Dropout(.3), tf.keras.layers.Dense(1, activation="sigmoid")])
    m.compile("adam", "binary_crossentropy", metrics=["accuracy"])
    m.fit((Etr - mu_) / sd_, ytr, epochs=25, batch_size=64, validation_split=.1, verbose=0)
    p = m.predict((Ete - mu_) / sd_, verbose=0).ravel(); pred = (p > .5).astype(int)
    r = rule(Ste); dec = r >= 0
    def rep(name, yp, mask=None):
        mk = np.ones(len(yte), bool) if mask is None else mask
        return f"| {name} | {(yp[mk] == yte[mk]).mean():.3f} | {mk.mean():.2f} |"
    L = ["# Erkennung: Test mit ungesehenen Dateien", f"Testfenster: {len(yte)} (Musik {(yte==0).sum()}, Sprache {(yte==1).sum()})", "",
         "| Verfahren | Treffer | Anteil entschieden |", "|---|---|---|",
         rep("heutige Regel (nur wenn entschieden)", r, dec),
         rep("heutige Regel, unklar=falsch", np.where(r < 0, 1 - yte, r)),
         rep("neuer Kopf (immer)", pred)]
    for t in (.3, .7):
        mk = (p < 1 - t) | (p > t); L.append(rep(f"neuer Kopf, nur sicher >{t}", (p > .5).astype(int), mk))
    if os.path.exists("real.npz"):
        d = np.load("real.npz"); RS, ry, rst, rsrc = d["S"], d["y"], d["st"], d["src"]
        sts = sorted(set(rst.tolist())); R.shuffle(sts); te = np.isin(rst, sts[:len(sts) // 2]); tr = ~te
        L += ["", f"## Echtes Radio (Etiketten aus Sendertiteln), ungesehene Sender: {te.sum()} Fenster (Musik {(ry[te]==0).sum()}, Sprache {(ry[te]==1).sum()})",
              "| Verfahren | Treffer | Anteil entschieden |", "|---|---|---|"]
        rr = rule(RS[te]); yt = ry[te]; dc = rr >= 0
        L.append(f"| heutige Regel (nur wenn entschieden) | {(rr[dc]==yt[dc]).mean():.3f} | {dc.mean():.2f} |")
        L.append(f"| heutige Regel, unklar=falsch | {(np.where(rr<0,1-yt,rr)==yt).mean():.3f} | 1.00 |")
        L.append(f"| Kopf nur künstlich trainiert | {((m.predict((RS[te]-mu_)/sd_,verbose=0).ravel()>.5)==yt).mean():.3f} | 1.00 |")
        m2 = tf.keras.models.clone_model(m); m2.compile("adam", "binary_crossentropy")
        X2 = np.concatenate([(Etr - mu_) / sd_] + [(RS[tr] - mu_) / sd_] * 3); y2 = np.concatenate([ytr] + [ry[tr]] * 3)
        m2.fit(X2, y2, epochs=25, batch_size=64, verbose=0)
        L.append(f"| Kopf künstlich + echtes Radio | {((m2.predict((RS[te]-mu_)/sd_,verbose=0).ravel()>.5)==yt).mean():.3f} | 1.00 |")
        pm = (m2.predict((RS[te]-mu_)/sd_,verbose=0).ravel()>.5).astype(int)
        for nm, mk in (("Sprache aus Titeln (Nachrichten/Werbung)", rsrc[te]==1), ("Wiederholte Stücke = Werbung/Jingle", rsrc[te]==2)):
            if mk.sum(): L.append(f"| Als Sprache erkannt: {nm} (n={mk.sum()}): Regel {(rr[mk]==1).mean():.2f}, Kopf {(pm[mk]==1).mean():.2f} | | |")
        mk = rsrc[te]==0; L.append(f"| Fälschlich Sprache bei echter Musik (n={mk.sum()}): Regel {(rr[mk]==1).mean():.3f}, Kopf {(pm[mk]==1).mean():.3f} | | |")
        m = m2
    open("bericht.md", "w").write("\n".join(L)); print("\n".join(L))
    W1, b1, W2, b2 = [w.tolist() for w in m.get_weights()]
    json.dump({"mean": mu_.tolist(), "std": sd_.tolist(), "w1": W1, "b1": b1, "w2": W2, "b2": b2}, open("kopf.json", "w"))
main()
