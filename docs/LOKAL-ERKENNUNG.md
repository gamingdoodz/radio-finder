# Liederkennung lokal auf dem Handy? (Vorschlag, 2.12.2026)

Kurz: **Teilweise ja, ganz ohne Server eher nein.** Vieles läuft schon heute auf dem Handy. Der Server wird vor allem
für den *Überblick* gebraucht („wo fängt gerade ein passendes Lied an?“) – das kann ein Handy nicht sparsam selbst.

## Was heute schon lokal läuft
- Titel des gehörten Senders direkt aus dem Datenstrom (ICY, sekundengenau, `IcyReader`, `PlaybackService`).
- Klang-Erkennung Musik/Sprache mit YAMNet auf dem Handy (`SoundSense`), nur zeitweise an (Akku).
- Liedlänge über Deezer, Liedanfang beim Hören selbst gemessen, Server-Verzug (~20 s) wird ausgeglichen (`Latency`).
- Ohne Server: eigene Senderliste über Icecast-Statusseiten abfragen (`Scanner`), nur langsamer und mit weniger Sendern.

## Warum nicht alles aufs Handy
- Um zu wissen, wo gerade ein Lied anfängt, muss man **viele Sender gleichzeitig** beobachten. Den Ton von 50 Sendern
  mitzulesen wären ~50 × 16 KB/s ≈ 3 GB pro Stunde Daten und dauernd Funk an → Akku und Datenvolumen sind weg.
- Statusseiten (Icecast, laut.fm-API) sind billig, gibt es aber nicht für alle Sender. Der Server bündelt das einmal für alle.
- Rechtlich: Beobachten von Titeln ist unkritisch. Ton von Sendern abgreifen und auswerten nur kurz, nur auf dem Handy,
  nichts speichern/weiterleiten (wie heute bei der Klang-Erkennung). Fingerprint-Dienste (Shazam & Co.) sind nicht
  kostenlos oder verbieten automatische Nutzung → nicht nehmen.

## Ideen (nach Nutzen sortiert)
1. **Erledigt 2.12.:** Nach dem errechneten Liedende nicht mehr in hörbare Musik schneiden (siehe Verlauf). Größter Gewinn, kein Aufwand.
2. **Pausen-Erkennung schärfen:** Zusätzlich zur YAMNet-Klasse die Lautstärke nutzen (kurzer Pegel-Einbruch = Liedwechsel).
   Kostet fast nichts, `MixLogic.rmsDb` gibt es schon. Damit erkennt das Handy den Wechsel auch, wenn der Sender keinen neuen Titel schickt.
3. **„Hybrid“-Modus ohne Server-Pflicht:** Handy beobachtet selbst nur 10–20 Lieblings-/Genre-Sender über deren Statusseiten
   (alle 20–30 s ein paar KB, kein Ton). Reicht für Weihnachts- oder Lieblingssender-Mix gut, Server nur noch als Zusatz.
   Gut für Akku und entlastet den Server (Valdrakor). Aufwand mittel, baut auf `Scanner` auf.
4. **Sender-Profile auf dem Handy lernen:** Pro Sender merken, wie spät der Titel im Strom kommt und ob der Sender
   Titel überhaupt wechselt (manche zeigen nur den Sendernamen). Dann z. B. „Titel kommt hier 15 s zu spät“ einrechnen.
5. **Server-Zeit genauer:** Der Server schickt mit, wie sicher der Liedanfang ist (`serverAcc`). Unsichere Anfänge (> 15 s)
   nie für „kurz vor Schluss umschalten“ nehmen, nur die eigene Pausen-Erkennung.
6. **Offline-Fingerprint selbst gebaut** (eigene Liedliste mit Chromaprint/YAMNet-Merkmalen): technisch möglich, aber
   große Datenbank, rechtlich heikel (Fingerprints aus fremden Aufnahmen) → **nicht empfohlen**.

Empfehlung: 2 als Nächstes (klein), danach 3, wenn der Server entlastet werden soll.
