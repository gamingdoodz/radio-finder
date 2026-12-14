# Serverlast bei vielen Nutzern (Rechnung vom 12.12.)

Geschätzt aus dem Code (Server nicht erreichbar, nichts gemessen). Der Ton läuft direkt vom Sender zum Handy, nicht über den Server.

Annahmen: bei Spitze sind 10 % der Installationen gleichzeitig aktiv, ein aktives Handy fragt im Mittel alle ~50 s etwas ab
(`/sync` alle 60–300 s, dazu Cover, Charts, Suche). `/sync` = nur Änderungen: ~30–90 KB gepackt, erster Abgleich ~250–400 KB.

| Installationen | gleichzeitig | Anfragen/s | Daten/Monat (40 % täglich aktiv) | Server-CPU durch Nutzer |
|---|---|---|---|---|
| 1.000 | 100 | ~2 | ~60 GB | unter 1 % eines Kerns |
| 5.000 | 500 | ~10 | ~300 GB | ca. 2–4 % |
| 10.000 | 1.000 | ~20 | ~600 GB (alle täglich: ~1,5 TB) | ca. 4–8 % (Grenze des Spiels: 20 %) |

- Alle schweren Antworten sind einmal fertig gepackt und werden für alle Nutzer wiederverwendet (`/sync` je Version, `/now`, `/charts`, `/list`, `/popular`).
  Die Last wächst daher kaum mit der Nutzerzahl. RAM je Nutzer ≈ 0 (zustandslos); fest ca. 100 MB für die Schnappschüsse, Caddy ~50 KB je offener Verbindung.
- Start-Spitze (viele öffnen gleichzeitig, z. B. morgens): ~7 Starts/s × ~0,5 MB ≈ 30 MBit/s, unkritisch.
- Engpässe vor der CPU: Deezer-Limit für Cover (50 Abfragen/5 s, jetzt gedrosselt), KI „Wünsch dir was“ (belegt beide Kerne, jetzt höchstens 3 wartende Wünsche), Abfragen der Sender (Scanner) im 20-%-Rahmen des Spiels.
- Grob knapp wird es erst bei ca. 30.000–50.000 Installationen (dann Daten ~2 TB/Monat, CPU nahe der 20-%-Grenze).
- Datenzähler `/health → traffic_gb`: zählte alle Netzwerkkarten, auch Docker-Brücken (doppelt) und das Spiel. Jetzt nur echte Karten. Echte Zahl: Oracle-Konsole.

## Nachtrag 14.12.: RAM

Die Zahl „fest ca. 100 MB“ stimmte nicht. Real wächst radar durch Caches (Ähnliche Lieder, Cover, Charts, Senderliste) auf ~1,1–1,3 GB und stieß am 14.12. (16:25–16:40 Berlin) an die Grenze von 1.200 MB. Ursache war dieser feste Cache-Anteil, nicht die Nutzerzahl. Jetzt begrenzt (Ähnliche Lieder 70.000–100.000, Cover 150.000).
Pro Nutzer bleibt der RAM ≈ 0, auch bei 200–300 gleichzeitigen oder tausenden Nutzern. Nutzer treiben nur CPU (wenig, siehe Tabelle) und Daten.
